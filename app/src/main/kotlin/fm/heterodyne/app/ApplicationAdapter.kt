package fm.heterodyne.app

import android.content.Context
import android.os.SystemClock
import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.ConnectionState
import fm.heterodyne.app.module.ModuleController
import fm.heterodyne.app.module.TransitionState
import fm.heterodyne.app.module.TuneResult
import fm.heterodyne.app.module.isSelectableFrequency
import fm.heterodyne.app.receiver.Receiver
import fm.heterodyne.app.receiver.ReceiverKind
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.ui.contract.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The main looper admits UI intents and publishes snapshots. IO stays with its existing owner. */
class ApplicationAdapter internal constructor(
    context: Context,
    private val module: StationsModule,
    private val session: StationsSession,
    private val diagnostics: StationsDiagnostics,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : RadioUi {
    private val settings = RadioSettings(context)
    private var foreground = false
    private enum class Parking { Closed, Normal, Once }
    private var parking = Parking.Closed
    private val parked get() = parking != Parking.Closed
    private val taps = ParkingTaps(timeSource)
    @Volatile private var epoch = 0L
    private var generation = module.generation
    private val blocked get() = settings.gpsLock && module.driving
    private var wasBlocked = blocked
    private var cursor: Int? = null
    private var playbackRequest = 0L
    private var issue: ActionIssue? = null
    private val requests = mutableMapOf<Control, Long>()
    private var detail: DeveloperDetail? = null
    private var diagnosticResult: DiagnosticResult? = null
    @Volatile private var toolsGeneration = 0L
    private var reading = false
    private var readAt: Long? = null
    private var screen = session.screen
    private var stations = screen.view()
    private var pause = module.transition.pause
    private var deadline = module.transition.pauseView(timeSource)
    private var receptionDeadline: Pair<Long, TimeMark>? = null
    private val profiles get() = module.receiverKinds.map { kind ->
        ReceiverOption(ReceiverId(kind.value), module.receiverName(kind),
            autostartOnReturn = kind != SdrProfile.kind)
    }.readOnly()
    private val snapshots = MutableStateFlow(snapshot())
    override val state = snapshots.asStateFlow()

    init {
        module.changed = ::publish
        session.changed = ::publish
        session.captureAccess = { parkedOnly ->
            val admitted = foreground && (!parkedOnly || parked)
            val current = capture()
            val valid = { admitted && current() }
            valid
        }
        diagnostics.changed = ::publish
    }

    fun foreground(value: Boolean) {
        if (value == foreground) return
        foreground = value
        module.usb.logPlaybackVisibility(value)
        if (!value) {
            taps.reset()
            setParking(Parking.Closed)
        }
        invalidate()
        publish()
    }
    private fun capture(): () -> Boolean {
        val access = epoch
        val receiver = module.currentReceiver()
        return { epoch == access && receiver() }
    }
    private fun invalidate(accessChanged: Boolean = true) {
        if (accessChanged) epoch++
        issue = null
        detail = null
        diagnosticResult = null
        session.clearPublishedEditIssue()
    }
    internal fun interruptParkingTaps() = taps.reset()

    internal fun closeTools() {
        toolsGeneration++
        detail = null
        diagnosticResult = null
        publish()
    }
    private fun setParking(value: Parking) {
        if (parking == value) return
        parking = value
        invalidate()
        session.allowCatalogUpdate(parked)
    }
    internal fun publish() {
        val accessChanged = wasBlocked != blocked && parking != Parking.Once
        if (!blocked) taps.reset()
        wasBlocked = blocked
        if (generation != module.generation || accessChanged) {
            invalidate(accessChanged)
            generation = module.generation
            cursor = null
            if (blocked && parking == Parking.Normal) setParking(Parking.Closed)
        }
        if (screen !== session.screen) {
            val next = session.screen
            val id = next.state?.selectedRegion
            if (id != stations.activeRegionId || id?.let { next.state?.regionSelections(it)?.activeName } != stations.activeSelectionName) {
                issue = null
                cursor = null
            }
            val unchangedLists = screen.state?.selectedRegion == id && screen.directory === next.directory &&
                screen.state?.regions === next.state?.regions && screen.state?.regionNames == next.state?.regionNames
            stations = if (unchangedLists) stations.copy(dataIssue = next.typedDataIssue, editIssue = next.editIssue,
                catalogUpdate = next.update, regionSaveFailedId = next.regionSaveFailedId) else next.view()
            screen = next
        }
        if (pause != module.transition.pause) {
            pause = module.transition.pause
            deadline = module.transition.pauseView(timeSource)
        }
        if (module.transition.target == null && cursor == module.currentStation?.frequencyKhz) cursor = null
        snapshots.value = snapshot()
    }

    private val connected get() = module.moduleState == ConnectionState.Observing
    private val isModule get() = module.selectedReceiver == ReceiverKind.Module
    private val band get() = module.transition.confirmed?.band
    private val developer get() = diagnostics.developerMode.enabled

    private fun receptionView(): ReceptionView? {
        val sample = module.reception ?: return null
        val now = SystemClock.elapsedRealtime()
        val age = sample.ageMillis(now) ?: return null
        // Map each receiver deadline once so unrelated publications keep the same TimeMark.
        val expiry = sample.expiresAtMillis
        val mark = receptionDeadline?.takeIf { it.first == expiry }?.second
            ?: (timeSource.markNow() + (expiry - now).milliseconds).also { receptionDeadline = expiry to it }
        return ReceptionView(sample.level, sample.snrDb, (age / 1_000).toInt(), mark, sample.rawByte7)
    }

    private fun snapshot(): RadioUiState {
        val tune = module.transition
        val confirmed = module.currentStation?.let { stations.station(it.frequencyKhz) }
        val saved = screen.state?.lastStation?.takeUnless { band == Band.AM }?.let { stations.station(it.frequencyKhz) }
        val reason = disabledReason(module.moduleState, tune.state, band, module.selectedReceiver)
        return RadioUiState(if (parked) ScreenMode.Parking else ScreenMode.Efir, module.driving,
            ReceiverView(module.selectedReceiver?.let { ReceiverId(it.value) }, profiles, enumValueOf(module.moduleState.name),
                buildSet {
                    if (module.capabilities.seek) add(Feature.Seek)
                    if (module.capabilities.rds) add(Feature.Rds)
                    if (module.capabilities.fmQuality) add(Feature.FmQuality)
                    if (module.capabilities.signalLevel) add(Feature.SignalLevel)
                }),
            TuningView(confirmed, tune.target?.frequencyKhz, saved, enumValueOf(tune.state.name), deadline, module.seekHintSeconds, module.rds,
                receptionView()),
            PlaybackView(enumValueOf(module.audioState.name), if (module.noFocus) FocusEffect.AutostartDenied else module.focusEffect),
            stations, settings.snapshot(isModule),
            DiagnosticsView(BuildConfig.VERSION_NAME, developer, if (parked) diagnostics.export else ExportState.Idle,
                detail?.copy(commands = commands(), commandResult = diagnosticResult).takeIf { parked && developer },
                rdsGroups = module.rdsGroups.takeIf { parked }),
            java.util.Collections.unmodifiableSet(Control.entries.filterTo(mutableSetOf()) { refusal(it) == null }), reason, issue,
            gpsAvailable = module.gpsAvailable,
            appEdition = if (BuildConfig.FREE_EDITION) AppEdition.FREE else null)
    }

    private fun commands(): Set<DiagnosticAction> = buildSet {
        if (!parked || !developer || !isModule || !connected) return@buildSet
        add(DiagnosticAction.CheckLink)
        when (band) {
            Band.AM -> add(DiagnosticAction.ReturnToFm)
            Band.FM -> {
                add(DiagnosticAction.ReselectCurrent)
                add(DiagnosticAction.StepFrequencyUp)
                add(DiagnosticAction.StepFrequencyDown)
                if (module.capabilities.seek) {
                    add(DiagnosticAction.SeekFrequencyUp)
                    add(DiagnosticAction.SeekFrequencyDown)
                }
            }
            else -> Unit
        }
    }

    private fun refusal(control: Control): RejectReason? {
        if (!foreground) return RejectReason.NotForeground
        return when (control) {
            Control.EnterParking -> RejectReason.WrongMode.takeIf { parked }
            Control.ExitParking -> RejectReason.WrongMode.takeUnless { parked }
            Control.ActivateSelection -> RejectReason.StaleContext.takeIf { stations.activeRegionId == null }
            Control.SelectRegion, Control.DeleteObsoleteRegion, Control.Edit, Control.UpdateCatalog, Control.ConfirmCatalog,
            Control.ChangeSetting, Control.SetDeveloper, Control.ExportJournal, Control.RefreshDiagnostics, Control.RunDiagnostic -> when {
                !parked -> RejectReason.WrongMode
                control == Control.Edit && stations.activeRegionId == null -> RejectReason.StaleContext
                control in listOf(Control.RefreshDiagnostics, Control.RunDiagnostic) && !developer -> RejectReason.WrongMode
                control == Control.RunDiagnostic && !isModule -> RejectReason.Unsupported
                control == Control.RunDiagnostic && !connected -> RejectReason.NotConnected
                control in listOf(Control.ExportJournal, Control.RunDiagnostic) && diagnostics.exportBusy -> RejectReason.Busy
                control == Control.RefreshDiagnostics && reading -> RejectReason.Busy
                control == Control.ConfirmCatalog && session.pendingCatalogId == null -> RejectReason.StaleContext
                control == Control.UpdateCatalog && session.catalogBusy -> RejectReason.Busy
                else -> null
            }
            else -> when {
                parked -> RejectReason.WrongMode
                control == Control.RetryPermission -> RejectReason.IncompatibleState.takeUnless { module.moduleState == ConnectionState.Disconnected }
                control == Control.Stop -> null // Also cancels a pending R25 launch.
                !connected -> RejectReason.NotConnected
                control == Control.Seek && blocked -> RejectReason.WrongMode
                control == Control.Seek && !module.capabilities.seek -> RejectReason.Unsupported
                control == Control.CheckConnection && module.transition.state != TransitionState.Unconfirmed -> RejectReason.IncompatibleState
                control in listOf(Control.TuneFrequency, Control.SelectStation, Control.MoveInSelection, Control.Step, Control.Seek) &&
                    module.transition.state == TransitionState.Seeking -> RejectReason.Busy
                control == Control.Step && pause?.kind == fm.heterodyne.app.receiver.PauseKind.Step -> RejectReason.RateLimited
                control == Control.Seek && pause?.kind == fm.heterodyne.app.receiver.PauseKind.Seek -> RejectReason.RateLimited
                control == Control.SelectStation && stations.catalog.isEmpty() && module.activeEntries.isEmpty() -> RejectReason.StaleContext
                control == Control.MoveInSelection && module.activeEntries.isEmpty() -> RejectReason.IncompatibleState
                control in listOf(Control.Step, Control.Seek) && band != Band.FM -> RejectReason.IncompatibleState
                else -> null
            }
        }
    }

    internal fun tuneForSdrMeasurement(khz: Int, sourceKhz: Int, observer: fm.heterodyne.app.sdr.SdrIqObserver?,
                                       requested: () -> Boolean, done: (TuneResult) -> Unit): Boolean {
        if (!foreground || !parked || module.driving || module.selectedReceiver != SdrProfile.kind || !connected ||
            module.currentStation?.frequencyKhz != sourceKhz || !isSelectableFrequency(Band.FM, khz)) return false
        val current = capture()
        module.cancelAutostart()
        module.usb.measureSdrTune(khz, sourceKhz, observer, { current() && !state.value.moving && requested() }, done)
        return true
    }

    internal fun tuneForModuleMeasurement(khz: Int, sourceKhz: Int, observer: fm.heterodyne.app.module.ModuleRxObserver?,
                                          requested: () -> Boolean, done: (TuneResult) -> Unit): Boolean {
        if (!foreground || !parked || module.driving || !isModule || !connected ||
            module.currentStation?.frequencyKhz != sourceKhz || !isSelectableFrequency(Band.FM, khz)) return false
        val current = capture()
        module.cancelAutostart()
        module.usb.measureModuleTune(khz, sourceKhz, observer, { current() && !state.value.moving && requested() }, done)
        return true
    }

    internal fun importCatalog(read: (android.os.CancellationSignal) -> ByteArray): Boolean {
        // An external share interrupts the tap sequence and can never grant a one-time visit.
        taps.reset()
        if (!parked) {
            if (blocked || refusal(Control.EnterParking) != null) return false
            setParking(Parking.Normal)
        }
        if (refusal(Control.UpdateCatalog) != null) return false
        module.cancelAutostart()
        session.checkCatalog(read)
        publish()
        return true
    }

    override suspend fun dispatch(action: RadioAction): Admission =
        withContext(Dispatchers.Main.immediate) { submit(action) }

    internal fun submit(action: RadioAction): Admission {
        val control = action.control
        if (action != RadioAction.EnterParking) taps.reset()
        if (issue?.control == control) {
            issue = null
            publish()
        }
        refusal(control)?.let { return Admission.Rejected(it) }
        validate(action)?.let { return Admission.Rejected(it) }
        val access = epoch
        val valid = capture()
        // Parking and catalog actions have no receiver target. Their lifetime is the parking session.
        val needsReceiver = when (control) {
            Control.EnterParking, Control.ExitParking, Control.UpdateCatalog, Control.ConfirmCatalog -> false
            else -> true
        }
        if (needsReceiver && !valid()) return Admission.Rejected(RejectReason.StaleContext)
        val request = (requests[control] ?: 0) + 1
        requests[control] = request
        fun completed(reason: RejectReason?) {
            if (epoch == access && requests[control] == request && (valid() || reason == RejectReason.TransportError)) {
                if (reason != null) issue = ActionIssue(control, reason)
                publish()
            }
        }
        when (action) {
            RadioAction.CancelParkingTaps -> return Admission.Accepted
            RadioAction.EnterParking -> when {
                !blocked -> setParking(Parking.Normal)
                taps.press() -> setParking(Parking.Once)
                else -> return Admission.Accepted
            }
            RadioAction.ExitParking -> setParking(Parking.Closed)
            is RadioAction.TuneFrequency, is RadioAction.SelectStation, is RadioAction.MoveInSelection -> {
                val khz = when (action) {
                    is RadioAction.TuneFrequency -> action.frequencyKhz
                    is RadioAction.SelectStation -> checkNotNull(stations.resolve(action))
                    is RadioAction.MoveInSelection -> nextFrequency(action.direction)
                    else -> error("Expected a transition")
                }
                val play = ++playbackRequest
                cursor = khz
                module.cancelAutostart()
                val entryValid = session.stationAccess(action, khz)
                module.usb.tune(khz, { valid() && entryValid() }) { result ->
                    if (epoch != access || !entryValid()) return@tune
                    if (result == null && play == playbackRequest) module.startAudio(reclaim = true)
                    completed(result)
                }
            }
            is RadioAction.Step, is RadioAction.Seek, RadioAction.CheckConnection -> {
                if (action != RadioAction.CheckConnection) { cursor = null; module.cancelAutostart() }
                module.usb.command(valid, { completed(it.reason()) }) { receiver ->
                    when (action) {
                        is RadioAction.Step -> receiver.step(enumValueOf(action.direction.name))
                        is RadioAction.Seek -> receiver.seek(enumValueOf(action.direction.name))
                        else -> if (receiver.transitionState == TransitionState.Unconfirmed) receiver.checkConnection()
                            else TuneResult.IncompatibleState
                    }
                }
            }
            RadioAction.Start -> { playbackRequest++; module.startAudio() }
            RadioAction.Stop -> { playbackRequest++; module.userStop() }
            RadioAction.RetryPermission -> module.usb.retry(valid)
            is RadioAction.SelectRegion -> session.selectRegion(action.id)
            is RadioAction.DeleteObsoleteRegion -> session.deleteObsoleteRegion(action.id)
            is RadioAction.ActivateSelection -> { cursor = null; session.activateSelection(action.name, action.regionId) }
            is RadioAction.Edit -> session.edit(action.change)
            RadioAction.UpdateCatalog -> session.updateCatalog()
            is RadioAction.ConfirmCatalog -> session.confirmCatalog(action.requestId)
            RadioAction.RestoreCatalog -> session.restoreCatalog()
            RadioAction.DismissCatalogResult -> session.dismissCatalogResult()
            is RadioAction.ChangeSetting -> {
                val previous = settings.gpsLock
                settings.apply(action.change) { id ->
                    module.cancelAutostart()
                    module.usb.selectReceiver(ReceiverKind(id.value), valid) { epoch == access && parked }
                }
                if (previous != settings.gpsLock) {
                    parking = Parking.Normal
                    diagnostics.drivingEvent("gpsLock=${settings.gpsLock}")
                }
            }
            is RadioAction.SetDeveloper -> {
                if (developer != action.enabled) invalidate()
                diagnostics.developerMode.setEnabled(action.enabled, parked)
            }
            RadioAction.ExportJournal -> diagnostics.exportJournal(valid)
            RadioAction.RefreshDiagnostics -> {
                reading = true
                readAt = SystemClock.elapsedRealtime()
                val tools = toolsGeneration
                diagnostics.readDetail({ valid() && tools == toolsGeneration }) {
                    reading = false
                    if (valid() && tools == toolsGeneration) detail = it
                    publish()
                }
            }
            is RadioAction.RunDiagnostic -> {
                module.cancelAutostart()
                val tools = toolsGeneration
                module.usb.command({ valid() && tools == toolsGeneration }, { result ->
                    if (tools != toolsGeneration || epoch != access || requests[control] != request) return@command
                    diagnosticResult = DiagnosticResult(action.command, when (result) {
                        TuneResult.BandNotFM -> DiagnosticOutcome.IncompatibleState
                        else -> enumValueOf(result.name)
                    })
                    completed(result.reason())
                }) { it.diagnostic(action.command) }
            }
        }
        publish()
        return Admission.Accepted
    }

    private fun validate(action: RadioAction): RejectReason? = when (action) {
        RadioAction.DismissCatalogResult -> RejectReason.StaleContext.takeUnless { stations.catalogUpdate is CatalogUpdate.ZipResult }
        is RadioAction.ConfirmCatalog -> RejectReason.StaleContext.takeIf { action.requestId != session.pendingCatalogId }
        is RadioAction.TuneFrequency -> RejectReason.InvalidInput.takeUnless { isSelectableFrequency(Band.FM, action.frequencyKhz) }
        is RadioAction.SelectStation -> RejectReason.StaleContext.takeIf { stations.resolve(action) == null }
        is RadioAction.ActivateSelection -> RejectReason.StaleContext.takeIf { action.regionId != stations.activeRegionId || stations.selections.none { it.name == action.name } }
        is RadioAction.SelectRegion -> RejectReason.StaleContext.takeIf { stations.regions.none { it.id == action.id } }
        is RadioAction.DeleteObsoleteRegion -> RejectReason.StaleContext.takeIf { stations.regions.none { it.id == action.id && it.obsolete } }
        is RadioAction.ChangeSetting -> when (val change = action.change) {
            is SettingChange.Receiver -> when {
                profiles.none { it.id == change.id } -> RejectReason.Unsupported
                change.bindingToken != null -> RejectReason.StaleContext
                else -> null
            }
            is SettingChange.SeekLimit -> if (!isModule) RejectReason.Unsupported else RejectReason.InvalidInput.takeUnless { change.seconds in 10..60 step 5 }
            is SettingChange.Ps -> RejectReason.Unsupported.takeUnless { module.capabilities.rds }
            is SettingChange.TransitionSignal -> RejectReason.Unsupported.takeUnless { isModule }
            else -> null
        }
        is RadioAction.Edit -> {
            val ref = action.change.selectionRef
            when {
                ref == null -> null
                ref.regionId != stations.activeRegionId -> RejectReason.StaleContext
                action.change !is SelectionEdit.Create && action.change !is SelectionEdit.Move &&
                    stations.selections.none { it.name == ref.name } -> RejectReason.StaleContext
                else -> null
            }
        }
        is RadioAction.RunDiagnostic -> RejectReason.IncompatibleState.takeUnless { action.command in commands() }
        RadioAction.RefreshDiagnostics -> RejectReason.RateLimited.takeIf { readAt?.let { SystemClock.elapsedRealtime() - it < 1000 } == true }
        else -> null
    }

    private fun nextFrequency(direction: Direction): Int {
        val entries = module.activeEntries
        val index = entries.indexOfFirst { it.frequencyKhz == (cursor ?: module.currentStation?.frequencyKhz) }
        val next = if (index < 0) { if (direction == Direction.Up) 0 else entries.lastIndex }
            else Math.floorMod(index + if (direction == Direction.Up) 1 else -1, entries.size)
        return entries[next].frequencyKhz
    }
}

internal fun TuneResult.reason(): RejectReason? = when (this) {
    TuneResult.Sent -> null
    TuneResult.InvalidFrequency -> RejectReason.InvalidInput
    TuneResult.NotConnected -> RejectReason.NotConnected
    TuneResult.BandNotFM, TuneResult.IncompatibleState -> RejectReason.IncompatibleState
    TuneResult.RateLimited -> RejectReason.RateLimited
    TuneResult.TransportError -> RejectReason.TransportError
}

private fun Receiver.diagnostic(action: DiagnosticAction): TuneResult = when (action) {
    DiagnosticAction.CheckLink -> checkConnection()
    DiagnosticAction.ReturnToFm -> switchBand()
    DiagnosticAction.StepFrequencyUp -> step(fm.heterodyne.app.module.Direction.Up)
    DiagnosticAction.StepFrequencyDown -> step(fm.heterodyne.app.module.Direction.Down)
    DiagnosticAction.SeekFrequencyUp -> seek(fm.heterodyne.app.module.Direction.Up)
    DiagnosticAction.SeekFrequencyDown -> seek(fm.heterodyne.app.module.Direction.Down)
    DiagnosticAction.ReselectCurrent -> (this as? ModuleController)?.reselectCurrent() ?: TuneResult.BandNotFM
}
