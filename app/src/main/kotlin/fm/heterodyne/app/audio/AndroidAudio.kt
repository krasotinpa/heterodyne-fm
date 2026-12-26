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
    @Volatile private var stopWriteRequested = false
    private var bytesPerFrame = 4
    private var writtenFrames = 0L
    private var headWraps = 0L
    private var lastHead = 0L
    private var trackSizeAtOpen = 0
    private var requestedFrames = 0
    private var acceptedFrames = 0
    private var writeCalls = 0
    private var maxWriteCallUs = 0L
    private var writeCpuUs = -1L
    internal var writeWaitUs = 0L
        private set
    internal var writeZeroWrites = 0
        private set
    internal var writeShortWrites = 0
        private set
    private companion object {
        const val WRITE_RETRY_MS = 5L
        const val WRITE_PORTION_WAIT_LIMIT_NS = 2_000_000_000L
    }
    override fun open(channels: Int) {
        val mask = when (channels) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> error("Unsupported channel count: $channels")
        }
        bytesPerFrame = 2 * channels
        stopWriteRequested = false
        val minBuffer = AudioTrack.getMinBufferSize(AudioTest.RATE, mask,
            AudioFormat.ENCODING_PCM_16BIT)
        writtenFrames = 0
        headWraps = 0
        lastHead = 0
        writeCalls = 0
        writeWaitUs = 0
        writeZeroWrites = 0
        writeShortWrites = 0
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(AudioTest.RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
            .setBufferSizeInBytes(maxOf(minBuffer, AudioTest.RATE * bytesPerFrame)) // 1 s
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        val output = checkNotNull(track)
        if (channels == 1) trackSizeAtOpen = output.bufferSizeInFrames
        output.setVolume(volume)
    }
    override fun setVolume(volume: Float) { this.volume = volume; track?.setVolume(volume) }
    override fun requestStop() { stopWriteRequested = true }
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        val mono = bytesPerFrame == 2
        val cpuStart = if (mono) Debug.threadCpuTimeNanos() else -1
        val started = if (mono) System.nanoTime() else 0L
        var sent = 0
        var calls = 0
        var maxCallNs = 0L
        var waitedNs = 0L
        var zeroWrites = 0
        var shortWrites = 0
        while (sent < length) {
            val output = checkNotNull(track)
            val callStart = if (mono) System.nanoTime() else 0
            val count = if (mono) {
                if (stopWriteRequested) throw AudioWriteStopped(sent)
                // The mono SDR6 path never blocks inside an Android call: a near-full track
                // must not stall the next PCM read and overflow the 24 000-frame ring.
                val remaining = length - sent
                val accepted = output.write(bytes, offset + sent, remaining, AudioTrack.WRITE_NON_BLOCKING)
                check(accepted in 0..remaining && accepted % 2 == 0) { "AudioTrack write failed: $accepted" }
                if (accepted == 0) zeroWrites++ else if (accepted < remaining) shortWrites++
                accepted
            } else {
                val accepted = output.write(bytes, offset + sent, length - sent)
                check(accepted > 0) { "AudioTrack write failed" }
                accepted
            }
            if (mono) {
                maxCallNs = maxOf(maxCallNs, System.nanoTime() - callStart)
                calls++
            }
            sent += count
            writtenFrames += count / bytesPerFrame
            if (mono && sent < length) {
                if (stopWriteRequested) throw AudioWriteStopped(sent)
                val now = System.nanoTime()
                check(now - started < WRITE_PORTION_WAIT_LIMIT_NS) { "AudioTrack write timeout" }
                // IQ arrival unparks the PCM reader, but says nothing about space in AudioTrack.
                Thread.sleep(WRITE_RETRY_MS)
                waitedNs += System.nanoTime() - now
            }
        }
        if (mono) {
            val cpuEnd = Debug.threadCpuTimeNanos()
            requestedFrames = length / bytesPerFrame
            acceptedFrames = sent / bytesPerFrame
            writeCalls = calls
            maxWriteCallUs = maxCallNs / 1_000
            writeCpuUs = if (cpuStart >= 0 && cpuEnd >= cpuStart) (cpuEnd - cpuStart) / 1_000 else -1
            writeWaitUs = waitedNs / 1_000
            writeZeroWrites = zeroWrites
            writeShortWrites = shortWrites
        }
    }
    override fun lastWriteTiming(): AudioWriteTiming? = if (writeCalls == 0) null
        else AudioWriteTiming(trackSizeAtOpen, requestedFrames, acceptedFrames, writeCalls, maxWriteCallUs, writeCpuUs,
            waitUs = writeWaitUs, zeroWrites = writeZeroWrites, shortWrites = writeShortWrites)
    override fun play() { checkNotNull(track).play() }
    override fun bufferedFrames(): Long {
        val head = checkNotNull(track).playbackHeadPosition.toLong() and 0xffffffffL
        if (head < lastHead) headWraps += 1L shl 32
        lastHead = head
        return (writtenFrames - headWraps - head).coerceAtLeast(0)
    }
    override fun underruns() = checkNotNull(track).underrunCount
    override fun release() {
        val opened = track ?: return
        track = null
        try { opened.stop() } catch (_: IllegalStateException) {
            // A failed start can leave the track uninitialized.
        } finally { opened.release() }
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
