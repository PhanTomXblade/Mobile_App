import { z } from "zod";

// Wire rules (spec Rev 1.2 pp. 12-13).
// Byte counts are JSON integers limited to 2^53-1 so Kotlin Long and JS Number agree.
export const MAX_SAFE_BYTES = Number.MAX_SAFE_INTEGER;

export const Sha256 = z.string().regex(/^[0-9a-f]{64}$/, "64 lowercase hex digits");
export const ByteCount = z.number().int().nonnegative().max(MAX_SAFE_BYTES);
const Id = z.string().min(1).max(128);
const UtcTime = z.string().datetime();

export const PairingRequest = z
  .object({
    nonce: z.string().min(16).max(256),
    device_name: z.string().min(1).max(64),
    client_version: z.string().min(1).max(32),
  })
  .strict();

export const PairingRequestResponse = z
  .object({
    request_id: Id,
    exchange_secret: z.string().min(16).max(256),
    expires_at: UtcTime,
  })
  .strict();

export const UploadState = z.enum([
  "RECEIVING",
  "SEALED",
  "HASH_PENDING",
  "HASHING",
  "HASH_READY",
  "COMMITTING",
  "COMMITTED",
  "FAILED",
  "EXPIRED",
]);

export const UploadStatus = z
  .object({
    upload_id: Id,
    state: UploadState,
    destination_id: Id,
    upload_length: ByteCount,
    durable_offset: ByteCount,
    sealed_version: Id.nullable().optional(),
    receipt_id: Id.nullable().optional(),
    operation_id: Id.nullable().optional(),
    error: z.string().max(128).nullable().optional(),
  })
  .strict()
  .refine((s) => s.durable_offset <= s.upload_length, {
    message: "durable_offset exceeds upload_length",
  });

// GET /uploads/{id}/digest 200 body
export const DigestResponse = z
  .object({
    upload_id: Id,
    device_id: Id,
    destination_id: Id,
    sealed_version: Id,
    algorithm: z.literal("sha256"),
    byte_length: ByteCount,
    sha256: Sha256,
  })
  .strict();

// POST /uploads/{id}/commit body (Idempotency-Key is a header)
export const CommitRequest = z
  .object({
    destination_id: Id,
    sealed_version: Id,
    source_sha256: Sha256,
    byte_length: ByteCount,
  })
  .strict();

export const Receipt = z
  .object({
    receipt_id: Id,
    device_id: Id,
    destination_id: Id,
    operation_id: Id,
    upload_id: Id,
    sealed_version: Id,
    file_version: Id,
    sha256: Sha256,
    byte_length: ByteCount,
    verification_method: z.literal("pc_sha256_v1"),
    relative_path: z.string().min(1).max(1024),
    published_at: UtcTime,
    state: z.literal("COMMITTED"),
  })
  .strict();

export const schemas = {
  pairingRequest: PairingRequest,
  pairingRequestResponse: PairingRequestResponse,
  uploadStatus: UploadStatus,
  digestResponse: DigestResponse,
  commitRequest: CommitRequest,
  receipt: Receipt,
} as const;

export type SchemaName = keyof typeof schemas;
