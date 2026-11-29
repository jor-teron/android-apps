# android-apps

Jor Teron's Android apps, one folder per app. Most are tiny plain-Java apps built with his Grok Bot assistants and sideloaded, not published on the Play Store.

## Apps in this repo

| App | Description | Version | Status |
|---|---|---|---|
| [ButtonFix](ButtonFix/) | On-screen replacements for broken power and volume buttons (shake/proximity wake, screen off, floating nav dot, battery info) | v0.9 | Released, sideloaded |
| [DupeFinder](DupeFinder/) | Exact-content duplicate file finder with type filters and folder settings | v0.2 | Released, sideloaded |
| [HUD-Speedometer](HUD-Speedometer/) | Landscape GPS HUD speedometer with green DSEG7 digits | v0.1 | Released, sideloaded |
| [LLM-Cluster](LLM-Cluster/) | Private on-device LLM cluster over Wi-Fi LAN | v0.1 | Released, sideloaded |
| [Mini-TV](Mini-TV/) | "Phone TV": full-screen TV page WebView with a floating channel keypad | v0.2 | Released, sideloaded |
| [Motion-Android](Motion-Android/) | Motion-triggered MP4 recording with a live MJPEG stream, Remote Cam pairing, and optional Google Drive upload | v0.4 | Released, sideloaded |
| [Paper-Keyboard](Paper-Keyboard/) | Planned app that types from a printed ArUco keyboard sheet over LAN | — | Planning (sheets and plan only) |

[Keypad Launcher](https://github.com/jor-teron/keypad-launcher) (v0.54) lives in its own repository. It is an Android home launcher with a large dial pad, categorized app drawer, and optional floating IPTV WebView.

## Building

Most of the Java apps share the same stack: JDK 17, Android SDK platform 34, Android Gradle Plugin 8.5.2, and Gradle 8.7 (wrapper included). They are typically plain Java with no Kotlin or AndroidX, except as noted in each folder's README.

```sh
cd <app-folder>
echo "sdk.dir=/path/to/android-sdk" > local.properties
JAVA_HOME=/path/to/jdk-17 ./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Special cases:

- **LLM-Cluster** needs the NDK and CMake, and the `llama.cpp` git submodule at `third_party/llama.cpp` (tag b12214). After cloning this repo, run `git submodule update --init LLM-Cluster/third_party/llama.cpp`. Model files are not in this repo.
- **Motion-Android** also uses ZXing and Google Play Services Auth; see its README.
- **Paper-Keyboard** has no Android app code yet. Printable sheets can be regenerated with the Python scripts in that folder.

Each folder's README has the full feature list and any extra build notes.
