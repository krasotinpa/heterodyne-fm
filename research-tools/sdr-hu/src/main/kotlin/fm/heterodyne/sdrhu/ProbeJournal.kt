package fm.heterodyne.sdrhu

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Instant

/** The private original survives recreation and failed publication. Called on one worker. */
internal class ProbeJournal(context: Context) {
    private val source = File(context.filesDir, "SDR6-GU.txt")
    private val resolver = context.contentResolver
    private data class WorkingCopy(val uri: Uri, val name: String)
    private var working: WorkingCopy? = null

    fun append(event: String) {
        FileOutputStream(source, true).use { stream ->
            val line = "utc=${Instant.now()} elapsedMs=${SystemClock.elapsedRealtime()} $event\n"
            stream.write(line.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
    }

    fun copyTo(output: OutputStream) {
        source.inputStream().use { it.copyTo(output) }
    }

    /** Publish complete snapshots. A published file is never opened for writing again. */
    fun publish(final: Boolean): String {
        val fields = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, if (final) "SDR6-GU-result.txt" else source.name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(downloads, fields) ?: throw IOException("Не удалось создать файл")
        val name = try {
            val stream = resolver.openOutputStream(uri, "w") ?: throw IOException("Файл не открыт")
            stream.use(::copyTo)
            val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            if (resolver.update(uri, ready, null, null) != 1) throw IOException("Файл не опубликован")
            // MediaStore resolves duplicate names when it publishes the pending row.
            nameInDownloads(uri) ?: throw IOException("Файл не найден в Download")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        val previous = working
        working = if (final) null else WorkingCopy(uri, name)
        // Keep final results, and any working copy the operator moved or renamed.
        if (previous != null) {
            try {
                if (nameInDownloads(previous.uri) == previous.name) resolver.delete(previous.uri, null, null)
            } catch (_: RuntimeException) {
                // Both snapshots are complete. A failed cleanup does not invalidate the new file.
            }
        }
        return name
    }

    private fun nameInDownloads(uri: Uri): String? {
        val columns = arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.RELATIVE_PATH)
        return resolver.query(uri, columns, null, null, null)?.use {
            if (it.moveToFirst() && it.getString(1) == Environment.DIRECTORY_DOWNLOADS + "/") it.getString(0) else null
        }
    }
}
