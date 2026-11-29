# ButtonFix

A tiny (~57 KB) Android accessibility app that replaces broken hardware buttons with on-screen and sensor-based controls.

Credit: Jor Teron · Current version: 0.9 · Release: 2026-10-05 – 2026-10-09

## 1. How it started
Jor's phone had a non-working power button, non-working volume buttons and a loose USB port. Instead of repairing the phone, we built a small app to stand in for the missing buttons. Version 0.1 was built on 2026-10-05, and the app was refined through v0.9 in quick, discussion-first rounds.

## 2. User needs
- Wake the screen and turn it off without a power button.
- Change volume without volume keys.
- See at a glance whether the phone is really charging, because the USB connector is loose.
- Have Back and Recents always reachable.
- Keep the app lightweight, minimal, dark by default, and built off the user's low-RAM PC.

## 3. What it does
ButtonFix runs a small foreground service ("Screen wake") and an accessibility service. Together they let you wake the phone by shaking it or using the proximity sensor, and turn the screen off by covering the sensor. A floating dot gives you Back and Recents, and a dark dashboard shows detailed battery and charging status with colour-coded alerts.

## 4. Features (v0.9)
- **Shake to wake:** on by default, with an adjustable 1G–5G sensitivity.
- **Proximity wake:** off by default. Modes are near→far, far→near, double near→far, double far→near, and near→far + face-up (beta). Adjustable double-gesture window.
- **Cover to turn screen off:** off by default, with a 0.5–2.0 s hold. Pauses during calls, ignores covering for 3 s after a wake, and prevents conflicts with the wake modes.
- **Lock button:** uses Device Admin.
- **Dim and volume sliders.**
- **Floating nav dot:** off by default. Tap for Back, double-tap for Recents. Snaps to an edge within ~50 dp, with adjustable size and opacity, a reset option and a show/hide switch.
- **Battery card:** flat, thick battery icon, big %, CHARGING/DISCHARGING state, charge rate (green `+mA` when charging, red `-mA` when not), charge counter with an estimated full capacity, and temperature.
- **Charging gradient by level:** grey 0–25%, cool blues 26–70%, orange 71–80%, pulsing red 81–100%.
- **80% stop-charging alert and above-80% battery-wear warning,** each once per session.
- **Starts after reboot or update.**
- **Beta: Wave Scroll,** which scrolls by waving at the front camera (parked, not being improved).
- Slide switches (green on, grey off), translucent cards, no scrollbar, and an About section.

## 5. Methods and techniques
- Accelerometer shake detection with a short `SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP`.
- Proximity sensor state machine with hold timers, debounce, post-wake ignore windows and conflict rules.
- `AccessibilityService.performGlobalAction` for Back, Recents and Lock screen, with Device Admin `lockNow()` as a fallback.
- `TYPE_APPLICATION_OVERLAY` window for the nav dot, with edge-snap logic.
- `BatteryManager` properties (`CURRENT_NOW`, `CHARGE_COUNTER`) plus the sticky `ACTION_BATTERY_CHANGED`. Full capacity is estimated as counter ÷ level × 100.
- `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` receiver to restart services.
- Size: from 5.4 MB down to ~33–57 KB by dropping Material/AppCompat and turning on R8 minify and resource shrinking, with vector-only drawables.

## 6. Technology
Java 17, Android framework APIs only (no AndroidX, AppCompat, Material or Compose), Gradle with AGP 8.5.2, minSdk 24, target/compileSdk 34. Signed with the debug keystore for sideloading. Built on the assistant's computer.

## 7. Future plans
- **Next:** system-wide volume buttons, either as a long-press menu on the nav dot or a separate floating volume dot.
- **Ideas:** long-press for Home, keep the screen on while charging, a low-battery alert, a Quick Settings lock tile, haptic feedback on the nav dot, a configurable alert level, bigger touch targets, high contrast and TalkBack labels.
- **Parked:** scheduled power on/off, reboot and full power-off (these need root or OEM rights), and Wave Scroll improvements.

## 8. Ending notes
ButtonFix is built for one real phone, a Lava Play Ultra 5G with broken keys, and stays small and simple on purpose. Sensor behaviour varies between devices, so test new sensor features on the target phone. Features are discussed first and built only after Jor confirms.
