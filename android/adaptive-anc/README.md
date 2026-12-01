# Adaptive ANC for Soundcore Liberty 4 Pro

On-device Android app for model **A3954**. It estimates a sound level from the phone microphone and can set ANC (levels 6–10), transparency (levels 1–5), or normal mode over classic Bluetooth.

This program is free software under GPL-3.0-or-later. Protocol structures are derived from [OpenSCQ30](https://github.com/Oppzippy/OpenSCQ30) by Oppzippy and contributors. See the repository `LICENSE.txt`.

## What it does not do

- It is **not certified hearing protection**.
- Uncalibrated numbers are **estimated dBA**, not a measurement from a calibrated meter.
- It **cannot reliably react to sudden impulse noises**.
- It does not flash firmware, does not need root, and does not send audio or telemetry off the phone.
- ANC levels are earbud steps. They are not a specific reduction in decibels.

## Build

From the `android/` directory, with Android SDK 35 and JDK 21:

```sh
export ANDROID_HOME="$HOME/android-sdk"
./gradlew :adaptive-anc:testDebugUnitTest :adaptive-anc:assembleDebug
```

Debug APK:

`android/adaptive-anc/build/outputs/apk/debug/adaptive-anc-debug.apk`

The package id is `dev.bayoubrains.adaptiveanc` (`dev.bayoubrains.adaptiveanc.debug` for debug builds). Install it next to the official Soundcore app if you want, but do not expect both apps to command the earbuds at the same time without one of them winning. A change that this app did not request is treated as a manual override.

## Permissions

`RECORD_AUDIO`, `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (paired devices only, `neverForLocation`), `POST_NOTIFICATIONS`, and the foreground-service permissions for the microphone and a connected device.

Monitoring starts only after you tap **Start monitoring** in the open app. The service is not sticky and there is no boot receiver.

## Further reading

- [ARCHITECTURE.md](../../ARCHITECTURE.md)
- [HARDWARE_TESTING.md](../../HARDWARE_TESTING.md)
- [AGENTS.md](../../AGENTS.md)
