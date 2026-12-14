module.exports = {
  appId: "com.backup.mobile.probe",
  productName: "Mobile Backup Probe",
  extraMetadata: { main: "probe/main.mjs", name: "mobile-backup-probe" },
  files: ["probe/main.mjs", "build/pc-app/src/**", "build/contracts/src/**"],
  directories: { output: "build/probe" },
  win: { signAndEditExecutable: false },
  nsis: {
    oneClick: true, perMachine: false, runAfterFinish: false,
    createDesktopShortcut: false, createStartMenuShortcut: false
  }
};
