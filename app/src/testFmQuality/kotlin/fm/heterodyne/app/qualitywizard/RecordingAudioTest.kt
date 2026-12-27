package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.audio.FmPcmSource
import fm.heterodyne.app.audio.TunedFmIqInput
import fm.heterodyne.app.sdr.SdrIqTune
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class RecordingAudioTest {
    @Test fun slowFileWriterStopsCaptureWithoutChangingRealFmPcm() {
        val block = ByteArray(16_384) { (it * 17 + it / 701).toByte() }
        val baseline = play(block, null) {}
        val tap = IqCapture(block.size * 40L) { 100 }
        tap.tuned(SdrIqTune(90200, 90300, 10, 20))
        val writerEntered = CountDownLatch(1)
        val resumeWriter = CountDownLatch(1)
        val result = AtomicReference<CaptureResult>()
        val worker = Thread {
            result.set(tap.writeTo(object : OutputStream() {
                override fun write(one: Int) = error("Expected a block")
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    writerEntered.countDown()
                    check(resumeWriter.await(5, TimeUnit.SECONDS))
                }
            }))
        }
        worker.start()
        try {
            val observed = play(block, tap) { assertTrue(writerEntered.await(2, TimeUnit.SECONDS)) }
            assertArrayEquals(baseline, observed)
            assertFalse(tap.accepting)
            assertEquals(32L * block.size, tap.receivedBytes)
            assertTrue(worker.isAlive)
        } finally {
            tap.finish(CaptureEnd.Cancelled)
            resumeWriter.countDown()
            worker.join(5000)
        }
        assertFalse(worker.isAlive)
        assertEquals(CaptureEnd.QueueFull, result.get().boundary.reason)
        assertEquals(32L * block.size, result.get().bytes)
    }

    private fun play(block: ByteArray, tap: IqCapture?, first: () -> Unit): ByteArray {
        lateinit var deliver: (Long, ByteArray, Int) -> Unit
        val input = object : TunedFmIqInput {
            override val tuningEpoch = 1L
            override fun startTunedIq(sampleRate: Int, samples: (Long, ByteArray, Int) -> Unit, failed: () -> Unit) {
                deliver = samples
            }
            override fun stopIq() = Unit
        }
        val pcm = ByteArrayOutputStream()
        val scratch = ByteArray(4096)
        val source = FmPcmSource(input)
        source.open()
        try {
            repeat(40) { index ->
                tap?.samples(index.toLong(), 50L + index, block)
                if (index == 0) first()
                deliver(1, block, block.size)
                val size = source.read(scratch)
                assertTrue(size > 0)
                pcm.write(scratch, 0, size)
            }
            assertEquals(0L, source.diagnostics()?.dropped)
            return pcm.toByteArray()
        } finally { source.close() }
    }
}
