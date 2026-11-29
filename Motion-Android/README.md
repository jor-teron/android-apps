# Motion Android

v0.4 — a small Android alternative to the Linux `motion` daemon. It turns a phone (for example a spare one) into a motion-triggered video camera with a live browser stream, optional Remote Cam pairing, and optional Google Drive upload from Main mode.

## How it started

Jor wanted a phone version of the Linux `motion` CCTV tool: something that watches a camera, records when there is movement, and serves a live view. The first builds (v0.1 and v0.2) were made by the APK Maker assistant. The project was then handed over to the Motion Android assistant, which owns the `Motion-Android/` folder in the `jor-teron/android-apps` repo and continues the releases from v0.3 onward.

## User needs

- Cheap home CCTV using spare Android phones (tested target: Lava Play Ultra 5G), not dedicated cameras.
- Works on the same Wi-Fi / LAN, or over Tailscale VPN when away from home.
- Builds happen on a remote box (JDK 17 + Gradle), because the phone and a weak PC are not used for compiling.
- Discuss features first; build or push only when Jor explicitly says so. Minor version bumps only (0.3, 0.4, …).

## What it does

The app runs as a foreground camera service. It detects motion with Camera2, records H.264 MP4 clips (no audio) with pre-roll and post-roll, stamps a camera-name watermark, and serves an MJPEG live stream over HTTP (default port 8081). In **Main** mode (default) it also watches paired Remote Cams. In **Remote Cam** mode it shows a QR code so Main can pair, then serves clips and a live view to Main. From v0.4, Main can optionally upload clips to Google Drive.

## Features by version

- **v0.1** — Camera2 motion detection; H.264 MP4 without audio; 1000 ms pre-roll, 500 ms post-roll, 30 s event gap (all adjustable); MJPEG browser stream on port 8081 with no password; camera-name watermark and filenames (`YYYY_MM_DD_HH:MM` style); storage limit with oldest clips deleted first; saves under `Movies/MotionAndroid` or a chosen folder.
- **v0.2** — Rotation: Auto (locks how the phone is held at Start) or manual 0°/90°/180°/270°, applied to clips, stream and watermark. Editable max clip length (default 10 min, range 1–120) with seamless split at the next keyframe.
- **v0.3** — Mode switch between Main and Remote Cam. Remote Cam shows a QR code (name, port, pairing token, LAN/Tailscale IPs); Main pairs by QR scan or manual IP + pairing code. Main gets a live view of each cam and pulls clips with SHA-256 checksum confirmation; unsent clips are resent after reconnect. Remote Cam deletes its copy after Main confirms, default 5 minutes, with a “Never delete” option. Remote Cam clips live in the app’s private folder.
- **v0.4** — Optional Google Drive upload in **Main mode only**, off by default and isolated so Drive failures never stop recording, streaming or Remote Cam. One-time sign-in (kept across restarts), Wi-Fi only by default, delete-local-after-upload Never / 1 day / 7 days, optional Drive storage cap. Clips go to `MotionAndroid/<camera>/<YYYY_MM_DD>/` via Drive REST v3 resumable uploads (`drive.file` scope). Needs an Android OAuth client in Google Cloud Console.

## Features

- **Motion detection:** compares the luma of consecutive frames, downscaled to about 320x240. A pixel counts as changed if its brightness differs by more than 24 levels, with a simple despeckle filter. Motion fires when changed pixels >= threshold.
- **Recording:** MP4 (H.264), with no audio, recorded through Camera2 + MediaCodec + MediaMuxer.
- **Pre-capture / post-capture / event gap**, which work like `motion`'s `pre_capture`, `post_capture` and `event_gap`:
  - The encoder runs all the time. A ring buffer keeps the last *pre-capture* ms of encoded video, starting at a keyframe (I-frame every 1 s), so each clip starts before the motion.
  - Frames are written while motion continues and for *post-capture* ms after the last motion.
  - The file stays open until *event gap* seconds pass with no motion. New motion inside the gap continues the **same file**, again with pre-capture. As in `motion`, the quiet part of the gap is skipped, so the video jumps over the idle time.
- **Watermark:** the camera name and `YYYY-MM-DD HH:MM:SS` in white with a black outline, bottom-left. It is burned into the recorded video and the stream.
- **Rotation:** Auto (default) reads how the phone is held when you press Start and keeps it until Stop, so a clip never flips halfway. Manual 0°/90°/180°/270° (clockwise on the camera picture; 90° = portrait on most back cameras) overrides it, e.g. for a phone on a mount or lying flat. Frames are turned upright before encoding, so clips, the stream and the watermark are all upright; 90°/270° swap width and height (640x480 becomes 480x640). Motion detection is unaffected.
- **Maximum clip length:** default 10 minutes, editable. When a clip reaches it, the file is closed at the next keyframe and a new clip starts immediately with the same event, so no frames are lost.
- **Filenames:** `<CameraName>_YYYY_MM_DD_HH-MM-SS.mp4`, using the event start time, e.g. `Front_Door_2026_10_12_09-13-45.mp4`. Spaces become underscores.
- **Live stream:** MJPEG over HTTP, with no password and multiple clients allowed (in Main’s own stream). In Remote Cam mode, every request needs the pairing token.
- **Background:** a foreground service (type camera) with a partial wake lock and a Wi-Fi lock. It keeps running with the screen off. Use Start/Stop in the app or Stop in the notification.
- **Main / Remote Cam (v0.3+):** button to switch modes. Remote Cam QR pairing or manual IP; Main pulls clips and shows a snapshot-based live view (~2 fps).
- **Cloud upload (v0.4):** Settings → “Cloud upload (Google Drive)”, Main mode only; see Features by version and the section below.

## Defaults

| Setting | Default | Range |
|---|---|---|
| Camera name | Front_Door | |
| Camera | back | front optional |
| Resolution | 640x480 | 320x240, 640x480, 1280x720, 1920x1080 (only the ones the camera and encoder support) |
| Frame rate | 30 fps | 10/15/24/30/60, falls back to the closest the camera supports |
| Bitrate | 1500 kbps | 500-8000 |
| Threshold | 1000 changed pixels | |
| Analysis rate | 5 fps | 1-15 |
| Pre-capture | 1000 ms | 0-10000 |
| Post-capture | 500 ms | 0-30000 |
| Event gap | 30 s | 0-300 |
| Rotation | Auto | Auto, 0°, 90°, 180°, 270° |
| Maximum clip length | 10 min | 1-120 |
| Stream port | 8081 | 1024-65535 |
| Storage limit | 2048 MB | oldest clips are deleted beyond this |
| Keep after send (Remote Cam) | 5 min | Never, or minutes after Main confirms |
| Cloud upload | off | Main mode only |

## Where clips are saved

- **Android 10+:** `Movies/MotionAndroid` through MediaStore. Clips show up in the gallery, and no storage permission is needed.
- **Android 8-9:** `Android/data/com.jorteron.motionandroid/files/Movies/MotionAndroid` (app storage, no permission needed; removed on uninstall).
- **Any version:** Settings → Pick folder lets you choose any folder, such as an SD card, through the system picker.
- **Remote Cam mode:** clips stay in the app’s private folder until Main confirms and the keep-after-send timer expires.
- **Main receiving Remote Cam clips:** saved under a folder named after the cam.

## Viewing the stream

Press Start, then open the URL shown on the main screen, e.g. `http://192.168.1.5:8081`, in a browser on the same Wi-Fi.
- `/` or `/stream`: the live MJPEG stream (about 5 fps)
- `/snapshot.jpg`: the current frame
In VLC, use Media → Open Network Stream → `http://IP:8081/stream`.
In Remote Cam mode, add `?token=<pairing code>` to each URL.

## Methods and techniques

- Frame analysis on the CPU: luma difference on a downscaled plane, threshold + despeckle, separate analysis rate from encode fps.
- Always-on MediaCodec with a keyframe-aligned ring buffer for pre-capture; MediaMuxer writes MP4 only while an event is open.
- Event gap keeps one file open across short quiet spells and skips idle time in the muxed timeline (same idea as Linux `motion`).
- Rotation is applied in YUV on the CPU after motion detection so detection stays orientation-independent.
- Foreground service + wake/Wi-Fi locks so streaming and recording survive screen-off.
- Remote Cam HTTP API behind a shared pairing token; clip list includes size and SHA-256; Main verifies before ack; delete only after confirmed transfer and the keep timer.
- Cloud upload runs as an isolated queue on Main: retries, Wi-Fi gating, and status-line errors only — never throws into the camera pipeline.

## Technology

- **Language:** Java (no Kotlin).
- **Camera / video:** Camera2, MediaCodec (H.264), MediaMuxer (MP4, no audio).
- **Service / networking:** Android foreground service (`camera` type), plain HTTP server for MJPEG and the Remote Cam API, `HttpURLConnection` for Main’s puller and Drive uploads.
- **Libraries:** ZXing core (QR encode/scan), Google Play Services Auth (Drive sign-in). Drive REST API v3 for resumable uploads.
- **Build:** Gradle 8.7, Android Gradle Plugin 8.5.2, JDK 17, `minSdk` 26, `compileSdk` / `targetSdk` 34, package `com.jorteron.motionandroid`.
- **Debug signing:** standard Android debug keystore on the build box.

## Build

```
JAVA_HOME=/path/to/jdk17 ./gradlew assembleDebug
```
Java only: AGP 8.5.2, Gradle 8.7, minSdk 26, targetSdk 34. Dependencies: `com.google.zxing:core:3.5.3`, `com.google.android.gms:play-services-auth:21.2.0`. If Google Maven is slow, a mirror init script under `/workspace/agent-tools/` can be used with `-I`.

## Future plans

- Shrink the APK (Play Services Auth made v0.4 ~3 MB; shrinking unused code or a browser-based OAuth path are options).
- Viewer-only Main mode (receive clips and watch cams without turning on Main’s own camera).
- Smoother live video to Main (today’s remote live view is snapshot-based, about twice a second).
- USB webcam support — parked.
- Migrate Google sign-in toward Credential Manager when ready; cloud storage remains Google Drive only for now.
- Cloud upload and USB webcam stay parked or deferred as listed above unless Jor unparks them.

## Ending notes

Only the `Motion-Android/` folder is owned here; do not touch `Mini-TV/` or other apps in the same repo. Stage Motion-Android files only (no `git add -A`). Commits use J T &lt;jor.teron@gmail.com&gt;. Discuss first; build or push only when Jor asks. Send APKs as attachments with a short summary. Front camera is not mirrored; 1080p60 may drop frames on slower phones. Cloud sign-in needs a one-time Android OAuth client (package + SHA-1) in Google Cloud Console; until then, leave upload off — the rest of the app still works.

## Notes

- In Settings, use "Battery optimisation" to exempt the app, so aggressive battery savers don't kill it.
- Frames are processed on the CPU. 640x480 at 30 fps is the target; 1080p/60 may drop frames on slower phones.

## v0.4: optional Google Drive upload (Main mode only)

Settings > "Cloud upload (Google Drive)": enable, sign in once (kept across restarts), Wi-Fi only (default on),
delete the phone's copy after a confirmed upload (Never / 1 day / 7 days), optional Drive storage cap, status line.
Clips (own and received from Remote Cams) go to Drive `MotionAndroid/<camera>/<YYYY_MM_DD>/`. Uses the `drive.file`
scope and Drive REST v3 resumable uploads. Off by default and isolated: failures only show in the status line.
Needs an Android OAuth client in Google Cloud Console (package `com.jorteron.motionandroid` + signing SHA-1).
