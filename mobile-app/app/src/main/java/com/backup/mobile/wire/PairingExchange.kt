package com.backup.mobile.wire

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PairingExchangeRequest(
    @SerialName("request_id") val requestId: String,
    @SerialName("exchange_secret") val exchangeSecret: String,
) {
    init {
        requireId(requestId, "request_id")
        require(exchangeSecret.length in 16..256) { "exchange_secret length" }
    }
}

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

@Serializable
data class HealthResponse(
    @SerialName("device_id") val deviceId: String,
    @SerialName("destination_id") val destinationId: String,
    @SerialName("pc_name") val pcName: String,
) {
    init {
        requireId(deviceId, "device_id")
        requireId(destinationId, "destination_id")
        require(pcName.length in 1..64) { "pc_name length" }
    }
}
