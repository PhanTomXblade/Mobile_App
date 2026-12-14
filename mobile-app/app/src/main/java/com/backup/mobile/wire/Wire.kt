@file:UseSerializers(StrictLongSerializer::class)

package com.backup.mobile.wire

import java.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Wire models for /api/mobile/v2 (spec Rev 1.2 pp. 12-13). Mirrors contracts/src/wire.ts. */

/** Rejects quoted numeric strings ("10") and decimals (1.5) so Kotlin matches Zod's strict int(). */
object StrictLongSerializer : KSerializer<Long> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("StrictLong", PrimitiveKind.LONG)

    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)

    override fun deserialize(decoder: Decoder): Long {
        if (decoder is JsonDecoder) {
            val el = decoder.decodeJsonElement()
            if (el !is JsonPrimitive || el.isString) {
                throw SerializationException("Expected unquoted integer, got $el")
            }
            return el.content.toLongOrNull()
                ?: throw SerializationException("Expected integer, got ${el.content}")
        }
        return decoder.decodeLong()
    }
}

/** Largest byte count both Kotlin Long and a JS Number represent exactly. */
const val MAX_SAFE_BYTES: Long = 9_007_199_254_740_991L

private val SHA256_RE = Regex("^[0-9a-f]{64}$")
private val UTC_RE = Regex("""\d{4}-\d\d-\d\dT(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z""")

internal fun requireSha256(v: String, field: String) =
    require(SHA256_RE.matches(v)) { "$field must be 64 lowercase hex digits" }

internal fun requireBytes(v: Long, field: String) =
    require(v in 0..MAX_SAFE_BYTES) { "$field out of range" }

internal fun requireId(v: String, field: String) =
    require(v.length in 1..128) { "$field length" }

internal fun requireUtc(v: String, field: String) {
    require(UTC_RE.matches(v)) { "$field must be UTC" }
    try {
        Instant.parse(v)
    } catch (e: java.time.DateTimeException) {
        throw IllegalArgumentException("$field is not a UTC timestamp", e)
    }
}

@Serializable
data class ErrorResponse(val error: String) {
    init {
        require(error.length in 1..128) { "error length" }
    }
}

@Serializable
data class PairingRequest(
    val nonce: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("client_version") val clientVersion: String,
) {
    init {
        require(nonce.length in 16..256) { "nonce length" }
        require(deviceName.length in 1..64) { "device_name length" }
        require(clientVersion.length in 1..32) { "client_version length" }
    }
}

@Serializable
data class PairingRequestResponse(
    @SerialName("request_id") val requestId: String,
    @SerialName("exchange_secret") val exchangeSecret: String,
    @SerialName("expires_at") val expiresAt: String,
) {
    init {
        requireId(requestId, "request_id")
        require(exchangeSecret.length in 16..256) { "exchange_secret length" }
        requireUtc(expiresAt, "expires_at")
    }
}

@Serializable
enum class UploadState {
    RECEIVING, SEALED, HASH_PENDING, HASHING, HASH_READY, COMMITTING, COMMITTED, FAILED, EXPIRED
}

@Serializable
data class UploadStatus(
    @SerialName("upload_id") val uploadId: String,
    val state: UploadState,
    @SerialName("destination_id") val destinationId: String,
    @SerialName("upload_length") val uploadLength: Long,
    @SerialName("durable_offset") val durableOffset: Long,
    @SerialName("sealed_version") val sealedVersion: String? = null,
    @SerialName("receipt_id") val receiptId: String? = null,
    @SerialName("operation_id") val operationId: String? = null,
    val error: String? = null,
) {
    init {
        requireId(uploadId, "upload_id")
        requireId(destinationId, "destination_id")
        requireBytes(uploadLength, "upload_length")
        requireBytes(durableOffset, "durable_offset")
        require(durableOffset <= uploadLength) { "durable_offset exceeds upload_length" }
        sealedVersion?.let { requireId(it, "sealed_version") }
        receiptId?.let { requireId(it, "receipt_id") }
        operationId?.let { requireId(it, "operation_id") }
        require(error == null || error.length <= 128) { "error length" }
        when (state) {
            UploadState.RECEIVING -> require(sealedVersion == null) { "receiving upload is already sealed" }
            UploadState.FAILED, UploadState.EXPIRED -> Unit
            else -> require(sealedVersion != null && durableOffset == uploadLength) {
                "sealed uploads require a version and all bytes"
            }
        }
        if (state == UploadState.COMMITTED) {
            require(receiptId != null && operationId != null && error == null) { "inconsistent commit result" }
        } else {
            require(receiptId == null) { "receipt before commit" }
        }
    }
}

/** HASH_READY never means "Backed up": only a matching durable receipt does. */
@Serializable
data class DigestResponse(
    @SerialName("upload_id") val uploadId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("destination_id") val destinationId: String,
    @SerialName("sealed_version") val sealedVersion: String,
    val algorithm: String,
    @SerialName("byte_length") val byteLength: Long,
    val sha256: String,
) {
    init {
        requireId(uploadId, "upload_id")
        requireId(deviceId, "device_id")
        requireId(destinationId, "destination_id")
        requireId(sealedVersion, "sealed_version")
        require(algorithm == "sha256") { "algorithm" }
        requireBytes(byteLength, "byte_length")
        requireSha256(sha256, "sha256")
    }
}

@Serializable
data class CommitRequest(
    @SerialName("destination_id") val destinationId: String,
    @SerialName("sealed_version") val sealedVersion: String,
    @SerialName("source_sha256") val sourceSha256: String,
    @SerialName("byte_length") val byteLength: Long,
) {
    init {
        requireId(destinationId, "destination_id")
        requireId(sealedVersion, "sealed_version")
        requireSha256(sourceSha256, "source_sha256")
        requireBytes(byteLength, "byte_length")
    }
}

@Serializable
data class Receipt(
    @SerialName("receipt_id") val receiptId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("destination_id") val destinationId: String,
    @SerialName("operation_id") val operationId: String,
    @SerialName("upload_id") val uploadId: String,
    @SerialName("sealed_version") val sealedVersion: String,
    @SerialName("file_version") val fileVersion: String,
    val sha256: String,
    @SerialName("byte_length") val byteLength: Long,
    @SerialName("verification_method") val verificationMethod: String,
    @SerialName("relative_path") val relativePath: String,
    @SerialName("published_at") val publishedAt: String,
    val state: String,
) {
    init {
        requireId(receiptId, "receipt_id")
        requireId(deviceId, "device_id")
        requireId(destinationId, "destination_id")
        requireId(operationId, "operation_id")
        requireId(uploadId, "upload_id")
        requireId(sealedVersion, "sealed_version")
        requireId(fileVersion, "file_version")
        requireSha256(sha256, "sha256")
        requireBytes(byteLength, "byte_length")
        require(verificationMethod == "pc_sha256_v1") { "verification_method" }
        require(state == "COMMITTED") { "state" }
        require(relativePath.length in 1..1024 &&
            relativePath.none { it == ':' || it == '\\' || it.code < 32 } &&
            relativePath.split('/').none { it.isEmpty() || it == "." || it == ".." }
        ) { "relative_path" }
        requireUtc(publishedAt, "published_at")
    }
}

@Serializable
data class ReceiptList(
    val receipts: List<Receipt>,
    @SerialName("next_cursor") val nextCursor: String?,
) {
    init {
        require(receipts.size <= 25) { "too many receipts" }
        nextCursor?.let { requireId(it, "next_cursor") }
    }
}

/** Strict decoder: unknown keys, wrong types and missing fields all throw. */
object WireJson {
    val json = Json { ignoreUnknownKeys = false; isLenient = false; coerceInputValues = false }

    /** Decode by shared-fixture schema name; throws on invalid input. */
    fun decode(schema: String, element: JsonElement): Any = when (schema) {
        "pairingRequest" -> json.decodeFromJsonElement(PairingRequest.serializer(), element)
        "pairingRequestResponse" -> json.decodeFromJsonElement(PairingRequestResponse.serializer(), element)
        "pairingExchangeRequest" -> json.decodeFromJsonElement(PairingExchangeRequest.serializer(), element)
        "pairingExchangeResult" -> json.decodeFromJsonElement(PairingExchangeResult.serializer(), element)
        "healthResponse" -> json.decodeFromJsonElement(HealthResponse.serializer(), element)
        "errorResponse" -> json.decodeFromJsonElement(ErrorResponse.serializer(), element)
        "uploadStatus" -> json.decodeFromJsonElement(UploadStatus.serializer(), element)
        "digestResponse" -> json.decodeFromJsonElement(DigestResponse.serializer(), element)
        "commitRequest" -> json.decodeFromJsonElement(CommitRequest.serializer(), element)
        "receipt" -> json.decodeFromJsonElement(Receipt.serializer(), element)
        "receiptList" -> json.decodeFromJsonElement(ReceiptList.serializer(), element)
        else -> error("unknown schema $schema")
    }
}
