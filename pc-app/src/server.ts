import { createHash, timingSafeEqual } from "node:crypto";
import { createServer, type ServerOptions } from "node:https";
import type { IncomingMessage, ServerResponse } from "node:http";
import { hostname } from "node:os";
import { z } from "zod";
import {
  ByteCount, CommitRequest, DigestResponse, HealthResponse, PairingExchangeRequest,
  PairingExchangeResult, PairingRequest, ReceiptList, UploadStatus
} from "../../contracts/src/wire.js";
import { DuplicateCandidate, Storage, StorageError } from "./storage.js";
import { Pairing } from "./pairing.js";

const base = "/api/mobile/v2";
const collection = "/tus/mobile/v2/files";
const pcName = hostname().slice(0, 64);
const patchLimit = 4 * 1024 * 1024;
const uuid = z.string().uuid();

function respond(res: ServerResponse, status: number, body?: unknown) {
  res.statusCode = status;
  if (body === undefined) return res.end();
  res.setHeader("Content-Type", "application/json");
  return res.end(JSON.stringify(body));
}

function size(value: unknown) {
  if (typeof value !== "string" || !/^(0|[1-9]\d*)$/.test(value)) {
    throw new StorageError(400, "Expected a non-negative integer");
  }
  return ByteCount.parse(Number(value));
}

function metadata(req: IncomingMessage) {
  const values: Record<string, string> = Object.create(null);
  for (const entry of String(req.headers["upload-metadata"]).split(",")) {
    const match = /^(filename|destination_id|media_date|album) ([A-Za-z0-9+/]+={0,2})$/.exec(entry.trim());
    if (!match || match[1] in values) throw new StorageError(400, "Invalid upload metadata");
    const bytes = Buffer.from(match[2], "base64");
    if (bytes.toString("base64") !== match[2]) throw new StorageError(400, "Invalid base64");
    values[match[1]] = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
  }
  return z.object({ filename: z.string().min(1).max(512), media_date: z.string().date().optional(),
    album: z.string().trim().min(1).max(255).optional(), destination_id: uuid }).parse(values);
}

async function bytes(req: IncomingMessage, limit: number, onChunk?: (count: number) => void) {
  const length = size(req.headers["content-length"]);
  if (length > limit) throw new StorageError(413, "Request too large");
  const body = Buffer.allocUnsafe(length);
  let used = 0;
  for await (const chunk of req) {
    const copied = chunk.copy(body, used);
    used += copied;
    if (copied > 0) onChunk?.(copied);
  }
  if (!req.complete || used !== length) throw new StorageError(400, "Incomplete request");
  return body;
}

async function json(req: IncomingMessage): Promise<unknown> {
  if (req.headers["content-type"]?.split(";")[0].trim() !== "application/json") {
    throw new StorageError(415, "Expected JSON");
  }
  return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(await bytes(req, 16384)));
}

function fail(res: ServerResponse, error: unknown) {
  if (res.destroyed) return;
  if (error instanceof DuplicateCandidate) return respond(res, 409, { error: error.message, receipt: error.receipt });
  if (error instanceof StorageError) return respond(res, error.status, { error: error.message });
  const err = error as NodeJS.ErrnoException & { errcode?: number };
  if (err.code === "ENOSPC" || err.errcode === 13) return respond(res, 507, { error: "Storage full" });
  if (error instanceof z.ZodError || error instanceof SyntaxError || err.code === "ERR_ENCODING_INVALID_ENCODED_DATA") {
    return respond(res, 400, { error: "Invalid request" });
  }
  return respond(res, 503, { error: "Check the PC and backup folder" });
}

export type StorageResolver = Storage | ((deviceId?: string, folderPath?: string) => Storage);

export function connector(
  tls: ServerOptions,
  storageOrResolver: StorageResolver,
  pairing: Pairing,
  paused: () => boolean,
  onActivity?: (event: string) => void,
  onBytes?: (count: number) => void,
) {
  const resolveStorage = typeof storageOrResolver === "function" ? storageOrResolver : () => storageOrResolver;
  const rateBuckets = new Map<string, number[]>();
  const RATE_WINDOW_MS = 60_000;

  function takeRateSlot(key: string, maxRequests: number, recordOnly = false): boolean {
    const now = Date.now();
    if (rateBuckets.size > 256) {
      for (const [k, stamps] of rateBuckets) {
        if (stamps.length === 0 || now - stamps[stamps.length - 1] >= RATE_WINDOW_MS) {
          rateBuckets.delete(k);
        }
      }
    }
    const existing = rateBuckets.get(key) ?? [];
    const recent = existing.filter(ts => now - ts < RATE_WINDOW_MS);
    if (recent.length >= maxRequests) {
      rateBuckets.set(key, recent);
      return false;
    }
    if (!recordOnly) {
      recent.push(now);
    }
    rateBuckets.set(key, recent);
    return true;
  }

  function enforceRateLimit(res: ServerResponse, key: string, maxRequests: number) {
    if (!takeRateSlot(key, maxRequests)) {
      res.setHeader("Retry-After", "60");
      throw new StorageError(429, "Too many requests");
    }
  }

  function authenticateClient(req: IncomingMessage, res: ServerResponse) {
    const ip = req.socket.remoteAddress ?? "unknown";
    const authKey = `auth:${ip}`;
    if (!takeRateSlot(authKey, 30, true)) {
      res.setHeader("Retry-After", "60");
      throw new StorageError(429, "Too many requests");
    }
    try {
      return pairing.authenticate(req.headers.authorization);
    } catch (error) {
      if (error instanceof StorageError && error.status === 401) {
        takeRateSlot(authKey, 30, false);
      }
      throw error;
    }
  }

  async function route(req: IncomingMessage, res: ServerResponse) {
    res.setHeader("Cache-Control", "no-store");
    const url = new URL(req.url ?? "/", "https://localhost");
    const { method, headers } = req;
    if (url.pathname === "/health" && method === "GET") {
      return respond(res, 200, { ready: !paused() && resolveStorage().summary().available, protocol: "2" });
    }
    const transport = url.pathname === collection || url.pathname.startsWith(collection + "/");
    if (transport && method === "OPTIONS") {
      res.setHeader("Tus-Version", "1.0.0");
      res.setHeader("Tus-Extension", "creation,termination,checksum");
      return respond(res, 204);
    }
    if (transport) url.pathname = base + "/uploads" + url.pathname.slice(collection.length);
    if (!url.pathname.startsWith(base + "/")) throw new StorageError(404, "Unknown route");
    const [, resource, id, action, tail, ...extra] = url.pathname.slice(base.length).split("/");
    if (extra.length) throw new StorageError(404, "Unknown route");
    const routes = ["connection", "health", "pairing", "uploads", "receipts", "operations"];
    const tag = routes.includes(resource) ? resource : "unknown";
    res.once("finish", () => {
      if (res.statusCode < 500 && res.statusCode !== 202) {
        onActivity?.(`${tag} -> ${res.statusCode}`);
      }
    });
    function available(targetStorage: Storage) {
      if (paused()) throw new StorageError(503, "Receiving paused");
      targetStorage.assertAvailable();
    }
    const infoFor = (targetStorage: Storage) => ({ destination_id: targetStorage.destinationId, pc_name: pcName });
    const ip = req.socket.remoteAddress ?? "unknown";
    if (resource === "connection" && method === "GET" && !id) {
      const device_id = authenticateClient(req, res);
      const targetStorage = resolveStorage(device_id);
      const ready = targetStorage.summary().available;
      return respond(res, 200, { ...infoFor(targetStorage), device_id, destination_label: targetStorage.label,
        receiver_state: !ready ? "UNAVAILABLE" : paused() ? "PAUSED" : "RUNNING",
        free_bytes: ready ? targetStorage.freeBytes() : 0, capabilities: ["sealed-sha256-v1", "album-folders-v1"] });
    }
    if (method === "POST" && resource === "pairing" && id === "exchange" && !action) {
      enforceRateLimit(res, `pair-ex:${ip}`, 90);
      const body = PairingExchangeRequest.extend({ request_id: uuid }).parse(await json(req));
      const targetStorage = resolveStorage(undefined, pairing.pendingExchangeFolder(body.request_id));
      available(targetStorage);
      const result = pairing.exchange(body.request_id, body.exchange_secret);
      if (!result) return respond(res, 202);
      return respond(res, 200, PairingExchangeResult.parse({ ...infoFor(targetStorage), ...result }));
    }
    if (method === "POST" && resource === "pairing" && (id === "requests" || id === "request")) {
      const body = await json(req);
      if (!action && !tail) {
        enforceRateLimit(res, `pair-req:${ip}`, 15);
        const targetStorage = resolveStorage(undefined, pairing.pendingInviteFolder());
        available(targetStorage);
        const { nonce, device_name } = PairingRequest.parse(body);
        return respond(res, 201, pairing.request(nonce, device_name));
      }
      if (tail === "exchange") {
        enforceRateLimit(res, `pair-ex:${ip}`, 90);
        const requestId = uuid.parse(action);
        const targetStorage = resolveStorage(undefined, pairing.pendingExchangeFolder(requestId));
        available(targetStorage);
        const { exchange_secret } = PairingExchangeRequest.omit({ request_id: true }).parse(body);
        const result = pairing.exchange(requestId, exchange_secret);
        if (!result) return respond(res, 202);
        return respond(res, 200, PairingExchangeResult.parse({ ...infoFor(targetStorage), ...result }));
      }
    }
    if (tail) throw new StorageError(404, "Unknown route");
    function owner() {
      const deviceId = authenticateClient(req, res);
      const targetStorage = resolveStorage(deviceId);
      available(targetStorage);
      return { deviceId, storage: targetStorage };
    }
    const { deviceId: device, storage } = owner();
    const info = infoFor(storage);
    if (resource === "health" && !id && method === "GET") {
      return respond(res, 200, HealthResponse.parse({ ...info, device_id: device }));
    }
    if (resource === "receipts") {
      if (method === "POST" && id === "check" && !action) {
        const batch = z.object({
          destination_id: uuid,
          receipt_ids: z.array(uuid).min(1).max(100)
        }).strict().parse(await json(req));
        if (batch.destination_id !== storage.destinationId) throw new StorageError(403, "Wrong destination");
        return respond(res, 200, { results: storage.checkReceipts(owner().deviceId, batch.receipt_ids) });
      }
      if (method === "GET" && !id && !action) {
        const destination = url.searchParams.get("destination_id");
        if (destination && destination !== storage.destinationId) throw new StorageError(403, "Wrong destination");
        const after = url.searchParams.get("after") ?? undefined;
        return respond(res, 200, ReceiptList.parse(storage.receipts(device, after)));
      }
      if (method === "POST" && ["verify", "confirm", "retire"].includes(action)) {
        const body = z.object({ destination_id: uuid, file_version: z.string().min(1).max(128),
          evidence_id: uuid.optional() }).strict().parse(await json(req));
        if (body.destination_id !== storage.destinationId) throw new StorageError(403, "Wrong destination");
        const key = uuid.parse(id);
        owner();
        if (action === "verify") {
          req.setTimeout(0);
          res.setTimeout(0);
          const result = await storage.check(device, key, body.file_version);
          owner();
          return respond(res, 200, result);
        }
        const result = await storage.resolve(device, key, uuid.parse(body.evidence_id), action === "confirm", () => owner().deviceId, body.file_version);
        return result ? respond(res, 200, result) : respond(res, 204);
      }
    }
    if (resource === "operations" && method === "GET" && !action) {
      const destination = url.searchParams.get("destination_id");
      const result = storage.operation(device, uuid.parse(id), destination === null ? undefined : uuid.parse(destination));
      if (result === undefined) return respond(res, 204);
      return result ? respond(res, 200, result) : respond(res, 202, { operation_id: id });
    }
    if (resource !== "uploads") throw new StorageError(404, "Unknown route");
    if (id) uuid.parse(id);
    if (method === "GET" && id && (!action || action === "status")) {
      return respond(res, 200, UploadStatus.parse(storage.status(device, id)));
    }
    if (method === "GET" && action === "digest") {
      const seal = headers["if-match"]?.match(/^"([^"]+)"$/)?.[1];
      if (!seal) throw new StorageError(412, "Expected a sealed version");
      const result = storage.digest(device, uuid.parse(id), seal);
      if (result) return respond(res, 200, DigestResponse.parse(result));
      res.setHeader("Retry-After", "1");
      return respond(res, 202);
    }
    if (method === "POST" && action === "commit") {
      const body = CommitRequest.parse(await json(req));
      const operation = uuid.parse(headers["idempotency-key"]);
      const replay = storage.status(owner().deviceId, uuid.parse(id)).state === "COMMITTED";
      return respond(res, replay ? 200 : 201, storage.commit(device, id, operation, body));
    }
    if (action) throw new StorageError(404, "Unknown route");

    res.setHeader("Tus-Resumable", "1.0.0");
    if (method === "OPTIONS") {
      res.setHeader("Tus-Version", "1.0.0");
      res.setHeader("Tus-Extension", "creation,termination,checksum");
      return respond(res, 204);
    }
    if (headers["tus-resumable"] !== "1.0.0") {
      res.setHeader("Tus-Version", "1.0.0");
      throw new StorageError(412, "Expected tus 1.0.0");
    }
    if (method === "POST" && !id) {
      const operation = uuid.parse(headers["idempotency-key"]);
      const { filename, destination_id, media_date, album } = metadata(req);
      if (destination_id !== storage.destinationId) throw new StorageError(403, "Wrong destination");
      const created = storage.create(device, operation, filename, size(headers["upload-length"]), media_date, album);
      res.setHeader("Location", (transport ? collection : base + "/uploads") + "/" + created.upload_id);
      return respond(res, 201);
    }
    if (!id) throw new StorageError(404, "Unknown upload");
    if (method === "HEAD") {
      const status = storage.status(device, id);
      res.setHeader("Upload-Offset", status.durable_offset);
      res.setHeader("Upload-Length", status.upload_length);
      return respond(res, 200);
    }
    if (method === "PATCH") {
      if (headers["content-type"] !== "application/offset+octet-stream") {
        throw new StorageError(415, "Expected tus binary data");
      }
      const offset = size(headers["upload-offset"]);
      const checksumHeader = headers["upload-checksum"];
      const data = await bytes(req, patchLimit, onBytes);
      if (checksumHeader !== undefined) {
        const match = /^sha256 ([A-Za-z0-9+/]+=*)$/.exec(String(checksumHeader).trim());
        if (!match) throw new StorageError(400, "Invalid Upload-Checksum");
        const actual = createHash("sha256").update(data).digest();
        const expected = Buffer.from(match[1], "base64");
        if (expected.length !== actual.length || !timingSafeEqual(actual, expected)) {
          throw new StorageError(460, "Chunk checksum mismatch");
        }
      }
      // Recheck revocation and pause after reading a potentially slow body.
      const result = await storage.patchAsync(owner().deviceId, id, offset, data);
      res.setHeader("Upload-Offset", result.durable_offset);
      return respond(res, 204);
    }
    if (method === "DELETE") {
      storage.cancel(device, id);
      return respond(res, 204);
    }
    throw new StorageError(405, "Unsupported method");
  }

  const server = createServer({ ...tls, minVersion: "TLSv1.2", requestTimeout: 60000 }, (req, res) => {
    void route(req, res).catch(error => fail(res, error));
  });
  server.maxConnections = 12;
  server.setTimeout(60000, socket => socket.destroy());
  return server;
}
