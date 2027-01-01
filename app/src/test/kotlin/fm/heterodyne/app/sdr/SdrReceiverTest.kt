package fm.heterodyne.app.sdr

import fm.heterodyne.app.Journal
import fm.heterodyne.app.quality.FmReceptionQualityTest.Companion.signal
import fm.heterodyne.app.audio.AudioFocusLease
import fm.heterodyne.app.module.*
import fm.heterodyne.app.receiver.ReceiverProfiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class SdrReceiverTest {
    private val map = listOf(
        UsbInterfaceDescription(0, 255, 0, listOf(UsbEndpointDescription(129, 2, 512)), 255, 255),
        UsbInterfaceDescription(1, 255, 0, emptyList(), 255, 255),
    )
    private val candidate = UsbDescription("private-id", 0x0bda, 0x2838, map)
    private val profiles = ReceiverProfiles(listOf(SdrProfile))
    private val profile get() = checkNotNull(profiles.find(candidate))

    @Test fun matchingVidPidAloneDoesNotAdmitAnotherRtl2832() {
        assertEquals("rtl-sdr", profile.kind.value)
        assertEquals("SDR6 V4", profiles.displayName(profile.kind))
        assertNull(profiles.find(candidate.copy(productId = 0x2832)))
        assertNull(profiles.find(candidate.copy(interfaces = map + map.last())))
        assertNull(profiles.find(candidate.copy(interfaces = map.take(1))))
        for ((index, item) in map.withIndex()) {
            val changed = listOf(item.copy(alternate = 1), item.copy(number = 2), item.copy(deviceClass = 0),
                item.copy(protocol = 0), item.copy(subclass = 0), item.copy(endpoints = map[1 - index].endpoints))
            for (other in changed) assertNull(profiles.find(candidate.copy(interfaces =
                map.toMutableList().apply { set(index, other) })))
        }
        for (ep in listOf(UsbEndpointDescription(1, 2, 512), UsbEndpointDescription(129, 1, 512),
            UsbEndpointDescription(129, 2, 64))) {
            assertNull(profiles.find(candidate.copy(interfaces = listOf(map.first().copy(endpoints = listOf(ep)), map.last()))))
        }
    }

    private val events = mutableListOf<String>()
    private val journal = object : Journal {
        override fun tx(frame: ByteArray) = error("No Module frames")
        override fun rx(frame: ByteArray) = error("No Module frames")
        override fun event(text: String) { synchronized(events) { events.add(text) } }
    }
    private val calls = mutableListOf<String>()
    private var present = true
    private var tuned = true
    private var duringOpen: (AtomicBoolean) -> Unit = {}
    private var duringClose: () -> Unit = {}
    private var duringCurrent: () -> Unit = {}
    private var read: (ByteArray) -> Long = { -1 }
    private val usb = object : SdrBackend {
        override fun current(deviceId: String): Boolean {
            duringCurrent()
            return present && deviceId == candidate.id
        }
        override fun open(deviceId: String, frequencyKhz: Int, attached: AtomicBoolean): Boolean {
            calls.add("open $frequencyKhz")
            duringOpen(attached)
            return tuned
        }
        override fun tune(frequencyKhz: Int): Boolean {
            calls.add("tune $frequencyKhz")
            return tuned
        }
        override fun read(data: ByteArray): Long = read.invoke(data)
        override fun close(connected: Boolean): Boolean {
            calls.add("close $connected")
            duringClose()
            return connected
        }
    }
    private var now = 0L
    private val radio = SdrReceiver(usb, journal::event, { now }, stopWaitMillis = 250)
    private fun connect() {
        radio.found(profile)
        radio.permissionResult(checkNotNull(radio.requestPermission()), true)
        assertEquals(ConnectionState.Observing, radio.state)
    }

    @Test fun deniedRetryAndStaleGrantForSameDevicePathNeverOpenOrTune() {
        assertNull(radio.requestPermission())
        radio.found(profile)
        val first = checkNotNull(radio.requestPermission())
        radio.permissionResult(first, false)
        assertFalse(radio.preparePlayback(90300))
        val retry = checkNotNull(radio.requestPermission())
        radio.detached(candidate.id)
        radio.permissionResult(retry, true)
        assertEquals(ConnectionState.Disconnected, radio.state)
        radio.close()
        radio.found(profile)
        val fresh = checkNotNull(radio.requestPermission())
        radio.permissionResult(retry, true)
        assertEquals(ConnectionState.PermissionPending, radio.state)
        assertEquals(TuneResult.NotConnected, radio.select(Band.FM, 90300))
        radio.permissionResult(fresh, true)
        assertEquals(ConnectionState.Observing, radio.state)
        assertTrue(calls.isEmpty())
        assertFalse(events.any { candidate.id in it })
    }

    @Test fun changedOrAmbiguousCandidateAfterGrantBlocksOpenAndAllRetries() {
        connect()
        present = false
        assertEquals(TuneResult.TransportError, radio.select(Band.FM, 90300))
        present = true
        assertFalse(radio.preparePlayback(90300))
        assertNull(radio.requestPermission())
        assertTrue(calls.isEmpty())
    }

    @Test fun unplugDuringOpenInvalidatesNativeAccessWithoutWaitingForWorker() {
        connect()
        duringOpen = { attached -> radio.detached(candidate.id); assertFalse(attached.get()) }
        assertFalse(radio.preparePlayback(90300))
        assertEquals(ConnectionState.Disconnected, radio.state)
        assertNull(radio.snapshot.confirmed)
        assertEquals(0L, radio.tuningEpoch)
        radio.close()
        assertEquals(listOf("open 90300", "close false"), calls)
    }

    @Test fun onlySuccessfulFmCommandsConfirmAndStartNewEpoch() {
        connect()
        for (khz in listOf(87400, 90350, 108100)) assertEquals(TuneResult.InvalidFrequency, radio.select(Band.FM, khz))
        assertEquals(TuneResult.InvalidFrequency, radio.select(Band.AM, 90300))
        assertEquals(TuneResult.IncompatibleState, radio.seek(Direction.Up))
        assertEquals(TuneResult.IncompatibleState, radio.switchBand())
        assertTrue(calls.isEmpty())
        assertEquals(TuneResult.Sent, radio.select(Band.FM, 87500))
        assertEquals(TuneResult.Sent, radio.step(Direction.Down))
        assertEquals(108000, radio.snapshot.confirmed?.frequencyKhz)
        assertEquals(TuneResult.RateLimited, radio.step(Direction.Up))
        now += 500
        assertEquals(TuneResult.Sent, radio.step(Direction.Up))
        assertEquals(87500, radio.snapshot.confirmed?.frequencyKhz)
        assertEquals(TuneResult.Sent, radio.select(Band.FM, 87500))
        assertEquals(4L, radio.tuningEpoch)
        tuned = false
        assertEquals(TuneResult.TransportError, radio.select(Band.FM, 90300))
        assertEquals(87500, radio.snapshot.confirmed?.frequencyKhz)
        assertEquals(4L, radio.tuningEpoch)
        assertEquals(TuneResult.NotConnected, radio.select(Band.FM, 87500))
        radio.close()
        assertEquals(listOf("open 87500", "tune 108000", "tune 87500", "tune 87500", "tune 90300", "close false"), calls)
    }

    @Test fun qualityFailureKeepsTheIqReaderAliveButAnAudioFailureStillStopsIt() {
        var failClock = true
        val control = SdrReceiver(usb, journal::event, {
            if (failClock) {
                failClock = false
                throw IllegalStateException("Quality clock unavailable")
            }
            now
        })
        control.found(profile)
        control.permissionResult(checkNotNull(control.requestPermission()), true)
        assertTrue(control.preparePlayback(90300))
        var sequence = 0L
        read = { sequence++ }
        val failed = CountDownLatch(1)
        var delivered = 0
        control.startTunedIq(240000, { _, _, _ ->
            if (++delivered == 3) throw IllegalStateException("Audio failed")
        }, failed::countDown)
        try {
            assertTrue(failed.await(2, TimeUnit.SECONDS))
        } finally { control.stopIq() }
        assertFalse(failClock)
        assertEquals(3, delivered)
        assertNull(control.reception)
        assertEquals(listOf("open 90300", "close false"), calls)
    }

    @Test fun liveQualityNeverStartsReadsOrAddsTuningAndDisappearsOnRetuneAndStop() {
        connect()
        assertTrue(radio.capabilities.fmQuality)
        assertNull(radio.reception)
        assertTrue(calls.isEmpty())
        val raw = signal()
        var sequence = 0L
        read = { block ->
            val start = (sequence * block.size % raw.size).toInt()
            val n = minOf(block.size, raw.size - start)
            raw.copyInto(block, 0, start, start + n)
            raw.copyInto(block, n, 0, block.size - n)
            Thread.sleep(3)
            sequence++
        }
        assertTrue(radio.preparePlayback(90300))
        val first = CountDownLatch(1)
        val next = CountDownLatch(1)
        radio.startTunedIq(240000, { epoch, _, _ ->
            if (radio.reception?.level == 10) (if (epoch == 1L) first else next).countDown()
        }, { fail("Unexpected read failure") })
        try {
            assertTrue(first.await(3, TimeUnit.SECONDS))
            assertEquals(TuneResult.Sent, radio.select(Band.FM, 107900))
            assertNull(radio.reception)
            assertTrue(next.await(3, TimeUnit.SECONDS))
        } finally { radio.stopIq() }
        assertNull(radio.reception)
        assertEquals(listOf("open 90300", "tune 107900", "close true"), calls)
    }

    @Test fun measurementStartsAtConfirmedTuningAndStopsBeforeSequenceGap() {
        connect()
        assertEquals(TuneResult.Sent, radio.select(Band.FM, 90200))
        val firstRead = CountDownLatch(1)
        val measuring = AtomicBoolean(false)
        val sequence = java.util.concurrent.atomic.AtomicLong()
        val end = CountDownLatch(1)
        val failure = CountDownLatch(1)
        val stopped = mutableListOf<SdrIqEnd>()
        val captured = mutableListOf<Long>()
        var tuning: SdrIqTune? = null
        try {
            read = {
                firstRead.countDown()
                val next = sequence.getAndIncrement()
                if (measuring.get() && captured.isNotEmpty()) sequence.getAndIncrement() else next
            }
            radio.startTunedIq(240_000, { _, _, _ -> }, failure::countDown)
            assertTrue(firstRead.await(1, TimeUnit.SECONDS))
            val observer = object : SdrIqObserver {
                override fun tuned(tune: SdrIqTune) {
                    tuning = tune
                    measuring.set(true)
                }
                override fun samples(sequence: Long, elapsedMillis: Long, iq: ByteArray): Boolean {
                    captured.add(sequence)
                    return true
                }
                override fun ended(reason: SdrIqEnd, elapsedMillis: Long, expected: Long?, actual: Long?) {
                    stopped.add(reason)
                    measuring.set(false)
                    end.countDown()
                }
            }
            assertEquals(TuneResult.Sent, radio.observeTune(90300, { true }, observer, sourceKhz = 90200))
            assertTrue("measurement terminates at the first missing block", end.await(1, TimeUnit.SECONDS))
            assertEquals(SdrIqTune(90200, 90300, 0, 0, 2), tuning)
            assertEquals(1, captured.size)
            assertEquals(listOf(SdrIqEnd.SequenceGap), stopped)
            assertEquals(1L, failure.count)
        } finally { radio.stopIq() }
    }

    @Test fun measurementRequiresLiveAudioCurrentOriginAndAccessAtTheUsbCall() {
        connect()
        assertEquals(TuneResult.IncompatibleState, radio.observeTune(90300, { true }, null, sourceKhz = 90200))
        assertEquals(TuneResult.Sent, radio.select(Band.FM, 90200))
        val sequence = java.util.concurrent.atomic.AtomicLong()
        read = { sequence.getAndIncrement() }
        radio.startTunedIq(240_000, { _, _, _ -> }, {})
        try {
            assertEquals(TuneResult.IncompatibleState, radio.observeTune(90300, { true }, null, sourceKhz = 90100))
            assertEquals(TuneResult.IncompatibleState, radio.observeTune(90300, { false }, null, sourceKhz = 90200))
            var allowed = true
            duringCurrent = { allowed = false }
            assertEquals(TuneResult.IncompatibleState, radio.observeTune(90300, { allowed }, null, sourceKhz = 90200))
            assertEquals(listOf("open 90200"), calls)
        } finally { radio.stopIq() }
    }

    @Test fun failedServiceStartClosesAnAlreadyTunedReceiver() {
        connect()
        val launch = LaunchAutostart(radio, journal, { now },
            requestFocus = { it(AudioFocusLease(true) {}) },
            startPlayback = { it(false) })
        launch.open(true, TuneTarget(Band.FM, 99300))
        repeat(5) { launch.tick() }
        assertEquals(listOf("open 99300", "close true"), calls)
    }

    @Test fun r25RequiresFocusAndOneStartOpensOnlyOnce() {
        connect()
        for (granted in listOf(false, true)) {
            var started = false
            val launch = LaunchAutostart(radio, journal, { now },
                requestFocus = { it(AudioFocusLease(granted) {}) },
                startPlayback = { started = radio.preparePlayback(90300); it(started) })
            launch.open(true, TuneTarget(Band.FM, 99300))
            repeat(10) { launch.tick() }
            assertEquals(granted, started)
            if (!granted) assertTrue(calls.isEmpty())
        }
        assertTrue(radio.stopAudio())
        assertTrue(radio.preparePlayback(90300))
        radio.cancelSelection()
        radio.close()
        assertEquals(listOf("open 99300", "close true", "open 99300", "close true"), calls)
    }

    @Test fun knownMissingNumberBreaksEpochAndReadFailureEndsCaptureWithoutRetry() {
        connect()
        assertTrue(radio.preparePlayback(90300))
        val sequence = listOf(0L, 2L, 3L, -1L).iterator()
        read = { sequence.next() }
        val blocks = mutableListOf<Pair<Long, Int>>()
        val failure = CountDownLatch(1)
        radio.startTunedIq(240000, { epoch, _, length -> blocks.add(epoch to length) }, failure::countDown)
        assertTrue(failure.await(2, TimeUnit.SECONDS))
        radio.stopIq()
        assertEquals(listOf(1L to 16384, 2L to 16384, 2L to 16384), blocks)
        assertTrue(events.any { "IQ blocks=3 lostBlocks=1 readErrors=1" in it })
        assertEquals(TuneResult.NotConnected, radio.step(Direction.Up))
        assertEquals(listOf("open 90300", "close false"), calls)
    }

    @Test fun retuneDuringPlaybackTagsTheNextReadAndNormalStopReleasesTheSession() {
        connect()
        assertTrue(radio.preparePlayback(90300))
        val first = CountDownLatch(1)
        val next = CountDownLatch(1)
        var index = 0L
        read = { Thread.sleep(2); index++ }
        var failed = false
        radio.startTunedIq(240000, { epoch, _, _ ->
            when (epoch) {
                1L -> first.countDown()
                2L -> next.countDown()
            }
        }, { failed = true })
        try {
            assertTrue(first.await(2, TimeUnit.SECONDS))
            assertEquals(TuneResult.Sent, radio.select(Band.FM, 107900))
            assertTrue(next.await(2, TimeUnit.SECONDS))
        } finally { radio.stopIq() }
        assertFalse(failed)
        assertEquals(ConnectionState.Observing, radio.state)
        assertEquals(listOf("open 90300", "tune 107900", "close true"), calls)
        assertTrue(events.any { "lostBlocks=0 readErrors=0" in it })
    }

    @Test fun timeoutKeepsOwnershipUntilReadReturnsAndStopCanBeRetried() {
        connect()
        assertEquals(TuneResult.Sent, radio.step(Direction.Up))
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        read = { entered.countDown(); resume.await(2, TimeUnit.SECONDS); 0 }
        val delivered = CountDownLatch(1)
        radio.startIq(240000, { _, _ -> delivered.countDown() }, {})
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            radio.detached("another")
            assertEquals(ConnectionState.Observing, radio.state)
            radio.detached()
            assertThrows(IllegalStateException::class.java) { radio.stopIq() }
            assertEquals(listOf("open 90400"), calls)
        } finally { resume.countDown() }
        radio.stopIq()
        radio.close()
        assertEquals(1L, delivered.count)
        assertEquals(listOf("open 90400", "close false"), calls)
    }

    @Test fun stopBeforePlaybackCanTimeOutAndRetryWithoutReopeningUsb() {
        connect()
        assertTrue(radio.preparePlayback(90300))
        val resume = CountDownLatch(1)
        duringClose = { resume.await(2, TimeUnit.SECONDS) }
        try {
            assertFalse(radio.stopAudio())
            assertFalse(radio.preparePlayback(90300))
        } finally { resume.countDown() }
        assertTrue(radio.stopAudio())
        assertEquals(listOf("open 90300", "close true"), calls)
    }

    @Test fun detachBeforePlaybackCannotStartReading() {
        connect()
        assertTrue(radio.preparePlayback(90300))
        radio.detached()
        var failed = false
        radio.startIq(240000, { _, _ -> error("stale attachment") }, { failed = true })
        assertTrue(failed)
        radio.close()
        assertEquals(listOf("open 90300", "close false"), calls)
    }

    @Test fun lostPermissionBetweenSelectionAndPlaybackInvalidatesTheOpenSession() {
        connect()
        assertEquals(TuneResult.Sent, radio.select(Band.FM, 90300))
        present = false
        assertFalse(radio.preparePlayback(90300))
        assertEquals(ConnectionState.Disconnected, radio.state)
        assertEquals(listOf("open 90300", "close false"), calls)
    }
}
