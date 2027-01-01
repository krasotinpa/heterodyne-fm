package fm.heterodyne.ui.sandbox

import fm.heterodyne.ui.contract.*

internal const val WAIT_MILLIS = 301L // R26 starts Waiting after more than 300 ms.
internal const val REPLY_MILLIS = 1000L
internal const val TIMEOUT_MILLIS = 3000L
internal const val SEEK_SECONDS = 20
internal const val TRAVELLER_SAMPLE_VERSION = "0.1.0"
internal const val TRAVELLER_LONG_VERSION = "2.12.0-rc.11+6789abc"

internal class Cue(val label: String, val atMillis: Long? = null, val apply: ScriptedRadioUi.() -> Unit = {})

internal enum class StickerContent { Empty, Loading, Available, Error, Offline }

internal enum class Scenario(val title: String, vararg val cues: Cue) {
    Working("Приёмник работает",
        Cue("Старт") { act(RadioAction.Start) }, Cue("Стоп") { act(RadioAction.Stop) }),
    Offline("Нет USB", Cue("Сменить Подборку") { act(RadioAction.ActivateSelection("stand", "Вторая")) }),
    Tune("Переход", Cue("Ожидание", WAIT_MILLIS), Cue("Ответ", REPLY_MILLIS)),
    TuneTimeout("Ошибка Перехода", Cue("Ожидание", WAIT_MILLIS), Cue("Нет подтверждения", TIMEOUT_MILLIS)),
    Seek("Идёт Поиск", Cue("Предел Поиска", SEEK_SECONDS * 1000L)),
    NoReply("Станция не найдена в сценарии", Cue("Предел без ответа", SEEK_SECONDS * 1000L)),
    Focus("Потерян фокус",
        Cue("TRANSIENT") { focus(FocusEffect.Muted) }, Cue("GAIN") { focus(FocusEffect.Normal) },
        Cue("DUCK") { focus(FocusEffect.Ducking) }, Cue("LOSS") { focus(FocusEffect.PermanentLossContinuing) }),
    Selection("Изменена Подборка", Cue("Сменить Подборку") { act(RadioAction.ActivateSelection("stand", "Вторая")) }),
    Profiles("Два профиля", Cue("Отключить выбранный приёмник") { detach() }),
    Motion("Движение и стоянка", Cue("Начать движение") { moving(true) },
        Cue("Остановиться") { moving(false) }, Cue("Потерять GPS") { moving(false, gpsAvailable = false) }),
    Cities("Выбор города", Cue("Отказ записи") { failNextCityWrite() }, Cue("Начать движение") { moving(true) }, Cue("Остановиться") { moving(false) }),
    Rds("Эфирное имя и RadioText", Cue("30 с без RDS", 30_000) { expireRds() }),
    RdsComparison("Сравнение длинных полей RDS",
        Cue("Остановиться") { moving(false) },
        Cue("30 с без RDS", 30_000) { expireRds() },
        Cue("Данные вернулись") { showComparisonRds(comparisonRds) },
        Cue("Выбрать другую Станцию") { act(RadioAction.TuneFrequency(second.frequencyKhz)) },
        Cue("Ответ", 30_000 + REPLY_MILLIS),
        Cue("Текст новой Станции") { showComparisonRds(nextStationRds) }),
    TravelStickers("Стенд наклейки",
        Cue("Загрузка") { sticker = StickerContent.Loading },
        Cue("Показать наклейку") { sticker = StickerContent.Available },
        Cue("Начать движение") { moving(true) },
        Cue("Нет данных GPS") { moving(false, gpsAvailable = false) },
        Cue("Тёмная тема") { theme(ThemeChoice.Dark) },
        Cue("Ошибка наклейки") { sticker = StickerContent.Error },
        Cue("Офлайн") { sticker = StickerContent.Offline },
        Cue("Вернуть наклейку") { sticker = StickerContent.Available },
        Cue("Передать RDS") { showComparisonRds(comparisonRds) },
        Cue("Нет ответа от приёмника") { simulateNoReply() }),
    Themes("Светлая и тёмная Темы", Cue("Тёмная тема") { theme(ThemeChoice.Dark) }),
    ModuleSignal("Уровень сигнала Модуля",
        Cue("Второй кадр · 0", 2_000) { signal(0, 0) },
        Cue("Третий кадр · 6", 4_000) { signal(8, 6) },
        Cue("Ещё один кадр · 6", 6_000) { signal(8, 6) },
        Cue("Скачок · 0", 8_000) { signal(8, 0) },
        Cue("Снова 0", 10_000) { signal(0, 0) },
        Cue("Больше 5 с без данных", 15_001),
        Cue("Возврат · 6", 16_000) { signal(8, 6) }),
}

private val comparisonRds = RdsTextView("MAYAK FM",
    "Синтетическое сообщение: следующая нота прозвучит после паузы.")

private val nextStationRds = RdsTextView("ORBIT FM",
    "Синтетическое сообщение: следующая передача начнётся через час.")

internal val otherProfile = ReceiverOption(ReceiverId("fixture"), "Без Поиска")
internal val module = ReceiverOption(ReceiverId("module"), "Модуль")
internal val first = StationView(90300, "Маяк стенда")
internal val second = StationView(101200, "Орбита стенда")

private val cityStations = mapOf(
    RegionView("svetlyy-south", "Светлый", false, "Оренбургская область", 1) to first,
    RegionView("retired", "Старый город", true, "Саратовская область") to second,
    RegionView("svetlyy-north", "Светлый", false, "Ханты-Мансийский автономный округ — Югра", 1) to second,
)

internal fun StationsView.selectSandboxCity(city: RegionView): StationsView {
    val station = cityStations.getValue(city)
    val catalog = if (city.obsolete) emptyList() else listOf(CatalogStationView(city.id + "-fm", station.frequencyKhz, requireNotNull(station.name)))
    return copy(activeRegionId = city.id, catalog = catalog,
        selections = listOf(SelectionView("Основной", listOf(station))), activeSelectionName = "Основной")
}

internal fun initialSnapshot(scenario: Scenario): RadioUiState {
    val entries = listOf(first, second)
    val selections = listOf(SelectionView("Первая", entries), SelectionView("Вторая", entries.reversed()))
    val stations = StationsView(
        loaded = true, regionIndex = RegionIndex(listOf(RegionView("stand", "Регион стенда", false, stationCount = entries.size))), activeRegionId = "stand",
        selections = selections, activeSelectionName = selections.first().name,
        catalog = entries.map { CatalogStationView(it.frequencyKhz.toString(), it.frequencyKhz, requireNotNull(it.name)) },
        catalogSource = null, dataIssue = null, editIssue = null, catalogUpdate = CatalogUpdate.Idle,
    )
    val cities = if (scenario == Scenario.Cities) stations.copy(regionIndex = RegionIndex(cityStations.keys.toList()))
        .selectSandboxCity(cityStations.keys.first()) else stations
    val inParking = scenario in listOf(Scenario.Profiles, Scenario.Motion, Scenario.Cities)
    val rdsScenario = scenario == Scenario.Rds || scenario == Scenario.RdsComparison
    val selected = if (rdsScenario) ReceiverOption(ReceiverId("rds-stand"), "Стенд RDS") else module
    val profiles = if (scenario == Scenario.Profiles) listOf(module, otherProfile) else listOf(selected)
    val stickerScene = scenario == Scenario.TravelStickers
    val light = scenario == Scenario.Themes || stickerScene
    val mayak = StationView(97700, "Радио Маяк")
    val stickerStations = listOf(mayak, StationView(90300, "Авторадио"), StationView(92000, "Москва FM"),
        StationView(104500, "Волна"))
    val stickerCatalog = stickerStations.take(3) + listOf(StationView(101200, "Орбита"), StationView(87500, "Бизнес FM"),
        StationView(87900, "Like FM"), StationView(88300, "Ретро FM"), StationView(88700, "Юмор FM"))
    return RadioUiState(
        if (inParking) ScreenMode.Parking else ScreenMode.Efir, moving = scenario == Scenario.RdsComparison, ReceiverView(selected.id, profiles, Connection.Observing,
            when {
                scenario == Scenario.ModuleSignal -> setOf(Feature.SignalLevel, Feature.Seek)
                stickerScene -> setOf(Feature.Rds, Feature.Seek)
                rdsScenario -> setOf(Feature.Rds)
                else -> setOf(Feature.Seek)
            }),
        TuningView(if (stickerScene) mayak else first, null, if (stickerScene) mayak else first, TuningPhase.Idle, null, null, when (scenario) {
            Scenario.Rds -> RdsTextView("MAYAK FM", "Концерт")
            Scenario.RdsComparison -> comparisonRds
            else -> null
        }),
        PlaybackView(if (stickerScene) PlaybackStatus.Playing else PlaybackStatus.Stopped, FocusEffect.None),
        if (stickerScene) stations.copy(
            regionIndex = RegionIndex(listOf(RegionView("stand", "Москва", false, stationCount = stickerCatalog.size))),
            selections = listOf(SelectionView("Основной", stickerStations)), activeSelectionName = "Основной",
            catalog = stickerCatalog.map { CatalogStationView(it.frequencyKhz.toString(), it.frequencyKhz, requireNotNull(it.name)) },
        ) else cities,
        SettingsView(if (light) ThemeChoice.Light else ThemeChoice.Dark, if (light) ResolvedTheme.Light else ResolvedTheme.Dark, Palette.Coral, true, false, ScaleMarker.Pin, false, SEEK_SECONDS, SignalChoice.Off,
            gpsLock = scenario == Scenario.Motion || scenario == Scenario.Cities || stickerScene,
            psDisplay = if (scenario == Scenario.RdsComparison) PsDisplay.Always else PsDisplay.Hidden),
        DiagnosticsView(if (stickerScene) TRAVELLER_SAMPLE_VERSION else "UI Sandbox", scenario == Scenario.Motion, ExportState.Idle, null), emptySet(), null, null, gpsAvailable = stickerScene,
    )
}
