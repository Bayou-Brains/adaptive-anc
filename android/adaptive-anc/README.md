# Adaptive ANC for Soundcore Liberty 4 Pro (A3954)

Android module for this repository. It controls a **Soundcore Liberty 4 Pro, model A3954**, and nothing else. Estimated level comes from the phone microphone. Sound mode is set over Classic Bluetooth RFCOMM.

There is no iOS target and no TestFlight build. A3954 control uses RFCOMM, which this module implements on Android.

This program is free software under GPL-3.0. The license is the repository [LICENSE.txt](../../LICENSE.txt). Packet layout and checksum are from [Oppzippy/OpenSCQ30](https://github.com/Oppzippy/OpenSCQ30) (Oppzippy and contributors). The slider direction matches OpenSCQ30 `tools/soundcore-device-faker/devices/a3954.toml` and the hardware note in [SckraT/OpenSCL4](https://github.com/SckraT/OpenSCL4).

## Safety

- **Not certified hearing protection.**
- Uncalibrated numbers are **estimated dBA**.
- The app **cannot reliably react to sudden impulse noises**.
- ANC levels 6–10 are earbud steps, not a decibel reduction.
- No firmware flashing, no root, no cloud, and no stored microphone recordings.

## Build and install

JDK 21, Android SDK platform `android-37.2`, build-tools `37.0.0`. From the `android/` directory:

```sh
export ANDROID_HOME="$HOME/android-sdk"
./gradlew :adaptive-anc:testDebugUnitTest :adaptive-anc:assembleDebug
```

Debug APK: `android/adaptive-anc/build/outputs/apk/debug/adaptive-anc-debug.apk`.

Package id `dev.bayoubrains.adaptiveanc.debug`. The Adaptive ANC GitHub Actions workflow uploads this APK as the artifact `adaptive-anc-debug-apk`. A `v*` tag publishes `adaptive-anc-debug.apk` (stable latest-download name) and `adaptive-anc-<tag>-debug.apk` on the GitHub Release.

**[Download the latest debug APK](https://github.com/Bayou-Brains/adaptive-anc/releases/latest/download/adaptive-anc-debug.apk)** · [Releases](https://github.com/Bayou-Brains/adaptive-anc/releases/latest)

The device list shows paired devices whose names look like Liberty 4 Pro or A3954. After connect, the app checks that the serial starts with `3954`.

## Permissions

`RECORD_AUDIO`, `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (paired devices only, `neverForLocation`), `POST_NOTIFICATIONS`, plus the foreground-service microphone and connected-device permissions.

Monitoring starts only after **Start monitoring** in the open activity. The service is not sticky and there is no boot receiver.

## Further reading

- [README](../../README.md)
- [ARCHITECTURE.md](../../ARCHITECTURE.md)
- [HARDWARE_TESTING.md](../../HARDWARE_TESTING.md)
