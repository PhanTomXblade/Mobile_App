---
name: backup-milestone
description: Plan and implement one milestone of the Android and Windows backup specification. Use when starting a numbered step or reviewing its exit evidence.
---

# Backup Milestone

1. Identify the requested step on pages 18–20 of the specification. Read its inputs, owning platform, exit check, and relevant contract pages. Inspect existing work before proposing files.
2. List the smallest end-to-end change, required fixtures, and device or packaged-build prerequisites. Split Android-owned decisions from connector-owned disk operations.
3. Implement the selected step through the normal app entry point. If the step is planning-only, produce the specified contracts and examples. Keep existing tests and migrations compatible.
4. Exercise the step’s exit check. Record commands, fixture or device, expected behavior, actual result and gaps. Keep emulator, fake connector and installed Windows results distinguishable.
5. Report the milestone outcome, files changed, outstanding checks and next dependency. Follow the project’s existing branch and review conventions.

Example request: “Implement step 6 for a manually selected photo and demonstrate recovery after a dropped connection.”
