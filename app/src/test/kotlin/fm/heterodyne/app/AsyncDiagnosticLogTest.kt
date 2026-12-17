package fm.heterodyne.app

import fm.heterodyne.app.receiver.ReceiverKind
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AsyncDiagnosticLogTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun receiverKindIsCapturedBeforeTheWorkerDrains() {
        val resume = CountDownLatch(1)
        var kind = ReceiverKind("rtl-sdr")
        val dir = temporary.newFolder()
        val log = AsyncDiagnosticLog({ resume.await(); DiagnosticLog(dir, clock = { 0L }) }, eventKind = { kind })
        try {
            log.event("bound")
            kind = ReceiverKind.Module
            log.event("other")
            resume.countDown()
            assertEquals("0 receiver=rtl-sdr EVENT bound\n0 receiver=module EVENT other\n", log.readTail(32768))
        } finally { resume.countDown(); log.close() }
    }

    @Test(timeout = 5000) fun fullQueueWithoutRxDropsNewTxAndRxWithoutEvictingQueuedRecords() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val disk = DiagnosticLog(temporary.newFolder(), clock = { 0L })
        val log = AsyncDiagnosticLog({ entered.countDown(); resume.await(); disk }, capacity = 2)
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            log.tx(byteArrayOf(1))
            log.event("queued")
            log.tx(byteArrayOf(2))
            assertEquals(1L, log.lostRecords)
            log.rx(byteArrayOf(3))
            assertEquals(2L, log.lostRecords)
            resume.countDown()
            assertEquals("0 receiver=module EVENT потеряно 2\n0 receiver=module TX 01\n0 receiver=module EVENT queued\n", log.readTail(32768))
        } finally {
            resume.countDown()
            log.close()
        }
    }

    @Test fun overflowEvictsOnlyRxAndPreservesTxAndEventsWithoutBlocking() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val disk = DiagnosticLog(temporary.newFolder(), clock = { 0L })
        val log = AsyncDiagnosticLog({ entered.countDown(); resume.await(); disk }, capacity = 3)
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        try {
            log.tx(byteArrayOf(2))
            log.event("first")
            log.rx(byteArrayOf(1))
            log.event("second")
            assertEquals(1L, log.lostRecords)
        } finally {
            resume.countDown()
        }
        val text = log.readTail(32768)
        assertTrue(text.contains("0 receiver=module TX 02\n"))
        assertTrue(text.contains("first"))
        assertTrue(text.contains("second"))
        assertTrue(text.contains("потеряно 1"))
        assertFalse(text.contains(" RX "))
        log.close()
    }

    @Test fun failedWriteIsCountedAndFollowingEventStillWritten() {
        val disk = DiagnosticLog(temporary.newFolder())
        var fail = true
        val log = AsyncDiagnosticLog({ disk }, beforeWrite = {
            if (fail) { fail = false; throw java.io.IOException() }
        })
        log.event("fails")
        log.event("survives")
        assertTrue(log.readTail(32768).contains("survives"))
        assertEquals(1L, log.writeFailures)
        log.close()
    }
}
