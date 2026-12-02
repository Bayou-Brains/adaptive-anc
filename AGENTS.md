# Agent notes — Adaptive ANC for Liberty 4 Pro (A3954)

This repository ships **Adaptive ANC for Soundcore Liberty 4 Pro (model A3954)** as the Android app in `android/adaptive-anc`. It is Android-only. A3954 control uses Classic Bluetooth RFCOMM, so do not add an iOS or TestFlight target for this app.

The tree is a fork of [Oppzippy/OpenSCQ30](https://github.com/Oppzippy/OpenSCQ30). Keep that attribution. The inherited `android/app` module is the upstream multi-device OpenSCQ30 client and is not this product. Do not expand Adaptive ANC to other models.

## Licensing

Keep [LICENSE.txt](LICENSE.txt) (GPL-3.0). New Adaptive ANC code is GPL-3.0-or-later. Do not strip OpenSCQ30 copyright notices. Protocol comments should name the upstream file they were read from. The slider direction citation is SckraT/OpenSCL4 as well as `a3954.toml`.

## Protocol rules

Do not invent Bluetooth commands, checksums, UUIDs, or packet fields.

A3954 facts already checked against this tree, `tools/soundcore-device-faker/devices/a3954.toml`, and SckraT/OpenSCL4:

- Transport is classic RFCOMM. Do not connect over BLE.
- Vendor service UUID prefix `0cf12d31-fac3-4553-bd80-d6832e7`. Fallback SPP UUID `00001101-0000-1000-8000-00805f9b34fb`. The faker UUID is `0cf12d31-fac3-4553-bd80-d6832e7b3954`.
- Framing and the wrapping checksum are `lib/src/devices/soundcore/common/packet.rs` and `checksum.rs`.
- `01 01` requests state. Golden outbound bytes: `08 EE 00 00 00 01 01 0A 00 02`.
- `06 81` sets the 4-byte sound-mode struct. Inbound `06 01` reports a sound-mode change.
- Inbound `01 03` is left/right battery percent. Inbound `01 04` is charging flags.
- Ambient byte: 0 ANC, 1 transparency, 2 normal, 3 airplane.
- Slider: 7–11 ANC strength 1–5, 6 normal, 5–1 transparency strength 1–5. This matches the toml comment and OpenSCL4's hardware note. `a3954/modules/sound_modes/setting_handler.rs` in **this fork has the halves swapped**. The Adaptive ANC app must not copy that handler.
- This app's ANC levels 6–10 are those five strengths (level = slider − 1). They are a label, not a new wire field.
- Preserve the airplane-update byte and the wind-noise byte when writing.
- Case battery in the state body is raw 0–9, displayed as raw+1 out of 10 (`case_battery_level_custom` max 10, offset 1). Earbud batteries are percents (`dual_battery(100)`).
- Confirm a write with the `06 81` ack and a following `01 01` state read. Do not claim the earbuds applied a mode unless that read matches, and do not claim hardware was tested unless it was.

If a level or packet is missing upstream, document the gap and a manual test in `HARDWARE_TESTING.md` instead of guessing bytes.

## Product rules

- On-device only. No cloud, accounts, ads, analytics, or raw-audio upload or storage.
- No root. No firmware flashing.
- UI and docs say this app is for Liberty 4 Pro (A3954) on Android, that it is not certified hearing protection, that uncalibrated readings are estimated dBA, and that it cannot reliably react to impulse noise.
- Say "estimated dBA" when the user has not stored a calibration offset.
- Do not describe ANC steps as a dB reduction.
- The device picker offers paired devices whose names look like Liberty 4 Pro or A3954. Serial prefix `3954` is the check after connect.
- Microphone capture starts from a visible user action. Do not add a boot receiver that restarts recording.
- Prefer `MediaRecorder.AudioSource.UNPROCESSED`, then voice recognition, then the mic. Pin `TYPE_BUILTIN_MIC` when the API allows it. Do not switch `AudioManager` into a call mode.

## Tests

Unit tests for the engine, protocol bytes, calibration, command queue, duplicate suppression, disconnect, and reconnect are in `android/adaptive-anc/src/test`. Run:

```sh
cd android && ./gradlew :adaptive-anc:testDebugUnitTest :adaptive-anc:assembleDebug
```

Do not commit signing secrets or captured Bluetooth logs that contain serial numbers.
