package fm.heterodyne.ui.compose

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fm.heterodyne.ui.contract.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** All screen data and user intents cross RadioUi. The host invalidates tools work on disposal. */
@Composable
fun RadioContent(radio: RadioUi, modifier: Modifier = Modifier, onToolsClosed: () -> Unit = {}) {
    val state = radio.state.collectAsStateWithLifecycle().value
    val scope = rememberCoroutineScope()
    var rejected by remember(radio, state.mode, state.receiver.selected, state.stations.activeRegionId,
        state.stations.activeSelectionName) { mutableStateOf<RejectReason?>(null) }
    val send: (RadioAction) -> Unit = { action ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // The clicked confirmation belongs to the rendered frame, which can lag behind StateFlow.
            val edit = (action as? RadioAction.Edit)?.change
            if (edit is SelectionEdit.Delete || edit is SelectionEdit.Remove) {
                val latest = radio.state.value.stations
                if (state.stations.activeRegionId != latest.activeRegionId ||
                    state.stations.selections != latest.selections) {
                    rejected = RejectReason.StaleContext
                    return@launch
                }
            }
            val admission = radio.dispatch(action)
            // Background refreshes do not replace feedback from a user gesture.
            if (action != RadioAction.RefreshDiagnostics)
                rejected = (admission as? Admission.Rejected)?.reason
        }
    }
    RadioSnapshot(state, send, modifier, onToolsClosed, rejected)
}

/** Renders the same screen from a fixed snapshot in Compose Preview. */
@Composable
fun RadioSnapshot(state: RadioUiState, send: (RadioAction) -> Unit, modifier: Modifier = Modifier,
                  onToolsClosed: () -> Unit = {}, rejected: RejectReason? = null) {
    HeterodyneTheme(state.settings.resolvedTheme, state.settings.palette) {
        Column(modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (state.mode == ScreenMode.Efir) {
                    EfirScreen(state, send, rejected)
                } else ParkingScreen(state, onToolsClosed, send)
            }
            if (state.mode != ScreenMode.Efir) (rejected ?: state.actionIssue?.reason)?.let { ParkingText(it.text()) }
        }
    }
}
