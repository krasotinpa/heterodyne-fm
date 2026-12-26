package fm.heterodyne.app.audio

import fm.heterodyne.app.Journal
import fm.heterodyne.app.audio.AudioGapProbe.Phase
import java.util.concurrent.atomic.AtomicReference
import java.util.function.LongSupplier

enum class AudioState { Stopped, Starting, Playing, Failed }

data class AudioCounters(
    val bytes: Long = 0,
    val badPackets: Long = 0,
    val realignments: Int = 0,
    val underruns: Int = 0,
    val state: AudioState = AudioState.Stopped,
    val maxReadGapMs: Long = 0,
    val minBufferedFrames: Long? = null,
    val hasReadGapSample: Boolean = false,
    val longPauses: Int = 0,
    val lostLogRecords: Long = 0,
    val logWriteFailures: Long = 0,
)

interface AudioSource {
    val channels: Int get() = 2
    fun open()
    fun read(out: ByteArray): Int
    fun badPackets(): Long
    fun close()
}

data class AudioWriteTiming(
    val trackSizeAtOpen: Int,
    val requestedFrames: Int,
    val acceptedFrames: Int,
    val calls: Int,
    val maxCallUs: Long,
    val cpuUs: Long,
    val waitUs: Long = 0,
    val zeroWrites: Int = 0,
    val shortWrites: Int = 0,
)

interface AudioSink {
    fun setVolume(volume: Float)
    fun mute() { setVolume(0f) }
    fun open(channels: Int = 2)
    fun write(bytes: ByteArray, offset: Int, length: Int)
    /** Called from the control thread to cancel a pending write during Stop. */
    fun requestStop() = Unit
    fun play()
    fun bufferedFrames(): Long = 0
    fun lastWriteTiming(): AudioWriteTiming? = null
    fun underruns(): Int
    fun release()
}

internal class AudioWriteStopped(val acceptedBytes: Int) : RuntimeException()

interface UsbAudioPort {
    fun claim()
    fun alt1()
    fun alt0()
    fun release()
}

/** The Module worker owns lifecycle; the optional audio thread owns source and sink IO. */
class AudioPlayback(
    private val modulePresent: () -> Boolean,
    private val source: AudioSource,
    private val sink: AudioSink,
    private val port: UsbAudioPort?,
    private val log: Journal,
    private val focus: AudioFocusController? = null,
    private val threadFactory: ((Runnable) -> Thread)? = null,
    private val onMain: (() -> Unit) -> Unit = { it() },
    private val nanoTime: LongSupplier = LongSupplier(System::nanoTime),
    // Runs on the audio thread: no locks or Journal calls are allowed.
    private val pauseContext: (nowMs: Long) -> String = { "" },
    private val changed: (AudioCounters) -> Unit = {},
) {
    @Volatile var snapshot = AudioCounters(); private set
    private var active = false
    private var claimed = false
    private var alternate = false
    private var sourceOpened = false
    private var sinkOpened = false
    private var receiver: AudioTest? = null
    private var thread: Thread? = null
    @Volatile private var stopRequested = false
    @Volatile private var failed = false
    @Volatile var moduleDetached = false; private set
    private var timedOut = false
    private var lastRead = 0L
    private var lastReadStartedPlaying = false
    private var trackAfter = 0L
    private val fmSource = source as? FmPcmSource
    internal var gapProbe: AudioGapProbe? = null // Set by a bench before play().
    private data class FmPause(
        val pcm: FmPcmDiagnostics, val trackAfter: Long?, val write: AudioWriteTiming?,
    )
    private data class PauseRecord(
        val gapMs: Long, val elapsedMs: Long, val context: String,
        val readNs: Long, val writeNs: Long, val otherNs: Long,
        val framesBeforeWrite: Long, val underruns: Int, val fm: FmPause?,
    )
    // A latest-wins slot is enough: diagnostics need the latest context, while
    // longPauses counts every violation. Replacing old records never blocks audio.
    private val pendingPause = AtomicReference<PauseRecord?>(null)
    private var playingSince: Long? = null
    private var lastPauseLog: Long? = null
    private var minimum = Long.MAX_VALUE
    private var notified = AudioState.Stopped

    fun play(): Boolean {
        if (active || !modulePresent()) return false
        active = true
        stopRequested = false
        failed = false
        moduleDetached = false
        lastRead = 0
        lastReadStartedPlaying = false
        playingSince = null
        lastPauseLog = null
        pendingPause.set(null)
        gapProbe?.reset()
        minimum = Long.MAX_VALUE
        safeLog("Audio start")
        publish(AudioCounters(state = AudioState.Starting))
        try {
            if (port != null) {
                claimed = true
                port.claim()
                alternate = true
                port.alt1()
            }
            focus?.let { onMain(it::start) }
            val factory = threadFactory
            if (factory == null) openAudio()
            else {
                thread = factory(Runnable {
                    try {
                        openAudio()
                        while (!stopRequested) readAudio()
                    } catch (_: Throwable) { failed = true }
                    finally { closeAudio() }
                }).also { it.start() }
            }
            return true
        } catch (_: Throwable) {
            finish(failed = true)
            return false
        }
    }

    private fun openAudio() {
        sourceOpened = true
        source.open()
        sinkOpened = true
        sink.open(source.channels)
        receiver = AudioTest(source, sink, nanoTime, gapProbe)
    }

    private fun readAudio() {
        val loop = checkNotNull(receiver)
        val now = nanoTime.asLong
        val sampledGap = lastReadStartedPlaying && loop.playing
        val gapNs = if (sampledGap) now - lastRead else 0
        val gap = gapNs / 1_000_000
        val measured = gapProbe?.nextRead(now, loop.playing, gap > 100)
        lastRead = now
        lastReadStartedPlaying = loop.playing
        if (loop.playing && playingSince == null) playingSince = now
        if (gap > 100) {
            snapshot = snapshot.copy(longPauses = snapshot.longPauses + 1)
            val context = try { pauseContext(now / 1_000_000) }
                catch (_: Throwable) { "контекст недоступен" }
            val fm = fmSource?.diagnostics()?.let { pcm ->
                val wrote = loop.framesBeforeWrite >= 0
                FmPause(pcm, trackAfter.takeIf { wrote }, if (wrote) sink.lastWriteTiming() else null)
            }
            measured?.pcm = fm?.pcm
            measured?.write = fm?.write
            pendingPause.set(PauseRecord(gap, (now - (playingSince ?: now)) / 1_000_000,
                context, loop.readNs, loop.writeNs, gapNs - loop.readNs - loop.writeNs,
                loop.framesBeforeWrite, snapshot.underruns, fm))
        }
        val count = try { loop.receive() } catch (stopped: AudioWriteStopped) {
            if (stopRequested) return
            throw stopped
        }
        val maxGap = maxOf(snapshot.maxReadGapMs, gap)
        if (count < 0) {
            moduleDetached = count == -19
            failed = !moduleDetached
            stopRequested = true
            return
        }
        if (stopRequested) return
        if (loop.playing) {
            gapProbe?.enter(Phase.BUFFER_AFTER, nanoTime.asLong)
            trackAfter = sink.bufferedFrames()
            minimum = minOf(minimum, loop.minBufferedFrames, trackAfter)
        }
        gapProbe?.enter(Phase.UNDERRUNS, nanoTime.asLong)
        val underruns = if (count > 0 || loop.playing) sink.underruns() else snapshot.underruns
        gapProbe?.enter(Phase.SNAPSHOT, nanoTime.asLong)
        snapshot = snapshot.copy(bytes = loop.bytes, badPackets = loop.badSeen,
            realignments = maxOf(loop.realigned, 0),
            underruns = underruns,
            state = if (loop.playing) AudioState.Playing else AudioState.Starting,
            maxReadGapMs = maxGap,
            hasReadGapSample = snapshot.hasReadGapSample || sampledGap,
            minBufferedFrames = minimum.takeUnless { it == Long.MAX_VALUE })
        gapProbe?.enter(Phase.LOOP_END, nanoTime.asLong)
    }

    /** Called only by the Module worker; no journal or UI callback runs on the audio thread. */
    fun receive() {
        if (!active || timedOut) return
        val running = thread
        if (running != null) {
            logPause()
            if (!running.isAlive) finish(detached = moduleDetached, failed = failed)
            else notifyState(snapshot)
            return
        }
        try {
            readAudio()
            logPause()
            if (stopRequested) finish(detached = moduleDetached, failed = failed)
            else publish(snapshot)
        } catch (_: Throwable) { finish(failed = true) }
    }

    private fun logPause() {
        val now = nanoTime.asLong
        if (lastPauseLog?.let { now - it < 1_000_000_000L } == true) return
        val pause = pendingPause.getAndSet(null) ?: return
        lastPauseLog = now
        val buffer = if (pause.framesBeforeWrite >= 0) "${pause.framesBeforeWrite} кадров" else "без записи"
        val fm = pause.fm?.let {
            val pcm = it.pcm
            val write = it.write?.let { timing ->
                " trackSizeAtOpen=${timing.trackSizeAtOpen} requested=${timing.requestedFrames} accepted=${timing.acceptedFrames}" +
                    " calls=${timing.calls} maxCallUs=${timing.maxCallUs} writeCpuUs=${timing.cpuUs}" +
                    " waitUs=${timing.waitUs} shortWrites=${timing.shortWrites} zeroWrites=${timing.zeroWrites}"
            }.orEmpty()
            ", SDR6 trackAfter=${it.trackAfter ?: "-"}$write" +
                " pcmAfterRead=${pcm.afterRead} pcmQueued=${pcm.queued} pcmDropped=${pcm.dropped}" +
                " iqBlocks=${pcm.iqBlocks} iqBytes=${pcm.iqBytes}"
        }.orEmpty()
        safeLog("audio pause: ${pause.gapMs} мс, с начала Playing ${pause.elapsedMs / 1000.0} с, ${pause.context}, " +
            "чтение=${pause.readNs / 1000} мкс, запись=${pause.writeNs / 1000} мкс, " +
            "остаток=${pause.otherNs / 1000} мкс, перед записью=$buffer, underrun=${pause.underruns}$fm")
    }

    fun acknowledgeDetach() { moduleDetached = false }

    fun onModuleDetached(): Boolean { moduleDetached = true; return finish(detached = true) }

    /** False means the shared descriptor must remain open, even if the thread exits later. */
    fun stop(): Boolean = finish()

    private fun closeAudio() {
        if (sourceOpened) try { source.close() } catch (_: Throwable) { failed = true }
        sourceOpened = false
        if (sinkOpened) try { sink.release() } catch (_: Throwable) { failed = true }
        sinkOpened = false
        receiver = null
    }

    private fun finish(detached: Boolean = moduleDetached, failed: Boolean = false): Boolean {
        if (timedOut) return false
        if (!active) return true
        stopRequested = true
        if (fmSource != null) sink.requestStop()
        val running = thread
        if (running != null) {
            try { running.join(2000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            if (running.isAlive) {
                timedOut = true
                safeLog("Audio stop timeout")
                publish(snapshot.copy(state = AudioState.Failed))
                focus?.let { onMain(it::stop) }
                return false
            }
            thread = null
        }
        active = false
        receiver?.stop = true
        receiver = null
        var cleanupFailed = failed || this.failed
        val releases = mutableListOf<() -> Unit>()
        focus?.let { releases.add { onMain(it::stop) } }
        if (sourceOpened) releases.add(source::close)
        if (port != null && alternate && !detached && !moduleDetached) releases.add(port::alt0)
        if (port != null && claimed) releases.add(port::release)
        if (sinkOpened) releases.add(sink::release)
        sourceOpened = false
        alternate = false
        claimed = false
        sinkOpened = false
        for (release in releases) {
            try { release() } catch (_: Throwable) { cleanupFailed = true }
        }
        if (cleanupFailed) safeLog("Audio error")
        safeLog("Audio stop")
        publish(snapshot.copy(state = if (cleanupFailed) AudioState.Failed else AudioState.Stopped))
        return true
    }

    private fun publish(next: AudioCounters) {
        snapshot = next
        notifyState(next)
    }

    private fun notifyState(next: AudioCounters) {
        if (notified != next.state) { notified = next.state; changed(next) }
    }

    private fun safeLog(event: String) {
        try { log.event(event) } catch (_: Exception) {
            // Journal failures must never prevent audio cleanup.
        }
    }
}
