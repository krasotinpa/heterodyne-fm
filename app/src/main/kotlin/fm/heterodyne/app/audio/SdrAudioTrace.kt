package fm.heterodyne.app.audio

import android.content.Context
import android.media.AudioTrack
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

/** An optional consumer supplied by the diagnostic application for a single station track. */
interface SdrAudioObserver {
    fun focus(granted: Boolean)
    /** usb_read supplies actual and expected sequence numbers. publish supplies new and queued frames. */
    fun input(event: String, end: Long, a: Long, b: Long)
    fun written(end: Long, accepted: Long)
    fun play()
    fun position(track: AudioTrack?, begin: Long, end: Long, frame: Long)
    fun report(): String

    fun interface Provider {
        fun stationReady(): SdrAudioObserver
        fun manualLaunch(): Provider = this
    }
}

/** Each recorder has one writer. Disk IO and stack sampling stay off the audio and IQ threads. */
internal class SdrAudioTrace(
    private val directory: File,
    val mode: SdrAudioMode,
    val observer: SdrAudioObserver? = null,
) {
    private val audio = Rows(131_072)
    private val iq = Rows(16_384)
    @Volatile private var stacks = emptyList<String>() // The sampler publishes immutable snapshots.
    private val epoch = System.currentTimeMillis()
    private val clock = System.nanoTime()
    private val bootClock = SystemClock.elapsedRealtimeNanos()
    private val runtimeStart = Debug.getRuntimeStats()
    @Volatile private var sampler: Thread? = null
    @Volatile private var snapshotRequested = false
    private var playing = false // Audio thread only.
    @Volatile private var lastPlayingRead = 0L
    @Volatile private var lastPlayingOuter = 0L
    @Volatile private var readsClosedAt = 0L
    var pendingFrames = 0
    var trackFrames = 0L
    var acceptedFrames = 0L
    var underruns = 0
    @Volatile var finalPcm: FmPcmDiagnostics? = null
    @Volatile private var stopAt = 0L
    private var audioTid = 0
    private var audioNice = 0
    private var iqTid = 0
    private var iqNice = 0
    private var audioCpu = 0L
    @Volatile private var maxGap = 0L
    @Volatile private var longGaps = 0L
    private var failure: String? = null

    fun start() {
        audioTid = Process.myTid()
        audioNice = Process.getThreadPriority(audioTid)
        audioCpu = Debug.threadCpuTimeNanos()
        val audioThread = Thread.currentThread()
        sampler = Thread({ sample(audioThread) }, "SDR6-stack").apply { start() }
    }

    fun closeReadWindow() { readsClosedAt = System.nanoTime() }

    fun stopAudio() { audioCpu = Debug.threadCpuTimeNanos() - audioCpu }

    fun stopRequested() { stopAt = System.nanoTime() }

    fun recordFailure(problem: Throwable) {
        if (failure == null) failure = problem.message ?: problem.javaClass.simpleName
    }

    fun playbackStarted() {
        playing = true
        audio("play", System.nanoTime(), a = acceptedFrames)
    }

    fun outerRead(begin: Long, gap: Long, playing: Boolean) {
        if (playing) lastPlayingOuter = begin
        audio("outer", begin, a = gap, b = if (playing) 1L else 0L)
    }

    fun readStarted(begin: Long) {
        if (!playing) return
        val previous = lastPlayingRead
        lastPlayingRead = begin
        if (previous != 0L) {
            val gap = begin - previous
            maxGap = maxOf(maxGap, gap)
            if (gap > GAP_NS) {
                longGaps++
                audio("gap", previous, begin, gap)
            }
        }
    }

    fun audio(event: String, start: Long, end: Long = start, a: Long = 0L, b: Long = 0L, c: Long = 0L) {
        audio.add(event, start, end, a, b, c)
        if (event == "write" && b > 0) observer?.written(end, c + b / 2)
    }

    fun position(track: AudioTrack?, begin: Long, end: Long, frame: Long) {
        if (sampling()) observer?.position(track, begin, end, frame)
    }

    fun iq(event: String, start: Long, end: Long = start, a: Long = 0L, b: Long = 0L, c: Long = 0L) {
        if (iqTid == 0) {
            iqTid = Process.myTid()
            iqNice = Process.getThreadPriority(iqTid)
        }
        iq.add(event, start, end, a, b, c)
        observer?.input(event, end, a, b)
    }

    private fun sampling() = !snapshotRequested && stopAt == 0L && readsClosedAt == 0L

    private fun sample(thread: Thread) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var sampledRead = 0L
        var sampledOuter = 0L
        while (sampling()) {
            SystemClock.sleep(20)
            if (!sampling() || stacks.size == 256) return
            val read = lastPlayingRead
            val outer = lastPlayingOuter
            val now = System.nanoTime()
            val readLate = read != 0L && read != sampledRead && now - read > GAP_NS
            val outerLate = outer != 0L && outer != sampledOuter && now - outer > GAP_NS
            if (readLate || outerLate) {
                val stack = thread.stackTrace
                stacks = stacks + "sample_ns=$now captured_ns=${System.nanoTime()} last_read_ns=$read last_outer_ns=$outer\n${stack.joinToString("\n") { "  $it" }}\n"
                if (readLate) sampledRead = read
                if (outerLate) sampledOuter = outer
            }
        }
    }

    /** Rows publish only complete records. A join timeout exports the observed prefix. */
    fun save(stopCompleted: Long, state: AudioState): File {
        snapshotRequested = true
        sampler?.join(100L)
        val captured = stacks
        val joined = stopCompleted != 0L
        // A stop retry can publish the final IQ data while this export is already writing.
        val pcm = if (joined) finalPcm else null
        val captureAt = System.nanoTime()
        val audioRows = audio.size
        val iqRows = iq.size
        val lastRead = lastPlayingRead
        val lastOuter = lastPlayingOuter
        val readEnd = minOf(stopAt.takeIf { it != 0L } ?: captureAt, readsClosedAt.takeIf { it != 0L } ?: captureAt)
        val readTail = if (lastRead in 1L until readEnd) readEnd - lastRead else 0L
        val outerTail = if (lastOuter in 1L until readEnd) readEnd - lastOuter else 0L
        val why = if (joined) failure ?: "none" else "Audio stop timeout"
        check(directory.isDirectory || directory.mkdirs())
        val stem = "$epoch-${UUID.randomUUID()}"
        val runtimeEnd = Debug.getRuntimeStats()
        val partial = File(directory, "$stem.part")
        val result = File(directory, "$stem.txt")
        partial.bufferedWriter().use { out ->
            out.write("""version=${fm.heterodyne.app.BuildConfig.VERSION_NAME}
mode=${mode.label}
utc_ms=$epoch mono_ns=$clock boottime_ns=$bootClock
state=$state failure=$why stop_request_ns=$stopAt stop_join_ns=$stopCompleted
read_gap_max_ns=$maxGap read_gaps_over_100ms=$longGaps audio_cpu_ns=${audioCpu.takeIf { joined }}
pcm_produced=${pcm?.produced} accepted=${acceptedFrames.takeIf { joined }} ring=${pcm?.queued} pending=${pendingFrames.takeIf { joined }} dropped=${pcm?.dropped}
track_remaining=${trackFrames.takeIf { joined }} underruns=${underruns.takeIf { joined }} iq_blocks=${pcm?.iqBlocks} iq_bytes=${pcm?.iqBytes}
audio_tid=$audioTid audio_nice=$audioNice iq_tid=$iqTid iq_nice=$iqNice
lost_audio_rows=${audio.lost} lost_iq_rows=${iq.lost} stacks=${captured.size} stack_limit=256
read_window_end_ns=$readEnd last_read_ns=$lastRead last_outer_ns=$lastOuter open_read_gap_ns=$readTail open_outer_gap_ns=$outerTail
trace_snapshot_ns=$captureAt audio_rows=$audioRows iq_rows=$iqRows
""")
            // After a failed stop, only final PCM counters confirm that the IQ writer has exited.
            if (joined && (state == AudioState.Stopped || pcm != null)) observer?.let { out.write(it.report()) }
            for (counter in listOf("art.gc.gc-count", "art.gc.gc-time", "art.gc.blocking-gc-count", "art.gc.blocking-gc-time")) {
                out.write("runtime $counter before=${runtimeStart[counter]} after=${runtimeEnd[counter]}\n")
            }
            out.write("[audio]\nevent,start_ns,end_ns,a,b,c\n")
            audio.writeTo(out, audioRows)
            out.write("[iq]\nevent,start_ns,end_ns,a,b,c\n")
            iq.writeTo(out, iqRows)
            out.write("[stacks]\n")
            for (stack in captured) out.write(stack)
        }
        check(partial.renameTo(result))
        return result
    }

    private class Rows(capacity: Int) {
        private val names = arrayOfNulls<String>(capacity)
        private val values = LongArray(capacity * 5)
        @Volatile var size = 0
            private set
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

        fun writeTo(out: Writer, count: Int) {
            for (index in 0 until count) {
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
