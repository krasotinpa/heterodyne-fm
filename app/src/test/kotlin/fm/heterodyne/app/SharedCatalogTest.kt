package fm.heterodyne.app

import android.app.Application
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import fm.heterodyne.app.stations.ZIP_LIMIT
import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SharedCatalogTest {
    private val context = RuntimeEnvironment.getApplication()
    private val resolver = context.contentResolver
    private val signal = CancellationSignal()
    class LocalZip : android.content.ContentProvider() {
        lateinit var file: File
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/zip"
        var openTestFile: (() -> ParcelFileDescriptor?)? = null
        var opens = 0
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            opens++
            val open = openTestFile
            return if (open == null) ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) else open()
        }
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            args: Array<out String>?, sort: String?) = null
    }
    private fun provide(zip: File) = org.robolectric.Robolectric.setupContentProvider(
        LocalZip::class.java, "files.example").apply { file = zip }

    private val uri = Uri.parse("content://files.example/Downloads/file.zip")
    private fun share() = Intent(Intent.ACTION_SEND).setType("application/zip")
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    @Config(application = StationsApplication::class)
    @Test fun coldAndWarmShareEnterParkingOncePerDelivery() {
        val radio = (context as StationsApplication).radio
        val zip = File("src/test/resources/catalog-fixtures/full/control/catalog-full-2026-11-29.zip")
        provide(zip)
        org.robolectric.Robolectric.buildActivity(MainActivity::class.java, share()).use { controller ->
            controller.setup()
            assertEquals(fm.heterodyne.ui.contract.ScreenMode.Parking, radio.state.value.mode)
            controller.pause().stop().restart().start().resume()
            assertEquals(fm.heterodyne.ui.contract.ScreenMode.Efir, radio.state.value.mode)
            controller.pause().newIntent(share()).resume()
            assertEquals(fm.heterodyne.ui.contract.ScreenMode.Parking, radio.state.value.mode)
        }
    }

    @Test fun coldShareDefersR25UntilManualLaunch() {
        val openings = mutableListOf<Boolean>()
        val send = share()
        assertSame(send, send.receiveLaunch(false, openings::add))
        assertTrue(openings.isEmpty())
        assertNull(Intent(Intent.ACTION_MAIN).receiveLaunch(true, openings::add))
        assertEquals(listOf(true), openings)
    }

    @Test fun resolvesOneSharedZipAndReadsWithTemporaryAccessOnly() {
        val zip = File("src/test/resources/catalog-fixtures/full/control/catalog-full-2026-11-29.zip")
        val provider = provide(zip)
        val intent = share().apply { clipData = ClipData.newRawUri("ZIP", uri) }
        assertEquals(MainActivity::class.java.name, intent.resolveActivity(context.packageManager)?.className)
        assertArrayEquals(zip.readBytes(), intent.readSharedCatalog(resolver, signal))
        for (invalid in listOf(
            share().setFlags(0),
            share().setAction(Intent.ACTION_SEND_MULTIPLE),
            share().setType("text/plain"),
            share().putExtra(Intent.EXTRA_STREAM, Uri.fromFile(zip)),
            share().apply { clipData = ClipData.newRawUri("ZIP", uri).apply { addItem(ClipData.Item(uri)) } },
        )) assertThrows(IllegalArgumentException::class.java) { invalid.readSharedCatalog(resolver, signal) }
        provider.file = context.cacheDir.resolve("oversize.zip").apply { writeBytes(ByteArray(ZIP_LIMIT + 1)) }
        assertThrows(IllegalArgumentException::class.java) { share().readSharedCatalog(resolver, signal) }
        provider.file = context.cacheDir.resolve("missing.zip")
        assertThrows(FileNotFoundException::class.java) { share().readSharedCatalog(resolver, signal) }
    }

    @Test fun shareDiagnosticsSeparateRejectedIntentFromProviderAndStreamFailures() {
        val zip = context.cacheDir.resolve("fixture.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val provider = provide(zip)
        val results = mutableListOf<String>()
        fun read(intent: Intent = share()) = intent.readSharedCatalog(resolver, signal, results::add)

        assertThrows(IllegalArgumentException::class.java) { read(share().setFlags(0)) }
        assertThrows(IllegalArgumentException::class.java) { read(share().setType("private/not-a-zip")) }
        assertThrows(IllegalArgumentException::class.java) { read(share().putExtra(Intent.EXTRA_STREAM, Uri.fromFile(zip))) }
        assertEquals(0, provider.opens)

        provider.openTestFile = { throw SecurityException("content://private-name/Downloads/secret.zip") }
        assertThrows(SecurityException::class.java) { read() }
        provider.openTestFile = { throw FileNotFoundException("private file name") }
        assertThrows(FileNotFoundException::class.java) { read() }
        provider.openTestFile = { null }
        assertThrows(IllegalArgumentException::class.java) { read() }
        provider.openTestFile = null
        assertArrayEquals(byteArrayOf(1, 2, 3), read())

        assertEquals(listOf("read-flag-missing", "mime-rejected", "source-rejected", "access-denied",
            "open-unavailable", "descriptor-missing", "read-ok"), results)
    }
}
