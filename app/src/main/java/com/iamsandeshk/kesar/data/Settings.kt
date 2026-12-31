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

/** PHONE: the phone's own still pipeline with its HDR and noise processing. BURST: our merge of plain frames. FULL: every pixel of the sensor. */
enum class Capture { PHONE, BURST, FULL }

@Serializable
data class Settings(
    val png: Boolean = true,
    val exportOriginal: Boolean = false,
    val capture: Capture = Capture.PHONE,
    /** The maker's night mode, where the phone opens it to apps. */
    val night: Boolean = false,
    /** Also keep a RAW file. Some phones process the photo less when RAW is asked for, so this is a choice. */
    val raw: Boolean = false,
    val lensZoom: Boolean = true,
    val grid: Boolean = false,
    val level: Boolean = true,
    val volumeShutter: Boolean = true,
    val haptics: Boolean = true,
    val sounds: Boolean = true,
    val loudness: Int = 70,
    val soundsWhenSilent: Boolean = false,
    val timer: Int = 0,
    val flash: Flash = Flash.OFF,
    val ratio: Ratio = Ratio.FOUR_THREE,
    val look: Look = Look("honey_rose_tea_rose"),
    /** Off means Natural: the photo exactly as the camera made it. */
    val filterOn: Boolean = false,
    val favourites: Set<String> = emptySet(),
    /** Slider positions remembered for each filter. */
    val tweaks: Map<String, Look> = emptyMap(),
) {
    /** What the viewfinder shows and the shutter takes. */
    val shown get() = if (filterOn) look else look.copy(strength = 0)
}

private val Context.store by preferencesDataStore("settings")

class SettingsStore(private val context: Context) {
    private val key = stringPreferencesKey("settings")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private fun read(s: String?) = s?.let { runCatching { json.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings()
    val flow: Flow<Settings> = context.store.data.map { read(it[key]) }
    suspend fun update(change: (Settings) -> Settings) { context.store.edit { it[key] = json.encodeToString(Settings.serializer(), change(read(it[key]))) } }
}
