package com.iamsandeshk.kesar.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.os.Build
import android.util.Range
import android.util.Size

/** A real lens. [zoom] is relative to the main lens; [onCamera] is the zoom ratio to ask its camera for. */
data class Lens(val zoom: Float, val camera: String, val onCamera: Float, val physical: String?, val focal: Float)

class CameraUnit(val id: String, val chars: C, val base: Float, val lenses: List<Lens>, val zoom: Range<Float>) {
    private val caps = chars[C.REQUEST_AVAILABLE_CAPABILITIES] ?: IntArray(0)
    val front = chars[C.LENS_FACING] == C.LENS_FACING_FRONT
    val sensorTurn = chars[C.SENSOR_ORIENTATION] ?: 90
    val hasFlash = chars[C.FLASH_INFO_AVAILABLE] == true
    private val manual = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
    val iso: Range<Int>? = if (manual) chars[C.SENSOR_INFO_SENSITIVITY_RANGE] else null
    val shutter: Range<Long>? = if (manual) chars[C.SENSOR_INFO_EXPOSURE_TIME_RANGE]?.let { Range(it.lower, minOf(it.upper, 4_000_000_000L).coerceAtLeast(it.lower)) } else null
    val whiteBalance: List<Int> = (chars[C.CONTROL_AWB_AVAILABLE_MODES] ?: IntArray(0)).toList()
    val kelvin: Range<Int>? = if (Build.VERSION.SDK_INT >= 36 && chars[C.COLOR_CORRECTION_AVAILABLE_MODES]?.contains(CameraMetadata.COLOR_CORRECTION_MODE_CCT) == true) chars[C.COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE] else null
    val aeLock = chars[C.CONTROL_AE_LOCK_AVAILABLE] == true

    /** Largest JPEG of the sensor's full-resolution mode, when this phone opens that mode to apps. */
    val fullSensor: Size? = if (Build.VERSION.SDK_INT < 31) null else run {
        val normal = biggest(chars[C.SCALER_STREAM_CONFIGURATION_MAP]?.getOutputSizes(ImageFormat.JPEG))
        val full = if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps) biggest(chars[C.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION]?.let { m ->
            m.getOutputSizes(ImageFormat.JPEG).orEmpty().toList() + m.getHighResolutionOutputSizes(ImageFormat.JPEG).orEmpty()
        }) else null
        full?.takeIf { normal == null || area(it) > area(normal) * 1.2 }
    }

    /** A sensor that groups pixels can really resolve more in its centre at 2x. */
    val quad = Build.VERSION.SDK_INT >= 31 && (fullSensor != null || (chars[C.SENSOR_INFO_BINNING_FACTOR]?.let { it.width > 1 } == true))

    companion object {
        fun area(s: Size) = s.width.toLong() * s.height
        fun biggest(s: Iterable<Size>?) = s?.maxByOrNull { area(it) }
        fun biggest(s: Array<out Size>?) = biggest(s?.asIterable())

        /** Focal length over sensor diagonal: how strongly a lens magnifies. */
        private fun reach(c: C): Float? {
            val f = c[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() ?: return null
            val s = c[C.SENSOR_INFO_PHYSICAL_SIZE] ?: return null
            return if (s.width <= 0f || f <= 0f) null else f / kotlin.math.hypot(s.width, s.height)
        }

        private fun ratio(c: C): Range<Float> = (if (Build.VERSION.SDK_INT >= 30) c[C.CONTROL_ZOOM_RATIO_RANGE] else null) ?: Range(1f, c[C.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM] ?: 1f)

        /** Back cameras first in the phone's own order; lenses hidden behind one camera id are found too. */
        fun find(m: CameraManager, ids: List<String>, front: Boolean): List<CameraUnit> {
            val all = ids.map { it to m.getCameraCharacteristics(it) }.filter { (it.second[C.LENS_FACING] == C.LENS_FACING_FRONT) == front }
            val (mainId, mainC) = all.firstOrNull() ?: return emptyList()
            val mainReach = reach(mainC) ?: 1f; val range = ratio(mainC)
            val focal = mainC[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() ?: 0f
            val inside = if (Build.VERSION.SDK_INT >= 28) mainC.physicalCameraIds else emptySet()
            val lenses = mutableListOf(Lens(1f, mainId, 1f, null, focal))
            for (p in inside) {
                val c = runCatching { m.getCameraCharacteristics(p) }.getOrNull() ?: continue
                val z = (reach(c) ?: continue) / mainReach
                val f = c[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() ?: 0f
                if (kotlin.math.abs(z - 1) < 0.12f) { lenses[0] = lenses[0].copy(physical = p, focal = f); continue }
                if (z < range.lower * 0.9f || z > range.upper || lenses.any { kotlin.math.abs(it.zoom / z - 1) < 0.12f }) continue
                lenses += maxOf(z, range.lower).let { Lens(it, mainId, it, p, f) }
            }
            val units = mutableListOf(CameraUnit(mainId, mainC, 1f, lenses.sortedBy { it.zoom }, range))
            // Some phones list each lens as a camera of its own. Macro and depth helpers are left out by size.
            if (!front) for ((id, c) in all.drop(1)) {
                if (id in inside || CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in (c[C.REQUEST_AVAILABLE_CAPABILITIES] ?: continue)) continue
                val z = (reach(c) ?: continue) / mainReach
                val size = biggest(c[C.SCALER_STREAM_CONFIGURATION_MAP]?.getOutputSizes(ImageFormat.JPEG)) ?: continue
                if (area(size) < 7_000_000 || units.any { u -> u.lenses.any { kotlin.math.abs(it.zoom / z - 1) < 0.12f } }) continue
                units += CameraUnit(id, c, z, listOf(Lens(z, id, 1f, null, c[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() ?: 0f)), ratio(c))
            }
            return units
        }
    }
}

/** What the camera reported about one frame. */
data class FrameFacts(val time: Long, val zoom: Float?, val physical: String?, val iso: Int?, val exposureNs: Long?, val focal: Float?, val aperture: Float?, val needsFlash: Boolean) {
    companion object {
        fun of(r: CaptureResult) = FrameFacts(
            r[CaptureResult.SENSOR_TIMESTAMP] ?: 0, if (Build.VERSION.SDK_INT >= 30) r[CaptureResult.CONTROL_ZOOM_RATIO] else null,
            if (Build.VERSION.SDK_INT >= 29) r[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID] else null,
            r[CaptureResult.SENSOR_SENSITIVITY]?.let { it * (r[CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST] ?: 100) / 100 },
            r[CaptureResult.SENSOR_EXPOSURE_TIME], r[CaptureResult.LENS_FOCAL_LENGTH], r[CaptureResult.LENS_APERTURE],
            r[CaptureResult.CONTROL_AE_STATE] == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED,
        )
    }
}
