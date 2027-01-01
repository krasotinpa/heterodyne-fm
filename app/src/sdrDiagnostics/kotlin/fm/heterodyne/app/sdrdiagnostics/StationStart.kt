package fm.heterodyne.app.sdrdiagnostics

import android.media.AudioTimestamp
import android.media.AudioTrack
import fm.heterodyne.app.audio.SdrAudioObserver
import fm.heterodyne.ui.contract.Admission
import fm.heterodyne.ui.contract.RadioAction

internal const val INTERVAL_SECONDS = 70L

/** One manual comparison. Only the diagnostic APK owns its clock and timer. */
internal class StationStart(
    private val pressed: Long?,
    private val ready: Long,
    private val timestamp: AudioTimestamp? = null,
    private val now: () -> Long = System::nanoTime,
) : SdrAudioObserver {
    // Focus requests run on the main looper. Export reads a complete snapshot.
    @Volatile private var decisions = emptyList<Pair<Long, Boolean>>()
    private var iqAt = 0L
    private var pcmAt = 0L
    private var prefillAt = 0L
    private var playAt = 0L
    private var lastZeroBegin = 0L
    private var firstAt = 0L
    private var firstFrame = 0L
    private var completedAt = 0L
    private var systemFrame = 0L
    private var systemNs = 0L
    private var nextProbe = 0L
    @Volatile private var remaining = -1 // Only the audio worker publishes progress.

    val secondsLeft: Int? get() = remaining.takeIf { it >= 0 }

    override fun focus(granted: Boolean) {
        decisions = decisions + (now() to granted)
    }

    override fun input(event: String, end: Long, a: Long, b: Long) {
        if (event == "usb_read" && a >= b && iqAt == 0L) iqAt = end
        if (event == "publish" && a > 0L && pcmAt == 0L) pcmAt = end
    }

    override fun written(end: Long, accepted: Long) {
        if (prefillAt == 0L && accepted >= 24_000L) prefillAt = end
    }

    override fun play() { playAt = now() }

    override fun position(track: AudioTrack?, begin: Long, end: Long, frame: Long) {
        if (playAt == 0L) return
        if (frame == 0L) {
            if (firstAt == 0L) lastZeroBegin = begin
            return
        }
        if (firstAt == 0L) {
            firstFrame = frame
            firstAt = end
        }
        val left = (INTERVAL_SECONDS - (frame - firstFrame) / 48_000L).coerceAtLeast(0L).toInt()
        if (completedAt == 0L && left == 0) completedAt = end
        remaining = left
        if (timestamp != null && track != null && systemNs == 0L && end >= nextProbe && end - firstAt < 2_000_000_000L) {
            nextProbe = end + 250_000_000L
            try {
                if (track.getTimestamp(timestamp)) systemTimestamp(timestamp.framePosition, timestamp.nanoTime)
            } catch (_: RuntimeException) {
                // A missing timestamp must never interrupt the station.
                nextProbe = Long.MAX_VALUE
            }
        }
    }

    fun systemTimestamp(frame: Long, ns: Long) {
        if (systemNs != 0L || frame <= 0L || ns <= 0L) return
        systemFrame = frame
        systemNs = ns
    }

    override fun report() = buildString {
        fun stage(name: String, time: Long?) {
            val value = time?.takeIf { it != 0L }
            val delta = if (value != null && pressed != null) (value - pressed) / 1e6 else null
            appendLine("timing $name ns=$value from_start_ms=$delta")
        }
        stage("start", pressed)
        stage("receiver_ready", ready)
        val focus = decisions
        if (focus.isEmpty()) stage("focus_unobserved", null)
        for ((time, granted) in focus) stage(if (granted) "focus_granted" else "focus_denied", time)
        stage("first_iq", iqAt)
        stage("first_pcm", pcmAt)
        stage("prefill", prefillAt)
        stage("play_call", playAt)
        stage("first_position", firstAt)
        stage("interval_complete", completedAt)
        val window = if (firstAt != 0L) firstAt - maxOf(playAt, lastZeroBegin) else null
        appendLine("first_frame=${firstFrame.takeIf { it > 0 }} observation_window_ns=$window")
        if (systemNs == 0L) appendLine("system_frame=null system_ns=null")
        else {
            // Derive the frame time on the same monotonic clock at the station's fixed PCM rate.
            val estimate = systemNs + (firstFrame - systemFrame) * 1_000_000L / 48L
            appendLine("system_frame=$systemFrame system_ns=$systemNs " +
                "first_frame_estimate_ns=$estimate observation_minus_estimate_ms=${(firstAt - estimate) / 1e6}")
        }
    }
}

/** The main looper can bind a press only during dispatch of that exact Start. */
internal class StartRequests(private val now: () -> Long = System::nanoTime) {
    private var pressed: Long? = null

    suspend fun dispatch(action: RadioAction, sdr: Boolean, send: suspend (RadioAction) -> Admission): Admission {
        if (action != RadioAction.Start || !sdr) return send(action)
        pressed = now()
        return try { send(action) } finally { pressed = null }
    }

    fun bind(ready: (Long?) -> SdrAudioObserver): SdrAudioObserver.Provider {
        val time = take()
        return SdrAudioObserver.Provider { ready(time) }
    }

    fun take() = pressed.also { pressed = null }
}
