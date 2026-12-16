package fm.heterodyne.motion

internal data class Sample(
    val value: Any,
    val measuredNs: Long? = null,
    val accuracy: Float? = null,
    val receivedNs: Long? = null,
    val restrictions: Int? = null,
)

// A model for comparing the probe trace with R21. Never changes the radio's driving state.
internal class Observation(private val recovered: Boolean = false) {
    var display = ""
        private set
    private val last = mutableMapOf<String, Long>()
    private var moving = false
    private var since: Long? = null

    fun pause() {
        since = null
        moving = false
    }

    fun read(nowNs: Long, gps: () -> Sample, speed: () -> Sample, gear: () -> Sample,
             brake: () -> Sample, restricted: () -> Sample): String {
        val fix = safely(gps)
        val received = fix.receivedNs ?: nowNs
        val age = fix.measuredNs?.takeIf { it in 1..received }?.let { nowNs - it }
        val value = (fix.value as? Float)?.takeIf {
            it.isFinite() && it >= 0 && age != null && age in 0..10_000_000_000L
        }
        when {
            value == null -> { moving = false; since = null }
            value >= 2 && !moving || value < 0.5 && moving -> {
                val start = since ?: nowNs.also { since = it }
                val duration = if (moving) 5_000_000_000L else 3_000_000_000L
                if (nowNs - start >= duration) { moving = !moving; since = null }
            }
            else -> since = null
        }
        val car = safely(speed)
        val selection = safely(gear)
        val parking = safely(brake)
        val ux = safely(restricted)
        val note = if (fix.value is Float && value == null) " (время отсчёта непригодно)" else ""
        display = listOf(
            "GPS   ${fix.label()}$note",
            "Автомобиль   ${car.label()}",
            "Селектор   ${if (selection.value == 4) "P" else selection.label()}",
            "Стояночный тормоз включён   ${parking.label()}",
            "Ограничения экрана действуют   ${ux.label()}"
        ).joinToString("\n")
        return listOf(
            describe("gpsMps", fix, nowNs) + " modelR21=$moving",
            describe("carMps", car, nowNs),
            describe("gear", selection, nowNs),
            describe("brake", parking, nowNs),
            describe("uxRestricted", ux, nowNs)
        ).joinToString(" | ")
    }

    private fun Sample.label(): String = when (value) {
        is Float -> "%.1f м/с".format(java.util.Locale.forLanguageTag("ru"), value)
        true -> "да"
        false -> "нет"
        "permission_denied" -> "нет разрешения"
        "waiting", "connecting" -> "ожидание"
        "provider_disabled" -> "GPS выключен"
        "no_library", "no_automotive_feature" -> "нет Android Automotive"
        "disconnected" -> "связь потеряна"
        is Int -> value.toString()
        else -> "нет данных"
    }

    private fun describe(name: String, sample: Sample, nowNs: Long): String = buildString {
        append("$name=${sample.value}")
        val stamp = sample.measuredNs
        val received = sample.receivedNs ?: nowNs
        if (stamp == null || stamp <= 0) {
            append(" measuredNs=unknown new=unknown")
        } else {
            val age = maxOf(nowNs, received) - stamp
            append(" measuredNs=$stamp ageMs=")
            append(if (stamp > received) "invalid" else (age / 1_000_000).toString())
            val previous = last.put(name, stamp)
            val fresh = if (recovered && previous == null) "unknown" else (previous != stamp).toString()
            append(" new=$fresh")
        }
        if (sample.accuracy != null) append(" accuracyMps=${sample.accuracy}")
        if (sample.restrictions != null) append(" activeRestrictions=${sample.restrictions}")
        append(" receivedNs=$received")
    }
}

// Do not write vendor exception messages. They may contain identifying information.
internal fun safely(read: () -> Sample): Sample = try {
    read()
} catch (_: SecurityException) {
    Sample("permission_denied")
} catch (_: UnsupportedOperationException) {
    Sample("unsupported")
} catch (_: LinkageError) {
    Sample("api_unavailable")
} catch (e: Exception) {
    Sample("error(${e.javaClass.simpleName})")
}
