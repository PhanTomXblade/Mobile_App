package com.backup.mobile.wire

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * PROVISIONAL wire models for the second half of pairing (exchange the approved request for a device token).
 * They are not in contracts/src/wire.ts or the shared fixtures yet; add them there (Zod + fixtures) before the
 * Windows connector implements the endpoint, then delete this note.
 */
@Serializable
data class PairingExchangeRequest(
    @SerialName("exchange_secret") val exchangeSecret: String,
)

@Serializable
data class PairingExchangeResult(
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_token") val deviceToken: String,
    @SerialName("pc_name") val pcName: String,
    @SerialName("destination_id") val destinationId: String,
) {
    init {
        requireId(deviceId, "device_id")
        require(deviceToken.length in 32..512) { "device_token length" }
        require(pcName.length in 1..64) { "pc_name length" }
        requireId(destinationId, "destination_id")
    }
}
