import { contextBridge, ipcRenderer, type IpcRendererEvent } from "electron";
import type { ConnectorState } from "./runtime.js";

export type ConnectorApi = {
  getState: () => Promise<ConnectorState>;
  chooseFolder: () => Promise<ConnectorState>;
  addPhone: () => Promise<ConnectorState>;
  openFolder: () => Promise<void>;
  setPaused: (paused: boolean) => Promise<ConnectorState>;
  setStartWithPc: (enabled: boolean) => Promise<ConnectorState>;
  setHost: (address: string) => Promise<ConnectorState>;
  createInvite: (replaceDeviceId?: string) => Promise<ConnectorState>;
  dismissInvite: () => Promise<ConnectorState>;
  resolveApproval: (approved: boolean) => Promise<ConnectorState>;
  revokeDevice: (id: string) => Promise<ConnectorState>;
  runCleanup: () => Promise<{ removed: number; state: ConnectorState }>;
  refresh: () => Promise<ConnectorState>;
  copyInviteLink: () => Promise<boolean>;
  onState: (listener: (state: ConnectorState) => void) => () => void;
};

const api: ConnectorApi = {
  getState: () => ipcRenderer.invoke("connector:getState"),
  chooseFolder: () => ipcRenderer.invoke("connector:chooseFolder"),
  addPhone: () => ipcRenderer.invoke("connector:addPhone"),
  openFolder: () => ipcRenderer.invoke("connector:openFolder"),
  setPaused: paused => ipcRenderer.invoke("connector:setPaused", paused),
  setStartWithPc: enabled => ipcRenderer.invoke("connector:setStartWithPc", enabled),
  setHost: address => ipcRenderer.invoke("connector:setHost", address),
  createInvite: replaceDeviceId => ipcRenderer.invoke("connector:createInvite", replaceDeviceId),
  dismissInvite: () => ipcRenderer.invoke("connector:dismissInvite"),
  resolveApproval: approved => ipcRenderer.invoke("connector:resolveApproval", approved),
  revokeDevice: id => ipcRenderer.invoke("connector:revokeDevice", id),
  runCleanup: () => ipcRenderer.invoke("connector:runCleanup"),
  refresh: () => ipcRenderer.invoke("connector:refresh"),
  copyInviteLink: () => ipcRenderer.invoke("connector:copyInviteLink"),
  onState: listener => {
    const handler = (_event: IpcRendererEvent, state: ConnectorState) => listener(state);
    ipcRenderer.on("connector:state", handler);
    return () => ipcRenderer.removeListener("connector:state", handler);
  },
};

contextBridge.exposeInMainWorld("connectorApi", api);
