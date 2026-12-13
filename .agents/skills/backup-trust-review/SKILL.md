---
name: backup-trust-review
description: Review local pairing, Electron IPC, device authorization, file handles and destination isolation for changes to the Android backup project.
---

# Backup Trust Review

1. Identify the actors and privilege boundary: Android user, authenticated device, Electron renderer, connector main, destination directory. Read the affected route or IPC contract.
2. For pairing, verify nonce expiry, local approval, token rotation and revocation. Confirm fallback IP resolution retains hostname validation and the paired certificate identity.
3. For each data operation, derive the owner from the credential. Validate object ownership, active destination and its identity before reading or writing; use only authenticated object handles. Keep secret material out of renderer state and diagnostics.
4. Trace disk operations through staging, sealed readback and commit. Verify version binding, approved-root confinement and no-overwrite publication. Confirm cancellation and retirement cannot delete published media.
5. Add defensive regression tests using two fixture device identities, a revoked token and a disconnected root. Report the expected rejection, retained files and remediation for any failing boundary.

Example request: “Review the readback endpoint for device ownership and root isolation.”
