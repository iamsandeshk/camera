package com.iamsandeshk.kesar.imaging

import kotlin.math.roundToInt

data class Box(val x: Int, val y: Int, val w: Int, val h: Int)

enum class Ratio(val label: String) { FOUR_THREE("3:4"), SQUARE("1:1") }

/**
 * The one crop rule, used by the viewfinder, the photo and the gallery editor: the largest centred
 * rectangle of the chosen ratio. It only trims; it never scales.
 */
fun centreCrop(w: Int, h: Int, ratio: Ratio): Box {
    require(w > 0 && h > 0)
    if (ratio == Ratio.SQUARE) {
        val s = minOf(w, h)
        return Box((w - s) / 2, (h - s) / 2, s, s)
    }
    val portrait = h >= w
    val long = maxOf(w, h)
    val short = minOf(w, h)
    // Compare as integers so an exact 4:3 frame is never trimmed by rounding.
    val (l, s) = if (long * 3 > short * 4) (short * 4 / 3) to short else long to (long * 3 / 4.0).roundToInt()
    val cw = if (portrait) s else l
    val ch = if (portrait) l else s
    return Box((w - cw) / 2, (h - ch) / 2, cw, ch)
}

/** EXIF orientation helpers: how a stored picture maps to the upright one. */
object Orientation {
    fun swapsAxes(exif: Int) = exif in 5..8

    fun fromRotation(degrees: Int, mirrored: Boolean = false): Int = when (((degrees % 360) + 360) % 360) {
        90 -> if (mirrored) 5 else 6
        180 -> if (mirrored) 4 else 3
        270 -> if (mirrored) 7 else 8
        else -> if (mirrored) 2 else 1
    }

    /** Stored-image position of upright pixel (x, y); w and h are the stored size. */
    fun toStored(exif: Int, x: Int, y: Int, w: Int, h: Int): Long {
        val sx: Int
        val sy: Int
        when (exif) {
            2 -> { sx = w - 1 - x; sy = y }
            3 -> { sx = w - 1 - x; sy = h - 1 - y }
            4 -> { sx = x; sy = h - 1 - y }
            5 -> { sx = y; sy = x }
            6 -> { sx = y; sy = h - 1 - x }
            7 -> { sx = w - 1 - y; sy = h - 1 - x }
            8 -> { sx = w - 1 - y; sy = x }
            else -> { sx = x; sy = y }
        }
        return (sy.toLong() shl 32) or sx.toLong()
    }

    /** Stored-image rectangle that holds an upright rectangle. */
    fun storedBox(exif: Int, b: Box, w: Int, h: Int): Box {
        val p = toStored(exif, b.x, b.y, w, h)
        val q = toStored(exif, b.x + b.w - 1, b.y + b.h - 1, w, h)
        val x0 = minOf(p.toInt(), q.toInt())
        val x1 = maxOf(p.toInt(), q.toInt())
        val y0 = minOf((p shr 32).toInt(), (q shr 32).toInt())
        val y1 = maxOf((p shr 32).toInt(), (q shr 32).toInt())
        return Box(x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }
}
