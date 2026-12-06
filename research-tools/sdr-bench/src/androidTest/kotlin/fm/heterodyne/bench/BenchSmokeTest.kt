package fm.heterodyne.bench

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.widget.Button
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BenchSmokeTest {
    @Test fun noUsbCannotStartAndLeavesAnExportableBlockedReport() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertTrue(isBenchEnvironment())
        assertTrue(context.getSystemService(UsbManager::class.java).deviceList.isEmpty())
        val intent = Intent(context, BenchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as BenchActivity
        try {
            instrumentation.runOnMainSync {
                val run = activity.findViewById<Button>(R.id.run)
                assertFalse(run.isEnabled)
                activity.findViewById<Button>(R.id.arm).performClick()
                activity.findViewById<Button>(R.id.select).performClick()
                assertFalse(run.isEnabled)
                assertTrue(activity.findViewById<TextView>(R.id.status).text.contains("0bda:2838: 0"))
                assertTrue(activity.findViewById<Button>(R.id.save).isEnabled)
            }
            val report = checkNotNull(BenchJournal.latest(context.filesDir)).readText()
            assertTrue(report.contains("Выбор не выполнен"))
            assertTrue(report.contains("monotonicMs="))
            assertFalse(report.contains("OPEN"))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun androidFdPathStopsOnEveryInjectedUsbResult() {
        assertTrue(isBenchEnvironment())
        val expected = listOf("80/8/0/0:00@1000", "40/0/2000/110:09@300", "40/0/2158/110:0002@300",
            "40/0/2148/110:1002@300", "40/0/300b/210:22@300", "40/0/3000/210:e8@300", "40/0/3000/210:20@300")
        for (failAt in 0..7) for (short in listOf(false, true)) {
            if (failAt == 0 && short) continue
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            readEnd.use { read ->
                writeEnd.use {
                    val fd = read.fd
                    val packets = mutableListOf<String>()
                    val host = mutableListOf<String>()
                    val port = AndroidPort(fd, { type, request, value, index, bytes, length, timeout ->
                        assertEquals(bytes.size, length)
                        packets += listOf(type, request, value, index).joinToString("/") { field -> field.toString(16) } +
                            ":" + bytes.joinToString("") { byte -> "%02x".format(byte) } + "@" + timeout
                        if (type == 0x80) bytes[0] = 1
                        if (packets.size == failAt) { if (short) length - 1 else -1 } else length
                    }, object : InterfaceAccess {
                        override fun claim(fd: Int): Int { host += "claim $fd"; return 0 }
                        override fun release(fd: Int): Int { host += "release $fd"; return 0 }
                    }, { read.close(); host += "close" })
                    assertEquals(failAt == 0, runBench(BenchTicket("test"), { port }, { true }, {}))
                    assertEquals(if (failAt == 0) expected else expected.take(failAt), packets)
                    assertEquals(if (failAt == 1) listOf("close") else listOf("claim $fd", "release $fd", "close"), host)
                }
            }
        }
    }

    @Test fun nativeInterfaceOperationsRejectNonUsbAndroidDescriptor() {
        assertTrue(isBenchEnvironment())
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        readEnd.use { read ->
            writeEnd.use {
                val denied = setOf(-OsConstants.ENOTTY, -OsConstants.EACCES, -OsConstants.EPERM)
                val claim = InterfaceZero.claim(read.fd)
                val release = InterfaceZero.release(read.fd)
                assertTrue("claim on pipe rc=$claim", claim in denied)
                assertTrue("release on pipe rc=$release", release in denied)
                println("SDR6 fake pipe fd: claim=$claim release=$release")
            }
        }
    }
}
