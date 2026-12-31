package com.iamsandeshk.kesar.save

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.iamsandeshk.kesar.App
import com.iamsandeshk.kesar.camera.YuvFile
import com.iamsandeshk.kesar.data.*
import com.iamsandeshk.kesar.gl.Developer
import com.iamsandeshk.kesar.gl.JpegSource
import com.iamsandeshk.kesar.gl.MasterSource
import com.iamsandeshk.kesar.gl.PictureSource
import com.iamsandeshk.kesar.imaging.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.math.abs

/** Turns stored frames into finished files in the background, one photo at a time, surviving app restarts. */
class DevelopWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(thread) {
        val app = applicationContext as App; val lib = app.library
        val id = inputData.getString("id") ?: return@withContext Result.failure()
        val photo = lib[id] ?: return@withContext Result.success()
        lib.update(id) { it.copy(stage = Stage.WORKING, error = null) }
        try {
            Darkroom(applicationContext, app.catalog, lib).develop(photo, inputData.getBoolean("png", true), inputData.getBoolean("original", false))
            Result.success()
        } catch (e: Throwable) {
            Log.e("Kesar", "developing $id failed", e)
            if (runAttemptCount < 2 && e !is OutOfMemoryError) Result.retry().also { lib.update(id) { it.copy(stage = Stage.WAITING) } }
            else { lib.update(id) { it.copy(stage = Stage.FAILED, error = e.message ?: e.javaClass.simpleName) }; Result.success() }   // the original is kept; the queue goes on
        }
    }

    companion object {
        /** Picks up photos whose background work was lost, for example after a crash. */
        suspend fun resume(context: Context, photos: List<Photo>, s: Settings) = withContext(Dispatchers.IO) {
            for (p in photos.filter { it.stage == Stage.WAITING || it.stage == Stage.WORKING }.reversed())
                if (WorkManager.getInstance(context).getWorkInfosByTag(p.id).get().all { it.state.isFinished }) enqueue(context, p.id, s)
        }

        private val thread = Executors.newSingleThreadExecutor { r -> Thread({ android.os.Process.setThreadPriority(6); r.run() }, "darkroom") }.asCoroutineDispatcher()

        fun enqueue(context: Context, id: String, s: Settings) {
            val r = OneTimeWorkRequestBuilder<DevelopWorker>().setInputData(workDataOf("id" to id, "png" to s.png, "original" to s.exportOriginal)).addTag(id).build()
            WorkManager.getInstance(context).enqueueUniqueWork("develop", ExistingWorkPolicy.APPEND_OR_REPLACE, r)
        }
    }
}

class Darkroom(private val context: Context, private val catalog: FilterCatalog, private val lib: Library) {
    /** Opens the untouched original at full size. */
    fun open(p: Photo): PictureSource {
        if (p.kind != Kind.BURST) return JpegSource(lib.original(p.id), JpegOrientation.read(lib.original(p.id)))
        val tmp = File(context.cacheDir, "${p.id}.rgb")
        PngReader(lib.master(p.id).inputStream().buffered(1 shl 18)).use { r ->
            val f = Rgb48File(tmp, r.width, r.height, true); val row = ShortArray(r.width * 3)
            for (y in 0 until r.height) { r.readRow(row); f.writeRow(y, row) }
            tmp.delete()        // stays readable until closed
            return MasterSource(f)
        }
    }

    private fun sharpness(f: YuvFrame): Double {
        var s = 0.0; var n = 0; val step = maxOf(1, f.h / 900)
        for (y in f.h / 8 until f.h * 7 / 8 step step * 2) for (x in f.w / 8 until f.w * 7 / 8 step step) {
            val i = y * f.w + x; val v = f.luma.get(i).toInt() and 255
            s += abs(4 * v - (f.luma.get(i - 2).toInt() and 255) - (f.luma.get(i + 2).toInt() and 255) - (f.luma.get(i - 2 * f.w).toInt() and 255) - (f.luma.get(i + 2 * f.w).toInt() and 255)); n++
        }
        return s / n
    }

    private fun merge(p: Photo): Photo {
        val dir = lib.dir(p.id); val t0 = System.nanoTime()
        val made = mutableListOf<File>()
        var exif = p.exif; var tiff: ByteArray? = null; var icc: ByteArray? = null
        val list = p.frames.map { f ->
            if (!f.file.endsWith(".jpg")) f else {
                if (tiff == null) { val j = File(dir, f.file); val m = JpegMetadata.read(j); tiff = m.exif; icc = m.icc; exif = JpegOrientation.read(j) }
                val y = File(dir, f.file + ".yuv"); made += y; YuvFile.fromJpeg(File(dir, f.file), y).copy(zoom = f.zoom)
            }
        }
        val all = list.map { YuvFile.open(dir, it) }
        val near = all.filter { it.zoom < 1.2f }.filter { it.w == all[0].w && it.h == all[0].h }.toMutableList()
        // The sharpest of the first frames leads: closest to the moment the shutter was pressed, least shaken.
        val lead = near.take(3).maxBy { sharpness(it) }; near.remove(lead); near.add(0, lead)
        val notes = StringBuilder()
        val count = { r: MergeReport -> notes.append(if (r.frames == 1) "only one photo arrived in time" else "%d photos merged, %.1f used per pixel".format(Locale.US, r.frames, r.used)); Unit }
        val m = try { BurstMerge.merge(near, count) } catch (e: OutOfMemoryError) { notes.append("not enough memory to merge; "); BurstMerge.merge(near.take(1), count) }
        for ((z, g) in all.filter { it.zoom >= 1.2f }.groupBy { it.zoom }.toSortedMap()) {
            // The picture is only changed in the last step, so giving up on a lens is safe.
            val r = try { BurstMerge.fuseZoom(m, g, z) } catch (e: OutOfMemoryError) { notes.append("; %.1f× lens skipped, not enough memory".format(Locale.US, z * p.zoom)); continue }
            notes.append("; %.1f× lens %s".format(Locale.US, z * p.zoom, if (r.applied) "added detail to %.0f%% of its area (match %.2f, scale %.3f)".format(Locale.US, r.coverage * 100, r.match, r.scale) else "not used (match %.2f)".format(Locale.US, r.match)))
        }
        val tmp = File(context.cacheDir, "${p.id}.merge")
        BurstMerge.writeUpright(m, exif) { w, h -> Rgb48File(tmp, w, h, true) }.use { f ->
            val block = tiff?.let { ExifBlock.forUpright(it, f.width, f.height) } ?: ExifBlock.build(shot(p, f.width, f.height))
            val part = File(dir, "master.part"); val row = ShortArray(f.width * 3)
            PngWriter(part.outputStream().buffered(1 shl 20), f.width, f.height, icc, block).use { o -> for (y in 0 until f.height) { f.readRow(y, 0, f.width, row); o.writeRow(row) } }
            check(part.renameTo(lib.master(p.id)))
        }
        tmp.delete(); made.forEach { it.delete() }
        notes.append("; %.1f s".format(Locale.US, (System.nanoTime() - t0) / 1e9)); Log.i("Kesar", "merge ${p.id}: $notes")
        // The merged picture is now the original. Raw frames are only removed once it is safely stored.
        val q = lib.update(p.id) { it.copy(frames = emptyList(), note = notes.toString()) }!!
        p.frames.forEach { File(dir, it.file).takeIf { f -> f.name != "original.jpg" }?.delete() }
        return q
    }

    private fun shot(p: Photo, w: Int, h: Int): ExifBlock.Shot {
        val d = Date(p.taken)
        return ExifBlock.Shot(w, h, Build.MANUFACTURER, Build.MODEL, SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(d), p.iso, p.exposureNs, p.focalMm, null, p.aperture, SimpleDateFormat("XXX", Locale.US).format(d), null)
    }

    fun develop(photo: Photo, png: Boolean, exportOriginal: Boolean): Photo {
        var p = photo
        if (p.kind == Kind.BURST && !lib.master(p.id).exists()) p = merge(p)
        val meta = if (p.kind == Kind.BURST) PngReader(lib.master(p.id).inputStream().buffered()).use { JpegMetadata(it.exif, it.icc) } else JpegMetadata.read(lib.original(p.id))
        open(p).use { src ->
            Developer(catalog).use { dev ->
                val c = centreCrop(src.width, src.height, p.ratio); val t0 = System.nanoTime()
                val exif = meta.exif?.let { ExifBlock.forUpright(it, c.w, c.h) } ?: ExifBlock.build(shot(p, c.w, c.h))
                val mime = if (png) "image/png" else "image/jpeg"
                val name = "KESAR_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(p.taken))}" + (if (p.exports.isEmpty()) "" else "_${p.exports.size + 1}") + if (png) ".png" else ".jpg"
                val (uri, bytes) = MediaExport.write(context, name, mime, p.taken) { o ->
                    if (png) PngWriter(o, c.w, c.h, meta.icc, exif).use { w -> dev.develop(src, c, p.look) { row, at -> w.writeRow(row, at) } }
                    else JpegWriter(o, c.w, c.h, meta.icc, exif).use { w -> dev.develop(src, c, p.look) { row, at -> w.writeRow(row, at) } }
                }
                // Never trust, check: the stored file must have exactly the size of the crop.
                val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, b) }
                check(b.outWidth == c.w && b.outHeight == c.h) { "saved size ${b.outWidth}x${b.outHeight} differs from ${c.w}x${c.h}" }
                Log.i("Kesar", "saved ${p.id} ${c.w}x${c.h} from ${src.width}x${src.height}, $bytes bytes, %.1f s".format(Locale.US, (System.nanoTime() - t0) / 1e9))
                val look = p.look; val ratio = p.ratio
                // Many phones store photos in a wider colour space than sRGB; the previews must say so or they look dull.
                val space = if (p.kind == Kind.BURST) null else BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(lib.original(p.id).path, it) }.outColorSpace
                fun Bitmap.tagged() = apply { if (Build.VERSION.SDK_INT >= 29 && space != null && !space.isSrgb && space.model == android.graphics.ColorSpace.Model.RGB) runCatching { setColorSpace(space) } }
                store(dev.preview(src, c, look, 1440).tagged(), lib.view(p.id), 95); store(dev.preview(src, c, look, 360).tagged(), lib.thumb(p.id), 90)
                p = lib.update(p.id) { it.copy(stage = Stage.READY, sourceW = src.width, sourceH = src.height, exports = it.exports + Export(uri.toString(), name, mime, c.w, c.h, if (png) 16 else 8, bytes, look, ratio)) }!!
            }
        }
        if (exportOriginal && photo.exports.isEmpty()) {
            val base = "KESAR_ORIGINAL_${p.id}"
            if (p.kind == Kind.BURST) MediaExport.write(context, "$base.png", "image/png", p.taken) { o -> lib.master(p.id).inputStream().use { it.copyTo(o) } }
            else MediaExport.write(context, "$base.jpg", "image/jpeg", p.taken) { o -> lib.original(p.id).inputStream().use { it.copyTo(o) } }
            if (p.dng) MediaExport.write(context, "$base.dng", "image/x-adobe-dng", p.taken) { o -> lib.dng(p.id).inputStream().use { it.copyTo(o) } }
        }
        return p
    }

    private fun store(b: Bitmap, f: File, q: Int) { val t = File(f.path + ".tmp"); t.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, q, it) }; t.renameTo(f); b.recycle() }
}

object JpegOrientation {
    fun read(f: File) = androidx.exifinterface.media.ExifInterface(f).getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1).coerceAtLeast(1)
}
