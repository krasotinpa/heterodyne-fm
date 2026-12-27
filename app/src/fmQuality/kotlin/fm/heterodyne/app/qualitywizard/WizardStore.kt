package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.isSelectableFrequency
import fm.heterodyne.app.sdr.SdrIqTune
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal data class BuildIdentity(val version: String, val sha256: String)
internal data class AttemptView(
    val id: String, val stepId: String, val sourceKhz: Int?, val targetKhz: Int?, val antenna: Antenna,
    val note: String, val rating: Rating?, val boundary: CaptureEnd?, val bytes: Long?, val railPairs: Long?,
    val decision: Decision?, val moduleReadout: ModuleReadout?,
)
internal data class PairedStep(val khz: Int, val antenna: Antenna, val note: String = "")
internal data class WizardSession(
    val id: String, val stage: Stage, val created: String, val frequencies: Map<String, Int>,
    val steps: List<MeasureStep>, val attempts: List<AttemptView>, val statuses: Map<String, Decision>,
    val receiver: WizardReceiver, val pairedSessionId: String?, val pairedSteps: Map<String, PairedStep>,
) {
    val next get() = steps.firstOrNull { it.id !in statuses }
    val pending get() = attempts.lastOrNull()?.takeIf { it.decision == null }
    val skipped get() = steps.filter { statuses[it.id] == Decision.Skip }

    fun frequencyLocked(step: MeasureStep) = steps.any {
        it.frequencyGroup == step.frequencyGroup && (statuses[it.id] == Decision.Next || it.id in pairedSteps)
    }

    fun usedOrigins(step: MeasureStep, target: Int) = if (!step.needsDistinctOrigins) emptySet() else attempts
        .filter { attempt -> attempt.decision == Decision.Next && attempt.targetKhz == target &&
            steps.any { it.id == attempt.stepId && it.condition == step.condition } }
        .mapNotNull { it.sourceKhz }.toSet()
}

/** The file worker owns this store. Every edit addresses the original session, step or attempt. */
internal class WizardStore(private val root: File, private val build: BuildIdentity, private val utc: () -> String) {
    fun create(stage: Stage, previous: String? = null, receiver: WizardReceiver = WizardReceiver.Sdr,
               paired: Boolean = false): WizardSession {
        val from = previous?.let(::read)
        val source = from?.view()
        if (paired) check(source?.receiver == WizardReceiver.Module && source.stage == stage &&
            source.next == null && source.pending == null && receiver == WizardReceiver.Sdr)
        else check(source == null || source.receiver == receiver)
        val pairedSteps = JSONObject()
        if (paired) checkNotNull(source).attempts.filter { it.decision == Decision.Next }.forEach { attempt ->
            pairedSteps.put(attempt.stepId, JSONObject().put("khz", checkNotNull(attempt.targetKhz))
                .put("antenna", attempt.antenna.name).put("note", attempt.note))
        }
        val id = UUID.randomUUID().toString()
        val data = JSONObject().put("format_version", FORMAT_VERSION).put("scenario_id", SCENARIO_ID)
            .put("session_id", id).put("stage", stage.name).put("created_utc", utc()).put("previous_session_id", previous)
            .put("receiver", receiver.label).put("direction", "RX")
            .put("paired_session_id", previous.takeIf { paired }).put("paired_steps", pairedSteps.takeIf { paired })
            .put("scenario", from?.getJSONArray("scenario") ?: JSONArray(scenarioSteps.map { step ->
                JSONObject().put("id", step.id).put("condition", step.condition.name)
                    .put("repeat", step.repeat).put("antenna", step.antenna.name)
                    .put("duration_seconds", if (receiver == WizardReceiver.Module) 30 else step.seconds)
            }))
            .put("frequencies_khz", from?.getJSONObject("frequencies_khz") ?: JSONObject().put(Condition.Strong.name, 90300))
            .put("step_decisions", JSONObject()).put("attempts", JSONArray()).put("action_log", JSONArray())
        if (receiver == WizardReceiver.Sdr)
            data.put("iq_format", "CU8").put("sample_rate_pairs_per_second", IQ_RATE).put("gain", APPLIED_GAIN)
        data.log("create")
        return save(data)
    }

    fun sessions(): List<WizardSession> = root.listFiles().orEmpty().filter { it.isDirectory && isId(it.name) && it.resolve("session.json").isFile }
        .map { load(it.name) }.sortedByDescending { it.created }

    fun load(session: String, recover: Boolean = false): WizardSession {
        val data = read(session)
        val pending = data.view().pending
        if (!recover || pending == null || pending.boundary != null) return data.view()
        // A killed process cannot supply elapsed-time boundaries. Preserve the actual file as it was left.
        val moduleRx = data.getString("receiver") == WizardReceiver.Module.label
        val file = if (moduleRx) rxFile(session, pending.id) else iqFile(session, pending.id)
        val row = data.pending(pending.id)
        val capture = row.optJSONObject("first_block_checkpoint") ?: JSONObject()
        capture.put("end_reason", CaptureEnd.ProcessInterrupted.name)
            .put("bytes", if (file.isFile) file.length() else 0L)
            .put("sha256", file.takeIf { it.isFile }?.sha256())
            .put("file", "rx/${file.name}".takeIf { file.isFile }).put("insufficient_duration", true)
        if (moduleRx && file.isFile) {
            val confirmation = file.useLines { lines -> lines.mapNotNull { line ->
                runCatching { JSONObject(line) }.getOrNull()?.takeIf { it.optString("phase") == "Confirmation" }
            }.firstOrNull() }
            capture.put("confirmed_khz", confirmation?.getInt("confirmed_khz"))
                .put("tune_confirmed_elapsed_ms", confirmation?.getLong("elapsed_ms"))
        }
        row.remove("first_block_checkpoint")
        row.put("capture", capture).put("ended_utc", utc())
        data.log("recover", pending.id)
        return save(data)
    }

    fun begin(session: String, step: String, source: Int, target: Int, antenna: Antenna, note: String, time: Long): AttemptView {
        val data = read(session)
        val view = data.view()
        val current = checkNotNull(view.next)
        check(view.pending == null && current.id == step)
        require(isSelectableFrequency(Band.FM, source) && isSelectableFrequency(Band.FM, target) && source != target)
        require(source !in view.usedOrigins(current, target))
        require(antenna != Antenna.Other || note.isNotBlank())
        check(view.pairedSteps[step]?.let { it.antenna == antenna && it.khz == target } != false)
        saveFrequency(data, view, current, target)
        val row = data.addAttempt(current, antenna, note).put("source_khz", source).put("requested_khz", target)
            .put("armed_elapsed_ms", time)
        data.log("arm", row.getString("id"))
        return checkNotNull(save(data).pending)
    }

    fun saveTarget(session: String, step: String, target: Int): WizardSession {
        val data = read(session)
        val view = data.view()
        val current = checkNotNull(view.next)
        check(view.pending == null && current.id == step)
        saveFrequency(data, view, current, target)
        data.log("save-frequency:$step:$target")
        return save(data)
    }

    fun iqFile(session: String, attempt: String): File {
        check(isId(attempt))
        return File(directory(session), "$attempt.cu8")
    }

    fun rxFile(session: String, attempt: String): File {
        check(isId(attempt))
        return File(directory(session), "$attempt.jsonl")
    }

    fun checkpoint(session: String, attempt: String, tune: SdrIqTune, first: IqBlock, clockUtc: String, clockMillis: Long) {
        val data = read(session)
        val row = data.pending(attempt)
        check(!row.has("capture"))
        val boundary = JSONObject().tune(tune).put("first_block", first.json())
            .put("clock_utc", clockUtc).put("clock_elapsed_ms", clockMillis)
        row.put("first_block_checkpoint", boundary)
        save(data)
    }

    fun complete(session: String, attempt: String, result: CaptureResult, telemetry: JSONObject): WizardSession {
        val data = read(session)
        val row = data.pending(attempt)
        check(!row.has("capture"))
        val file = iqFile(session, attempt)
        val length = if (file.isFile) file.length() else 0L
        val checkpoint = row.optJSONObject("first_block_checkpoint")
        val boundary = result.boundary
        val tune = result.tune
        val capture = JSONObject().put("end_reason", boundary.reason.name).put("ended_elapsed_ms", boundary.elapsedMillis)
            .put("expected_sequence", boundary.expected).put("actual_sequence", boundary.actual)
            .put("bytes", length).put("sha256", file.takeIf { it.isFile }?.sha256())
            .put("file", "rx/$attempt.cu8".takeIf { file.isFile })
            .put("rail_pairs", result.railPairs.takeIf { length > 0 && length == result.bytes })
            .put("insufficient_duration", length != row.getLong("duration_seconds") * IQ_RATE * 2)
            .tune(tune)
            .put("first_block", result.first?.json() ?: checkpoint?.optJSONObject("first_block"))
            .put("last_block", result.last?.json())
        row.remove("first_block_checkpoint")
        row.put("capture", capture).put("ended_utc", utc()).put("telemetry", telemetry)
        data.log("end", attempt)
        return save(data)
    }

    fun completeModule(session: String, attempt: String, result: ModuleCaptureResult, telemetry: JSONObject): WizardSession {
        val data = read(session)
        check(data.getString("receiver") == WizardReceiver.Module.label)
        val row = data.pending(attempt)
        check(!row.has("capture"))
        val file = rxFile(session, attempt).takeIf { it.isFile }
        val confirmed = result.confirmedAt
        val end = result.boundary
        val capture = JSONObject().put("end_reason", end.reason.name).put("ended_elapsed_ms", end.elapsedMillis)
            .put("bytes", file?.length() ?: 0L).put("sha256", file?.sha256()).put("file", file?.let { "rx/${it.name}" })
            .put("frames", result.frames).put("actual_source_khz", row.getInt("source_khz"))
            .put("tune_confirmed_elapsed_ms", confirmed).put("confirmed_khz", row.getInt("requested_khz").takeIf { confirmed != null })
            .put("insufficient_duration", end.reason != CaptureEnd.Complete)
        row.put("capture", capture).put("ended_utc", utc()).put("telemetry", telemetry)
        data.log("end", attempt)
        return save(data)
    }

    fun rate(session: String, attempt: String, value: Rating): WizardSession {
        val data = read(session)
        val row = data.pending(attempt)
        check(row.has("capture") && !row.has("rating"))
        val rating = value.normalized()
        row.put("rating", JSONObject().put("quality", rating.quality.name).put("presence", rating.presence.name)
            .put("basis", rating.basis.name)).put("rated_utc", utc())
        data.log("rate", attempt)
        return save(data)
    }

    fun decide(session: String, attempt: String, decision: Decision): WizardSession {
        val data = read(session)
        val row = data.pending(attempt)
        check(row.has("rating"))
        if (decision == Decision.Next) check(row.getJSONObject("capture").getString("end_reason") == CaptureEnd.Complete.name)
        return decide(data, row, decision)
    }

    fun skip(session: String, step: String, antenna: Antenna, note: String, target: Int?): WizardSession {
        val data = read(session)
        val view = data.view()
        val current = checkNotNull(view.next)
        check(current.id == step && view.pending == null)
        check(view.pairedSteps[step]?.let { it.antenna == antenna && it.khz == target } != false)
        if (target != null) saveFrequency(data, view, current, target)
        return decide(data, data.addAttempt(current, antenna, note).put("requested_khz", target), Decision.Skip)
    }

    fun reopen(session: String, step: String): WizardSession {
        val data = read(session)
        val view = data.view()
        check(view.pending == null && view.statuses[step] == Decision.Skip)
        data.getJSONObject("step_decisions").remove(step)
        data.log("reopen:$step")
        return save(data)
    }

    fun export(session: String, output: OutputStream, valid: () -> Boolean = { true }) {
        val data = read(session)
        check(valid())
        check(data.view().pending?.boundary != null || data.view().pending == null)
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("session.json"))
            zip.write(data.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (row in data.getJSONArray("attempts").objects()) {
                val capture = row.optJSONObject("capture") ?: continue
                if (!capture.has("file")) continue
                check(valid())
                val id = row.getString("id")
                val file = if (data.getString("receiver") == WizardReceiver.Module.label) rxFile(session, id) else iqFile(session, id)
                val digest = MessageDigest.getInstance("SHA-256")
                check(capture.getString("file") == "rx/${file.name}")
                zip.putNextEntry(ZipEntry("rx/${file.name}"))
                val bytes = DigestInputStream(file.inputStream(), digest).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        check(valid())
                        val count = input.read(buffer)
                        if (count < 0) break
                        zip.write(buffer, 0, count)
                        size += count
                    }
                    size
                }
                check(bytes == capture.getLong("bytes") && digest.digest().toHexString() == capture.getString("sha256"))
                zip.closeEntry()
            }
            check(valid())
        }
        check(valid())
    }

    private fun saveFrequency(data: JSONObject, view: WizardSession, step: MeasureStep, frequency: Int) {
        require(isSelectableFrequency(Band.FM, frequency))
        check(view.pairedSteps[step.id]?.let { it.khz == frequency } != false)
        check(!view.frequencyLocked(step) || view.frequencies[step.frequencyGroup] == frequency)
        data.getJSONObject("frequencies_khz").put(step.frequencyGroup, frequency)
    }

    private fun decide(data: JSONObject, row: JSONObject, decision: Decision): WizardSession {
        row.put("decision", decision.name).put("decision_utc", utc())
        if (decision == Decision.Skip) row.put("missing_reason", "Не удалось воспроизвести условие")
        if (decision != Decision.Repeat) data.getJSONObject("step_decisions").put(row.getString("step_id"), decision.name)
        data.log(decision.name, row.getString("id"))
        return save(data)
    }

    private fun JSONObject.addAttempt(step: MeasureStep, antenna: Antenna, note: String): JSONObject {
        val row = JSONObject().put("id", UUID.randomUUID().toString()).put("step_id", step.id)
            .put("condition", step.condition.name).put("repeat", step.repeat).put("duration_seconds", step.seconds)
            .put("antenna", antenna.name).put("conditions_note", note.trim().take(400)).put("created_utc", utc())
            .put("apk", JSONObject().put("version", build.version).put("sha256", build.sha256))
        getJSONArray("attempts").put(row)
        return row
    }

    private fun JSONObject.log(event: String, attempt: String? = null) {
        getJSONArray("action_log").put(JSONObject().put("event", event).put("utc", utc()).put("attempt_id", attempt))
    }

    private fun JSONObject.pending(id: String): JSONObject {
        val attempts = getJSONArray("attempts")
        check(attempts.length() > 0)
        return attempts.getJSONObject(attempts.length() - 1).also {
            check(it.getString("id") == id && !it.has("decision"))
        }
    }

    private fun JSONObject.view(): WizardSession {
        val frequencies = getJSONObject("frequencies_khz")
        val decisions = getJSONObject("step_decisions")
        val pairedSteps = optJSONObject("paired_steps") ?: JSONObject()
        return WizardSession(getString("session_id"), Stage.valueOf(getString("stage")), getString("created_utc"),
            frequencies.keys().asSequence().associateWith(frequencies::getInt),
            getJSONArray("scenario").objects().map { step -> MeasureStep(Condition.valueOf(step.getString("condition")),
                step.getInt("repeat"), Antenna.valueOf(step.getString("antenna")), step.getInt("duration_seconds")) },
            getJSONArray("attempts").objects().map { it.attemptView() },
            decisions.keys().asSequence().associateWith { Decision.valueOf(decisions.getString(it)) },
            WizardReceiver.entries.single { it.label == getString("receiver") }, optString("paired_session_id").takeIf { has("paired_session_id") },
            pairedSteps.keys().asSequence().associateWith { id -> pairedSteps.getJSONObject(id).let {
                PairedStep(it.getInt("khz"), Antenna.valueOf(it.getString("antenna")), it.optString("note"))
            } })
    }

    private fun JSONObject.attemptView(): AttemptView {
        val capture = optJSONObject("capture")
        return AttemptView(getString("id"), getString("step_id"), optInt("source_khz").takeIf { has("source_khz") },
            optInt("requested_khz").takeIf { has("requested_khz") }, Antenna.valueOf(getString("antenna")),
            getString("conditions_note"), optJSONObject("rating")?.let { row ->
                Rating(Quality.valueOf(row.getString("quality")), Presence.valueOf(row.getString("presence")), Basis.valueOf(row.getString("basis")))
            }, capture?.getString("end_reason")?.let(CaptureEnd::valueOf), capture?.getLong("bytes"),
            capture?.optLong("rail_pairs")?.takeIf { capture.has("rail_pairs") },
            optString("decision").takeIf { has("decision") }?.let(Decision::valueOf),
            optJSONObject("telemetry")?.optJSONObject("module_readout")?.let {
                ModuleReadout(it.getString("status"), it.optInt("byte7").takeIf { _ -> it.has("byte7") },
                    it.optString("name").takeIf { _ -> it.has("name") }, it.optString("message").takeIf { _ -> it.has("message") })
            })
    }

    private fun read(id: String) = JSONObject(directory(id).resolve("session.json").readText()).also {
        check(it.getInt("format_version") == FORMAT_VERSION && it.getString("session_id") == id)
    }

    private fun save(data: JSONObject): WizardSession {
        val dir = directory(data.getString("session_id"))
        check(dir.isDirectory || dir.mkdirs())
        val temporary = dir.resolve("session.json.new")
        FileOutputStream(temporary).use { file ->
            file.write(data.toString().toByteArray(Charsets.UTF_8))
            file.fd.sync()
        }
        Files.move(temporary.toPath(), dir.resolve("session.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return data.view()
    }

    private fun directory(id: String): File {
        check(isId(id))
        return root.resolve(id)
    }

    private fun isId(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
    private fun JSONObject.tune(tune: SdrIqTune?) = put("confirmed_khz", tune?.confirmedKhz)
        .put("actual_source_khz", tune?.sourceKhz).put("tune_started_elapsed_ms", tune?.startedMillis)
        .put("tune_confirmed_elapsed_ms", tune?.confirmedMillis)
    private fun IqBlock.json() = JSONObject().put("sequence", sequence).put("elapsed_ms", elapsedMillis)
}

internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHexString()
}
