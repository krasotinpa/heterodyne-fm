package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.sdr.SdrIqEnd
import fm.heterodyne.app.sdr.SdrIqTune
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class IqCaptureTest {
    private val tune = SdrIqTune(90200, 90300, 100, 120)

    @Test fun exactPrefixFromFirstConfirmedBlockSurvivesUsbBufferReuse() {
        val capture = IqCapture(10) { 200 }
        capture.tuned(tune)
        val reused = byteArrayOf(125, 126, 0, 1, 50, 60)
        assertTrue(capture.samples(40, 135, reused))
        byteArrayOf(-1, -1, 127, 128.toByte(), 0, 0).copyInto(reused)
        assertFalse(capture.samples(41, 150, reused))
        reused.fill(1)

        val output = ByteArrayOutputStream()
        val result = capture.writeTo(output)
        assertArrayEquals(byteArrayOf(125, 126, 0, 1, 50, 60, -1, -1, 127, 128.toByte()), output.toByteArray())
        assertEquals(2L, result.railPairs)
        assertEquals(10L, result.bytes)
        assertEquals(tune, result.tune)
        assertEquals(IqBlock(40, 135), result.first)
        assertEquals(IqBlock(41, 150), result.last)
        assertEquals(CaptureBoundary(CaptureEnd.Complete, 150), result.boundary)
    }

    @Test fun discontinuityRetainsOnlyTheOriginalContiguousPrefix() {
        val capture = IqCapture(10) { 200 }
        capture.tuned(tune)
        capture.samples(40, 135, byteArrayOf(100, 101))
        capture.ended(SdrIqEnd.SequenceGap, 150, 41, 43)
        assertFalse(capture.samples(43, 150, byteArrayOf(102, 103)))
        val output = ByteArrayOutputStream()
        val result = capture.writeTo(output)
        assertEquals(0L, result.railPairs)
        assertEquals(CaptureBoundary(CaptureEnd.SequenceGap, 150, 41, 43), result.boundary)
        assertArrayEquals(byteArrayOf(100, 101), output.toByteArray())
    }

    @Test fun noSamplesDoNotReportMeasuredZero() {
        val capture = IqCapture(10) { 200 }
        capture.ended(SdrIqEnd.UsbFailure, 150)
        val result = capture.writeTo(ByteArrayOutputStream())
        assertNull(result.tune)
        assertNull(result.first)
        assertNull(result.railPairs)
        assertEquals(CaptureEnd.UsbFailure, result.boundary.reason)
    }
}
