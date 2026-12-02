/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 *
 * Stores estimated levels only. Raw microphone samples are never written.
 */
package dev.bayoubrains.adaptiveanc.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class NoiseHistorySample(
    val id: Long = 0,
    val epochMs: Long,
    val estimatedDba: Double,
    val calibrated: Boolean,
    val clipped: Boolean,
    val modeLabel: String,
)

interface NoiseHistoryRepository {
    fun recent(limit: Int = 500): Flow<List<NoiseHistorySample>>
    suspend fun record(sample: NoiseHistorySample)
    suspend fun clear()
}

class RoomNoiseHistoryRepository(
    context: Context,
) : NoiseHistoryRepository {
    private val dao = NoiseDatabase.get(context).dao()

    override fun recent(limit: Int): Flow<List<NoiseHistorySample>> =
        dao.recent(limit).map { rows -> rows.map { it.toModel() } }

    override suspend fun record(sample: NoiseHistorySample) {
        dao.insert(sample.toEntity())
        dao.prune(sample.epochMs - RETENTION_MS)
    }

    override suspend fun clear() {
        dao.clear()
    }

    private companion object {
        const val RETENTION_MS = 14L * 24L * 60L * 60L * 1000L
    }
}

@Entity(tableName = "noise_samples")
data class NoiseSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val epochMs: Long,
    val estimatedDba: Double,
    val calibrated: Boolean,
    val clipped: Boolean,
    val modeLabel: String,
)

private fun NoiseSampleEntity.toModel() = NoiseHistorySample(id, epochMs, estimatedDba, calibrated, clipped, modeLabel)

private fun NoiseHistorySample.toEntity() = NoiseSampleEntity(0, epochMs, estimatedDba, calibrated, clipped, modeLabel)

@Dao
interface NoiseSampleDao {
    @Query("SELECT * FROM noise_samples ORDER BY epochMs DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<NoiseSampleEntity>>

    @Insert
    suspend fun insert(sample: NoiseSampleEntity)

    @Query("DELETE FROM noise_samples WHERE epochMs < :before")
    suspend fun prune(before: Long)

    @Query("DELETE FROM noise_samples")
    suspend fun clear()
}

@Database(entities = [NoiseSampleEntity::class], version = 1, exportSchema = false)
abstract class NoiseDatabase : RoomDatabase() {
    abstract fun dao(): NoiseSampleDao

    companion object {
        @Volatile
        private var instance: NoiseDatabase? = null

        fun get(context: Context): NoiseDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NoiseDatabase::class.java,
                    "adaptive-anc-history.db",
                ).build().also { instance = it }
            }
    }
}
