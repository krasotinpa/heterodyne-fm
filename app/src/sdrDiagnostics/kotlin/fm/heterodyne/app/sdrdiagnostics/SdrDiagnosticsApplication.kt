package fm.heterodyne.app.sdrdiagnostics

import android.media.AudioTimestamp
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fm.heterodyne.app.DownloadStore
import fm.heterodyne.app.MediaStoreDownloads
import fm.heterodyne.app.StationsApplication
import fm.heterodyne.app.audio.SdrAudioMode
import fm.heterodyne.app.audio.SdrAudioObserver
import fm.heterodyne.app.sdr.SdrProfile
import fm.heterodyne.ui.compose.RadioContent
import fm.heterodyne.ui.contract.PlaybackStatus
import fm.heterodyne.ui.contract.RadioAction
import fm.heterodyne.ui.contract.RadioUi
import fm.heterodyne.ui.contract.RadioUiState
import fm.heterodyne.ui.contract.ScreenMode
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

open class SdrDiagnosticsApplication : StationsApplication(), SdrAudioObserver.Provider {
    private val starts = StartRequests()
    @Volatile private var current: StationStart? = null

    override fun manualLaunch(): SdrAudioObserver.Provider {
        val pressed = starts.take()
        return SdrAudioObserver.Provider { ready(pressed) }
    }

    override fun stationReady(): SdrAudioObserver = ready(null)

    private fun ready(pressed: Long?) =
        StationStart(pressed, System.nanoTime(), AudioTimestamp()).also { current = it }

    private fun RadioUiState.sdr() = receiver.selected?.value == SdrProfile.kind.value

    @Composable
    internal override fun RenderRadio(radio: RadioUi, onToolsClosed: () -> Unit) {
        val state by radio.state.collectAsState()
        val timed = remember(radio) {
            object : RadioUi by radio {
                override suspend fun dispatch(action: RadioAction) =
                    starts.dispatch(action, radio.state.value.sdr(), radio::dispatch)
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (state.parked()) SdrAudioControls(radio, state)
            if (state.sdr() && state.playback.status == PlaybackStatus.Playing) {
                val remaining by produceState<Int?>(null) {
                    while (isActive) {
                        value = current?.secondsLeft
                        delay(200)
                    }
                }
                Box(Modifier.fillMaxWidth().background(Color(0xff171c23)), contentAlignment = Alignment.Center) {
                    DiagnosticText(when (remaining) {
                        null -> "Ждём первую позицию звука"
                        0 -> "$INTERVAL_SECONDS с завершены · нажмите Стоп"
                        else -> "Осталось $remaining с"
                    })
                }
            }
            RadioContent(timed, Modifier.weight(1f), onToolsClosed)
        }
    }

    @Composable
    private fun SdrAudioControls(radio: RadioUi, state: RadioUiState) {
        var mode by remember { mutableStateOf(SdrAudioMode.read(this)) }
        var trace by remember { mutableStateOf<File?>(null) }
        var exporting by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val stopped = state.stopped()
        val shownTrace = trace
        LaunchedEffect(stopped) {
            if (stopped) while (true) {
                trace = withContext(Dispatchers.IO) {
                    File(filesDir, "sdr-audio").listFiles { file -> file.extension == "txt" }?.maxByOrNull { it.name }
                }
                delay(500)
            }
        }
        fun canUseNow() = radio.state.value.parked() && radio.state.value.stopped() && !exporting

        Column(Modifier.fillMaxWidth().background(Color(0xff171c23)).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                for (choice in SdrAudioMode.entries) {
                    DiagnosticButton("Режим ${choice.label}", stopped && !exporting) {
                        if (canUseNow()) {
                            choice.select(this@SdrDiagnosticsApplication)
                            mode = choice
                        }
                    }
                }
                DiagnosticText("Выбран ${mode.label}")
                DiagnosticButton("Экспортировать трассу в Download", stopped && !exporting && shownTrace != null) {
                    if (shownTrace != null && shownTrace == trace && canUseNow()) {
                        exporting = true
                        scope.launch {
                            try {
                                message = withContext(Dispatchers.IO) {
                                    val job = currentCoroutineContext()
                                    exportSdrTrace(shownTrace, MediaStoreDownloads(contentResolver)) {
                                        job.isActive && shownTrace == trace && radio.state.value.let { it.parked() && it.stopped() }
                                    } ?: "Экспорт остановлен"
                                }
                            } catch (_: IOException) {
                                message = "Не удалось сохранить трассу"
                            } catch (_: SecurityException) {
                                message = "Нет доступа к Download"
                            } finally {
                                exporting = false
                            }
                        }
                    }
                }
            }
            if (!stopped) DiagnosticText("Остановите звук перед сменой режима или экспортом")
            else shownTrace?.let { DiagnosticText("Последняя трасса · ${it.name}") }
            if (exporting) DiagnosticText("Сохранение в Download…")
            else message?.let { DiagnosticText(it) }
        }
    }

}

internal fun exportSdrTrace(trace: File, downloads: DownloadStore, allowed: () -> Boolean): String? {
    if (!allowed()) return null
    val name = "heterodyne-sdr6-pauses-${UUID.randomUUID()}-${trace.name}"
    try {
        downloads.write(name) { out ->
            if (!allowed()) throw ExportRevoked()
            trace.inputStream().use { it.copyTo(out) }
            // MediaStore publishes only after this callback returns without an exception.
            if (!allowed()) throw ExportRevoked()
        }
    } catch (_: ExportRevoked) { return null }
    return "Download/$name"
}

private class ExportRevoked : IOException()

private fun RadioUiState.parked() = mode == ScreenMode.Parking && !moving
private fun RadioUiState.stopped() = playback.status in setOf(PlaybackStatus.Stopped, PlaybackStatus.Failed)

@Composable
private fun DiagnosticText(label: String, enabled: Boolean = true) {
    BasicText(label, style = TextStyle(color = if (enabled) Color(0xfff1f3f5) else Color(0xff9caab6), fontSize = 17.sp))
}

@Composable
private fun DiagnosticButton(label: String, enabled: Boolean, click: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).border(1.dp, Color(0xff8493a3)).clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(8.dp), contentAlignment = Alignment.Center) {
        DiagnosticText(label, enabled)
    }
}
