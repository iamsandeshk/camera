package com.iamsandeshk.kesar.gl

import android.opengl.EGL14
import android.opengl.EGL15
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.view.Surface

/** A small OpenGL ES 3 context that can draw off screen or to a Surface. Use from one thread. */
class Egl(patient: Boolean = false) {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private val context: EGLContext
    private val idle: EGLSurface

    init {
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "OpenGL could not start" }
        val out = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        val want = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL15.EGL_OPENGL_ES3_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, want, 0, out, 0, 1, n, 0) && n[0] > 0) { "OpenGL ES 3 is not available" }
        config = out[0]!!
        // Photos developed in the background let the viewfinder and the controls go first.
        val order = if (patient && "EGL_IMG_context_priority" in EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty()) intArrayOf(0x3100, 0x3103) else IntArray(0)
        fun make(extra: IntArray) = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3) + extra + EGL14.EGL_NONE, 0)
        context = make(order).takeIf { it != null && it != EGL14.EGL_NO_CONTEXT } ?: make(IntArray(0))
        check(context != EGL14.EGL_NO_CONTEXT) { "OpenGL ES 3 context failed" }
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        offscreen()
    }

    fun offscreen() = check(EGL14.eglMakeCurrent(display, idle, idle, context)) { "OpenGL context lost" }
    fun window(s: Surface): EGLSurface = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)
    fun use(s: EGLSurface) = EGL14.eglMakeCurrent(display, s, s, context)
    /** Frames are paced by the camera; waiting for the screen as well would only add delay. */
    fun free(s: EGLSurface) { use(s); EGL14.eglSwapInterval(display, 0); offscreen() }
    fun swap(s: EGLSurface) = EGL14.eglSwapBuffers(display, s)
    fun destroy(s: EGLSurface) { offscreen(); EGL14.eglDestroySurface(display, s) }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, idle)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}
