# ClouDroid & CloudPc Architecture Decisions

This document summarizes the key performance, reliability, and crash-recovery design decisions implemented across `mobile-app/` (ClouDroid) and `pc-app/` (CloudPc).

## 1. Durable Transfer State Machine & Checkpoints

- **Explicit Room phases (`Phase.kt`):** `QUEUED → UPLOADING → CHECKING_SAVED_FILE → COMMITTING → SAVED | ALREADY_BACKED_UP` (plus `PAUSED`, `WAITING_FOR_PC`, `FAILED`, `CANCELLED`).
- **Two-phase publication & crash recovery:**
  - Android persists `COMMITTING` in Room before sending `POST /uploads/:id/commit` with a deterministic `Idempotency-Key`, ensuring interrupted commit replies safely replay to the exact same receipt (`Checking final result when the PC reconnects`).
  - Windows writes an intent row (`state = 'COMMITTING'`) in SQLite (`WAL`, `synchronous = FULL`, `busy_timeout = 5000`) before linking the sealed `.part` file into the approved NTFS folder via `linkSync` (no-replace publish) and removing the staging file.
  - On startup, `Storage` recovers any `COMMITTING` rows and **isolates** per-intent `StorageError`s (marking only the damaged row `FAILED` so one corrupt `.part` file cannot lock out the entire destination folder).

## 2. Single-Pass Hashing, Resume & Chunk Checksums

- **Size-gated pre-upload dedupe & single-pass SHA-256 (`BackupRepository.kt`, `ConnectorClient.kt`):**
  - Before calling `tus` `POST`, `BackupRepository.process()` checks `HistoryDao.hasMatchingSize(targetId, sizeBytes)`. When no history row matches the file size on a fresh upload, Android streams the upload directly from offset `0` while computing the whole-file SHA-256 in-flight—eliminating the double read pass for new files.
  - If a resume or retry forces a non-zero offset, Android falls back cleanly to `MediaStoreGallerySource.computeSha256()`.
- **Chunk integrity (`Upload-Checksum`):** Every `PATCH` (up to `2 MiB` from Android, `4 MiB` limit on PC) sends `Upload-Checksum: sha256 <base64>`. `server.ts` verifies the checksum before writing to disk and returns HTTP `460` on mismatch, prompting `ConnectorClient` to re-`HEAD` the durable offset and retransmit only the corrupted chunk.
- **Seek & Room batching:** Resume seeks use `openFileDescriptor` + `FileChannel.position(offset)` instead of linear `InputStream.skip()`, and Room `offsetHint` updates are batched (every `16 MiB`, `5s`, or upload completion).
- **Shared TLS connection pool (`PinnedTls.kt`):** A single `OkHttpClient` instance is shared via `.newBuilder()` across `ConnectorClient` and `PairingClient` calls.

## 3. Android Gallery UI & Paging 3

- **Paging 3 (`MediaStorePagingSource`):** `GalleryMediaSource.kt` exposes `loadPage(before, limit, videosOnly, bucketName)` pushing video and album predicates into MediaStore SQL queries, backed by `Pager(pageSize = 120, prefetchDistance = 60)` in `MainViewModel.pagedGallery`.
- **Decoupled live speeds:** `MainViewModel.liveSpeeds` exposes `TransferSpeedTracker.snapshot` independently of `uiState` so 350 ms transfer ticks never recompute gallery filters, date sections, or non-uploading tiles.
- **Room indices (v5):** `QueueItemEntity` adds composite indices `(target_id, phase)` and `(target_id, receipt_id)` via `AutoMigration(from = 4, to = 5)`.

## 4. Windows Connector Concurrency, Resilience & Network Continuity

- **Async staging & global worker pool (`storage.ts`):** `server.ts` writes `PATCH` bodies via `Storage.patchAsync()` (`fs.promises`) with a per-upload active-patch guard so concurrent phones do not block the Electron main thread. Whole-file hashing uses a centralized `HashWorkerPool` (configurable via `BACKUP_HASH_WORKERS`, default `2`) with exponential backoff and a 3-attempt cap before transitioning to `FAILED`.
- **Orphaned staging cleanup:** `Storage.cleanup()` skips any `.part` files referenced by `activePatches`, `queuedHashes`, or active DB states (`RECEIVING`, `SEALED`, `HASHING`, `HASH_READY`, `COMMITTING`), while cleaning expired/committed files and orphaned UUID `.part` files older than 1 hour.
- **IP-change continuity (`runtime.ts`):** In LAN mode, the HTTPS server binds to `0.0.0.0`. When `networkTimer` detects an active interface/IP change, only mDNS (`_mobilebackup._tcp`) is restarted (`restartMdns()`) so in-flight HTTP transfers continue uninterrupted.
