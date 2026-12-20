package fm.heterodyne.ui.compose

import fm.heterodyne.ui.contract.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag

/** Local monotonic clock. Receiver snapshots never tick for animation. */
internal class PauseRingClock(private val pause: CommandPauseView) {
    fun remainingMillis() = (-pause.deadline.elapsedNow()).inWholeMilliseconds.coerceIn(0, pause.totalMillis)
    fun fraction() = (remainingMillis().toFloat() / pause.totalMillis).coerceIn(0f, 1f)
    fun description(): String = "Поиск ${pause.direction.arrow()}, пауза, осталось ${(remainingMillis() + 999) / 1000} с"
}

internal fun Direction.arrow() = if (this == Direction.Up) "▶" else "◀"

internal fun showsPauseRing(snapshot: TuningView, direction: Direction) =
    snapshot.pause?.let { it.kind == PauseKind.Seek && it.direction == direction } == true

@Composable
internal fun SeekControl(direction: Direction, transition: TuningView, connected: Boolean,
                         enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, keyScale: Float = 1f) {
    val pause = transition.pause
    val seeking = transition.phase == TuningPhase.Seeking
    val ring = connected && showsPauseRing(transition, direction)
    var elapsed by remember(transition) { mutableLongStateOf(0L) }
    val timer = remember(transition) { pause?.let(::PauseRingClock) }
    LaunchedEffect(transition, ring) {
        if (!ring) return@LaunchedEffect
        val start = withFrameNanos { it }
        do {
            elapsed = if (seeking) withInfiniteAnimationFrameNanos { (it - start) / 1_000_000 }
                else withFrameNanos { (it - start) / 1_000_000 }
        } while (seeking || (timer?.remainingMillis() ?: 0) > 0)
    }
    val remaining = remember(timer, elapsed) { timer?.remainingMillis() ?: 0 }
    val fraction = if (seeking) .28f else timer?.fraction() ?: 0f
    val color = LocalAppearanceColors.current["accent"]
    val description = if (ring && !seeking && remaining > 0) timer!!.description()
        else "Поиск ${direction.arrow()}"
    Control(direction.arrow(), enabled,
        onClick, modifier.then(if (ring) Modifier.testTag("pause-ring-$direction").pauseRing(fraction, if (seeking) (elapsed % 1000) / 1000f else 0f, color, keyScale) else Modifier),
        description = description, panelScale = keyScale)
}

/** Stroke follows the rounded button perimeter; a wrapped segment keeps the seeking arc continuous. */
private fun Modifier.pauseRing(fraction: Float, rotation: Float, color: Color, keyScale: Float) = drawWithContent {
    drawContent()
    val stroke = tokenDp("line.focus").toPx()
    val inset = stroke / 2
    val path = Path().apply { addRoundRect(RoundRect(Rect(inset, inset, size.width - inset, size.height - inset), CornerRadius(((tokenDp("radius.m") * keyScale).toPx() - inset).coerceAtLeast(0f)))) }
    val measure = PathMeasure().apply { setPath(path, false) }
    val start = rotation * measure.length
    val end = start + fraction.coerceIn(0f, 1f) * measure.length
    val segment = Path()
    measure.getSegment(start, minOf(end, measure.length), segment)
    if (end > measure.length) measure.getSegment(0f, end - measure.length, segment)
    drawPath(segment, color, style = Stroke(stroke))
}
