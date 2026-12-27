package fm.heterodyne.app.audio

import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.Writer
import java.util.UUID

internal enum class SdrAudioMode(val label: String) {
    A("A"), B45TR("B45T+R");

    fun select(context: Context) {
        preferences(context).edit().putString("mode", name).apply()
    }

    companion object {
        private fun preferences(context: Context) = context.getSharedPreferences("sdr-audio", Context.MODE_PRIVATE)

        fun read(context: Context): SdrAudioMode = valueOf(preferences(context).getString("mode", A.name) ?: A.name)
    }
}

/** Each recorder has one writer. Disk IO and stack sampling stay off the audio and IQ threads. */
internal class SdrAudioTrace(private val directory: File, val mode: SdrAudioMode) {
    private val audio = Rows(131_072)
    private val iq = Rows(16_384)
    private val stacks = mutableListOf<String>()
    private val epoch = System.currentTimeMillis()
    private val clock = System.nanoTime()
    private val bootClock = SystemClock.elapsedRealtimeNanos()
    private val runtimeStart = Debug.getRuntimeStats()
    private var sampler: Thread? = null
    @Volatile private var sampling = false
    @Volatile private var playing = false
    @Volatile var lastReadStart = 0L
        private set
    private var lastReadPlaying = false
    var headMoved = false
    var pendingFrames = 0
    var trackFrames = 0L
    var acceptedFrames = 0L
    var underruns = 0
    var finalPcm: FmPcmDiagnostics? = null
    var stopAt = 0L
        private set
    private var audioTid = 0
    private var audioNice = 0
    private var iqTid = 0
    private var iqNice = 0
    private var audioCpu = 0L
    private var maxGap = 0L
    private var longGaps = 0L
    var failure: String? = null

    fun start() {
        audioTid = Process.myTid()
        audioNice = Process.getThreadPriority(audioTid)
        audioCpu = Debug.threadCpuTimeNanos()
        val audioThread = Thread.currentThread()
        sampling = true
        sampler = Thread({ sample(audioThread) }, "SDR6-stack").apply { start() }
    }

    fun stopAudio() {
        audioCpu = Debug.threadCpuTimeNanos() - audioCpu
        sampling = false
    }

    fun stopRequested() { stopAt = System.nanoTime() }

    fun playbackStarted() {
        playing = true
        audio("play", System.nanoTime(), a = acceptedFrames)
    }

    fun readStarted(begin: Long) {
        val previous = lastReadStart
        if (previous != 0L && lastReadPlaying && playing) {
            val gap = begin - previous
            maxGap = maxOf(maxGap, gap)
            if (gap > GAP_NS) {
                longGaps++
                audio("gap", previous, begin, gap)
            }
        }
        lastReadPlaying = playing
        lastReadStart = begin
    }

    fun audio(event: String, start: Long, end: Long = start, a: Long = 0L, b: Long = 0L, c: Long = 0L) =
        audio.add(event, start, end, a, b, c)

    fun iq(event: String, start: Long, end: Long = start, a: Long = 0L, b: Long = 0L, c: Long = 0L) {
        if (iqTid == 0) {
            iqTid = Process.myTid()
            iqNice = Process.getThreadPriority(iqTid)
        }
        iq.add(event, start, end, a, b, c)
    }

    private fun sample(thread: Thread) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var sampled = 0L
        while (sampling) {
            SystemClock.sleep(20)
            val read = lastReadStart
            val now = System.nanoTime()
            if (sampling && playing && read != 0L && read != sampled && now - read > GAP_NS && stacks.size < 256) {
                val stack = thread.stackTrace
                stacks += "sample_ns=$now captured_ns=${System.nanoTime()} last_read_ns=$read\n${stack.joinToString("\n") { "  $it" }}\n"
                sampled = read
            }
        }
    }

    /** Called after join and off the receiver worker. Rename marks the archive complete. */
    fun save(stopCompleted: Long, state: AudioState): File {
        sampler?.join()
        check(directory.isDirectory || directory.mkdirs())
        val stem = "$epoch-${UUID.randomUUID()}"
        val runtimeEnd = Debug.getRuntimeStats()
        val partial = File(directory, "$stem.part")
        val result = File(directory, "$stem.txt")
        partial.bufferedWriter().use { out ->
            val pcm = finalPcm
            val produced = pcm?.produced
            out.write("""version=${fm.heterodyne.app.BuildConfig.VERSION_NAME}
mode=${mode.label}
utc_ms=$epoch mono_ns=$clock boottime_ns=$bootClock
state=$state failure=${failure ?: "none"} stop_request_ns=$stopAt stop_join_ns=$stopCompleted
read_gap_max_ns=$maxGap read_gaps_over_100ms=$longGaps audio_cpu_ns=$audioCpu
pcm_produced=$produced accepted=$acceptedFrames ring=${pcm?.queued} pending=$pendingFrames dropped=${pcm?.dropped}
track_remaining=$trackFrames underruns=$underruns iq_blocks=${pcm?.iqBlocks} iq_bytes=${pcm?.iqBytes}
audio_tid=$audioTid audio_nice=$audioNice iq_tid=$iqTid iq_nice=$iqNice
lost_audio_rows=${audio.lost} lost_iq_rows=${iq.lost} stacks=${stacks.size} stack_limit=256
""")
            for (counter in listOf("art.gc.gc-count", "art.gc.gc-time", "art.gc.blocking-gc-count", "art.gc.blocking-gc-time")) {
                out.write("runtime $counter before=${runtimeStart[counter]} after=${runtimeEnd[counter]}\n")
            }
            out.write("[audio]\nevent,start_ns,end_ns,a,b,c\n")
            audio.writeTo(out)
            out.write("[iq]\nevent,start_ns,end_ns,a,b,c\n")
            iq.writeTo(out)
            out.write("[stacks]\n")
            for (stack in stacks) out.write(stack)
        }
        check(partial.renameTo(result))
        return result
    }

    private class Rows(capacity: Int) {
        private val names = arrayOfNulls<String>(capacity)
        private val values = LongArray(capacity * 5)
        @Volatile private var size = 0
        @Volatile var lost = 0
            private set

        fun add(event: String, start: Long, end: Long, a: Long, b: Long, c: Long) {
            val index = size
            if (index == names.size) { lost++; return }
            names[index] = event
            val offset = index * 5
            values[offset] = start
            values[offset + 1] = end
            values[offset + 2] = a
            values[offset + 3] = b
            values[offset + 4] = c
            size = index + 1
        }

        fun writeTo(out: Writer) {
            for (index in 0 until size) {
                out.write(checkNotNull(names[index]))
                for (offset in index * 5 until index * 5 + 5) {
                    out.write(",")
                    out.write(values[offset].toString())
                }
                out.write("\n")
            }
        }
    }

    private companion object { const val GAP_NS = 100_000_000L }
}
