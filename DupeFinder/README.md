# DupeFinder

A tiny (~32 KB) Android app that finds exact duplicate files on your phone and helps you clean them up safely.

## 1. How it started
DupeFinder started on 2026-10-10 as a planning chat between Jor Teron and the "Android APK Duplicate finder" assistant. The aim was to make our own duplicate-file finder rather than rely on a bloated store app. v0.1 and v0.2 were both built and released that same day.

## 2. The user's needs
- The same files were downloaded or copied 2–3+ times without noticing they already existed.
- Duplicates often carry numbered names like `abc (1).jpg`, `abc(2).jpg`.
- Rule: keep the **oldest** file and remove newer downloads and copies.
- Review before deleting, with duplicates auto-selected but untickable.
- A light, small app that runs well on a Lava Play Ultra 5G.

## 3. What it does
It scans the chosen folders, finds files with identical content, keeps the oldest copy marked "Original", and ticks the other copies for removal. Selected files can be sent to Android's trash (media) or deleted permanently.

## 4. Features (v0.2)
- One-tap scan with progress and a Stop button.
- Scan type filter: All, Images, Videos, Audio, Documents, APKs, Others (multi-select, remembered).
- Grouped results with thumbnails, name, size, date and folder, plus tick boxes and the space that will be freed.
- Move to Trash: Android 11+ system trash for photos, videos and audio (30 days, restorable).
- Delete permanently, with a confirmation dialog.
- Settings: add or remove scan folders and excluded folders, with Reset to default and a built-in folder browser.
- About: DupeFinder, v0.2, Credit: Jor Teron, Released: 2026-10-10 to 2026-10-10.

## 5. Methods and techniques
- **Exact-content matching:** files are grouped by size, then compared with a quick hash of the first and last 64 KB, then a full SHA-256.
- **Hash cache:** keyed by path, size and modified time, so repeat scans are fast.
- **Keep rule:** the oldest modified time wins. When times are within 2 seconds, the name without a `(n)` suffix wins, then main folders (DCIM, Pictures, Documents, Music, Movies) win over Download, WhatsApp, Telegram and Bluetooth.
- Numbered names are only a tiebreaker and never a reason to delete on their own.
- Skips `Android/data`, `Android/obb`, hidden dot-folders and empty files.
- Background scanning and thumbnail decoding, with an LruCache for thumbnails.

## 6. Technology used
- Plain Java 17 with Android framework UI only and **zero libraries** (no AndroidX, AppCompat, Material, Kotlin or Compose).
- AGP 8.5.2, compileSdk/targetSdk 34, minSdk 24.
- R8 minify + shrinkResources + proguard-android-optimize, vector-only icons. This size recipe came from ButtonFix.
- `MessageDigest`, `MediaStore.createTrashRequest`, `ContentResolver.loadThumbnail`, `SharedPreferences`.
- Permission: All files access (`MANAGE_EXTERNAL_STORAGE`). The app is sideloaded, not on the Play Store.
- Low-RAM Gradle settings. Built on the assistant's computer and signed with the debug keystore.

## 7. Future plans
- **v0.3:** dark theme by default, with a theme option in Settings (Dark / Light / System).
- Possibly: SD card support, cleanup of stale hash-cache entries, a multi-column thumbnail grid view.

## 8. Ending notes
v0.1 ran flawlessly on Jor's phone. DupeFinder shows that a useful tool can stay tiny: 26 KB for v0.1, 32 KB for v0.2.

Credit: Jor Teron.
