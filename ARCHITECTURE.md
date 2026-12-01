# Architecture

Adaptive ANC is a separate Android application module (`android/adaptive-anc`) inside this OpenSCQ30 fork. It does not link the Rust `libopenscq30` shared library. The A3954 packet codec is a Kotlin reading of the upstream Rust framing, commands, and state offsets, locked to the golden request-state bytes and the `parses_known_packet` fixture. The existing OpenSCQ30 app under `android/app` is unchanged and still uses UniFFI.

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
  |         |                  ExistingSoundcoreProtocolAdapter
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
| `ExistingSoundcoreProtocolAdapter` | Encodes `01 01` and `06 81`, parses state, `06 01`, `01 03`, and `01 04`. |
| `EarbudController` | Serializes commands, suppresses a write when the confirmed selection already matches, confirms with a state read, and emits manual changes. |
| `BluetoothConnectionManager` | Paired-device connect, timeout, bounded exponential backoff. |
| `AmbientNoiseMonitor` | PCM to A-weighted rolling Leq. No sample retention. |
| `NoiseCalibrationManager` | Offset = meter reading − uncalibrated level. |
| `AdaptiveAncEngine` | Thresholds, hysteresis, delays, progressive bands, stale-mic suspend, manual override. No Android types except the production clock. |
| `MonitoringForegroundService` | Microphone and connected-device foreground service, notification actions, not sticky. |
| `ProfileRepository` / `SettingsRepository` / `NoiseHistoryRepository` | Profiles, live settings, estimated-level history. |
| `DashboardViewModel` | Dashboard state and manual commands. |

Simulation mode builds its own `AdaptiveAncEngine` and never opens a socket or `AudioRecord`.

## Control loop

1. The user taps Start in the visible activity. The service opens the phone mic and, if a device was chosen, the connection manager holds RFCOMM.
2. Each published level is passed to the engine with the monotonic clock and the last confirmed earbud mode.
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
