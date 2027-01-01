package fm.heterodyne.app.sdr

import android.content.Context
import android.hardware.usb.UsbManager
import android.os.SystemClock
import fm.heterodyne.app.audio.AudioCounters
import fm.heterodyne.app.audio.FmMonoDemodulator
import fm.heterodyne.app.audio.SdrAudioTrace
import fm.heterodyne.app.audio.TunedFmIqInput
import fm.heterodyne.app.module.*
import fm.heterodyne.app.receiver.*
import fm.heterodyne.app.quality.SdrReceptionQuality
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The adapter worker owns permission and tuning. The IQ worker serializes each read with tuning
 * and releases the session on exit. Detach must be able to revoke native access during either call.
 */
internal class SdrReceiver(
    private val usb: SdrBackend,
    private val log: (String) -> Unit,
    private val clock: () -> Long,
    private val stopWaitMillis: Long = 1200,
) : Receiver, TunedFmIqInput {
    constructor(context: Context, log: (String) -> Unit) : this(
        AndroidSdrBackend(context.getSystemService(UsbManager::class.java)), log, SystemClock::elapsedRealtime)

    override val kind = SdrProfile.kind
    override val capabilities = ReceiverCapabilities(false, false, false, false, false, fmQuality = true)
    private val quality = SdrReceptionQuality(clock)
    override val reception get() = if (!stopping && state == ConnectionState.Observing)
        quality.reading(tuningEpoch) else null
    override val audioCounters = AudioCounters()
    override val returnProbe = null
    override var stationRevision = 0L
        private set
    @Volatile override var tuningEpoch = 0L
        private set

    private class Binding(val id: String) {
        val attached = AtomicBoolean(true)
        var phase = ConnectionState.DeviceFound
    }

    @Volatile private var binding: Binding? = null
    private var token = 0L
    private var confirmed: TuneTarget? = null
    private var pause: CommandPause? = null
    private val io = ReentrantLock(true)
    private var measurement: SdrIqObserver? = null // Serialized with tuning, reads and release by io.
    @Volatile private var opened = false
    @Volatile private var capture: Thread? = null
    @Volatile private var stopping = false
    var audioTrace: SdrAudioTrace? = null // Set before startTunedIq; receive keeps its own session.
    override val state get() = binding?.takeIf { it.attached.get() }?.phase ?: ConnectionState.Disconnected
    override val transitionState get() = snapshot.state
    override val snapshot get(): TransitionSnapshot {
        val delay = pause?.takeIf { clock() - it.publishedAtMillis < it.durationMillis }
        val transition = when {
            state != ConnectionState.Observing -> TransitionState.Disconnected
            delay != null -> TransitionState.CommandPause
            else -> TransitionState.Idle
        }
        return TransitionSnapshot(transition, null, confirmed, delay)
    }

    private fun event(text: String) {
        try { log(text) } catch (_: Exception) { /* Diagnostics cannot block cleanup. */ }
    }

    override fun found(device: DeviceProfile) {
        require(device.kind == kind)
        if (binding != null) return
        binding = Binding(device.deviceId)
        event("USB bound")
    }

    // Also called directly from the detach broadcast, without waiting for a synchronous USB call.
    fun detached(deviceId: String? = null) {
        binding?.takeIf { deviceId == null || it.id == deviceId }?.attached?.set(false)
    }

    override fun requestPermission(): Long? {
        if (state != ConnectionState.DeviceFound) return null
        binding?.phase = ConnectionState.PermissionPending
        event("USB permission requested")
        return ++token
    }

    override fun permissionResult(request: Long, granted: Boolean) {
        if (request != token || state != ConnectionState.PermissionPending) return
        val device = checkNotNull(binding)
        if (!granted) {
            device.phase = ConnectionState.DeviceFound
            event("USB permission denied")
        } else if (current(device)) {
            device.phase = ConnectionState.Observing
            event("USB permission granted")
        } else detached()
    }

    private fun current(device: Binding) = try {
        device.attached.get() && usb.current(device.id) && device.attached.get()
    } catch (_: Exception) { false }

    // R25 probes the current attachment and permission without opening or writing to USB.
    override fun checkConnection(): TuneResult {
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (!current(checkNotNull(binding))) return fault()
        stationRevision++
        return TuneResult.Sent
    }

    override fun select(nextBand: Band, frequencyKhz: Int, bandSettleMillis: Long, signal: Boolean): TuneResult =
        select(nextBand, frequencyKhz, null, null, null)

    internal fun observeTune(frequencyKhz: Int, valid: () -> Boolean, observer: SdrIqObserver?, sourceKhz: Int): TuneResult =
        select(Band.FM, frequencyKhz, observer, valid, sourceKhz)

    private fun select(nextBand: Band, frequencyKhz: Int, observer: SdrIqObserver?, valid: (() -> Boolean)?,
                       requiredSourceKhz: Int?): TuneResult {
        if (!isSelectableFrequency(nextBand, frequencyKhz)) return TuneResult.InvalidFrequency
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (stopping) return TuneResult.IncompatibleState
        return io.withLock {
            val device = checkNotNull(binding)
            if (stopping) return TuneResult.IncompatibleState
            val sourceKhz = confirmed?.frequencyKhz
            if (valid != null && (!opened || capture?.isAlive != true || sourceKhz == null ||
                    sourceKhz != requiredSourceKhz || !valid()))
                return TuneResult.IncompatibleState
            if (!current(device)) return fault()
            if (valid?.invoke() == false) return TuneResult.IncompatibleState
            endMeasurement(SdrIqEnd.Retuned)
            val started = observer?.let { clock() }
            val success = try {
                if (opened) usb.tune(frequencyKhz)
                else usb.open(device.id, frequencyKhz, device.attached).also { opened = it }
            } catch (_: Exception) { false } catch (_: LinkageError) { false }
            if (!success || !device.attached.get()) return fault()
            confirmed = TuneTarget(Band.FM, frequencyKhz)
            tuningEpoch++
            stationRevision++
            if (observer != null) {
                try {
                    observer.tuned(SdrIqTune(checkNotNull(sourceKhz), frequencyKhz, checkNotNull(started), clock(), tuningEpoch))
                    measurement = observer
                } catch (_: Exception) { event("IQ observer unavailable") }
            }
            event("FM khz=$frequencyKhz epoch=$tuningEpoch")
            TuneResult.Sent
        }
    }

    private fun endMeasurement(reason: SdrIqEnd, expected: Long? = null, actual: Long? = null) {
        val active = measurement ?: return
        measurement = null
        try { active.ended(reason, clock(), expected, actual) }
        catch (_: Exception) { event("IQ observer unavailable") }
    }

    private fun fault(): TuneResult {
        detached()
        event("USB session failed")
        if (capture == null) release()
        return TuneResult.TransportError
    }

    override fun step(direction: Direction): TuneResult {
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (snapshot.pause != null) return TuneResult.RateLimited
        val khz = confirmed?.frequencyKhz ?: 90300
        val next = when (direction) {
            Direction.Up -> if (khz == 108000) 87500 else khz + 100
            Direction.Down -> if (khz == 87500) 108000 else khz - 100
        }
        val result = select(Band.FM, next)
        if (result == TuneResult.Sent) pause = CommandPause(PauseKind.Step, direction, 500, 500, clock())
        return result
    }

    override fun seek(direction: Direction) = TuneResult.IncompatibleState
    override fun switchBand() = TuneResult.IncompatibleState
    override fun cancelSelection() { if (capture == null) stopAudio() }

    // The adapter calls this on its worker before starting the AudioTrack thread.
    fun preparePlayback(fallbackKhz: Int): Boolean {
        if (state != ConnectionState.Observing || stopping) return false
        if (!opened) return select(Band.FM, confirmed?.frequencyKhz ?: fallbackKhz) == TuneResult.Sent
        if (current(checkNotNull(binding))) return true
        fault()
        return false
    }

    override fun playAudio() = false // MonoFmReceiver owns AudioPlayback.
    override fun stopAudio() = try { stopIq(); true } catch (_: IllegalStateException) { false }

    @Synchronized
    override fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit) {
        require(sampleRate == FmMonoDemodulator.IQ_RATE)
        check(capture == null)
        if (!opened || state != ConnectionState.Observing) { failed(); return }
        val trace = audioTrace
        capture = Thread({ receive(samples, failed, trace) }, "SDR6-IQ").also { it.start() }
    }

    private fun receive(samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit, trace: SdrAudioTrace?) {
        val data = ByteArray(16384)
        var blocks = 0L
        var expected = 0L
        var lost = 0L
        var errors = 0L
        try {
            while (!stopping && state == ConnectionState.Observing) {
                io.withLock {
                    if (stopping || state != ConnectionState.Observing) return@withLock
                    val begin = if (trace != null) System.nanoTime() else 0L
                    val sequence = usb.read(data)
                    trace?.iq("usb_read", begin, System.nanoTime(), sequence, expected, data.size.toLong())
                    if (sequence < expected) {
                        errors++
                        detached()
                    } else if (!stopping && state == ConnectionState.Observing) {
                        if (sequence > expected) {
                            lost += sequence - expected
                            tuningEpoch++
                            endMeasurement(SdrIqEnd.SequenceGap, expected, sequence)
                        }
                        expected = sequence + 1
                        measurement?.let { active ->
                            try { if (!active.samples(sequence, clock(), data)) measurement = null }
                            catch (_: Exception) { endMeasurement(SdrIqEnd.Stopped) }
                        }
                        samples(tuningEpoch, data, data.size)
                        try { quality.accept(tuningEpoch, data) }
                        catch (_: Exception) { quality.end() }
                        blocks++
                    }
                }
            }
        } catch (_: Exception) {
            detached()
            errors++
        } finally {
            try {
                quality.end()
                if (!stopping) failed()
            } finally {
                trace?.iq("iq_end", System.nanoTime(), a = blocks, b = lost, c = errors)
                event("IQ blocks=$blocks lostBlocks=$lost readErrors=$errors")
                io.withLock {
                    endMeasurement(if (state == ConnectionState.Observing) SdrIqEnd.Stopped else SdrIqEnd.UsbFailure)
                    release()
                }
            }
        }
    }

    private fun release() {
        if (!opened) return
        opened = false
        val connected = binding?.let(::current) == true
        val ok = try { usb.close(connected) } catch (_: Exception) { false }
        if (!connected || !ok) detached()
        event("USB close connected=$connected ok=$ok")
    }

    @Synchronized
    override fun stopIq() {
        stopping = true
        // A cancelled start can leave an open handle without an IQ worker. Native shutdown
        // can exceed the audio stop budget, so a retry must wait on the same thread.
        if (capture == null && opened) {
            capture = Thread({ io.withLock { release() } }, "SDR6-close").also { it.start() }
        }
        capture?.let { worker ->
            try { worker.join(stopWaitMillis) }
            catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            check(!worker.isAlive) { "IQ stop timeout" }
        }
        capture = null
        stopping = false
    }

    override fun close() {
        if (!stopAudio()) return
        binding = null
        confirmed = null
        pause = null
    }
}
