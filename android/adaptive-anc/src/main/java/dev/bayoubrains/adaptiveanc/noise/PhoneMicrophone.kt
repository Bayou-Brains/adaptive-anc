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
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Phone microphone only. Prefers [MediaRecorder.AudioSource.UNPROCESSED] and
 * pins the input to the built-in mic when the platform allows it, so a
 * connected headset does not become the capture device. This class never
 * switches the audio mode to a call.
 */
class PhoneMicrophone(
    context: Context,
) : PcmSource {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val opened = openRecorder()
    private val record = opened.record
    override val sampleRate: Int = opened.sampleRate
    override val sourceLabel: String = opened.label

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val builtin = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtin != null) {
                record.setPreferredDevice(builtin)
            }
        }
        record.startRecording()
    }

    override suspend fun read(buffer: ShortArray): Int = withContext(Dispatchers.IO) {
        val count = record.read(buffer, 0, buffer.size)
        if (count < 0) -1 else count
    }

    override fun release() {
        runCatching { record.stop() }
        record.release()
    }

    private data class Opened(val record: AudioRecord, val sampleRate: Int, val label: String)

    @SuppressLint("MissingPermission")
    private fun openRecorder(): Opened {
        val sources = listOf(
            MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
            MediaRecorder.AudioSource.MIC to "MIC",
        )
        val rates = listOf(48_000, 44_100, 16_000)
        var last = "no microphone"
        for ((source, label) in sources) {
            for (rate in rates) {
                val created = tryCreate(source, rate)
                if (created != null) {
                    return Opened(created, rate, "$label @ $rate Hz")
                }
                last = "$label @ $rate Hz was not available"
            }
        }
        throw IOException("Could not open the phone microphone ($last)")
    }

    @SuppressLint("MissingPermission")
    private fun tryCreate(source: Int, sampleRate: Int): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(
            sampleRate,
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
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(min * 2)
                .build()
        } catch (_: Exception) {
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return record
    }
}

fun phoneCallActive(audioManager: AudioManager): Boolean =
    audioManager.mode == AudioManager.MODE_IN_CALL ||
        audioManager.mode == AudioManager.MODE_IN_COMMUNICATION ||
        audioManager.mode == AudioManager.MODE_RINGTONE
