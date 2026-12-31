package com.iamsandeshk.kesar.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.iamsandeshk.kesar.data.FilterCatalog
import com.iamsandeshk.kesar.data.Look
import com.iamsandeshk.kesar.imaging.Ratio
import com.iamsandeshk.kesar.imaging.centreCrop
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/** What the viewfinder should show right now. */
data class ViewState(
    val look: Look,
    val ratio: Ratio = Ratio.FOUR_THREE,
    val original: Boolean = false,
    /** Clockwise turn that makes the scene upright for how the phone is held. */
    val turn: Int = 0,
    val frozen: Boolean = false,
)

/**
 * Live viewfinder. Camera frames are turned upright and cropped by the same rule as the photo, run
 * through the same film passes, then drawn to the screen.
 */
class Viewfinder(private val catalog: FilterCatalog, private val onError: (String) -> Unit) {
    private val thread = HandlerThread("viewfinder").apply { start() }
    val handler = Handler(thread.looper)
    private lateinit var egl: Egl
    private lateinit var pipe: FilmPipeline
    private lateinit var camera: Program
    private lateinit var show: Program
    private var window: EGLSurface? = null
    private var winW = 0; private var winH = 0
    private var input: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var oes: Tex? = null
    private var bufW = 0; private var bufH = 0
    private var scene: Tex? = null
    private var looked: Tex? = null
    private var hasFrame = false
    private var warm = false
    private var frames = 0
    private val matrix = FloatArray(16)
    @Volatile var state = ViewState(Look(catalog.all.first().id))
        set(v) { field = v; redraw() }
    @Volatile var onHistogram: ((FloatArray) -> Unit)? = null
    private val wanted = ArrayDeque<String>()
    private var thumb: ((String, Bitmap) -> Unit)? = null
    @Volatile var firstFrame: (() -> Unit)? = null

    init {
        post {
            egl = Egl(); pipe = FilmPipeline(catalog)
            val v = catalog.text("shaders/quad.vert")
            camera = Program(v, catalog.text("shaders/camera.frag")); show = Program(v, catalog.text("shaders/show.frag"))
        }
    }

    private fun post(body: () -> Unit) = handler.post { try { body() } catch (e: Exception) { onError(e.message ?: "Viewfinder stopped") } }

    /** Gives the camera a surface of the size it asked for. */
    fun openInput(w: Int, h: Int, ready: (Surface) -> Unit) = post {
        closeInputNow()
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id); pipe.sampling(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, false)
        oes = Tex(id, w, h, GLES11Ext.GL_TEXTURE_EXTERNAL_OES); bufW = w; bufH = h
        val st = SurfaceTexture(id).apply { setDefaultBufferSize(w, h) }
        st.setOnFrameAvailableListener({ if (it === input) try { frame() } catch (e: Exception) { onError(e.message ?: "Viewfinder stopped") } }, handler)
        input = st
        ready(Surface(st).also { inputSurface = it })
    }

    fun closeInput(s: Surface) = post { if (s === inputSurface) closeInputNow() else s.release() }

    private fun closeInputNow() {
        inputSurface?.release(); inputSurface = null
        input?.release(); input = null
        oes?.let { pipe.delete(it) }; oes = null
    }

    fun openWindow(s: Surface, w: Int, h: Int) = post { closeWindowNow(); window = egl.window(s).also { egl.free(it) }; winW = w; winH = h; draw() }
    fun closeWindow(done: () -> Unit) { if (!handler.post { closeWindowNow(); done() }) done() }
    private fun closeWindowNow() { window?.let { egl.destroy(it) }; window = null }

    /** Renders small live pictures of these filters, a few per frame. */
    fun thumbnails(ids: List<String>, each: ((String, Bitmap) -> Unit)?) = post { wanted.clear(); wanted.addAll(ids); thumb = each }

    private var queued = false
    private fun redraw() {
        if (queued) return
        queued = true
        handler.post { queued = false; try { if (hasFrame) { develop(); draw() } } catch (e: Exception) { onError(e.message ?: "Viewfinder stopped") } }
    }

    private fun frame() {
        val st = input ?: return
        st.updateTexImage(); st.getTransformMatrix(matrix)
        if (state.frozen && hasFrame) return
        val t0 = System.nanoTime()
        if (t0 < restUntil) return
        // Never more than one unfinished frame on the GPU: the controls need it too.
        if (behind()) { late++; return }
        takeScene()
        develop(); draw(); frames++
        work = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0); glFlush()
        pace(System.nanoTime() - t0)
        if (!hasFrame) { hasFrame = true; firstFrame?.invoke() }
        if (frames % 8 == 0) histogram() else if (frames % 8 == 4 && bars != 0) bars()?.let { onHistogram?.invoke(it) }
        repeat(2) { nextThumb() }
    }

    private var work = 0L
    private var late = 0
    private fun behind(): Boolean {
        if (work == 0L) return false
        if (glClientWaitSync(work, 0, 0) == GL_TIMEOUT_EXPIRED) return true
        glDeleteSync(work); work = 0; return false
    }

    private var restUntil = 0L
    private var cost = 0f
    private var short = 1080f

    /** On a slow GPU the viewfinder gets fewer pixels and leaves time for the controls. Photos are not affected. */
    private fun pace(ns: Long) {
        val ms = ns / 1e6f; cost = if (cost == 0f) ms else cost * .85f + ms * .15f
        if (ms > 30) restUntil = System.nanoTime() + ns / 2
        if (frames % 12 == 11) {
            // Slow by either measure: long calls, or the GPU missing camera frames.
            if ((cost > 36 || late > 8) && short > 400) { short = maxOf(400f, short * .72f); cost = 0f }
            late = 0
        }
    }

    /** Camera buffer -> upright cropped scene, at most 1080 pixels on the short side. */
    private fun takeScene() {
        val s = state; val pw = min(bufW, bufH); val ph = maxOf(bufW, bufH)
        val c = centreCrop(pw, ph, s.ratio)
        val k = min(1f, short / c.w); val cw = (c.w * k).roundToInt(); val ch = (c.h * k).roundToInt()
        val side = s.turn % 180 != 0; val w = if (side) ch else cw; val h = if (side) cw else ch
        if (scene?.w != w || scene?.h != h) {
            scene?.let { pipe.delete(it) }; looked?.let { pipe.delete(it) }
            scene = pipe.target(w, h, mip = true); looked = pipe.target(w, h, false)
        }
        val t = scene!!
        pipe.into(t); camera.use(); camera.tex("uSrc", 0, oes!!); camera.m4("uTexMatrix", matrix)
        // scene position -> portrait position inside the crop -> portrait position in the whole frame
        val cropM = floatArrayOf(c.w / pw.toFloat(), 0f, 0f, 0f, c.h / ph.toFloat(), 0f, c.x / pw.toFloat(), c.y / ph.toFloat(), 1f)
        camera.m3("uMap", mul(cropM, turnMap(s.turn))); camera.draw()
        glBindTexture(GL_TEXTURE_2D, t.id); glGenerateMipmap(GL_TEXTURE_2D)
    }

    /** Natural needs no film at all: the scene itself is shown. */
    private val plain get() = state.original || state.look.natural
    private val seen get() = if (plain) scene else looked

    private fun develop() {
        val sc = scene ?: return; val out = looked ?: return
        // One hidden rendering early on, so that the first filter appears without a pause.
        if (plain && (warm || frames < 5)) return
        warm = true
        val look = state.look
        val r = catalog[look.filter]; val g = pipe.glow(sc, r.effects)
        pipe.into(out); pipe.film(r, look, g, sc, 0, 0, sc.w, sc.h, 0, 0, false); pipe.delete(g)
    }

    private fun draw() {
        val win = window ?: return; val out = seen ?: return
        egl.use(win); glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, winW, winH); glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT)
        val side = state.turn % 180 != 0; val a = if (side) out.h / out.w.toFloat() else out.w / out.h.toFloat()
        val w = min(winW, (winH * a).roundToInt()); val h = min(winH, (winW / a).roundToInt())
        glViewport((winW - w) / 2, (winH - h) / 2, w, h)
        show.use(); show.tex("uSrc", 0, out); show.m3("uMap", turnMap(360 - state.turn)); show.draw()
        egl.swap(win); egl.offscreen()
    }

    private fun readSmall(t: Tex, w: Int, h: Int): ByteBuffer {
        val b = ByteBuffer.allocateDirect(w * h * 4); pipe.into(t); glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, b); return b
    }

    /** Measured now, read a few frames later, so that nothing has to wait for the GPU. */
    private var bars = 0
    private fun histogram() {
        if (bars == 0) { bars = IntArray(1).also { glGenBuffers(1, it, 0) }[0]; glBindBuffer(GL_PIXEL_PACK_BUFFER, bars); glBufferData(GL_PIXEL_PACK_BUFFER, 48 * 64 * 4, null, GL_STREAM_READ); glBindBuffer(GL_PIXEL_PACK_BUFFER, 0) }
        val o = seen!!; val t = pipe.target(48, 64, false); pipe.into(t)
        show.use(); show.tex("uSrc", 0, o); show.m3("uMap", turnMap(0)); show.draw()
        glBindBuffer(GL_PIXEL_PACK_BUFFER, bars); glReadPixels(0, 0, 48, 64, GL_RGBA, GL_UNSIGNED_BYTE, 0); glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
        pipe.delete(t)
    }

    private fun bars(): FloatArray? {
        glBindBuffer(GL_PIXEL_PACK_BUFFER, bars)
        val m = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, 48 * 64 * 4, GL_MAP_READ_BIT) as? ByteBuffer
        val r = m?.let { brightnessBars(it, 48 * 64) }
        glUnmapBuffer(GL_PIXEL_PACK_BUFFER); glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
        return r
    }

    private fun nextThumb() {
        val each = thumb ?: return; val id = wanted.removeFirstOrNull() ?: return; wanted.addLast(id)
        val sc = scene ?: return; val r = catalog[id]; val w = 216; val h = (216f * sc.h / sc.w).roundToInt()
        val small = pipe.resize(sc, w, h); val g = pipe.glow(sc, r.effects); val out = pipe.target(w, h, false)
        pipe.into(out); pipe.film(r, Look(id), g, small, 0, 0, w, h, 0, 0, false)
        val b = readSmall(out, w, h); pipe.delete(g); pipe.delete(small, out)
        each(id, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) })
    }

    /** The scene without any filter, for tests and the shutter animation. */
    fun snapshot(filtered: Boolean, done: (Bitmap?) -> Unit) = post {
        val t = if (filtered) seen else scene
        if (t == null) { done(null); return@post }
        val out = pipe.target(t.w, t.h, false); pipe.into(out); show.use(); show.tex("uSrc", 0, t); show.m3("uMap", FLIP); show.draw()
        val b = readSmall(out, t.w, t.h); pipe.delete(out)
        done(Bitmap.createBitmap(t.w, t.h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) })
    }

    fun release() {
        handler.post { runCatching { closeWindowNow(); closeInputNow(); egl.release() } }
        thread.quitSafely()
    }

    private companion object {
        /** Position in the turned picture -> position in the unturned one (column-major, top-left origin). */
        fun turnMap(turn: Int): FloatArray = when (((turn % 360) + 360) % 360) {
            90 -> floatArrayOf(0f, -1f, 0f, 1f, 0f, 0f, 0f, 1f, 1f)        // x' = y,     y' = 1 - x
            180 -> floatArrayOf(-1f, 0f, 0f, 0f, -1f, 0f, 1f, 1f, 1f)
            270 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 1f, 0f, 1f)       // x' = 1 - y, y' = x
            else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        }
        val FLIP = floatArrayOf(1f, 0f, 0f, 0f, -1f, 0f, 0f, 1f, 1f)

        fun mul(a: FloatArray, b: FloatArray) = FloatArray(9) { i -> val c = i / 3; val r = i % 3; a[r] * b[c * 3] + a[r + 3] * b[c * 3 + 1] + a[r + 6] * b[c * 3 + 2] }
    }
}

/** 32 bars from black to white; square root keeps small amounts visible. */
internal fun brightnessBars(rgba: ByteBuffer, count: Int): FloatArray {
    val n = FloatArray(32)
    for (i in 0 until count) { val l = (rgba.get(i * 4).toInt() and 255) * 54 + (rgba.get(i * 4 + 1).toInt() and 255) * 183 + (rgba.get(i * 4 + 2).toInt() and 255) * 19; n[l shr 11]++ }
    val m = n.max(); for (i in n.indices) n[i] = kotlin.math.sqrt(n[i] / m)
    return n
}
