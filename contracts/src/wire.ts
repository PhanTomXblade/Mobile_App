import { z } from "zod";

// Wire rules (spec Rev 1.2 pp. 12-13).
// Byte counts are JSON integers limited to 2^53-1 so Kotlin Long and JS Number agree.
export const MAX_SAFE_BYTES = Number.MAX_SAFE_INTEGER;

export const Sha256 = z.string().regex(/^[0-9a-f]{64}$/, "64 lowercase hex digits");
export const ByteCount = z.number().int().nonnegative().max(MAX_SAFE_BYTES);
const Id = z.string().min(1).max(128);
const UtcTime = z.string().datetime().regex(/T\d\d:\d\d:\d\d(?:\.\d{1,9})?Z$/);
const Secret = z.string().min(16).max(256);

function isLanHost(host: string): boolean {
  if (host.endsWith(".local")) {
    return host.split(".").every((label) => /^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$/.test(label));
  }
  const octets = host.split(".");
  if (octets.length !== 4 || octets.some((v) => !/^(0|[1-9]\d{0,2})$/.test(v) || Number(v) > 255)) {
    return false;
  }
  const [first, second] = octets.map(Number);
  return first === 10 || first === 127 ||
    (first === 172 && second >= 16 && second <= 31) ||
    (first === 192 && second === 168) ||
    (first === 169 && second === 254);
}

// The QR payload is a URI. Parse its authority before any URL normalization.
export const PairingQr = z.string().trim().max(512).refine((text) => {
  const parts = /^backuppair:\/\/([A-Za-z0-9.-]+):(\d{1,5})\?([^\s#]+)$/.exec(text);
  if (!parts || !isLanHost(parts[1].toLowerCase())) return false;
  const port = Number(parts[2]);
  if (port < 1 || port > 65535 || parts[3].split("&").length !== 2) return false;
  const params = new URLSearchParams(parts[3]);
  const fingerprint = params.get("fp") ?? "";
  const nonce = params.get("n") ?? "";
  return /^(?:[a-f0-9]{64}|[a-f0-9]{2}(?::[a-f0-9]{2}){31})$/i.test(fingerprint) &&
    /^[\x21-\x7e]{16,256}$/.test(nonce) && !/%(?![0-9a-f]{2})/i.test(text);
}, "Expected a LAN pairing link with a certificate fingerprint and one-time nonce");

export const PairingRequest = z
  .object({
    nonce: Secret,
    device_name: z.string().min(1).max(64),
    client_version: z.string().min(1).max(32),
  })
  .strict();

export const PairingRequestResponse = z
  .object({
    request_id: Id,
    exchange_secret: Secret,
    expires_at: UtcTime,
  })
  .strict();

export const PairingExchangeRequest = z.object({ request_id: Id, exchange_secret: Secret }).strict();

export const HealthResponse = z.object({
  device_id: Id,
  destination_id: Id,
  pc_name: z.string().min(1).max(64),
}).strict();

export const PairingExchangeResult = HealthResponse.extend({
  device_token: z.string().min(32).max(512),
});

export const ErrorResponse = z.object({ error: z.string().min(1).max(128) }).strict();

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
  })
  .refine((s) => s.state !== "RECEIVING" || s.sealed_version == null, {
    message: "a receiving upload cannot be sealed",
  })
  .refine((s) => ["RECEIVING", "FAILED", "EXPIRED"].includes(s.state) ||
    (s.sealed_version != null && s.durable_offset === s.upload_length), {
    message: "sealed uploads require a version and all bytes",
  })
  .refine((s) => s.state === "COMMITTED"
    ? s.receipt_id != null && s.operation_id != null && s.error == null
    : s.receipt_id == null, {
    message: "only a successful commit may report a receipt",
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
    relative_path: z.string().min(1).max(1024).refine((path) =>
      !/[:\\\x00-\x1f]/.test(path) && path.split("/").every((part) => part !== "" && part !== "." && part !== "..")),
    published_at: UtcTime,
    state: z.literal("COMMITTED"),
  })
  .strict();

export const ReceiptList = z.object({
  receipts: z.array(Receipt).max(25),
  next_cursor: Id.nullable(),
}).strict();

export const schemas = {
  pairingQr: PairingQr,
  pairingRequest: PairingRequest,
  pairingRequestResponse: PairingRequestResponse,
  pairingExchangeRequest: PairingExchangeRequest,
  pairingExchangeResult: PairingExchangeResult,
  healthResponse: HealthResponse,
  errorResponse: ErrorResponse,
  uploadStatus: UploadStatus,
  digestResponse: DigestResponse,
  commitRequest: CommitRequest,
  receipt: Receipt,
  receiptList: ReceiptList,
} as const;

export type SchemaName = keyof typeof schemas;
