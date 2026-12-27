package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.audio.FmMonoDemodulator
import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.isSelectableFrequency
import fm.heterodyne.app.receiver.ReceiverKind
import fm.heterodyne.app.sdr.SdrProfile

internal const val IQ_RATE = FmMonoDemodulator.IQ_RATE
internal const val APPLIED_GAIN = "AUTO"
internal const val RECEIVER = "SDR6 V4"
internal const val FORMAT_VERSION = 1
internal const val SCENARIO_ID = "sdr6-fm-calibration-v1"
internal val nearbyKhz = listOf(90300, 90200, 90400, 90100, 90500)

internal enum class WizardReceiver(val label: String, val kind: String) {
    Sdr(RECEIVER, SdrProfile.kind.value), Module("Super Radio", ReceiverKind.Module.value);

    companion object {
        fun selected(kind: String?) = entries.firstOrNull { it.kind == kind }
    }
}

internal enum class Stage(val label: String) { City("Город"), Outskirts("Загородная точка") }
internal enum class Condition(val label: String, val instruction: String) {
    Strong("Сильная Станция", "Начните с 90,3 МГц. Убедитесь на слух, что узнаёте Станцию и приём устойчив."),
    Weak("Слабая Станция", "Найдите Станцию, которую можно узнать при слабом приёме. Соседство частот само по себе ничего не подтверждает."),
    Interference("Станция с помехой", "Убедитесь на слух, что слышите полезную Станцию и одновременно помеху."),
    FreeNear("Свободная рядом с сильной", "Проверьте соседнюю частоту. Отметьте, слышна ли полезная Станция."),
    FreeFar("Свободная вдали от слышимых", "Ручной настройкой проверьте частоту вдали от слышимых Станций."),
    Narrowband("Узкополосная помеха", "Если слышна узкополосная помеха без Станции, запишите её. При сомнении отметьте «Не уверен»."),
    Antenna("Положение антенны", "Сравните положения на одной и той же частоте. Оставьте антенну подключённой."),
    WeakAntenna("Слабая Станция с перемещённой антенной", "Измените положение антенны на частоте слабой Станции и укажите фактическое положение."),
    Dynamic("Плавное перемещение антенны", "За 30 с плавно переместите антенну от хорошего приёма к плохому и обратно. Отметьте ухудшение и восстановление."),
}
internal enum class Antenna(val label: String) {
    Usual("Обычное"), Windshield("У ветрового стекла"), SideWindow("У бокового стекла"),
    Center("В центре салона"), Footwell("В ногах пассажира"), Other("Другое"), Moving("Плавное перемещение"),
}
internal enum class Quality(val label: String) {
    Clear("Чистый звук"), MinorNoise("Незначительные помехи"), Intelligible("Сильные помехи, речь разборчива"),
    Unintelligible("Станция неразборчива"), NoiseOnly("Только шум"), Unsure("Не уверен"),
}
internal enum class Presence(val label: String) {
    STATION("Станция присутствует"), NO_STATION("Нет полезной Станции"), UNKNOWN("Не уверен"),
}
internal enum class Basis(val label: String) {
    Recognized("Узнал Станцию на слух"), Heard("Разобрал передачу, Станция неизвестна"),
    Listened("Прослушал частоту"), Uncertain("Источник не ясен"),
}
internal enum class Decision { Next, Repeat, Skip }
internal data class Rating(val quality: Quality, val presence: Presence, val basis: Basis) {
    fun normalized() = if (quality == Quality.Unsure || basis == Basis.Uncertain)
        copy(presence = Presence.UNKNOWN, basis = Basis.Uncertain) else this
}

internal data class MeasureStep(
    val condition: Condition, val repeat: Int = 1, val antenna: Antenna = Antenna.Usual,
    val seconds: Int = if (condition == Condition.Dynamic) 30 else 10,
) {
    val id get() = "${condition.name}-${repeat}-${antenna.name}"
    val bytes get() = seconds * IQ_RATE * 2L
    val frequencyGroup get() = when (condition) {
        Condition.WeakAntenna -> Condition.Weak.name
        else -> condition.name
    }
    val needsDistinctOrigins get() = condition in primaryConditions
}

private val primaryConditions = listOf(Condition.Strong, Condition.Weak, Condition.Interference, Condition.FreeNear, Condition.FreeFar)
internal val scenarioSteps = buildList {
    primaryConditions.forEach { condition -> (1..3).forEach { add(MeasureStep(condition, it)) } }
    add(MeasureStep(Condition.Narrowband))
    listOf(Antenna.Usual, Antenna.Windshield, Antenna.SideWindow, Antenna.Center, Antenna.Footwell).forEachIndexed { index, antenna ->
        add(MeasureStep(Condition.Antenna, index + 1, antenna))
    }
    add(MeasureStep(Condition.WeakAntenna, antenna = Antenna.Other))
    add(MeasureStep(Condition.Dynamic, antenna = Antenna.Moving))
}

internal fun parseFrequency(input: String): Int? {
    val pattern = Regex("""(\d{2,3})[.,](\d)""")
    val parts = pattern.matchEntire(input.trim())?.groupValues ?: return null
    return (parts[1].toInt() * 1000 + parts[2].toInt() * 100).takeIf { isSelectableFrequency(Band.FM, it) }
}

internal fun formatFrequency(khz: Int) = "${khz / 1000},${khz % 1000 / 100}"
