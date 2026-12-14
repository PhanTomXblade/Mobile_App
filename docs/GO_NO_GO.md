# Week 1 Risk Spikes — Go / No-Go Sheet

Spec baseline: `Backup_Spec_Rev_1.2.pdf` (12 Dec 2026), `Backup_Risk_Reduction_Plan.pdf`.  
Status: **Windows & Android 17 Emulator Probes Complete; Physical 3-Phone Hardware Trials Pending**.

## Spike Summary

| Spike | Target Runtime | Result | Key Measurements | Fallback Decision |
|---|---|---|---|---|
| **(a) Packaged Electron + HTTPS + tus + `node:sqlite`** | Packaged Electron `45.7.0` / Node `24.23.0` / SQLite `3.54.1` on Windows `10.0.26300` (`Mobile Backup Probe.exe`) | **GO (with hardening)** | `probe/run.mjs`: resume at `2,097,152` B in `259 ms`, startup RSS `103.97 MB`, `5,242,880` B verified.<br>`probe/connector.mjs --large-only` (4 GiB): resume at `2,147,483,648` B in `475 ms`, transfer `18,190 ms`, sealed SHA-256 in `2,331 ms`, peak working set `187,269,120` B (`178.6 MiB`).<br>`probe/connector.mjs` fault exit (`prepared`, `published`, `recorded`, `cleaned`): `489–505 ms` recovery, `1` file, `1` receipt. | **`node:sqlite` confirmed GO** (no `better-sqlite3` fallback needed).<br>**Custom tus handler confirmed GO** in production `pc-app/src/server.ts` (avoiding `@tus/server` stream issues while matching tus 1.0.0 headers).<br>**Direct Windows DPAPI (`ProtectedData`) adopted** in `pc-app/src/main.ts` after probe exposed a `~10s` `Local State` flush delay in Electron 45 `safeStorage` that broke `identity.bin` decryption after a first-launch crash. |
| **(b) NTFS same-volume no-replace publish & file identity** | Local NTFS volumes (`C:\`, `D:\`, `E:\`) via `pc-app/src/volume.ts` & `storage.ts` | **GO** | `storage.test.ts` (11/11 tests): `linkSync` no-replace publish, `stat` bigint `dev:ino:birthtimeNs:size:mtimeNs` version binding, reserved-name/traversal sanitization, protected `.mobile-backup-*` staging ACLs, non-NTFS/network-share rejection. | Stay on NTFS-only + `linkSync` + `unlinkSync` with durable `COMMITTING` intent before link; no native N-API `MoveFileEx` addon required. |
| **(c) Android 4 GiB upload under WorkManager / user-initiated transfer** | Physical Android phones (3 devices incl. restrictive OEM) | **PENDING PHYSICAL PHONES** | **Emulator proxy verified:** `ConnectorRoundTripTest` (>4 MiB multi-PATCH interrupt + `HEAD` resume + `DELETE` cancel) & `BackupWorkIntegrationTest` passed on `Medium_Phone_API_37.0(AVD) - 17`.<br>**Physical 3-phone 4 GiB trials:** `UNVERIFIED` (`adb devices` has no physical hardware attached). | **Pre-committed rule:** If physical Week 1 success rate on restrictive OEM is `< 60%` for unattended 4 GiB transfers, mark large videos **user-started only** and surface `"Open app to finish"` while keeping the queue durable. |
| **(d) Android 17 LAN permission, blocked mDNS & reassigned QR IP** | Android 17 (`API 37`) physical phone + emulator | **PARTIAL (Emulator Verified; Physical Hardware Pending)** | **Emulator verified:** `PairingDiscoveryIntegrationTest` on `API 37` emulator verified `PcDiscovery` (`NsdManager`) timeout without crash, reassigned QR IP recovery via `LanDiscovery` with pinned TLS intact, blocked-mDNS `CERT_MISMATCH` rejection, DHCP port update, and `SecurityException` / `EPERM` distinct LAN-permission error translation in `PairingClient` / `ConnectorClient`.<br>**Physical Android 17 toggle test:** `UNVERIFIED`. | **IP-first QR + mDNS secondary confirmed GO:** QR carries LAN IP + port + 64-hex SPKI pin + nonce; `NsdManager` is fallback-only and every candidate passes full pinned TLS + hostname verification. |

## Open Physical Gate (Required Before Moving Step 1 Items to `[x]`)

Record the following on **3 physical Android phones** (including at least 1 restrictive OEM and 1 Android 17 device) against the installed Windows build (`Mobile Backup Setup 0.2.0.exe`):

| Device / Model | Android OS & Build | OEM Battery Mode | 4 GiB 1-Run Completion | 4 GiB Interrupted Completion | Peak Mobile RAM / Temp Disk | Recovery Time | LAN Grant / Blocked mDNS / Reassigned IP |
|---|---|---|---|---|---|---|---|
| Phone 1 (Android 17) | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ |
| Phone 2 (Mainstream) | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ |
| Phone 3 (Restrictive OEM) | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ | _Pending_ |
