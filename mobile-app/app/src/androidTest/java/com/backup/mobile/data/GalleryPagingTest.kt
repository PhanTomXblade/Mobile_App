package com.backup.mobile.data

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.test.platform.app.InstrumentationRegistry
import com.backup.mobile.ui.GalleryFilter
import com.backup.mobile.ui.GalleryStateMapper
import com.backup.mobile.MainActivity
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class GalleryPagingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun captureDatesAndTiesStayGroupedAcrossPagesAndStatusFilters() = runBlocking {
        withPhotos { album, insert ->
            val newer = 1_700_000_000_123L
            val older = newer - 3 * 86_400_000L
            val firstNew = insert(newer)
            val old = insert(older)
            val secondNew = insert(newer)
            val fallback = insert(null)
            val source = MediaStoreGallerySource(context)

            val pages = readPages(MediaStorePagingSource(source, bucketName = album), size = 2)
            val items = pages.flatten()
            val uris = items.map { Uri.parse(it.contentUri).lastPathSegment }
            assertEquals(listOf(fallback, secondNew, firstNew, old).map { it.lastPathSegment }, uris)
            assertEquals(listOf(2, 2), pages.map { it.size })

            // Both pages contain media captured on the same day at their shared boundary.
            val now = System.currentTimeMillis()
            val dayKeys = items.map { GalleryStateMapper.dateHeaderFor(it.dateTakenMillis, now).first }
            assertEquals(dayKeys[1], dayKeys[2])
            assertNotEquals(dayKeys[2], dayKeys[3])
            val headers = dayKeys.filterIndexed { index, day -> index == 0 || day != dayKeys[index - 1] }
            assertEquals(headers.toSet().size, headers.size)

            val current = items[2]
            val stale = items[3]
            val saved = mapOf(current.mediaId to setOf(current.sourceVersion), stale.mediaId to setOf("older-version"))
            assertEquals(
                listOf(current),
                readPages(MediaStorePagingSource(source, bucketName = album, savedVersions = saved, backedUp = true), 1)
                    .flatten(),
            )
            assertEquals(
                items - current,
                readPages(MediaStorePagingSource(source, bucketName = album, savedVersions = saved, backedUp = false), 1)
                    .flatten(),
            )
            assertEquals(1, source.loadGalleryStats(saved).backedUpCount)
        }
    }

    @Test
    fun profileLargeLibrary() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("galleryProfile") == "true")
        withPhotos { album, insert ->
            val count = InstrumentationRegistry.getArguments().getString("galleryPhotoCount")?.toInt() ?: 2_000
            repeat(count) { index -> insert(1_700_000_000_123L + (index % 25) * 86_400_000L) }
            val source = MediaStoreGallerySource(context)
            val overview = MediaStorePagingSource(source, bucketName = album)
            val firstPage = loadFirst(overview, 120)
            assertEquals(120, firstPage.size)
            val saved = firstPage.takeLast(1).associate { it.mediaId to setOf(it.sourceVersion) }

            // Measure data readiness separately from composition and thumbnail decoding.
            val statsMs = medianMillis { assertTrue(source.loadGalleryStats().totalCount >= count) }
            val firstPageMs = medianMillis { assertEquals(120, loadFirst(overview, 120).size) }
            suspend fun oldStatusPath() {
                val items = mutableListOf<GalleryItem>()
                source.forEachPage { page -> items.addAll(page) }
                val tiles = items.sortedByDescending { it.dateTakenMillis }.map { GalleryStateMapper.mapTile(it, null) }
                assertEquals(count, tiles.count { it.item.bucketName == album })
                val pending = tiles.filter { saved[it.item.mediaId]?.contains(it.item.sourceVersion) != true }
                assertEquals(count - 1, pending.count { it.item.bucketName == album })
                GalleryStateMapper.groupByDate(pending)
            }
            val oldFilterMs = medianMillis { oldStatusPath() }
            val pendingMs = medianMillis {
                val pending = MediaStorePagingSource(source, bucketName = album, savedVersions = saved, backedUp = false)
                assertEquals(120, loadFirst(pending, 120).size)
            }
            val savedMs = medianMillis {
                val backedUp = MediaStorePagingSource(source, bucketName = album, savedVersions = saved, backedUp = true)
                assertEquals(1, loadFirst(backedUp, 120).size)
            }

            val oldAllocations = medianMeasurement(::allocatedBytes) { oldStatusPath() }
            val pagedAllocations = medianMeasurement(::allocatedBytes) {
                val pending = MediaStorePagingSource(source, bucketName = album, savedVersions = saved, backedUp = false)
                val tiles = loadFirst(pending, 120).map { GalleryStateMapper.mapTile(it, null) }
                GalleryStateMapper.groupByDate(tiles)
            }
            instrumentation.sendStatus(0, Bundle().apply {
                putString("stream", "\nGallery profile: rows=$count statsMs=$statsMs firstPageMs=$firstPageMs " +
                    "oldStatusFilterMs=$oldFilterMs pendingPageMs=$pendingMs savedPageMs=$savedMs " +
                    "oldAllocatedBytes=$oldAllocations pageAllocatedBytes=$pagedAllocations\n")
            })
            val dateHeader = GalleryStateMapper.dateHeaderFor(firstPage.first().dateTakenMillis).second
            val (renderMs, switchMs) = profileGalleryUi(dateHeader)
            instrumentation.sendStatus(0, Bundle().apply {
                putString("stream", "\nGallery render: launchToFirstSectionMs=$renderMs switchToFirstSectionMs=$switchMs\n")
            })
        }
    }

    private fun profileGalleryUi(dateHeader: String): Pair<Long, Long> {
        val start = SystemClock.elapsedRealtime()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            awaitNode(dateHeader) { it.text?.toString() == dateHeader }
            val renderMs = SystemClock.elapsedRealtime() - start
            tapFilter(GalleryFilter.BackedUp.label)
            awaitNode("No items match") { it.text?.contains("No items match") == true }
            val switchStart = SystemClock.elapsedRealtime()
            tapFilter(GalleryFilter.NotBackedUp.label)
            awaitNode(dateHeader) { it.text?.toString() == dateHeader }
            return renderMs to (SystemClock.elapsedRealtime() - switchStart)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun tapFilter(label: String) {
        val text = awaitNode(label) { it.text?.toString()?.let { text -> text == label || text.startsWith("$label (") } == true }
        var button: AccessibilityNodeInfo? = text
        while (button != null && !button.isClickable) button = button.parent
        check(button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Could not tap $label" }
    }

    private fun awaitNode(query: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var visibleText = emptyList<String>()
        while (SystemClock.elapsedRealtime() < deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            val nodes = ArrayDeque<AccessibilityNodeInfo>()
            if (root != null) nodes.add(root)
            val labels = mutableListOf<String>()
            while (nodes.isNotEmpty()) {
                val node = nodes.removeFirst()
                if (node.isVisibleToUser && matches(node)) return node
                node.text?.toString()?.let(labels::add)
                for (index in 0 until node.childCount) node.getChild(index)?.let(nodes::add)
            }
            visibleText = labels
            SystemClock.sleep(40)
        }
        error("Gallery did not show $query. Visible labels: $visibleText")
    }

    private suspend fun medianMillis(block: suspend () -> Unit): Long =
        medianMeasurement(SystemClock::elapsedRealtime, block)

    private suspend fun medianMeasurement(read: () -> Long, block: suspend () -> Unit): Long = List(5) {
        val before = read()
        block()
        read() - before
    }.sorted()[2]

    private fun allocatedBytes(): Long =
        requireNotNull(Debug.getRuntimeStat("art.gc.bytes-allocated")).toLong()

    private suspend fun loadFirst(source: MediaStorePagingSource, size: Int): List<GalleryItem> =
        requirePage(source.load(LoadParams.Refresh(null, size, false))).data

    private suspend fun readPages(source: MediaStorePagingSource, size: Int): List<List<GalleryItem>> {
        val pages = mutableListOf<List<GalleryItem>>()
        var result = requirePage(source.load(LoadParams.Refresh(null, size, false)))
        while (result.data.isNotEmpty()) {
            pages += result.data
            val next = result.nextKey ?: break
            check(pages.size < 10) { "Paging key did not reach the end of the fixture" }
            result = requirePage(source.load(LoadParams.Append(next, size, false)))
        }
        return pages
    }

    private fun requirePage(result: LoadResult<GalleryPageKey, GalleryItem>) = when (result) {
        is LoadResult.Page -> result
        is LoadResult.Error -> throw result.throwable
        is LoadResult.Invalid -> error("Unexpected gallery invalidation")
    }

    private suspend fun withPhotos(test: suspend (String, (Long?) -> Uri) -> Unit) {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        val resolver = context.contentResolver
        val album = "GalleryPaging-${UUID.randomUUID()}"
        val uris = mutableListOf<Uri>()
        val images = mutableMapOf<Long?, ByteArray>()
        try {
            test(album) { date ->
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$album-${uris.size}.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/$album/")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                uris += uri
                requireNotNull(resolver.openOutputStream(uri)).use { stream ->
                    stream.write(images.getOrPut(date) { tinyJpeg(date) })
                }
                val published = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                assertEquals(1, resolver.update(uri, published, null, null))
                uri
            }
        } finally {
            uris.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun tinyJpeg(date: Long?): ByteArray {
        val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val file = File.createTempFile("gallery-paging", ".jpg", context.cacheDir)
        return try {
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 80, it)) }
            if (date != null) {
                val formatter = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss").withZone(ZoneOffset.UTC)
                ExifInterface(file.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, formatter.format(Instant.ofEpochMilli(date)))
                    setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                    setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, (date % 1000).toString().padStart(3, '0'))
                    saveAttributes()
                }
            }
            file.readBytes()
        } finally {
            image.recycle()
            file.delete()
        }
    }
}

