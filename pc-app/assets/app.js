const api = window.connectorApi;

const el = id => document.getElementById(id);

const statusCard = el("status-card");
const statusBadge = el("status-badge");
const statusLabel = el("status-label");
const statusDetail = el("status-detail");
const metricActive = el("metric-active");
const metricSpeed = el("metric-speed");
const metricCommitted = el("metric-committed");
const metricPort = el("metric-port");
const btnPause = el("btn-pause");
const btnRefresh = el("btn-refresh");

const approvalCard = el("approval-card");
const approvalTitle = el("approval-title");
const approvalDetail = el("approval-detail");
const btnApprove = el("btn-approve");
const btnDeny = el("btn-deny");

const destPath = el("dest-path");
const destId = el("dest-id");
const btnChooseFolder = el("btn-choose-folder");
const btnOpenFolder = el("btn-open-folder");

const hostSelect = el("host-select");
const btnPair = el("btn-pair");
const invitePanel = el("invite-panel");
const qrImage = el("qr-image");
const inviteExpiry = el("invite-expiry");
const inviteFolder = el("invite-folder");
const inviteLink = el("invite-link");
const btnCopyLink = el("btn-copy-link");
const btnDismissInvite = el("btn-dismiss-invite");

const deviceList = el("device-list");
const noDevices = el("no-devices");

const cleanupMeta = el("cleanup-meta");
const chkStartWithPc = el("chk-start-with-pc");
const btnCleanup = el("btn-cleanup");
const certFp = el("cert-fp");
const logBox = el("log-box");

let latestState = null;
let pendingRevokeId = null;
let lastHostsKey = "";
let lastDevicesKey = "";

function toneFor(status) {
  switch (status) {
    case "ready":
      return { tone: "verified", badge: "Verified ready", badgeClass: "badge-verified" };
    case "transferring":
      return { tone: "transferring", badge: "Transferring", badgeClass: "badge-transferring" };
    case "error":
      return { tone: "failed", badge: "Attention needed", badgeClass: "badge-failed" };
    case "paused":
      return { tone: "waiting", badge: "Paused", badgeClass: "badge-waiting" };
    default:
      return { tone: "waiting", badge: "Setup needed", badgeClass: "badge-waiting" };
  }
}

function formatSpeed(bps) {
  if (!bps || bps <= 0) return "—";
  if (bps >= 1024 * 1024 * 1024) return `${(bps / (1024 * 1024 * 1024)).toFixed(2)} GB/s`;
  if (bps >= 1024 * 1024) return `${(bps / (1024 * 1024)).toFixed(1)} MB/s`;
  if (bps >= 1024) return `${Math.round(bps / 1024)} KB/s`;
  return `${bps} B/s`;
}

function render(state) {
  latestState = state;
  const { tone, badge, badgeClass } = toneFor(state.status);
  statusCard.dataset.tone = tone;
  statusBadge.className = `badge ${badgeClass}`;
  statusBadge.textContent = badge;
  statusLabel.textContent = state.statusLabel;
  statusDetail.textContent = state.statusDetail;

  metricActive.textContent = String(state.activeUploads);
  metricSpeed.textContent = formatSpeed(state.transferBytesPerSec);
  metricCommitted.textContent = String(state.committedCount);
  metricPort.textContent = state.port ? String(state.port) : "—";

  btnPause.disabled = !state.destinationPath;
  btnPause.textContent = state.paused ? "Resume" : "Pause";

  destPath.textContent = state.destinationPath ?? "No folder selected";
  destId.textContent = state.destinationId ? `Destination ID: ${state.destinationId}` : "";
  btnOpenFolder.disabled = !state.destinationPath;

  const canPair = Boolean(state.destinationPath && state.port && !state.error);
  btnPair.disabled = !canPair;
  btnPair.textContent = state.devices.length ? "Add another phone" : "Show QR Code";
  btnCleanup.disabled = !canPair;

  const hostsKey = JSON.stringify({ selected: state.selectedHost, hosts: state.hosts });
  if (hostsKey !== lastHostsKey) {
    lastHostsKey = hostsKey;
    hostSelect.innerHTML = "";
    for (const host of state.hosts) {
      const opt = document.createElement("option");
      opt.value = host.address;
      opt.textContent = host.virtual ? `${host.label} [virtual]` : host.label;
      opt.selected = host.address === state.selectedHost;
      hostSelect.appendChild(opt);
    }
  }

  if (state.pendingApproval) {
    approvalCard.classList.remove("hidden");
    approvalTitle.textContent = `Approve "${state.pendingApproval.phoneName}"?`;
    const folderNote = state.pendingApproval.folderPath
      ? ` Backups folder: ${state.pendingApproval.folderPath}.`
      : "";
    approvalDetail.textContent = state.pendingApproval.previousName
      ? `This will re-pair and replace the token for "${state.pendingApproval.previousName}".${folderNote}`
      : `Confirm that you scanned the QR code from your own phone.${folderNote}`;
  } else {
    approvalCard.classList.add("hidden");
  }

  if (state.invite) {
    invitePanel.classList.remove("hidden");
    qrImage.src = state.invite.qrDataUrl;
    inviteFolder.textContent = state.invite.folderPath ? `Backup folder: ${state.invite.folderPath}` : "";
    inviteLink.textContent = state.invite.link;
    const secs = Math.max(0, Math.ceil((state.invite.expiresAt - Date.now()) / 1000));
    inviteExpiry.textContent = `(expires in ${secs}s)`;
  } else {
    invitePanel.classList.add("hidden");
    qrImage.removeAttribute("src");
    inviteFolder.textContent = "";
    inviteLink.textContent = "";
    inviteExpiry.textContent = "";
  }

  const devicesKey = JSON.stringify({
    devices: state.devices,
    pendingRevokeId,
    canPair,
    destinationPath: state.destinationPath,
  });
  if (devicesKey !== lastDevicesKey) {
    lastDevicesKey = devicesKey;
    deviceList.innerHTML = "";
    noDevices.classList.toggle("hidden", state.devices.length > 0);
    for (const device of state.devices) {
      const li = document.createElement("li");
      li.className = "device-item";

      const info = document.createElement("div");
      const name = document.createElement("div");
      name.className = "device-name";
      name.textContent = device.name;
      const id = document.createElement("div");
      id.className = "muted small mono";
      id.textContent = device.id;
      const counts = document.createElement("div");
      counts.className = "small";
      const deviceFolder = device.folderPath ?? state.destinationPath;
      counts.textContent = deviceFolder
        ? `${device.saved} saved · ${device.pending} unfinished · ${deviceFolder}`
        : "Choose a folder to see backups";
      info.append(name, counts, id);

      const actions = document.createElement("div");
      actions.className = "actions";

      const repairBtn = document.createElement("button");
      repairBtn.type = "button";
      repairBtn.className = "btn btn-secondary";
      repairBtn.textContent = "Re-pair";
      repairBtn.disabled = !canPair;
      repairBtn.addEventListener("click", () => run(() => api.createInvite(device.id)));

      const revokeBtn = document.createElement("button");
      revokeBtn.type = "button";
      revokeBtn.className = "btn btn-danger";
      revokeBtn.textContent = pendingRevokeId === device.id ? "Confirm Revoke" : "Revoke";
      revokeBtn.addEventListener("click", () => {
        if (pendingRevokeId !== device.id) {
          pendingRevokeId = device.id;
          render(latestState);
          return;
        }
        pendingRevokeId = null;
        void run(() => api.revokeDevice(device.id));
      });

      actions.append(repairBtn, revokeBtn);
      li.append(info, actions);
      deviceList.appendChild(li);
    }
  }

  cleanupMeta.textContent = state.lastCleanupAt
    ? `Last staging cleanup: ${new Date(state.lastCleanupAt).toLocaleString()}`
    : "Daily staging cleanup runs automatically.";
  chkStartWithPc.checked = Boolean(state.startWithPc);
  certFp.textContent = state.certFingerprint
    ? `TLS certificate SHA-256: ${state.certFingerprint}`
    : "";
  logBox.textContent = state.logs.length > 0 ? state.logs.join("\n") : "No events yet.";
}

async function run(action) {
  try {
    const next = await action();
    if (next) render(next);
  } catch (err) {
    statusCard.dataset.tone = "failed";
    statusDetail.textContent = err instanceof Error ? err.message : String(err);
  }
}

btnChooseFolder.addEventListener("click", () => void run(() => api.chooseFolder()));
btnOpenFolder.addEventListener("click", () => void api.openFolder());
btnPause.addEventListener("click", () => {
  if (!latestState) return;
  void run(() => api.setPaused(!latestState.paused));
});
btnRefresh.addEventListener("click", () => void run(() => api.refresh()));
hostSelect.addEventListener("change", () => void run(() => api.setHost(hostSelect.value)));
btnPair.addEventListener("click", () => {
  if (latestState?.devices?.length) {
    void run(() => api.addPhone());
  } else {
    void run(() => api.createInvite());
  }
});
btnDismissInvite.addEventListener("click", () => void run(() => api.dismissInvite()));
btnCopyLink.addEventListener("click", async () => {
  if (!latestState?.invite) return;
  const copied = await api.copyInviteLink();
  if (!copied) return;
  btnCopyLink.textContent = "Copied";
  setTimeout(() => {
    btnCopyLink.textContent = "Copy Link";
  }, 1500);
});
btnApprove.addEventListener("click", () => void run(() => api.resolveApproval(true)));
btnDeny.addEventListener("click", () => void run(() => api.resolveApproval(false)));
btnCleanup.addEventListener("click", () => {
  void run(async () => {
    const res = await api.runCleanup();
    return res.state;
  });
});
chkStartWithPc.addEventListener("change", () => {
  void run(() => api.setStartWithPc(chkStartWithPc.checked));
});

setInterval(() => {
  if (latestState?.invite) {
    const secs = Math.max(0, Math.ceil((latestState.invite.expiresAt - Date.now()) / 1000));
    inviteExpiry.textContent = `(expires in ${secs}s)`;
  }
}, 1000);

api.onState(render);
void run(() => api.getState());
