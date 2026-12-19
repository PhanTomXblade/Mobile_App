package com.backup.mobile.data

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.paging.PagingSource
import androidx.paging.PagingState
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

private fun version(size: Long, modified: Long, generation: Long?): String =
    if (generation == null) "$size-$modified" else "$size-$modified-$generation"

sealed interface DeleteOutcome {
    data class Deleted(val count: Int) : DeleteOutcome
    data class NeedsConsent(val intentSender: IntentSender, val uris: List<Uri>) : DeleteOutcome
    data class Failed(val message: String) : DeleteOutcome
}

/** Current photo/video storage permission tier on Android 8–15+. */
enum class GalleryAccessLevel {
    NOT_GRANTED,
    LIMITED,
    FULL,
}

/** One photo or video discovered on the device via MediaStore. */
data class GalleryItem(
    val mediaId: String,
    val contentUri: String,
    val displayName: String,
    val mimeType: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val dateTakenMillis: Long,
    val dateModifiedSeconds: Long,
    val durationMillis: Long,
    val bucketName: String,
    val addedSeconds: Long = dateTakenMillis / 1000,
    val generation: Long? = null,
    val volume: String? = null,
    val generationAdded: Long? = null,
) {
    /** Stable version token so modified files get queued as a fresh version. */
    val sourceVersion: String get() = version(sizeBytes, dateModifiedSeconds, generation)
    val isSample: Boolean get() = contentUri.startsWith("sample://")
}

internal data class GalleryPageKey(val captureMillis: Long, val mediaRowId: Long)

private fun GalleryItem.pageKey() = GalleryPageKey(dateTakenMillis, mediaId.removePrefix("media:").toLong())

internal typealias SavedMediaVersions = Map<String, Set<String>>

data class GalleryStats(
    val totalCount: Int = 0,
    val videoCount: Int = 0,
    val topAlbums: List<Pair<String, Int>> = emptyList(),
    val backedUpCount: Int = 0,
)

/**
 * Reads device photos and videos from MediaStore, caches decoded thumbnails in memory,
 * and computes bounded-memory SHA-256 digests directly from content URIs.
 */
class MediaStoreGallerySource(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    @OptIn(ExperimentalCoroutinesApi::class)
    private val thumbnailDispatcher = Dispatchers.IO.limitedParallelism(3)

    // Keep up to ~48 MiB of decoded thumbnails for smooth scrolling without OOM.
    private val thumbnailCache = object : LruCache<String, ImageBitmap>(48 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return (value.width * value.height * 4) / 1024
        }
    }

    fun checkAccessLevel(): GalleryAccessLevel {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                val hasImages = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
                val hasVideo = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
                val hasSelected = hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                when {
                    hasImages && hasVideo -> GalleryAccessLevel.FULL
                    hasSelected || hasImages || hasVideo -> GalleryAccessLevel.LIMITED
                    else -> GalleryAccessLevel.NOT_GRANTED
                }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                val hasImages = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
                val hasVideo = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
                when {
                    hasImages && hasVideo -> GalleryAccessLevel.FULL
                    hasImages || hasVideo -> GalleryAccessLevel.LIMITED
                    else -> GalleryAccessLevel.NOT_GRANTED
                }
            }
            else -> {
                if (hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    GalleryAccessLevel.FULL
                } else {
                    GalleryAccessLevel.NOT_GRANTED
                }
            }
        }
    }

    fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Emits a signal whenever device images or videos change in MediaStore. */
    fun observeChanges(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    internal suspend fun loadGalleryStats(
        savedVersions: SavedMediaVersions = emptyMap(),
    ): GalleryStats = withContext(Dispatchers.IO) {
        if (checkAccessLevel() == GalleryAccessLevel.NOT_GRANTED) return@withContext GalleryStats()
        val collection = MediaStore.Files.getContentUri("external")
        val projection = mutableListOf("media_type", "bucket_display_name")
        if (savedVersions.isNotEmpty()) {
            projection += listOf("_id", "_size", "date_modified", "date_added")
            if (Build.VERSION.SDK_INT >= 30) projection += "generation_modified"
        }
        val visibility = when {
            Build.VERSION.SDK_INT >= 30 -> " AND is_pending = 0 AND is_trashed = 0"
            Build.VERSION.SDK_INT >= 29 -> " AND is_pending = 0"
            else -> ""
        }
        val selection = "_size > 0 AND media_type IN (?, ?)$visibility"
        val selectionArgs = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )
        var total = 0
        var videos = 0
        var backedUp = 0
        val albums = HashMap<String, Int>()
        try {
            resolver.query(collection, projection.toTypedArray(), selection, selectionArgs, null)?.use { cursor ->
                val typeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val idCol = cursor.getColumnIndex("_id")
                val sizeCol = cursor.getColumnIndex("_size")
                val modifiedCol = cursor.getColumnIndex("date_modified")
                val addedCol = cursor.getColumnIndex("date_added")
                val generationCol = cursor.getColumnIndex("generation_modified")
                while (cursor.moveToNext()) {
                    ensureActive()
                    val versions = if (idCol >= 0) savedVersions["media:${cursor.getLong(idCol)}"] else null
                    if (versions != null) {
                        val modified = cursor.getLong(modifiedCol).takeIf { it > 0 } ?: cursor.getLong(addedCol)
                        val generation = if (generationCol >= 0 && !cursor.isNull(generationCol)) {
                            cursor.getLong(generationCol)
                        } else null
                        if (version(cursor.getLong(sizeCol), modified, generation) in versions) backedUp++
                    }
                    total++
                    if (cursor.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) videos++
                    val bucket = if (bucketCol >= 0) {
                        cursor.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: "Device"
                    } else "Device"
                    albums[bucket] = (albums[bucket] ?: 0) + 1
                }
            }
        } catch (_: SecurityException) {
            return@withContext GalleryStats()
        }
        val topAlbums = albums.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }
        GalleryStats(totalCount = total, videoCount = videos, topAlbums = topAlbums, backedUpCount = backedUp)
    }

    suspend fun forEachPage(consume: suspend (List<GalleryItem>) -> Unit) = withContext(Dispatchers.IO) {
        var before = Long.MAX_VALUE
        while (true) {
            ensureActive()
            val page = queryPage(400, "_id", "_id < ?", listOf(before.toString()))
            if (page.isEmpty()) break
            consume(page)
            before = page.last().mediaId.removePrefix("media:").toLong()
        }
    }

    internal suspend fun loadCaptureDay(start: Long, end: Long): List<GalleryItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<GalleryItem>()
        var before = GalleryPageKey(end, Long.MIN_VALUE)
        while (true) {
            ensureActive()
            val page = loadCapturePage(before, 120, false, null, null)
            if (page.isEmpty()) break
            items += page.takeWhile { it.dateTakenMillis >= start }
            val last = page.last()
            if (last.dateTakenMillis < start) break
            before = last.pageKey()
        }
        items
    }

    internal fun loadCapturePage(
        before: GalleryPageKey?,
        limit: Int,
        videosOnly: Boolean,
        bucketName: String?,
        mediaRowIds: List<Long>?,
    ): List<GalleryItem> {
        // MediaStore only accepts column names for structured sorting. Query the two date
        // columns independently so the fallback to date_added still works across page boundaries.
        val taken = queryCaptureDateColumn(
            before, limit, videosOnly, bucketName, mediaRowIds,
            MediaStore.MediaColumns.DATE_TAKEN, "datetaken > 0", unitsInMillis = 1,
        )
        val added = queryCaptureDateColumn(
            before, limit, videosOnly, bucketName, mediaRowIds,
            MediaStore.MediaColumns.DATE_ADDED, "(datetaken IS NULL OR datetaken <= 0)", unitsInMillis = 1000,
        )
        return (taken + added).sortedWith(
            compareByDescending<GalleryItem> { it.dateTakenMillis }.thenByDescending { it.pageKey().mediaRowId },
        ).take(limit)
    }

    private fun queryCaptureDateColumn(
        before: GalleryPageKey?,
        limit: Int,
        videosOnly: Boolean,
        bucketName: String?,
        mediaRowIds: List<Long>?,
        dateColumn: String,
        datePredicate: String,
        unitsInMillis: Long,
    ): List<GalleryItem> {
        var selection = datePredicate
        val args = mutableListOf<String>()
        if (before != null) {
            val date = Math.floorDiv(before.captureMillis, unitsInMillis)
            if (before.captureMillis % unitsInMillis == 0L) {
                selection += " AND ($dateColumn < ? OR ($dateColumn = ? AND _id < ?))"
                args += listOf(date.toString(), date.toString(), before.mediaRowId.toString())
            } else {
                selection += " AND $dateColumn <= ?"
                args += date.toString()
            }
        }
        if (mediaRowIds != null) {
            selection += " AND _id IN (${mediaRowIds.joinToString(",") { "?" }})"
            args += mediaRowIds.map(Long::toString)
        }
        return queryPage(limit, "$dateColumn, _id", selection, args, videosOnly, bucketName)
    }

    private fun queryPage(
        limit: Int,
        sortColumns: String,
        predicate: String,
        predicateArgs: List<String>,
        videosOnly: Boolean = false,
        bucketName: String? = null,
    ): List<GalleryItem> {
        if (checkAccessLevel() == GalleryAccessLevel.NOT_GRANTED) return emptyList()

        val collection = MediaStore.Files.getContentUri("external")
        val projection = mutableListOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.Video.VideoColumns.DURATION,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )
        if (Build.VERSION.SDK_INT >= 30) {
            projection.add(MediaStore.MediaColumns.GENERATION_MODIFIED)
            projection.add(MediaStore.MediaColumns.GENERATION_ADDED)
            projection.add(MediaStore.MediaColumns.VOLUME_NAME)
        }
        val visibility = when {
            Build.VERSION.SDK_INT >= 30 -> " AND is_pending = 0 AND is_trashed = 0"
            Build.VERSION.SDK_INT >= 29 -> " AND is_pending = 0"
            else -> ""
        }
        val selectionBuilder = StringBuilder("$predicate AND _size > 0")
        val argsList = predicateArgs.toMutableList()
        val columns = sortColumns.split(", ")
        if (videosOnly) {
            selectionBuilder.append(" AND media_type = ?")
            argsList.add(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
        } else {
            selectionBuilder.append(" AND media_type IN (?, ?)")
            argsList.add(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString())
            argsList.add(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString())
        }
        if (bucketName != null) {
            selectionBuilder.append(" AND ${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?")
            argsList.add(bucketName)
        }
        selectionBuilder.append(visibility)
        val selection = selectionBuilder.toString()
        val selectionArgs = argsList.toTypedArray()
        val cursor = try {
            if (Build.VERSION.SDK_INT >= 30) {
                val args = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                    putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, columns.joinToString(", ") { "$it DESC" })
                    putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                }
                resolver.query(collection, projection.toTypedArray(), args, null)
            } else {
                resolver.query(
                    collection,
                    projection.toTypedArray(),
                    selection,
                    selectionArgs,
                    columns.joinToString(", ") { "$it DESC" },
                )
            }
        } catch (_: SecurityException) {
            return emptyList()
        }

        val results = mutableListOf<GalleryItem>()
        try {
            cursor?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val typeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED)
                val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val volumeCol = cursor.getColumnIndex("volume_name")
                val generationAddedCol = cursor.getColumnIndex("generation_added")
                val generationCol = cursor.getColumnIndex("generation_modified")
                val takenCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val durationCol = cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
                val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)

                while (cursor.moveToNext() && results.size < limit) {
                    val id = cursor.getLong(idCol)
                    val mediaType = cursor.getInt(typeCol)
                    val isVideo = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val contentUri = ContentUris.withAppendedId(
                        if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id,
                    )
                    val sizeBytes = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    if (sizeBytes <= 0L) continue

                    val displayName = cursor.getString(nameCol)
                        ?: if (isVideo) "VID_$id.mp4" else "IMG_$id.jpg"
                    val mimeType = cursor.getString(mimeCol)
                        ?: if (isVideo) "video/*" else "image/*"
                    val dateAddedSec = cursor.getLong(addedCol)
                    val dateModifiedSec = cursor.getLong(modifiedCol).takeIf { it > 0L } ?: dateAddedSec
                    val rawTaken = if (takenCol >= 0 && !cursor.isNull(takenCol)) cursor.getLong(takenCol) else 0L
                    val dateTakenMs = if (rawTaken > 0L) rawTaken else dateAddedSec * 1000L
                    val durationMs = if (isVideo && durationCol >= 0 && !cursor.isNull(durationCol)) {
                        cursor.getLong(durationCol).coerceAtLeast(0L)
                    } else 0L
                    val bucket = if (bucketCol >= 0) {
                        cursor.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: "Device"
                    } else "Device"

                    results += GalleryItem(
                        mediaId = "media:$id",
                        contentUri = contentUri.toString(),
                        displayName = displayName,
                        mimeType = mimeType,
                        isVideo = isVideo,
                        sizeBytes = sizeBytes,
                        dateTakenMillis = dateTakenMs,
                        dateModifiedSeconds = dateModifiedSec,
                        durationMillis = durationMs,
                        bucketName = bucket,
                        addedSeconds = dateAddedSec,
                        volume = if (volumeCol >= 0 && !cursor.isNull(volumeCol)) cursor.getString(volumeCol) else null,
                        generationAdded = if (generationAddedCol >= 0 && !cursor.isNull(generationAddedCol)) {
                            cursor.getLong(generationAddedCol)
                        } else null,
                        generation = if (generationCol >= 0 && !cursor.isNull(generationCol)) {
                            cursor.getLong(generationCol)
                        } else null,
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }

        return results
    }

    fun getCachedThumbnail(mediaId: String): ImageBitmap? = thumbnailCache.get(mediaId)

    suspend fun loadThumbnail(item: GalleryItem, targetPx: Int = 280): ImageBitmap? {
        thumbnailCache.get(item.mediaId)?.let { return it }
        return withContext(thumbnailDispatcher) {
            thumbnailCache.get(item.mediaId)?.let { return@withContext it }
            val uri = Uri.parse(item.contentUri)
            val bitmap = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resolver.loadThumbnail(uri, Size(targetPx, targetPx), null)
                } else {
                    loadLegacyThumbnail(item, targetPx)
                }
            }.getOrNull() ?: if (item.isVideo && Build.VERSION.SDK_INT >= 27) {
                // Some providers can open the video but do not return a thumbnail.
                runCatching {
                    val reader = android.media.MediaMetadataRetriever()
                    try {
                        reader.setDataSource(context, uri)
                        reader.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            targetPx, targetPx)
                    } finally {
                        reader.release()
                    }
                }.getOrNull()
            } else null
            bitmap?.asImageBitmap()?.also { thumbnailCache.put(item.mediaId, it) }
        }
    }

    suspend fun loadPreviewBitmap(item: GalleryItem, maxEdgePx: Int = 1280): ImageBitmap? =
        withContext(Dispatchers.IO) {
            if (item.isVideo) {
                return@withContext loadThumbnail(item, targetPx = 720)
            }
            val uri = Uri.parse(item.contentUri)
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, decodeOpts)?.asImageBitmap()
                }
            }.getOrNull() ?: loadThumbnail(item, targetPx = 512)
        }

    // Read the source album at upload creation, including rows queued before
    // album support. Never send a full directory or device storage path.
    fun uploadMetadata(item: QueueItemEntity): UploadMetadata {
        val uri = Uri.parse(requireNotNull(item.contentUri))
        val fields = arrayOf(MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        return resolver.query(uri, fields, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val millis = cursor.getLong(0).takeIf { it > 0L } ?: cursor.getLong(1) * 1000L
            val date = millis.takeIf { it > 0 }?.let {
                java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            }
            val album = cursor.getString(2)?.trim()?.takeIf { label ->
                label.length in 1..255 && label != "." && label != ".." &&
                    label.none { it == '/' || it == '\\' || it.code < 32 }
            }
            UploadMetadata(date, album)
        } ?: UploadMetadata(null, null)
    }

    fun checkVersion(item: QueueItemEntity) {
        val projection = mutableListOf("_size", "date_modified", "date_added")
        if (Build.VERSION.SDK_INT >= 30) projection.add(MediaStore.MediaColumns.GENERATION_MODIFIED)
        val current = resolver.query(Uri.parse(requireNotNull(item.contentUri)), projection.toTypedArray(),
            null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val modified = cursor.getLong(1).takeIf { it > 0 } ?: cursor.getLong(2)
            val gen = if (cursor.columnCount > 3 && !cursor.isNull(3)) cursor.getLong(3) else null
            version(cursor.getLong(0), modified, gen)
        }
        if (current != item.sourceVersion) throw TransferFailure("Media changed or access was lost. Refresh the gallery.")
    }

    fun open(item: QueueItemEntity, offset: Long): InputStream {
        checkVersion(item)
        val uri = Uri.parse(requireNotNull(item.contentUri))
        if (offset > 0L) {
            val pfd = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()
            if (pfd != null) {
                try {
                    val fis = FileInputStream(pfd.fileDescriptor)
                    fis.channel.position(offset)
                    return object : FilterInputStream(fis) {
                        override fun close() {
                            try {
                                super.close()
                            } finally {
                                runCatching { pfd.close() }
                            }
                        }
                    }
                } catch (_: Exception) {
                    runCatching { pfd.close() }
                }
            }
        }
        val stream = resolver.openInputStream(uri)
            ?: throw TransferFailure("Cannot open the selected media")
        try {
            var remaining = offset
            while (remaining > 0L) {
                val skipped = stream.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    if (stream.read() < 0) throw TransferFailure("Media ended before the resume offset")
                    remaining--
                }
            }
            return stream
        } catch (failure: Exception) {
            stream.close()
            throw failure
        }
    }

    /** Cache this digest on the versioned queue row only after the entire source was read. */
    suspend fun computeSha256(item: QueueItemEntity) = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var bytesRead = 0L
        open(item, 0).use { stream ->
            while (true) {
                ensureActive()
                val read = stream.read(buffer)
                if (read < 0) break
                bytesRead += read
                digest.update(buffer, 0, read)
            }
        }
        if (bytesRead != item.sizeBytes) throw TransferFailure("Media length changed. Refresh the gallery.")
        checkVersion(item)
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun loadLegacyThumbnail(item: GalleryItem, targetPx: Int): Bitmap? {
        val rawId = item.mediaId.removePrefix("media:").toLongOrNull() ?: return null
        return if (item.isVideo) {
            MediaStore.Video.Thumbnails.getThumbnail(
                resolver,
                rawId,
                MediaStore.Video.Thumbnails.MINI_KIND,
                null,
            )
        } else {
            val uri = Uri.parse(item.contentUri)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    }

    private fun computeSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        var w = width
        var h = height
        while (w / 2 >= maxEdge || h / 2 >= maxEdge) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample
    }

    fun prepareDelete(items: List<GalleryItem>): DeleteOutcome {
        val uris = items.filter { !it.isSample }.map { Uri.parse(it.contentUri) }
        if (uris.isEmpty()) return DeleteOutcome.Failed("No device items selected to delete.")
        if (Build.VERSION.SDK_INT >= 30) {
            return try {
                val pending = MediaStore.createDeleteRequest(resolver, uris)
                DeleteOutcome.NeedsConsent(pending.intentSender, uris)
            } catch (e: SecurityException) {
                DeleteOutcome.Failed(e.message ?: "Permission required to delete this item.")
            }
        }
        return deleteLegacyUris(uris)
    }

    fun retryDeleteAfterConsent(uris: List<Uri>): DeleteOutcome = deleteLegacyUris(uris)

    private fun deleteLegacyUris(uris: List<Uri>): DeleteOutcome {
        var deleted = 0
        for (idx in uris.indices) {
            val uri = uris[idx]
            try {
                deleted += resolver.delete(uri, null, null)
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                    return DeleteOutcome.NeedsConsent(
                        e.userAction.actionIntent.intentSender,
                        uris.subList(idx, uris.size),
                    )
                }
                return DeleteOutcome.Failed("Permission denied while deleting media.")
            }
        }
        return if (deleted > 0) DeleteOutcome.Deleted(deleted) else DeleteOutcome.Failed("Could not delete the selected media.")
    }
}

internal class MediaStorePagingSource(
    private val source: MediaStoreGallerySource,
    private val videosOnly: Boolean = false,
    private val bucketName: String? = null,
    private val savedVersions: SavedMediaVersions = emptyMap(),
    private val backedUp: Boolean? = null,
) : PagingSource<GalleryPageKey, GalleryItem>() {
    // Keep sparse Backed up queries indexed when the candidates fit safely within SQLite's bind limit.
    private val mediaRowIds = if (backedUp == true && savedVersions.size <= 500) {
        savedVersions.keys.mapNotNull { it.removePrefix("media:").toLongOrNull() }
    } else null

    override fun getRefreshKey(state: PagingState<GalleryPageKey, GalleryItem>): GalleryPageKey? = null

    override suspend fun load(params: LoadParams<GalleryPageKey>): LoadResult<GalleryPageKey, GalleryItem> =
        withContext(Dispatchers.IO) {
            try {
                val size = params.loadSize
                var before = params.key
                val items = ArrayList<GalleryItem>(size)
                while (items.size < size && mediaRowIds?.isEmpty() != true) {
                    ensureActive()
                    val page = source.loadCapturePage(before, size, videosOnly, bucketName, mediaRowIds)
                    if (page.isEmpty()) break
                    for (item in page) {
                        val isSaved = savedVersions[item.mediaId]?.contains(item.sourceVersion) == true
                        if (backedUp == null || backedUp == isSaved) items += item
                        if (items.size == size) break
                    }
                    if (page.size < size) break
                    before = page.last().pageKey()
                }
                LoadResult.Page(
                    data = items,
                    prevKey = null,
                    nextKey = items.lastOrNull()?.takeIf { items.size == size }?.pageKey(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoadResult.Error(e)
            }
        }
}
