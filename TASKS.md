# Tasks — Adaptive ANC for Liberty 4 Pro (A3954)

This list is for the Android Adaptive ANC app. It is not a roadmap for the inherited OpenSCQ30 multi-device client.

## Done in this tree

- Android app scoped to Soundcore Liberty 4 Pro (A3954), with docs and in-app copy that say so.
- A3954 packet codec limited to commands that exist in OpenSCQ30, with the slider direction taken from `a3954.toml` and SckraT/OpenSCL4 rather than this fork's swapped setting handler.
- Adaptive engine with hysteresis, delays, progressive bands, stale-mic suspend, and manual override.
- RFCOMM connection manager with timeout and bounded backoff, command queue, duplicate suppression, and state confirmation. The picker lists paired devices whose names look like Liberty 4 Pro or A3954.
- Phone-mic monitor, calibration offset, Room history of estimates, foreground service, Material 3 screens, profiles, simulation.
- Unit tests and a GitHub Actions workflow that installs the Android SDK, runs the tests, uploads a debug APK, and publishes that APK on a `v*` tag.
- Safety copy: not certified hearing protection, estimated dBA, impulse-noise caveat. Android-only note: no iOS or TestFlight build, because control is Classic Bluetooth RFCOMM.

## Not done

- Run `HARDWARE_TESTING.md` on a Liberty 4 Pro and record the results. Until that happens, do not describe earbud behavior as verified.
- Decide whether to fix `a3954/modules/sound_modes/setting_handler.rs` so the inherited OpenSCQ30 screen matches OpenSCL4. That screen was left unchanged and is not the Adaptive ANC app.
- Compare UI levels 6–10 with the numbers shown in the official Soundcore app. The wire steps are the five strengths; the 6–10 names are local labels.
- Capture whether a real phone's RFCOMM UUID is the faker UUID or only the vendor prefix. The connector already tries both plus SPP.
- Instrumented tests on a device (microphone routing, notification actions, permission flow).
- A signed release build. Debug APKs are unsigned by a release key on purpose. Do not commit a keystore.
- An iOS build. Out of scope while A3954 control stays on RFCOMM.
