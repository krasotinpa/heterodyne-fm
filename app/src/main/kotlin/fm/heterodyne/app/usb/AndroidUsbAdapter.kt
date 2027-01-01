package fm.heterodyne.app.usb

import fm.heterodyne.ui.contract.RejectReason
import fm.heterodyne.ui.contract.RdsGroupRate
import fm.heterodyne.ui.contract.RdsTextView
import fm.heterodyne.app.receiver.ReceiverRds
import fm.heterodyne.app.receiver.ReceiverReception
import fm.heterodyne.app.reason
import fm.heterodyne.app.host.description
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.app.sdr.SdrReceiver
import fm.heterodyne.app.sdr.isSdrCandidate
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import fm.heterodyne.app.AsyncDiagnosticLog
import fm.heterodyne.app.BuildConfig
import fm.heterodyne.app.DiagnosticLog
import fm.heterodyne.app.audio.*
import fm.heterodyne.app.module.*
import fm.heterodyne.app.receiver.Receiver
import fm.heterodyne.app.receiver.ReceiverProfiles
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Application owns one adapter. Discovery, permission and open run on its worker, outside UI. */
class AndroidUsbAdapter(
    private val context: Context,
    private val stationChanged: (Band, Int, Long) -> Unit,
    private val observed: (ReceiverObservation) -> Unit,
    private val audioChanged: (AudioState) -> Unit,
    private val focusChanged: (fm.heterodyne.ui.contract.FocusEffect) -> Unit,
    seekPaused: (Long) -> Unit = {},
    private val autostartPlayback: ((Boolean) -> Unit) -> Unit = { it(false) },
    private val noFocusChanged: (Boolean) -> Unit = {},
    private val readLaunchStation: ((TuneTarget?) -> Unit) -> Unit = { it(null) },
    private val lastFmKhz: () -> Int? = { null },
    private val profiles: ReceiverProfiles = ReceiverProfiles.Module,
    private val additionalReceivers: List<Receiver> = emptyList(),
    private val fixture: fm.heterodyne.app.receiver.ReceiverFixture? = null,
    private val worker: java.util.concurrent.ScheduledExecutorService = moduleWorker(),
) {
    private val preferences = fm.heterodyne.app.host.ReceiverPreferences(
        context.getSharedPreferences("receiver", Context.MODE_PRIVATE))
    private val selection = fm.heterodyne.app.receiver.ReceiverSelection(profiles.kinds, preferences.kind, preferences::selectKind)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    val frames = fm.heterodyne.app.DiagnosticFrames()
    // Journal reads wait for the Journal thread; keep them off the Module thread so commands and detach never queue behind disk IO.
    private val journalReader = Executors.newSingleThreadExecutor { task -> Thread(task, "JournalReader").apply { isDaemon = true } }
    // Probe worker only enqueues; persistent writes belong to AsyncDiagnosticLog. No USB operation.
    fun probeEvent(text: String) { log.event(text) }

    internal fun logPlaybackVisibility(visible: Boolean) {
        if (!playbackServiceActive) return
        val selected = receiver as? MonoFmReceiver ?: return
        if (selected.kind != SdrProfile.kind) return
        val audio = selected.audioCounters
        if (audio.state != AudioState.Starting && audio.state != AudioState.Playing) return
        val observedAtMs = System.currentTimeMillis()
        val visibility = if (visible) "foreground" else "background"
        val pcm = selected.pcmDiagnostics()?.let {
            "iqBlocks=${it.iqBlocks} pcmQueued=${it.queued.coerceAtLeast(0)} pcmDropped=${it.dropped}"
        } ?: "pcm=unavailable"
        log.event("sdr6 visibility=$visibility observedAtMs=$observedAtMs state=${audio.state} " +
            "pcmBytes=${audio.bytes} underruns=${audio.underruns} longPauses=${audio.longPauses} $pcm ${focus.status}")
    }
    fun readJournal(valid: () -> Boolean = { true }, done: (String) -> Unit) { journalReader.execute {
        if (!valid()) { done(""); return@execute }
        done(try { log.readTail(32768) } catch (_: Exception) { "Не удалось прочитать Журнал" })
    } }
    fun exportJournal(store: fm.heterodyne.app.DownloadStore,
                      valid: () -> Boolean, done: (Result<fm.heterodyne.app.JournalExportResult>?) -> Unit) {
        // Snapshot inside the read barrier (ring is capped at 10 MB); slow storage then never stalls the Journal thread.
        journalReader.execute { done(if (!valid()) null else runCatching {
            val snapshot = java.io.ByteArrayOutputStream().also(log::copyTo).toByteArray()
            fm.heterodyne.app.JournalExport(store).save { it.write(snapshot) }
        }) }
    }
    /** Both admission and the eventual worker result belong to the initiating context. */
    internal fun command(valid: () -> Boolean, result: (TuneResult) -> Unit,
                         perform: (Receiver) -> TuneResult) {
        worker.execute {
            if (!valid()) return@execute
            val outcome = receiver?.let(perform) ?: TuneResult.NotConnected
            postOutcome(outcome, valid) { result(outcome) }
        }
    }

    // A failed send may synchronously disconnect its own receiver. Report that failure
    // in the disconnected generation, until another session or screen supersedes it.
    private fun postOutcome(result: TuneResult, valid: () -> Boolean, deliver: () -> Unit) {
        val generation = connectionGeneration
        main.post {
            if (valid() || (result == TuneResult.TransportError && generation == connectionGeneration)) deliver()
        }
    }

    private data class PendingTune(val valid: () -> Boolean, val failed: (TuneResult) -> Unit)
    private var pendingTune: PendingTune? = null

    internal fun tune(khz: Int, valid: () -> Boolean, done: (RejectReason?) -> Unit) {
        worker.execute {
            if (!valid()) return@execute
            val selected = receiver
            val result = selected?.select(Band.FM, khz) ?: TuneResult.NotConnected
            val retained = selected?.snapshot?.target == TuneTarget(Band.FM, khz)
            if (retained) pendingTune = PendingTune(valid) { failure ->
                postOutcome(failure, valid) { done(failure.reason()) }
            }
            val reason = when {
                result != TuneResult.RateLimited -> result.reason()
                retained -> null // The controller kept the latest target until playSelect is due.
                else -> RejectReason.Busy
            }
            postOutcome(result, valid) { done(reason) }
        }
    }
    internal fun measureSdrTune(khz: Int, sourceKhz: Int, observer: fm.heterodyne.app.sdr.SdrIqObserver?,
                                valid: () -> Boolean, done: (TuneResult) -> Unit) {
        worker.execute {
            val playing = (receiver as? MonoFmReceiver)?.takeIf { it.audioCounters.state == AudioState.Playing }
            val result = if (valid() && playing != null) playing.observeTune(khz, sourceKhz, observer, valid)
                else TuneResult.IncompatibleState
            main.post { done(result) }
        }
    }

    internal fun measurementRds(epoch: Long): fm.heterodyne.app.rds.RdsReadout? {
        val selected = receiver as? MonoFmReceiver ?: return null
        return selected.measurementRds(epoch).takeIf { receiver === selected }
    }

    internal fun measureModuleTune(khz: Int, sourceKhz: Int, observer: ModuleRxObserver?,
                                   valid: () -> Boolean, done: (TuneResult) -> Unit) {
        worker.execute {
            val selected = receiver as? ModuleController
            val eligible = { valid() && receiver === selected && selected?.audioCounters?.state == AudioState.Playing }
            val result = selected?.measureTune(khz, sourceKhz, eligible, observer) ?: TuneResult.IncompatibleState
            main.post { done(result) }
        }
    }

    private val manager by lazy { context.getSystemService(UsbManager::class.java) }
    private val log by lazy {
        AsyncDiagnosticLog(create = {
            DiagnosticLog(java.io.File(context.filesDir, "module-diagnostics"),
                receiverKind = if (fixture == null) fm.heterodyne.app.receiver.ReceiverKind.Module
                    else fm.heterodyne.app.receiver.ReceiverKind("preflight")).also {
                it.buildVersion(context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown")
            }
        }, eventKind = { selection.selectedKind.takeIf { fixture == null } },
            priority = { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) })
    }
    private val hardwareTransport by lazy { AndroidUsbTransport(manager) { audio.stop() } }
    private val transport: UsbTransport get() = fixture?.transport ?: hardwareTransport
    private var activeDeviceId: String? = null
    private val sdr by lazy {
        if (fixture == null && SdrProfile.kind in profiles.kinds) SdrReceiver(context, log::event) else null
    }
    private val sdrInventoryEpoch = java.util.concurrent.atomic.AtomicLong()
    private var nextInventoryAt = 0L
    private var blockedSdrId: String? = null
    private fun selectedSdr() = if (selection.selectedKind == SdrProfile.kind) sdr else null

    private var permissionEpoch = 0L
    private var openingStation: TuneTarget? = null
    private var pendingOpening = false
    private var openingRequestedAt = 0L
    @Volatile var connectionGeneration = 0L
        private set
    private fun postCurrent(action: () -> Unit) {
        val generation = connectionGeneration
        main.post { if (generation == connectionGeneration) action() }
    }

    private var returnGeneration = 0L
    private fun moduleReturning() {
        launch.cancel()
        val connection = connectionGeneration
        val token = returnGeneration
        // Enqueue storage before any new RX can save the returned Module's frequency.
        readLaunchStation { station -> worker.execute {
            if (connection != connectionGeneration || cancellation.isCancelled(token) || closing) return@execute
            launchGeneration = token
            launch.moduleReturn(autostartEnabled(), station)
        } }
    }
    private fun autostartEnabled() =
        context.getSharedPreferences("autostart", Context.MODE_PRIVATE).getBoolean("enabled", true)
    private val controller: ModuleController by lazy { ModuleController(transport, log,
        clock = { android.os.SystemClock.elapsedRealtime() },
        onReadAudioCounters = { audio.snapshot }, onStartAudio = { audio.play() }, onStopAudio = { audio.stop() },
        moduleReturning = ::moduleReturning,
        transitionStarted = { signal ->
            val method = if (!signal) TransitionSignalMethod.Off else fm.heterodyne.app.host.TransitionSignalPreferences.readMethod(
                context.getSharedPreferences("transition-signal", Context.MODE_PRIVATE))
            postCurrent { transitionSignal.begin(method) }
        },
        transitionCommandSent = { sentAt -> postCurrent { transitionSignal.commandSent(sentAt) } },
        transitionChanged = { state ->
            when (state) {
                TransitionState.Unconfirmed, TransitionState.Unresponsive, TransitionState.Disconnected ->
                    postCurrent { transitionSignal.stop() }
                else -> Unit
            }
        },
        transitionConfirmed = { postCurrent { transitionSignal.confirm() } },
        deferredFailure = { pendingTune?.failed?.invoke(it) }, beforeTick = ::guardPending,
        seekLimitMillis = { fm.heterodyne.app.host.SeekPreferences.readSeconds(
            context.getSharedPreferences("seek", Context.MODE_PRIVATE)).toLong() * 1000 },
        frameObserved = { direction, bytes -> frames.accept(direction, bytes, System.currentTimeMillis()) }, stationChanged = { band, frequency ->
            val generation = connectionGeneration
            if (frequency != null && selection.selectedKind == fm.heterodyne.app.receiver.ReceiverKind.Module)
                postCurrent { stationChanged(band, frequency, generation) }
        }, changed = { state ->
            if (state == ConnectionState.Open || state == ConnectionState.Disconnected) connectionGeneration++
            if (state == ConnectionState.Disconnected) {
                pendingOpening = false
                cancellation.cancel()
                returnGeneration = cancellation.capture()
                main.post { transitionSignal.stop() }
                playbackStopping = playbackServiceActive
                frames.resetConnection()
            }
            publishSelection()
        }, transitionObserved = { publishSelection() },
        seekPaused = { remaining -> postCurrent { seekPaused(remaining) } }) }
    private fun guardPending() {
        if (pendingTune?.valid?.invoke() == false) controller.discardUnsentTarget()
        if (controller.target == null) pendingTune = null
        launch.guardPendingWork()
    }
    private val cancellation = AutostartGeneration()
    @Volatile private var launchGeneration = cancellation.capture()
    @Volatile private var playbackServiceActive = false
    @Volatile private var playbackStopping = false
    @Volatile private var pendingAutostart: ((Boolean) -> Unit)? = null
    private fun audioActive() = receiver?.audioCounters?.state in listOf(AudioState.Starting, AudioState.Playing)
    private fun playbackActive() = playbackServiceActive || audioActive() || focus.playbackActive
    private val routedReceivers by lazy {
        (additionalReceivers + listOfNotNull(sdr)).map { control ->
            if (control is FmIqInput) {
                val diagnostic = BuildConfig.SDR_AUDIO_DIAGNOSTICS && control is SdrReceiver
                val source = if (diagnostic) FmPcmSource(control, millis = android.os.SystemClock::elapsedRealtime,
                    iqTrace = { control.audioTrace = it })
                else FmPcmSource(control, millis = android.os.SystemClock::elapsedRealtime)
                val playback = createPlayback(source, null)
                if (diagnostic) {
                    playback.diagnosticTrace = { launch ->
                        val observer = (launch ?: context.applicationContext as? SdrAudioObserver.Provider)?.stationReady()
                        val mode = SdrAudioMode.read(context)
                        log.event("SDR6 audio diagnostics mode=${mode.label}")
                        SdrAudioTrace(java.io.File(context.filesDir, "sdr-audio"), mode, observer)
                    }
                    playback.diagnosticSave = { trace, completed, state -> journalReader.execute {
                        runCatching { trace.save(completed, state) }.fold(
                            { log.event("SDR6 audio diagnostics saved=${it.name}") },
                            { log.event("SDR6 audio diagnostics save failed: ${it.javaClass.simpleName}") })
                    } }
                }
                MonoFmReceiver(control, source, playback)
            } else control
        }
    }
    private val receiver: Receiver? get() = when (selection.selectedKind) {
        fm.heterodyne.app.receiver.ReceiverKind.Module -> controller
        else -> routedReceivers.singleOrNull { it.kind == selection.selectedKind }
    }
    private val launchWindow = LaunchAutostart.Window()
    private var launchInstance: LaunchAutostart? = null
    private val launch: LaunchAutostart get() = launchInstance ?: createLaunch().also { launchInstance = it }
    private fun createLaunch() = LaunchAutostart(receiver, log,
        clock = { android.os.SystemClock.elapsedRealtime() },
        requestFocus = { completed ->
            val token = launchGeneration
            main.post {
                val acquired = if (!cancellation.isCancelled(token) && !playbackActive()) focus.acquireForAutostart() else null
                val lease = acquired?.let { AudioFocusLease(it.granted) { main.post { it.release() } } }
                worker.execute { completed(lease) }
            }
        },
        startPlayback = { completed ->
            val token = launchGeneration
            pendingAutostart = completed
            main.post {
                if (cancellation.isCancelled(token) || closing || !launch.startingPlayback || pendingAutostart !== completed) {
                    worker.execute { completeAutostart(completed, false) }
                } else {
                    autostartPlayback { accepted ->
                        if (!accepted) worker.execute { completeAutostart(completed, false) }
                        // Success is completed by playAudio, after playback takes focus ownership.
                    }
                }
            }
        },
        noFocusChanged = { denied -> val token = launchGeneration; postCurrent { if (!denied || !cancellation.isCancelled(token)) noFocusChanged(denied) } },
        cancelled = { cancellation.isCancelled(launchGeneration) },
        isPlaying = ::playbackActive, isPlaybackStopping = { playbackStopping }, window = launchWindow)

    fun openingGeneration(): Long = cancellation.capture()
    fun openApplication(station: TuneTarget?, generation: Long, sdrGeneration: Long? = null) {
        worker.execute {
            if (cancellation.isCancelled(generation)) return@execute
            if (selection.selectedKind == SdrProfile.kind) {
                if (sdrGeneration != connectionGeneration || receiver?.state != ConnectionState.Observing) return@execute
            } else if (sdrGeneration != null) return@execute
            launchGeneration = generation
            openingRequestedAt = android.os.SystemClock.elapsedRealtime()
            openingStation = station
            pendingOpening = true
            startPendingOpening()
        }
    }
    private fun startPendingOpening() {
        if (!pendingOpening || !selection.discovered || receiver == null) return
        pendingOpening = false
        if (android.os.SystemClock.elapsedRealtime() - openingRequestedAt >= 30000) return
        if (selection.selectedKind == SdrProfile.kind &&
            receiver?.state != ConnectionState.Observing) return
        launch.open(autostartEnabled(), openingStation)
    }
    fun cancelAutostart() {
        cancellation.cancel()
        worker.execute { pendingOpening = false; launch.cancel() }
    }
    private fun completeAutostart(completed: (Boolean) -> Unit, started: Boolean) {
        if (pendingAutostart === completed) pendingAutostart = null
        completed(started)
    }

    private var playbackStopped: (() -> Unit)? = null
    @Volatile private var closing = false
    private val sink by lazy { AudioTrackSink() }
    private val audioManager by lazy { context.getSystemService(android.media.AudioManager::class.java) }
    private val transitionSignal: TransitionSignal by lazy {
        TransitionSignal(StaticTransitionTone(), log,
            { !closing && audio.snapshot.state == AudioState.Playing },
            clock = { android.os.SystemClock.elapsedRealtime() },
            schedule = { delay, task -> main.postDelayed({ task() }, delay) },
            silence = { focus.setTransitionSilence(it) },
            keyClickOutput = StaticTransitionTone(fm.heterodyne.app.audio.transitionKeyClick()),
            systemKeyClick = { volume ->
                // -1f задаёт громкость платформы, 0.3f передаёт DUCK; после запуска эффект неуправляем.
                audioManager.playSoundEffect(android.media.AudioManager.FX_KEY_CLICK, volume)
            })
    }
    private val focus: AudioFocusController by lazy { AudioFocusController(AndroidAudioFocusManager(
        audioManager), sink, log, effectChanged = focusChanged, signalVolume = transitionSignal::setFocusVolume) }
    private val audio: AudioPlayback by lazy {
        createPlayback(fixture?.source ?: UsbIsoSource { hardwareTransport.fileDescriptor }, fixture?.audioPort ?: hardwareTransport)
    }
    private fun createPlayback(source: AudioSource, port: UsbAudioPort?): AudioPlayback =
        AudioPlayback({ receiver?.state == ConnectionState.Observing }, source, sink, port, log, focus,
            threadFactory = { task -> Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                task.run()
            }, "Audio") }, onMain = { task -> main.post { task() } },
            pauseContext = { if (port == null) focus.status else controller.pauseContext(android.os.SystemClock.elapsedRealtime()) + ", " + focus.status }) { counters ->
            postCurrent {
                if (counters.state != AudioState.Playing) transitionSignal.stop()
                audioChanged(counters.state)
            }
            if (counters.state in listOf(AudioState.Stopped, AudioState.Failed)) finishPlayback()
        }
    val audioCounters get() = (receiver?.audioCounters ?: AudioCounters()).copy(lostLogRecords = log.lostRecords,
        logWriteFailures = log.writeFailures)
    private val permissionAction = "${context.packageName}.USB_PERMISSION"
    private val instance = java.util.UUID.randomUUID().toString()
    private var started = false
    private var polling: java.util.concurrent.ScheduledFuture<*>? = null
    // No implicit attach filter for the generic Realtek VID/PID. Some hosts only
    // deliver the attach intent to activities, so also refresh the passive list.
    private fun pollCandidates() {
        if (fixture != null || SdrProfile.kind !in profiles.kinds) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextInventoryAt) return
        nextInventoryAt = now + 1000
        try {
            if (selection.selectedKind == SdrProfile.kind ||
                !selection.discovered && manager.deviceList.values.any { it.isSdrCandidate() }) discover()
        } catch (_: Exception) { receiverError() }
    }

    private val broadcasts = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            if (device != null && device.vendorId == SdrProfile.vendorId && device.productId == SdrProfile.productId) {
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        sdr?.detached(device.deviceName)
                        sdrInventoryEpoch.incrementAndGet()
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> sdrInventoryEpoch.incrementAndGet()
                }
            }
            worker.execute {
                try {
                    when (intent.action) {
                        UsbManager.ACTION_USB_DEVICE_ATTACHED -> discover()
                        UsbManager.ACTION_USB_DEVICE_DETACHED -> device?.let {
                            if (blockedSdrId == it.deviceName) blockedSdrId = null
                            moduleGone(it.deviceName)
                            discover()
                        }
                        permissionAction -> {
                            val uri = intent.data
                            if (uri?.authority != instance) return@execute
                            if (uri.pathSegments.firstOrNull()?.toLongOrNull() != permissionEpoch) return@execute
                            val token = uri.lastPathSegment?.toLongOrNull() ?: return@execute
                            val id = activeDeviceId ?: return@execute
                            if (selection.selectedKind == SdrProfile.kind) {
                                if (receiver?.state != ConnectionState.PermissionPending) return@execute
                                val candidates = manager.deviceList.values.filter { it.isSdrCandidate() }
                                val current = candidates.singleOrNull()?.takeIf { it.deviceName == id }
                                if (current == null) {
                                    if (candidates.any { it.deviceName == id }) blockedSdrId = id
                                    moduleGone(id)
                                    return@execute
                                }
                                val granted = manager.hasPermission(current)
                                receiver?.permissionResult(token, granted)
                                if (receiver?.state == ConnectionState.DeviceFound) {
                                    blockedSdrId = id
                                    moduleGone(id)
                                }
                            } else {
                                val current = manager.deviceList[id]
                                receiver?.permissionResult(token, current != null && manager.hasPermission(current))
                            }
                            publishSelection()
                        }
                    }
                } catch (_: Exception) { receiverError() }
            }
        }
    }
    fun start() {
        if (started) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        // USB permission replies have a URI, while attach and detach have no data.
        val permission = IntentFilter(permissionAction).apply { addDataScheme("heterodyne-usb") }
        if (fixture == null) for (events in listOf(filter, permission)) {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(broadcasts, events, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(broadcasts, events)
        }
        started = true
        polling = worker.scheduleWithFixedDelay({
            pollCandidates()
            if (selection.selectedKind == fm.heterodyne.app.receiver.ReceiverKind.Module) {
                audio.receive()
                if (audio.moduleDetached) controller.deviceId?.let { moduleGone(it) }
                controller.receive()
                if (controller.capabilities.rds || controller.reception != published?.reception) publishSelection()
            } else {
                (receiver as? MonoFmReceiver)?.playback?.receive()
                if (activeDeviceId != null && selectedSdr()?.state == ConnectionState.Disconnected) receiverError()
                publishSelection()
            }
            launch.tick()
        }, 0, 10, TimeUnit.MILLISECONDS)
        worker.execute { try { discover() } catch (_: Exception) { receiverError() } }
    }
    fun wheelSelect(frequencyKhz: Int, valid: () -> Boolean) {
        cancelAutostart()
        command(valid, {}) { pendingTune = null; it.select(Band.FM, frequencyKhz) }
    }
    fun wheelSeek(direction: Direction, valid: () -> Boolean) {
        cancelAutostart()
        command(valid, {}) { it.seek(direction) }
    }
    fun retry(valid: () -> Boolean = { true }) {
        worker.execute {
            if (!valid()) return@execute
            try { discover(retrySdrPermission = selection.selectedKind == SdrProfile.kind) }
            catch (_: Exception) { receiverError() }
        }
    }
    private fun receiverError() {
        if (selection.selectedKind == fm.heterodyne.app.receiver.ReceiverKind.Module) controller.error()
        else if (selection.selectedKind == SdrProfile.kind) {
            activeDeviceId?.let {
                blockedSdrId = it
                moduleGone(it)
            }
            publishSelection()
        } else { receiver?.stopAudio(); receiver?.close(); publishSelection() }
    }
    fun playAudio(autostart: Boolean, started: () -> Unit, stopped: () -> Unit, valid: () -> Boolean,
                  observer: SdrAudioObserver.Provider? = null) {
        if (closing) { stopped(); return }
        if (!autostart) cancelAutostart()
        playbackServiceActive = true
        worker.execute {
            val completed = if (autostart) pendingAutostart else null
            if (closing || !valid() || (autostart && (cancellation.isCancelled(launchGeneration) || !launch.startingPlayback))) {
                completed?.let { completeAutostart(it, false) }
                if (!audioActive()) stopped() // A cancelled old start cannot stop an already playing service.
                return@execute
            }
            playbackStopped = stopped
            val rtl = selectedSdr()
            val ready = rtl == null || rtl.preparePlayback(lastFmKhz() ?: 90300)
            val playing = ready && valid() && when (val target = receiver) {
                is MonoFmReceiver -> target.playAudio(observer)
                else -> target?.playAudio() == true
            }
            if (rtl != null && !playing && !audioActive()) rtl.stopAudio()
            completed?.let { completeAutostart(it, playing) }
            if (playing || audioActive()) main.post { if (valid() && playbackServiceActive) started() }
            if (!playing && !audioActive()) finishPlayback()
        }
    }
    fun reclaimAudioFocus(completed: () -> Unit) {
        if (!closing && playbackServiceActive) { focus.reclaim(); completed() }
    }
    fun updatePlaybackService(active: Boolean) {
        playbackServiceActive = active
        if (!active) worker.execute { receiver?.stopAudio(); playbackStopping = false }
    }
    fun stopAudio() {
        if (!closing) worker.execute { receiver?.stopAudio() }
    }
    private fun finishPlayback() {
        val stopped = playbackStopped ?: return
        playbackStopped = null
        main.post { stopped() }
    }
    private fun moduleGone(deviceId: String) {
        if (activeDeviceId != deviceId) return
        activeDeviceId = null
        permissionEpoch++
        if (selection.selectedKind == SdrProfile.kind) {
            sdr?.detached(deviceId)
            pendingOpening = false
            cancellation.cancel()
        }
        if (selection.selectedKind != fm.heterodyne.app.receiver.ReceiverKind.Module) {
            connectionGeneration++
            launch.cancel()
            receiver?.stopAudio()
            receiver?.close()
            publishSelection()
            return
        }
        if (controller.deviceId != deviceId) return
        audio.onModuleDetached()
        controller.detach(deviceId)
        audio.acknowledgeDetach()
    }
    fun selectReceiver(kind: fm.heterodyne.app.receiver.ReceiverKind, current: () -> Boolean, parked: () -> Boolean) {
        worker.execute {
            if (!current() || !parked() || kind !in profiles.kinds || kind == selection.selectedKind) return@execute
            pendingOpening = false
            launch.cancel()
            // stopAudio ждёт завершения звукового потока до закрытия USB (ADR 0004).
            if (receiver?.stopAudio() == false || !current() || !parked()) return@execute
            val pendingSdrId = activeDeviceId.takeIf {
                selection.selectedKind == SdrProfile.kind && receiver?.state == ConnectionState.PermissionPending
            }
            receiver?.close()
            activeDeviceId = null
            permissionEpoch++
            if (pendingSdrId != null) blockedSdrId = pendingSdrId
            // Закрытие USB синхронное: движение могло начаться за это время (R28). Тогда остаётся прежний выбор.
            if (!selection.select(kind, parked())) {
                publishSelection()
                discover()
                return@execute
            }
            connectionGeneration++
            launchInstance = null
            publishSelection()
            discover()
        }
    }

    private var published: ReceiverObservation? = null
    private fun publishSelection() {
        val selected = receiver
        val connection = selected?.state ?: ConnectionState.Disconnected
        val snapshot = selected?.snapshot?.takeIf { connection == ConnectionState.Observing }
            ?: TransitionSnapshot(TransitionState.Disconnected, null, null)
        val settled = snapshot.state == TransitionState.Idle || snapshot.state == TransitionState.CommandPause
        val rds = if (selected?.capabilities?.rds == true && snapshot.confirmed?.band == Band.FM &&
            snapshot.target == null && settled) {
            selected.rds?.takeIf { it.frequencyKhz == snapshot.confirmed.frequencyKhz &&
                android.os.SystemClock.elapsedRealtime() - it.lastGroupMillis in 0 until ReceiverRds.TIMEOUT_MILLIS
            }?.let { RdsTextView(it.ps, it.radioText) }
        } else null
        // A late FM confirmation is valid even while R26 retains the seek timeout message.
        val reception = if (selected != null && snapshot.confirmed?.band == Band.FM && snapshot.target == null &&
            (selected.capabilities.fmQuality && settled ||
                selected.capabilities.signalLevel && (settled || snapshot.state == TransitionState.SeekIncomplete)))
            selected.reception else null
        val next = ReceiverObservation(connectionGeneration, selection.selectedKind, selected?.capabilities,
            connection, snapshot, selected?.audioCounters?.state ?: AudioState.Stopped, (selected as? MonoFmReceiver)?.rdsGroups, rds, reception)
        if (published == next) return
        val previous = published
        published = next
        if (next.kind != fm.heterodyne.app.receiver.ReceiverKind.Module &&
            next.audio in listOf(AudioState.Stopped, AudioState.Failed)) finishPlayback()
        postCurrent {
            observed(next)
            if (next.kind != fm.heterodyne.app.receiver.ReceiverKind.Module && next.tuning.confirmed != previous?.tuning?.confirmed)
                next.tuning.confirmed?.let { stationChanged(it.band, it.frequencyKhz, next.generation) }
        }
    }

    private var fixtureConnected = true
    internal fun setFixtureConnected(connected: Boolean) {
        checkNotNull(fixture)
        worker.execute {
            if (fixtureConnected != connected) {
                fixtureConnected = connected
                if (!connected) activeDeviceId?.let(::moduleGone)
                discover()
            }
        }
    }

    private fun discover(retrySdrPermission: Boolean = false) {
        if (closing) return
        val inventoryEpoch = sdrInventoryEpoch.get()
        val inventory = if (fixture == null) manager.deviceList.values else emptyList()
        val usbCandidates = if (SdrProfile.kind in profiles.kinds) inventory.filter { it.isSdrCandidate() } else emptyList()
        val devices = fixture?.let {
            if (fixtureConnected) listOf(it.profile) + it.otherDevices else it.otherDevices.filterNot { profile -> profile.kind == SdrProfile.kind }
        } ?: inventory.mapNotNull { device ->
            val profile = UsbDiscovery.find(device.description(), profiles)
            profile?.takeIf { it.kind != SdrProfile.kind || device in usbCandidates }
        }
        val sdrCandidates = devices.filter { it.kind == SdrProfile.kind }
        val candidate = sdrCandidates.singleOrNull()
        if (sdrCandidates.none { it.deviceId == blockedSdrId }) blockedSdrId = null
        val before = selection.selectedKind
        selection.discover(devices)
        if (before != selection.selectedKind) { connectionGeneration++; launchInstance?.cancel(); launchInstance = null }
        publishSelection()
        startPendingOpening()
        val selected = receiver ?: return
        val profile = if (selection.selectedKind == SdrProfile.kind) {
            if (inventoryEpoch != sdrInventoryEpoch.get()) return
            val active = activeDeviceId
            if (active != null) {
                if (candidate?.deviceId != active) {
                    if (selected.state == ConnectionState.PermissionPending && sdrCandidates.any { it.deviceId == active }) {
                        blockedSdrId = active
                    }
                    moduleGone(active)
                } else if (selected.state == ConnectionState.Disconnected ||
                    selected.state == ConnectionState.Observing && fixture == null &&
                    !manager.hasPermission(usbCandidates.single())) receiverError()
                else return
            }
            if (candidate == null) return
            // A previous session may still be releasing its descriptor after a stop timeout.
            if (!selected.stopAudio()) return
            selected.close()
            if (inventoryEpoch != sdrInventoryEpoch.get()) return
            candidate
        } else devices.firstOrNull { it.kind == selection.selectedKind } ?: return
        if (selected === controller && controller.deviceId != null && controller.deviceId != profile.deviceId) return
        val isSdr = profile.kind == SdrProfile.kind
        val sdrDevice = if (isSdr && fixture == null) currentSdr(profile.deviceId) ?: return else null
        val sdrPermission = sdrDevice != null && manager.hasPermission(sdrDevice)
        if (isSdr) {
            val blocked = profile.deviceId == blockedSdrId && !sdrPermission && !retrySdrPermission
            if (inventoryEpoch != sdrInventoryEpoch.get() || blocked) return
            connectionGeneration++
        }
        activeDeviceId = profile.deviceId
        selected.found(profile)
        val token = selected.requestPermission() ?: return
        val device = if (fixture != null) null else if (isSdr) sdrDevice else manager.deviceList[profile.deviceId]
        if (fixture == null && device == null) return
        val granted = fixture != null || if (isSdr) sdrPermission else manager.hasPermission(checkNotNull(device))
        if (isSdr && inventoryEpoch != sdrInventoryEpoch.get()) {
            moduleGone(profile.deviceId)
            return
        }
        if (granted) selected.permissionResult(token, true)
        else {
            val intent = Intent(permissionAction).setPackage(context.packageName)
                .setData(Uri.parse("heterodyne-usb://$instance/$permissionEpoch/$token"))
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            manager.requestPermission(device, pending)
        }
        publishSelection()
    }
    private fun currentSdr(id: String) = manager.deviceList.values.singleOrNull { it.isSdrCandidate() }
        ?.takeIf { it.deviceName == id }

    fun close() {
        if (!started) return
        if (fixture == null) context.unregisterReceiver(broadcasts)
        started = false
        polling?.cancel(false)
        closing = true
        postCurrent { transitionSignal.stop() }
        worker.execute { try { launch.cancel(); receiver?.close() } finally { log.close(); worker.shutdown() } }
    }
}

/** Tuning and USB permission stay with the device-specific control backend. */
private class MonoFmReceiver(private val control: Receiver, private val source: FmPcmSource, val playback: AudioPlayback) : Receiver by control {
    override val capabilities = fm.heterodyne.app.receiver.ReceiverCapabilities(false, false, false, false, false,
        fmQuality = control.capabilities.fmQuality)
    override val rds: ReceiverRds? get() {
        val khz = snapshot.confirmed?.frequencyKhz ?: return null
        val fields = source.rds?.display ?: return null
        return ReceiverRds(khz, fields.ps, fields.radioText, fields.lastGroupMillis)
    }
    fun observeTune(khz: Int, sourceKhz: Int, observer: fm.heterodyne.app.sdr.SdrIqObserver?, valid: () -> Boolean) =
        (control as? SdrReceiver)?.observeTune(khz, valid, observer, sourceKhz) ?: TuneResult.IncompatibleState
    fun measurementRds(epoch: Long): fm.heterodyne.app.rds.RdsReadout? {
        val sdr = control as? SdrReceiver ?: return null
        if (sdr.tuningEpoch != epoch) return null
        return source.rds.takeIf { sdr.tuningEpoch == epoch }
    }
    val rdsGroups get() = source.rds?.let { RdsGroupRate(it.accepted, it.possible) }
    override val audioCounters get() = playback.snapshot
    fun pcmDiagnostics() = source.diagnostics()
    override fun playAudio() = playAudio(null)
    fun playAudio(observer: SdrAudioObserver.Provider?) = !source.stopPending && playback.play(observer)
    override fun stopAudio(): Boolean {
        val retry = source.stopPending
        if (!playback.stop()) return false // The audio thread must finish before a retry on this worker.
        if (retry && source.stopPending) {
            try { source.close() } catch (_: Exception) { return false }
        }
        return !source.stopPending && (control !is SdrReceiver || control.stopAudio())
    }
    override fun close() { if (stopAudio()) control.close() }
}

/**
 * USB lifecycle is separate from radio commands; only ModuleController owns TX policy.
 * openDevice -> claim IF 2 and IF 3, force=false; close releases those claims and connection.
 * Audio borrows that connection, claims IF 1 force=true, and selects alt 1.
 * No IF 0 claim, line coding, DTR/RTS or CDC control transfers. Not tested on hardware.
 */
private class AndroidUsbTransport(
    private val manager: UsbManager,
    private val beforeClose: () -> Boolean,
) : UsbTransport, UsbAudioPort {
    private var connection: UsbDeviceConnection? = null
    private var device: UsbDevice? = null
    private var audioInterface: UsbInterface? = null
    private var audioAlt0: UsbInterface? = null
    var fileDescriptor = -1; private set
    private val claimed = mutableListOf<UsbInterface>()
    private var output: android.hardware.usb.UsbEndpoint? = null
    private var input: android.hardware.usb.UsbEndpoint? = null
    override fun open(profile: DeviceProfile) {
        check(connection == null)
        val device = checkNotNull(manager.deviceList[profile.deviceId])
        check(manager.hasPermission(device))
        check(UsbDiscovery.find(device.description()) != null)
        connection = checkNotNull(manager.openDevice(device))
        fileDescriptor = checkNotNull(connection).fileDescriptor
        this.device = device
        try {
            for (number in listOf(profile.controlInterface, profile.dataInterface)) {
                val item = (0 until device.interfaceCount).map(device::getInterface)
                    .single { it.id == number && it.alternateSetting == 0 }
                check(connection!!.claimInterface(item, false))
                claimed.add(item)
                if (number == profile.dataInterface) {
                    val endpoints = (0 until item.endpointCount).map(item::getEndpoint)
                    input = endpoints.single { it.address == profile.bulkIn }
                    output = endpoints.single { it.address == profile.bulkOut }
                }
            }
        } catch (failure: Exception) { close(); throw failure }
    }
    override fun receive(): ByteArray {
        val bytes = ByteArray(64)
        val count = checkNotNull(connection).bulkTransfer(checkNotNull(input), bytes, bytes.size, 20)
        // Android returns -1 for both an idle read timeout and other IO failures.
        // Detach is handled by the broadcast; timeout escalation belongs to the session ticket.
        return if (count > 0) bytes.copyOf(count) else byteArrayOf()
    }
    override fun send(bytes: ByteArray) {
        val count = checkNotNull(connection).bulkTransfer(checkNotNull(output), bytes, bytes.size, 250)
        check(count == bytes.size) { "USB write incomplete" }
    }
    override fun claim() {
        check(audioInterface == null)
        val device = checkNotNull(device)
        val interfaces = (0 until device.interfaceCount).map(device::getInterface)
        val alt0 = interfaces.single { it.id == 1 && it.alternateSetting == 0 }
        val alt1 = interfaces.single { it.id == 1 && it.alternateSetting == 1 }
        check((0 until alt1.endpointCount).map(alt1::getEndpoint).any {
            it.address == 0x81 && it.type == 1 && it.maxPacketSize == 312
        })
        check(checkNotNull(connection).claimInterface(alt1, true))
        audioInterface = alt1
        audioAlt0 = alt0
    }
    override fun alt1() { check(checkNotNull(connection).setInterface(checkNotNull(audioInterface))) }
    override fun alt0() { check(checkNotNull(connection).setInterface(checkNotNull(audioAlt0))) }
    override fun release() {
        val item = audioInterface ?: return
        audioInterface = null
        audioAlt0 = null
        checkNotNull(connection).releaseInterface(item)
    }
    override fun close() {
        val opened = connection ?: return
        check(beforeClose()) { "Audio thread still owns the descriptor" }
        connection = null
        fileDescriptor = -1
        device = null
        input = null
        output = null
        try { claimed.forEach { opened.releaseInterface(it) } }
        finally { claimed.clear(); opened.close() }
    }
}

internal fun moduleWorker() = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "Module") }

data class ReceiverObservation(val generation: Long, val kind: fm.heterodyne.app.receiver.ReceiverKind?,
    val capabilities: fm.heterodyne.app.receiver.ReceiverCapabilities?, val connection: ConnectionState,
    val tuning: TransitionSnapshot, val audio: AudioState, val rdsGroups: RdsGroupRate? = null,
    val rds: RdsTextView? = null, val reception: ReceiverReception? = null)
