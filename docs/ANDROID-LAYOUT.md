# Android layout verification · 14 December 2026

Android 17, API 37, Medium_Phone_API_37.0. The four configurations below used the same emulator. Window dimensions are approximate before system insets.

| Pixels | Density | Window in dp | Font scale | Checks passed |
|---|---|---|---|---|
| 640 × 960 | 320 dpi | 320 × 480 | 200% | Photos, History, Settings, scroll to Refresh and Load samples |
| 1280 × 640 | 320 dpi | 640 × 320 | 130% | Side navigation, sample grid, viewer, long press and cancel selection, History, Settings |
| 1080 × 2340 | 440 dpi | 393 × 851 | 100% | Photos, History, Settings, scroll to pairing, open link dialog and cancel |
| 1920 × 1200 | 240 dpi | 1280 × 800 | 100% | Side navigation, sample grid, viewer, long press and cancel selection, History, Settings |

Run `node mobile-app/probe/layout.mjs emulator-5554` from the project root on a disposable emulator with the debug app installed, media access granted, no media and no paired PC. The script restores the original size, density and font scale. Generated screenshots are in `mobile-app/app/build/layout/`. The final viewer width and status bar adjustment was retested on both landscape sizes with `--viewer`.

The selected tab is saveable. Opening or closing the viewer and selecting or clearing photos update view-model state. These actions do not enqueue transfers. Cancelling the link dialog discards the draft. Backup actions still use the existing Room queue, and verified status requires a receipt.

## Build and regression checks

- Debug APK SHA-256 `BCFB6BC72A1B0DD95E33D42D2D28C00397A829E3E9A647708B0AFD6BB2C597CF`.
- Gradle debug, instrumentation, release APK and release bundle builds passed. 29 unit tests passed with zero skipped. Debug lint reported 0 errors and 40 warnings.
- `node pc-app/probe/android.mjs emulator-5554` passed all four instrumentation tests over adb reverse. The host checked two distinct on-disk files and two receipts after resume, duplicate selection, cancellation and retry.
  - 3,650,071 bytes · `2976ba2bb3aa7fa59d9a45e1bd5813e8181618cfa207b64d232ddc3dcc4dc008`
  - 5,870,907 bytes · `071e2f2779eb566a173f6425476d415d7bbddbe40f300d8174242c93079a4365`

## Open checks

Physical phones and foldable hinges, live split-screen resizing and rotation, TalkBack, dark theme, hardware keyboards and OEM cutouts still need qualification. The sample gallery exercises layout only. The release gate in [GO_NO_GO.md](GO_NO_GO.md) remains open.
