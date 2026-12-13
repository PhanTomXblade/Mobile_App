---
name: backup-device-matrix
description: Execute and record release acceptance cases A01-A10 on physical Android phones and an installed Windows build, producing an evidence pack.
---

# Backup Device Matrix

1. Select the cases (A01 selection, A02 automatic work, A03 large transfer, A04 storage faults, A05 commit faults, A06 integrity/duplicates, A07 trust/isolation, A08 recovery/cleanup, A09 UX/lifecycle, A10 upgrade). Confirm a physical phone and a packaged Windows build are available; otherwise mark the case unverified.
2. Prepare fixtures and compute independent SHA-256 digests with a harness that does not use app code.
3. Run each case as written in the specification. Do not substitute fakes for the device or connector.
4. Record per case: build ID, OS, filesystem, setup, expected result, actual result, evidence (logs redacted, digests, screenshots) and verification method (pc_sha256_v1).
5. Compare final files and receipts against harness digests. Any data loss, false completion, unauthorized access or overwritten original is a release blocker. Report passed, failed, unverified and excluded environments.

Example request: "Run A05 and attach digests for the file after each connector kill point."
