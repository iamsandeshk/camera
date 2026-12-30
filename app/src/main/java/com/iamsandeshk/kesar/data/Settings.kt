package com.iamsandeshk.kesar.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.iamsandeshk.kesar.imaging.Ratio
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Flash { OFF, AUTO, ON }

@Serializable
data class Settings(
    val png: Boolean = true,
    val exportOriginal: Boolean = false,
    val fullSensor: Boolean = true,
    val burst: Boolean = true,
    val lensZoom: Boolean = true,
    val grid: Boolean = false,
    val level: Boolean = true,
    val volumeShutter: Boolean = true,
    val haptics: Boolean = true,
    val sounds: Boolean = true,
    val timer: Int = 0,
    val flash: Flash = Flash.OFF,
    val ratio: Ratio = Ratio.FOUR_THREE,
    val look: Look = Look("honey_rose_tea_rose"),
    val favourites: Set<String> = emptySet(),
    /** Slider positions remembered for each filter. */
    val tweaks: Map<String, Look> = emptyMap(),
)

private val Context.store by preferencesDataStore("settings")

class SettingsStore(private val context: Context) {
    private val key = stringPreferencesKey("settings")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private fun read(s: String?) = s?.let { runCatching { json.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings()
    val flow: Flow<Settings> = context.store.data.map { read(it[key]) }
    suspend fun update(change: (Settings) -> Settings) { context.store.edit { it[key] = json.encodeToString(Settings.serializer(), change(read(it[key]))) } }
}
