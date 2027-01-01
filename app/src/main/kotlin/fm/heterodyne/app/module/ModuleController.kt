package fm.heterodyne.app.module

import fm.heterodyne.app.Journal
import fm.heterodyne.app.audio.AudioCounters
import fm.heterodyne.app.receiver.CommandPause
import fm.heterodyne.app.receiver.PauseKind
import fm.heterodyne.app.receiver.ConnectionProbe
import fm.heterodyne.app.receiver.Receiver
import fm.heterodyne.app.receiver.ReceiverKind
import fm.heterodyne.app.receiver.ReceiverReception

enum class Band { AM, FM, DAB }
fun isSelectableFrequency(band: Band, frequencyKhz: Int): Boolean =
    band == Band.FM && frequencyKhz in 87500..108000 && (frequencyKhz - 87500) % 100 == 0

enum class TuneResult { Sent, InvalidFrequency, NotConnected, BandNotFM, IncompatibleState, RateLimited, TransportError }

enum class TransitionState { Idle, Waiting, Unconfirmed, Unresponsive, Disconnected, CommandPause, Seeking, SeekIncomplete }
data class TuneTarget(val band: Band, val frequencyKhz: Int)
data class TransitionSnapshot(val state: TransitionState, val target: TuneTarget?, val confirmed: TuneTarget?, val pause: CommandPause? = null) {
    val banner: String? get() = when (state) {
        TransitionState.Unconfirmed -> "Нет ответа от Модуля"
        TransitionState.Unresponsive -> "Модуль не отвечает, переподключите USB"
        TransitionState.Disconnected -> "Модуль отключён"
        TransitionState.Seeking -> "идёт поиск…"
        TransitionState.SeekIncomplete -> "Поиск не завершён"
        else -> null
    }
}
enum class Direction { Up, Down }
fun Direction.arrow() = if (this == Direction.Up) "▶" else "◀"

private const val STEP_PAUSE_MILLIS = 500L

class TransportFailure(val errno: Int) : java.io.IOException()

enum class ConnectionState { Disconnected, DeviceFound, PermissionPending, Open, Observing }

internal data class ModuleRxFrame(val bytes: ByteArray, val elapsedMillis: Long, val utcMillis: Long,
                                  val mode: Band?, val confirmed: TuneTarget?, val transitioning: Boolean)
internal enum class ModuleRxEnd { Retuned, UsbFailure }
internal interface ModuleRxObserver {
    fun frame(frame: ModuleRxFrame)
    fun interrupted(reason: ModuleRxEnd)
}

/** Single owner: the Android adapter serializes all calls on its worker. No radio TX queue exists. */
class ModuleController(
    private val transport: UsbTransport,
    private val log: Journal,
    private val stationChanged: (Band, Int?) -> Unit = { _, _ -> },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val transitionObserved: (TransitionSnapshot) -> Unit = {},
    private val transitionChanged: (TransitionState) -> Unit = {},
    private val frameObserved: (String, ByteArray) -> Unit = { _, _ -> },
    private val seekLimitMillis: () -> Long = { 20000L },
    private val seekPaused: (Long) -> Unit = {},
    private val transitionStarted: (Boolean) -> Unit = {},
    private val transitionConfirmed: () -> Unit = {},
    private val transitionCommandSent: (Long) -> Unit = {},
    private val deferredFailure: (TuneResult) -> Unit = {},
    private val beforeTick: () -> Unit = {},
    private val moduleReturning: () -> Unit = {},
    private val onReadAudioCounters: () -> AudioCounters = { AudioCounters() },
    private val onStartAudio: () -> Boolean = { false },
    private val onStopAudio: () -> Boolean = { true },
    private val changed: (ConnectionState) -> Unit = {},
) : Receiver {
    override val kind = ReceiverKind.Module
    override val capabilities = fm.heterodyne.app.receiver.moduleCapabilities
    override val audioCounters get() = onReadAudioCounters()
    override fun playAudio() = onStartAudio()
    override fun stopAudio() = onStopAudio()
    private var band: Band? = null
    @Volatile private var lastTx: Pair<Int, Long>? = null
    private var lastSend: Long? = null
    private var sequence = 0
    @Volatile override var transitionState = TransitionState.Disconnected; private set
    var target: TuneTarget? = null; private set
    private var confirmed: TuneTarget? = null
    override var stationRevision = 0L; private set
    private data class Measurement(val valid: () -> Boolean, val observer: ModuleRxObserver)
    private var measurement: Measurement? = null

    // A measurement is an explicit FM tune. Never leave a deferred target on refusal.
    internal fun measureTune(khz: Int, sourceKhz: Int, valid: () -> Boolean,
                             observer: ModuleRxObserver?): TuneResult {
        if (!isSelectableFrequency(Band.FM, khz) || khz == sourceKhz) return TuneResult.InvalidFrequency
        if (state != ConnectionState.Observing || confirmed != TuneTarget(Band.FM, sourceKhz) || band != Band.FM)
            return TuneResult.IncompatibleState
        if (target != null || started != null || stepStarted != null || seeking != null || checking ||
            lastSend?.let { clock() - it < 1000 } == true) return TuneResult.RateLimited
        if (!valid()) return TuneResult.IncompatibleState
        val result = selectFm(khz, bandSettleMillis = 0, signal = true, valid = valid)
        if (result == TuneResult.Sent) measurement = observer?.let { Measurement(valid, it) }
        return result
    }
    private var actionPause: CommandPause? = null
    private var actionPauseUntil = 0L
    private var seekCommandPause: CommandPause? = null
    private var publishedSnapshot = TransitionSnapshot(TransitionState.Disconnected, null, null)
    override val snapshot get() = publishedSnapshot
    private fun publish() {
        val now = clock()
        val pause = actionPause?.copy(remainingMillis = (actionPauseUntil - now).coerceAtLeast(0), publishedAtMillis = now)
        val next = TransitionSnapshot(transitionState, target, confirmed, pause)
        // Time alone is not a change. The UI owns the countdown between publications.
        if (next.copy(pause = pause?.copy(remainingMillis = 0, publishedAtMillis = 0)) ==
            publishedSnapshot.copy(pause = publishedSnapshot.pause?.copy(remainingMillis = 0, publishedAtMillis = 0))) return
        publishedSnapshot = next
        transitionObserved(next)
    }
    private var started: Long? = null
    private var checking = false
    private var bandReply: Band? = null
    private var selected = false
    private var signalDispatched = false
    private var lastBand: Long? = null
    private var bandSettleMillis = 0L
    private var selectNotBefore = 0L
    private var stepStarted: Long? = null
    private var lastStep: Long? = null
    private var lastSeek: Long? = null
    private var pauseUntil = 0L
    private var seekPause = 0L
    private var seeking: Long? = null
    private var seekReply: Long? = null
    private var activeSeekLimit = 20000L
    private var lastCheck: Long? = null
    override var returnProbe: ConnectionProbe? = null; private set
    private var returning = false
    private var probeNeeded = false
    private fun radio(next: TransitionState) {
        if (transitionState == next) return
        transitionState = next
        safeLog("R26 $next")
        transitionChanged(next)
        publish()
    }
    private fun clearAction() {
        target = null; started = null; checking = false; bandReply = null; selected = false
        seeking = null; seekReply = null; stepStarted = null
        selectNotBefore = 0L; bandSettleMillis = 0L
    }
    /** The adapter calls this on its serialized worker, including during idle reads. */
    fun tick() {
        if (measurement?.valid?.invoke() == false) measurement = null
        beforeTick()
        advance(true)
        if (actionPause != null && clock() >= actionPauseUntil && seeking == null) {
            actionPause = seekCommandPause?.takeIf { clock() < (lastSeek ?: 0) + it.durationMillis }
            actionPauseUntil = (lastSeek ?: 0) + (actionPause?.durationMillis ?: 0)
        }
        publish()
        if (probeNeeded) tryCheckConnection()
    }

    private fun advance(dispatchPending: Boolean) {
        val now = clock()
        expireReception(now)
        val seekStart = seeking
        if (seekStart != null) {
            if (now - seekStart >= activeSeekLimit) {
                clearAction(); radio(TransitionState.SeekIncomplete)
            } else if (seekReply?.let { now - it >= 300 } == true) {
                clearAction(); radio(TransitionState.Idle)
            }
            return
        }
        if (stepStarted?.let { now - it >= 3000 } == true) {
            clearAction(); radio(TransitionState.Unconfirmed); return
        }
        if (stepStarted?.let { now - it > 300 } == true) radio(TransitionState.Waiting)
        val start = started
        if (start != null && now - start >= 3000) {
            val failedCheck = checking
            clearAction()
            radio(if (failedCheck) TransitionState.Unresponsive else TransitionState.Unconfirmed)
            return
        }
        if (start != null && now - start > 300) radio(TransitionState.Waiting)
        if (dispatchPending && target != null) {
            val outcome = dispatch()
            if (outcome == TuneResult.IncompatibleState || outcome == TuneResult.TransportError) deferredFailure(outcome)
        }
        if (transitionState == TransitionState.CommandPause && now >= pauseUntil)
            radio(TransitionState.Idle)
    }

    // Step publishes CommandPause before sending, with no explicit target frequency.
    override val reception get() = if (stepStarted == null) latestSignal else null
    private var latestSignal: ReceiverReception? = null
    private var penultimateRaw: Int? = null
    private var signalConfirmed = false
    private fun clearReception() {
        latestSignal = null
        penultimateRaw = null
    }

    private fun expireReception(now: Long) {
        latestSignal?.let { if (it.ageMillis(now) == null) clearReception() }
    }

    private fun updateSignal(raw: Int) {
        val now = clock()
        expireReception(now)
        val last = latestSignal?.rawByte7
        val previous = penultimateRaw
        val median = if (previous != null && last != null)
            raw.coerceIn(minOf(previous, last), maxOf(previous, last)) else raw
        penultimateRaw = last
        val level = when (median) {
            0 -> 0
            1 -> 2
            in 2..6 -> median + 2
            in 7..9 -> 9
            else -> 10
        }
        // The common deadline is exclusive. A sample aged exactly 5,000 ms is still valid.
        latestSignal = ReceiverReception(level, null, now, now + 5_001, rawByte7 = raw)
    }

    private val decoder = FrameDecoder { frame ->
        if (transitionState == TransitionState.Unconfirmed || transitionState == TransitionState.Unresponsive)
            radio(TransitionState.Idle)
        if (checking) { checking = false; started = null; radio(TransitionState.Idle) }
        if (frame[5].toInt() == 0x22) {
            stepStarted = null
            val b6 = frame[6].toInt() and 0xff
            val cid = ((b6 and 0x0f) shl 8) or (frame[7].toInt() and 0xff)
            band = when ((b6 shr 5) and 3) { 0 -> Band.AM; 1 -> Band.FM; else -> Band.DAB }
            if (bandReply == band) {
                bandReply = null
                if (target == null) { started = null; radio(TransitionState.Idle) }
            }
            if (seeking != null) seekReply = clock()
            val station = actualStation(band, cid)
            if (confirmed != station) clearReception()
            confirmed = station
            if (station != null) stationRevision++
            val goal = target
            val actual = station?.frequencyKhz
            if (selected && goal != null && goal.band == band && goal.frequencyKhz == actual) {
                clearAction(); radio(TransitionState.Idle)
                transitionConfirmed()
            } else if (goal == null && seeking == null) {
                started = null
                if (transitionState != TransitionState.SeekIncomplete) radio(TransitionState.Idle)
            }
            // An unsent target can be discarded. Keep this FM confirmation, but wait to sample until target clears.
            signalConfirmed = station?.band == Band.FM && !selected
            publish()
            when (band) {
                Band.FM -> if (cid <= 205) stationChanged(Band.FM, 87500 + 100 * cid)
                Band.AM -> stationChanged(Band.AM, 522 + 9 * cid)
                Band.DAB -> stationChanged(Band.DAB, null)
                null -> Unit
            }
        }
        if (signalConfirmed && target == null && seeking == null &&
            frame.size == 16 && frame[5].toInt() == 0x24 && frame[6].toInt() == 0) {
            updateSignal(frame[7].toInt() and 0xff)
        }
        measurement?.let { active ->
            if (!active.valid()) measurement = null
            else try {
                active.observer.frame(ModuleRxFrame(frame, clock(), System.currentTimeMillis(), band, confirmed,
                    target != null || stepStarted != null || seeking != null || checking))
            } catch (_: Exception) {
                // Diagnostic observation cannot interrupt reception or request USB cleanup.
                measurement = null
            }
        }
    }

    private fun actualStation(band: Band?, cid: Int): TuneTarget? = when (band) {
        Band.FM -> if (cid <= 205) TuneTarget(Band.FM, 87500 + 100 * cid) else null
        Band.AM -> TuneTarget(Band.AM, 522 + 9 * cid)
        else -> null
    }

    /** A transition always selects FM, including a receiver connected in AM. */
    fun tune(frequencyKhz: Int): TuneResult {
        if (frequencyKhz !in 87500..108000 || (frequencyKhz - 87500) % 100 != 0) return TuneResult.InvalidFrequency
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        return select(Band.FM, frequencyKhz)
    }

    /** Extra BAND settling is used only by launch autostart; the R26 deadline remains shared. */
    override fun select(nextBand: Band, frequencyKhz: Int, bandSettleMillis: Long, signal: Boolean): TuneResult {
        if (!isSelectableFrequency(nextBand, frequencyKhz)) return TuneResult.InvalidFrequency
        return selectFm(frequencyKhz, bandSettleMillis, signal)
    }

    private fun selectFm(frequencyKhz: Int, bandSettleMillis: Long, signal: Boolean, valid: () -> Boolean = { true }): TuneResult {
        advance(false)
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (band == null || band == Band.DAB) return TuneResult.BandNotFM
        if (seeking != null || checking || stepStarted != null) return TuneResult.RateLimited
        if (bandReply == null) {
            started = null
            radio(TransitionState.Idle)
        }
        this.bandSettleMillis = bandSettleMillis
        if (target == null) transitionStarted(signal)
        signalDispatched = false
        target = TuneTarget(Band.FM, frequencyKhz)
        publish()
        selected = false
        return dispatch(valid)
    }
    /** Discard unsent work when the user cancels launch autostart. Sent BAND cannot be undone. */
    override fun cancelSelection() {
        val outstandingBand = bandReply
        val bandStarted = started
        clearAction()
        if (outstandingBand != null) { bandReply = outstandingBand; started = bandStarted }
        if (state == ConnectionState.Observing) radio(TransitionState.Idle)
        publish()
    }

    /** Retain the reply/deadline for a command already on the wire. */
    fun discardUnsentTarget() {
        if (target != null && !selected) cancelSelection()
    }

    private fun dispatch(valid: () -> Boolean = { true }): TuneResult {
        val goal = target ?: return TuneResult.RateLimited
        if (selected || bandReply != null) return TuneResult.RateLimited
        val now = clock()
        if (band != goal.band) {
            if (band != Band.AM) {
                cancelSelection()
                return TuneResult.IncompatibleState
            }
            if (lastBand?.let { now - it < 2000 } == true) return TuneResult.RateLimited
            if (started == null) started = now
            lastBand = now
            selectNotBefore = now + bandSettleMillis
            bandReply = Band.FM
            val result = send(0x84)
            if (result == TuneResult.Sent) notifyTransitionSend(now)
            return result
        }
        if (now < selectNotBefore) return TuneResult.RateLimited
        if (lastSend?.let { now - it < 1000 } == true) return TuneResult.RateLimited
        if (!valid()) {
            cancelSelection()
            return TuneResult.IncompatibleState
        }
        val cid = (goal.frequencyKhz - 87500) / 100
        if (started == null) started = now
        lastSend = now
        selected = true
        val result = send(0x82, 0x20, cid, 0, cid)
        if (result == TuneResult.Sent) notifyTransitionSend(now)
        return result
    }
    private fun notifyTransitionSend(now: Long) {
        if (signalDispatched) return
        signalDispatched = true
        transitionCommandSent(now)
    }
    fun reselectCurrent(): TuneResult {
        val station = confirmed?.takeIf { band == Band.FM && it.band == Band.FM } ?: return TuneResult.BandNotFM
        if (target != null || lastSend?.let { clock() - it < 1000 } == true) return TuneResult.RateLimited
        return select(Band.FM, station.frequencyKhz)
    }

    override fun switchBand(): TuneResult {
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (band != Band.AM) return TuneResult.BandNotFM
        if (started != null || stepStarted != null || seeking != null || target != null ||
            lastBand?.let { clock() - it < 2000 } == true) return TuneResult.RateLimited
        lastBand = clock()
        started = clock()
        bandReply = Band.FM
        return send(0x84)
    }

    override fun step(direction: Direction): TuneResult {
        tick()
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (band != Band.FM) return TuneResult.BandNotFM
        if (stepStarted != null || started != null || seeking != null || target != null || lastStep?.let { clock() - it < STEP_PAUSE_MILLIS } == true) {
            if (started == null && seeking == null) radio(TransitionState.CommandPause)
            return TuneResult.RateLimited
        }
        actionPause = CommandPause(PauseKind.Step, direction, STEP_PAUSE_MILLIS, STEP_PAUSE_MILLIS)
        actionPauseUntil = clock() + STEP_PAUSE_MILLIS
        stepStarted = clock()
        lastStep = clock()
        pauseUntil = clock() + STEP_PAUSE_MILLIS
        radio(TransitionState.CommandPause)
        publish()
        return send(if (direction == Direction.Up) 0x89 else 0x88)
    }
    override fun seek(direction: Direction): TuneResult {
        tick()
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (band != Band.FM) return TuneResult.BandNotFM
        if (stepStarted != null || started != null || seeking != null || target != null) return TuneResult.RateLimited
        if (lastSeek?.let { clock() - it < seekPause } == true) {
            pauseUntil = checkNotNull(lastSeek) + seekPause
            seekPaused(pauseUntil - clock())
            radio(TransitionState.CommandPause)
            return TuneResult.RateLimited
        }
        stepStarted = null
        lastSeek = clock(); seekPause = 5000
        activeSeekLimit = seekLimitMillis()
        actionPause = CommandPause(PauseKind.Seek, direction, seekPause, seekPause)
        seekCommandPause = actionPause
        actionPauseUntil = clock() + seekPause
        seeking = clock(); seekReply = null
        radio(TransitionState.Seeking)
        return send(if (direction == Direction.Up) 0x87 else 0x86)
    }
    override fun checkConnection(): TuneResult {
        tick()
        return tryCheckConnection()
    }
    private fun tryCheckConnection(): TuneResult {
        if (state != ConnectionState.Observing) return TuneResult.NotConnected
        if (stepStarted != null || started != null || seeking != null || target != null || lastCheck?.let { clock() - it < 10000 } == true)
            return TuneResult.RateLimited
        stepStarted = null
        // Consume the return obligation at send time; a timeout must not retry it.
        val returnProbe = probeNeeded
        probeNeeded = false
        val sentAt = clock()
        lastCheck = sentAt; checking = true; started = sentAt
        val result = send(0x85, 7, tuningChange = false)
        if (returnProbe && result == TuneResult.Sent) this.returnProbe = ConnectionProbe(sentAt, stationRevision)
        return result
    }
    /** Called by the audio thread: only volatile reads, no locks or Journal calls. */
    fun pauseContext(nowMs: Long): String {
        val tx = lastTx
        val command = if (tx == null) "команд не было"
            else "последняя команда 0x${tx.first.toString(16).padStart(2, '0')} ${nowMs - tx.second} мс назад"
        return "$command, состояние $transitionState"
    }

    private fun send(vararg payload: Int, tuningChange: Boolean = true): TuneResult {
        if (tuningChange) interruptMeasurement(ModuleRxEnd.Retuned)
        // Host SEQ starts at 1 and wraps FF -> 00; RX SEQ is independent.
        sequence = (sequence + 1) and 0xff
        val body = byteArrayOf(0x80.toByte()) + payload.map { it.toByte() }.toByteArray()
        val frame = byteArrayOf(0xfa.toByte(), 0x55, sequence.toByte(), 0, (body.size + 1).toByte()) +
            body + (-body.sumOf { it.toInt() and 255 }).toByte()
        return try {
            observeFrame("TX", frame)
            safeLog { log.tx(frame) }
            lastTx = payload[0] to clock()
            transport.send(frame); TuneResult.Sent
        } catch (failure: Exception) { error((failure as? TransportFailure)?.errno); TuneResult.TransportError }
    }

    fun receive() {
        if (state != ConnectionState.Observing) return
        tick()
        try {
            val chunk = transport.receive()
            if (chunk.isNotEmpty()) {
                observeFrame("RX", chunk)
                safeLog { log.rx(chunk) }
                decoder.accept(chunk)
                tick()
            }
        } catch (failure: Exception) { error((failure as? TransportFailure)?.errno) }
    }

    override var state = ConnectionState.Disconnected; private set
    private var profile: DeviceProfile? = null
    private var generation = 0L
    private var pending: Long? = null
    val pendingCount get() = if (pending == null) 0 else 1
    val deviceId get() = profile?.deviceId

    private fun observeFrame(direction: String, bytes: ByteArray) {
        try { frameObserved(direction, bytes.copyOf()) } catch (_: Exception) { /* Passive observer. */ }
    }

    private fun interruptMeasurement(reason: ModuleRxEnd) {
        signalConfirmed = false
        clearReception()
        val active = measurement ?: return
        measurement = null
        try { active.observer.interrupted(reason) } catch (_: Exception) { /* Passive observer. */ }
    }

    private fun safeLog(event: String) = safeLog { log.event(event) }
    private fun safeLog(write: () -> Unit) {
        try { write() } catch (_: Exception) {
            // Journal failures must never prevent USB cleanup or state changes.
        }
    }

    private fun transition(next: ConnectionState) {
        state = next
        changed(next)
    }
    override fun found(device: DeviceProfile) {
        require(device.kind == kind) { "Module profile required" }
        if (profile?.deviceId == device.deviceId) return
        if (profile != null) disconnect()
        profile = device
        safeLog("USB found")
        transition(ConnectionState.DeviceFound)
    }
    override fun requestPermission(): Long? {
        if (profile == null || pending != null || state == ConnectionState.Observing) return null
        transition(ConnectionState.DeviceFound)
        pending = ++generation
        safeLog("USB permission requested")
        transition(ConnectionState.PermissionPending)
        return pending
    }
    override fun permissionResult(request: Long, granted: Boolean) {
        if (pending != request) return
        pending = null
        if (!granted) {
            safeLog("USB permission denied")
            transition(ConnectionState.Disconnected)
            return
        }
        safeLog("USB permission granted")
        try {
            transport.open(checkNotNull(profile))
            safeLog("USB open")
            transition(ConnectionState.Open)
            transition(ConnectionState.Observing)
            if (returning) { returning = false; probeNeeded = true; moduleReturning(); tick() }
        } catch (failure: Exception) { error((failure as? TransportFailure)?.errno) }
    }
    fun detach(id: String) {
        if (profile?.deviceId != id) return
        try {
            safeLog("USB detach")
            returning = true
            disconnect()
            radio(TransitionState.Disconnected)
        } finally { profile = null }
    }
    fun error(errno: Int? = null) {
        // Exception messages may contain device paths or identifiers.
        safeLog("USB error")
        if (errno == 19) returning = true
        disconnect()
        radio(TransitionState.Disconnected)
    }
    override fun close() { try { disconnect() } finally { profile = null } }
    private fun disconnect() {
        interruptMeasurement(ModuleRxEnd.UsbFailure)
        confirmed = null
        actionPause = null
        seekCommandPause = null
        probeNeeded = false
        returnProbe = null
        clearAction()
        radio(TransitionState.Disconnected)
        publish()
        pending = null
        band = null
        decoder.clear()
        generation++
        try { transport.close() } catch (_: Exception) { safeLog("USB error") }
        finally { safeLog("USB close"); transition(ConnectionState.Disconnected) }
    }
}
