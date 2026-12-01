/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.data

import dev.bayoubrains.adaptiveanc.engine.EngineConfig
import dev.bayoubrains.adaptiveanc.engine.QuietEnvironmentMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AncProfile(
    val id: String,
    val name: String,
    val builtin: Boolean,
    val config: EngineConfig,
)

object ProfileCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun builtins(): List<AncProfile> = listOf(
        profile("office", "Office", EngineConfig(ancActivationThresholdDba = 70, ancDeactivationThresholdDba = 60, ancLevel = 8)),
        profile("restaurant", "Restaurant", EngineConfig(ancActivationThresholdDba = 75, ancDeactivationThresholdDba = 65, ancLevel = 9, transparencyLevel = 2)),
        profile(
            "sporting-event",
            "Sporting event",
            EngineConfig(
                ancActivationThresholdDba = 85,
                ancDeactivationThresholdDba = 75,
                ancLevel = 10,
                transparencyLevel = 2,
                progressiveEnabled = true,
            ),
        ),
        profile("travel", "Travel", EngineConfig(ancActivationThresholdDba = 80, ancDeactivationThresholdDba = 70, ancLevel = 10)),
        profile(
            "quiet-room",
            "Quiet room",
            EngineConfig(
                ancActivationThresholdDba = 60,
                ancDeactivationThresholdDba = 50,
                ancLevel = 6,
                transparencyLevel = 4,
                quietMode = QuietEnvironmentMode.TRANSPARENCY,
            ),
        ),
        profile("custom", "Custom", EngineConfig()),
    )

    fun encode(profiles: List<AncProfile>): String = json.encodeToString(profiles)

    fun decode(text: String): List<AncProfile> {
        val decoded = json.decodeFromString<List<AncProfile>>(text)
        decoded.forEach { profile ->
            profile.config.validationError()?.let { error ->
                throw IllegalArgumentException("${profile.name}: $error")
            }
        }
        return decoded
    }

    private fun profile(id: String, name: String, config: EngineConfig) =
        AncProfile(id = id, name = name, builtin = true, config = config)
}

class ProfileRepository(
    private val loadText: () -> String?,
    private val saveText: (String) -> Unit,
) {
    @Volatile
    private var cached: List<AncProfile> = read()

    fun all(): List<AncProfile> = cached

    fun find(id: String): AncProfile? = cached.firstOrNull { it.id == id }

    fun save(profile: AncProfile) {
        val error = profile.config.validationError()
        if (error != null) throw IllegalArgumentException(error)
        val builtin = ProfileCodec.builtins().any { it.id == profile.id }
        val next = cached.filterNot { it.id == profile.id } + profile.copy(builtin = builtin)
        cached = next.sortedBy { order(it.id) }
        saveText(ProfileCodec.encode(cached))
    }

    fun replaceAll(profiles: List<AncProfile>) {
        profiles.forEach { profile ->
            profile.config.validationError()?.let { throw IllegalArgumentException("${profile.name}: $it") }
        }
        cached = profiles
        saveText(ProfileCodec.encode(cached))
    }

    fun exportJson(): String = ProfileCodec.encode(cached)

    fun importJson(text: String) {
        replaceAll(ProfileCodec.decode(text))
    }

    private fun read(): List<AncProfile> {
        val stored = loadText()
        if (stored.isNullOrBlank()) {
            val builtin = ProfileCodec.builtins()
            saveText(ProfileCodec.encode(builtin))
            return builtin
        }
        return try {
            ProfileCodec.decode(stored)
        } catch (_: Exception) {
            ProfileCodec.builtins()
        }
    }

    private fun order(id: String): Int {
        val builtin = ProfileCodec.builtins().indexOfFirst { it.id == id }
        return if (builtin >= 0) builtin else 1_000
    }
}
