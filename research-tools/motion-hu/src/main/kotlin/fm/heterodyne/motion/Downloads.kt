package fm.heterodyne.motion

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.io.IOException

internal fun ContentResolver.writeCopy(source: File, target: Uri) {
    val output = openOutputStream(target, "wt") ?: throw IOException()
    output.use { out -> source.inputStream().use { it.copyTo(out) } }
}

internal fun ContentResolver.publish(source: File, name: String): String {
    val files = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val fields = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        put(MediaStore.Downloads.RELATIVE_PATH, "Download/")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = insert(files, fields) ?: throw IOException()
    try {
        writeCopy(source, uri)
        val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        if (update(uri, ready, null, null) != 1) throw IOException()
        val columns = arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE)
        return query(uri, columns, null, null, null)?.use {
            if (!it.moveToFirst() || it.getLong(1) != source.length()) throw IOException()
            "Download/" + it.getString(0)
        } ?: throw IOException()
    } catch (e: Exception) {
        delete(uri, null, null)
        throw e
    }
}
