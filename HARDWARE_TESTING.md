# Hardware testing — Adaptive ANC for Liberty 4 Pro (A3954)

These steps are for the Android Adaptive ANC app and a **Soundcore Liberty 4 Pro, model A3954**. There is no iOS or TestFlight build to test. Control uses Classic Bluetooth RFCOMM.

Manual RFCOMM control was checked on one physical Liberty 4 Pro. Automatic noise-driven switching has not been checked on hardware yet. See [Verified on hardware](#verified-on-hardware). Unit tests check the codec, the engine, and fakes.

The app is not certified hearing protection. Estimated dBA from the phone microphone is not a dosimeter reading. The app cannot reliably react to sudden impulse noises. ANC levels are earbud steps, not a measured reduction in decibels.

Packet bytes come from [Oppzippy/OpenSCQ30](https://github.com/Oppzippy/OpenSCQ30). The slider direction also follows the hardware note in [SckraT/OpenSCL4](https://github.com/SckraT/OpenSCL4). License: [LICENSE.txt](LICENSE.txt) (GPL-3.0).

## Where the bytes come from

Read in this fork:

- `lib/src/devices/soundcore/common/packet.rs` and `checksum.rs` — framing and the wrapping sum.
- `lib/src/devices/soundcore/common/packet/outbound/request_state.rs` — `01 01`, golden bytes `08 EE 00 00 00 01 01 0A 00 02`.
- `lib/src/devices/soundcore/common/modules/sound_modes_v2/state_modifier.rs` — set command `06 81`, skipped when the struct is unchanged.
- `lib/src/devices/soundcore/common/modules/sound_modes_v2/packet_handler.rs` — inbound `06 01` replaces the sound-mode struct. That is the manual-change signal (earbud button, case, or another phone).
- `lib/src/devices/soundcore/a3954/structures.rs` — ambient 0 ANC, 1 transparency, 2 normal, 3 airplane; slider byte; airplane-update byte; wind-noise bits.
- `lib/src/devices/soundcore/a3954/packets/inbound/state_update.rs` and the fixture in `a3954.rs` `parses_known_packet` — battery and sound-mode offsets. Sound modes start at state-body index 125 in that fixture. Left/right battery are body bytes 2 and 3 as percents. Case battery is body byte 37, raw 0–9, shown as raw+1 out of 10.
- `lib/src/devices/soundcore/common/modules/dual_battery/packet_handler.rs` — inbound `01 03` and `01 04`.
- `lib/src/devices/soundcore.rs` — RFCOMM vendor UUID mask and standard SPP fallback. BLE is intentionally not used.
- `tools/soundcore-device-faker/devices/a3954.toml` — service UUID `0cf12d31-fac3-4553-bd80-d6832e7b3954` and the comment that slider `<6` is transparency, `6` is normal, `>6` is noise canceling.

Compared with:

- **SckraT/OpenSCL4** `a3954/modules/sound_modes/setting_handler.rs` (read 2026-12-01). It documents the same slider direction and says it was checked on a Liberty 4 Pro: with the halves swapped, strengths 1 and 5 both sounded like maximum. ANC strength 1–5 is slider 7–11. Transparency strength 1–5 is slider 5–1. Normal is slider 6.
- **d7omdev/soundcore-control** — repository is reachable and does not contain an A3954 sound-mode implementation (code search returned no matches). No extra command was taken from it.
- **spizganed/QuickBuds** — repository is reachable. Code search for A3954 / Liberty 4 Pro returned no sound-mode packets to copy.
- **cetio/soundcore-a3954-dump** — points back at OpenSCQ30 for the real layout and agrees on early battery and serial offsets. It is not a second command set.

## Slider bug in this fork

`lib/src/devices/soundcore/a3954/modules/sound_modes/setting_handler.rs` in **this** tree maps slider 1–5 to ANC and 7–11 to transparency. That contradicts `a3954.toml` and the hardware note in OpenSCL4. The Adaptive ANC app follows the toml and OpenSCL4. The inherited OpenSCQ30 settings screen was not changed, so that screen can still send the swapped mapping. Do not run both against the same Liberty 4 Pro while comparing levels until the handler is fixed and retested.

## ANC levels 6–10

Upstream exposes five ANC strengths, not levels numbered 6–10. This app labels them 6–10 because that is the product scale requested for the UI:

| App level | Wire ambient | Wire slider | OpenSCL4 strength |
| --- | --- | --- | --- |
| ANC 6 | 0 | 7 | 1 |
| ANC 7 | 0 | 8 | 2 |
| ANC 8 | 0 | 9 | 3 |
| ANC 9 | 0 | 10 | 4 |
| ANC 10 | 0 | 11 | 5 |
| Transparency 1–5 | 1 | 5, 4, 3, 2, 1 | strength 1–5 |
| Normal | 2 | 6 | — |

There is no upstream field whose legal values are the integers 6, 7, 8, 9, 10 for ANC. Sending slider 6 means normal, not ANC. If the official Soundcore app numbers the ANC slider 1–5 instead of 6–10, the bytes above are still the five strengths; only the on-screen names differ. That naming has **not** been compared with the official app.

## Gaps

| Gap | What the code does | What to verify |
| --- | --- | --- |
| Airplane ambient mode (byte 0 = 3) | Automation suspends and does not write a command. | Put the earbuds in airplane mode from the official app. The diagnostics line should say the mode is not commanded. Sound should not change. |
| Slider and ambient byte disagree | Level is left unknown. No corrective write. | If you ever capture ambient 0 with slider 1–5, stop and compare with OpenSCL4 before changing the map. |
| Case battery pushes | Case level is parsed only from `01 01`. | Charge the case and wait for a state refresh (reconnect or the next manual refresh). Confirm L/R still track `01 03` without a full state packet. |
| Official-app races | An unexpected `06 01` pauses automation. | Change ANC from the Soundcore app while this app is connected. This app should show the new mode and stop switching until you resume. |
| Vendor UUID on a real phone | Try advertised vendor UUIDs, then the faker UUID, then SPP. | In diagnostics, note which socket connected. A failure of all three is a transport gap, not a reason to invent a UUID. |
| Name match | "Liberty 4 Pro" or "A3954" is only a hint. Serial prefix `3954` is the check. | Connect and confirm the dashboard says the serial prefix matches. |
| Wind-noise and airplane-update bytes | Copied from the last state into `06 81`. | Turn wind reduction on in OpenSCQ30, then let this app switch modes. Wind reduction should stay as it was. |
| Impulse noise | Not claimed. | Clap next to the phone. The level may move, but the earbuds will not track the clap in real time. |
| `06 81` ack | A finished write on an open socket is treated as the new mode after about 400 ms with no reply. A later `06 01` still replaces that mode. | Switch with automation on. The dashboard should settle on the new mode instead of sending the same `06 81` every minimum-switch interval. |
| A-weighting vs a meter | IEC 61672 poles, bilinear, 0 dB at 1 kHz in unit tests. The phone mic is uncalibrated until you enter an offset. | Follow the calibration steps below. |

No other command IDs are sent. Battery charging uses `01 04` only as an inbound report. There is no firmware-update or reboot command.

## Verified on hardware

On 2026-12-02 a Soundcore Liberty 4 Pro (A3954), paired over Classic Bluetooth to an Android 7.1.2 phone (Verizon Orbic RC555L), confirmed:

- The dashboard **Connect** button opened an RFCOMM session to the paired earbuds.
- The manual **ANC**, **Normal**, and **Transparency** buttons changed the earbud sound mode. The phone showed the command going out and a sound-mode update coming back, including a change to Normal.
- Estimated dBA from the phone microphone was positive in that room (about 30–68 dBA), not a negative dBFS number.

Automatic switching when the room crosses the on and off thresholds, and long-term stability of the link, are still for Daniel to confirm. Use the **Auto status** line on the dashboard. A manual button press pauses auto until **Resume Auto**.

No hardware address is recorded here.

## Setup

1. Pair Liberty 4 Pro in Android Bluetooth settings. Leave the official app closed for the first pass.
2. Install the debug APK. Grant microphone, Bluetooth, and notification permission when the dashboard asks.
3. Tap **Connect**. The card should say Connected (RFCOMM) and show the service UUID. If more than one Soundcore device is paired, tap the Liberty 4 Pro row.
4. Confirm the dashboard shows a serial prefix of 3954, left and right percents, and a case level when the case is in range. If the serial does not start with 3954, disconnect. The device is not this model.
5. Tap **Start monitoring** while the activity is on screen. A foreground notification should show an estimated dBA and a mode. Force-stopping the app must not bring the notification back by itself. Rebooting the phone must not start recording.

## Sound mode

Do these with automation off (the dashboard switch).

1. Tap **Normal**. In diagnostics you should see a manual command outcome of `CONFIRMED` only after the state read matches. The earbuds should be in normal mode. If the outcome is `NOT_CONFIRMED`, record the mode the dashboard shows and do not treat the write as successful.
2. Tap **Transparency** at level 1, then 5. Level 1 should be the weakest transparency step and level 5 the strongest. If those are reversed, the slider map is still wrong and automation must stay off.
3. Tap **ANC** at level 6, then 10. Level 6 should be the weakest ANC step above normal. Level 10 should be the strongest. Compare each step with the official app if you can, and write down that app's labels.
4. Press the earbud or case control that changes ambient mode. The dashboard mode should change without this app writing first, and automation should pause.
5. Toggle automation on. The **Auto status** line should say what the engine is waiting for. ANC on can be set from 10 dBA and ANC off from 0 dBA; off stays at least 5 dBA below on. Use a steady noise source (fan, pink noise), not claps. Cross the activation threshold and hold past the activation delay. The mode should become the selected ANC level once, not a burst of duplicate writes. Drop below the off threshold and hold past the deactivation delay. It should return to transparency or normal, whichever quiet mode is set. If a manual button was used, the line says manual override is active until **Resume Auto**.
6. Hold the level between the two thresholds. The mode should stay put.
7. Turn Bluetooth off. The app should retry a few times with increasing pauses, then stop with a failure, without spinning forever. Turn Bluetooth on and connect again from the dashboard.

## Microphone and calibration

1. On the diagnostics or dashboard, note the microphone label. It should prefer `UNPROCESSED` and stay on the phone mic while the earbuds are connected for audio. Play audio to the earbuds and confirm the level still follows room noise, not silence from an earbud mic.
2. Cover the phone mic. The estimate should fall and, if reads fail, automation should suspend and the notification should say the microphone failed. Uncover it and start monitoring again if the service stopped the capture.
3. Place a calibrated SPL meter next to the phone in steady noise. On the calibration screen, enter the meter's dBA and save. The live estimate should move to about that number. Clear calibration and confirm the UI says uncalibrated again.
4. Clap. You may see a peak. Do not expect the earbuds to have switched for that clap.

## Progressive mode

Enable progressive mode and the example bands. Walk a steady noise from quiet to loud. Expected steps, using estimated dBA and the default bands: under 65 transparency 3, 65–69 keep the current mode, then ANC 6, 7, 8, 9, and 10 as the level crosses 70, 75, 80, 85, and 90. A 2 dB hysteresis should keep the previous step until the level is clearly into the next band. None of those steps are a promised attenuation.

## Simulation

Open Simulation without earbuds connected. Step the clock. The status line should change with the slider. Bluetooth diagnostics should not gain a connect or write line from that screen.
