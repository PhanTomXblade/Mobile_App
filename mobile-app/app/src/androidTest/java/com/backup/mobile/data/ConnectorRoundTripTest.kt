package com.backup.mobile.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.backup.mobile.domain.Phase
import com.backup.mobile.pairing.PairingClient
import com.backup.mobile.pairing.PairingQrParser
import com.backup.mobile.pairing.PairingRepository
import com.backup.mobile.pairing.QrParse
import com.backup.mobile.pairing.TokenVault
import com.backup.mobile.wire.Receipt
import com.backup.mobile.wire.WireJson
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with an ephemeral pairingLink from the loopback connector test harness over adb reverse. */
class ConnectorRoundTripTest {
    @Test
    fun resumePhotoAndVerifySingleReceipt() {
        val link = InstrumentationRegistry.getArguments().getString("pairingLink")
        assumeNotNull(link)
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val qr = (PairingQrParser.parse(link) as QrParse.Ok).qr
        require(qr.host == "127.0.0.1" && qr.port == 49484) { "Expected the local test connector" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val vault = TokenVault(context)
        val fixture = "round-trip-${UUID.randomUUID()}"
        val database = "$fixture.db"
        var pairedDeviceId: String? = null
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$fixture.png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Camera/")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            val image = testPhoto()
            val expected = MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it) }
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(image) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            assertEquals(1, resolver.update(uri, values, null, null))
            val media = readPhoto(resolver, uri)
            assertEquals(image.size.toLong(), media.sizeBytes)
            val source = MediaStoreGallerySource(context)

            runBlocking(Dispatchers.IO) {
                withTimeout(120_000L) {
                    withDatabase(context, database) { db ->
                        val pc = PairingRepository(db, vault, PairingClient()).pair(qr, "Android test", "0.2.0") {}
                        pairedDeviceId = pc.deviceId
                        val repo = BackupRepository(db)
                        repo.enqueue(pc.targetId, listOf(media), automatic = false)
                        val item = repo.queue.first().single()
                        var interruptedAt = 0L
                        val client = ConnectorClient(pc, requireNotNull(vault.load(pc.deviceId))) { request ->
                            // A non-zero PATCH offset comes from the connector's acknowledged progress.
                            val offset = request.header("Upload-Offset")?.toLongOrNull() ?: 0L
                            if (offset > 0) {
                                interruptedAt = offset
                                throw PcOfflineException()
                            }
                        }
                        client.health()
                        assertFalse(repo.process(item, client, source))
                        val partial = repo.queue.first().single()
                        assertEquals(Phase.WAITING_FOR_PC.name, partial.phase)
                        assertTrue(interruptedAt in 1 until media.sizeBytes)
                        assertTrue(partial.offsetHint <= interruptedAt)
                        assertTrue(repo.history.first().isEmpty())
                    }

                    withDatabase(context, database) { db ->
                        val repo = BackupRepository(db)
                        val partial = repo.queue.first().single()
                        val pc = requireNotNull(db.pairedPcDao().current())
                        val token = requireNotNull(TokenVault(context).load(pc.deviceId))
                        val client = ConnectorClient(pc, token)
                        client.health()
                        assertTrue(repo.process(partial, client, source))
                        val saved = repo.queue.first().single()
                        assertEquals(saved.blockReason, Phase.SAVED.name, saved.phase)
                        assertEquals(partial.uploadId, saved.uploadId)
                        assertEquals(media.sizeBytes, saved.offsetHint)
                        assertEquals(expected, saved.sourceSha256)
                        val entry = repo.history.first().single()
                        val receipt = WireJson.json.decodeFromString<Receipt>(requireNotNull(entry.receiptJson))
                        assertEquals(expected, receipt.sha256)
                        assertEquals(saved.receiptId, receipt.receiptId)
                        assertEquals(receipt, client.commit(saved))
                        assertTrue(repo.verifyHistory(client, entry))
                        repo.importReceipts(client)
                        assertEquals(entry, repo.history.first().single())

                        // A second selection with the same bytes must use the verified receipt.
                        val duplicate = media.copy(mediaId = "second:${media.mediaId}")
                        repo.enqueue(pc.targetId, listOf(duplicate), automatic = true)
                        val pending = repo.queue.first().single { it.mediaId == duplicate.mediaId }
                        db.queueDao().pauseAutomatic(pc.targetId)
                        assertEquals(Phase.PAUSED.name, db.queueDao().get(pending.id)?.phase)
                        repo.enqueue(pc.targetId, listOf(duplicate), automatic = false)
                        val manual = requireNotNull(db.queueDao().get(pending.id))
                        assertFalse(manual.automatic)
                        assertTrue(repo.process(manual, client, source))
                        val skipped = requireNotNull(db.queueDao().get(pending.id))
                        assertEquals(Phase.ALREADY_BACKED_UP.name, skipped.phase)
                        assertEquals(receipt.receiptId, skipped.receiptId)
                        assertTrue(skipped.uploadId == null)
                        assertEquals(entry, repo.history.first().single())

                        // Phase 3: Multi-PATCH (>2 MiB) upload interrupted, cancelled via DELETE, then retried cleanly.
                        val largeFixture = "cancel-round-trip-${UUID.randomUUID()}"
                        val largeValues = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, "$largeFixture.png")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Screenshots/")
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        val largeUri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, largeValues))
                        try {
                            val largeImage = testPhoto(edgePx = 1300)
                            assertTrue("Expected multi-PATCH payload > 2 MiB", largeImage.size > 2 * 1024 * 1024)
                            val largeExpected = MessageDigest.getInstance("SHA-256").digest(largeImage).joinToString("") { "%02x".format(it) }
                            requireNotNull(resolver.openOutputStream(largeUri)).use { it.write(largeImage) }
                            largeValues.clear()
                            largeValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                            assertEquals(1, resolver.update(largeUri, largeValues, null, null))
                            val largeMedia = readPhoto(resolver, largeUri)

                            repo.enqueue(pc.targetId, listOf(largeMedia), automatic = false)
                            val largeItem = repo.queue.first().single { it.mediaId == largeMedia.mediaId }
                            assertEquals(largeExpected, source.computeSha256(largeItem))

                            var interruptedAt = 0L
                            val interruptingClient = ConnectorClient(pc, token) { request ->
                                val offset = request.header("Upload-Offset")?.toLongOrNull() ?: 0L
                                if (offset > 0) {
                                    interruptedAt = offset
                                    throw PcOfflineException()
                                }
                            }
                            assertFalse(repo.process(largeItem, interruptingClient, source))
                            val largePartial = requireNotNull(db.queueDao().get(largeItem.id))
                            assertEquals(Phase.WAITING_FOR_PC.name, largePartial.phase)
                            assertTrue(interruptedAt in (2 * 1024 * 1024L) until largeMedia.sizeBytes)
                            assertTrue(largePartial.offsetHint <= interruptedAt)

                            assertEquals(CancelResult.CANCELLED, repo.cancel(largePartial.id))
                            val cancelled = requireNotNull(db.queueDao().get(largePartial.id))
                            assertEquals(Phase.CANCELLED.name, cancelled.phase)
                            val cancelledUploadId = requireNotNull(cancelled.uploadId)
                            client.cancel(cancelledUploadId)
                            db.queueDao().clearCancelledUpload(cancelled.id, cancelledUploadId)

                            val imported = mutableListOf<Receipt>()
                            client.importReceipts { imported.addAll(it) }
                            assertTrue(imported.none { it.sha256 == largeExpected })

                            repo.enqueue(pc.targetId, listOf(largeMedia), automatic = false)
                            val retried = requireNotNull(db.queueDao().get(cancelled.id))
                            assertEquals(Phase.QUEUED.name, retried.phase)
                            val otherLink = InstrumentationRegistry.getArguments().getString("otherPc")
                            if (otherLink == null) {
                                assertTrue(repo.process(retried, client, source))
                            } else {
                                val otherQr = (PairingQrParser.parse(otherLink) as QrParse.Ok).qr
                                require(otherQr.host == "127.0.0.1" && otherQr.port == 49485)
                                val pairing = PairingRepository(db, vault, PairingClient())
                                val other = pairing.pair(otherQr, "Android test", "0.2.0") {}
                                try {
                                    assertEquals(2, db.pairedPcDao().all().size)
                                    assertEquals(token, vault.load(pc.deviceId))
                                    repo.enqueue(other.targetId, listOf(largeMedia), automatic = false)
                                    val entered = AtomicInteger()
                                    val bothReady = CompletableDeferred<Unit>()
                                    var negotiating = true
                                    val clients = listOf(pc, other).associate { destination ->
                                        destination.targetId to ConnectorClient(destination, requireNotNull(vault.load(destination.deviceId))) {
                                            if (!negotiating) {
                                                if (entered.incrementAndGet() == 2) bothReady.complete(Unit)
                                                withTimeout(15_000L) { bothReady.await() }
                                            }
                                        }
                                    }
                                    clients.values.forEach { it.health() }
                                    negotiating = false
                                    assertTrue(drainDestinations(
                                        targets = clients.keys.toList(), limit = { 2 },
                                        next = db.queueDao()::nextQueued,
                                        process = { repo.process(it, clients.getValue(it.targetId), source) },
                                    ).isEmpty())
                                    val copies = repo.history.first().filter { it.sha256 == largeExpected }
                                    assertEquals(clients.keys, copies.map { it.targetId }.toSet())
                                    assertEquals(2, copies.map { it.receiptId }.distinct().size)
                                } finally {
                                    pairing.unpair(other)
                                }
                                assertEquals(null, vault.load(other.deviceId))
                                assertEquals(pc.targetId, db.pairedPcDao().all().single().targetId)
                                client.health()
                            }
                            val largeSaved = requireNotNull(db.queueDao().get(retried.id))
                            assertEquals(Phase.SAVED.name, largeSaved.phase)
                            assertEquals(largeExpected, largeSaved.sourceSha256)
                        } finally {
                            resolver.delete(largeUri, null, null)
                        }

                        if (InstrumentationRegistry.getArguments().getString("parallel") == "true") {
                            val files = mutableListOf<Uri>()
                            try {
                                val photos = (1..6).map { index ->
                                    val meta = ContentValues().apply {
                                        put(MediaStore.Images.Media.DISPLAY_NAME, "$fixture-$index.png")
                                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                                    }
                                    val file = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, meta))
                                    files.add(file)
                                    requireNotNull(resolver.openOutputStream(file)).use { it.write(testPhoto(400 + index)) }
                                    meta.clear()
                                    meta.put(MediaStore.MediaColumns.IS_PENDING, 0)
                                    assertEquals(1, resolver.update(file, meta, null, null))
                                    readPhoto(resolver, file)
                                }
                                repo.enqueue(pc.targetId, photos, automatic = false)
                                // Hold each workflow at its first HTTP request until six distinct
                                // items have finished hashing. A sequential scheduler will time out.
                                val entered = AtomicInteger()
                                val ready = CompletableDeferred<Unit>()
                                val parallel = ConnectorClient(pc, token) {
                                    if (entered.incrementAndGet() == 6) ready.complete(Unit)
                                    withTimeout(15_000L) { ready.await() }
                                }
                                assertTrue(drainUploads(
                                    limit = { requireNotNull(UploadMode.HIGH_PERFORMANCE.slots) },
                                    next = { db.queueDao().nextQueued(pc.targetId, it) },
                                    process = { repo.process(it, parallel, source) },
                                ))
                                val results = repo.queue.first().filter { row -> photos.any { it.mediaId == row.mediaId } }
                                assertEquals(6, results.size)
                                assertTrue(results.all { it.phase == Phase.SAVED.name && it.receiptId != null })
                                assertEquals(6, results.map { it.receiptId }.distinct().size)
                            } finally {
                                files.forEach { resolver.delete(it, null, null) }
                            }
                        }
                    }
                }
            }
        } finally {
            pairedDeviceId?.let(vault::delete)
            context.deleteDatabase(database)
            resolver.delete(uri, null, null)
        }
    }

    private suspend fun withDatabase(context: Context, name: String, test: suspend (AppDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
        try {
            test(db)
        } finally {
            db.close()
        }
    }

    // An opaque, incompressible PNG forces multiple writes through the production client.
    private fun testPhoto(edgePx: Int = 1024): ByteArray {
        val random = Random(17)
        val pixels = IntArray(edgePx * edgePx) { random.nextInt() or 0xff000000.toInt() }
        val bitmap = Bitmap.createBitmap(pixels, edgePx, edgePx, Bitmap.Config.ARGB_8888)
        val output = ByteArrayOutputStream()
        try {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            return output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    // Query only the generated photo. The test needs no access to the rest of the gallery.
    private fun readPhoto(resolver: ContentResolver, uri: Uri): GalleryItem {
        val columns = mutableListOf("_display_name", "_size", "date_modified", "date_added")
        if (Build.VERSION.SDK_INT >= 30) columns.add(MediaStore.MediaColumns.GENERATION_MODIFIED)
        return requireNotNull(resolver.query(uri, columns.toTypedArray(), null, null, null)).use { cursor ->
            check(cursor.moveToFirst())
            GalleryItem(
                mediaId = "media:${ContentUris.parseId(uri)}",
                contentUri = uri.toString(),
                displayName = cursor.getString(0),
                mimeType = "image/png",
                isVideo = false,
                sizeBytes = cursor.getLong(1),
                dateTakenMillis = cursor.getLong(3) * 1000,
                dateModifiedSeconds = cursor.getLong(2).takeIf { it > 0 } ?: cursor.getLong(3),
                durationMillis = 0,
                bucketName = "Test",
                generation = if (cursor.columnCount > 4) cursor.getLong(4) else null,
            )
        }
    }
}
