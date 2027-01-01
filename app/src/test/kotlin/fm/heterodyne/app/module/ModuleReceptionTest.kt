package fm.heterodyne.app.module

import fm.heterodyne.app.DiagnosticLog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal fun signalFrame(raw: Int, mode: Int = 0, size: Int = 16, type: Int = 0x24) =
    ByteArray(size).apply {
        byteArrayOf(-6, 85, 1, 0, (size - 5).toByte(), type.toByte(), mode.toByte(), raw.toByte()).copyInto(this)
        this[lastIndex] = (-(type + mode + raw)).toByte()
    }

class ModuleReceptionTest {
    @get:Rule val temporary = TemporaryFolder()
    private var now = 0L
    private val transport = FakeTransport()
    private val receiver by lazy { ModuleController(transport, DiagnosticLog(temporary.newFolder()), clock = { now }) }

    private fun connect() {
        receiver.found(DeviceProfile("module"))
        receiver.permissionResult(receiver.requestPermission()!!, true)
    }

    private fun receive(bytes: ByteArray) {
        transport.enqueueReceived(bytes)
        receiver.receive()
    }

    private fun station(name: String = "fm28") =
        javaClass.getResourceAsStream("/module/$name.bin")!!.use { it.readBytes() }

    @Test fun cancelledUnsentTargetKeepsTheFrequencyConfirmedWhileItWasWaiting() {
        connect()
        receive(station())
        assertEquals(TuneResult.Sent, receiver.tune(87500))
        assertEquals(TuneResult.RateLimited, receiver.tune(108000))
        receive(station("fm0"))
        receiver.discardUnsentTarget()
        receive(signalFrame(6))
        assertEquals(TuneTarget(Band.FM, 87500), receiver.snapshot.confirmed)
        assertNull(receiver.snapshot.target)
        assertEquals(1, transport.sendCount)
        assertEquals(8, receiver.reception?.level)
        assertEquals(6, receiver.reception?.rawByte7)
        now = 1_000
        receiver.tick()
        assertEquals(1, transport.sendCount)
    }

    @Test fun cancellingBeforeTheReplyStillNeedsConfirmationOfTheSentTune() {
        connect()
        receive(station())
        assertEquals(TuneResult.Sent, receiver.tune(87500))
        assertEquals(TuneResult.RateLimited, receiver.tune(108000))
        receiver.discardUnsentTarget()
        receive(signalFrame(6))
        assertNull(receiver.reception)
        receive(station("fm0") + signalFrame(6))
        assertEquals(8, receiver.reception?.level)
        assertEquals(1, transport.sendCount)
    }

    @Test fun replacingTheDeferredTargetNeverReusesAnEarlierReplyAfterDispatchOrTimeout() {
        connect()
        receive(station())
        assertEquals(TuneResult.Sent, receiver.tune(87500))
        assertEquals(TuneResult.RateLimited, receiver.tune(90300))
        receive(station("fm0") + signalFrame(4))
        assertNull(receiver.reception)
        now = 999
        assertEquals(TuneResult.RateLimited, receiver.tune(108000))
        assertEquals(1, transport.sendCount)
        now++
        receiver.tick()
        assertEquals(TuneTarget(Band.FM, 108000), receiver.snapshot.target)
        receive(station("fm0") + signalFrame(6))
        assertNull(receiver.reception)
        now += 3_000
        receiver.tick()
        assertEquals(TransitionState.Unconfirmed, receiver.snapshot.state)
        receive(signalFrame(6))
        assertNull(receiver.reception)
        receive(station("fm205") + signalFrame(0))
        assertEquals(0, receiver.reception?.level)
        assertEquals(listOf(0, 205), transport.sentFrames.map { it[8].toInt() and 255 })
    }

    @Test fun aFrequencyChangeOrDisconnectRevokesTheReadingAndHistory() {
        connect()
        receive(station() + signalFrame(6) + signalFrame(6))
        receive(station("fm205"))
        assertNull(receiver.reception)
        receive(signalFrame(0))
        assertEquals(0, receiver.reception?.level)
        receive(signalFrame(0) + station("am31") + signalFrame(6))
        assertNull(receiver.reception)
        receive(station() + signalFrame(6) + signalFrame(6))
        receiver.detach("module")
        assertNull(receiver.reception)
        connect()
        receive(signalFrame(1))
        assertNull(receiver.reception)
        receive(station() + signalFrame(0))
        assertEquals(0, receiver.reception?.level)
        assertEquals(0x85, transport.sentFrames.single()[6].toInt() and 255) // Existing return probe.
    }

    @Test fun retuningNeedsNewConfirmationEvenAfterTimeoutAndSearchNeedsANewReading() {
        connect()
        receive(station() + signalFrame(6) + signalFrame(6))
        assertEquals(TuneResult.Sent, receiver.step(Direction.Up))
        assertNull(receiver.reception)
        receive(signalFrame(4))
        assertNull(receiver.reception)
        now = 3_000
        receive(signalFrame(4))
        assertNull(receiver.reception)
        receive(station("fm205") + signalFrame(0))
        assertEquals(0, receiver.reception?.level)
        assertEquals(TuneResult.Sent, receiver.tune(90300))
        receive(station("fm0") + signalFrame(5))
        assertNull(receiver.reception)
        receive(station() + signalFrame(6))
        assertEquals(8, receiver.reception?.level)
        assertEquals(TuneResult.Sent, receiver.seek(Direction.Down))
        assertNull(receiver.reception)
        receive(station("fm0") + signalFrame(5))
        now += 300
        receiver.tick()
        assertNull(receiver.reception)
        receive(signalFrame(1))
        assertEquals(2, receiver.reception?.level)
        assertTrue(receiver.stopAudio())
        receive(signalFrame(2))
        assertEquals(4, receiver.reception?.level)
        assertEquals(3, transport.sendCount)
    }

    @Test fun onlyFreshValidFmFramesCountEvenIfNoTickOccursDuringTheGap() {
        connect()
        receive(signalFrame(6))
        assertNull(receiver.reception)
        receive(station("am31") + signalFrame(6))
        assertNull(receiver.reception)
        receive(station() + signalFrame(6) + signalFrame(6))
        val sample = requireNotNull(receiver.reception)
        now = 5_000
        receive(signalFrame(100, mode = 1, size = 9) + signalFrame(100, mode = 1) +
            signalFrame(3, size = 9) + signalFrame(3, size = 17) + signalFrame(4, type = 0x29) +
            signalFrame(3).also { it[it.lastIndex]++ })
        assertEquals(sample, receiver.reception)
        assertEquals(5_000L, sample.ageMillis(now))
        now++
        receiver.tick()
        assertNull(receiver.reception)
        receive(signalFrame(0))
        assertEquals(0, receiver.reception?.level)
        receive(signalFrame(6) + signalFrame(6))
        now += 5_001
        receive(signalFrame(0))
        assertEquals(0, receiver.reception?.level)
        assertEquals(0, transport.sendCount)
    }

    @Test fun medianSlidesOverFramesIncludingCoalescedReadsButNeverOverScreenRefreshes() {
        connect()
        receive(station() + signalFrame(6) + signalFrame(0))
        repeat(5) {
            receiver.tick()
            assertEquals(0, receiver.reception?.level)
        }
        receive(station() + signalFrame(6))
        assertEquals(8, receiver.reception?.level) // 6, 0, 6
        receive(signalFrame(0))
        assertEquals(0, receiver.reception?.level) // 0, 6, 0
        receive(signalFrame(0))
        assertEquals(0, receiver.reception?.level) // 6, 0, 0
        receive(signalFrame(7) + signalFrame(4) + signalFrame(255))
        assertEquals(9, receiver.reception?.level)
        receive(signalFrame(0))
        assertEquals(6, receiver.reception?.level)
        assertEquals(0, receiver.reception?.rawByte7)
        assertNull(receiver.reception?.snrDb)
        assertEquals(0, transport.sendCount)
    }

    @Test fun firstTwoFramesShowTheLatestUnsignedValueWithoutWaitingOrSending() {
        val table = mapOf(0 to 0, 1 to 2, 2 to 4, 3 to 5, 4 to 6, 5 to 7, 6 to 8, 7 to 9, 8 to 9,
            9 to 9, 10 to 10, 11 to 10, 12 to 10, 255 to 10)
        for ((raw, level) in table) {
            connect()
            receive(station() + signalFrame(raw))
            assertEquals("first +7=$raw", level, receiver.reception?.level)
            assertEquals(raw, receiver.reception?.rawByte7)
            receive(signalFrame(0))
            assertEquals("second +7=0", 0, receiver.reception?.level)
            receiver.close()
        }
        assertEquals(0, transport.sendCount)
    }
}
