package com.backup.mobile.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.backup.mobile.domain.Phase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupWorkIntegrationTest {
    @Test
    fun workRequestsPolicyChecksAndCommitCancelProtection() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val work = BackupWork(context)
        val manager = WorkManager.getInstance(context)
        val dbName = "work-test-${System.nanoTime()}.db"
        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
        val originalMode = work.prefs.getString("upload_mode", null)
        val originalTarget = work.prefs.getString("auto_target", null)
        val originalWifi = work.prefs.getBoolean("wifi_only", true)
        val originalCharging = work.prefs.getBoolean("charging_only", false)
        try {
            for (mode in UploadMode.entries) {
                work.uploadMode = mode
                val reopened = BackupWork(context)
                assertEquals(mode, reopened.uploadMode)
                if (mode.slots != null) assertEquals(mode.slots, reopened.uploadLimit())
                else assertTrue(reopened.uploadLimit() in 1..6)
            }
            // Policy check surfaces actionable offline/waiting reasons when charging is required on battery.
            work.prefs.edit().putBoolean("wifi_only", false).putBoolean("charging_only", true).apply()
            val chargingResult = runCatching { work.checkPolicy() }
            if (chargingResult.isFailure) {
                assertTrue(chargingResult.exceptionOrNull() is PcOfflineException)
            }

            // Enqueue & cancel periodic automatic scan work and one-time user-initiated transfer work.
            work.prefs.edit().putBoolean("charging_only", false).putString("auto_target", "pc-test").apply()
            assertTrue(work.autoEnabled("pc-test"))
            assertFalse(work.autoEnabled("other-pc"))
            work.setAuto(dbName, true)
            assertTrue(BackupWork(context).autoEnabled(dbName))
            assertTrue(work.autoEnabled("pc-test"))
            work.setAuto(dbName, false)
            assertFalse(work.autoEnabled(dbName))
            assertTrue(work.autoEnabled("pc-test"))
            work.snapshotGenerations()

            work.scheduleAuto(true)
            val scanInfos = manager.getWorkInfosForUniqueWork("backup-scan").get()
            assertTrue(scanInfos.isNotEmpty())
            assertTrue(scanInfos.any { it.state != WorkInfo.State.CANCELLED })

            work.scheduleAuto(false)
            val cancelledScan = manager.getWorkInfosForUniqueWork("backup-scan").get()
            assertTrue(cancelledScan.all { it.state == WorkInfo.State.CANCELLED })

            work.request(userInitiated = true, scan = false, replace = true)
            val queueInfos = manager.getWorkInfosForUniqueWork("backup-queue").get()
            assertTrue(queueInfos.isNotEmpty())
            manager.cancelUniqueWork("backup-queue").result.get()

            // Verify cancel protection during CHECKING_SAVED_FILE and COMMITTING phases.
            val pc = PairedPcEntity(
                deviceId = "dev-1",
                pcName = "Test PC",
                host = "127.0.0.1",
                port = 8443,
                certSha256 = "pin",
                destinationId = "dest-1",
                pairedAt = 1L,
            )
            db.pairedPcDao().upsert(pc)
            val repo = BackupRepository(db)
            val item = GalleryItem(
                mediaId = "media:999",
                contentUri = "content://media/external/images/media/999",
                displayName = "committing.jpg",
                mimeType = "image/jpeg",
                isVideo = false,
                sizeBytes = 1024L,
                dateTakenMillis = 1_700_000_000_000L,
                dateModifiedSeconds = 1_700_000_000L,
                durationMillis = 0L,
                bucketName = "Camera",
            )
            repo.enqueue(pc.targetId, listOf(item), automatic = false)
            val row = repo.queue.first().single()
            db.queueDao().update(row.copy(phase = Phase.CHECKING_SAVED_FILE.name))
            assertEquals(CancelResult.CHECKING_FINAL_RESULT, repo.cancel(row.id))

            val updated = db.queueDao().get(row.id)!!
            db.queueDao().update(updated.copy(phase = Phase.COMMITTING.name))
            assertEquals(CancelResult.CHECKING_FINAL_RESULT, repo.cancel(row.id))
        } finally {
            manager.cancelUniqueWork("backup-scan").result.get()
            manager.cancelUniqueWork("backup-queue").result.get()
            work.prefs.edit().apply {
                if (originalTarget == null) remove("auto_target") else putString("auto_target", originalTarget)
                remove("auto:$dbName")
                remove("cutoff:$dbName")
                work.prefs.all.keys.filter { it.startsWith("baseline:$dbName:") }.forEach { remove(it) }
                putString("upload_mode", originalMode)
                putBoolean("wifi_only", originalWifi)
                putBoolean("charging_only", originalCharging)
            }.apply()
            db.close()
            context.deleteDatabase(dbName)
        }
    }
}
