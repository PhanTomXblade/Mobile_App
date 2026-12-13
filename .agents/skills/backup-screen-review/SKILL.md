---
name: backup-screen-review
description: Implement or review backup-related Compose screens and the Windows tray UI. Use for status copy, accessibility, theme tokens or action-state changes.
---

# Backup Screen Review

1. Select one journey: pair, grant access, enqueue, resume, verify, or recover. Map the visible state to a Room-backed mobile state or locally reported connector fact. For every action, name the resulting state and how it survives reopening.
2. Cover empty, loading, limited access, offline, uploading, verifying, committing, saved and actionable error where applicable. Qualify 100% as upload progress until a matching durable receipt arrives.
3. Map shared semantic roles for waiting, transferring, verified and failed into Compose colors and connector CSS tokens. Add a label for each state. Use at least 48 dp Android touch targets; check TalkBack, large text, dark theme, and rotation.
4. Exercise pause, resume and cancel. If commit may already have succeeded, surface “Checking final result.” A cancel action must not remove a published file.
5. Deliver the affected state/action mapping, screen tests and unresolved accessibility observations. Use a device or emulator for native behavior.

Example request: “Review the queue when an upload finishes while the PC is still waiting for readback.”
