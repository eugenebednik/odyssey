package com.eugenebednik.odyssey.theme

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.TravelMode

/**
 * Hairline icons on a 20 dp grid, the same drawings as on the website. They stand beside words and
 * never replace them, so a screen reader passes over them.
 */
object OdyIcons {
    val back = icon("back", "M12 4.5 6.5 10l5.5 5.5")
    val forward = icon("forward", "M8 4.5 13.5 10 8 15.5")
    val open = icon("open", "m5.5 8 4.5 4.5L14.5 8")
    val opened = icon("opened", "m5.5 12.5 4.5-4.5 4.5 4.5")
    val close = icon("close", "m5 5 10 10M15 5 5 15")
    val check = icon("check", "m4.5 10.5 3.5 3.5 7.5-8")
    val plus = icon("plus", "M10 4.5v11M4.5 10h11")
    val minus = icon("minus", "M4.5 10h11")
    val pin = icon("pin", "M10 18s6-5.4 6-10a6 6 0 0 0-12 0c0 4.6 6 10 6 10Z" + circle(10.0, 8.0, 2.2))
    val target = icon("target", circle(10.0, 10.0, 5.5) + circle(10.0, 10.0, 1.5) + "M10 1.5v3M10 15.5v3M1.5 10h3M15.5 10h3")
    val clock = icon("clock", circle(10.0, 10.0, 7.5) + "M10 5.5V10l3 2")
    val museum = icon("museum", "M3 7.5 10 3l7 4.5zM4.5 8v7M8 8v7M12 8v7M15.5 8v7M3 16.5h14")
    val fork = icon("fork", "M6 2.5V8a2 2 0 0 0 2 2v7.5M4 2.5V8a2 2 0 0 0 2 2h2a2 2 0 0 0 2-2V2.5M7 2.5V7M14 17.5V2.5c-2 1-2.5 4-2.5 7.5H14")
    val bike = icon("bike", circle(5.0, 13.0, 3.2) + circle(15.0, 13.0, 3.2) + "M5 13 8 7h5l2 6M8 7l3 6h-6M7 5h2.5M13 7l-.5-2.5H15")
    val compass = icon("compass", circle(10.0, 10.0, 7.5) + "M13 7l-1.8 4.2L7 13l1.8-4.2z")
    val go = icon("go", "M17 3 9.5 17l-1.7-6.3L2 8.5zM7.8 10.7 17 3")
    val share = icon("share", "M10 12V2.5M6.5 5.5 10 2.5l3.5 3M5.5 9H4v8.5h12V9h-1.5")
    val link = icon("link", "M8.5 11.5a3 3 0 0 0 4.3 0l3-3a3 3 0 0 0-4.3-4.3l-1 1M11.5 8.5a3 3 0 0 0-4.3 0l-3 3a3 3 0 0 0 4.3 4.3l1-1")
    val file = icon("file", "M5 2.5h6.5L15 6v11.5H5zM11 2.5V6.5h4M7.5 10.5h5M7.5 13.5h5")
    val group = icon("group", circle(7.0, 7.0, 2.7) + "M2 16.5c0-3 2-5 5-5s5 2 5 5M13 4.5a2.7 2.7 0 0 1 0 5M14.5 11.8c2.2.6 3.5 2.3 3.5 4.7")
    val walk = icon("walk", circle(11.0, 3.5, 1.5) + "M8 18l2-5-1.5-2.5L10 6.5l2.5 3 2.5.8M8.8 7.2 6 8.5V11M10.5 13l2 5")
    val car = icon("car", "M3 13v-2.5l2-4.5h10l2 4.5V13M3 13h14v2.5H3zM5 15.5V17M15 15.5V17")

    /** Apple's own logo, unaltered, as their guidelines for a custom button require. */
    val apple = ImageVector.Builder("apple", 18.dp, 18.dp, 24f, 24f).addPath(
        addPathNodes(
            "M12.152 6.896c-.948 0-2.415-1.078-3.96-1.04-2.04.027-3.91 1.183-4.961 3.014-2.117 3.675-.546 9.103 1.519 12.09 1.013 1.454 2.208 3.09 3.792 3.039 " +
                "1.52-.065 2.09-.987 3.935-.987 1.831 0 2.35.987 3.96.948 1.637-.026 2.676-1.48 3.676-2.948 1.156-1.688 1.636-3.325 1.662-3.415-.039-.013-3.182-1.221-3.22-4.857" +
                "-.026-3.04 2.48-4.494 2.597-4.559-1.429-2.09-3.623-2.324-4.39-2.376-2-.156-3.675 1.09-4.61 1.09zM15.53 3.83c.843-1.012 1.4-2.427 1.245-3.83-1.207.052-2.662.805-3.532 1.818" +
                "-.78.896-1.454 2.338-1.273 3.714 1.338.104 2.715-.688 3.559-1.701",
        ),
        fill = SolidColor(Color.Black),
    ).build()

    fun of(mode: TravelMode): ImageVector = if (mode == TravelMode.Walk) walk else car

    /** Beside the four ideas of the first question. */
    fun ofIdea(words: String): ImageVector = when (words) {
        "Museums" -> museum
        "Food" -> fork
        "A bike ride" -> bike
        else -> compass
    }

    private fun circle(x: Double, y: Double, r: Double) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    private fun icon(name: String, path: String): ImageVector = ImageVector.Builder(name, 20.dp, 20.dp, 20f, 20f).addPath(
        addPathNodes(path),
        stroke = SolidColor(Color.White),
        strokeLineWidth = 1.6f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()
}

/** An icon grows with the words it stands beside, though not as far: it has to be seen, not read. */
@Composable
fun Dp.besideText(): Dp = this * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)

@Composable
fun OdyIcon(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Icon(icon, contentDescription = null, tint = tint, modifier = modifier.size(size.besideText()))
}
