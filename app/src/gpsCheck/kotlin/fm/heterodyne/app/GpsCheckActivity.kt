package fm.heterodyne.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fm.heterodyne.app.host.DrivingSpeedSource
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.preflight.FakeModuleTransport
import fm.heterodyne.app.preflight.SyntheticPcmSource
import fm.heterodyne.app.receiver.ReceiverFixture
import fm.heterodyne.ui.contract.RadioUi

/** Separate package for parked acceptance. Neither input comes from hardware. */
class GpsCheckApplication : StationsApplication() {
    var fast by mutableStateOf(true)
        private set

    fun toggleSpeed() {
        fast = !fast
        drivingMonitor.poll()
    }

    override fun speedSource(changed: () -> Unit) = object : DrivingSpeedSource {
        override fun start() = Unit
        override fun read() = if (fast) 27.8f else 0f
        override fun stop() = Unit
    }

    override fun receiverFixture(): ReceiverFixture {
        val fake = FakeModuleTransport()
        return ReceiverFixture(DeviceProfile("gps-check"), fake, SyntheticPcmSource(), fake)
    }
}

class GpsCheckActivity : MainActivity() {
    override val requestLocation = false

    @Composable
    override fun RenderRadio(radio: RadioUi, onToolsClosed: () -> Unit) {
        val app = application as GpsCheckApplication
        val state by radio.state.collectAsStateWithLifecycle()
        val speed = if (app.fast) "27,8" else "0"
        val motion = if (state.moving) "движение" else "стоянка"
        Column(Modifier.fillMaxSize()) {
            BasicText("ТЕСТ · Скорость $speed м/с · $motion · Нажмите для смены скорости",
                Modifier.fillMaxWidth().background(Color(0xff673400)).clickable { app.toggleSpeed() }
                    .padding(12.dp), style = TextStyle(color = Color.White, fontSize = 18.sp))
            super.RenderRadio(radio, onToolsClosed)
        }
    }
}
