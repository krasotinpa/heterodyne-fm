package fm.heterodyne.app.test

import androidx.test.ext.junit.runners.AndroidJUnit4
import fm.heterodyne.app.sdr.SdrNative
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Check packaging, JNI signatures and refusal before any USB call on a USB-free AVD. */
@RunWith(AndroidJUnit4::class)
class SdrNativeSmokeTest {
    @Test fun invalidDescriptorAndClosedSessionCannotStartIo() {
        assertEquals(0L, SdrNative.open(-1, 90300, AtomicBoolean(true)))
        assertFalse(SdrNative.tune(0L, 90300))
        assertEquals(-1, SdrNative.read(0L, ByteArray(16384)))
        assertFalse(SdrNative.close(0L, false))
    }
}
