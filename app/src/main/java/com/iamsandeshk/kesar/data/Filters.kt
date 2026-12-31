package com.iamsandeshk.kesar.data

import android.content.res.AssetManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

@Serializable
data class Effects(
    val grain: Float = 0f, val grainSize: Float = 1f, val grainColor: Float = 0f,
    val halation: Float = 0f, val halationColor: List<Float> = listOf(1f, 0.35f, 0.12f),
    val bloom: Float = 0f, val bloomThreshold: Float = 0.62f, val diffusion: Float = 0f,
    val vignette: Float = 0f, val vignetteStart: Float = 0.35f,
    val leak: Float = 0f, val leakKind: Int = 0, val leakColor: List<Float> = listOf(1f, 0.5f, 0.2f), val leakPos: List<Float> = listOf(1f, 0.3f),
    val scan: Float = 0f, val scanCount: Float = 260f, val scanJitter: Float = 0f,
    val chroma: Float = 0f, val blur: Float = 0f, val blurAngle: Float = 0f, val blurMask: Int = 0,
)

/** One JSON recipe. The "grade" part of the file documents how its LUT was made and is not needed here. */
@Serializable
data class FilterRecipe(val id: String, val name: String, val family: String, val lut: String, val effects: Effects)

/** Slider positions, 0..100. Grain, glow and blur at 50 mean "as the recipe says". */
@Serializable
data class Look(val filter: String, val strength: Int = 100, val grain: Int = 50, val glow: Int = 50, val blur: Int = 50) {
    /** At strength 0 every pixel stays as the camera made it. */
    val natural get() = strength == 0
}

class Lut(val size: Int, val curve: ShortBuffer, val cube: ShortBuffer)

class FilterCatalog(private val assets: AssetManager) {
    private val json = Json { ignoreUnknownKeys = true }
    val all: List<FilterRecipe>
    val families: List<String>
    private val byId: Map<String, FilterRecipe>

    init {
        val ids = json.decodeFromString<List<String>>(text("filters/index.json"))
        all = ids.map { json.decodeFromString<FilterRecipe>(text("filters/$it.json")) }
        families = all.map { it.family }.distinct()
        byId = all.associateBy { it.id }
    }

    fun text(path: String) = assets.open(path).bufferedReader().use { it.readText() }
    operator fun get(id: String): FilterRecipe = byId[id] ?: all.first()
    fun name(l: Look) = if (l.natural) "Natural" else this[l.filter].name
    fun index(id: String) = all.indexOfFirst { it.id == id }.coerceAtLeast(0)

    /** Values are 16-bit fractions; they are returned as half floats ready for the GPU. */
    fun lut(r: FilterRecipe): Lut {
        val b = ByteBuffer.wrap(assets.open(r.lut).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        require(b.int == 0x54554C4B) { "bad LUT ${r.lut}" }     // "KLUT"
        val n = b.short.toInt()
        fun take(count: Int) = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
            repeat(count) { put(HalfTable.of[b.short.toInt() and 0xFFFF]) }; flip()
        }
        return Lut(n, take(768), take(n * n * n * 3))
    }
}

/** 16-bit fraction -> half float bits. */
@android.annotation.SuppressLint("HalfFloat")      // raw bits, passed straight to the GPU
object HalfTable { val of = ShortArray(65536) { android.util.Half.toHalf(it / 65535f) } }
