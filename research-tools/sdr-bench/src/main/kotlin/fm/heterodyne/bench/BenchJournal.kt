package fm.heterodyne.bench

import android.os.SystemClock
import java.io.File
import java.time.Instant

internal class BenchJournal private constructor(val file: File) {
    @Synchronized fun event(message: String) {
        file.appendText("${Instant.now()} monotonicMs=${SystemClock.elapsedRealtime()} $message\n")
    }

    companion object {
        fun start(filesDir: File): BenchJournal {
            val dir = filesDir.resolve("reports")
            dir.mkdirs()
            return BenchJournal(File.createTempFile("sdr6-${System.currentTimeMillis()}-", ".txt", dir)).also {
                it.event("SDR6 manual bench build=${BuildConfig.VERSION_NAME} Android API ${android.os.Build.VERSION.SDK_INT}")
            }
        }

        fun latest(filesDir: File): File? = filesDir.resolve("reports").listFiles()?.maxByOrNull { it.lastModified() }
    }
}
