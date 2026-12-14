# ClouDroid & CloudPc

A mobile-first local network backup system for Android and Windows. Phones pair with one or more Windows PCs over a QR-pinned HTTPS connection, upload photos and videos using resumable `tus` transfers, verify whole-file SHA-256 digests on the PC before committing, and publish files safely into user-selected NTFS folders.

## Repository Structure

| Path | Description |
|---|---|
| `mobile-app/` | **ClouDroid** — Android app (Kotlin, Jetpack Compose, Room, WorkManager, OkHttp). See [mobile-app/README.md](mobile-app/README.md). |
| `pc-app/` | **CloudPc** — Windows Electron tray connector (TypeScript, HTTPS, `tus`, SQLite, NTFS staging & SHA-256 worker). See [pc-app/README.md](pc-app/README.md). |
| `contracts/` | Shared OpenAPI 3.1 spec (`openapi.yaml`), Zod wire schemas, and Vitest contract suite. |
| `test-fixtures/` | Shared JSON wire fixtures validated by both `contracts/` (Vitest) and `mobile-app/` (JUnit). |
| `scripts/` | Monorepo runner (`run.mjs`) and packaged acceptance matrix verifier (`verify-matrix.mjs`). |
| `docs/` | Go/No-Go sheet, Android layout checks, and A01–A10 evidence pack. |
| `.github/workflows/` | GitHub Actions CI (`ci.yml`) and tag/manual release (`release.yml`) workflows. |

## Prerequisites

- **Node.js 24+** (uses `node:sqlite` in `pc-app`)
- **JDK 17** and **Android SDK** (compileSdk 35, Gradle 8.10.2) for `mobile-app/`
- **Windows (NTFS)** for `pc-app/` storage tests and NSIS installer builds (`CloudPc-Setup.exe`)

## Common Commands

```bash
# Contracts
npm --prefix contracts ci
npm --prefix contracts run typecheck
npm --prefix contracts test

# Windows PC Connector
npm --prefix pc-app ci
npm --prefix pc-app run typecheck
npm --prefix pc-app run lint
npm --prefix pc-app test
npm --prefix pc-app run dist        # Builds pc-app/build/installer/CloudPc-Setup.exe

# Android App (from repo root)
npm run android:test                # :app:testDebugUnitTest
npm run android:lint                # :app:lintDebug
npm run android:build               # :app:assembleDebug
npm run check                       # Contracts + Android unit tests + debug build
```

## CI/CD

- **CI (`.github/workflows/ci.yml`):** Runs on pushes and PRs to `main` across `contracts` (Ubuntu), `pc-app` (Windows: typecheck, lint, tests, packaged probe matrix, NSIS installer), and `mobile-app` (Ubuntu: unit tests, lint, debug APK).
- **Release (`.github/workflows/release.yml`):** Runs on `v*` tags or manual dispatch to build `CloudPc-Setup.exe`, Android release `.apk`/`.aab` (signed when `ANDROID_KEYSTORE_BASE64`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` secrets are set), and `SHA256SUMS.txt`.
- **Note:** This repository uses Git SHA-256 (`objectformat = sha256`), so workflows set `GIT_DEFAULT_HASH: sha256`.

## Status & Docs

- Progress tracker: [PROGRESS.md](PROGRESS.md)
- Acceptance evidence: [docs/A01-A10-EVIDENCE.md](docs/A01-A10-EVIDENCE.md)
