package com.backup.mobile.data

import com.backup.mobile.pairing.PinnedTls
import com.backup.mobile.wire.CommitRequest
import com.backup.mobile.wire.DigestResponse
import com.backup.mobile.wire.Receipt
import com.backup.mobile.wire.ReceiptList
import com.backup.mobile.wire.UploadState
import com.backup.mobile.wire.UploadStatus
import com.backup.mobile.wire.WireJson
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink

@Serializable
private data class Connection(
    val device_id: String, val destination_id: String, val pc_name: String,
    val destination_label: String, val receiver_state: String, val free_bytes: Long,
    val capabilities: List<String>,
)

@Serializable
private data class Candidate(val error: String, val receipt: Receipt? = null)

@Serializable
private data class Evidence(val evidence_id: String, val valid: Boolean)

class TransferFailure(message: String) : Exception(message)
data class UploadMetadata(val date: String?, val album: String?)

class PcOfflineException(message: String = "Waiting for the PC to reconnect") : Exception(message)
class UploadExpired : Exception("Upload expired on PC. Retry to start a new upload.")
private class CommitRejected : Exception()
internal class CommitEnded : Exception("The PC could not save this upload. Retry to start a new upload.")
internal class CommitNeedsAttention(message: String) : Exception(message)

/** One pinned TLS session, scoped to the pairing from which the token was loaded. */
internal class ConnectorClient(
    val pc: PairedPcEntity,
    private val token: String,
    private val beforeRequest: suspend (Request) -> Unit = {},
) {
    @Volatile private var albumFolders = false
    private val origin = "https://${PinnedTls.authority(pc.host)}:${pc.port}"
    private val base = "$origin/api/mobile/v2"
    private val collection = "$origin/tus/mobile/v2/files"
    private val http = PinnedTls.client(pc.certSha256, pc.host)
    private val json = WireJson.json

    private fun request(path: String) = Request.Builder().url(base + path)
        .header("Authorization", "Bearer $token")

    private fun tus(path: String) = Request.Builder().url(collection + path.removePrefix("/uploads"))
        .header("Authorization", "Bearer $token").header("Tus-Resumable", "1.0.0")

    private fun safeId(id: String): String {
        if (!id.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) throw TransferFailure("Invalid ID from PC")
        return id
    }

    private suspend fun <T> send(request: Request.Builder, handle: (Response) -> T): T {
        val outgoing = request.build()
        beforeRequest(outgoing)
        return withContext(Dispatchers.IO) {
            try {
                runInterruptible {
                    http.newCall(outgoing).execute().use { reply ->
                        when (reply.code) {
                            401, 403 -> throw TransferFailure("Access revoked. Pair with this PC again.")
                            507 -> throw TransferFailure("Free space on the PC, then retry.")
                            429, in 500..599 -> throw PcOfflineException("PC unavailable. Will retry automatically.")
                            else -> handle(reply)
                        }
                    }
                }
            } catch (_: SecurityException) {
                throw PcOfflineException("Local network access was denied. Allow local network access in Android settings.")
            } catch (_: SSLException) {
                throw TransferFailure("Cannot verify the PC certificate. Check the paired PC.")
            } catch (e: IOException) {
                val msg = e.message.orEmpty()
                if (msg.contains("EPERM", ignoreCase = true) || msg.contains("EACCES", ignoreCase = true)) {
                    throw PcOfflineException("Local network access was blocked. Allow local network access in Android settings.")
                }
                throw PcOfflineException()
            } catch (_: IllegalArgumentException) {
                throw TransferFailure("Unexpected response from PC. Check the connector version.")
            }
        }
    }

    private fun Response.expect(vararg codes: Int) {
        if (code !in codes) {
            if (code == 410) throw UploadExpired()
            throw TransferFailure("PC refused the request (HTTP $code). Check the destination and retry.")
        }
    }

    private inline fun <reified T> Response.decode(): T {
        val source = body?.source() ?: throw TransferFailure("Empty response from PC")
        if (source.request(512 * 1024L + 1)) throw TransferFailure("Oversized response from PC")
        return json.decodeFromString(source.buffer.readUtf8())
    }

    suspend fun health() = send(request("/connection")) { reply ->
        reply.expect(200)
        val health = reply.decode<Connection>()
        if ("sealed-sha256-v1" !in health.capabilities) throw TransferFailure("Update the PC connector")
        if (health.receiver_state != "RUNNING") throw PcOfflineException("Resume receiving or reconnect the PC folder")
        if (health.device_id != pc.deviceId || health.destination_id != pc.destinationId) {
            throw TransferFailure("The backup destination changed. Pair again.")
        }
        albumFolders = "album-folders-v1" in health.capabilities
    }

    suspend fun create(item: QueueItemEntity, source: UploadMetadata): String {
        fun encoded(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())
        val metadata = "filename ${encoded(item.displayName)},destination_id ${encoded(pc.destinationId)}" +
            (source.date?.let { ",media_date ${encoded(it)}" } ?: "") +
            (source.album?.takeIf { albumFolders }?.let { ",album ${encoded(it)}" } ?: "")
        val req = tus("/uploads")
            .header("Idempotency-Key", item.createKey)
            .header("Upload-Length", item.sizeBytes.toString())
            .header("Upload-Metadata", metadata)
            .post(ByteArray(0).toRequestBody())
        return send(req) { reply ->
            reply.expect(201)
            val location = reply.header("Location")?.let { reply.request.url.resolve(it) }
                ?: throw TransferFailure("Missing upload address")
            val id = safeId(location.pathSegments.last())
            val expected = "$collection/$id".toHttpUrl()
            // Never follow a URL supplied by the PC or forward credentials to another origin.
            if (location.scheme != expected.scheme || location.host != expected.host ||
                location.port != expected.port || location.encodedPath != expected.encodedPath
            ) throw TransferFailure("Invalid upload address")
            id
        }
    }

    private suspend fun head(id: String, length: Long): Long = send(tus("/uploads/$id").head()) { reply ->
        reply.expect(200, 204)
        if (reply.header("Upload-Length")?.toLongOrNull() != length) throw TransferFailure("Upload length changed")
        reply.header("Upload-Offset")?.toLongOrNull()?.takeIf { it in 0..length }
            ?: throw TransferFailure("Invalid PC resume offset")
    }

    /**
     * A lost PATCH response is recovered from HEAD, including a fully received file.
     * Computes per-chunk SHA-256 (`Upload-Checksum`) and, when starting from offset 0 without
     * an existing [QueueItemEntity.sourceSha256], returns the single-pass full-file SHA-256 hex.
     */
    suspend fun upload(
        item: QueueItemEntity,
        openSource: (Long) -> InputStream,
        onOffset: suspend (Long) -> Unit,
    ): String? = withContext(Dispatchers.IO) {
        val id = safeId(requireNotNull(item.uploadId))
        val buffer = ByteArray(minOf(2 * 1024 * 1024L, item.sizeBytes).toInt())
        val streamType = "application/offset+octet-stream".toMediaType()
        val chunkHasher = MessageDigest.getInstance("SHA-256")
        val encoder = Base64.getEncoder()
        var fullHasher: MessageDigest? = null
        var hashedBytes = 0L
        try {
            repeat(3) {
                var offset = head(id, item.sizeBytes)
                onOffset(offset)
                if (offset == item.sizeBytes) {
                    val digest = fullHasher
                    return@withContext if (digest != null && hashedBytes == item.sizeBytes) {
                        digest.digest().joinToString("") { "%02x".format(it) }
                    } else null
                }
                fullHasher = if (item.sourceSha256 == null && offset == 0L) {
                    MessageDigest.getInstance("SHA-256")
                } else null
                hashedBytes = 0L
                openSource(offset).use { stream ->
                    while (offset < item.sizeBytes) {
                        val count = minOf(buffer.size.toLong(), item.sizeBytes - offset).toInt()
                        var filled = 0
                        while (filled < count) {
                            val read = stream.read(buffer, filled, count - filled)
                            if (read <= 0) throw TransferFailure("Media changed. Refresh the gallery.")
                            filled += read
                        }
                        chunkHasher.reset()
                        chunkHasher.update(buffer, 0, count)
                        val chunkChecksum = "sha256 ${encoder.encodeToString(chunkHasher.digest())}"
                        val body = object : RequestBody() {
                            override fun contentType(): MediaType = streamType
                            override fun contentLength(): Long = count.toLong()
                            override fun writeTo(sink: BufferedSink) {
                                var pos = 0
                                var pendingBytes = 0L
                                var lastReportNs = System.nanoTime()
                                while (pos < count) {
                                    val slice = minOf(64 * 1024, count - pos)
                                    sink.write(buffer, pos, slice)
                                    pos += slice
                                    pendingBytes += slice.toLong()
                                    val nowNs = System.nanoTime()
                                    if (pendingBytes >= 256 * 1024L || nowNs - lastReportNs >= 250_000_000L) {
                                        TransferSpeedTracker.record(item.id, pendingBytes, nowNs / 1_000_000L)
                                        pendingBytes = 0L
                                        lastReportNs = nowNs
                                    }
                                }
                                if (pendingBytes > 0L) {
                                    TransferSpeedTracker.record(item.id, pendingBytes)
                                }
                            }
                        }
                        val req = tus("/uploads/$id")
                            .header("Upload-Offset", offset.toString())
                            .header("Upload-Checksum", chunkChecksum)
                            .patch(body)
                        val conflict = send(req) { reply ->
                            if (reply.code == 409 || reply.code == 460) return@send true
                            reply.expect(204)
                            if (reply.header("Upload-Offset")?.toLongOrNull() != offset + count) {
                                throw TransferFailure("PC acknowledged an unexpected number of bytes")
                            }
                            false
                        }
                        if (conflict) {
                            fullHasher = null
                            return@use
                        }
                        fullHasher?.let { hasher ->
                            hasher.update(buffer, 0, count)
                            hashedBytes += count
                        }
                        offset += count
                        onOffset(offset)
                    }
                    val digest = fullHasher
                    return@withContext if (digest != null && hashedBytes == item.sizeBytes) {
                        digest.digest().joinToString("") { "%02x".format(it) }
                    } else null
                }
            }
            throw PcOfflineException("Resume offset changed. Will retry automatically.")
        } finally {
            TransferSpeedTracker.clear(item.id)
        }
    }

    suspend fun seal(item: QueueItemEntity): String {
        val id = safeId(requireNotNull(item.uploadId))
        return send(request("/uploads/$id/status")) { reply ->
            reply.expect(200)
            val status = reply.decode<UploadStatus>()
            if (status.state == UploadState.EXPIRED) throw UploadExpired()
            if (status.state == UploadState.FAILED) throw TransferFailure("PC could not verify the upload")
            if (status.uploadId != id || status.destinationId != pc.destinationId ||
                status.uploadLength != item.sizeBytes || status.durableOffset != item.sizeBytes ||
                (status.operationId != null && status.operationId != item.commitKey)
            ) throw TransferFailure("The PC returned a different upload")
            safeId(status.sealedVersion ?: throw PcOfflineException("Waiting for the PC to seal the file"))
        }
    }

    suspend fun verifyDigest(item: QueueItemEntity) {
        val id = safeId(requireNotNull(item.uploadId))
        val seal = safeId(requireNotNull(item.sealedVersion))
        repeat(180) {
            var retryAfterSec = 1L
            val digest = send(request("/uploads/$id/digest").header("If-Match", "\"$seal\"")) { reply ->
                if (reply.code == 202) {
                    retryAfterSec = reply.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 5L) ?: 1L
                    return@send null
                }
                reply.expect(200)
                reply.decode<DigestResponse>()
            }
            if (digest == null) {
                delay(retryAfterSec * 1_000L)
                return@repeat
            }
            if (digest.uploadId != id || digest.sealedVersion != seal || digest.deviceId != pc.deviceId ||
                digest.destinationId != pc.destinationId || digest.sha256 != item.sourceSha256 ||
                digest.byteLength != item.sizeBytes
            ) throw TransferFailure("The saved file does not match this phone. Check the source and retry.")
            return
        }
        throw PcOfflineException("Timed out waiting for PC verification")
    }

    suspend fun commit(item: QueueItemEntity): Receipt {
        val id = safeId(requireNotNull(item.uploadId))
        val body = CommitRequest(pc.destinationId, requireNotNull(item.sealedVersion),
            requireNotNull(item.sourceSha256), item.sizeBytes)
        val req = request("/uploads/$id/commit")
            .header("Idempotency-Key", item.commitKey)
            .post(json.encodeToString(body).toRequestBody("application/json".toMediaType()))
        return send(req) { reply ->
            if (reply.code in listOf(404, 410, 412)) throw CommitRejected()
            if (reply.code == 409) {
                val candidate = reply.decode<Candidate>()
                if (candidate.error != "DUPLICATE_CANDIDATE") throw CommitRejected()
                val existing = scoped(requireNotNull(candidate.receipt))
                if (existing.sha256 != item.sourceSha256 || existing.byteLength != item.sizeBytes) {
                    throw TransferFailure("Conflicting backup")
                }
                return@send existing
            }
            reply.expect(200, 201)
            committedReceipt(item, reply.decode())
        }
    }

    suspend fun finishCommit(item: QueueItemEntity, recovering: Boolean): Receipt {
        if (recovering) lookupCommit(item)?.let { return it }
        return try {
            commit(item)
        } catch (_: CommitRejected) {
            lookupCommit(item, rejected = true) ?: throw PcOfflineException()
        }
    }

    private suspend fun lookupCommit(item: QueueItemEntity, rejected: Boolean = false): Receipt? {
        val operation = safeId(item.commitKey)
        val destination = safeId(pc.destinationId)
        return send(request("/operations/$operation?destination_id=$destination")) { reply ->
            when (reply.code) {
                200 -> committedReceipt(item, reply.decode())
                202 -> null
                204, 404, 410 -> if (rejected) {
                    throw CommitNeedsAttention("The PC refused to save this upload. Check the destination and retry.")
                } else null
                409 -> throw CommitNeedsAttention("Check the saved file and backup folder on the PC before retrying.")
                422 -> throw CommitEnded()
                else -> throw TransferFailure("Unexpected operation response from PC (HTTP ${reply.code}).")
            }
        }
    }

    private fun committedReceipt(item: QueueItemEntity, receipt: Receipt): Receipt {
        if (receipt.uploadId != item.uploadId || receipt.operationId != item.commitKey ||
            receipt.sealedVersion != item.sealedVersion || receipt.sha256 != item.sourceSha256 ||
            receipt.byteLength != item.sizeBytes
        ) throw TransferFailure("Receipt does not match the transfer")
        return scoped(receipt)
    }

    private fun scoped(receipt: Receipt): Receipt {
        if (receipt.deviceId != pc.deviceId || receipt.destinationId != pc.destinationId) {
            throw TransferFailure("Receipt belongs to a different phone or destination")
        }
        safeId(receipt.receiptId)
        return receipt
    }

    suspend fun importReceipts(accept: suspend (List<Receipt>) -> Unit) {
        var cursor: String? = null
        val seen = mutableSetOf<String>()
        do {
            val query = cursor?.let { "?after=${safeId(it)}" }.orEmpty()
            val page = send(request("/receipts$query")) { reply ->
                reply.expect(200)
                reply.decode<ReceiptList>()
            }
            accept(page.receipts.map(::scoped))
            cursor = page.nextCursor
            if (cursor != null && !seen.add(cursor)) throw TransferFailure("Invalid receipt cursor")
        } while (cursor != null)
    }

    suspend fun verify(receipt: Receipt): Boolean {
        val path = "/receipts/${safeId(scoped(receipt).receiptId)}"
        val fields = mutableMapOf("destination_id" to pc.destinationId, "file_version" to receipt.fileVersion)
        fun post(action: String) = request("$path/$action").post(
            json.encodeToString(fields).toRequestBody("application/json".toMediaType())
        )
        val proof = send(post("verify")) { reply ->
            if (reply.code == 410) return@send null
            reply.expect(200)
            reply.decode<Evidence>()
        } ?: return false
        fields["evidence_id"] = safeId(proof.evidence_id)
        return send(post(if (proof.valid) "confirm" else "retire")) { reply ->
            if (reply.code == 412) throw PcOfflineException("Checking the PC copy again")
            if (!proof.valid) {
                reply.expect(204, 410)
                return@send false
            }
            reply.expect(200)
            if (reply.decode<Receipt>() != receipt) throw TransferFailure("Receipt changed on PC")
            true
        }
    }

    suspend fun cancel(uploadId: String) = send(tus("/uploads/${safeId(uploadId)}").delete()) {
        it.expect(204, 404, 410)
    }
}
