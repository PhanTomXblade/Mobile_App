---
name: backup-pre-pr
description: Verify an Android backup or Windows connector change before review. Use to select lint, type, fixture, device and packaged-build checks and report evidence.
---

# Backup Pre Pr

1. Read the diff, affected platforms and selected milestone. Discover executable commands in Gradle tasks, package scripts, lockfiles and CI configuration. Reuse the project’s actual commands.
2. For Android changes run relevant Gradle lint, JUnit and assemble tasks. Exercise Room migrations or Compose instrumentation when affected. For connector changes run ESLint, TypeScript checking, Vitest and relevant Electron integration tests.
3. For wire changes run shared fixtures on both platforms. For changes to persistence, retries, scope or file publishing, run the appropriate crash/replay and isolation tests. For installer or native I/O changes, exercise a packaged build on Windows.
4. Compare observed results to the milestone exit check. Record device and OS, build identifier, commands and exit outcomes. Mark unavailable hardware checks pending; keep them visible before signing off the release.
5. Inspect the final diff for unrelated changes, secret material, temporary media and generated artifacts. Summarize what passed, what failed and which release gates are still open.

Example request: “Check the PR for a receipt schema change and identify which tests require physical hardware.”
