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
            "bluetoothDiagnostics" -> "fm.heterodyne.app.btdiagnostics"
            else -> "fm.heterodyne.app"
        }
        assertEquals(expected, BuildConfig.APPLICATION_ID)
    }

    @Test fun wizardClassesAreOnlyCompiledIntoTheDiagnosticVariant() {
        val wizard = "fm.heterodyne.app.qualitywizard.FmQualityApplication"
        if (BuildConfig.BUILD_TYPE == "fmQuality") assertEquals(wizard, Class.forName(wizard).name)
        else assertThrows(ClassNotFoundException::class.java) { Class.forName(wizard) }
    }

    @Test fun playbackObserverIsOnlyCompiledIntoBluetoothDiagnostics() {
        val observer = "fm.heterodyne.app.BluetoothDiagnosticsApplication"
        if (BuildConfig.BUILD_TYPE == "bluetoothDiagnostics") assertEquals(observer, Class.forName(observer).name)
        else assertThrows(ClassNotFoundException::class.java) { Class.forName(observer) }
    }
}
