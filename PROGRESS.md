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
- [ ] Place Rev 1.2 PDF in workspace

## Step 1 - Week 1: installed probes (feasibility gate)
- [ ] Electron: HTTPS + tus + node:sqlite in installed build
- [ ] Sealed-disk SHA-256 worker (one pass)
- [ ] NTFS same-volume no-replace publish
- [ ] One photo: lost commit reply, one file, one receipt
- [ ] 4 GiB interrupt test on 3 phones (incl. restrictive OEM)
- [ ] Android 17 LAN permission, blocked mDNS, reassigned QR IP
- [ ] Go/no-go sheet written (fallback decisions recorded)

## Step 2 - Week 2: contracts, state, fixtures
- [x] Zod validators (6 schemas) - 31 Vitest tests pass (`npm test` + `npm run typecheck`)
- [x] Kotlin models + JUnit fixture test verified (`WireFixtureTest` + `PhaseTest`: 5/5 passed via `.\gradlew.bat :app:testDebugUnitTest`)
- [ ] OpenAPI 3.1 document
- [x] Shared JSON fixtures pass in Vitest (31 tests) and JUnit (`StrictLongSerializer` added after fixture caught quoted-number coercion)
- [~] Room schema v1 exported (`app/schemas/com.backup.mobile.data.AppDatabase/1.json`); Room migrations and connector SQLite schemas pending

## Step 3 - Weeks 3-4: connector and Android foundations
- [ ] Tray, approved NTFS root, protected staging, persisted jobs
- [x] Room queue + history, phase machine, fake receiver, Compose shell (Home/Queue/History/Settings) compiled (`:app:assembleDebug` passed)
- [ ] Compose setup/onboarding, hash cache
- [ ] Restart test: queued, partial, sealed

## Step 4 - Weeks 3-4: pair real devices
- [~] Mobile side done: QR/link parser (LAN-only hosts), approval polling, TLS leaf-cert pin, Keystore token vault, re-pair, forget PC, health check, Room v2 (`paired_pc`, `2.json`). 15 new JUnit tests incl. real TLS against a stub server (`PairingClientTest`, `PairingQrParserTest`). Not yet verified: on a device, Room migration test, Keystore on hardware, the real PC endpoints.
- [ ] Exchange/health endpoints and QR format are provisional (`wire/PairingExchange.kt`): add to `contracts/` (Zod + fixtures) and the Windows connector
- [ ] DHCP change reconnect (mDNS rediscovery, Android 17 local-network permission); wrong certificate fails (done in stub test, not on a device)

## Step 5 - Weeks 5-6: discover and fingerprint
- [ ] MediaStore paging, scopes (full, new-only, manual), source hash cache

## Step 6 - Weeks 5-6: send and resume
- [ ] tus POST/HEAD/PATCH/DELETE, resume at server offset
- [ ] 4 GiB video resumes with bounded memory

## Step 7 - Weeks 7-8: hash, compare, commit, recover
- [ ] PC digest endpoint, Android comparison, commit, receipt
- [ ] Four kill-point recovery tests (A05)

## Step 8 - Week 9: dedupe and receipt import
- [ ] Receipt import on re-pair, verify/confirm/retire, collision-safe paths

## Step 9 - Week 10: scheduling
- [ ] WorkManager slices, leases, user-initiated transfer, reboot test

## Step 10 - Week 10: controls and cleanup
- [ ] Queue/history UI, tray controls, diagnostics, daily cleanup

## Step 11 - Week 11: qualification
- [ ] A01-A09 on installed builds with evidence

## Step 12 - Week 12: package and release
- [ ] Signed APK/AAB, Windows installer, clean-machine rehearsal, A10 upgrade

## Environment
- Node 24, git 2.55, Android Studio (`D:\Android Studio`, bundled JBR is JDK 25), Android SDK (`%LOCALAPPDATA%\Android\Sdk`), Gradle wrapper 8.10.2 in `mobile-app/`.
- Portable JDK 17 installed at `%USERPROFILE%\.jdks\jdk-17.0.21.1+2` (required for Gradle 8.10.2 / AGP 8.7.3 because JDK 25 fails). Set `JAVA_HOME` to JDK 17 in PowerShell or Android Studio Gradle JDK settings before running `./gradlew.bat`.
- `[~]` = partially done / unverified on device.

## Notes
- Rev 1.2 uses whole-file PC SHA-256 with Android comparison. Chunk digests are out of core, so the chunk wording added to `backup-contracts` and `backup-recovery-tests` needs reverting.
- Week 1 results decide supported devices, fallbacks (`better-sqlite3`, custom tus) and budgets.
