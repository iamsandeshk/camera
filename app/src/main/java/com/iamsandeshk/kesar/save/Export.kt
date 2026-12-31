package com.iamsandeshk.kesar.save

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream

/** Writes finished files to Pictures/Kesar; they only appear in other apps once complete. */
object MediaExport {
    class Counting(o: OutputStream) : FilterOutputStream(o) {
        var count = 0L
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun write(b: Int) { out.write(b); count++ }
    }

    fun write(context: Context, name: String, mime: String, taken: Long, body: (OutputStream) -> Unit): Pair<Uri, Long> {
        val cr = context.contentResolver; val modern = Build.VERSION.SDK_INT >= 29
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, mime); put(MediaStore.Images.Media.DATE_TAKEN, taken)
            if (modern) { put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kesar"); put(MediaStore.Images.Media.IS_PENDING, 1) }
            else {
                @Suppress("DEPRECATION") val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Kesar").apply { mkdirs() }
                @Suppress("DEPRECATION") put(MediaStore.Images.Media.DATA, File(d, name).path)
            }
        }
        val at = if (modern) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = checkNotNull(cr.insert(at, v)) { "The gallery did not accept the photo" }
        try {
            val n = Counting(checkNotNull(cr.openOutputStream(uri)) { "The photo file could not be opened" }.buffered(1 shl 20)).use { body(it); it.flush(); it.count }
            if (modern) cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            else cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.SIZE, n) }, null, null)
            return uri to n
        } catch (e: Throwable) { cr.delete(uri, null, null); throw e }
    }
}
