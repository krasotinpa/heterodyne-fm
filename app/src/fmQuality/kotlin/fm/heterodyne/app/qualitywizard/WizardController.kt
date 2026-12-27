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
import fm.heterodyne.app.sdr.SdrProfile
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
    private class Recording(val id: Long, val stream: IqCapture, val generation: Long, val startAudio: AudioCounters,
                            val initialElapsed: Long, val initialCpu: Long, val initialUtc: String) {
        @Volatile var marks = emptyList<Mark>()
        @Volatile var rds = emptyList<RdsSample>()
        @Volatile var endAudio: AudioCounters? = null
        @Volatile var audioElapsed: Long? = null
    }
    private data class Mark(val event: String, val millis: Long, val receivedPairs: Long, val utc: String)
    private data class RdsSample(val millis: Long, val pi: Int?, val ps: String?, val rt: String?, val accepted: Int, val possible: Int)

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

    fun create(stage: Stage, previous: String? = null) {
        if (session?.id != previous) return
        perform({ store.create(stage, previous) }) { session = it }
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
        val source = activeFrequency() ?: return
        if (busy || session !== view || view.pending != null || view.next == null || source != renderedSource || source == target) return
        busy = true
        message = "Настройка…"
        if (!app.radio.tuneForSdrMeasurement(target, source, null, { usable(token) }) { result ->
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
        val source = activeFrequency() ?: return
        val id = view.id
        if (busy || session !== view || view.next != step || view.pending != null || source != renderedSource || source == target ||
            source in view.usedOrigins(step, target)) return
        val now = elapsed()
        val stream = IqCapture(step.bytes, now + 8_000 + step.seconds * 1000, ::elapsed)
        val active = Recording(++captureId, stream, app.module.generation, app.module.audioCounters, now, Process.getElapsedCpuTime(), utc())
        recording = active
        measuring = true
        firstBlock = false
        progressBytes = 0
        recordingDescription = "${formatFrequency(target)} МГц · ${antenna.label}"
        perform({
            val attempt = store.begin(id, step.id, source, target, antenna, note, now)
            val cpuStart = Debug.threadCpuTimeNanos()
            var captured: CaptureResult? = null
            val result = try {
                FileOutputStream(store.iqFile(id, attempt.id)).use { file ->
                    main.post {
                        if (access !== token || !usable(token) || !stream.accepting) stream.finish(CaptureEnd.Cancelled)
                        else if (!app.radio.tuneForSdrMeasurement(target, source, stream,
                                { usable(token) && stream.accepting }) { answer ->
                                if (answer != TuneResult.Sent) stream.finish(
                                    if (answer == TuneResult.TransportError) CaptureEnd.UsbFailure else CaptureEnd.Cancelled)
                            }) stream.finish(CaptureEnd.Cancelled)
                    }
                    val written = stream.writeTo(file) { tune, first ->
                        store.checkpoint(id, attempt.id, tune, first, active.initialUtc, active.initialElapsed)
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
            // Finish metadata even when the owner leaves the screen after arming.
            store.complete(id, attempt.id, result, telemetry(active, result, cpuStart))
        }, finish = {
            recording = null
            measuring = false
        }) { session = it }
    }

    fun stopRecording(id: Long? = activeRecordingId) {
        recording?.takeIf { it.id == id }?.stream?.finish(CaptureEnd.Cancelled)
    }

    fun tick() {
        val active = recording ?: return
        val stream = active.stream
        if (!parked()) stream.finish(CaptureEnd.Cancelled)
        progressBytes = stream.receivedBytes
        firstBlock = stream.firstMillis != null
        if (app.module.generation != active.generation) return
        val now = elapsed()
        active.endAudio = app.module.audioCounters
        active.audioElapsed = now
        val tune = stream.tune ?: return
        if (!firstBlock || !stream.accepting || app.radio.state.value.tuning.confirmed?.frequencyKhz != tune.confirmedKhz) return
        if (now - (active.rds.lastOrNull()?.millis ?: 0L) < 1000) return
        val rds = app.module.usb.measurementRds(tune.epoch) ?: return
        if (stream.accepting && app.module.generation == active.generation)
            active.rds += RdsSample(now, rds.pi, rds.ps, rds.rt, rds.accepted, rds.possible)
    }

    fun mark(id: Long, event: String) {
        val active = recording?.takeIf { it.id == id } ?: return
        if (!parked() || !active.stream.accepting || active.stream.firstMillis == null) return
        active.marks += Mark(event, elapsed(), active.stream.receivedBytes / 2, utc())
    }

    fun export(id: String) {
        if (session?.id != id) return
        perform({ token ->
            val name = "heterodyne-fm-iq-$id-${UUID.randomUUID()}.zip"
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

    private fun activeFrequency() = app.radio.state.value.let { state ->
        state.tuning.confirmed?.frequencyKhz.takeIf {
            state.receiver.selected?.value == SdrProfile.kind.value && state.receiver.connection == Connection.Observing &&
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

    private fun telemetry(active: Recording, result: CaptureResult, cpuStart: Long): JSONObject {
        val start = result.first?.elapsedMillis
        val end = result.boundary.elapsedMillis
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
