# ClouDroid and CloudPc improvement review

Reviewed the working tree of `feat/backup-v2-and-cicd` on 16 December 2026, including in-progress Android, Windows, contract, and workflow changes. The priorities below focus on preserving the user's media, recovering interrupted backups, and shipping artifacts with verifiable provenance.

## P1 — Fix before release

### 1. Make phone deletion safe across permissions and paired PCs

On Android 11 and later, opening the system delete prompt can already cancel queued uploads. Dismissing the prompt then leaves the phone file in place and the queue rows cancelled. The delete guard also reads the queue for the currently selected PC only. A transfer to a second PC can be checking the source at the same time. Even for the selected PC, the code ignores the cancellation result if a worker reaches the final check after the initial queue read. See [the selected-PC queue](../mobile-app/app/src/main/java/com/backup/mobile/ui/MainViewModel.kt#L162), [the delete flow](../mobile-app/app/src/main/java/com/backup/mobile/ui/MainViewModel.kt#L721), and [the transactional cancellation guard](../mobile-app/app/src/main/java/com/backup/mobile/data/BackupRepository.kt#L245).

**Improve** by coordinating deletion with the repository across all destinations. Check active state transactionally, preserve queue work on declined or failed deletion, and reconcile queue rows against the media actually removed. Cover a worker entering its final check during the request, a second paired PC, and cancellation of the system prompt.

### 2. Recover commit operations that have reached a definitive failure

Android correctly persists the commit key before sending the request, but it treats every exception in `COMMITTING` as retryable and displays a reconnect message. CloudPc can return a definitive rejection for an expired upload, stale seal, or conflicting operation. Replaying the same request after such a rejection can leave a row stuck indefinitely. See [Android failure handling](../mobile-app/app/src/main/java/com/backup/mobile/data/BackupRepository.kt#L217), [connector commit checks](../pc-app/src/storage.ts#L560), and [the existing operation lookup](../pc-app/src/storage.ts#L642).

**Improve** by distinguishing ambiguous outcomes from definitive rejections. Retain the same key while publication is uncertain and use operation state to reconcile it. Extend the status contract where needed so the phone can surface an actionable failure or allow a fresh attempt once the connector confirms that publication did not occur. Test both a lost success reply and a permanent rejection. Assert the terminal queue state, file count, and receipt count.

### 3. Keep bulk gallery actions within the displayed filter

The paged gallery adds every mapped item to `rememberedItems`. Changing filters rebuilds the pager while that map can retain items from the previous filter. When the non-paged tile list is empty, **Select all visible** uses the entire map. This can include photos in a Videos selection or media from a different album, and that selection feeds both backup and phone deletion. See [pager mapping](../mobile-app/app/src/main/java/com/backup/mobile/ui/MainViewModel.kt#L253), [filter and selection handling](../mobile-app/app/src/main/java/com/backup/mobile/ui/MainViewModel.kt#L606), and [bulk delete](../mobile-app/app/src/main/java/com/backup/mobile/ui/MainViewModel.kt#L714).

**Improve** by selecting IDs from the active filter's presented items and keeping any item lookup cache independent of selection scope. Make selection behavior explicit when filters change. Test switching from All to Videos and between albums, then verify the exact IDs passed to backup and deletion.

### 4. Bind release artifacts to the release tag

On manual dispatch, build jobs check out the workflow's selected ref while the publish job uses the separate `tag_name` input. The upload path replaces existing assets. A manual run can therefore attach binaries built from another commit to an existing tag. The generated checksums verify bytes but cannot establish the source commit. See [release inputs and checkout](../.github/workflows/release.yml#L4) and [publishing](../.github/workflows/release.yml#L195).

**Improve** by resolving one source commit for all jobs and checking the tag against it before publishing. Include the source commit in the artifact metadata and make replacing previously published assets explicit. Exercise the workflow with mismatched dispatch and tag refs and expect it to stop before upload.

## P2 — Improve reliability and release coverage

### 5. Align gallery paging with capture-date grouping

MediaStore pages are ordered by descending row ID, while the UI inserts sections by capture date and uses that date as the header key. Imported or edited media can produce a day A, day B, day A sequence, giving the grid two headers with the same key. The status filters also load and sort the entire library in memory, and refresh scans gallery statistics before refreshing the pager. See [the MediaStore query and capture-date fallback](../mobile-app/app/src/main/java/com/backup/mobile/data/GalleryMediaSource.kt#L251), [header insertion](../mobile-app/app/src/main/java/com/backup/mobile/ui/MainViewModel.kt#L283), [grid keys](../mobile-app/app/src/main/java/com/backup/mobile/ui/GalleryHomeScreen.kt#L435), and [gallery refresh](../mobile-app/app/src/main/java/com/backup/mobile/ui/MainViewModel.kt#L447).

**Improve** by giving the grid a stable capture-date order with a unique tie-breaker across pages and testing out-of-order imports that cross a page boundary. Profile first render, filter switching, and memory on a large library, then move counts off the first-load path and page the backup-status filters if those paths dominate.

### 6. Give failed staging files a bounded lifetime

CloudPc marks uploads `FAILED` after repeated hash errors or failed commit-intent recovery. Cleanup only removes known staging files for `EXPIRED` and `COMMITTED` rows. A staging file with a `FAILED` row also fails the orphan check because it has a database record. Repeated failures can therefore accumulate large files in the staging directory. See [startup recovery](../pc-app/src/storage.ts#L231), [hash failure handling](../pc-app/src/storage.ts#L530), and [cleanup](../pc-app/src/storage.ts#L749).

**Improve** by defining an age-based retention policy for terminal staging data and retaining enough metadata to explain the failure. Exclude active transfers before changing their database state as well as before removing their files. Add cleanup cases for a failed hash, a failed intent, and an active PATCH spanning the expiry boundary. Verify published files and receipts remain intact.

### 7. Exercise migrations, packaging, and physical-device behavior before shipping

CI runs Android unit tests, lint, and a debug build. The Room migration and full connector round-trip live under `androidTest`, outside that CI job. The Windows matrix runs against a separate probe before the CloudPc installer is built. The repository's acceptance records still list physical WorkManager, LAN reconnection, large-file resume, accessibility, and installed upgrade gaps. See [CI jobs](../.github/workflows/ci.yml#L75), [Room migration test](../mobile-app/app/src/androidTest/java/com/backup/mobile/data/RoomMigrationTest.kt), [acceptance evidence](A01-A10-EVIDENCE.md), and [physical test plan](GO_NO_GO.md).

**Improve** by running Room migration to v5 and an Android-to-connector round trip in CI, and adding a smoke test that installs and starts the actual Windows distributable. Before public release, run the existing physical-device matrix on the intended build, including interrupted 4 GiB transfers, reboot and LAN changes, TalkBack, and Android and Windows upgrades. Record the build and device for each result and independently verify final file digests and receipt counts.

## Verification

| Check | Result |
| --- | --- |
| Shared contracts typecheck and Vitest | Passed, 77 tests |
| CloudPc TypeScript compile, ESLint, and Windows tests | Passed, 20 tests |
| ClouDroid debug unit tests | Passed, 37 tests. Gradle reran the test task |
| ClouDroid debug build and lint | Passed with current build outputs. Lint reported 0 errors and 46 warnings |
| Instrumentation, installed upgrades, and physical LAN tests | Unverified in this review. ADB listed no connected devices and installers were outside the local check run |

The findings above come from source inspection. The passing suites cover the current automated cases. They do not independently reproduce every scenario described in this review.

