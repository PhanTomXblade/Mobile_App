package com.backup.mobile.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Room
import androidx.room.Update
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

    @Query("""
        SELECT * FROM queue_items
        WHERE target_id = :target AND phase IN
        ('CHECKING_SAVED_FILE','COMMITTING','UPLOADING','WAITING_FOR_PC','QUEUED')
        ORDER BY CASE phase WHEN 'COMMITTING' THEN 0 WHEN 'CHECKING_SAVED_FILE' THEN 1 ELSE 2 END,
                 automatic, id LIMIT :limit
    """)
    suspend fun nextQueued(target: String, limit: Int): List<QueueItemEntity>

    @Query("SELECT * FROM queue_items WHERE target_id = :target AND phase = 'CANCELLED' AND upload_id IS NOT NULL")
    suspend fun cancelled(target: String): List<QueueItemEntity>

    @Query("UPDATE queue_items SET upload_id = NULL WHERE id = :id AND phase = 'CANCELLED' AND upload_id = :upload")
    suspend fun clearCancelledUpload(id: Long, upload: String)

    @Query("SELECT * FROM queue_items WHERE target_id = :target AND media_id = :media AND source_version = :version")
    suspend fun find(target: String, media: String, version: String): QueueItemEntity?

    @Update
    suspend fun update(item: QueueItemEntity)

    @Query("SELECT * FROM queue_items WHERE target_id = :target AND receipt_id = :receiptId")
    suspend fun savedWith(target: String, receiptId: String): List<QueueItemEntity>

    /** Ignored when the same (target, media, version) row already exists: a version is queued once. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: QueueItemEntity): Long

    @Query(
        "UPDATE queue_items SET phase = 'PAUSED', block_reason = :reason, updated_at = :now " +
            "WHERE id = :id AND phase IN ('QUEUED', 'UPLOADING', 'WAITING_FOR_PC')",
    )
    suspend fun pauseIfAllowed(id: Long, reason: String?, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'PAUSED', block_reason = :reason, updated_at = :now " +
            "WHERE target_id = :target AND phase IN ('QUEUED', 'UPLOADING', 'WAITING_FOR_PC')",
    )
    suspend fun pauseAllAllowed(target: String, reason: String?, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'QUEUED', block_reason = NULL, updated_at = :now " +
            "WHERE id = :id AND phase IN ('PAUSED', 'WAITING_FOR_PC', 'FAILED')",
    )
    suspend fun resumeIfAllowed(id: Long, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'QUEUED', block_reason = NULL, updated_at = :now " +
            "WHERE target_id = :target AND phase IN ('PAUSED', 'WAITING_FOR_PC')",
    )
    suspend fun resumeAllPaused(target: String, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'QUEUED', block_reason = NULL, updated_at = :now " +
            "WHERE target_id = :target AND phase = 'FAILED'",
    )
    suspend fun retryAllFailed(target: String, now: Long): Int

    @Query(
        "UPDATE queue_items SET offset_hint = :offset, updated_at = :now " +
            "WHERE id = :id AND phase = 'PAUSED' AND offset_hint < :offset",
    )
    suspend fun savePausedOffset(id: Long, offset: Long, now: Long): Int

    @Query(
        "UPDATE queue_items SET phase = 'CANCELLED', updated_at = :now " +
            "WHERE target_id = :target AND phase IN ('QUEUED', 'UPLOADING', 'PAUSED', 'WAITING_FOR_PC', 'FAILED')",
    )
    suspend fun cancelAllAllowed(target: String, now: Long): Int

    @Query(
        "SELECT COUNT(*) FROM queue_items " +
            "WHERE target_id = :target AND phase IN ('CHECKING_SAVED_FILE', 'COMMITTING')",
    )
    suspend fun countFinalizing(target: String): Int

    @Query("""
        UPDATE queue_items SET phase = 'PAUSED', block_reason = 'Automatic backup settings changed'
        WHERE target_id = :target AND automatic = 1 AND phase IN ('QUEUED','UPLOADING','WAITING_FOR_PC')
    """)
    suspend fun pauseAutomatic(target: String)

    @Query("DELETE FROM queue_items WHERE target_id = :target")
    suspend fun deleteForTarget(target: String)
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY completed_at DESC")
    fun observeAll(): Flow<List<HistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: HistoryEntity): Long

    @Query("SELECT * FROM history WHERE target_id = :target AND sha256 = :sha AND size_bytes = :size LIMIT 1")
    suspend fun matching(target: String, sha: String, size: Long): HistoryEntity?

    @Query("UPDATE history SET outcome = 'RETIRED', sha256 = NULL WHERE target_id = :target AND receipt_id = :id")
    suspend fun retire(target: String, id: String)

    @Query("SELECT EXISTS(SELECT 1 FROM history WHERE target_id = :target AND size_bytes = :size)")
    suspend fun hasMatchingSize(target: String, size: Long): Boolean

    @Query("DELETE FROM history WHERE target_id = :target")
    suspend fun deleteForTarget(target: String)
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

    @Query("SELECT * FROM paired_pc ORDER BY paired_at DESC, device_id")
    fun observeAll(): Flow<List<PairedPcEntity>>

    @Query("SELECT * FROM paired_pc ORDER BY paired_at DESC, device_id")
    suspend fun all(): List<PairedPcEntity>

    @Query("SELECT * FROM paired_pc WHERE device_id = :id")
    suspend fun find(id: String): PairedPcEntity?

    @Query("DELETE FROM paired_pc WHERE device_id = :id AND paired_at = :pairedAt")
    suspend fun remove(id: String, pairedAt: Long): Int
}

@Database(
    entities = [QueueItemEntity::class, HistoryEntity::class, PairedPcEntity::class],
    version = 5,
    autoMigrations = [
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
    ],
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun queueDao(): QueueDao
    abstract fun historyDao(): HistoryDao
    abstract fun pairedPcDao(): PairedPcDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun open(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "backup.db")
                .addMigrations(MIGRATION_1_2)
                .build()
                .also { instance = it }
        }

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
