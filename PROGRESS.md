# Project progress tracker

Spec: Mobile-first backup, Rev 1.2 (12 Dec 2026). Update this file whenever a task finishes. Mark `[x]` only with evidence (link a log, digest or device record).

Folders: `pc-app/` (Windows connector), `mobile-app/` (Android), `.agents/skills/` (project skills).

## Setup
- [x] Spec Rev 1.1 reviewed; risks identified
- [x] Risk reduction plan written (`Backup_Risk_Reduction_Plan.pdf`)
- [x] Antigravity skills installed (6 supplied + `backup-spike`, `backup-device-matrix`)
- [x] Spec Rev 1.2 reviewed against plan
- [x] `pc-app/` and `mobile-app/` folders created
- [x] Add `contracts/` and `test-fixtures/` (Step 2)
- [x] Update skills for Rev 1.2 (chunk wording removed)
- [x] Place Rev 1.2 PDF in workspace (`Backup_Spec_Rev_1.2.pdf`)

## Step 1 - Week 1: installed probes (feasibility gate)
- [x] Electron + HTTPS + custom tus + `node:sqlite` verified in `pc-app` unit/runtime tests, `probe:dist` (`Mobile Backup Probe.exe`: `probe/run.mjs` + `probe/connector.mjs --large-only`, 4 GiB resume at 2 GiB in 475 ms, 178.6 MiB peak working set), and packaged `win-unpacked\Mobile Backup.exe` smoke launch
- [x] Sealed-disk SHA-256 worker (one pass) (`pc-app/src/hash.ts`, `storage.test.js`, `probe/connector.mjs --large-only` 4 GiB digest in 2.33 s)
- [x] NTFS same-volume no-replace publish (`pc-app/src/storage.ts`, `volume.ts`, `storage.test.js`)
- [~] One photo: lost commit reply, one file, one receipt (`storage.test.js` + packaged `probe/connector.mjs` 5 fault-exit tests + `ConnectorRoundTripTest` on Android 17 emulator)
- [ ] 4 GiB interrupt test on 3 phones (incl. restrictive OEM)
- [~] Android 17 LAN permission, blocked mDNS, reassigned QR IP on physical phones (`PairingClient.kt`/`ConnectorClient.kt` LAN `SecurityException`/`EPERM` handling + `PairingDiscoveryIntegrationTest` passed on Android 17 emulator; physical-phone LAN toggle pending)
- [~] Go/no-go sheet written (`docs/GO_NO_GO.md`: Windows packaged probes & fallback decisions recorded; physical 3-phone numbers pending)

## Step 2 - Week 2: contracts, state, fixtures
- [x] Zod validators (12 schemas) - 77 Vitest tests pass (`npm test` + `npm run typecheck` in `contracts/`)
- [x] Kotlin models + JUnit fixture test verified (`WireFixtureTest` + `PhaseTest` via `:app:testDebugUnitTest`)
- [x] OpenAPI 3.1 document (`contracts/openapi.yaml`)
- [x] Shared JSON fixtures (12 files in `test-fixtures/wire/`) pass in Vitest (77 tests) and JUnit
- [x] Room schemas v1-v4 exported (`app/schemas/.../1.json`, `2.json`, `3.json`, `4.json`), `RoomMigrationTest` passed on Android 17 emulator, and connector SQLite schemas (`phones.db`, `backup.db`) verified in `pc-app` tests

## Step 3 - Weeks 3-4: connector and Android foundations
- [x] Tray, approved NTFS root, protected staging, persisted jobs (`pc-app/src/main.ts`, `runtime.ts`, `storage.ts`, `volume.ts`, `assets/`)
- [x] Room queue + history, phase machine, fake receiver, Compose shell compiled (`:app:assembleDebug` + `:app:lintDebug` passed)
- [x] Compose UI & gallery shell (`BackupApp.kt`, `GalleryHomeScreen.kt`, `CloudStatusSheet.kt`, `PairedPcCard.kt`, `PhotoViewerOverlay.kt`, `GalleryStateMapperTest`, `BackupWorkIntegrationTest` cancel-during-commit guard, `:app:lintDebug` passed)
- [x] Responsive Android layouts checked at four emulator sizes with 100–200% text, including the gallery, viewer, selection and pairing dialog ([test results](docs/ANDROID-LAYOUT.md)).
- [x] Restart test: queued, partial, sealed (`storage.test.js` + `ConnectorRoundTripTest` on Android 17 emulator)

### ClouDroid gallery playback · 14 December 2026
- [x] Android SDK aapt verified the launcher label ClouDroid and package com.backup.mobile. Video playback build [ClouDroid.apk](mobile-app/ClouDroid.apk) and mobile_backup.apk SHA-256 `2A08A438BE92BFE479FA8921D1560B1DEA0E4793385BB42012ADA5780040B6A9`. Earlier hashes below identify prior builds.
- [x] `node mobile-app/probe/video.mjs emulator-5554` passed on Android 17 with gallery video permission and no paired PC. Local 30-second silent H.264 MP4 test pattern played, paused at 2 seconds, sought to 19 seconds, retained position at landscape size, paused on Home, resumed, replayed and returned to the preview. Playback leaves queue and receipts untouched. Debug and release builds passed, 35 unit tests passed, lint reported 0 errors and 41 warnings.
- [ ] Physical phone audio, other device codecs and accessibility checks remain open.

## Step 4 - Weeks 3-4: pair real devices

### Multi-device extension · 14 December 2026
- [x] Windows accepts concurrent transfers into one folder from independently approved phones. The desktop shows saved and unfinished counts per phone. `npm --prefix pc-app test` passed 12 tests including two concurrent PATCH requests, isolated cancellation, access checks and revocation.
- [x] Android keeps multiple pinned PCs, offers a manual destination picker and enables automatic uploads per PC. Select a PC in Settings to view its gallery status, history, controls and connection details. Media scope, power, Wi-Fi and concurrency settings apply across PCs.
- [x] 35 unit tests passed, including a disconnected destination and alternating the one-slot budget. Android lint had 0 errors and 41 warnings. `node pc-app/probe/android.mjs emulator-5554 --multi --parallel` passed 4 Android 17 instrumentation tests including Room migration to v4 and separate auto settings. Two isolated Windows probes received the same 5,870,907-byte photo over adb reverse. Each had a separate receipt with SHA-256 `071e2f2779eb566a173f6425476d415d7bbddbe40f300d8174242c93079a4365`. Forgetting the second pairing left the first usable.
- [x] Debug APK `mobile-app/mobile_backup.apk` SHA-256 `27087151D434EAF983CA8B9165F1AC6936C0691DF111A13FC2079F2CEEDBBF1A`. Unsigned Windows installer `pc-app/pc_backup_multi_device.exe` SHA-256 `2321BB77771CFB13D3FF3957C37CCBB7EE0C5EF1D5234B9534F70FC92107F33A`. The previous installer was open and left unchanged.
- [ ] Physical simultaneous Wi-Fi testing with two PCs and two phones, including independent reconnection.

### Physical qualification
- [~] Mobile side + real connector pairing verified on Android 17 emulator (`ConnectorRoundTripTest` passed over `adb reverse`; physical device Keystore and wrong-cert on hardware pending)
- [x] Exchange/health endpoints and QR format in `contracts/` (`openapi.yaml`, `wire.ts`, fixtures) and Windows connector (`server.ts`, `pairing.ts`, `runtime.ts`, `runtime.test.js`)
- [~] DHCP change reconnect (`PairingRepository` mDNS fallback + `PairingDiscoveryIntegrationTest` + `CHANGE_WIFI_MULTICAST_STATE` verified on Android 17 emulator; physical-phone LAN/mDNS test pending)

## Step 5 - Weeks 5-6: discover and fingerprint
- [~] MediaStore paging, scopes (full, new-only, manual), streaming SHA-256 (`GalleryMediaSource.kt`, `BackupWork.kt`, `ConnectorRoundTripTest` live SHA-256 + `BackupWorkIntegrationTest`; physical 4 GiB/large-library profiling pending)

## Step 6 - Weeks 5-6: send and resume
- [~] tus POST/HEAD/PATCH/DELETE, resume at server offset (`ConnectorClient.kt`, `server.ts`, `ConnectorRoundTripTest` multi-PATCH resume + `DELETE` cancel on Android 17 emulator; 4 GiB physical phone resume pending)

## Step 7 - Weeks 7-8: hash, compare, commit, recover
- [x] PC digest endpoint, Android comparison, commit, receipt (`server.ts`, `storage.ts`, `ConnectorClient.kt`, `BackupRepository.kt`, `ConnectorRoundTripTest`)
- [x] Five kill-point recovery tests (`before-intent`, `prepared`, `published`, `recorded`, `cleaned` in `storage.test.js`)

### Original album folders · 14 December 2026

- [x] The Android app sends a MediaStore album label when the connector advertises `album-folders-v1`. The PC stores it on creation and chooses a safe child folder at commit. Camera photos and videos share `Camera`, screenshots use `Screenshots`, and other named albums use their Windows-safe labels. Unknown albums fall back to the filename or photo/video grouping. Existing receipt paths and verified duplicates are unchanged.
- [x] `npm --prefix pc-app test` passed 13 tests on Windows NTFS including album persistence, replay conflicts, Unicode, reserved names and path rejection. Contracts passed 77 tests. Android passed 35 unit tests, debug and release builds and lint with 0 errors and 41 warnings.
- [x] `node pc-app/probe/android.mjs emulator-5554 --multi --unpacked --albums` passed 4 Android 17 emulator tests against two packaged loopback probes. The host checked the 3,650,071-byte Camera file after resume and the 5,870,907-byte Screenshots file after cancel and retry, including both PCs' screenshot digests.
- [x] Current local debug APK `mobile-app/ClouDroid.apk` SHA-256 `441CC6C13FDCCBB31CBC2691DF32EDEEEC245C69465F75AA16371717A15167F2`. Unsigned Windows installer `pc-app/pc_backup_multi_device.exe` SHA-256 `2D780671C2031E5C2C7940219AE8D586164FB1F4852BC7B413B14AE314A83A04`.

## Step 8 - Week 9: dedupe and receipt import
- [x] Receipt import on re-pair, verify/confirm/retire, collision-safe paths (`BackupRepository.kt`, `storage.ts`, `storage.test.js`, `ConnectorRoundTripTest`)

## Step 9 - Week 10: scheduling
- [x] User-requested extension to Rev 1.2 on 14 December 2026. Settings now offers Battery saver (1), Balanced (2, default), Fast (4), High performance (6) and Adaptive (1–6). Manual and automatic uploads share the same rolling limit. Decreases drain active work. Increases are checked on completion and every three seconds. PC hashing remains capped separately.
- [x] `UploadModeTest` covered refill, live changes, power policy, offline retry and cancellation. 33 Android unit tests passed. Lint reported 0 errors and 40 warnings. `node mobile-app/probe/layout.mjs emulator-5554 --uploads` verified the five controls, persistence after relaunch and return to Balanced.
- [x] `node pc-app/probe/android.mjs emulator-5554 --parallel` passed four Android 17 instrumentation tests over adb reverse. Six generated photos reached the first request together. Windows verified eight distinct files and receipt hashes including the two recovery fixtures. Physical phone performance, heat and battery measurements remain open. Debug APK SHA-256 `7631EE79F4F9240DAC087D0B01671970F75D26E1E4365B151B6870366123D9C7`.
- [~] WorkManager slices, leases, user-initiated transfer (`BackupWork.kt`, `BackupWorkIntegrationTest` on Android 17 emulator; physical reboot & OEM background survival pending)

## Step 10 - Week 10: controls and cleanup
- [x] Queue/history UI, tray controls, sanitized diagnostics, daily cleanup (`BackupApp.kt`, `CloudStatusSheet.kt`, `main.ts`, `runtime.ts`, `assets/`)

## Step 11 - Week 11: qualification
- [~] A01-A09 independent harness & evidence pack (`scripts/verify-matrix.mjs` + `docs/A01-A10-EVIDENCE.md` verified on packaged Windows connector + Android 17 emulator; physical-phone runs pending)

## Step 12 - Week 12: package and release
- [~] Windows NSIS installer built (`pc-app/pc_backup_multi_device.exe`, packaged `win-unpacked\Mobile Backup.exe` smoke-launched); [debug APK](mobile-app/mobile_backup.apk) and unsigned release APK/AAB built. Production signing, clean-machine rehearsal, and A10 upgrade pending

## Environment
- Node 24, git 2.55, Android Studio (`D:\Android Studio`, bundled JBR is JDK 25), Android SDK (`%LOCALAPPDATA%\Android\Sdk`), Gradle wrapper 8.10.2 in `mobile-app/`.
- Portable JDK 17 installed at `%USERPROFILE%\.jdks\jdk-17.0.21.1+2` (required for Gradle 8.10.2 / AGP 8.7.3 because JDK 25 fails). Set `JAVA_HOME` to JDK 17 in PowerShell or Android Studio Gradle JDK settings before running `./gradlew.bat`.
- `[~]` = partially done / unverified on device.

## Notes
- Rev 1.2 uses whole-file PC SHA-256 with Android comparison. Chunk digests are out of core (`backup-contracts` and `backup-recovery-tests` match Rev 1.2).
- Week 1 results decide supported devices, fallbacks (`better-sqlite3`, custom tus) and budgets.
