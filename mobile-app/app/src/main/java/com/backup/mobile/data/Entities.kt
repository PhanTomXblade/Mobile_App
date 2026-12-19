package com.backup.mobile.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.backup.mobile.pairing.PinnedTls

/** One row per (target, media item, source version). Room is authoritative for phone state. */
@Entity(
    tableName = "queue_items",
    indices = [
        Index(value = ["target_id", "media_id", "source_version"], unique = true),
        Index(value = ["target_id", "phase"]),
        Index(value = ["target_id", "receipt_id"]),
    ],
)
data class QueueItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "target_id") val targetId: String,
    @ColumnInfo(name = "media_id") val mediaId: String,
    @ColumnInfo(name = "source_version") val sourceVersion: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    val phase: String,
    @ColumnInfo(name = "source_sha256") val sourceSha256: String? = null,
    @ColumnInfo(name = "create_key") val createKey: String,
    @ColumnInfo(name = "commit_key") val commitKey: String,
    @ColumnInfo(name = "upload_id") val uploadId: String? = null,
    @ColumnInfo(name = "offset_hint") val offsetHint: Long = 0,
    @ColumnInfo(name = "sealed_version") val sealedVersion: String? = null,
    @ColumnInfo(name = "block_reason") val blockReason: String? = null,
    @ColumnInfo(name = "content_uri") val contentUri: String? = null,
    @ColumnInfo(name = "receipt_id") val receiptId: String? = null,
    @ColumnInfo(defaultValue = "0") val automatic: Boolean = false,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * One trusted PC. The auth token is NOT stored here: it lives encrypted
 * under an Android Keystore key (see pairing/TokenVault). [certSha256] is the pinned leaf-certificate digest.
 */
@Entity(tableName = "paired_pc")
data class PairedPcEntity(
    @PrimaryKey @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "pc_name") val pcName: String,
    val host: String,
    val port: Int,
    @ColumnInfo(name = "cert_sha256") val certSha256: String,
    @ColumnInfo(name = "destination_id") val destinationId: String,
    @ColumnInfo(name = "paired_at") val pairedAt: Long,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long? = null,
) {
    // Bind each queue and imported receipt to this PC, account and approved destination.
    val targetId: String get() = PinnedTls.sha256Hex(
        "$certSha256:${deviceId.length}:$deviceId:$destinationId".toByteArray(),
    )
}

/** Receipt-backed outcome. Unique receipt id means a replayed receipt cannot add a second entry. */
@Entity(
    tableName = "history",
    indices = [
        Index(value = ["target_id", "receipt_id"], unique = true),
        Index(value = ["target_id", "sha256", "size_bytes"]),
    ],
)
data class HistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "receipt_id") val receiptId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "destination_label") val destinationLabel: String,
    val outcome: String,
    @ColumnInfo(name = "target_id") val targetId: String? = null,
    val sha256: String? = null,
    @ColumnInfo(name = "receipt_json") val receiptJson: String? = null,
    @ColumnInfo(name = "completed_at") val completedAt: Long,
)
