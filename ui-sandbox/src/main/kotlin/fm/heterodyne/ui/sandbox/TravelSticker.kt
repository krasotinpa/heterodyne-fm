package fm.heterodyne.ui.sandbox

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fm.heterodyne.ui.contract.ResolvedTheme

@Composable
internal fun TravelSticker(width: Dp, theme: ResolvedTheme) {
    val wide = width >= 259.dp
    val light = theme == ResolvedTheme.Light
    val artwork = painterResource(if (wide) {
        if (light) R.drawable.sticker_1200_day else R.drawable.sticker_1200_night
    } else {
        if (light) R.drawable.sticker_1024_day else R.drawable.sticker_1024_night
    })
    // The transparent margin includes the rotated edge and contact shadow from v4.
    val paperWidth = if (wide) 259 else 193
    val size = artwork.intrinsicSize
    Image(artwork, "Реклама. Кофе в дорогу",
        Modifier.requiredSize(width * (size.width / paperWidth), width * (size.height / paperWidth)))
}
