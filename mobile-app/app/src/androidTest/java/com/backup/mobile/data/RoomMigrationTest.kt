package com.backup.mobile.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RoomMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val name = "migration-regression.db"

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, AppDatabase::class.java)

    @Test
    fun legacyRowsSurviveUpgradeWithoutCountingAsRealBackups() = runBlocking {
        helper.createDatabase(name, 1).use { legacy ->
            legacy.execSQL("""
                INSERT INTO queue_items
                (target_id,media_id,source_version,display_name,size_bytes,phase,create_key,commit_key,offset_hint,updated_at)
                VALUES ('pc-1','media:1','version','photo.jpg',4294967296,'UPLOADING','create','commit',1234567,1)
            """)
            legacy.execSQL("""
                INSERT INTO history
                (receipt_id,display_name,size_bytes,destination_label,outcome,completed_at)
                VALUES ('simulated','photo.jpg',4294967296,'Home PC','SAVED',1)
            """)
        }
        helper.runMigrationsAndValidate(name, 2, true, AppDatabase.MIGRATION_1_2).use { v2 ->
            v2.execSQL("""
                INSERT INTO paired_pc (device_id,pc_name,host,port,cert_sha256,destination_id,paired_at)
                VALUES ('phone','PC','127.0.0.1',4321,'pin','dest',2)
            """)
        }
        helper.runMigrationsAndValidate(name, 3, true).close()
        helper.runMigrationsAndValidate(name, 4, true).close()
        helper.runMigrationsAndValidate(name, 5, true).close()
        val db = Room.databaseBuilder(instrumentation.targetContext, AppDatabase::class.java, name).build()
        try {
            val row = db.queueDao().observeAll().first().single()
            assertEquals(4294967296L, row.sizeBytes)
            assertEquals(1234567L, row.offsetHint)
            assertEquals("phone", db.pairedPcDao().current()?.deviceId)
            assertEquals("simulated", db.historyDao().observeAll().first().single().receiptId)
            val repo = BackupRepository(db)
            assertTrue(repo.queue.first().isEmpty())
            assertTrue(repo.history.first().isEmpty())
        } finally {
            db.close()
        }
    }
}
