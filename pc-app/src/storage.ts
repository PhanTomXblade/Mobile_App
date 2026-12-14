import { randomUUID } from "node:crypto";
import {
  mkdirSync, statfsSync, closeSync, fstatSync, fsyncSync, ftruncateSync, linkSync, openSync, readdirSync, unlinkSync, writeSync,
} from "node:fs";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";
import { Worker } from "node:worker_threads";
import type { z } from "zod";
import { CommitRequest, Receipt, type DigestResponse, type UploadStatus } from "../../contracts/src/wire.js";
import { directoryId, identity, inspect, StorageError, validateVolume, version } from "./volume.js";

export { StorageError };

type Upload = z.infer<typeof UploadStatus> & {
  device_id: string;
  operation_id: string;
  filename: string;
  media_date: string | null;
  album: string | null;
  staged_id: string;
  staged_version: string;
  sha256: string;
  final_name: string;
  final_version: string;
  receipt: string;
  retired: number;
};
type Published = z.infer<typeof Receipt>;
export class DuplicateCandidate extends StorageError {
  constructor(readonly receipt: Published) {
    super(409, "DUPLICATE_CANDIDATE");
  }
}
type Hash = { byte_length: number; sha256: string };
type Options = {
  now?: () => number;
  checkpoint?: (point: "hashing" | "before-intent" | "prepared" | "published" | "recorded" | "cleaned") => void;
};

const schema = `
  PRAGMA journal_mode = WAL;
  PRAGMA synchronous = FULL;
  CREATE TABLE IF NOT EXISTS destination (
    singleton INTEGER PRIMARY KEY CHECK(singleton = 1),
    id TEXT NOT NULL, root_id TEXT NOT NULL, staging_id TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS uploads (
    upload_id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL, operation_id TEXT NOT NULL,
    filename TEXT NOT NULL, upload_length INTEGER NOT NULL,
    durable_offset INTEGER NOT NULL DEFAULT 0 CHECK(durable_offset BETWEEN 0 AND upload_length),
    staged_id TEXT NOT NULL, staged_version TEXT,
    state TEXT NOT NULL, touched INTEGER NOT NULL,
    sealed_version TEXT, sha256 TEXT,
    final_name TEXT, final_version TEXT,
    receipt_id TEXT UNIQUE, receipt TEXT, sequence INTEGER UNIQUE,
    retired INTEGER NOT NULL DEFAULT 0,
    UNIQUE(device_id, operation_id)
  );
  CREATE INDEX IF NOT EXISTS by_content ON uploads(device_id, sha256, upload_length);
  CREATE INDEX IF NOT EXISTS by_state ON uploads(state, touched);
`;

// Windows treats trailing spaces and dots, device names and alternate streams
// specially. Store only one generated media filename under the approved root.
function safeName(filename: string, suffix = "") {
  const base = path.win32.basename(filename);
  const ext = path.extname(base);
  const supported = /^\.(avif|bmp|dng|gif|heic|heif|jpe?g|png|tiff?|webp|3gp|avi|m4v|mkv|mov|mp4|mpeg|webm)$/i;
  const extension = supported.test(ext) ? ext : ".bin";
  let name = base.slice(0, base.length - ext.length)
    .replace(/[^\p{L}\p{M}\p{N} _.-]/gu, "_")
    .replace(/^[ .]+|[ .]+$/g, "");
  if (!name || /^(con|prn|aux|nul|com\d|lpt\d)([ .]|$)/i.test(name)) name = "Media";
  const shortened = name.slice(0, 120 - suffix.length - extension.length).replace(/[\ud800-\udbff]$/, "");
  return shortened + suffix + extension;
}

// Accept an album label, never a client-specified path. Use a single visible
// Windows-safe component and keep hidden connector staging names unreachable.
function albumFolder(album: string | null, filename: string) {
  const label = album?.normalize("NFC").trim() ?? "";
  if (/^cameras?$/i.test(label)) return "Camera";
  if (/^screen[ _-]?shots?$/i.test(label)) return "Screenshots";
  if (/^screen[ _-]?record(ings?|er)?$/i.test(label)) return "Screen recordings";
  if (!label || /^(pictures|dcim|device)$/i.test(label)) {
    if (/^screen[ _-]?shot(?:[ _.(\d-]|$)/i.test(filename)) return "Screenshots";
    if (/^screen[ _-]?record(?:ing|er)?(?:[ _.(\d-]|$)/i.test(filename)) return "Screen recordings";
  }
  if (label && !/^device$/i.test(label)) {
    const name = label.replace(/[^\p{L}\p{M}\p{N} _().-]/gu, "_")
      .replace(/^[ .]+/, "").slice(0, 80).replace(/[\ud800-\udbff]$/, "").replace(/[ .]+$/, "");
    if (name && validFolder(name)) return name;
    return "Other";
  }
  return /\.(3gp|avi|m4v|mkv|mov|mp4|mpeg|webm)$/i.test(filename) ? "video" : "photo";
}

function validFolder(part: string) {
  return /^[\p{L}\p{M}\p{N} _().-]+$/u.test(part) && !/^[ .]|[ .]$/.test(part) &&
    !/^(con|prn|aux|nul|com[\d¹²³]|lpt[\d¹²³])([ .]|$)/i.test(part);
}

function matches(file: string, expected: string) {
  const stat = inspect(file);
  return stat?.isFile() && version(stat) === expected;
}

export class Storage {
  readonly destinationId: string;
  private readonly rootId: string;
  private readonly stagingId: string;
  private readonly staging: string;
  private readonly db: DatabaseSync;
  private readonly now: () => number;
  private readonly workers = new Set<Worker>();
  private evidence = new Map<string, { id: string; expires: number; valid: boolean }>();
  private closed = false;

  constructor(private readonly root: string, dbPath: string, private readonly options: Options = {}) {
    this.now = options.now ?? Date.now;
    if (!/^[a-z]:\\/i.test(root)) throw new StorageError(400, "Choose a local NTFS folder");
    this.rootId = directoryId(root);
    this.db = new DatabaseSync(dbPath);
    try {
      this.db.exec(schema);
      const columns = this.db.prepare("PRAGMA table_info(uploads)").all();
      if (!columns.some(column => column.name === "media_date")) {
        this.db.exec("ALTER TABLE uploads ADD COLUMN media_date TEXT");
      }
      if (!columns.some(column => column.name === "album")) {
        this.db.exec("ALTER TABLE uploads ADD COLUMN album TEXT");
      }
      const existing = this.db.prepare("SELECT * FROM destination").get();
      if (existing && existing.root_id !== this.rootId) {
        throw new StorageError(503, "The approved destination has changed");
      }
      this.destinationId = existing ? String(existing.id) : randomUUID();
      this.staging = path.join(root, `.mobile-backup-${this.destinationId}`);
      if (existing && directoryId(this.staging) !== existing.staging_id) {
        throw new StorageError(503, "Staging folder has changed");
      }
      validateVolume(this.staging, !existing);
      this.stagingId = directoryId(this.staging);
      if (!existing) {
        this.db.prepare("INSERT INTO destination VALUES(1, ?, ?, ?)").run(
          this.destinationId, this.rootId, this.stagingId,
        );
      }
      this.assertAvailable();
      // Keep older receipts as history while enforcing one live claim per content key.
      this.db.exec(`
        BEGIN IMMEDIATE;
        UPDATE uploads SET retired=1 WHERE state='COMMITTED' AND retired=0 AND sequence NOT IN
          (SELECT max(sequence) FROM uploads WHERE state='COMMITTED' AND retired=0
           GROUP BY device_id, sha256, upload_length);
        CREATE UNIQUE INDEX IF NOT EXISTS active_content ON uploads(device_id, sha256, upload_length)
          WHERE state IN ('COMMITTED','COMMITTING') AND retired=0;
        PRAGMA user_version=3;
        COMMIT;
      `);
      this.db.exec("UPDATE uploads SET state='SEALED' WHERE state='HASHING'");
      // A PREPARED intent is the phone's durable authorization to publish.
      // Finish it before accepting another same-content commit.
      const intents = this.db.prepare("SELECT * FROM uploads WHERE state='COMMITTING'").all();
      for (const intent of intents) this.publish(intent as Upload);
      this.cleanup();
    } catch (error) {
      this.db.close();
      throw error;
    }
  }

  assertAvailable() {
    if (this.closed || directoryId(this.root) !== this.rootId ||
        directoryId(this.staging) !== this.stagingId) {
      throw new StorageError(503, "Reconnect the approved backup folder");
    }
  }

  phoneCounts() {
    const counts = new Map<string, { pending: number; saved: number }>();
    if (this.closed) return counts;
    const rows = this.db.prepare(`
      SELECT device_id,
        SUM(state IN ('RECEIVING','SEALED','HASHING','HASH_READY','COMMITTING')) AS pending,
        SUM(state='COMMITTED' AND retired=0) AS saved
      FROM uploads GROUP BY device_id
    `).all();
    for (const row of rows) {
      counts.set(String(row.device_id), { pending: Number(row.pending), saved: Number(row.saved) });
    }
    return counts;
  }

  /** Read-only status summary for the desktop tray and status UI. */
  summary() {
    if (this.closed) {
      return { destinationId: this.destinationId, available: false, activeUploads: 0, committedCount: 0 };
    }
    let available = true;
    try {
      this.assertAvailable();
    } catch {
      available = false;
    }
    const active = this.db.prepare(
      "SELECT COUNT(*) AS n FROM uploads WHERE state IN ('RECEIVING','SEALED','HASHING','HASH_READY','COMMITTING')"
    ).get() as { n: number };
    const committed = this.db.prepare(
      "SELECT COUNT(*) AS n FROM uploads WHERE state='COMMITTED' AND retired=0"
    ).get() as { n: number };
    return {
      destinationId: this.destinationId,
      available,
      activeUploads: Number(active.n),
      committedCount: Number(committed.n),
    };
  }

  private stage(id: string) {
    return path.join(this.staging, id + ".part");
  }

  private owned(device: string, id: string) {
    this.assertAvailable();
    const row = this.db.prepare("SELECT * FROM uploads WHERE device_id=? AND upload_id=?").get(device, id);
    if (!row) throw new StorageError(404, "Unknown upload");
    if (row.state === "EXPIRED" || row.retired) throw new StorageError(410, "Upload expired or retired");
    return row as Upload;
  }

  freeBytes() {
    this.assertAvailable();
    const disk = statfsSync(this.root);
    return Math.min(Number.MAX_SAFE_INTEGER, disk.bavail * disk.bsize);
  }

  get label() { return path.basename(this.root) || "Backup"; }

  private target(relative: string, create = false) {
    const parts = relative.split("/");
    const name = parts.pop()!;
    let folder = this.root;
    for (const part of parts) {
      if (!validFolder(part)) throw new StorageError(409, "Invalid folder");
      folder = path.join(folder, part);
      if (create && !inspect(folder)) mkdirSync(folder);
      if (!inspect(folder)) break;
      directoryId(folder);
    }
    return path.join(this.root, ...parts, name);
  }

  create(device: string, operation: string, filename: string, length: number, date: string | null = null, album: string | null = null) {
    if (album !== null && (!album.trim() || album.length > 255 || /[\\/\x00-\x1f]/.test(album) || /^\.{1,2}$/.test(album.trim()))) {
      throw new StorageError(400, "Invalid album label");
    }
    if (date && !/^\d{4}-\d{2}-\d{2}$/.test(date)) throw new StorageError(400, "Invalid media date");
    this.assertAvailable();
    if (!Number.isSafeInteger(length) || length < 0) throw new StorageError(400, "Invalid upload length");
    const prior = this.db.prepare("SELECT * FROM uploads WHERE device_id=? AND operation_id=?")
      .get(device, operation);
    if (prior) {
      if (prior.filename !== filename || prior.upload_length !== length || (prior.media_date && prior.media_date !== date) ||
          (prior.album && prior.album !== album)) {
        throw new StorageError(409, "Conflicting upload replay");
      }
      return this.status(device, String(prior.upload_id));
    }
    const reserved = this.db.prepare("SELECT coalesce(sum(upload_length-durable_offset),0) AS n FROM uploads WHERE state='RECEIVING'").get();
    if (length > this.freeBytes() - Number(reserved?.n)) throw new StorageError(507, "Insufficient free space");
    const id = randomUUID();
    const file = this.stage(id);
    const fd = openSync(file, "wx");
    try {
      fsyncSync(fd);
    } finally {
      closeSync(fd);
    }
    const stat = inspect(file)!;
    try {
      this.db.prepare(`INSERT INTO uploads
        (upload_id, device_id, operation_id, filename, upload_length, staged_id,
         touched, state, sealed_version, staged_version, media_date, album)
        VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`).run(
        id, device, operation, filename, length, identity(stat), this.now(),
        length ? "RECEIVING" : "SEALED", length ? null : randomUUID(), version(stat), date, album,
      );
    } catch (error) {
      unlinkSync(file);
      throw error;
    }
    return this.status(device, id);
  }

  status(device: string, id: string): z.infer<typeof UploadStatus> {
    const row = this.owned(device, id);
    if (row.state === "SEALED") this.beginHash(row);
    return {
      upload_id: id, destination_id: this.destinationId, operation_id: row.operation_id,
      upload_length: row.upload_length, durable_offset: row.durable_offset,
      state: row.state, sealed_version: row.sealed_version, receipt_id: row.receipt_id,
    };
  }

  patch(device: string, id: string, offset: number, bytes: Buffer) {
    const row = this.owned(device, id);
    if (row.state !== "RECEIVING" || row.durable_offset !== offset) {
      throw new StorageError(409, "Refresh the upload offset");
    }
    const end = offset + bytes.length;
    if (end > row.upload_length) throw new StorageError(413, "Upload exceeds declared length");
    const file = this.stage(id);
    const stat = inspect(file);
    if (!stat?.isFile() || identity(stat) !== row.staged_id) {
      throw new StorageError(409, "Staged file changed");
    }
    const fd = openSync(file, "r+");
    try {
      const opened = fstatSync(fd, { bigint: true });
      if (identity(opened) !== row.staged_id || opened.nlink !== 1n || opened.size < offset) {
        throw new StorageError(409, "Staged file changed");
      }
      // A crash after fsync and before the SQLite commit leaves an unacknowledged tail.
      if (opened.size > offset) ftruncateSync(fd, offset);
      let written = 0;
      while (written < bytes.length) {
        const count = writeSync(fd, bytes, written, bytes.length - written, offset + written);
        if (!count) throw new StorageError(507, "Cannot save more bytes");
        written += count;
      }
      fsyncSync(fd);
    } finally {
      closeSync(fd);
    }
    const saved = inspect(file);
    if (!saved?.isFile() || identity(saved) !== row.staged_id || saved.size !== BigInt(end)) {
      throw new StorageError(409, "Staged file changed during transfer");
    }
    const seal = end === row.upload_length ? randomUUID() : null;
    this.db.prepare(`UPDATE uploads SET durable_offset=?, touched=?, state=?,
      sealed_version=?, staged_version=? WHERE upload_id=?`)
      .run(end, this.now(), seal ? "SEALED" : "RECEIVING", seal, version(saved), id);
    return this.status(device, id);
  }

  private hash(file: string, expected: string): Promise<Hash> {
    return new Promise((resolve, reject) => {
      const worker = new Worker(new URL("./hash.js", import.meta.url), { workerData: { file, expected } });
      this.workers.add(worker);
      worker.once("message", resolve);
      worker.once("error", reject);
      worker.once("exit", () => {
        this.workers.delete(worker);
        reject(new StorageError(503, "Verification interrupted"));
      });
    });
  }

  private beginHash(row: Upload) {
    if (this.workers.size >= 2) return;
    const file = this.stage(row.upload_id);
    if (!matches(file, row.staged_version)) throw new StorageError(409, "Sealed file changed");
    this.db.prepare("UPDATE uploads SET state='HASHING' WHERE upload_id=?").run(row.upload_id);
    row.state = "HASHING";
    this.options.checkpoint?.("hashing");
    this.hash(file, row.staged_version).then((result) => {
      if (this.closed) return;
      this.assertAvailable();
      if (result.byte_length !== row.upload_length || !matches(file, row.staged_version)) {
        throw new StorageError(409, "Sealed file changed");
      }
      this.db.prepare(`UPDATE uploads SET state='HASH_READY', sha256=?, touched=?
        WHERE upload_id=? AND state='HASHING' AND sealed_version=?`)
        .run(result.sha256, this.now(), row.upload_id, row.sealed_version!);
    }).catch(() => {
      if (this.closed) return;
      this.db.prepare("UPDATE uploads SET state='SEALED' WHERE upload_id=? AND state='HASHING'")
        .run(row.upload_id);
    });
  }

  digest(device: string, id: string, seal: string): z.infer<typeof DigestResponse> | null {
    const row = this.owned(device, id);
    if (!seal || row.sealed_version !== seal) throw new StorageError(412, "Stale sealed version");
    if (row.state === "SEALED") this.beginHash(row);
    if (!row.sha256) return null;
    if (row.state !== "COMMITTED" && !matches(this.stage(id), row.staged_version)) {
      throw new StorageError(409, "Sealed file changed");
    }
    return {
      upload_id: id, device_id: device, destination_id: this.destinationId,
      sealed_version: seal, algorithm: "sha256", byte_length: row.upload_length, sha256: row.sha256,
    };
  }

  commit(device: string, id: string, operation: string, body: z.infer<typeof CommitRequest>): Published {
    const row = this.owned(device, id);
    if (body.destination_id !== this.destinationId) throw new StorageError(403, "Wrong destination");
    if (body.sealed_version !== row.sealed_version) throw new StorageError(412, "Stale sealed version");
    if (operation !== row.operation_id || body.byte_length !== row.upload_length ||
        !row.sha256 || row.sha256 !== body.source_sha256) {
      throw new StorageError(409, "Conflicting operation, length or digest");
    }
    if (row.state === "COMMITTED") return this.readReceipt(row);
    if (row.state === "COMMITTING") return this.publish(row);
    if (row.state !== "HASH_READY" || !matches(this.stage(id), row.staged_version)) {
      throw new StorageError(409, "Sealed file changed");
    }
    const prior = this.db.prepare(`SELECT receipt FROM uploads
      WHERE device_id=? AND sha256=? AND upload_length=? AND retired=0
      AND state IN ('COMMITTED','COMMITTING')`).get(device, row.sha256, row.upload_length);
    if (prior) {
      if (!prior.receipt) throw new StorageError(503, "Publication in progress");
      throw new DuplicateCandidate(Receipt.parse(JSON.parse(String(prior.receipt))));
    }
    row.final_name = [albumFolder(row.album, row.filename), safeName(row.filename)].join("/");
    row.final_version = row.staged_version;
    this.target(row.final_name, true);
    this.options.checkpoint?.("before-intent");
    this.db.prepare("UPDATE uploads SET state='COMMITTING', final_name=?, final_version=? WHERE upload_id=?")
      .run(row.final_name, row.final_version, id);
    this.options.checkpoint?.("prepared");
    return this.publish(row);
  }

  private publish(row: Upload): Published {
    this.assertAvailable();
    const stage = this.stage(row.upload_id);
    let target = this.target(row.final_name);
    if (!matches(target, row.final_version)) {
      if (!matches(stage, row.staged_version)) throw new StorageError(409, "Sealed file changed");
      // A competing file or a changed dedupe candidate must keep its bytes.
      // Record a new plan before linking. Never use a replacing rename.
      for (let attempt = 0; ; attempt++) {
        if (attempt || row.final_version !== row.staged_version) {
          row.final_name = path.posix.join(path.posix.dirname(row.final_name), safeName(row.filename, ` (${randomUUID()})`));
          row.final_version = row.staged_version;
          target = this.target(row.final_name);
          this.db.prepare("UPDATE uploads SET final_name=?, final_version=? WHERE upload_id=?")
            .run(row.final_name, row.final_version, row.upload_id);
        }
        try {
          linkSync(stage, target);
          break;
        } catch (error) {
          if ((error as NodeJS.ErrnoException).code !== "EEXIST" || attempt >= 3) throw error;
        }
      }
    }
    this.options.checkpoint?.("published");
    this.assertAvailable();
    if (!matches(target, row.final_version)) throw new StorageError(409, "Published file changed");
    const receipt = Receipt.parse({
      receipt_id: randomUUID(), device_id: row.device_id, destination_id: this.destinationId,
      operation_id: row.operation_id, upload_id: row.upload_id, sealed_version: row.sealed_version,
      file_version: row.final_version, sha256: row.sha256, byte_length: row.upload_length,
      verification_method: "pc_sha256_v1", relative_path: row.final_name,
      published_at: new Date(this.now()).toISOString(), state: "COMMITTED",
    });
    this.db.prepare(`UPDATE uploads SET state='COMMITTED', receipt_id=?, receipt=?,
      sequence=(SELECT coalesce(max(sequence), 0)+1 FROM uploads) WHERE upload_id=?`)
      .run(receipt.receipt_id, JSON.stringify(receipt), row.upload_id);
    this.options.checkpoint?.("recorded");
    this.removeStage(row);
    this.options.checkpoint?.("cleaned");
    return receipt;
  }

  private readReceipt(row: Upload): Published {
    const stat = inspect(this.target(row.final_name));
    if (!stat) throw new StorageError(410, "Saved file missing");
    if (!stat.isFile() || version(stat) !== row.final_version) {
      throw new StorageError(409, "Saved file changed");
    }
    return Receipt.parse(JSON.parse(row.receipt));
  }

  operation(device: string, operation: string) {
    this.assertAvailable();
    const row = this.db.prepare("SELECT upload_id FROM uploads WHERE device_id=? AND operation_id=?").get(device, operation);
    if (!row) throw new StorageError(404, "Unknown operation");
    const upload = this.owned(device, String(row.upload_id));
    return upload.state === "COMMITTED" ? this.readReceipt(upload) : null;
  }

  receipts(device: string, after?: string) {
    this.assertAvailable();
    const cursor = after === undefined ? 0 : this.db.prepare(`SELECT sequence FROM uploads
      WHERE device_id=? AND receipt_id=?`).get(device, after)?.sequence;
    if (cursor === undefined) throw new StorageError(400, "Invalid receipt cursor");
    const rows = this.db.prepare(`SELECT receipt FROM uploads WHERE device_id=? AND retired=0
      AND sequence>? ORDER BY sequence LIMIT 26`).all(device, cursor);
    const receipts = rows.slice(0, 25).map(row => Receipt.parse(JSON.parse(String(row.receipt))));
    return { receipts, next_cursor: rows.length > 25 ? receipts[24].receipt_id : null };
  }

  private receiptRow(device: string, receipt: string) {
    this.assertAvailable();
    const row = this.db.prepare("SELECT * FROM uploads WHERE device_id=? AND receipt_id=?")
      .get(device, receipt);
    if (!row) throw new StorageError(404, "Unknown receipt");
    return row as Upload;
  }

  checkReceipts(device: string, ids: string[]) {
    return ids.map(receipt_id => {
      const row = this.receiptRow(device, receipt_id);
      if (row.retired) throw new StorageError(410, "Receipt retired");
      const stat = inspect(this.target(row.final_name));
      this.assertAvailable();
      if (!stat) return { receipt_id, status: "missing" };
      if (!stat.isFile()) return { receipt_id, status: "unavailable" };
      return { receipt_id, status: "needs_hash", file_version: version(stat) };
    });
  }

  async verify(device: string, receipt: string) {
    const row = this.receiptRow(device, receipt);
    if (row.retired) throw new StorageError(410, "Receipt retired");
    if (this.workers.size >= 2) throw new StorageError(503, "Verification busy");
    const saved = this.readReceipt(row);
    const hash = await this.hash(this.target(saved.relative_path), row.final_version);
    if (hash.sha256 !== row.sha256 || hash.byte_length !== row.upload_length) {
      throw new StorageError(409, "Saved file failed verification");
    }
    return this.readReceipt(this.owned(device, row.upload_id));
  }

  async check(device: string, receipt: string, expected: string) {
    const row = this.receiptRow(device, receipt);
    if (row.retired) throw new StorageError(410, "Receipt retired");
    if (expected !== row.final_version) throw new StorageError(412, "Stale file version");
    let valid = true;
    try {
      await this.verify(device, receipt);
    } catch (err) {
      if (!(err instanceof StorageError) || ![409, 410].includes(err.status)) throw err;
      valid = false;
    }
    this.assertAvailable();
    for (const [key, proof] of this.evidence) {
      if (proof.expires <= this.now()) this.evidence.delete(key);
    }
    const evidence_id = randomUUID();
    this.evidence.set(receipt, { id: evidence_id, expires: this.now() + 60000, valid });
    return { evidence_id, valid };
  }

  async resolve(device: string, receipt: string, proof: string, confirm: boolean, authorize: () => void, expectedVersion?: string) {
    const row = this.receiptRow(device, receipt);
    if (expectedVersion && expectedVersion !== row.final_version) throw new StorageError(412, "Stale file version");
    const prior = this.evidence.get(receipt);
    if (!prior || prior.id !== proof || prior.valid !== confirm || prior.expires <= this.now()) {
      throw new StorageError(412, "Refresh verification");
    }
    this.evidence.delete(receipt);
    // Metadata alone cannot exclude an in-place edit with a restored timestamp.
    const current = await this.check(device, receipt, row.final_version);
    authorize();
    if (current.valid !== confirm) throw new StorageError(412, "File changed during verification");
    if (confirm) return this.readReceipt(this.owned(device, row.upload_id));
    this.retire(device, receipt);
  }

  private retire(device: string, receipt: string) {
    const row = this.receiptRow(device, receipt);
    this.db.prepare("UPDATE uploads SET retired=1 WHERE upload_id=?").run(row.upload_id);
  }

  cancel(device: string, id: string) {
    const row = this.owned(device, id);
    if (["COMMITTED", "COMMITTING", "HASHING"].includes(row.state)) {
      throw new StorageError(409, "Checking final result");
    }
    this.db.prepare("UPDATE uploads SET state='EXPIRED' WHERE upload_id=?").run(id);
    this.removeStage(row);
  }

  private removeStage(row: Upload) {
    const file = this.stage(row.upload_id);
    const stat = inspect(file);
    if (stat?.isFile() && identity(stat) === row.staged_id) unlinkSync(file);
  }

  cleanup() {
    this.assertAvailable();
    const cutoff = this.now() - 7 * 24 * 60 * 60 * 1000;
    this.db.prepare(`UPDATE uploads SET state='EXPIRED'
      WHERE state IN ('RECEIVING','SEALED','HASH_READY') AND touched < ?`).run(cutoff);
    const pending = this.db.prepare(`SELECT upload_id, staged_id FROM uploads
      WHERE upload_id=? AND state IN ('EXPIRED','COMMITTED')`);
    let removed = 0;
    for (const name of readdirSync(this.staging)) {
      if (!name.endsWith(".part")) continue;
      const row = pending.get(name.slice(0, -5));
      if (row) {
        this.removeStage(row as Upload);
        removed++;
      }
    }
    return removed;
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    for (const worker of this.workers) void worker.terminate();
    this.db.close();
  }
}
