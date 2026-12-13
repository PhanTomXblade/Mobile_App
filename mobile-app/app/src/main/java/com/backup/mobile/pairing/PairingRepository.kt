package com.backup.mobile.pairing

import androidx.room.withTransaction
import com.backup.mobile.data.AppDatabase
import com.backup.mobile.data.PairedPcEntity
import com.backup.mobile.wire.PairingRequestResponse
import kotlinx.coroutines.flow.Flow

/**
 * Pairing flow: scan -> request -> wait for approval on the PC -> exchange -> persist.
 * One PC at a time: pairing again replaces the previous PC and deletes its token.
 */
class PairingRepository(
    private val db: AppDatabase,
    private val tokens: TokenStore,
    private val client: PairingClient,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    val pairedPc: Flow<PairedPcEntity?> = db.pairedPcDao().observe()

    suspend fun pair(
        qr: PairingQr,
        deviceName: String,
        clientVersion: String,
        onWaitingForApproval: (PairingRequestResponse) -> Unit,
    ): PairedPcEntity {
        val pending = client.requestPairing(qr, deviceName, clientVersion)
        onWaitingForApproval(pending)
        val device = client.awaitApproval(qr, pending)

        val previous = db.pairedPcDao().current()
        val entity = PairedPcEntity(
            deviceId = device.result.deviceId,
            pcName = device.result.pcName,
            host = device.host,
            port = device.port,
            certSha256 = device.certSha256,
            destinationId = device.result.destinationId,
            pairedAt = clock(),
        )
        // Token first: a row without a token is useless, a token without a row is harmless.
        tokens.save(entity.deviceId, device.result.deviceToken)
        try {
            db.withTransaction {
                db.pairedPcDao().deleteAll()
                db.pairedPcDao().upsert(entity)
            }
        } catch (e: Exception) {
            tokens.delete(entity.deviceId)
            throw e
        }
        if (previous != null && previous.deviceId != entity.deviceId) tokens.delete(previous.deviceId)
        return entity
    }

    /** Forget this PC locally. The PC owner should also remove the phone in the tray app. */
    suspend fun unpair() {
        val current = db.pairedPcDao().current() ?: return
        db.pairedPcDao().deleteAll()
        tokens.delete(current.deviceId)
    }

    suspend fun checkConnection(): Reachability {
        val pc = db.pairedPcDao().current() ?: return Reachability.UNREACHABLE
        val token = tokens.load(pc.deviceId) ?: return Reachability.REVOKED_BY_PC
        val result = client.checkReachable(pc.host, pc.port, pc.certSha256, token)
        if (result == Reachability.REACHABLE) db.pairedPcDao().touch(pc.deviceId, clock())
        return result
    }
}
