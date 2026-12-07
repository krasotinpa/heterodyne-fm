package fm.heterodyne.sdrhu

import android.content.ContentUris
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PublishedResultTest {
    @Test fun eachCompletedResultKeepsItsOwnDisplayedFilenameAndBytes() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        fun contents(name: String): String {
            val cursor = requireNotNull(resolver.query(downloads, arrayOf(MediaStore.Downloads._ID),
                "relative_path = ? AND _display_name = ?", arrayOf("Download/", name), null))
            val uri = cursor.use {
                assertTrue("Missing published file $name", it.moveToFirst())
                ContentUris.withAppendedId(downloads, it.getLong(0))
            }
            return requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { it.readText() }
        }

        val journal = ProbeJournal(context)
        val marker = UUID.randomUUID().toString()
        journal.append("FIRST $marker")
        val first = journal.publish(final = true)
        val original = contents(first)
        assertTrue(original.contains("FIRST $marker"))
        journal.append("SECOND $marker")
        val second = journal.publish(final = true)
        assertNotEquals(first, second)
        assertTrue(contents(second).contains("SECOND $marker"))
        assertEquals(original, contents(first))
    }
}
