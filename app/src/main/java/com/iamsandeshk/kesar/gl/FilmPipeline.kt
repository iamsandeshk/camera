package com.iamsandeshk.kesar.gl

import android.opengl.GLES30.*
import com.iamsandeshk.kesar.data.Effects
import com.iamsandeshk.kesar.data.FilterCatalog
import com.iamsandeshk.kesar.data.FilterRecipe
import com.iamsandeshk.kesar.data.Look
import java.nio.Buffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Tex(val id: Int, val w: Int, val h: Int, val target: Int = GL_TEXTURE_2D, val kind: Int = 0)

class Program(vertex: String, fragment: String) {
    private val id = glCreateProgram()
    private val locations = HashMap<String, Int>()

    init {
        for ((type, source) in listOf(GL_VERTEX_SHADER to vertex, GL_FRAGMENT_SHADER to fragment)) {
            val s = glCreateShader(type)
            glShaderSource(s, source); glCompileShader(s)
            val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == GL_TRUE) { "Shader did not compile: ${glGetShaderInfoLog(s)}" }
            glAttachShader(id, s); glDeleteShader(s)
        }
        glLinkProgram(id)
        val ok = IntArray(1); glGetProgramiv(id, GL_LINK_STATUS, ok, 0)
        check(ok[0] == GL_TRUE) { "Shader did not link: ${glGetProgramInfoLog(id)}" }
    }

    private fun at(n: String) = locations.getOrPut(n) { glGetUniformLocation(id, n) }
    fun use() = glUseProgram(id)
    fun f(n: String, v: Float) = glUniform1f(at(n), v)
    fun f(n: String, a: Float, b: Float) = glUniform2f(at(n), a, b)
    fun f(n: String, v: List<Float>) = if (v.size == 2) glUniform2f(at(n), v[0], v[1]) else glUniform3f(at(n), v[0], v[1], v[2])
    fun m3(n: String, v: FloatArray) = glUniformMatrix3fv(at(n), 1, false, v, 0)
    fun m4(n: String, v: FloatArray) = glUniformMatrix4fv(at(n), 1, false, v, 0)
    fun tex(n: String, unit: Int, t: Tex) { glActiveTexture(GL_TEXTURE0 + unit); glBindTexture(t.target, t.id); glUniform1i(at(n), unit) }
    fun draw() = glDrawArrays(GL_TRIANGLES, 0, 3)
}

/**
 * The single filter engine. The viewfinder, thumbnails, editor and full-size save all go through
 * [glow] and [film]; only the size of the target differs.
 */
class FilmPipeline(private val catalog: FilterCatalog) {
    private val vertex = catalog.text("shaders/quad.vert")
    private fun load(name: String, define: String = "") =
        Program(vertex, catalog.text("shaders/$name.frag").replaceFirst("#version 300 es", "#version 300 es\n$define"))

    private val copy = load("copy"); private val bright = load("bright"); private val gauss = load("gauss")
    private val film = load("film"); private val film16 = load("film", "#define OUT16")
    private val fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
    private val vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
    private val luts = object : LinkedHashMap<String, Pair<Tex, Tex>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Tex, Tex>>): Boolean =
            (size > 16).also { if (it) { delete(e.value.first); delete(e.value.second) } }
    }
    private val sizes = HashMap<String, Int>()

    /** Half-float render targets where the GPU has them, so glow never bands. */
    val halfFloat: Boolean = glGetString(GL_EXTENSIONS).orEmpty().let { "GL_EXT_color_buffer_half_float" in it || "GL_EXT_color_buffer_float" in it }
    val maxTexture = IntArray(1).also { glGetIntegerv(GL_MAX_TEXTURE_SIZE, it, 0) }[0]

    init { glBindVertexArray(vao); glPixelStorei(GL_UNPACK_ALIGNMENT, 1); glPixelStorei(GL_PACK_ALIGNMENT, 1) }

    fun texture(w: Int, h: Int, internal: Int, format: Int, type: Int, data: Buffer? = null, mip: Boolean = false): Tex {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, id)
        glTexImage2D(GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, data)
        sampling(GL_TEXTURE_2D, mip)
        return Tex(id, w, h)
    }

    fun sampling(target: Int, mip: Boolean) {
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, if (mip) GL_LINEAR_MIPMAP_LINEAR else GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        if (target == GL_TEXTURE_3D) glTexParameteri(target, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE)
    }

    /** Small targets are needed again in the next frame, so they are kept instead of being made anew each time. */
    private val spare = ArrayList<Tex>()

    fun target(w: Int, h: Int, high: Boolean = halfFloat, mip: Boolean = false): Tex {
        val kind = 1 + (if (high) 1 else 0) + (if (mip) 2 else 0)
        val i = spare.indexOfLast { it.w == w && it.h == h && it.kind == kind }; if (i >= 0) return spare.removeAt(i)
        val t = if (high) texture(w, h, GL_RGBA16F, GL_RGBA, GL_HALF_FLOAT, mip = mip) else texture(w, h, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, mip = mip)
        return Tex(t.id, w, h, kind = kind)
    }

    fun delete(vararg t: Tex) = t.forEach {
        if (it.kind != 0 && it.w * it.h <= 500_000) { spare += it; if (spare.size > 24) glDeleteTextures(1, intArrayOf(spare.removeAt(0).id), 0) }
        else glDeleteTextures(1, intArrayOf(it.id), 0)
    }

    fun into(t: Tex) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t.id, 0)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "Render target not supported" }
        glViewport(0, 0, t.w, t.h)
    }

    /** Smaller or equal copy of a texture that has mipmaps. */
    fun resize(src: Tex, w: Int, h: Int): Tex = target(w, h).also {
        into(it); copy.use(); copy.tex("uSrc", 0, src); copy.f("uLod", max(0f, log2(min(src.w / w.toFloat(), src.h / h.toFloat())))); copy.draw()
    }

    class Glow(val soft: Tex, val halo: Tex, val bloom: Tex)

    private fun blur(src: Tex, sigma: Float): Tex {
        val a = target(src.w, src.h); val b = target(src.w, src.h)
        gauss.use(); gauss.f("uSigma", sigma)
        into(a); gauss.tex("uSrc", 0, src); gauss.f("uStep", 1f / src.w, 0f); gauss.draw()
        into(b); gauss.tex("uSrc", 0, a); gauss.f("uStep", 0f, 1f / src.h); gauss.draw()
        delete(a); return b
    }

    /** Glow is soft by nature, so it is always made from the same small copy whatever the photo's size. src needs mipmaps. */
    fun glow(src: Tex, e: Effects): Glow {
        if (e.diffusion == 0f && e.halation == 0f && e.bloom == 0f) return Glow(none, none, none)          // nothing to glow
        val k = PROXY.toFloat() / min(src.w, src.h)
        val w = (src.w * k).roundToInt(); val h = (src.h * k).roundToInt()
        val small = target(w, h); into(small); copy.use(); copy.tex("uSrc", 0, src); copy.f("uLod", max(0f, log2(1 / k))); copy.draw()
        val soft = blur(small, 0.009f * PROXY)
        val lights = target(w / 2, h / 2); into(lights); bright.use(); bright.tex("uSrc", 0, small); bright.f("uThreshold", e.bloomThreshold); bright.draw()
        val halo = blur(lights, 0.016f * PROXY / 2)
        val quarter = target(w / 4, h / 4); into(quarter); copy.use(); copy.tex("uSrc", 0, halo); copy.f("uLod", 0f); copy.draw()
        val bloom = blur(quarter, 0.06f * PROXY / 4)
        delete(small, lights, quarter)
        return Glow(soft, halo, bloom)
    }

    private val none by lazy { target(4, 4, false).also { into(it); glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT) } }

    fun delete(g: Glow) { if (g.soft !== none) delete(g.soft, g.halo, g.bloom) }

    private fun lut(r: FilterRecipe): Pair<Tex, Tex> = luts.getOrPut(r.id) {
        val l = catalog.lut(r); sizes[r.id] = l.size
        val curve = texture(256, 1, GL_RGB16F, GL_RGB, GL_HALF_FLOAT, l.curve)
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_3D, id)
        glTexImage3D(GL_TEXTURE_3D, 0, GL_RGB16F, l.size, l.size, l.size, 0, GL_RGB, GL_HALF_FLOAT, l.cube)
        sampling(GL_TEXTURE_3D, false)
        Tex(id, l.size, l.size, GL_TEXTURE_3D) to curve
    }

    /** Pixels a tile must see beyond its own edge. */
    fun margin(e: Effects, look: Look, short: Int): Int =
        ceil(short * (e.blur * look.blur / 100f + e.scanJitter * 2 + abs(e.chroma) * 1.8f)).toInt() + 3

    /**
     * Draws the look into the bound target. The target covers [ow]x[oh] pixels at (ox, oy) of a
     * [fw]x[fh] picture; [tile] holds the source pixels starting at (tx, ty).
     */
    fun film(r: FilterRecipe, look: Look, g: Glow, tile: Tex, tx: Int, ty: Int, fw: Int, fh: Int, ox: Int, oy: Int, sixteen: Boolean) {
        val e = r.effects; val (cube, curve) = lut(r); val p = if (sixteen) film16 else film
        p.use()
        p.tex("uTile", 0, tile); p.tex("uSoft", 1, g.soft); p.tex("uHalo", 2, g.halo); p.tex("uBloom", 3, g.bloom); p.tex("uLut", 4, cube); p.tex("uCurve", 5, curve)
        p.f("uTileOrigin", tx.toFloat(), ty.toFloat()); p.f("uTileSize", tile.w.toFloat(), tile.h.toFloat())
        p.f("uFull", fw.toFloat(), fh.toFloat()); p.f("uOutOrigin", ox.toFloat(), oy.toFloat()); p.f("uLutSize", sizes.getValue(r.id).toFloat())
        val grain = look.grain / 50f; val glow = look.glow / 50f; val blur = look.blur / 50f
        p.f("uStrength", look.strength / 100f)
        p.f("uGrain", e.grain * grain); p.f("uGrainSize", e.grainSize); p.f("uGrainColor", e.grainColor)
        p.f("uHalation", e.halation * glow); p.f("uHalationColor", e.halationColor); p.f("uBloomAmt", e.bloom * glow); p.f("uDiffusion", min(1f, e.diffusion * glow))
        p.f("uVignette", e.vignette); p.f("uVignetteStart", e.vignetteStart)
        p.f("uLeak", e.leak); p.f("uLeakKind", e.leakKind.toFloat()); p.f("uLeakColor", e.leakColor); p.f("uLeakPos", e.leakPos)
        p.f("uScan", e.scan); p.f("uScanCount", e.scanCount); p.f("uScanJitter", e.scanJitter)
        p.f("uChroma", e.chroma); p.f("uBlurLen", e.blur * blur); p.f("uBlurAngle", e.blurAngle); p.f("uBlurMask", e.blurMask.toFloat())
        p.f("uDither", if (sixteen) 0f else 1f / 255)
        p.draw()
        glActiveTexture(GL_TEXTURE0)
    }

    companion object { const val PROXY = 512 }
}
