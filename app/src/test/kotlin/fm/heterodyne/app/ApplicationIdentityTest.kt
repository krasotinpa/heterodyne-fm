package fm.heterodyne.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ApplicationIdentityTest {
    @Test
    fun applicationIdIdentifiesHeterodyneFm() {
        val expected = when (BuildConfig.BUILD_TYPE) {
            "preflight" -> "fm.heterodyne.app.preflight"
            "fmQuality" -> "fm.heterodyne.app.fmquality"
            else -> "fm.heterodyne.app"
        }
        assertEquals(expected, BuildConfig.APPLICATION_ID)
    }

    @Test fun wizardClassesAreOnlyCompiledIntoTheDiagnosticVariant() {
        val wizard = "fm.heterodyne.app.qualitywizard.FmQualityApplication"
        if (BuildConfig.BUILD_TYPE == "fmQuality") assertEquals(wizard, Class.forName(wizard).name)
        else assertThrows(ClassNotFoundException::class.java) { Class.forName(wizard) }
    }
}
