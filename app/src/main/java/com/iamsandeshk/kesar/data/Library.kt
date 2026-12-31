package com.iamsandeshk.kesar.data

import android.content.Context
import android.net.Uri
import com.iamsandeshk.kesar.imaging.Ratio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

enum class Kind { SINGLE, FULL_SENSOR, BURST }
enum class Stage { WAITING, WORKING, READY, FAILED }

/** An untouched frame of a burst: a raw YUV file or a quality-100 JPEG. zoom is relative to the picture. */
@Serializable
data class Frame(val file: String, val w: Int, val h: Int, val zoom: Float = 1f)

/** A finished file in the phone's gallery. */
@Serializable
data class Export(val uri: String, val name: String, val mime: String, val w: Int, val h: Int, val bits: Int, val bytes: Long, val look: Look, val ratio: Ratio)

@Serializable
data class Photo(
    val id: String,
    val taken: Long,
    val kind: Kind,
    val ratio: Ratio,
    val look: Look,
    /** EXIF orientation of the stored frames. */
    val exif: Int = 1,
    val frames: List<Frame> = emptyList(),
    val iso: Int? = null, val exposureNs: Long? = null, val focalMm: Float? = null, val aperture: Float? = null,
    val zoom: Float = 1f,
    val dng: Boolean = false,
    val stage: Stage = Stage.WAITING,
    val error: String? = null,
    val note: String? = null,
    /** Full upright size of the untouched original, before the 1:1 or 3:4 crop. */
    val sourceW: Int = 0, val sourceH: Int = 0,
    val exports: List<Export> = emptyList(),
) {
    val latest get() = exports.lastOrNull()
}

/** The app's own index. Originals stay in private storage and are never modified. */
class Library(private val context: Context) {
    private val root = File(context.filesDir, "originals").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val state = MutableStateFlow(load())
    val photos: StateFlow<List<Photo>> = state

    private fun load(): List<Photo> {
        // A folder without details is a photo that was never completely taken.
        root.listFiles().orEmpty().filter { !File(it, "meta.json").exists() }.forEach { it.deleteRecursively() }
        return stored()
    }

    private fun stored() = root.listFiles().orEmpty().mapNotNull { d ->
        runCatching { json.decodeFromString<Photo>(File(d, "meta.json").readText()) }.getOrNull()
    }.sortedByDescending { it.taken }

    fun dir(id: String) = File(root, id).apply { mkdirs() }
    fun original(id: String) = File(dir(id), "original.jpg")
    fun master(id: String) = File(dir(id), "master.png")
    fun dng(id: String) = File(dir(id), "original.dng")
    // Looking at a photo that was just deleted must not bring its folder back.
    fun thumb(id: String) = File(File(root, id), "thumb.jpg")
    fun view(id: String) = File(File(root, id), "view.jpg")
    operator fun get(id: String) = state.value.firstOrNull { it.id == id }

    @Synchronized fun put(p: Photo): Photo {
        val f = File(dir(p.id), "meta.json"); val t = File(dir(p.id), "meta.tmp")
        t.writeText(json.encodeToString(Photo.serializer(), p)); check(t.renameTo(f)) { "could not store photo details" }
        state.value = (state.value.filter { it.id != p.id } + p).sortedByDescending { it.taken }
        return p
    }

    @Synchronized fun update(id: String, change: (Photo) -> Photo): Photo? = this[id]?.let { put(change(it)) }

    /** Removes the untouched original and every file this app saved from it. */
    @Synchronized fun delete(id: String) {
        this[id]?.exports?.forEach { runCatching { context.contentResolver.delete(Uri.parse(it.uri), null, null) } }
        state.value = state.value.filter { it.id != id }
        File(root, id).deleteRecursively()
    }
}
