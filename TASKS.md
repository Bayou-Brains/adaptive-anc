# Tasks

## Done in this tree

- A3954 packet codec limited to commands that exist in OpenSCQ30, with the slider direction taken from `a3954.toml` and OpenSCL4 rather than this fork's swapped setting handler.
- Adaptive engine with hysteresis, delays, progressive bands, stale-mic suspend, and manual override.
- RFCOMM connection manager with timeout and bounded backoff, command queue, duplicate suppression, and state confirmation.
- Phone-mic monitor, calibration offset, Room history of estimates, foreground service, Material 3 screens, profiles, simulation.
- Unit tests and a GitHub Actions workflow that runs them, uploads a debug APK, and publishes that APK on a `v*` tag.

## Not done

- Run `HARDWARE_TESTING.md` on a Liberty 4 Pro and record the results. Until that happens, do not describe earbud behavior as verified.
- Decide whether to fix `a3954/modules/sound_modes/setting_handler.rs` in this fork so the original OpenSCQ30 screen matches OpenSCL4. That screen was left unchanged.
- Compare UI levels 6–10 with the numbers shown in the official Soundcore app. The wire steps are the five strengths; the 6–10 names are local labels.
- Capture whether a real phone's RFCOMM UUID is the faker UUID or only the vendor prefix. The connector already tries both plus SPP.
- Instrumented tests on an emulator or device (microphone routing, notification actions, permission flow).
- A signed release build. Debug APKs are unsigned by a release key on purpose. Do not commit a keystore.
