/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.bayoubrains.adaptiveanc.engine.EngineConfig
import dev.bayoubrains.adaptiveanc.noise.MicSourcePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.settingsDataStore by preferencesDataStore(name = "adaptive_anc_settings")

data class AppSettings(
    val config: EngineConfig = EngineConfig(),
    val calibrationOffsetDb: Double = 0.0,
    val calibrated: Boolean = false,
    val measurementIntervalMs: Long = 250,
    val windowMs: Long = 1_000,
    val activeProfileId: String = "custom",
    val lastDeviceAddress: String? = null,
    val audioSource: MicSourcePreference = MicSourcePreference.AUTO,
)

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

class DataStoreSettingsRepository(
    private val context: Context,
) : SettingsRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs -> decode(prefs) }

    override suspend fun current(): AppSettings = settings.first()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.settingsDataStore.edit { prefs ->
            val next = transform(decode(prefs))
            prefs[KEY_CONFIG] = json.encodeToString(next.config)
            prefs[KEY_OFFSET] = next.calibrationOffsetDb
            prefs[KEY_CALIBRATED] = next.calibrated
            prefs[KEY_INTERVAL] = next.measurementIntervalMs
            prefs[KEY_WINDOW] = next.windowMs
            prefs[KEY_PROFILE] = next.activeProfileId
            prefs[KEY_AUDIO_SOURCE] = next.audioSource.name
            if (next.lastDeviceAddress == null) {
                prefs.remove(KEY_DEVICE)
            } else {
                prefs[KEY_DEVICE] = next.lastDeviceAddress
            }
        }
    }

    private fun decode(prefs: Preferences): AppSettings {
        val config = prefs[KEY_CONFIG]?.let {
            try {
                json.decodeFromString<EngineConfig>(it)
            } catch (_: Exception) {
                EngineConfig()
            }
        } ?: EngineConfig()
        return AppSettings(
            config = config,
            calibrationOffsetDb = prefs[KEY_OFFSET] ?: 0.0,
            calibrated = prefs[KEY_CALIBRATED] ?: false,
            measurementIntervalMs = prefs[KEY_INTERVAL] ?: 250L,
            windowMs = prefs[KEY_WINDOW] ?: 1_000L,
            activeProfileId = prefs[KEY_PROFILE] ?: "custom",
            lastDeviceAddress = prefs[KEY_DEVICE],
            audioSource = prefs[KEY_AUDIO_SOURCE]?.let { name ->
                MicSourcePreference.entries.firstOrNull { it.name == name }
            } ?: MicSourcePreference.AUTO,
        )
    }

    private companion object {
        val KEY_CONFIG = stringPreferencesKey("engine_config")
        val KEY_OFFSET = doublePreferencesKey("calibration_offset_db")
        val KEY_CALIBRATED = booleanPreferencesKey("calibrated")
        val KEY_INTERVAL = longPreferencesKey("measurement_interval_ms")
        val KEY_WINDOW = longPreferencesKey("leq_window_ms")
        val KEY_PROFILE = stringPreferencesKey("active_profile")
        val KEY_DEVICE = stringPreferencesKey("last_device")
        val KEY_AUDIO_SOURCE = stringPreferencesKey("audio_source")
    }
}
