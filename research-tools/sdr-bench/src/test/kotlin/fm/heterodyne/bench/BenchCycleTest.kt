package fm.heterodyne.bench

import org.junit.Assert.*
import org.junit.Test

class BenchCycleTest {
    private class Fake : BenchPort {
        val events = mutableListOf<String>()
        var controlCount = 0
        var faultAt = 0
        var shortReply = false
        var config = 1
        var claim = 0
        var release = 0
        override fun control(type: Int, request: Int, value: Int, index: Int, data: ByteArray, timeoutMs: Int): Int {
            controlCount++
            events += listOf(type, request, value, index).joinToString("/") { it.toString(16) } +
                " " + data.joinToString("") { "%02x".format(it) } + " " + timeoutMs
            if (type == 0x80) data[0] = config.toByte()
            return when {
                controlCount != faultAt -> data.size
                shortReply -> data.size - 1
                else -> -1
            }
        }
        override fun claimZero(): Int { events += "claim"; return claim }
        override fun releaseZero(): Int { events += "release"; return release }
        override fun close() { events += "close" }
    }

    private val nominal = listOf(
        "open", "80/8/0/0 00 1000", "claim", "40/0/2000/110 09 300",
        "40/0/2158/110 0002 300", "40/0/2148/110 1002 300", "40/0/300b/210 22 300",
        "40/0/3000/210 e8 300", "40/0/3000/210 20 300", "release", "close",
    )

    @Test fun sendsOnlyApprovedPacketsThroughOneOpenConnection() {
        val fake = Fake()
        assertTrue(runBench(BenchTicket("test"), { fake.apply { events += "open" } }, { true }, {}))
        assertEquals(nominal, fake.events)
    }

    @Test fun negativeAndShortTransfersStopAtAllSevenPositions() {
        val transfers = nominal.indices.filter { nominal[it].contains("/") }
        for (i in transfers.indices) for (short in listOf(false, true)) {
            val fake = Fake().apply { faultAt = i + 1; shortReply = short }
            assertFalse(runBench(BenchTicket("test"), { fake.apply { events += "open" } }, { true }, {}))
            val cleanup = if (i == 0) listOf("close") else listOf("release", "close")
            assertEquals("position ${i + 1}, short=$short", nominal.take(transfers[i] + 1) + cleanup, fake.events)
        }
    }

    @Test fun wrongConfigurationBusyInterfaceAndReleaseFailureEachRemainFailures() {
        val wrong = Fake().apply { config = 2 }
        assertFalse(runBench(BenchTicket("test"), { wrong }, { true }, {}))
        assertEquals(listOf(nominal[1], "close"), wrong.events)
        val busy = Fake().apply { claim = -16 }
        assertFalse(runBench(BenchTicket("test"), { busy }, { true }, {}))
        assertEquals(listOf(nominal[1], "claim", "close"), busy.events)
        val failedRelease = Fake().apply { release = -5 }
        assertFalse(runBench(BenchTicket("test"), { failedRelease }, { true }, {}))
        assertEquals(nominal.drop(1), failedRelease.events)
    }

    @Test fun staleSelectionDoesNotOpenAndChangedSessionDoesNotPowerDown() {
        var opens = 0
        assertFalse(runBench(BenchTicket("test"), { opens++; Fake() }, { false }, {}))
        assertEquals(0, opens)
        val stale = Fake()
        assertFalse(runBench(BenchTicket("test"), { stale }, { stale.controlCount < 6 }, {}))
        assertEquals(nominal.drop(1).filterNot { it == "40/0/3000/210 20 300" }, stale.events)
    }
    @Test fun nullThrowOrCancellationDuringOpenDoesNotSendConfigurationRead() {
        var opens = 0
        assertFalse(runBench(BenchTicket("test"), { opens++; null }, { true }, {}))
        assertFalse(runBench(BenchTicket("test"), { opens++; throw SecurityException() }, { true }, {}))
        assertEquals(2, opens)
        val ticket = BenchTicket("test")
        val fake = Fake()
        assertFalse(runBench(ticket, { ticket.cancel(); fake }, { true }, {}))
        assertEquals(listOf("close"), fake.events)
    }

    @Test fun cancellationDuringPresenceCheckPreventsTheNextWrite() {
        val ticket = BenchTicket("test")
        val fake = Fake()
        val checking = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val result = worker.submit<Boolean> {
                runBench(ticket, { fake }, {
                    if (fake.events.lastOrNull() == "claim") {
                        checking.countDown()
                        check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    true
                }, {})
            }
            assertTrue(checking.await(5, java.util.concurrent.TimeUnit.SECONDS))
            ticket.cancel()
            resume.countDown()
            assertFalse(result.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf(nominal[1], "claim", "release", "close"), fake.events)
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }

}
