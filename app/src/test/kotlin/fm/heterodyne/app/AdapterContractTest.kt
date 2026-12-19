package fm.heterodyne.app

import fm.heterodyne.app.host.DrivingMonitor
import fm.heterodyne.app.host.DrivingSpeedSource
import fm.heterodyne.app.module.DeviceProfile
import kotlin.time.TestTimeSource
import android.app.Application
import android.media.AudioManager
import fm.heterodyne.app.receiver.ReceiverKind
import fm.heterodyne.app.receiver.ReceiverProfile
import fm.heterodyne.app.receiver.ReceiverProfiles
import fm.heterodyne.ui.contract.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AdapterContractTest : RadioUiContractTest() {
    private val clock = TestTimeSource()
    private val other = ReceiverKind("fixture")
    private val fixture = AdapterFixture(
        ReceiverProfiles.Module.withProfile(ReceiverProfile(other, "Без Поиска", 0, 0) { false }),
        clock, DeviceProfile("second-device", other))

    @After fun close() = fixture.close()

    override fun openRadio(noReply: Boolean): RadioUi = with(fixture) {
        connect()
        receive(28) // Module reports 90.3 MHz.
        settle()
        radio
    }

    override fun confirmTarget() = with(fixture) {
        receive(137)
        settle()
    }
    override fun startMoving() = fixture.module.updateDriving(true)

    override fun settle() = with(fixture) {
        drainWorker()
        idleMain()
        drainStorage()
    }

    override fun advance(millis: Long) = with(fixture) {
        clock += millis.milliseconds
        ShadowSystemClock.advanceBy(Duration.ofMillis(millis))
        if (transport.isOpen) transport.enqueueReceived(byteArrayOf())
        poll()
        settle()
    }

    @Test fun backgroundOrEndOfMotionBreaksTheSequenceAndRevokesQueuedWork() = with(fixture) {
        openRadio()
        val tap = RadioAction.EnterParking
        send(tap)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        startMoving()
        repeat(6) { send(tap) }
        adapter.foreground(false)
        adapter.foreground(true)
        repeat(6) { send(tap) }
        assertEquals(ScreenMode.Efir, radio.state.value.mode)
        module.updateDriving(false)
        startMoving()
        repeat(6) { send(tap) }
        assertEquals(ScreenMode.Efir, radio.state.value.mode)
        send(tap)
        assertTrue(radio.state.value.enabled.containsAll(listOf(Control.Edit, Control.ExportJournal,
            Control.UpdateCatalog, Control.SelectRegion, Control.SetDeveloper)))
        module.updateDriving(false)
        startMoving()
        assertEquals(ScreenMode.Parking, radio.state.value.mode)
        val before = radio.state.value.stations
        send(RadioAction.SelectRegion("yaroslavl"))
        adapter.foreground(false)
        adapter.foreground(true)
        repeat(7) { send(tap) }
        settle()
        assertEquals(before, radio.state.value.stations)
    }

    @Test fun freshGpsCanBlockAtThreeSecondsButExpiresAfterTenAndRespectsPermission() = with(fixture) {
        openRadio()
        val manager = context.getSystemService(android.location.LocationManager::class.java)!!
        val permission = android.Manifest.permission.ACCESS_FINE_LOCATION
        val gps = android.location.LocationManager.GPS_PROVIDER
        shadowOf(context).grantPermissions(permission)
        shadowOf(manager).setProviderEnabled(gps, true)
        val source = fm.heterodyne.app.host.AndroidDrivingSpeedSource(context, main) {}
        val monitor = DrivingMonitor(source, android.os.SystemClock::elapsedRealtime, module::updateDriving, {})
        fun fix() {
            shadowOf(manager).simulateLocation(android.location.Location(gps).apply {
                speed = 27.8f
                elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                time = System.currentTimeMillis()
                accuracy = 1f
            })
            settle()
            monitor.poll()
        }
        fun pollAfter(ms: Long) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
            monitor.poll()
        }
        for (lock in listOf(false, true)) {
            shadowOf(context).grantPermissions(permission)
            monitor.start()
            assertFalse(radio.state.value.gpsAvailable)
            send(RadioAction.EnterParking)
            send(RadioAction.ChangeSetting(SettingChange.GpsLock(lock)))
            send(RadioAction.ExitParking)
            fix()
            assertTrue(radio.state.value.gpsAvailable)
            pollAfter(3000)
            assertTrue(radio.state.value.moving)
            assertEquals(!lock, Control.Seek in radio.state.value.enabled)
            pollAfter(7000)
            assertTrue(radio.state.value.moving)
            pollAfter(1)
            assertFalse(radio.state.value.moving)
            assertFalse(radio.state.value.gpsAvailable)
            assertTrue(Control.Seek in radio.state.value.enabled)
            fix()
            assertTrue(radio.state.value.gpsAvailable)
            pollAfter(3000)
            assertTrue(radio.state.value.moving)
            shadowOf(context).denyPermissions(permission)
            monitor.poll()
            assertFalse(radio.state.value.moving)
            assertFalse(radio.state.value.gpsAvailable)
            monitor.stop()
        }
    }

    @Test fun changingLockDoesNotRestartGpsTimersOrSuppressMeasurements() = with(fixture) {
        openRadio()
        var speed: Float? = 0f
        var now = 0L
        val source = object : DrivingSpeedSource {
            override fun start() = Unit
            override fun read() = speed
            override fun stop() = Unit
        }
        val events = mutableListOf<String>()
        val monitor = DrivingMonitor(source, { now }, module::updateDriving, events::add)
        monitor.start()
        fun sample(at: Long, value: Float?) {
            now = at
            speed = value
            monitor.poll()
        }
        send(RadioAction.EnterParking)
        sample(100, 27.8f)
        sample(1100, 0f)
        sample(3100, 27.8f)
        sample(6099, 27.8f)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        assertEquals(ScreenMode.Parking, radio.state.value.mode)
        sample(6100, 27.8f)
        assertEquals(ScreenMode.Efir, radio.state.value.mode)
        sample(6101, null)
        assertTrue(Control.Seek in radio.state.value.enabled)
        send(RadioAction.EnterParking)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(false)))
        sample(7000, 27.8f)
        sample(10000, 27.8f)
        assertEquals(ScreenMode.Parking, radio.state.value.mode)
        assertTrue(radio.state.value.moving)
        assertTrue(events.last().contains("speed=27.8"))
        val before = radio.state.value.stations
        send(RadioAction.SelectRegion("yaroslavl"))
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        assertEquals(ScreenMode.Efir, radio.state.value.mode)
        settle()
        assertEquals(before, radio.state.value.stations)
        assertFalse(Control.Seek in radio.state.value.enabled)
    }

    @Test fun startedExportCompletesBehindTheLockAndReappearsOnReentry() = with(fixture) {
        openRadio()
        val writing = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val store = object : DownloadStore {
            override fun write(name: String, copy: (java.io.OutputStream) -> Unit) {
                writing.countDown()
                check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
                copy(java.io.ByteArrayOutputStream())
            }
        }
        val diagnostics = StationsDiagnostics(context, main, module.usb, store)
        val host = ApplicationAdapter(context, module, session, diagnostics, clock)
        host.foreground(true)
        host.submit(RadioAction.EnterParking)
        host.submit(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        assertEquals(Admission.Accepted, host.submit(RadioAction.ExportJournal))
        try {
            assertTrue(writing.await(5, java.util.concurrent.TimeUnit.SECONDS))
            startMoving()
            assertEquals(ScreenMode.Efir, host.state.value.mode)
        } finally {
            resume.countDown()
        }
        // The journal reader serializes this read after the export.
        val finished = java.util.concurrent.CountDownLatch(1)
        module.usb.readJournal { finished.countDown() }
        assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS))
        idleMain()
        assertEquals(ExportState.Idle, host.state.value.diagnostics.export)
        repeat(7) { host.submit(RadioAction.EnterParking) }
        assertTrue(host.state.value.diagnostics.export is ExportState.Exported)
    }

    @Test fun gpsLockSurvivesRestartButAnAppUpdateResetsIt() = with(fixture) {
        openRadio()
        assertFalse(radio.state.value.settings.gpsLock)
        send(RadioAction.EnterParking)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        assertTrue(RadioSettings(context).snapshot(true).gpsLock)
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime += 1000
        shadowOf(context.packageManager).installPackage(info)
        assertFalse(RadioSettings(context).snapshot(true).gpsLock)
    }

    @Test fun stepPauseKeepsItsDeadlineAcrossSubscriptionsAndRejectsAnEarlyRepeat() = with(fixture) {
        openRadio()
        assertEquals(Admission.Accepted, send(RadioAction.Step(Direction.Up)))
        settle()
        // first() subscribes, reads the replayed snapshot, then cancels that subscription.
        fun subscribe() = runBlocking { radio.state.first() }
        val pause = requireNotNull(subscribe().tuning.pause)
        assertEquals(PauseKind.Step, pause.kind)
        assertEquals(Direction.Up, pause.direction)
        assertEquals(500L, pause.totalMillis)
        advance(200)
        val again = requireNotNull(subscribe().tuning.pause)
        assertEquals(pause.deadline, again.deadline)
        assertEquals(300L, (-again.deadline.elapsedNow()).inWholeMilliseconds)
        assertEquals(Admission.Rejected(RejectReason.RateLimited), send(RadioAction.Step(Direction.Down)))
        advance(300)
        assertNull(subscribe().tuning.pause)
        assertEquals(listOf(0x89), transport.sentFrames.map { it[6].toInt() and 255 })
    }

    @Test fun oldTuneCompletionCannotStartPlaybackAfterDetach() = with(fixture) {
        openRadio()
        assertEquals(Admission.Accepted, send(RadioAction.TuneFrequency(101200)))
        drainWorker() // TX succeeded. The owner has not delivered the completion to main yet.
        module.usb.setFixtureConnected(false)
        settle()
        assertEquals(Connection.Disconnected, radio.state.value.receiver.connection)
        assertEquals(0, starts)
        assertFalse(requireNotNull(session.screen.state).lastPlayed)
        assertEquals(1, transport.sendCount)
    }

    @Test fun deniedLaunchFocusPublishesR25WithoutProbePlaybackOrRetry() = with(fixture) {
        openRadio()
        session.setLastPlayed(true)
        drainStorage()
        val manager = shadowOf(context.getSystemService(AudioManager::class.java))
        manager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        module.openApplication()
        drainStorage() // Load the persisted launch target.
        drainWorker()  // Schedule the Android focus request.
        idleMain()
        settle()       // Deliver the focus result to the launch state machine.
        val deniedRequest = requireNotNull(manager.lastAudioFocusRequest)
        assertEquals(0, transport.sendCount)
        assertEquals(FocusEffect.AutostartDenied, radio.state.value.playback.focus)
        manager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        advance(30001)
        assertSame(deniedRequest, manager.lastAudioFocusRequest)
        assertEquals(0, transport.sendCount)
        assertEquals(PlaybackStatus.Stopped, radio.state.value.playback.status)
        assertNull(shadowOf(context).nextStartedService)
        assertEquals(Admission.Accepted, send(RadioAction.Start))
        assertEquals(1, starts)
    }

    @Test fun queuedCityChangesKeepFrequencyAndExpireOnMotionOrNewRevision() = with(fixture) {
        openRadio()
        val frequency = radio.state.value.tuning.confirmed!!
        fun city(id: String) = assertEquals(Admission.Accepted, send(RadioAction.SelectRegion(id)))
        send(RadioAction.EnterParking)
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        city("yaroslavl")
        city("moskva")
        city("moskva")
        settle()
        val before = radio.state.value.stations
        assertEquals("moskva", before.activeRegionId)
        assertEquals(listOf("moskva", "yaroslavl"), before.frequentIds)
        city("yaroslavl")
        module.updateDriving(true)
        module.updateDriving(false)
        send(RadioAction.EnterParking)
        settle()
        assertEquals(before, radio.state.value.stations)
        assertEquals(Admission.Accepted, send(RadioAction.UpdateCatalog))
        network.removeFirst().run()
        city("yaroslavl") // Still selectable as an obsolete city after installation.
        settle()
        assertEquals(CatalogUpdate.Updated("2026-11-30"), radio.state.value.stations.catalogUpdate)
        assertEquals("moskva", radio.state.value.stations.activeRegionId)
        assertEquals(before.frequentIds, radio.state.value.stations.frequentIds)
        assertEquals(frequency.frequencyKhz, radio.state.value.tuning.confirmed!!.frequencyKhz)
        assertEquals(0, transport.sendCount)
    }

    @Test fun motionCancelsQueuedWriteAndDownloadedCatalogAfterParkingReopens() = with(fixture) {
        openRadio()
        val before = radio.state.value.stations
        val ref = SelectionRef(requireNotNull(before.activeRegionId), "Отложенная")
        assertEquals(Admission.Accepted, send(RadioAction.EnterParking))
        send(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
        assertEquals(Admission.Accepted, send(RadioAction.UpdateCatalog))
        drainStorage()
        assertEquals(CatalogUpdate.InProgress, radio.state.value.stations.catalogUpdate)
        assertEquals(Admission.Rejected(RejectReason.Busy), send(RadioAction.UpdateCatalog))
        network.removeFirst().run() // Download complete, installation is still queued.
        assertEquals(1, catalogOpens)
        assertEquals(Admission.Accepted, send(RadioAction.Edit(SelectionEdit.Create(ref))))
        module.updateDriving(true)
        module.updateDriving(false)
        assertEquals(Admission.Accepted, send(RadioAction.EnterParking))
        settle()
        assertEquals(before, radio.state.value.stations)
        session.load {}
        drainStorage()
        assertEquals(before, radio.state.value.stations)
        assertEquals(0, transport.sendCount)
        // The same download can install in the new parking session.
        assertEquals(Admission.Accepted, send(RadioAction.UpdateCatalog))
        network.removeFirst().run()
        settle()
        assertEquals(CatalogUpdate.Updated("2026-11-30"), radio.state.value.stations.catalogUpdate)
    }

    @Test fun r26LimitsManualLinkChecksAndNeverRetriesOnTimeout() = with(fixture) {
        openRadio()
        fun tuneAndExpire() {
            assertEquals(Admission.Accepted, send(RadioAction.TuneFrequency(101200)))
            settle()
            advance(3000)
            assertEquals(TuningPhase.Unconfirmed, radio.state.value.tuning.phase)
        }
        tuneAndExpire()
        assertEquals(Admission.Accepted, send(RadioAction.CheckConnection))
        settle()
        advance(3000)
        assertEquals(TuningPhase.Unresponsive, radio.state.value.tuning.phase)
        tuneAndExpire()
        advance(3999) // 9,999 ms since the previous probe.
        assertEquals(Admission.Accepted, send(RadioAction.CheckConnection))
        settle()
        assertEquals(ActionIssue(Control.CheckConnection, RejectReason.RateLimited), radio.state.value.actionIssue)
        advance(1)
        assertEquals(Admission.Accepted, send(RadioAction.CheckConnection))
        settle()
        advance(30000)
        assertEquals(TuningPhase.Unresponsive, radio.state.value.tuning.phase)
        assertNull(radio.state.value.actionIssue)
        assertEquals(listOf(0x82, 0x85, 0x82, 0x85), transport.sentFrames.map { it[6].toInt() and 255 })
    }

    override fun detachBeforeReply() = with(fixture) {
        receive(137) // Queue the matching observation on main, then lose this generation.
        module.usb.setFixtureConnected(false)
        settle()
    }
}
