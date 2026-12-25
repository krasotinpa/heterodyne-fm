package fm.heterodyne.app.audio

import android.media.AudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class,
    shadows = [AudioTrackSinkTest.ShortWriteAudioTrack::class])
class AudioTrackSinkTest {
    @Implements(AudioTrack::class)
    class ShortWriteAudioTrack : ShadowAudioTrack() {
        @Implementation
        override fun native_write_byte(
            audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, format: Int, blocking: Boolean,
        ): Int = minOf(sizeInBytes, 8)
    }

    @Test fun monoWriteReportsAllShortAndroidCallsAndStereoDoesNotCollectTiming() {
        val sink = AudioTrackSink()
        sink.open(channels = 1)
        try {
            sink.write(ByteArray(20), 0, 20)
            val timing = checkNotNull(sink.lastWriteTiming())
            assertEquals(10, timing.requestedFrames)
            assertEquals(10, timing.acceptedFrames)
            assertEquals(3, timing.calls)
        } finally { sink.release() }

        sink.open(channels = 2)
        try {
            sink.write(ByteArray(20), 0, 20)
            assertNull(sink.lastWriteTiming())
        } finally { sink.release() }
    }
}

private object WriteState {
    var blockingCalls = 0
    var zeroReturnsRemaining = 0
    var chunkBytes = 8
    val nonBlockingRequests = mutableListOf<Pair<Int, Int>>()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class,
    shadows = [AudioTrackSinkWriteModeTest.SelectiveWriteAudioTrack::class])
class AudioTrackSinkWriteModeTest {
    @Implements(AudioTrack::class)
    class SelectiveWriteAudioTrack : ShadowAudioTrack() {
        @Implementation
        override fun native_write_byte(
            audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, format: Int, blocking: Boolean,
        ): Int {
            if (blocking) {
                WriteState.blockingCalls++
            } else {
                WriteState.nonBlockingRequests += offsetInBytes to sizeInBytes
                if (WriteState.zeroReturnsRemaining > 0) {
                    WriteState.zeroReturnsRemaining--
                    return 0
                }
            }
            return minOf(sizeInBytes, WriteState.chunkBytes)
        }
    }

    @Before fun reset() {
        WriteState.blockingCalls = 0
        WriteState.zeroReturnsRemaining = 0
        WriteState.chunkBytes = 8
        WriteState.nonBlockingRequests.clear()
    }

    @Test fun monoWriteUsesNonBlockingCallsAndRetainsPartiallyAcceptedFrames() {
        val sink = AudioTrackSink()
        sink.open(channels = 1)
        try {
            WriteState.chunkBytes = 4
            WriteState.zeroReturnsRemaining = 2
            sink.write(ByteArray(26), 6, 20)
            val timing = checkNotNull(sink.lastWriteTiming())
            assertEquals(0, WriteState.blockingCalls)
            assertEquals(
                listOf(6 to 20, 6 to 20, 6 to 20, 10 to 16, 14 to 12, 18 to 8, 22 to 4),
                WriteState.nonBlockingRequests,
            )
            assertEquals(10, timing.requestedFrames)
            assertEquals(10, timing.acceptedFrames)
            assertEquals(7, timing.calls)
            assertEquals(2, timing.zeroWrites)
            assertEquals(4, timing.shortWrites)
            assertTrue("wait time must be accounted: ${timing.waitUs}", timing.waitUs >= 20_000)
        } finally { sink.release() }
    }

    @Test fun stereoWriteKeepsBlockingCallsWithoutTiming() {
        val sink = AudioTrackSink()
        sink.open(channels = 2)
        try {
            sink.write(ByteArray(20), 0, 20)
            assertNull(sink.lastWriteTiming())
            assertTrue(WriteState.nonBlockingRequests.isEmpty())
            assertEquals(3, WriteState.blockingCalls)
        } finally { sink.release() }
    }
}
