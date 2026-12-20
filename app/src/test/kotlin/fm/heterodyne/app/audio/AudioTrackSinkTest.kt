package fm.heterodyne.app.audio

import android.media.AudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
