package fm.heterodyne.motion

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.util.UUID

/** One worker owns the unfinished recording, including across Activity recreation. */
internal class SessionLog(folder: File) {
    private val source = folder.listFiles()?.singleOrNull { it.extension == "part" }
        ?: File(folder, "Motion-${UUID.randomUUID()}.part")
    val name = source.nameWithoutExtension + ".txt"
    val recovered = source.exists()

    // The durable END marker also covers a process death between writing and publishing.
    var finished = recovered && RandomAccessFile(source, "r").use { input ->
        input.seek((input.length() - 5).coerceAtLeast(0))
        input.readLine() == " END"
    }
        private set

    fun append(nowNs: Long, event: String) {
        check(!finished)
        FileOutputStream(source, true).use { stream ->
            val prefix = "utc=${Instant.now()} elapsedNs=$nowNs session=${source.nameWithoutExtension}"
            stream.write("$prefix $event\n".toByteArray())
            stream.fd.sync()
            finished = event == "END"
        }
    }

    fun export(save: (File) -> Unit): Long {
        val size = source.length()
        if (size == 0L) throw IOException()
        save(source)
        if (!source.renameTo(File(source.parentFile, "last.txt"))) throw IOException()
        return size
    }
}
