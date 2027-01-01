package fm.heterodyne.ui.contract

import kotlin.time.TimeMark

data class RadioUiState(
    val mode: ScreenMode,
    val moving: Boolean,
    val receiver: ReceiverView,
    val tuning: TuningView,
    val playback: PlaybackView,
    val stations: StationsView,
    val settings: SettingsView,
    val diagnostics: DiagnosticsView,
    val enabled: Set<Control>,
    val disabledReason: DisabledReason?,
    val actionIssue: ActionIssue?,
    val gpsAvailable: Boolean = false,
    val appEdition: AppEdition? = null,
)

enum class AppEdition { FREE }

data class ReceiverView(
    val selected: ReceiverId?,
    val availableProfiles: List<ReceiverOption>,
    val connection: Connection,
    val features: Set<Feature>
)
enum class Connection { Disconnected, DeviceFound, PermissionPending, Open, Observing }
enum class Feature { Seek, Rds, FmQuality, SignalLevel }

/** Frequencies are integer kHz. An accepted target or a saved station does not confirm tuning. */
data class TuningView(
    val confirmed: StationView?,
    val targetKhz: Int?,
    val saved: StationView?,
    val phase: TuningPhase,
    val pause: CommandPauseView?,
    val wheelSeekHintSeconds: Int?,
    val rds: RdsTextView? = null,
    val reception: ReceptionView? = null,
)
/** Fresh, confirmed FM data only. Zero is a measurement, absence is null. */
data class ReceptionView(val level: Int, val snrDb: Double?, val ageSeconds: Int, val deadline: TimeMark,
    val rawByte7: Int? = null) {
    init {
        require(level in 0..10 && ageSeconds >= 0)
        require(snrDb == null || snrDb.isFinite())
        require(rawByte7 == null || rawByte7 in 0..255)
    }
}
enum class TuningPhase {
    Idle, Waiting, Unconfirmed, Unresponsive, Disconnected, CommandPause, Seeking, SeekIncomplete
}
/** Deadline uses a monotonic clock. A new subscriber can calculate the remaining time. */
data class CommandPauseView(
    val kind: PauseKind,
    val direction: Direction,
    val totalMillis: Long,
    val deadline: TimeMark,
)
data class RdsTextView(val ps: String?, val radioText: String?)
data class StationView(val frequencyKhz: Int, val name: String?)
data class PlaybackView(val status: PlaybackStatus, val focus: FocusEffect)
enum class PlaybackStatus { Stopped, Starting, Playing, Failed }
enum class FocusEffect { None, Normal, Ducking, Muted, PermanentLossContinuing, AutostartDenied }

data class StationsView(
    val loaded: Boolean,
    val regionIndex: RegionIndex,
    val activeRegionId: String?,
    val selections: List<SelectionView>,
    val activeSelectionName: String?,
    val catalog: List<CatalogStationView>,
    val catalogSource: CatalogSourceView?,
    val dataIssue: DataIssue?,
    val editIssue: EditIssue?,
    val catalogUpdate: CatalogUpdate,
    val frequentIds: List<String> = emptyList(),
    val catalogRevision: String? = null,
    val regionSaveFailedId: String? = null,
) {
    val regions get() = regionIndex.cities
}
data class RegionView(val id: String, val name: String, val obsolete: Boolean, val areaName: String? = null,
                      val stationCount: Int? = null) {
    // The catalog publisher prepares these once on its storage queue.
    internal val cityWords = regionWords(name)
    internal val searchableWords = cityWords + regionWords(areaName.orEmpty())
}
data class SelectionView(val name: String, val entries: List<StationView>)
data class CatalogStationView(val id: String, val frequencyKhz: Int, val name: String)
data class CatalogSourceView(val name: String, val url: String)
data class SettingsView(
    val theme: ThemeChoice, val resolvedTheme: ResolvedTheme, val palette: Palette,
    val parkShowLabel: Boolean, val parkLargeIcon: Boolean, val scaleMarker: ScaleMarker,
    val autostart: Boolean, val seekLimitSeconds: Int?, val transitionSignal: SignalChoice?,
    val psDisplay: PsDisplay = PsDisplay.Hidden,
    val gpsLock: Boolean = false,
    val showReception: Boolean = true,
)
data class RdsGroupRate(val accepted: Int, val possible: Int)
data class DiagnosticsView(
    val buildVersion: String, val developerEnabled: Boolean,
    val export: ExportState, val detail: DeveloperDetail?, val rdsGroups: RdsGroupRate? = null
)
/** The publisher exposes these details only while the diagnostics guard allows them. */
data class DeveloperDetail(
    val commands: Set<DiagnosticAction>, val frames: List<String>, val journalTail: String?,
    val audio: AudioMetrics, val environmentLines: List<String>, val rawByte7: Int?,
    val commandResult: DiagnosticResult?
)

enum class ScreenMode { Efir, Parking }
enum class Direction { Up, Down }
enum class PauseKind { Step, Seek }
enum class DisabledReason {
    Unresponsive, Disconnected, PermissionPending, Connecting, Unconfirmed,
    @Deprecated("Read the active selection from StationsView")
    EmptySelection,
}
enum class Control {
    TuneFrequency, SelectStation, MoveInSelection, Step, Seek, Start, Stop, CheckConnection,
    RetryPermission, EnterParking, ExitParking, ActivateSelection, SelectRegion,
    DeleteObsoleteRegion, Edit, UpdateCatalog, ConfirmCatalog, ChangeSetting, SetDeveloper,
    RefreshDiagnostics, ExportJournal, RunDiagnostic
}

@JvmInline value class ReceiverId(val value: String)
data class ReceiverOption(val id: ReceiverId, val displayName: String, val binding: ManualBinding? = null,
    val autostartOnReturn: Boolean = true)

/** Retained for source compatibility with UI clients using the old attachment flow. */
sealed interface ManualBinding {
    data object Unavailable : ManualBinding
    data class Candidate(val token: Long) : ManualBinding
    data object Bound : ManualBinding
}

enum class ThemeChoice { Auto, Dark, Light }
enum class ResolvedTheme { Dark, Light }
enum class Palette { Coral, Amber, Plum, Lime }
enum class ScaleMarker { Pin, Flag, Needle, Drop, Stripe }
enum class PsDisplay { Hidden, WhenDifferent, Always }
enum class SignalChoice { Off, Tone, KeyClick, Silence }

enum class DataIssue { LoadFailed, Recovered, SaveFailed }
enum class EditIssue { InvalidName, DuplicateName, InvalidFrequency, DuplicateFrequency, LastSelection, NotFound }
sealed interface CatalogUpdate {
    data object Idle : CatalogUpdate
    data object InProgress : CatalogUpdate
    sealed interface Outcome : CatalogUpdate
    data object AppUpdateRequired : Outcome
    data object NoUpdate : Outcome
    data class Updated(val revision: String) : Outcome
    data object Failed : Outcome
    enum class ZipFailure : Outcome { Read, TooLarge, Incompatible, Install }

    sealed interface Shared : CatalogUpdate
    data object CheckingZip : Shared
    data class ZipReady(val requestId: Long, val revision: String) : Shared
    data object InstallingZip : Shared
    data class ZipResult(val outcome: Outcome) : Shared
}
sealed interface ExportState {
    data object Idle : ExportState
    data object InProgress : ExportState
    data class Exported(val path: String, val sizeBytes: Long) : ExportState
    data object Failed : ExportState
}
enum class DiagnosticAction {
    CheckLink, StepFrequencyUp, StepFrequencyDown, ReturnToFm, ReselectCurrent,
    SeekFrequencyUp, SeekFrequencyDown
}
enum class DiagnosticOutcome { Sent, InvalidFrequency, NotConnected, IncompatibleState, RateLimited, TransportError }
data class DiagnosticResult(val action: DiagnosticAction, val outcome: DiagnosticOutcome)
data class AudioMetrics(
    val bytes: Long?, val badPackets: Long?, val realignments: Int?, val underruns: Int?,
    val maxReadGapMillis: Long?, val longPauses: Int?, val minBufferedFrames: Long?,
    val lostLogRecords: Long?, val logWriteFailures: Long?
)
