package com.iamsandeshk.kesar.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.util.Size
import android.view.Surface
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** One photo in the sensor's full-resolution mode, which CameraX does not offer. */
@RequiresApi(31)
class FullSensor(private val context: Context, private val handler: Handler) {
    @SuppressLint("MissingPermission")
    suspend fun capture(unit: CameraUnit, preview: Surface, turn: Int, settings: Map<CaptureRequest.Key<*>, Any>, file: File, exposed: () -> Unit): FrameFacts {
        val size: Size = checkNotNull(unit.fullSensor)
        val manager = context.getSystemService(CameraManager::class.java)
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 1)
        var device: CameraDevice? = null
        try {
            device = open(manager, unit.id)
            val session = session(device, preview, reader.surface)
            val facts = java.util.concurrent.atomic.AtomicReference<TotalCaptureResult>()
            val live = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(preview); set(CaptureRequest.CONTROL_AF_MODE, bestFocus(unit)); put(settings)
            }.build()
            session.setRepeatingRequest(live, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) = facts.set(r)
            }, handler)
            withTimeoutOrNull(2500) { while (!settled(facts.get())) delay(30) }

            val bytes = CompletableDeferred<Unit>()
            reader.setOnImageAvailableListener({ r ->
                try {
                    r.acquireNextImage().use { i -> file.outputStream().channel.use { c -> val b = i.planes[0].buffer; while (b.hasRemaining()) c.write(b) } }
                    bytes.complete(Unit)
                } catch (e: Exception) { bytes.completeExceptionally(e) }
            }, handler)
            val still = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                set(CaptureRequest.CONTROL_AF_MODE, bestFocus(unit))
                set(CaptureRequest.JPEG_QUALITY, 100)
                set(CaptureRequest.JPEG_ORIENTATION, (unit.sensorTurn + (if (unit.front) -turn else turn) + 360) % 360)
                put(settings)
            }.build()
            val done = CompletableDeferred<TotalCaptureResult>()
            session.capture(still, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(s: CameraCaptureSession, q: CaptureRequest, t: Long, n: Long) = exposed()
                override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) { done.complete(r) }
                override fun onCaptureFailed(s: CameraCaptureSession, q: CaptureRequest, f: CaptureFailure) { done.completeExceptionally(IllegalStateException("full-sensor photo failed")) }
            }, handler)
            val r = withTimeout(20_000) { done.await().also { bytes.await() } }
            return FrameFacts.of(r)
        } finally {
            device?.close(); reader.close()
        }
    }

    private fun settled(r: TotalCaptureResult?): Boolean {
        r ?: return false
        val ae = r[CaptureResult.CONTROL_AE_STATE]; val af = r[CaptureResult.CONTROL_AF_STATE]
        val lit = ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
        return lit && (af == null || af != CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN && af != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN)
    }

    private fun bestFocus(u: CameraUnit) = if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in (u.chars[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES] ?: IntArray(0))) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE else CaptureRequest.CONTROL_AF_MODE_OFF

    @Suppress("UNCHECKED_CAST")
    private fun CaptureRequest.Builder.put(s: Map<CaptureRequest.Key<*>, Any>) = s.forEach { (k, v) -> set(k as CaptureRequest.Key<Any>, v) }

    @SuppressLint("MissingPermission")
    private suspend fun open(m: CameraManager, id: String): CameraDevice {
        // CameraX lets go of the camera a moment after unbinding, so a busy camera is retried briefly.
        repeat(20) {
            val d = CompletableDeferred<CameraDevice?>()
            val started = runCatching {
                m.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(c: CameraDevice) { if (!d.complete(c)) c.close() }
                    override fun onDisconnected(c: CameraDevice) { c.close(); d.complete(null) }
                    override fun onError(c: CameraDevice, e: Int) { c.close(); d.complete(null) }
                }, handler)
            }.isSuccess
            if (started) withTimeoutOrNull(4000) { d.await() }?.let { return it }
            d.complete(null); delay(100)
        }
        error("camera is busy")
    }

    private suspend fun session(c: CameraDevice, preview: Surface, still: Surface): CameraCaptureSession {
        val d = CompletableDeferred<CameraCaptureSession>()
        val out = listOf(OutputConfiguration(preview), OutputConfiguration(still).apply { addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION) })
        c.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, out, { handler.post(it) }, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) { d.complete(s) }
            override fun onConfigureFailed(s: CameraCaptureSession) { d.completeExceptionally(IllegalStateException("full-sensor mode refused")) }
        }))
        return withTimeout(6000) { d.await() }
    }
}
