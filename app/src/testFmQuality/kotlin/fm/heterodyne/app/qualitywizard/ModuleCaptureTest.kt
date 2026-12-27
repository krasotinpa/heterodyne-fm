package fm.heterodyne.app.qualitywizard

import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.FrameDecoder
import fm.heterodyne.app.module.ModuleRxEnd
import fm.heterodyne.app.module.ModuleRxFrame
import fm.heterodyne.app.module.TuneTarget
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ModuleCaptureTest {
    private fun sample(bytes: ByteArray, time: Long, khz: Int, transitioning: Boolean = false) =
        ModuleRxFrame(bytes, time, 1798372800000L + time, Band.FM, TuneTarget(Band.FM, khz), transitioning)

    private fun status(value: Int) = byteArrayOf(-6, 85, 1, 0, 4, 0x24, 0, value.toByte(), (-(36 + value)).toByte())

    private fun name(value: String) = ByteArray(71).also {
        it[5] = 0x22
        value.padEnd(16).toByteArray().copyInto(it, 14)
    }

    @Test fun oldFrequencyAndConfirmationAreSeparateAndValuesBecomeStale() {
        var now = 100L
        val capture = ModuleCapture(90300, 30_000, now, { now })
        capture.frame(sample(status(120), 110, 90200, transitioning = true))
        capture.frame(sample(name("OLD"), 120, 90300))
        assertEquals(120L, capture.firstMillis)
        assertNull(capture.readout(125).byte7)
        capture.frame(sample(name("OLD"), 130, 90300))
        assertNull(capture.readout(131).name)
        capture.frame(sample(name("NEW"), 140, 90300))
        capture.frame(sample(status(17), 150, 90300))
        assertEquals("NEW", capture.readout(160).name)
        assertEquals(17, capture.readout(160).byte7)
        assertEquals("Stale", capture.readout(2150).status)
        assertNull(capture.readout(2150).byte7)
        capture.frame(sample(status(77), 2200, 90400))
        assertNull(capture.readout(2201).byte7)
        now = 2300
        val raw = ByteArrayOutputStream()
        val result = capture.writeTo(raw)
        assertEquals(CaptureEnd.Retuned, result.boundary.reason)
        val frames = raw.toString(Charsets.UTF_8.name()).lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()
        assertEquals(listOf("Transition", "Confirmation", "Stable", "Stable", "Stable", "Retuned"), frames.map { it.getString("phase") })
        assertFalse(frames[0].has("attributed_khz"))
        assertEquals(120, frames[0].getInt("byte7"))
        assertEquals(90300, frames[4].getInt("attributed_khz"))
        assertEquals("Carryover", frames[2].getString("name_state"))
        assertEquals(0x24, frames[4].getInt("type"))
        assertEquals(9, frames[4].getInt("length"))
    }

    @Test fun waitsForAnActualConfirmationAndDoesNotInventValues() {
        var now = 100L
        val capture = ModuleCapture(90300, 30_000, now, { now })
        capture.frame(sample(status(95), 120, 90300))
        assertNull(capture.firstMillis)
        assertEquals("Missing", capture.readout(121).status)
        now = 8100
        assertEquals(CaptureEnd.TimedOut, capture.writeTo(ByteArrayOutputStream()).boundary.reason)
    }

    @Test fun interruptionBeforeDeadlineEndsTheWindowEvenWhenNoFurtherRxArrives() {
        var now = 100L
        val capture = ModuleCapture(90300, 30_000, now, { now })
        capture.frame(sample(name("FIRST"), 120, 90300))
        capture.frame(sample(status(31), 29000, 90300))
        now = 30000
        capture.interrupted(ModuleRxEnd.Retuned)
        now = 31000
        assertNull(capture.readout(now).byte7)
        val result = capture.writeTo(ByteArrayOutputStream())
        assertEquals(CaptureEnd.Retuned, result.boundary.reason)
        assertEquals(30000L, result.boundary.elapsedMillis)
        assertEquals(2, result.frames)
    }

    @Test fun aWriteErrorReportsOnlyThePersistedFramePrefix() {
        val capture = ModuleCapture(90300, 30_000, 100, { 200 })
        capture.frame(sample(name("FIRST"), 120, 90300))
        capture.frame(sample(status(31), 170, 90300))
        val written = ByteArrayOutputStream()
        val failed = object : OutputStream() {
            override fun write(b: Int) = error("Expected whole frame writes")
            override fun write(b: ByteArray) {
                if (written.size() > 0) throw IOException("modelled write failure")
                written.write(b)
            }
        }
        val result = capture.writeTo(failed)
        assertEquals(CaptureEnd.StorageFailure, result.boundary.reason)
        assertEquals(120L, result.confirmedAt)
        assertEquals(1, result.frames)
        assertFalse(capture.accepting)
    }

    @Test fun historicalReplayKeepsRepeatedNameBlankTextAndLaterReplacementDistinct() {
        val recording = File("../evidence/g4-9-20261015T200328Z/g4-9-rx.bin").readBytes()
        val capture = ModuleCapture(89900, 30_000, 0) { 0 }
        fun replay(offset: Int, length: Int, time: Long, khz: Int, transition: Boolean = false) {
            FrameDecoder { capture.frame(sample(it, time, khz, transition)) }
                .accept(recording.copyOfRange(offset, offset + length))
        }
        replay(6488, 71, 100, 90100, true)
        replay(6630, 71, 160, 89900)
        replay(6701, 71, 160, 89900)
        replay(6772, 72, 192, 89900)
        replay(6935, 71, 3382, 89900)
        replay(7170, 72, 11621, 89900)
        assertEquals("RECORD", capture.readout(11621).name)
        capture.finish(CaptureEnd.Cancelled)
        val raw = ByteArrayOutputStream()
        assertEquals(6, capture.writeTo(raw).frames)
        val rows = raw.toString(Charsets.UTF_8.name()).lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()
        assertEquals("Carryover", rows[2].getString("name_state"))
        assertEquals("Empty", rows[3].getString("message_state"))
        assertTrue(rows[5].getBoolean("message_cr"))
    }
}
