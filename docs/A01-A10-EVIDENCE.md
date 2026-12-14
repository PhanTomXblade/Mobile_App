# Acceptance Matrix Evidence Pack (`A01–A10`)

Spec baseline: `Backup_Spec_Rev_1.2.pdf` (12 Dec 2026), page 21.  
Verification method: `pc_sha256_v1`.  
Environments tested in this pack:
* **Windows Connector (Packaged Electron):** Windows `10.0.26300`, Electron `45.7.0`, Node `24.23.0`, SQLite `3.54.1`, local NTFS (`E:\` / `C:\`), `Mobile Backup Probe.exe` / `Mobile Backup.exe` (`0.2.0`).
* **Android (Emulator):** `Medium_Phone_API_37.0(AVD) - 17` (Android 17, `API 37`), `com.backup.mobile` `0.2.0`.
* **Excluded / Unverified Environment:** Physical Android phones (including restrictive OEM hardware), physical LAN/mDNS/DHCP network transitions, and a separate clean Windows machine.

## Matrix Summary

| Case | Status | Verified Coverage (PC + Emulator) | Remaining Unverified (Physical / Release) |
|---|---|---|---|
| **A01 · Selection** | **PARTIAL / UNVERIFIED ON PHYSICAL** | `GalleryStateMapperTest` (filters, sections), `ConnectorRoundTripTest` (real MediaStore PNG paging & SHA-256 on API 37 emulator). | 100-mixed-file physical run + Android 14+ selected-access physical picker flow. |
| **A02 · Automatic work** | **PARTIAL / UNVERIFIED ON PHYSICAL** | `BackupWorkIntegrationTest` (`scheduleAuto`, `request`, `checkPolicy` Wi-Fi/charging gates, `snapshotGenerations`) on API 37 emulator. | Physical app kill + reboot survival & missed-signal reconciliation on hardware. |
| **A03 · Large transfer** | **PARTIAL / UNVERIFIED ON PHYSICAL** | `probe/connector.mjs --large-only` on packaged Windows (`4,294,967,296` B interrupted at `2,147,483,648` B, resumed in `475 ms`, SHA-256 `64d181bd2368068656a367b91a369e8a228a5c38d05fa9a68f22916e772aae48` in `2,331 ms`, `187,269,120` B peak working set); `ConnectorRoundTripTest` multi-PATCH (>4 MiB) on emulator. | 4 GiB upload/interrupt/rehash on physical phones. |
| **A04 · Storage faults** | **PARTIAL (PC VERIFIED; PHYSICAL UNVERIFIED)** | `scripts/verify-matrix.mjs` against `Mobile Backup Probe.exe`: same-name `photo.jpg` collision preserved both files (`sha1`: `39b1bf4b...`, `sha2`: `337010e3...`), `../../CON.exe` sanitized to `.../Media.bin` (`sha3`: `52fae5cd...`). `storage.test.ts` & `runtime.test.ts` verified disconnected/moved root -> `503`. | Physical external drive swap & disk-full during live phone transfer. |
| **A05 · Commit faults** | **PASSED ON PACKAGED PC + EMULATOR** | `probe/connector.mjs` (`prepared`, `published`, `recorded`, `cleaned` crash exit `83`, `489–505 ms` recovery -> `1` file, `1` receipt, `431ced69...`); `storage.test.ts` all 5 checkpoints (`before-intent`..`cleaned`); `scripts/verify-matrix.mjs` wrong-destination `403`. | Physical phone commit replay across Wi-Fi drop. |
| **A06 · Integrity / duplicates** | **PASSED ON PACKAGED PC + EMULATOR** | `scripts/verify-matrix.mjs`: `409 DUPLICATE_CANDIDATE`, in-place same-length edit with restored `mtime` -> `verify` `valid: false` -> `retire` `204` -> edited bytes (`bc5f8d07...`) preserved on disk -> new upload saved at `photo (cef61a5d-...).jpg` (`39b1bf4b...`). `storage.test.ts` corrupt staging rejected. | End-to-end physical phone UI confirmation of retired/re-uploaded entry. |
| **A07 · Trust / isolation** | **PARTIAL (EMULATOR + PC UNIT; PHYSICAL UNVERIFIED)** | `PairingClientTest` + `PairingDiscoveryIntegrationTest` (wrong cert `CERT_MISMATCH`, SAN/pin enforcement, blocked mDNS, reassigned QR IP, `EPERM`/`SecurityException` LAN error), `runtime.test.ts` (Alice vs Bob cross-device isolation + revocation `401`), `verify-matrix.mjs` (`403` wrong destination, `401` invalid token). | Physical Android 17 LAN permission toggle, real blocked mDNS on Wi-Fi router, real DHCP lease change. |
| **A08 · Recovery / cleanup** | **PARTIAL (PC + EMULATOR VERIFIED)** | `ConnectorRoundTripTest` (`importReceipts` + `ALREADY_BACKED_UP` dedupe), `verify-matrix.mjs` (retired receipt excluded from `GET /receipts`), `storage.test.ts` (7-day cleanup preserves running hash & pending commits). | Fresh physical phone reinstall & re-pair over LAN. |
| **A09 · UX / lifecycle** | **PARTIAL (COMPILED / UNIT; PHYSICAL UNVERIFIED)** | `BackupApp.kt`, `PairedPcCard.kt` (`rememberSaveable`), `GalleryStateMapperTest` (`Checking final result` + semantic tones), `BackupWorkIntegrationTest` (`CancelResult.CHECKING_FINAL_RESULT`), `:app:lintDebug` passed. | TalkBack pass, physical rotation/dark-mode walkthrough, close-to-tray/startup at sign-in on clean PC. |
| **A10 · Upgrade** | **PARTIAL (ROOM MIGRATION ONLY)** | `RoomMigrationTest` `v1 -> v2 -> v3` passed on `API 37` emulator (`4294967296` B rows preserved; legacy `simulated` receipt excluded from real backups). | Signed release APK/AAB upgrade rehearsal & installed Windows connector upgrade rehearsal. |

## Verification Commands & Recorded Digests

* **Contracts:** `npm --prefix contracts run typecheck && npm --prefix contracts test` -> **77/77** passed.
* **Connector unit/runtime:** `npm --prefix pc-app test` -> **11/11** passed (`runtime.test.ts`, `storage.test.ts`).
* **Packaged Windows probes:**
  * `node pc-app/probe/run.mjs "pc-app/build/probe/win-unpacked/Mobile Backup Probe.exe"` -> SHA-256 verified (`5,242,880` B, `259 ms` recovery).
  * `node pc-app/probe/connector.mjs "pc-app/build/probe/win-unpacked/Mobile Backup Probe.exe"` -> 4 fault points (`prepared`, `published`, `recorded`, `cleaned`) passed (`431ced6916a2a21a156e38701afe55bbd7f88969fbbfc56d7fe099d47f265460`).
  * `node pc-app/probe/connector.mjs "pc-app/build/probe/win-unpacked/Mobile Backup Probe.exe" --large-only` -> 4 GiB (`4,294,967,296` B) SHA-256 `64d181bd2368068656a367b91a369e8a228a5c38d05fa9a68f22916e772aae48`.
* **Independent Matrix Harness:** `node scripts/verify-matrix.mjs` -> passed (`A04` `sha1=39b1bf4b...`, `sha2=337010e3...`, `sha3=52fae5cd...`; `A06` `editedShaPreserved=bc5f8d07...`, `replacementSha=39b1bf4b...`; `A07/A08` `activeReceipts=3`).
* **Android Unit + Lint + Emulator Instrumentation:**
  * `npm run check && npm run android:lint` -> passed.
  * `adb shell am instrument -w -e pairingLink <live-probe-link> com.backup.mobile.test/androidx.test.runner.AndroidJUnitRunner` -> **4/4** passed (`BackupWorkIntegrationTest`, `ConnectorRoundTripTest`, `RoomMigrationTest`, `PairingDiscoveryIntegrationTest`).
