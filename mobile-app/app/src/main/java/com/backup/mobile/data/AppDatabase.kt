package com.backup.mobile.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface QueueDao {
    @Query("SELECT * FROM queue_items ORDER BY id")
    fun observeAll(): Flow<List<QueueItemEntity>>

    @Query("SELECT * FROM queue_items WHERE id = :id")
    suspend fun get(id: Long): QueueItemEntity?

    @Query("SELECT * FROM queue_items WHERE phase = 'QUEUED' ORDER BY id LIMIT :limit")
    suspend fun nextQueued(limit: Int): List<QueueItemEntity>

    /** Ignored when the same (target, media, version) row already exists: a version is queued once. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: QueueItemEntity): Long

    @Query("UPDATE queue_items SET phase = :phase, block_reason = :reason, updated_at = :now WHERE id = :id")
    suspend fun setPhase(id: Long, phase: String, reason: String? = null, now: Long)

    @Query("UPDATE queue_items SET offset_hint = :offset, updated_at = :now WHERE id = :id")
    suspend fun setOffset(id: Long, offset: Long, now: Long)

    @Query(
        "UPDATE queue_items SET phase = 'PAUSED', block_reason = :reason, updated_at = :now " +
            "WHERE id = :id AND phase IN ('QUEUED', 'UPLOADING', 'WAITING_FOR_PC')",
    )
    suspend fun pauseIfAllowed(id: Long, reason: String?, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'PAUSED', block_reason = :reason, updated_at = :now " +
            "WHERE phase IN ('QUEUED', 'UPLOADING', 'WAITING_FOR_PC')",
    )
    suspend fun pauseAllAllowed(reason: String?, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'QUEUED', block_reason = NULL, updated_at = :now " +
            "WHERE id = :id AND phase IN ('PAUSED', 'WAITING_FOR_PC', 'FAILED')",
    )
    suspend fun resumeIfAllowed(id: Long, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'QUEUED', block_reason = NULL, updated_at = :now " +
            "WHERE phase IN ('PAUSED', 'WAITING_FOR_PC')",
    )
    suspend fun resumeAllPaused(now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'QUEUED', block_reason = NULL, updated_at = :now " +
            "WHERE phase = 'FAILED'",
    )
    suspend fun retryAllFailed(now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'PAUSED', block_reason = 'Interrupted by restart — tap Resume', updated_at = :now " +
            "WHERE phase = 'UPLOADING'",
    )
    suspend fun recoverInterruptedUploads(now: Long): Int

    @Query(
        "DELETE FROM queue_items WHERE id = :id " +
            "AND phase IN ('QUEUED','PAUSED','FAILED','WAITING_FOR_PC','UPLOADING')",
    )
    suspend fun deleteIfPending(id: Long): Int
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY completed_at DESC")
    fun observeAll(): Flow<List<HistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: HistoryEntity): Long
}

@Dao
interface PairedPcDao {
    @Query("SELECT * FROM paired_pc ORDER BY paired_at DESC LIMIT 1")
    fun observe(): Flow<PairedPcEntity?>

    @Query("SELECT * FROM paired_pc ORDER BY paired_at DESC LIMIT 1")
    suspend fun current(): PairedPcEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pc: PairedPcEntity)

    @Query("UPDATE paired_pc SET last_seen_at = :now WHERE device_id = :deviceId")
    suspend fun touch(deviceId: String, now: Long)

    @Query("DELETE FROM paired_pc")
    suspend fun deleteAll()
}

@Database(
    entities = [QueueItemEntity::class, HistoryEntity::class, PairedPcEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun queueDao(): QueueDao
    abstract fun historyDao(): HistoryDao
    abstract fun pairedPcDao(): PairedPcDao

    companion object {
        /** v1 -> v2: adds the paired PC table. Queue and history rows are untouched. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `paired_pc` (`device_id` TEXT NOT NULL, `pc_name` TEXT NOT NULL, " +
                        "`host` TEXT NOT NULL, `port` INTEGER NOT NULL, `cert_sha256` TEXT NOT NULL, " +
                        "`destination_id` TEXT NOT NULL, `paired_at` INTEGER NOT NULL, `last_seen_at` INTEGER, " +
                        "PRIMARY KEY(`device_id`))",
                )
            }
        }
    }
}
