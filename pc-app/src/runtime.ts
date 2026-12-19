import { execFile } from "node:child_process";
import { createHash } from "node:crypto";
import { promisify } from "node:util";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import type { Server } from "node:https";
import { hostname, networkInterfaces } from "node:os";
import path from "node:path";
import Bonjour from "bonjour-service";
import QRCode from "qrcode";
import { identity } from "./identity.js";
import { Pairing, PENDING_TTL_MS, type Device } from "./pairing.js";
import { connector } from "./server.js";
import { Storage, StorageError } from "./storage.js";

export type KeyStore = {
  encryptString: (data: string) => Buffer;
  decryptString: (data: Buffer) => string;
};

export type LanHost = {
  address: string;
  label: string;
  virtual: boolean;
};

export type PendingApproval = {
  phoneName: string;
  previousName?: string;
  folderPath?: string;
};

export type ActiveInvite = {
  link: string;
  qrDataUrl: string;
  expiresAt: number;
  replaceDeviceId?: string;
  folderPath?: string;
};

export type StatusKind = "needs_folder" | "ready" | "transferring" | "paused" | "error";

export type ConnectorState = {
  status: StatusKind;
  statusLabel: string;
  statusDetail: string;
  destinationPath: string | null;
  destinationId: string | null;
  paused: boolean;
  port: number | null;
  certFingerprint: string | null;
  hosts: LanHost[];
  selectedHost: string;
  devices: (Device & { pending: number; saved: number })[];
  pendingApproval: PendingApproval | null;
  invite: ActiveInvite | null;
  activeUploads: number;
  committedCount: number;
  transferBytesPerSec: number;
  startWithPc: boolean;
  lastCleanupAt: string | null;
  logs: string[];
  error: string | null;
};

type Config = {
  destinationPath?: string;
  originalRoot?: string;
  paused?: boolean;
  startWithPc?: boolean;
  preferredHost?: string;
  port?: number;
};

export type RuntimeOptions = {
  dataDir: string;
  keyStore: KeyStore;
  enableMdns?: boolean;
  preferredPort?: number;
  onStateChange?: (state: ConnectorState) => void;
  onApprovalRequest?: (approval: PendingApproval) => void;
};

const VIRTUAL_ADAPTER = /vethernet|wsl|hyper-v|virtualbox|vmware|docker|loopback|tailscale|wireguard/i;
const DEFAULT_PORT = 8443;
const CLEANUP_INTERVAL_MS = 24 * 60 * 60 * 1000;
const INVITE_TTL_MS = 180_000;
const MAX_LOGS = 40;

function isPrivateRfc1918(ip: string) {
  const parts = ip.split(".").map(Number);
  if (parts.length !== 4 || parts.some(n => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  return (
    parts[0] === 10 ||
    (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) ||
    (parts[0] === 192 && parts[1] === 168)
  );
}

async function lanHosts(): Promise<LanHost[]> {
  const shell = path.join(process.env.SystemRoot!, "System32/WindowsPowerShell/v1.0/powershell.exe");
  const script = [
    "$ErrorActionPreference = 'Stop'",
    "$physical = (Get-NetAdapter -Physical | Where-Object Status -eq 'Up').ifIndex",
    "Get-NetConnectionProfile | Where-Object { $_.InterfaceIndex -in $physical } |",
    "Sort-Object { if ($_.NetworkCategory -eq 'Private') { 0 } else { 1 } } |",
    "ForEach-Object { Get-NetIPAddress -InterfaceIndex $_.InterfaceIndex -AddressFamily IPv4 } |",
    "Where-Object { $_.AddressState -eq 'Preferred' } |",
    "Select-Object -ExpandProperty IPAddress"
  ].join("\n");
  let addresses: string[] = [];
  try {
    const result = await promisify(execFile)(shell, ["-NoProfile", "-NonInteractive", "-Command", script],
      { windowsHide: true, timeout: 15000 });
    addresses = result.stdout.trim().split(/\s+/).filter(Boolean);
  } catch {
    // Fall back to empty list (localhost only) if PowerShell inspection fails.
  }
  return listLanHosts(addresses);
}

export function listLanHosts(addresses: string[] = []): LanHost[] {
  const nets = networkInterfaces();
  const candidates: LanHost[] = [];
  for (const [name, entries] of Object.entries(nets)) {
    if (!entries) continue;
    for (const entry of entries) {
      if (entry.internal || entry.family !== "IPv4" || VIRTUAL_ADAPTER.test(name) || !addresses.includes(entry.address)) continue;
      if (!isPrivateRfc1918(entry.address) && !entry.address.startsWith("169.254.")) continue;
      candidates.push({
        address: entry.address,
        label: `${name} (${entry.address})`,
        virtual: VIRTUAL_ADAPTER.test(name),
      });
    }
  }
  candidates.sort((a, b) => {
    if (a.virtual !== b.virtual) return a.virtual ? 1 : -1;
    const aPriv = isPrivateRfc1918(a.address);
    const bPriv = isPrivateRfc1918(b.address);
    if (aPriv !== bPriv) return aPriv ? -1 : 1;
    return a.address.localeCompare(b.address);
  });
  if (candidates.length === 0) {
    candidates.push({ address: "127.0.0.1", label: "Localhost (127.0.0.1)", virtual: false });
  }
  return candidates;
}

type BonjourHandle = {
  destroy: (cb?: () => void) => void;
};

export class ConnectorRuntime {
  private readonly configPath: string;
  private readonly identityPath: string;
  private readonly phonesDbPath: string;
  private readonly backupDbPath: string;
  private readonly enableMdns: boolean;

  private hosts = listLanHosts();
  private networkTimer?: NodeJS.Timeout;
  private refreshingHosts = false;
  private selectedAddress() {
    return this.hosts.find(h => h.address === this.config.preferredHost)?.address ?? this.hosts[0].address;
  }

  private config: Config = {};
  private tls?: { cert: string; key: string };
  private certFingerprint: string | null = null;
  private pairing?: Pairing;
  private storage?: Storage;
  private readonly extraStorages = new Map<string, Storage>();
  private server?: Server;
  private port: number | null = null;
  private mdns?: BonjourHandle;

  private pendingResolver?: {
    info: PendingApproval;
    resolve: (approved: boolean) => void;
    timer: NodeJS.Timeout;
  };
  private inviteTimer?: NodeJS.Timeout;
  private cleanupTimer?: NodeJS.Timeout;
  private speedDecayTimer?: NodeJS.Timeout;
  private speedSamples: Array<{ at: number; bytes: number }> = [];
  private lastSpeedEmit = 0;
  private invite: ActiveInvite | null = null;
  private lastCleanupAt: string | null = null;
  private error: string | null = null;
  private readonly logs: string[] = [];

  constructor(private readonly options: RuntimeOptions) {
    mkdirSync(options.dataDir, { recursive: true });
    this.configPath = path.join(options.dataDir, "config.json");
    this.identityPath = path.join(options.dataDir, "identity-san.bin");
    this.phonesDbPath = path.join(options.dataDir, "phones.db");
    this.backupDbPath = path.join(options.dataDir, "backup.db");
    this.enableMdns = options.enableMdns ?? true;
  }

  private log(message: string) {
    const stamp = new Date().toLocaleTimeString([], { hour12: false });
    this.logs.unshift(`[${stamp}] ${message}`);
    if (this.logs.length > MAX_LOGS) this.logs.length = MAX_LOGS;
  }

  private loadConfig(): Config {
    if (!existsSync(this.configPath)) return {};
    try {
      const parsed = JSON.parse(readFileSync(this.configPath, "utf8")) as Config;
      return typeof parsed === "object" && parsed ? parsed : {};
    } catch {
      return {};
    }
  }

  private saveConfig() {
    writeFileSync(this.configPath, JSON.stringify(this.config, null, 2), "utf8");
  }

  private emit() {
    this.options.onStateChange?.(this.getState());
  }

  private recordBytes(count: number) {
    const now = Date.now();
    this.speedSamples.push({ at: now, bytes: count });
    this.pruneSpeedSamples(now);
    if (this.speedDecayTimer) clearTimeout(this.speedDecayTimer);
    this.speedDecayTimer = setTimeout(() => {
      this.speedSamples = [];
      this.speedDecayTimer = undefined;
      this.emit();
    }, 1800);
    this.speedDecayTimer.unref();
    if (now - this.lastSpeedEmit >= 350) {
      this.lastSpeedEmit = now;
      this.emit();
    }
  }

  private pruneSpeedSamples(now: number) {
    const cutoff = now - 2000;
    while (this.speedSamples.length > 0 && this.speedSamples[0].at < cutoff) {
      this.speedSamples.shift();
    }
  }

  private currentSpeedBytesPerSec(): number {
    const now = Date.now();
    this.pruneSpeedSamples(now);
    if (this.speedSamples.length === 0) return 0;
    const total = this.speedSamples.reduce((sum, s) => sum + s.bytes, 0);
    const spanMs = Math.max(250, now - this.speedSamples[0].at);
    return Math.round((total * 1000) / spanMs);
  }

  private clearApproval(approved: boolean) {
    if (!this.pendingResolver) return;
    const current = this.pendingResolver;
    this.pendingResolver = undefined;
    clearTimeout(current.timer);
    current.resolve(approved);
    if (!approved) this.pruneUnusedExtraStorages();
  }

  private clearInvite() {
    if (this.inviteTimer) {
      clearTimeout(this.inviteTimer);
      this.inviteTimer = undefined;
    }
    this.invite = null;
    this.pairing?.dismiss();
    this.pruneUnusedExtraStorages();
  }

  private dbPathFor(folderPath: string): string {
    const root = path.resolve(folderPath).toLowerCase();
    const original = (this.config.originalRoot ?? this.config.destinationPath ?? folderPath).toLowerCase();
    const suffix = createHash("sha256").update(root).digest("hex");
    return root === original ? this.backupDbPath : path.join(this.options.dataDir, suffix + ".db");
  }

  private storageKey(folderPath: string): string {
    return path.resolve(folderPath).toLowerCase();
  }

  private openStorage(folderPath: string): Storage {
    const normalized = path.resolve(folderPath);
    const key = normalized.toLowerCase();
    if (this.storage && this.config.destinationPath && this.storageKey(this.config.destinationPath) === key) {
      return this.storage;
    }
    const cached = this.extraStorages.get(key);
    if (cached) return cached;
    const created = new Storage(normalized, this.dbPathFor(normalized));
    this.extraStorages.set(key, created);
    return created;
  }

  private resolveStorage(deviceId?: string, folderPath?: string): Storage {
    if (folderPath) return this.openStorage(folderPath);
    if (deviceId) {
      const assigned = this.pairing?.deviceFolder(deviceId);
      if (assigned) return this.openStorage(assigned);
    }
    if (!this.storage) throw new StorageError(503, "Choose an approved NTFS backup folder before continuing");
    return this.storage;
  }

  private pruneUnusedExtraStorages() {
    const activeKeys = new Set<string>();
    if (this.config.destinationPath) activeKeys.add(this.storageKey(this.config.destinationPath));
    if (this.invite?.folderPath) activeKeys.add(this.storageKey(this.invite.folderPath));
    if (this.pendingResolver?.info.folderPath) activeKeys.add(this.storageKey(this.pendingResolver.info.folderPath));
    for (const device of this.pairing?.list() ?? []) {
      if (device.folderPath) activeKeys.add(this.storageKey(device.folderPath));
    }
    for (const [key, store] of this.extraStorages) {
      if (activeKeys.has(key)) continue;
      try {
        store.close();
      } catch {
        // Ignore close failures while pruning unreferenced handles.
      }
      this.extraStorages.delete(key);
    }
  }

  private closeAllExtraStorages() {
    for (const store of this.extraStorages.values()) {
      try {
        store.close();
      } catch {
        // Ignore close failures during shutdown.
      }
    }
    this.extraStorages.clear();
  }

  private async stopMdns() {
    if (!this.mdns) return;
    const mdns = this.mdns;
    this.mdns = undefined;
    await new Promise<void>(resolve => {
      const timer = setTimeout(resolve, 3000);
      timer.unref();
      try {
        mdns.destroy(() => {
          clearTimeout(timer);
          resolve();
        });
      } catch {
        clearTimeout(timer);
        resolve();
      }
    });
  }

  private async restartMdns() {
    await this.stopMdns();
    if (this.port && this.certFingerprint && this.storage) {
      this.startMdns(this.port, this.certFingerprint, this.storage.destinationId);
    }
  }

  private async stopService() {
    if (this.cleanupTimer) {
      clearInterval(this.cleanupTimer);
      this.cleanupTimer = undefined;
    }
    if (this.speedDecayTimer) {
      clearTimeout(this.speedDecayTimer);
      this.speedDecayTimer = undefined;
    }
    this.speedSamples = [];
    this.clearInvite();
    this.clearApproval(false);
    await this.stopMdns();
    if (this.server) {
      const srv = this.server;
      this.server = undefined;
      this.port = null;
      await new Promise<void>(resolve => {
        const timer = setTimeout(resolve, 3000);
        timer.unref();
        try {
          srv.close(() => {
            clearTimeout(timer);
            resolve();
          });
          srv.closeAllConnections?.();
        } catch {
          clearTimeout(timer);
          resolve();
        }
      });
    }
    this.closeAllExtraStorages();
    if (this.storage) {
      this.storage.close();
      this.storage = undefined;
    }
  }

  private listen(srv: Server, preferredPort: number): Promise<number> {
    const bindHost = this.enableMdns ? "0.0.0.0" : this.selectedAddress();
    return new Promise((resolve, reject) => {
      const onError = (err: NodeJS.ErrnoException) => {
        if (err.code === "EADDRINUSE" && preferredPort !== 0) {
          srv.removeListener("error", onError);
          srv.once("error", reject);
          srv.listen(0, bindHost, () => {
            const addr = srv.address();
            resolve(typeof addr === "object" && addr ? addr.port : 0);
          });
          return;
        }
        reject(err);
      };
      srv.once("error", onError);
      srv.listen(preferredPort, bindHost, () => {
        srv.removeListener("error", onError);
        const addr = srv.address();
        resolve(typeof addr === "object" && addr ? addr.port : 0);
      });
    });
  }

  private startMdns(port: number, fingerprint: string, destinationId: string) {
    const address = this.selectedAddress();
    if (!this.enableMdns || address === "127.0.0.1") return;
    try {
      const BonjourCtor = (Bonjour as unknown as { default?: typeof Bonjour }).default ?? Bonjour;
      const instance = new BonjourCtor({ interface: address, multicast: true } as Partial<Bonjour.ServiceConfig>, () => this.log("LAN discovery unavailable"));
      const serviceName = `CloudPc (${hostname().slice(0, 32)})`;
      const service = instance.publish({
        disableIPv6: true,
        name: serviceName,
        type: "mobilebackup",
        protocol: "tcp",
        port,
        txt: { fp: fingerprint, id: destinationId },
      });
      const records = service.records.bind(service);
      service.records = () => records().filter(record => record.type !== "A" || record.data === address);
      this.mdns = instance;
      this.log(`Advertising _mobilebackup._tcp on port ${port}`);
    } catch (err) {
      this.log(`mDNS unavailable: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  private async startDestination(folderPath: string) {
    if (!this.tls || !this.certFingerprint || !this.pairing) {
      throw new Error("Identity or pairing database is not initialized");
    }
    const store = new Storage(folderPath, this.dbPathFor(folderPath));
    const srv = connector(
      this.tls,
      (deviceId, targetFolder) => this.resolveStorage(deviceId, targetFolder),
      this.pairing,
      () => Boolean(this.config.paused),
      event => {
        this.log(event);
        this.emit();
      },
      count => {
        this.recordBytes(count);
      },
    );
    try {
      const preferredPort = this.options.preferredPort ?? this.config.port ?? DEFAULT_PORT;
      const boundPort = await this.listen(srv, preferredPort);
      this.storage = store;
      this.server = srv;
      this.port = boundPort;
      this.error = null;
      this.lastCleanupAt = new Date().toISOString();
      this.startMdns(boundPort, this.certFingerprint, store.destinationId);
      const primaryKey = this.storageKey(folderPath);
      for (const device of this.pairing.list()) {
        if (!device.folderPath || this.storageKey(device.folderPath) === primaryKey) continue;
        try {
          this.openStorage(device.folderPath);
        } catch (err) {
          this.log(`Backup folder unavailable for ${device.name}: ${err instanceof Error ? err.message : String(err)}`);
        }
      }
      this.cleanupTimer = setInterval(() => {
        try {
          if (!this.storage) return;
          let removed = this.storage.cleanup();
          for (const extra of this.extraStorages.values()) {
            removed += extra.cleanup();
          }
          this.lastCleanupAt = new Date().toISOString();
          this.log(`Daily cleanup complete (${removed} expired file(s) removed)`);
          this.emit();
        } catch (err) {
          this.error = err instanceof Error ? err.message : String(err);
          this.log(`Cleanup check failed: ${this.error}`);
          this.emit();
        }
      }, CLEANUP_INTERVAL_MS);
      this.cleanupTimer.unref();
      this.log(`Connector listening on port ${boundPort}`);
    } catch (err) {
      try {
        srv.close();
      } catch {
        // ignore
      }
      store.close();
      throw err;
    }
  }

  async start(): Promise<ConnectorState> {
    this.config = this.loadConfig();
    if (this.enableMdns) {
      this.hosts = await lanHosts();
      this.networkTimer = setInterval(async () => {
        if (this.refreshingHosts) return;
        this.refreshingHosts = true;
        try {
          const hosts = await lanHosts();
          if (!this.networkTimer) return;
          const previous = this.selectedAddress();
          this.hosts = hosts;
          const nextAddress = this.selectedAddress();
          if (nextAddress !== previous && this.config.destinationPath) {
            if (this.invite) this.clearInvite();
            await this.restartMdns();
            this.log(`Network interface changed (${previous} -> ${nextAddress})`);
            this.emit();
          }
        } finally {
          this.refreshingHosts = false;
        }
      }, 30000);
      this.networkTimer.unref();
    }
    try {
      const id = await identity(this.identityPath, this.options.keyStore);
      this.tls = id.tls;
      this.certFingerprint = id.fingerprint;

      this.pairing = new Pairing(
        this.phonesDbPath,
        (phoneName, previousName, folderPath) => new Promise<boolean>(resolve => {
          this.clearApproval(false);
          const info: PendingApproval = { phoneName, previousName, folderPath };
          const timer = setTimeout(() => {
            this.clearApproval(false);
            this.log("Pairing request timed out");
            this.emit();
          }, PENDING_TTL_MS);
          timer.unref();
          this.pendingResolver = { info, resolve, timer };
          this.log("Pairing approval requested");
          this.options.onApprovalRequest?.(info);
          this.emit();
        }),
        () => {
          this.emit();
        },
      );
    } catch (err) {
      this.error = err instanceof Error ? err.message : String(err);
      this.log(`Connector initialization failed: ${this.error}`);
      const state = this.getState();
      this.emit();
      return state;
    }

    if (this.config.destinationPath) {
      try {
        await this.startDestination(this.config.destinationPath);
      } catch (err) {
        this.error = err instanceof Error ? err.message : String(err);
        this.log(`Backup folder unavailable: ${this.error}`);
      }
    } else {
      this.log("Select a local NTFS folder to start receiving backups");
    }
    const state = this.getState();
    this.emit();
    return state;
  }

  async setDestination(folderPath: string): Promise<ConnectorState> {
    const normalized = path.resolve(folderPath);
    const previous = this.config.destinationPath;
    await this.stopService();
    try {
      await this.startDestination(normalized);
      this.config.originalRoot ??= previous ?? normalized;
      this.config.destinationPath = normalized;
      this.saveConfig();
      this.log("Backup folder approved");
    } catch (err) {
      this.error = err instanceof Error ? err.message : String(err);
      this.log(`Cannot use folder: ${this.error}`);
      if (previous && previous !== normalized) {
        try {
          await this.startDestination(previous);
        } catch {
          // Keep the new error visible.
        }
      }
    }
    const state = this.getState();
    this.emit();
    return state;
  }

  setPaused(paused: boolean): ConnectorState {
    this.config.paused = paused;
    this.saveConfig();
    this.log(paused ? "Receiving paused" : "Receiving resumed");
    const state = this.getState();
    this.emit();
    return state;
  }

  setStartWithPc(enabled: boolean): ConnectorState {
    this.config.startWithPc = enabled;
    this.saveConfig();
    this.log(enabled ? "Start with PC enabled" : "Start with PC disabled");
    const state = this.getState();
    this.emit();
    return state;
  }

  async setSelectedHost(address: string): Promise<ConnectorState> {
    const hosts = this.hosts;
    if (!hosts.some(h => h.address === address)) {
      throw new StorageError(400, "Selected host is not an active local address");
    }
    this.config.preferredHost = address;
    this.saveConfig();
    if (this.invite) {
      this.clearInvite();
    }
    if (this.config.destinationPath && this.server) {
      await this.restartMdns();
      this.log(`Switched advertised host to ${address}`);
    }
    const state = this.getState();
    this.emit();
    return state;
  }

  async createInvite(replaceDeviceId?: string, folderPath?: string): Promise<ConnectorState> {
    if (!this.pairing || !this.certFingerprint || !this.storage || !this.port) {
      throw new StorageError(503, "Choose an approved NTFS backup folder before pairing");
    }
    if (this.enableMdns && this.selectedAddress() === "127.0.0.1") {
      throw new StorageError(503, "Connect to a Wi-Fi or Ethernet network to pair");
    }
    const targetFolder = folderPath
      ? path.resolve(folderPath)
      : (replaceDeviceId ? this.pairing.deviceFolder(replaceDeviceId) ?? this.config.destinationPath : this.config.destinationPath);
    if (!targetFolder) {
      throw new StorageError(503, "Choose an approved NTFS backup folder before pairing");
    }
    // Validate and initialize the chosen NTFS folder before emitting a pairing QR code.
    this.openStorage(targetFolder);
    const hosts = this.hosts;
    const host =
      this.config.preferredHost && hosts.some(h => h.address === this.config.preferredHost)
        ? this.config.preferredHost
        : hosts[0].address;
    const link = this.pairing.invite(host, this.port, this.certFingerprint, replaceDeviceId, targetFolder);
    const qrDataUrl = await QRCode.toDataURL(link, { margin: 1, width: 240 });
    if (this.inviteTimer) clearTimeout(this.inviteTimer);
    const expiresAt = Date.now() + INVITE_TTL_MS;
    this.invite = { link, qrDataUrl, expiresAt, replaceDeviceId, folderPath: targetFolder };
    this.pruneUnusedExtraStorages();
    this.inviteTimer = setTimeout(() => {
      this.clearInvite();
      this.emit();
    }, INVITE_TTL_MS);
    this.inviteTimer.unref();
    this.log(replaceDeviceId ? "Generated re-pair QR code" : "Generated pairing QR code");
    const state = this.getState();
    this.emit();
    return state;
  }

  dismissInvite(): ConnectorState {
    this.clearInvite();
    const state = this.getState();
    this.emit();
    return state;
  }

  resolveApproval(approved: boolean): ConnectorState {
    this.clearApproval(approved);
    if (approved) this.clearInvite();
    this.log(approved ? "Pairing approved" : "Pairing denied");
    const state = this.getState();
    this.emit();
    return state;
  }

  revokeDevice(id: string): ConnectorState {
    if (!this.pairing) throw new StorageError(503, "Pairing is not initialized");
    this.pairing.revoke(id);
    this.pruneUnusedExtraStorages();
    this.log("Device access revoked");
    const state = this.getState();
    this.emit();
    return state;
  }

  runCleanup(): { removed: number; state: ConnectorState } {
    if (!this.storage) throw new StorageError(503, "Backup folder is not active");
    let removed = this.storage.cleanup();
    for (const extra of this.extraStorages.values()) {
      removed += extra.cleanup();
    }
    this.lastCleanupAt = new Date().toISOString();
    this.log(`Manual cleanup complete (${removed} expired file(s) removed)`);
    const state = this.getState();
    this.emit();
    return { removed, state };
  }

  async refreshNetwork(): Promise<ConnectorState> {
    if (this.enableMdns) {
      const previous = this.selectedAddress();
      this.hosts = await lanHosts();
      if (this.selectedAddress() !== previous && this.config.destinationPath) {
        return this.setDestination(this.config.destinationPath);
      }
    }
    return this.refresh();
  }

  refresh(): ConnectorState {
    const state = this.getState();
    this.emit();
    return state;
  }

  getState(): ConnectorState {
    const hosts = this.hosts;
    const selectedHost =
      this.config.preferredHost && hosts.some(h => h.address === this.config.preferredHost)
        ? this.config.preferredHost
        : hosts[0].address;
    const summary = this.storage?.summary();
    const counts = this.storage?.phoneCounts();
    const paused = Boolean(this.config.paused);
    const devicesRaw = this.pairing?.list() ?? [];
    const primaryKey = this.config.destinationPath ? this.storageKey(this.config.destinationPath) : null;
    const assignedExtraStores = new Set<Storage>();
    for (const d of devicesRaw) {
      if (d.folderPath && this.storageKey(d.folderPath) !== primaryKey) {
        const extra = this.extraStorages.get(this.storageKey(d.folderPath));
        if (extra) assignedExtraStores.add(extra);
      }
    }
    let activeUploads = summary?.activeUploads ?? 0;
    let committedCount = summary?.committedCount ?? 0;
    for (const extra of assignedExtraStores) {
      const extraSummary = extra.summary();
      activeUploads += extraSummary.activeUploads;
      committedCount += extraSummary.committedCount;
    }
    const networkMissing = Boolean(summary && this.enableMdns && selectedHost === "127.0.0.1");
    const folderError = networkMissing
      ? "Connect to a Wi-Fi or Ethernet network" : summary && !summary.available
      ? "Reconnect the approved backup folder"
      : this.error;

    let status: StatusKind;
    let statusLabel: string;
    let statusDetail: string;

    const transferBytesPerSec = this.currentSpeedBytesPerSec();
    const speedLabel = transferBytesPerSec >= 1024 * 1024
      ? `${(transferBytesPerSec / (1024 * 1024)).toFixed(1)} MB/s`
      : transferBytesPerSec >= 1024
        ? `${Math.round(transferBytesPerSec / 1024)} KB/s`
        : transferBytesPerSec > 0
          ? `${transferBytesPerSec} B/s`
          : null;

    if (this.error && !this.storage) {
      status = "error";
      statusLabel = "Attention needed";
      statusDetail = this.error;
    } else if (!this.config.destinationPath) {
      status = "needs_folder";
      statusLabel = "Choose backup folder";
      statusDetail = "Select a local NTFS folder where phone photos and videos will be saved.";
    } else if (folderError || !this.storage || !this.port) {
      status = "error";
      statusLabel = networkMissing ? "Connect to Wi-Fi or Ethernet" : "Check backup folder";
      statusDetail = folderError ?? "Reconnect the approved NTFS backup folder.";
    } else if (paused) {
      status = "paused";
      statusLabel = "Paused";
      statusDetail = "Receiving is paused. Phones will wait until you resume.";
    } else if (activeUploads > 0 || transferBytesPerSec > 0) {
      status = "transferring";
      statusLabel = `Receiving (${Math.max(1, activeUploads)} active)`;
      statusDetail = speedLabel
        ? `Listening on ${selectedHost}:${this.port} • ${speedLabel}`
        : `Listening on ${selectedHost}:${this.port} and verifying incoming media.`;
    } else {
      status = "ready";
      statusLabel = "Ready for backups";
      statusDetail = `Listening on ${selectedHost}:${this.port}. Paired phones can back up automatically.`;
    }

    return {
      status,
      statusLabel,
      statusDetail,
      destinationPath: this.config.destinationPath ?? null,
      destinationId: summary?.destinationId ?? null,
      paused,
      port: this.port,
      certFingerprint: this.certFingerprint,
      hosts,
      selectedHost,
      devices: devicesRaw.map(device => {
        const folder = device.folderPath ?? this.config.destinationPath ?? null;
        const devKey = device.folderPath ? this.storageKey(device.folderPath) : null;
        const devCounts = devKey && devKey !== primaryKey
          ? this.extraStorages.get(devKey)?.phoneCounts()
          : counts;
        return {
          ...device,
          folderPath: folder,
          ...(devCounts?.get(device.id) ?? { pending: 0, saved: 0 }),
        };
      }),
      pendingApproval: this.pendingResolver?.info ?? null,
      invite: this.invite && this.invite.expiresAt > Date.now() ? this.invite : null,
      activeUploads,
      committedCount,
      transferBytesPerSec,
      startWithPc: this.config.startWithPc ?? true,
      lastCleanupAt: this.lastCleanupAt,
      logs: [...this.logs],
      error: folderError ?? null,
    };
  }

  async stop(): Promise<void> {
    clearInterval(this.networkTimer);
    this.networkTimer = undefined;
    await this.stopService();
    this.pairing?.close();
    this.pairing = undefined;
  }
}
