package com.backup.mobile.pairing

import androidx.room.withTransaction
import com.backup.mobile.data.AppDatabase
import com.backup.mobile.data.PairedPcEntity
import com.backup.mobile.wire.PairingRequestResponse
import kotlinx.coroutines.flow.Flow

/**
 * Pairing flow: scan -> request -> wait for approval on the PC -> exchange -> persist.
 * Re-pair only the matching pinned PC. Other PCs retain their own tokens and queues.
 */
class PairingRepository(
    private val db: AppDatabase,
    private val tokens: TokenStore,
    private val client: PairingClient,
    private val discovery: LanDiscovery? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    val pairedPc: Flow<PairedPcEntity?> = db.pairedPcDao().observe()

    suspend fun pair(
        qr: PairingQr,
        deviceName: String,
        clientVersion: String,
        onWaitingForApproval: (PairingRequestResponse) -> Unit,
    ): PairedPcEntity {
        var address = qr
        val pending = try {
            client.requestPairing(qr, deviceName, clientVersion)
        } catch (failure: PairingException) {
            if (failure.kind != PairingFailure.UNREACHABLE && failure.kind != PairingFailure.CERT_MISMATCH) throw failure
            val (host, port) = discovery?.find(qr.fingerprint) ?: throw failure
            address = qr.copy(host = host, port = port)
            client.requestPairing(address, deviceName, clientVersion)
        }
        onWaitingForApproval(pending)
        val device = client.awaitApproval(address, pending)

        val dao = db.pairedPcDao()
        val previous = dao.all().firstOrNull { it.certSha256 == device.certSha256 }
        // A different connector cannot choose an ID that overwrites another PC's vault entry.
        check(dao.find(device.result.deviceId)?.certSha256.let { it == null || it == device.certSha256 })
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
                if (previous != null) dao.remove(previous.deviceId, previous.pairedAt)
                dao.upsert(entity)
            }
        } catch (e: Exception) {
            tokens.delete(entity.deviceId)
            throw e
        }
        if (previous != null && previous.deviceId != entity.deviceId) tokens.delete(previous.deviceId)
        return entity
    }

    /** Forget this PC locally. The PC owner should also remove the phone in the tray app. */
    suspend fun unpair(pc: PairedPcEntity) {
        if (db.pairedPcDao().remove(pc.deviceId, pc.pairedAt) > 0) tokens.delete(pc.deviceId)
    }

    suspend fun checkConnection(): Reachability =
        db.pairedPcDao().current()?.let { checkConnection(it) } ?: Reachability.UNREACHABLE

    suspend fun checkConnection(pc: PairedPcEntity): Reachability {
        if (db.pairedPcDao().find(pc.deviceId)?.targetId != pc.targetId) return Reachability.REVOKED_BY_PC
        val token = tokens.load(pc.deviceId) ?: return Reachability.REVOKED_BY_PC
        var result = client.checkReachable(pc.host, pc.port, pc.certSha256, token)
        if (result == Reachability.REACHABLE) {
            db.pairedPcDao().touch(pc.deviceId, clock())
        } else if (result == Reachability.CERT_CHANGED || result == Reachability.UNREACHABLE) {
            val (host, port) = discovery?.find(pc.certSha256) ?: return result
            result = client.checkReachable(host, port, pc.certSha256, token)
            if (result == Reachability.REACHABLE) db.withTransaction {
                if (db.pairedPcDao().find(pc.deviceId) == pc) {
                    db.pairedPcDao().upsert(pc.copy(host = host, port = port, lastSeenAt = clock()))
                }
            }
        }
        return result
    }
}
