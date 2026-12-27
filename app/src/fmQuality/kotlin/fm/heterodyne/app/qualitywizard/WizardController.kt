package fm.heterodyne.app.qualitywizard

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fm.heterodyne.app.BuildConfig
import fm.heterodyne.app.MediaStoreDownloads
import fm.heterodyne.app.StationsApplication
import fm.heterodyne.app.audio.AudioCounters
import fm.heterodyne.app.module.TuneResult
import fm.heterodyne.ui.contract.TuningPhase
import fm.heterodyne.ui.contract.Connection
import fm.heterodyne.ui.contract.PlaybackStatus
import fm.heterodyne.ui.contract.ScreenMode
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** Main owns controls; the file worker owns all edits, recording and export. */
internal class WizardController(private val app: StationsApplication) {
    private class Access { @Volatile var open = true }
    private class Recording(val id: Long, val iq: IqCapture?, val rx: ModuleCapture?, val generation: Long, val startAudio: AudioCounters,
                            val initialElapsed: Long, val initialCpu: Long, val initialUtc: String) {
        val firstMillis get() = iq?.firstMillis ?: rx?.firstMillis
        val accepting get() = iq?.accepting ?: checkNotNull(rx).accepting
        fun finish(reason: CaptureEnd) {
            iq?.finish(reason)
            rx?.finish(reason)
        }
        @Volatile var marks = emptyList<Mark>()
        @Volatile var rds = emptyList<RdsSample>()
        @Volatile var endAudio: AudioCounters? = null
        @Volatile var audioElapsed: Long? = null
    }
    private data class Mark(val event: String, val millis: Long, val receivedPairs: Long?, val utc: String)
    private data class RdsSample(val millis: Long, val pi: Int?, val ps: String?, val rt: String?, val lastGroupMillis: Long?,
                                 val accepted: Int, val possible: Int)

    private val main = Handler(Looper.getMainLooper())
    private val store by lazy {
        val apk = File(app.applicationInfo.sourceDir)
        WizardStore(File(app.filesDir, "fm-quality"), BuildIdentity(BuildConfig.VERSION_NAME, apk.sha256()), ::utc)
    }
    private var access: Access? = null
    private var recording: Recording? = null
    private var captureId = 0L
    val activeRecordingId get() = recording?.id
    var visible by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var measuring by mutableStateOf(false)
        private set
    var firstBlock by mutableStateOf(false)
        private set
    var progressBytes by mutableLongStateOf(0)
        private set
    var moduleElapsedMillis by mutableLongStateOf(0)
        private set
    var recordingDescription by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var session by mutableStateOf<WizardSession?>(null)
        private set
    var sessions by mutableStateOf<List<WizardSession>>(emptyList())
        private set

    private fun parked() = app.radio.state.value.let { it.mode == ScreenMode.Parking && !it.moving }
    private fun currentAccess() = access?.takeIf { it.open && parked() }
    private fun usable(token: Access) = token.open && parked()

    fun show() {
        if (visible || !parked()) return
        access = Access()
        visible = true
        dashboard()
    }

    fun hide() {
        access?.open = false
        access = null
        stopRecording()
        recording = null
        busy = false
        measuring = false
        visible = false
        session = null
        sessions = emptyList()
        message = null
    }

    fun dashboard() {
        if (busy) return
        session = null
        perform({ store.sessions() }) { sessions = it }
    }

    fun create(stage: Stage, receiver: WizardReceiver, previous: String? = null, paired: Boolean = false) {
        if (session?.id != previous) return
        if (selectedReceiver() != receiver) return
        if (paired && (receiver != WizardReceiver.Sdr || session?.receiver != WizardReceiver.Module)) return
        if (!paired && previous != null && session?.receiver != receiver) return
        val generation = app.module.generation
        perform({
            check(app.module.usb.connectionGeneration == generation && selectedReceiver() == receiver)
            store.create(stage, previous, receiver, paired)
        }) { session = it }
    }

    fun open(id: String) {
        if (session != null) return
        perform({ store.load(id, recover = true) }) { session = it }
    }

    fun saveTarget(id: String, step: MeasureStep, target: Int) = edit(id, { store.saveTarget(id, step.id, target) })
    fun skip(id: String, step: MeasureStep, antenna: Antenna, note: String, target: Int?) =
        edit(id, { store.skip(id, step.id, antenna, note, target) })
    fun reopen(id: String, step: MeasureStep) = edit(id, { store.reopen(id, step.id) })
    fun rate(id: String, attempt: String, rating: Rating) {
        val pending = session?.pending ?: return
        if (pending.id == attempt && pending.rating == null) edit(id, { store.rate(id, attempt, rating) })
    }
    fun decide(id: String, attempt: String, decision: Decision) = edit(id, { store.decide(id, attempt, decision) })

    private fun edit(id: String, block: () -> WizardSession) {
        if (session?.id == id) perform({ block() }) { session = it }
    }

    fun listen(view: WizardSession, renderedSource: Int, target: Int) {
        val token = currentAccess() ?: return
        val source = activeFrequency(view.receiver) ?: return
        if (busy || session !== view || view.pending != null || view.next == null || source != renderedSource || source == target) return
        busy = true
        message = "Настройка…"
        if (!tune(view.receiver, target, source, null, { usable(token) }) { result ->
                if (access === token && usable(token)) {
                    busy = false
                    message = if (result == TuneResult.Sent) null else "Настройка не подтверждена. Проверьте Приёмник."
                }
            }) {
            busy = false
            message = "Настройка недоступна. Проверьте Приёмник."
        }
    }

    fun record(view: WizardSession, step: MeasureStep, renderedSource: Int, target: Int, antenna: Antenna, note: String) {
        val token = currentAccess() ?: return
        val source = activeFrequency(view.receiver) ?: return
        val id = view.id
        if (busy || session !== view || view.next != step || view.pending != null || source != renderedSource || source == target ||
            source in view.usedOrigins(step, target)) return
        val now = elapsed()
        val iq = if (view.receiver == WizardReceiver.Sdr) IqCapture(step.bytes, now + 8_000 + step.seconds * 1000, ::elapsed) else null
        val rx = if (view.receiver == WizardReceiver.Module) ModuleCapture(target, step.seconds * 1000L, now, ::elapsed) else null
        val active = Recording(++captureId, iq, rx, app.module.generation, app.module.audioCounters, now, Process.getElapsedCpuTime(), utc())
        recording = active
        measuring = true
        firstBlock = false
        progressBytes = 0
        moduleElapsedMillis = 0
        recordingDescription = "${formatFrequency(target)} МГц · ${antenna.label}"
        perform({
            val attempt = store.begin(id, step.id, source, target, antenna, note, now)
            val request = {
                main.post {
                    if (access !== token || !usable(token) || !active.accepting ||
                        activeFrequency(view.receiver) != source || app.module.generation != active.generation
                    ) active.finish(CaptureEnd.Cancelled)
                    else if (!tune(view.receiver, target, source, active, { usable(token) && active.accepting }) { answer ->
                            if (answer != TuneResult.Sent) active.finish(
                                if (answer == TuneResult.TransportError) CaptureEnd.UsbFailure else CaptureEnd.Cancelled)
                        }) active.finish(CaptureEnd.Cancelled)
                }
            }
            if (iq != null) recordIq(id, attempt.id, active, iq, request)
            else recordModule(id, attempt.id, active, checkNotNull(rx), request)
        }, finish = {
            recording = null
            measuring = false
        }) { session = it }
    }

    private fun recordIq(id: String, attempt: String, active: Recording, stream: IqCapture, request: () -> Boolean): WizardSession {
        val cpuStart = Debug.threadCpuTimeNanos()
        var captured: CaptureResult? = null
        val result = try {
            FileOutputStream(store.iqFile(id, attempt)).use { file ->
                request()
                val written = stream.writeTo(file) { tune, first ->
                    store.checkpoint(id, attempt, tune, first, active.initialUtc, active.initialElapsed)
                }
                captured = written
                file.fd.sync()
                written
            }
        } catch (_: Exception) {
            val failure = CaptureBoundary(CaptureEnd.StorageFailure, elapsed())
            stream.finish(failure.reason, failure.elapsedMillis)
            captured?.copy(boundary = failure) ?: CaptureResult(0, null, stream.tune, null, null, failure)
        }
        return store.complete(id, attempt, result, telemetry(active, result.first?.elapsedMillis, result.boundary.elapsedMillis, cpuStart))
    }

    private fun recordModule(id: String, attempt: String, active: Recording, stream: ModuleCapture, request: () -> Boolean): WizardSession {
        val cpuStart = Debug.threadCpuTimeNanos()
        var captured: ModuleCaptureResult? = null
        val result = try {
            FileOutputStream(store.rxFile(id, attempt)).use { file ->
                request()
                stream.writeTo(file).also { captured = it; file.fd.sync() }
            }
        } catch (_: Exception) {
            stream.finish(CaptureEnd.StorageFailure)
            val failure = CaptureBoundary(CaptureEnd.StorageFailure, elapsed())
            captured?.copy(boundary = failure) ?: ModuleCaptureResult(null, 0, failure)
        }
        val end = result.boundary.elapsedMillis
        val observed = if (result.boundary.reason == CaptureEnd.StorageFailure) ModuleReadout("Missing", null, null, null)
            else stream.readout(end)
        val telemetry = telemetry(active, result.confirmedAt, end, cpuStart)
            .put("module_readout", JSONObject().put("status", observed.status).put("byte7", observed.byte7)
                .put("name", observed.name).put("message", observed.message))
        return store.completeModule(id, attempt, result, telemetry)
    }

    private fun tune(receiver: WizardReceiver, target: Int, source: Int, active: Recording?,
                     valid: () -> Boolean, done: (TuneResult) -> Unit): Boolean = when (receiver) {
        WizardReceiver.Sdr -> app.radio.tuneForSdrMeasurement(target, source, active?.iq, valid, done)
        WizardReceiver.Module -> app.radio.tuneForModuleMeasurement(target, source, active?.rx, valid, done)
    }

    fun stopRecording(id: Long? = activeRecordingId) {
        recording?.takeIf { it.id == id }?.finish(CaptureEnd.Cancelled)
    }

    fun tick() {
        val active = recording ?: return
        if (!parked()) active.finish(CaptureEnd.Cancelled)
        progressBytes = active.iq?.receivedBytes ?: 0
        firstBlock = active.firstMillis != null
        if (app.module.generation != active.generation) {
            active.finish(CaptureEnd.UsbFailure)
            return
        }
        val now = elapsed()
        active.endAudio = app.module.audioCounters
        active.audioElapsed = now
        if (app.radio.state.value.playback.status != PlaybackStatus.Playing) active.finish(CaptureEnd.Stopped)
        active.rx?.firstMillis?.let { moduleElapsedMillis = (now - it).coerceAtLeast(0) }
        val stream = active.iq ?: return
        val tune = stream.tune ?: return
        if (!firstBlock || !stream.accepting || app.radio.state.value.tuning.confirmed?.frequencyKhz != tune.confirmedKhz) return
        if (now - (active.rds.lastOrNull()?.millis ?: 0L) < 1000) return
        val rds = app.module.usb.measurementRds(tune.epoch) ?: return
        if (stream.accepting && app.module.generation == active.generation)
            active.rds += RdsSample(now, rds.display?.pi, rds.display?.ps, rds.display?.radioText,
                rds.display?.lastGroupMillis, rds.accepted, rds.possible)
    }

    fun mark(id: Long, event: String) {
        val active = recording?.takeIf { it.id == id } ?: return
        if (!parked() || !active.accepting || active.firstMillis == null) return
        active.marks += Mark(event, elapsed(), active.iq?.receivedBytes?.div(2), utc())
    }

    fun export(id: String) {
        val view = session?.takeIf { it.id == id } ?: return
        perform({ token ->
            val tag = if (view.receiver == WizardReceiver.Module) "rx" else "iq"
            val name = "heterodyne-fm-$tag-$id-${UUID.randomUUID()}.zip"
            var bytes = 0L
            MediaStoreDownloads(app.contentResolver, "application/zip").write(name) { output ->
                val counted = object : OutputStream() {
                    override fun write(one: Int) { output.write(one); bytes++ }
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        output.write(buffer, offset, length)
                        bytes += length
                    }
                }
                store.export(id, counted) { usable(token) }
            }
            "Download/$name · $bytes байт"
        }) { message = it }
    }

    private fun selectedReceiver() = WizardReceiver.selected(app.radio.state.value.receiver.selected?.value)

    private fun activeFrequency(receiver: WizardReceiver) = app.radio.state.value.let { state ->
        state.tuning.confirmed?.frequencyKhz.takeIf {
            state.receiver.selected?.value == receiver.kind && state.receiver.connection == Connection.Observing &&
                state.tuning.targetKhz == null && state.tuning.phase == TuningPhase.Idle &&
                state.playback.status == PlaybackStatus.Playing
        }
    }

    private fun <T> perform(block: (Access) -> T, finish: () -> Unit = {}, completed: (T) -> Unit) {
        val token = currentAccess() ?: return
        if (busy) return
        busy = true
        message = null
        files.execute {
            val result = runCatching { check(usable(token)); block(token) }
            main.post {
                if (access !== token || !usable(token)) return@post
                busy = false
                finish()
                result.onSuccess(completed).onFailure {
                    message = "Действие не завершено. Проверьте свободное место и заново откройте сеанс."
                }
            }
        }
    }

    private fun telemetry(active: Recording, start: Long?, end: Long, cpuStart: Long): JSONObject {
        return JSONObject().put("clock_utc", active.initialUtc).put("clock_elapsed_ms", active.initialElapsed)
            .put("cpu_before_process_ms", active.initialCpu).put("cpu_after_process_ms", Process.getElapsedCpuTime())
            .put("cpu_recorder_ns", Debug.threadCpuTimeNanos().let { if (cpuStart >= 0 && it >= cpuStart) it - cpuStart else null })
            .put("cpu_after_elapsed_ms", elapsed()).put("audio_before", active.startAudio.json(active.initialElapsed))
            .put("audio_last_sample", active.endAudio?.json(active.audioElapsed))
            .put("markers", JSONArray(active.marks.filter { start != null && it.millis in start..end }.map {
                JSONObject().put("event", it.event).put("elapsed_ms", it.millis).put("utc", it.utc).put("received_pairs", it.receivedPairs)
            }))
            .put("rds", JSONArray(active.rds.filter { start != null && it.millis in start..end }.map {
                JSONObject().put("source", "SDR6 V4 FM discriminator").put("interval_start_elapsed_ms", start)
                    .put("observed_elapsed_ms", it.millis).put("pi", it.pi).put("ps", it.ps).put("radio_text", it.rt)
                    .put("groups_start_elapsed_ms", active.iq?.tune?.confirmedMillis).put("groups_end_elapsed_ms", it.millis)
                    .put("last_accepted_group_elapsed_ms", it.lastGroupMillis).put("text_source", "verified-fresh")
                    .put("groups_accepted", it.accepted).put("groups_possible", it.possible)
            }))
    }

    private fun AudioCounters.json(at: Long?) = JSONObject().put("elapsed_ms", at).put("state", state.name)
        .put("pcm_bytes", bytes).put("underruns", underruns).put("long_pauses", longPauses)
        .put("max_read_gap_ms", maxReadGapMs.takeIf { hasReadGapSample }).put("min_buffered_frames", minBufferedFrames)

    companion object {
        private val files = Executors.newSingleThreadExecutor { task -> Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "FM quality files") }
        private fun elapsed() = SystemClock.elapsedRealtime()
        private fun utc() = Instant.now().toString()
    }
}
