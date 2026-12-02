# Adaptive ANC for Soundcore Liberty 4 Pro (A3954)

Android app that estimates room noise with the phone microphone and switches a **Soundcore Liberty 4 Pro (model A3954)** between ANC, transparency, and normal mode. It runs on the phone. There is no account, cloud service, subscription, analytics, or firmware change.

## Download APK

**[Download the latest debug APK](https://github.com/Bayou-Brains/adaptive-anc/releases/latest/download/adaptive-anc-debug.apk)**

[All releases](https://github.com/Bayou-Brains/adaptive-anc/releases/latest)

Each tagged release includes `adaptive-anc-debug.apk`, so that direct link always points at the newest release. The same build is also attached as `adaptive-anc-<tag>-debug.apk`. These are debug builds, not signed with a release key. The app is **not certified hearing protection**. Uncalibrated readings are **estimated dBA**, and it **cannot reliably react to sudden impulse noises**.

This repository is a fork of [Oppzippy/OpenSCQ30](https://github.com/Oppzippy/OpenSCQ30). The product here is the Adaptive ANC app in `android/adaptive-anc`. The inherited OpenSCQ30 sources stay in the tree because the Liberty 4 Pro packet layout is defined there. They are not a second product and this README is not a catalog of other Soundcore models.

The app is **not certified hearing protection**. Uncalibrated readings are **estimated dBA**. It **cannot reliably react to sudden impulse noises** (claps, crashes, bangs). ANC levels 6–10 are earbud steps, not a measured reduction in decibels. Behavior on a physical pair of earbuds has not been verified in this workspace. See [HARDWARE_TESTING.md](HARDWARE_TESTING.md).

## What it does

- Lists paired phones' Bluetooth devices whose names look like Liberty 4 Pro or A3954, then checks that the serial number starts with `3954`.
- Reads sound mode and left, right, and case battery. Sets ANC levels 6–10, transparency levels 1–5, and normal mode over Classic Bluetooth RFCOMM.
- Confirms a write from the earbud state when the device answers. Treats a mode change it did not request (earbud, case, or the official Soundcore app) as a manual override.
- Measures estimated dBA with the phone microphone (A-weighted level, calibration offset, clipping and stale-reading detection). Raw audio is not stored or sent anywhere.
- Switches modes with hysteresis, activation and deactivation delays, and an optional progressive map from estimated level to an earbud step.
- Keeps monitoring in a foreground notification (pause automation, maximum ANC, stop). Recording starts only after you tap Start in the open app. It does not resume after reboot.
- Profiles (Office, Restaurant, Sporting event, Travel, Quiet room, Custom) with JSON import and export, a noise history of estimated levels, diagnostics, and a simulation screen that does not open Bluetooth.

## How it works

The phone microphone produces an estimated level. `AdaptiveAncEngine` decides whether the Liberty 4 Pro should be in ANC, transparency, or normal, and at which step. `EarbudController` sends only A3954 commands taken from OpenSCQ30: state read `01 01`, sound-mode write `06 81`, and inbound updates `06 01`, `01 03`, and `01 04`. The slider direction (7–11 ANC, 6 normal, 1–5 transparency) follows `tools/soundcore-device-faker/devices/a3954.toml` and the hardware note in [SckraT/OpenSCL4](https://github.com/SckraT/OpenSCL4). UI levels 6–10 are labels for those five ANC strengths.

Details are in [ARCHITECTURE.md](ARCHITECTURE.md).

## Android only (no iOS or TestFlight)

There is no iOS app and no TestFlight build. Liberty 4 Pro control in OpenSCQ30 uses **Classic Bluetooth RFCOMM**, not BLE. This app uses the same socket. That transport is the Android implementation in `android/adaptive-anc`.

## Install a debug APK

GitHub Actions workflow **Adaptive ANC** (`.github/workflows/adaptive-anc.yml`) runs the unit tests, builds the debug APK, and uploads it as the artifact `adaptive-anc-debug-apk`.

On a version tag `v*`, that same workflow attaches both `adaptive-anc-debug.apk` and `adaptive-anc-<tag>-debug.apk` to a GitHub Release. The stable name is what [the direct download](https://github.com/Bayou-Brains/adaptive-anc/releases/latest/download/adaptive-anc-debug.apk) uses. Debug APKs are not signed with a release key. Do not commit a keystore.

Package id: `dev.bayoubrains.adaptiveanc` (`dev.bayoubrains.adaptiveanc.debug` for debug builds). The phone must be **Android 7.1.2 (API 25) or newer**. Android 7.1.2 rejects an APK whose `minSdk` is 26 with "There was a problem parsing the package."

Pair the Liberty 4 Pro in Android Bluetooth settings, install the APK, grant microphone, Bluetooth, and notification permission, then choose the earbuds in the app. The dashboard must show serial prefix `3954` before you trust the connection.

## Build

JDK 21 and Android SDK platform `android-37.2` plus build-tools `37.0.0`. From `android/`:

```sh
export ANDROID_HOME="$HOME/android-sdk"
./gradlew :adaptive-anc:testDebugUnitTest :adaptive-anc:assembleDebug
```

The APK is `android/adaptive-anc/build/outputs/apk/debug/adaptive-anc-debug.apk`.

Module notes: [android/adaptive-anc/README.md](android/adaptive-anc/README.md).

## Hardware testing

Follow [HARDWARE_TESTING.md](HARDWARE_TESTING.md). Until those steps are done on a Liberty 4 Pro, treat earbud behavior as unverified.

## License and attribution

This program is free software under the **GNU General Public License v3.0**. The license text is [LICENSE.txt](LICENSE.txt). Do not remove it.

The codebase is a fork of **Oppzippy/OpenSCQ30**. Copyright in the inherited Rust, Android, and protocol sources remains with Oppzippy and the OpenSCQ30 contributors. Adaptive ANC additions are GPL-3.0-or-later and credit that upstream work in source headers where they copy packet layout.

The A3954 sound-mode slider direction used by this app (noise canceling on slider 7–11, normal at 6, transparency on 1–5) is the mapping documented in OpenSCQ30's `a3954.toml` and confirmed in comments in **SckraT/OpenSCL4** `lib/src/devices/soundcore/a3954/modules/sound_modes/setting_handler.rs`. The handler checked into this fork still has those halves swapped; the Adaptive ANC app does not use that swapped handler.

## More

- [ARCHITECTURE.md](ARCHITECTURE.md)
- [AGENTS.md](AGENTS.md)
- [TASKS.md](TASKS.md)
- [CHANGELOG.md](CHANGELOG.md)
- [HARDWARE_TESTING.md](HARDWARE_TESTING.md)
