/*
 * Adaptive ANC for Soundcore Liberty 4 Pro (A3954)
 * Copyright (C) 2026 Bayou-Brains
 *
 * Field layout from OpenSCQ30 lib/src/devices/soundcore/a3954/
 * and tools/soundcore-device-faker/devices/a3954.toml.
 * Slider direction follows the hardware-checked mapping in SckraT/OpenSCL4
 * (7–11 noise canceling, 6 normal, 1–5 transparency), which matches a3954.toml
 * and disagrees with this fork's SoundModesSettingHandler. See HARDWARE_TESTING.md.
 *
 * Copyright (C) Oppzippy and contributors for the upstream structures.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package dev.bayoubrains.adaptiveanc.protocol

/**
 * Product-facing sound mode.
 *
 * ANC levels 6–10 are the five verified strengths, labeled the way this app's
 * UI asks for them. On the wire they are slider positions 7–11
 * (level 6 → slider 7, level 10 → slider 11). Transparency levels 1–5 are
 * slider positions 5 down to 1. Normal is ambient mode 2 and slider 6.
 *
 * These labels are not a separate protocol field. OpenSCQ30 and OpenSCL4 show
 * the same five ANC steps as strength 1–5. Nothing here claims a decibel
 * reduction for a level.
 */
sealed interface DesiredMode {
    data class Anc(val level: Int) : DesiredMode {
        init {
            require(level in ANC_LEVELS) { "ANC level $level is outside 6–10" }
        }
    }

    data class Transparency(val level: Int) : DesiredMode {
        init {
            require(level in TRANSPARENCY_LEVELS) { "Transparency level $level is outside 1–5" }
        }
    }

    data object Normal : DesiredMode

    companion object {
        val ANC_LEVELS = 6..10
        val TRANSPARENCY_LEVELS = 1..5
    }
}

enum class AmbientKind {
    NOISE_CANCELING,
    TRANSPARENCY,
    NORMAL,
    AIRPLANE,
    UNKNOWN,
}

/**
 * The four-byte sound-mode struct OpenSCQ30 sends with command `06 81`
 * and receives with command `06 01` and inside the `01 01` state body.
 *
 * Byte 0 ambient: 0 noise canceling, 1 transparency, 2 normal, 3 airplane.
 * Byte 1 slider 1–11.
 * Byte 2 airplane-update: 0 manual, 1 automatic. Preserved on write.
 * Byte 3 wind noise: bit 0 suppression enabled, bit 1 detected. Preserved on write.
 */
data class A3954SoundMode(
    val ambient: AmbientKind,
    val slider: Int,
    val ancLevel: Int?,
    val transparencyLevel: Int?,
    val airplaneUpdate: Int,
    val windNoise: Int,
) {
    fun desiredOrNull(): DesiredMode? = when (ambient) {
        AmbientKind.NOISE_CANCELING -> ancLevel?.let { DesiredMode.Anc(it) }
        AmbientKind.TRANSPARENCY -> transparencyLevel?.let { DesiredMode.Transparency(it) }
        AmbientKind.NORMAL -> DesiredMode.Normal
        AmbientKind.AIRPLANE, AmbientKind.UNKNOWN -> null
    }

    fun sameSelection(other: A3954SoundMode): Boolean =
        ambient == other.ambient && slider == other.slider

    fun toBody(): ByteArray = byteArrayOf(
        ambientByte(ambient).toByte(),
        slider.toByte(),
        (airplaneUpdate and 0xFF).toByte(),
        (windNoise and 0xFF).toByte(),
    )

    fun displayLabel(): String = when (ambient) {
        AmbientKind.NOISE_CANCELING -> ancLevel?.let { "ANC $it" } ?: "ANC (slider $slider)"
        AmbientKind.TRANSPARENCY -> transparencyLevel?.let { "Transparency $it" }
            ?: "Transparency (slider $slider)"
        AmbientKind.NORMAL -> "Normal"
        AmbientKind.AIRPLANE -> "Airplane"
        AmbientKind.UNKNOWN -> "Unknown"
    }

    companion object {
        fun fromDesired(desired: DesiredMode, preserved: A3954SoundMode?): A3954SoundMode {
            val airplane = preserved?.airplaneUpdate ?: 0
            val wind = preserved?.windNoise ?: 0
            return when (desired) {
                is DesiredMode.Anc -> A3954SoundMode(
                    ambient = AmbientKind.NOISE_CANCELING,
                    slider = desired.level + 1,
                    ancLevel = desired.level,
                    transparencyLevel = null,
                    airplaneUpdate = airplane,
                    windNoise = wind,
                )
                is DesiredMode.Transparency -> A3954SoundMode(
                    ambient = AmbientKind.TRANSPARENCY,
                    slider = 6 - desired.level,
                    ancLevel = null,
                    transparencyLevel = desired.level,
                    airplaneUpdate = airplane,
                    windNoise = wind,
                )
                DesiredMode.Normal -> A3954SoundMode(
                    ambient = AmbientKind.NORMAL,
                    slider = 6,
                    ancLevel = null,
                    transparencyLevel = null,
                    airplaneUpdate = airplane,
                    windNoise = wind,
                )
            }
        }

        fun fromBody(body: ByteArray, offset: Int = 0): A3954SoundMode? {
            if (offset < 0 || body.size < offset + 4) return null
            val ambientRaw = body[offset].toInt() and 0xFF
            val slider = body[offset + 1].toInt() and 0xFF
            val airplane = body[offset + 2].toInt() and 0xFF
            val wind = body[offset + 3].toInt() and 0xFF
            val ambient = when (ambientRaw) {
                0 -> AmbientKind.NOISE_CANCELING
                1 -> AmbientKind.TRANSPARENCY
                2 -> AmbientKind.NORMAL
                3 -> AmbientKind.AIRPLANE
                else -> AmbientKind.UNKNOWN
            }
            // Only map a level when the slider sits on the half OpenSCL4 verified
            // for that ambient mode. A mismatch is reported with a null level so
            // automation will not invent a correction.
            val anc = if (ambient == AmbientKind.NOISE_CANCELING && slider in 7..11) slider - 1 else null
            val transparency = if (ambient == AmbientKind.TRANSPARENCY && slider in 1..5) 6 - slider else null
            return A3954SoundMode(ambient, slider, anc, transparency, airplane, wind)
        }

        private fun ambientByte(kind: AmbientKind): Int = when (kind) {
            AmbientKind.NOISE_CANCELING -> 0
            AmbientKind.TRANSPARENCY -> 1
            AmbientKind.NORMAL -> 2
            AmbientKind.AIRPLANE -> 3
            AmbientKind.UNKNOWN -> error("cannot encode an unknown ambient mode")
        }
    }
}

data class BatteryReport(
    val leftPercent: Int?,
    val rightPercent: Int?,
    val leftCharging: Boolean?,
    val rightCharging: Boolean?,
    /** Case level after OpenSCQ30's +1 offset, on a 0–10 scale. Null when the byte is absent. */
    val caseLevelOutOf10: Int?,
    val casePercent: Int?,
)

data class A3954Snapshot(
    val serialNumber: String?,
    val isA3954Serial: Boolean,
    val battery: BatteryReport,
    val soundMode: A3954SoundMode?,
)

/**
 * Offsets into the `01 01` state body, walked from
 * `a3954/packets/inbound/state_update.rs` and locked to the fixture in
 * `a3954.rs` `parses_known_packet` (sound modes begin at body index 125).
 *
 * Case battery uses `CaseBatteryLevelConfiguration { max_level: 10, level_offset: 1 }`.
 * Earbud batteries use `dual_battery(100)` with no offset, so the raw byte is a percent.
 */
object A3954StateLayout {
    const val LEFT_BATTERY = 2
    const val RIGHT_BATTERY = 3
    const val LEFT_CHARGING = 4
    const val RIGHT_CHARGING = 5
    const val SERIAL = 16
    const val SERIAL_LENGTH = 16
    const val CASE_BATTERY = 37
    const val SOUND_MODE = 125
    const val MIN_BODY = SOUND_MODE + 4

    fun parse(body: ByteArray): A3954Snapshot {
        fun percent(index: Int): Int? {
            if (body.size <= index) return null
            val value = body[index].toInt() and 0xFF
            return value.takeIf { it in 0..100 }
        }
        fun charging(index: Int): Boolean? {
            if (body.size <= index) return null
            return (body[index].toInt() and 0xFF) == 1
        }
        val serial = if (body.size >= SERIAL + SERIAL_LENGTH) {
            val slice = body.copyOfRange(SERIAL, SERIAL + SERIAL_LENGTH)
            val text = slice.toString(Charsets.US_ASCII)
            text.takeIf { text.all { it.isLetterOrDigit() } }
        } else {
            null
        }
        val case = if (body.size > CASE_BATTERY) {
            val raw = body[CASE_BATTERY].toInt() and 0xFF
            if (raw in 0..9) {
                val level = raw + 1
                level to level * 10
            } else {
                null to null
            }
        } else {
            null to null
        }
        return A3954Snapshot(
            serialNumber = serial,
            isA3954Serial = serial?.startsWith("3954") == true,
            battery = BatteryReport(
                leftPercent = percent(LEFT_BATTERY),
                rightPercent = percent(RIGHT_BATTERY),
                leftCharging = charging(LEFT_CHARGING),
                rightCharging = charging(RIGHT_CHARGING),
                caseLevelOutOf10 = case.first,
                casePercent = case.second,
            ),
            soundMode = A3954SoundMode.fromBody(body, SOUND_MODE),
        )
    }
}
