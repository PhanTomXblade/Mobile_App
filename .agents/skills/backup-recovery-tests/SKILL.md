---
name: backup-recovery-tests
description: Design and run deterministic tests for backup interruption, duplicate handling, sealed readback, restarts and receipt replay.
---

# Backup Recovery Tests

1. Choose the user-visible invariant and operation boundary. Start with one known source file, its independent SHA-256, fixed IDs and a temporary approved root. Inject a clock and controllable transport into unit tests.
2. Cover an ordinary backup, an edge case, and a failure. Interrupt a PATCH, lose the final PATCH reply, interrupt readback, or lose a commit response. Distinguish bytes received, sealed, verified and durably published.
3. Check both stores and the final filesystem after restart. A PATCH offset conflict requires HEAD. If the PC hash worker dies mid-pass the local hash restarts; if the phone disconnects, it reuses the persisted sealed-version result. Repeated polls and commit replay must add zero hash passes. An ambiguous commit requires replay with the persisted key or operation lookup.
4. Exercise cleanup and concurrency where relevant. Advance the clock past expiry while a read lease is active, race same-content commits, and introduce a same-name file with different bytes. Preserve existing user files.
5. Assert file count, digest and exact receipt/history count. Record attempted replay, recovered phase and transferred bytes. Run OS or filesystem-dependent cases on the supported phone and packaged Windows connector.

Example request: “Drop the 201 commit reply and prove the phone recovers one saved file and one history entry.”
