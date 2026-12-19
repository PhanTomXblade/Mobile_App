import {
  app, BrowserWindow, clipboard, dialog, ipcMain, Menu, nativeImage, safeStorage, session, shell, Tray,
  type IpcMainInvokeEvent,
} from "electron";
import { execFileSync } from "node:child_process";
import { realpathSync } from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { z } from "zod";
import { ConnectorRuntime, type ConnectorState, type KeyStore } from "./runtime.js";

const uuid = z.string().uuid();
const hostSchema = z.string().min(1).max(64);

let mainWindow: BrowserWindow | null = null;
let tray: Tray | null = null;
let runtime: ConnectorRuntime | null = null;
let quitting = false;
let lastTraySignature = "";
let lastTrayTooltip = "";
const loginArgs = ["--start-in-tray"];

// Preserve the existing connector profile, paired phones and Windows identity.
app.setName("CloudPc");
if (process.platform === "win32") app.setAppUserModelId("com.backup.mobile.connector");
if (!app.commandLine.hasSwitch("user-data-dir")) {
  app.setPath("userData", path.join(app.getPath("appData"), "mobile-backup-connector"));
}

function applyStartWithPc(enabled: boolean) {
  if (!app.isPackaged) return;
  try {
    app.setLoginItemSettings({
      openAtLogin: enabled,
      name: "CloudPc",
      path: process.execPath,
      args: enabled ? loginArgs : [],
    });
  } catch {
    // Ignore OS policy restrictions while retaining preference in runtime state.
  }
}

function setStartWithPc(enabled: boolean): ConnectorState {
  if (!runtime) throw new Error("Connector not ready");
  applyStartWithPc(enabled);
  return runtime.setStartWithPc(enabled);
}

function assetPath(name: string) {
  return path.join(app.getAppPath(), "assets", name);
}

function assertLocalSender(event: IpcMainInvokeEvent) {
  const senderUrl = event.senderFrame?.url ?? "";
  let actualPath: string;
  try {
    const parsed = new URL(senderUrl);
    if (parsed.protocol !== "file:") throw new Error("Non-file sender");
    actualPath = path.resolve(fileURLToPath(parsed));
  } catch {
    throw new Error("Untrusted IPC sender");
  }
  const expectedPath = path.resolve(assetPath("index.html"));
  const same = (a: string, b: string) =>
    process.platform === "win32" ? a.toLowerCase() === b.toLowerCase() : a === b;
  if (same(actualPath, expectedPath)) return;
  try {
    if (same(realpathSync.native(actualPath), realpathSync.native(expectedPath))) return;
  } catch {
    // Fall through to untrusted error if path cannot be resolved.
  }
  throw new Error("Untrusted IPC sender");
}

function showWindow() {
  if (!mainWindow || mainWindow.isDestroyed()) {
    createWindow();
  }
  if (!mainWindow) return;
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
}

function updateTray(state: ConnectorState) {
  if (!tray) return;
  const tooltip = `CloudPc — ${state.statusLabel}`.slice(0, 127);
  if (tooltip !== lastTrayTooltip) {
    lastTrayTooltip = tooltip;
    tray.setToolTip(tooltip);
  }
  const signature = JSON.stringify([
    state.statusLabel,
    state.startWithPc,
    state.devices.length,
    Boolean(state.destinationPath),
    Boolean(state.error),
    state.paused,
  ]);
  if (signature === lastTraySignature) return;
  lastTraySignature = signature;

  const menu = Menu.buildFromTemplate([
    { label: `CloudPc: ${state.statusLabel}`, enabled: false },
    { type: "separator" },
    { label: "Open CloudPc", click: () => showWindow() },
    {
      label: "Start with PC",
      type: "checkbox",
      checked: state.startWithPc,
      click: item => {
        if (runtime) setStartWithPc(item.checked);
      },
    },
    {
      label: state.devices.length > 0 ? "Add another phone (QR Code)" : "Pair a Phone (QR Code)",
      enabled: Boolean(state.destinationPath && !state.error),
      click: async () => {
        showWindow();
        if (!runtime) return;
        if (runtime.getState().devices.length > 0) {
          const chosen = await pickFolder("Choose a backup folder for this phone");
          if (chosen) {
            await runtime.createInvite(undefined, chosen).catch(err => {
              dialog.showErrorBox("CloudPc Pairing", err instanceof Error ? err.message : String(err));
            });
          }
        } else {
          await runtime.createInvite().catch(err => {
            dialog.showErrorBox("CloudPc Pairing", err instanceof Error ? err.message : String(err));
          });
        }
      },
    },
    {
      label: state.paused ? "Resume Receiving" : "Pause Receiving",
      enabled: Boolean(state.destinationPath),
      click: () => {
        runtime?.setPaused(!state.paused);
      },
    },
    {
      label: "Open Backup Folder",
      enabled: Boolean(state.destinationPath),
      click: () => {
        if (state.destinationPath) void shell.openPath(state.destinationPath);
      },
    },
    { type: "separator" },
    {
      label: "Quit",
      click: () => {
        quitting = true;
        app.quit();
      },
    },
  ]);
  tray.setContextMenu(menu);
}

function pushState(state: ConnectorState) {
  updateTray(state);
  if (mainWindow && !mainWindow.isDestroyed() && !mainWindow.webContents.isDestroyed()) {
    mainWindow.webContents.send("connector:state", state);
  }
}

function createWindow() {
  const win = new BrowserWindow({
    width: 780,
    height: 760,
    minWidth: 560,
    minHeight: 560,
    title: "CloudPc",
    icon: assetPath("cloudpc.ico"),
    show: true,
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(import.meta.dirname, "preload.cjs"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    },
  });

  win.webContents.setWindowOpenHandler(() => ({ action: "deny" }));
  win.webContents.on("will-attach-webview", event => {
    event.preventDefault();
  });
  win.webContents.on("will-navigate", (event, url) => {
    if (url !== pathToFileURL(assetPath("index.html")).href) {
      event.preventDefault();
    }
  });
  win.on("close", event => {
    if (!quitting && tray) {
      event.preventDefault();
      win.hide();
    }
  });
  win.on("closed", () => {
    if (mainWindow === win) mainWindow = null;
  });

  void win.loadFile(assetPath("index.html"));
  mainWindow = win;
}

async function pickFolder(title: string): Promise<string | null> {
  const defaultPath = runtime?.getState().destinationPath ?? undefined;
  const dialogOpts: Electron.OpenDialogOptions = {
    title,
    defaultPath,
    properties: ["openDirectory", "createDirectory"],
  };
  const result = mainWindow
    ? await dialog.showOpenDialog(mainWindow, dialogOpts)
    : await dialog.showOpenDialog(dialogOpts);
  if (result.canceled || result.filePaths.length === 0) return null;
  return result.filePaths[0];
}

function registerIpc() {
  function handle<A extends unknown[], R>(channel: string, fn: (...args: A) => Promise<R> | R) {
    ipcMain.handle(channel, (event, ...args) => {
      assertLocalSender(event);
      return fn(...(args as A));
    });
  }

  handle("connector:getState", () => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.getState();
  });

  handle("connector:chooseFolder", async () => {
    if (!runtime) throw new Error("Connector not ready");
    const chosen = await pickFolder("Choose a local NTFS backup folder");
    if (!chosen) return runtime.getState();
    return runtime.setDestination(chosen);
  });

  handle("connector:addPhone", async () => {
    if (!runtime) throw new Error("Connector not ready");
    const chosen = await pickFolder("Choose a backup folder for this phone");
    if (!chosen) return runtime.getState();
    return runtime.createInvite(undefined, chosen);
  });

  handle("connector:openFolder", async () => {
    const dest = runtime?.getState().destinationPath;
    if (dest) await shell.openPath(dest);
  });

  handle("connector:setPaused", (paused: unknown) => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.setPaused(z.boolean().parse(paused));
  });

  handle("connector:setStartWithPc", (enabled: unknown) => {
    return setStartWithPc(z.boolean().parse(enabled));
  });

  handle("connector:setHost", (address: unknown) => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.setSelectedHost(hostSchema.parse(address));
  });

  handle("connector:createInvite", (replaceDeviceId?: unknown) => {
    if (!runtime) throw new Error("Connector not ready");
    const id = replaceDeviceId === undefined ? undefined : uuid.parse(replaceDeviceId);
    return runtime.createInvite(id);
  });

  handle("connector:dismissInvite", () => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.dismissInvite();
  });

  handle("connector:resolveApproval", (approved: unknown) => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.resolveApproval(z.boolean().parse(approved));
  });

  handle("connector:revokeDevice", (id: unknown) => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.revokeDevice(uuid.parse(id));
  });

  handle("connector:runCleanup", () => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.runCleanup();
  });

  handle("connector:refresh", () => {
    if (!runtime) throw new Error("Connector not ready");
    return runtime.refreshNetwork();
  });

  handle("connector:copyInviteLink", () => {
    const link = runtime?.getState().invite?.link;
    if (!link) return false;
    clipboard.writeText(link);
    return true;
  });
}

function createKeyStore(): KeyStore {
  if (process.platform !== "win32") return safeStorage;
  const shell = path.join(process.env.SystemRoot!, "System32/WindowsPowerShell/v1.0/powershell.exe");
  const runDpapi = (method: "Protect" | "Unprotect", base64Input: string) => {
    const script = [
      "$ErrorActionPreference = 'Stop'",
      "Add-Type -AssemblyName System.Security",
      "$bytes = [Convert]::FromBase64String([Console]::In.ReadToEnd().Trim())",
      `$out = [Security.Cryptography.ProtectedData]::${method}($bytes, $null, 'CurrentUser')`,
      "[Console]::Write([Convert]::ToBase64String($out))",
    ].join("\n");
    return execFileSync(shell, ["-NoProfile", "-NonInteractive", "-Command", script], {
      input: base64Input,
      encoding: "utf8",
      windowsHide: true,
      timeout: 15_000,
    }).trim();
  };
  return {
    encryptString: data =>
      Buffer.from(runDpapi("Protect", Buffer.from(data, "utf8").toString("base64")), "base64"),
    decryptString: data => {
      try {
        return Buffer.from(runDpapi("Unprotect", data.toString("base64")), "base64").toString("utf8");
      } catch {
        // Support existing identity files written by Electron safeStorage.
        return safeStorage.decryptString(data);
      }
    },
  };
}

async function bootstrap() {
  const locked = app.requestSingleInstanceLock();
  if (!locked) {
    app.quit();
    return;
  }

  app.on("second-instance", (_event, argv) => {
    if (!argv.includes("--start-in-tray")) showWindow();
  });

  app.on("window-all-closed", () => {
    // Keep the tray connector running until Quit is selected.
  });

  app.on("before-quit", event => {
    if (runtime && !quitting) {
      quitting = true;
      event.preventDefault();
      void runtime.stop().finally(() => {
        runtime = null;
        app.quit();
      });
    } else if (runtime) {
      event.preventDefault();
      const active = runtime;
      runtime = null;
      void active.stop().finally(() => app.quit());
    }
  });

  await app.whenReady();

  session.defaultSession.setPermissionRequestHandler((_wc, _permission, callback) => callback(false));
  session.defaultSession.setPermissionCheckHandler(() => false);

  const icon = nativeImage.createFromPath(assetPath("cloudpc-tray.png"));
  tray = new Tray(icon);
  tray.on("click", () => showWindow());
  tray.on("double-click", () => showWindow());

  runtime = new ConnectorRuntime({
    dataDir: app.getPath("userData"),
    keyStore: createKeyStore(),
    onStateChange: pushState,
    onApprovalRequest: () => {
      showWindow();
    },
  });

  registerIpc();
  if (!process.argv.includes("--start-in-tray")) createWindow();
  const initialState = await runtime.start();
  applyStartWithPc(initialState.startWithPc);
  pushState(initialState);
}

void bootstrap().catch(err => {
  console.error("Bootstrap failed:", err);
  app.quit();
});
