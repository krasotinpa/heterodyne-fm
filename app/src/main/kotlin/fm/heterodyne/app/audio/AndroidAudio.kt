package fm.heterodyne.app.audio

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Debug
import android.os.Handler
import android.os.Looper

/** Borrows the Module connection descriptor. All native calls run on the audio thread. */
class UsbIsoSource(private val descriptor: () -> Int) : AudioSource {
    private var owned = false
    override fun open() {
        val result = UsbIso.open(descriptor())
        owned = result != -16 // EBUSY belongs to another native session, as in G2.
        check(result >= 0) { "usbfs open failed" }
    }
    override fun read(out: ByteArray) = UsbIso.read(out)
    override fun badPackets() = UsbIso.badPackets()
    override fun close() {
        if (!owned) return
        owned = false
        UsbIso.close()
    }
}

/** AudioTrack configuration from G2, with application volume set to unity. */
class AudioTrackSink : AudioSink {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var volume = 1f
    private var bytesPerFrame = 4
    internal var sdrTrace: SdrAudioTrace? = null
    @Volatile internal var sdrStop = false
    internal val bufferFrames get() = trackSizeAtOpen
    internal val playbackPositionStarted get() = lastHead != 0L || headWraps != 0L
    private var writtenFrames = 0L
    private var headWraps = 0L
    private var lastHead = 0L
    private var trackSizeAtOpen = 0
    private var requestedFrames = 0
    private var acceptedFrames = 0
    private var writeCalls = 0
    private var maxWriteCallUs = 0L
    private var writeCpuUs = -1L
    override fun open(channels: Int) {
        val mask = when (channels) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> error("Unsupported channel count: $channels")
        }
        bytesPerFrame = 2 * channels
        sdrStop = false
        val minBuffer = AudioTrack.getMinBufferSize(AudioTest.RATE, mask,
            AudioFormat.ENCODING_PCM_16BIT)
        val oneSecond = AudioTest.RATE * bytesPerFrame
        val diagnostic = sdrTrace
        if (diagnostic != null) {
            check(minBuffer in 1..oneSecond) { "AudioTrack minimum is $minBuffer bytes; comparison requires 48000 mono frames" }
        }
        writtenFrames = 0
        headWraps = 0
        lastHead = 0
        writeCalls = 0
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(AudioTest.RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
            .setBufferSizeInBytes(maxOf(minBuffer, oneSecond))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        val output = checkNotNull(track)
        if (channels == 1) trackSizeAtOpen = output.bufferSizeInFrames
        if (diagnostic != null) {
            diagnostic.audio("track_open", System.nanoTime(), a = trackSizeAtOpen.toLong())
            check(trackSizeAtOpen == AudioTest.RATE) { "AudioTrack returned $trackSizeAtOpen frames; comparison requires 48000" }
        }
        output.setVolume(volume)
    }
    override fun setVolume(volume: Float) { this.volume = volume; track?.setVolume(volume) }
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        val trace = sdrTrace
        if (trace != null) {
            writeModeA(bytes, offset, length, trace)
            return
        }
        val measure = bytesPerFrame == 2
        val cpuStart = if (measure) Debug.threadCpuTimeNanos() else -1
        var sent = 0
        var calls = 0
        var maxCallNs = 0L
        while (sent < length) {
            val output = checkNotNull(track)
            val callStart = if (measure) System.nanoTime() else 0
            val count = output.write(bytes, offset + sent, length - sent)
            if (measure) {
                maxCallNs = maxOf(maxCallNs, System.nanoTime() - callStart)
                calls++
            }
            check(count > 0) { "AudioTrack write failed" }
            sent += count
            writtenFrames += count / bytesPerFrame
        }
        if (measure) {
            val cpuEnd = Debug.threadCpuTimeNanos()
            requestedFrames = length / bytesPerFrame
            acceptedFrames = sent / bytesPerFrame
            writeCalls = calls
            maxWriteCallUs = maxCallNs / 1_000
            writeCpuUs = if (cpuStart >= 0 && cpuEnd >= cpuStart) (cpuEnd - cpuStart) / 1_000 else -1
        }
    }
    override fun lastWriteTiming(): AudioWriteTiming? = if (writeCalls == 0) null
        else AudioWriteTiming(trackSizeAtOpen, requestedFrames, acceptedFrames, writeCalls, maxWriteCallUs, writeCpuUs)
    // Baseline A from 473c2de: each incomplete non-blocking mono write retries after 5 ms.
    private fun writeModeA(bytes: ByteArray, offset: Int, length: Int, trace: SdrAudioTrace) {
        val cpuStart = Debug.threadCpuTimeNanos()
        val started = System.nanoTime()
        var sent = 0
        var calls = 0
        var maxCallNs = 0L
        try {
            while (sent < length) {
                val begin = System.nanoTime()
                sent += writeSdrOnce(bytes, offset + sent, length - sent)
                maxCallNs = maxOf(maxCallNs, System.nanoTime() - begin)
                calls++
                if (sent < length) {
                    if (sdrStop) throw SdrWriteStopped()
                    val now = System.nanoTime()
                    check(now - started < 2_000_000_000L) { "AudioTrack write timeout" }
                    Thread.sleep(5)
                    trace.audio("write_wait", now, System.nanoTime(), now + 5_000_000L, (length - sent) / 2L)
                }
            }
        } finally {
            trace.pendingFrames = (length - sent) / 2
        }
        val cpuEnd = Debug.threadCpuTimeNanos()
        requestedFrames = length / 2
        acceptedFrames = sent / 2
        writeCalls = calls
        maxWriteCallUs = maxCallNs / 1_000
        writeCpuUs = if (cpuStart >= 0 && cpuEnd >= cpuStart) (cpuEnd - cpuStart) / 1_000 else -1
    }

    internal fun writeSdrOnce(bytes: ByteArray, offset: Int, length: Int): Int {
        if (sdrStop) throw SdrWriteStopped()
        val output = checkNotNull(track)
        val begin = System.nanoTime()
        val count = output.write(bytes, offset, length, AudioTrack.WRITE_NON_BLOCKING)
        sdrTrace?.audio("write", begin, System.nanoTime(), length / 2L, count.toLong(), writtenFrames)
        check(count in 0..length && count % 2 == 0) { "AudioTrack write failed: $count" }
        writtenFrames += count / 2
        sdrTrace?.acceptedFrames = writtenFrames
        return count
    }

    override fun play() {
        sdrTrace?.observer?.play()
        checkNotNull(track).play()
        sdrTrace?.playbackStarted()
    }
    override fun bufferedFrames(): Long {
        val trace = sdrTrace
        val begin = if (trace != null) System.nanoTime() else 0L
        val head = checkNotNull(track).playbackHeadPosition.toLong() and 0xffffffffL
        if (head < lastHead) headWraps += 1L shl 32
        lastHead = head
        val buffered = (writtenFrames - headWraps - head).coerceAtLeast(0)
        trace?.let {
            it.trackFrames = buffered
            val end = System.nanoTime()
            it.audio("track_depth", begin, end, buffered, headWraps + head, writtenFrames)
            it.position(track, begin, end, headWraps + head)
        }
        return buffered
    }
    override fun underruns() = checkNotNull(track).underrunCount.also { count ->
        sdrTrace?.let {
            if (it.underruns != count) it.audio("underrun", System.nanoTime(), a = count.toLong())
            it.underruns = count
        }
    }
    override fun release() {
        val opened = track ?: return
        try {
            if (sdrTrace != null) { bufferedFrames(); underruns() }
        } finally {
            track = null
            try { opened.stop() } catch (_: IllegalStateException) {
                // A failed start can leave the track uninitialized.
            } finally { opened.release() }
        }
    }
}

class AndroidAudioFocusManager(private val manager: AudioManager) : AudioFocusManager {
    private var request: AudioFocusRequest? = null

    override fun request(listener: (AudioFocusChange) -> Unit): Boolean {
        val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> listener(AudioFocusChange.Loss)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> listener(AudioFocusChange.Duck)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> listener(AudioFocusChange.Transient)
                    AudioManager.AUDIOFOCUS_GAIN -> listener(AudioFocusChange.Gain)
                }
            }, Handler(Looper.getMainLooper()))
            .build()
        request = next
        return manager.requestAudioFocus(next) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    override fun abandon() {
        val previous = request ?: return
        request = null
        manager.abandonAudioFocusRequest(previous)
    }
}

/** Главный поток играет готовый PCM. Второй AudioTrack не запрашивает фокус. */
class StaticTransitionTone(private val pcm: ShortArray = transitionTone()) : TransitionToneOutput {
    private companion object {
        const val FALLBACK_STOP_DELAY_MILLIS = 1000L
    }

    private var track: AudioTrack? = null
    private var completed: (() -> Unit)? = null
    private var fallback: Runnable? = null
    private val main = Handler(Looper.getMainLooper())

    override fun play(volume: Float, finished: () -> Unit) {
        stop()
        try {
            val next = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC).build()
            track = next
            completed = finished
            check(next.state != AudioTrack.STATE_UNINITIALIZED)
            check(next.write(pcm, 0, pcm.size) == pcm.size)
            next.setVolume(volume)
            next.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(track: AudioTrack) { if (this@StaticTransitionTone.track === track) stop() }
                override fun onPeriodicNotification(track: AudioTrack) {}
            }, main)
            check(next.setNotificationMarkerPosition(pcm.size) == AudioTrack.SUCCESS)
            next.play()
            val timeout = Runnable { if (track === next) stop() }
            fallback = timeout
            main.postDelayed(timeout, FALLBACK_STOP_DELAY_MILLIS)
        } catch (error: Exception) {
            completed = null
            stop()
            throw error
        }
    }

    override fun setVolume(volume: Float) { track?.setVolume(volume) }

    override fun stop() {
        fallback?.let { main.removeCallbacks(it) }
        fallback = null
        val previous = track
        val finished = completed
        track = null
        completed = null
        try {
            if (previous != null) {
                try { previous.stop() } catch (_: IllegalStateException) {
                    // Незавершённый запуск тоже требует освобождения AudioTrack.
                } finally { previous.release() }
            }
        } finally { finished?.invoke() }
    }
}
