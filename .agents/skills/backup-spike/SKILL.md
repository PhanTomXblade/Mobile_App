---
name: backup-spike
description: Run the Week 1 risk spikes for the backup project (packaged Electron stack, NTFS no-replace publish, Android background transfer, local-network permission) and produce a go/no-go sheet.
---

# Backup Spike

1. Pick one spike: (a) packaged Electron with node:https, @tus/server and node:sqlite; (b) NTFS same-volume no-replace publish, file identity and locking; (c) Android 4 GB upload under WorkManager or a user-initiated transfer job; (d) Android local-network permission with IP fallback and blocked mDNS.
2. Build the smallest throwaway prototype that exercises the real runtime (packaged Windows build, physical phone). Emulators and dev-mode Electron do not count as proof.
3. Run the pass/fail probes. (a) interrupt, restart installed app, HEAD offset, finish. (b) publish onto an existing name and confirm nothing is replaced; stat a file twice and compare identity; reject ReFS, exFAT and network shares. (c) drop Wi-Fi, reboot, battery saver, restrictive OEM; record success rate. (d) deny the grant, change DHCP lease, block mDNS.
4. Measure peak RAM, temporary disk, bytes sent and read per direction, time to recover, battery and power state. Record device, OS, build and versions.
5. Write a go/no-go entry per spike: result, numbers, chosen fallback (better-sqlite3, custom tus handler, user-started-only large videos, IP-first pairing) and the decision it changes. Keep spike code out of production folders.

Example request: "Run spike (c) on the restrictive phone with a 4 GB video and report the success rate."
