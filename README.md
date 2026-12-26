# VideoVault
Downloads direct https video links (MP4, WebM, MKV, MOV) and plays them offline.

## Get the APK
1. Create a GitHub repository with the branch `main`.
2. Upload everything inside this folder, including `.github` (hidden: Cmd+Shift+. on Mac).
3. Open the **Actions** tab and wait for "Build APK" to show a green tick.
4. Open **Releases** and download `VideoVault.apk` on your phone.
5. Open it and allow installation when Android asks.

## If something fails
- No Actions run: check that `.github/workflows/build.yml` was uploaded.
- Red cross: open the run, copy the error text and send it to Claude.
- "App not installed" on update: uninstall the old version first (each test build has a new signature).
