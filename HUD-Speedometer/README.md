# HUD Speedometer

v0.1 — a landscape GPS HUD speedometer for a phone on the dashboard. The background is pure black (OLED), the digits are green DSEG7, and the display is mirrored by default so it can be read in the windscreen.

## Features

- Speed from the phone GPS, metric only: km/h or m/s
- Swipe up for Settings (units, mirror, smoothing, night dim, brightness, digit size)
- Swipe left is reserved for a later OBD page
- Toasts are used only on the Settings screen

Package: `com.jor.hudspeedo`. The DSEG7 font is under the license in `app/DSEG-LICENSE.txt`.

## Build

Requirements: JDK 17 and the Android SDK (platform 34, build-tools 34). Plain Java, no Kotlin, no AndroidX libraries. AGP 8.5.2, Gradle 8.7 (wrapper included), minSdk 26, targetSdk 34.

```sh
cd HUD-Speedometer
echo "sdk.dir=/path/to/android-sdk" > local.properties
JAVA_HOME=/path/to/jdk-17 ./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```
