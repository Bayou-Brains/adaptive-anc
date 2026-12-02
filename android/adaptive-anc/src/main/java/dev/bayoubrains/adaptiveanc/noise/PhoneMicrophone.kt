/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.noise

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Phone microphone only. Skips [MediaRecorder.AudioSource.UNPROCESSED] unless
 * [AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED] is "true", because
 * some HALs (msm8916 on Android 7.1) open that source and then deliver silence.
 * A source that starts but stays at zero is released and the next candidate is used.
 */
class PhoneMicrophone private constructor(
    private val record: AudioRecord,
    override val sampleRate: Int,
    override val sourceLabel: String,
) : PcmSource {
    override suspend fun read(buffer: ShortArray): Int = withContext(Dispatchers.IO) {
        val count = record.read(buffer, 0, buffer.size)
        if (count < 0) -1 else count
    }

    override fun release() {
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    companion object {
        suspend fun open(
            context: Context,
            preference: MicSourcePreference,
            onStatus: (String) -> Unit,
            log: (LogLine) -> Unit,
        ): PhoneMicrophone = withContext(Dispatchers.IO) {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val support = audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
            val unprocessedSupported = support == "true"
            log(LogLine.Debug("PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED=${support ?: "null"}"))
            if (preference == MicSourcePreference.UNPROCESSED && !unprocessedSupported) {
                log(LogLine.Warn("Unprocessed was requested but this phone does not support it. Using the auto chain."))
            }
            val attempts = AudioSourcePlanner.candidates(preference, unprocessedSupported)
            val notes = mutableListOf<String>()
            for (candidate in attempts) {
                val label = "${candidate.input} @ ${candidate.sampleRate} Hz"
                onStatus("Trying microphone $label")
                log(LogLine.Info("attempt $label"))
                val opened = tryCreate(candidate) 
                if (opened == null) {
                    notes += "$label unavailable"
                    log(LogLine.Warn("$label did not initialize"))
                    continue
                }
                pinBuiltInMic(audioManager, opened.record, log)
                val minBuffer = opened.minBuffer
                log(
                    LogLine.Info(
                        "$label state=${opened.record.state} buffer=$minBuffer recordingState=${opened.record.recordingState}",
                    ),
                )
                try {
                    opened.record.startRecording()
                } catch (error: Exception) {
                    notes += "$label start failed"
                    log(LogLine.Warn("$label startRecording failed: ${error.javaClass.simpleName}"))
                    releaseQuietly(opened.record)
                    continue
                }
                log(
                    LogLine.Debug(
                        "$label after start recordingState=${opened.record.recordingState}",
                    ),
                )
                val probe = probeForEnergy(opened.record, candidate.sampleRate)
                when (probe) {
                    is ProbeResult.Live -> {
                        val notice = if (notes.isEmpty()) label else "$label after ${notes.joinToString("; ")}"
                        onStatus("Microphone live: $notice")
                        log(
                            LogLine.Info(
                                "first frames $label count=${probe.sampleCount} peak=${probe.peak} " +
                                    "rmsDbfs=${"%.1f".format(probe.rmsDbfs)}",
                            ),
                        )
                        return@withContext PhoneMicrophone(opened.record, candidate.sampleRate, notice)
                    }
                    is ProbeResult.Dead -> {
                        notes += "$label ${probe.reason}"
                        log(LogLine.Warn("fallback from $label: ${probe.reason}"))
                        releaseQuietly(opened.record)
                    }
                }
            }
            val summary = notes.joinToString("; ").ifBlank { "no input opened" }
            log(LogLine.Error("microphone failed: $summary"))
            throw IOException("Could not open a working phone microphone ($summary)")
        }

        private fun pinBuiltInMic(audioManager: AudioManager, record: AudioRecord, log: (LogLine) -> Unit) {
            val builtin = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtin == null) {
                log(LogLine.Debug("no TYPE_BUILTIN_MIC in the input device list"))
                return
            }
            val pinned = runCatching { record.setPreferredDevice(builtin) }.getOrDefault(false)
            log(LogLine.Debug("setPreferredDevice(TYPE_BUILTIN_MIC)=$pinned"))
        }

        @SuppressLint("MissingPermission")
        private fun tryCreate(candidate: CaptureCandidate): Opened? {
            val source = androidSource(candidate.input)
            val min = AudioRecord.getMinBufferSize(
                candidate.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (min <= 0) return null
            val record = try {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(candidate.sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(min * 2)
                    .build()
            } catch (_: Exception) {
                return null
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                releaseQuietly(record)
                return null
            }
            return Opened(record, min)
        }

        private fun probeForEnergy(record: AudioRecord, sampleRate: Int): ProbeResult {
            val buffer = ShortArray((sampleRate / 10).coerceIn(256, 4_096))
            val probe = SilenceProbe()
            val finished = AtomicBoolean(false)
            val watchdog = Thread({
                try {
                    Thread.sleep(AudioSourcePlanner.STALL_WINDOW_MS + 400)
                    if (finished.compareAndSet(false, true)) {
                        runCatching { record.stop() }
                    }
                } catch (_: InterruptedException) {
                    // The probe finished first.
                }
            }, "adaptive-anc-mic-watch")
            watchdog.isDaemon = true
            watchdog.start()
            try {
                while (true) {
                    val count = try {
                        record.read(buffer, 0, buffer.size)
                    } catch (_: Exception) {
                        -1
                    }
                    when (probe.onRead(count, buffer, SystemClock.elapsedRealtime())) {
                        ProbeVerdict.LIVE -> {
                            finished.set(true)
                            watchdog.interrupt()
                            return summarize(buffer, count)
                        }
                        ProbeVerdict.DEAD -> return ProbeResult.Dead(
                            if (count < 0) "read error $count" else "silent for ${AudioSourcePlanner.STALL_WINDOW_MS} ms",
                        )
                        ProbeVerdict.KEEP_WAITING -> Unit
                    }
                }
            } finally {
                watchdog.interrupt()
            }
        }

        private fun summarize(buffer: ShortArray, count: Int): ProbeResult.Live {
            var peak = 0
            var energy = 0.0
            val limit = count.coerceAtLeast(0).coerceAtMost(buffer.size)
            for (index in 0 until limit) {
                val magnitude = abs(buffer[index].toInt())
                if (magnitude > peak) peak = magnitude
                energy += magnitude.toDouble() * magnitude.toDouble()
            }
            val rms = if (limit == 0) 0.0 else sqrt(energy / limit) / 32768.0
            val dbfs = if (rms > 0.0) 20.0 * log10(rms) else Double.NEGATIVE_INFINITY
            return ProbeResult.Live(limit, peak, dbfs)
        }

        private fun androidSource(input: CaptureInput): Int = when (input) {
            CaptureInput.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
            CaptureInput.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            CaptureInput.MIC -> MediaRecorder.AudioSource.MIC
            CaptureInput.DEFAULT -> MediaRecorder.AudioSource.DEFAULT
        }

        private fun releaseQuietly(record: AudioRecord) {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
    }

    private data class Opened(val record: AudioRecord, val minBuffer: Int)

    private sealed interface ProbeResult {
        data class Live(val sampleCount: Int, val peak: Int, val rmsDbfs: Double) : ProbeResult
        data class Dead(val reason: String) : ProbeResult
    }
}

sealed interface LogLine {
    val message: String
    data class Debug(override val message: String) : LogLine
    data class Info(override val message: String) : LogLine
    data class Warn(override val message: String) : LogLine
    data class Error(override val message: String) : LogLine
}

fun phoneCallActive(audioManager: AudioManager): Boolean =
    audioManager.mode == AudioManager.MODE_IN_CALL ||
        audioManager.mode == AudioManager.MODE_IN_COMMUNICATION ||
        audioManager.mode == AudioManager.MODE_RINGTONE
