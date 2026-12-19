import { createHash, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { PairingQr, PairingRequestResponse } from "../../contracts/src/wire.js";
import { StorageError } from "./volume.js";

export const PENDING_TTL_MS = 120_000;

type Code = { nonce: string; expires: number; replace?: string; folderPath?: string };
type Pending = {
  id: string;
  device: string;
  name: string;
  secret: string;
  expires: number;
  folderPath?: string;
  approved?: boolean;
};

export type Device = { id: string; name: string; folderPath?: string | null };

function secret() {
  return randomBytes(32).toString("base64url");
}

function tokenHash(token: string) {
  return createHash("sha256").update(token).digest("hex");
}

function hashesEqual(a: string, b: string): boolean {
  const left = Buffer.from(a, "hex");
  const right = Buffer.from(b, "hex");
  return left.length === 32 && left.length === right.length && timingSafeEqual(left, right);
}

// Only one locally generated invitation can be active. The phone cannot supply
// an existing device ID or read its catalog without explicit approval at the PC.
export class Pairing {
  private db: DatabaseSync;
  private code?: Code;
  private pending?: Pending;

  constructor(
    dbPath: string,
    private approve: (phone: string, previous?: string, folderPath?: string) => Promise<boolean>,
    private changed: () => void = () => {},
    private now = Date.now
  ) {
    this.db = new DatabaseSync(dbPath);
    this.db.exec("PRAGMA journal_mode = WAL; PRAGMA synchronous = FULL; PRAGMA busy_timeout = 5000;");
    this.db.exec("CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash TEXT UNIQUE NOT NULL, folder_path TEXT)");
    const cols = this.db.prepare("PRAGMA table_info(devices)").all() as Array<{ name: string }>;
    if (!cols.some(col => col.name === "folder_path")) {
      this.db.exec("ALTER TABLE devices ADD COLUMN folder_path TEXT");
    }
  }

  list(): Device[] {
    return (this.db.prepare("SELECT id, name, folder_path AS folderPath FROM devices ORDER BY name").all() as Device[]).map(row => ({
      id: String(row.id),
      name: String(row.name),
      folderPath: row.folderPath ? String(row.folderPath) : null,
    }));
  }

  deviceFolder(id: string): string | null {
    const row = this.db.prepare("SELECT folder_path FROM devices WHERE id=?").get(id) as { folder_path?: string | null } | undefined;
    return row?.folder_path ? String(row.folder_path) : null;
  }

  pendingInviteFolder(): string | undefined {
    return this.code?.folderPath;
  }

  pendingExchangeFolder(id: string): string | undefined {
    if (!this.pending || this.pending.id !== id) return undefined;
    return this.pending.folderPath ?? (this.pending.device ? this.deviceFolder(this.pending.device) ?? undefined : undefined);
  }

  invite(host: string, port: number, fingerprint: string, replace?: string, folderPath?: string) {
    if (replace && !this.list().some(d => d.id === replace)) throw new StorageError(404, "Unknown device");
    this.pending = undefined;
    const nonce = secret();
    this.code = { nonce: tokenHash(nonce), expires: this.now() + 180_000, replace, folderPath };
    return PairingQr.parse("backuppair://" + host + ":" + port + "?fp=" + fingerprint + "&n=" + nonce);
  }

  dismiss() {
    this.code = undefined;
  }

  request(nonce: string, name: string) {
    const code = this.code;
    if (!code || !hashesEqual(code.nonce, tokenHash(nonce)) || this.now() >= code.expires) {
      throw new StorageError(410, "Pairing code expired");
    }
    this.code = undefined;
    const previous = this.list().find(d => d.id === code.replace);
    const folderPath = code.folderPath ?? previous?.folderPath ?? undefined;
    const exchange = secret();
    const pending: Pending = {
      id: randomUUID(), name: name.replace(/[\p{Cc}\p{Cf}]/gu, "").trim() || "Android",
      device: previous?.id ?? randomUUID(), secret: tokenHash(exchange), expires: this.now() + PENDING_TTL_MS, folderPath,
    };
    this.pending = pending;
    this.approve(pending.name, previous?.name, folderPath).then(
      answer => { pending.approved = answer; },
      () => { pending.approved = false; }
    );
    return PairingRequestResponse.parse({
      request_id: pending.id, exchange_secret: exchange, expires_at: new Date(pending.expires).toISOString()
    });
  }

  exchange(id: string, exchangeSecret: string) {
    const pending = this.pending;
    if (!pending || pending.id !== id || pending.expires <= this.now()) {
      throw new StorageError(410, "Request expired");
    }
    if (!hashesEqual(pending.secret, tokenHash(exchangeSecret)) || pending.approved === false) {
      this.pending = undefined;
      throw new StorageError(403, "Pairing denied");
    }
    if (pending.approved === undefined) return null;
    const token = secret();
    this.db.prepare(
      "INSERT INTO devices (id, name, token_hash, folder_path) VALUES (?, ?, ?, ?) " +
      "ON CONFLICT(id) DO UPDATE SET name=excluded.name, token_hash=excluded.token_hash, " +
      "folder_path=COALESCE(excluded.folder_path, devices.folder_path)"
    ).run(pending.device, pending.name, tokenHash(token), pending.folderPath ?? null);
    this.pending = undefined;
    this.changed();
    return { device_id: pending.device, device_token: token };
  }

  authenticate(header?: string) {
    const token = header?.match(/^Bearer ([a-zA-Z0-9_-]{43})$/)?.[1];
    const row = token && this.db.prepare("SELECT id FROM devices WHERE token_hash=?").get(tokenHash(token));
    if (!row) throw new StorageError(401, "Pair this phone again");
    return String(row.id);
  }

  revoke(id: string) {
    if (this.pending?.device === id) this.pending = undefined;
    if (this.code?.replace === id) this.code = undefined;
    this.db.prepare("DELETE FROM devices WHERE id=?").run(id);
    this.changed();
  }

  close() {
    this.db.close();
  }
}
