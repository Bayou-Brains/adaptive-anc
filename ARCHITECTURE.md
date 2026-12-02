# Architecture — Adaptive ANC for Liberty 4 Pro (A3954)

Adaptive ANC is an Android application for the **Soundcore Liberty 4 Pro (model A3954)**. The module is `android/adaptive-anc`. It does not target other Soundcore models, iOS, or TestFlight. Control uses Classic Bluetooth RFCOMM, the same transport OpenSCQ30 uses for A3954.

The app does not link the Rust `libopenscq30` shared library. `ExistingSoundcoreProtocolAdapter` is a Kotlin reading of the OpenSCQ30 framing, commands, and A3954 state offsets, locked to the golden request-state bytes and the `parses_known_packet` fixture. Copyright for those structures remains with Oppzippy and the OpenSCQ30 contributors. The slider direction follows `a3954.toml` and SckraT/OpenSCL4, not the swapped handler in this fork. The inherited OpenSCQ30 client under `android/app` is unchanged and is not this product. License: [LICENSE.txt](LICENSE.txt) (GPL-3.0).

```text
MainActivity
  DashboardViewModel
  MonitoringForegroundService
        |
        v
MonitoringSession
  |-- AmbientNoiseMonitor ---- PhoneMicrophone (AudioRecord)
  |-- AdaptiveAncEngine       (pure Kotlin, monotonic clock)
  |-- EarbudController -------- BluetoothCommandQueue
  |         |                  ExistingSoundcoreProtocolAdapter (A3954 only)
  |         v
  |   BluetoothConnectionManager ---- AndroidBluetoothConnector (RFCOMM)
  |-- SettingsRepository (DataStore)
  |-- ProfileRepository (JSON file)
  |-- NoiseHistoryRepository (Room: estimated dBA only)
  |-- DiagnosticsLog (memory)
```

## Components

| Piece | Role |
| --- | --- |
| `ExistingSoundcoreProtocolAdapter` | A3954 only: encodes `01 01` and `06 81`, parses state, `06 01`, `01 03`, and `01 04`. |
| `EarbudController` | Serializes commands, suppresses a write when the confirmed selection already matches, confirms with a state read, and emits manual changes. |
| `BluetoothConnectionManager` | Paired Liberty 4 Pro connect, timeout, bounded exponential backoff. |
| `AmbientNoiseMonitor` | Phone-mic PCM to A-weighted rolling Leq. No sample retention. Levels are estimated dBA. |
| `NoiseCalibrationManager` | Offset = meter reading − uncalibrated level. |
| `AdaptiveAncEngine` | Thresholds, hysteresis, delays, progressive bands, stale-mic suspend, manual override. No Android types except the production clock. |
| `MonitoringForegroundService` | Microphone and connected-device foreground service, notification actions, not sticky. |
| `ProfileRepository` / `SettingsRepository` / `NoiseHistoryRepository` | Profiles, live settings, estimated-level history. |
| `DashboardViewModel` | Liberty 4 Pro dashboard state and manual commands. |

Simulation mode builds its own `AdaptiveAncEngine` and never opens a socket or `AudioRecord`.

## Control loop

1. The user taps Start in the visible activity. The service opens the phone mic and, if a Liberty 4 Pro was chosen, the connection manager holds RFCOMM.
2. Each published estimated level is passed to the engine with the monotonic clock and the last confirmed earbud mode.
3. Between the off and on thresholds the engine keeps the current mode and clears pending timers. A timer also resets when its condition disappears.
4. On `APPLY`, the controller writes `06 81` unless the confirmed mode already matches, then reads `01 01`.
5. An inbound `06 01` that this app did not just write is a manual change. Automation pauses until the user resumes, or until the configured delay, depending on settings.
6. A missing or stale level suspends switching and leaves the last earbud mode in place. The notification says so.
7. A phone call, a failed `AudioRecord`, or a dropped RFCOMM link stops or retries within the bounds above. The service does not restart itself after process death.

## Data that is stored

- Engine settings and the calibration offset (DataStore).
- Profiles as JSON in app files.
- Estimated dBA samples, a calibrated flag, a clipping flag, and the mode label (Room), pruned to 14 days.

Raw PCM, serial numbers, and full state packets are not written to disk. The diagnostics screen keeps a short in-memory log of command names and outcomes.

## Safety

The UI states that the app is not certified hearing protection, that uncalibrated readings are estimated dBA, and that impulse noises are not tracked reliably. ANC steps are not presented as a decibel reduction.
