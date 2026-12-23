package com.eugenebednik.odyssey.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Nocturne (dark): tokens from design/README.md, the same values as ios/Odyssey/Theme. Accent is
 * for lines, glows and hairlines, never large fills.
 */
object Nocturne {
    // Canvas
    val canvas = Color(0xFF12141F)
    val canvasDeep = Color(0xFF0C0E17)
    val panel = Color(0xFF161826)
    val inputFill = Color(35, 37, 50).copy(alpha = 0.7f)

    /** What lies over the map. Dense enough that no name on the map can be read through it. */
    val glass = Color(18, 20, 32).copy(alpha = 0.93f)

    /** A stop that is open, and the sheets with choices. */
    val raised = Color(0xFF1B1D2D)

    // Accent
    val accent = Color(0xFF9184D9)
    val accentText = Color(0xFFD2CEFD)
    val accentTextStrong = Color(0xFFB5ABFC)

    // Semantic
    val warning = Color(0xFFE4C78A)
    val text = Color(0xFFE9E9ED)
    val textSecondary = Color(0xFFCFD3E5)
    val textTertiary = Color(0xFFB2B6CA)

    /** The darkest grey a word may have. Lines and fills go further down. */
    val muted = Color(0xFF9397AB)
    val line = Color(0xFF595D6C)
    val closedFill = Color(0xFF3F424D)
    val pinFill = Color(0xFF232532)

    fun hairline(opacity: Float = 0.12f) = text.copy(alpha = opacity)
    fun accent(opacity: Float) = accent.copy(alpha = opacity)

    object Radius {
        val button = 13.dp
        val row = 14.dp
        val input = 14.dp
        val card = 18.dp
        val sheet = 24.dp
    }

    object Motion {
        /** `cubic-bezier(.2,.8,.2,1)`: the sheet curve. Nothing takes longer than this. */
        val sheet = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
        const val SHEET_MILLIS = 300
    }

    /** Minimum hit target on a phone (Material asks 48dp; the design's 44pt is the floor). */
    val hitTarget = 48.dp
}

/**
 * Type: Inter in the design, the system face as its documented fallback, as on the iPhone.
 * Sizes are in sp, so they follow the phone's font size setting. Nothing is smaller than 12.
 */
object OdyType {
    fun body(size: Double, weight: FontWeight = FontWeight.Normal, color: Color = Nocturne.text) = TextStyle(
        fontSize = size.sp,
        lineHeight = (size * if (size >= 18) 1.22 else 1.38).sp,
        fontWeight = weight,
        color = color,
        letterSpacing = if (size >= 20) (-0.015).em else 0.em,
    )

    fun body(size: Int, weight: FontWeight = FontWeight.Normal, color: Color = Nocturne.text) = body(size.toDouble(), weight, color)

    /** The heading of a screen. */
    val h1 = body(23, FontWeight.Medium)
    val h2 = body(16, FontWeight.Medium)
    val sub = body(14, color = Nocturne.textTertiary)
    val small = body(13, color = Nocturne.muted)

    /** The numbers of rows, stops and pins. */
    fun number(color: Color = Nocturne.text) =
        TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = color)
}

/** Where the layout changes for large text, by the phone's own font size setting. */
@Immutable
data class TextBreaks(
    /** From 130 %: what stood side by side stands one under the other. */
    val stacked: Boolean,
    /** From 160 %: buttons go under what they are about, and the step bar names one step only. */
    val large: Boolean,
    /** From 200 %: the panel has the whole screen. */
    val huge: Boolean,
) {
    companion object {
        // Phones store the scale as a rounded float (1.3 is 1.299…), so each break is a hair lower.
        fun of(fontScale: Float) = TextBreaks(stacked = fontScale >= 1.29f, large = fontScale >= 1.59f, huge = fontScale >= 1.99f)
    }
}

@Composable
fun textBreaks(): TextBreaks = TextBreaks.of(LocalDensity.current.fontScale)

@Composable
fun OdysseyTheme(content: @Composable () -> Unit) {
    // Nocturne is dark whatever the phone is set to; the map, the glass and the glow are all
    // drawn for a dark canvas.
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Nocturne.accent,
            onPrimary = Nocturne.canvasDeep,
            primaryContainer = Nocturne.accent(0.28f),
            onPrimaryContainer = Nocturne.accentText,
            secondary = Nocturne.accentText,
            tertiaryContainer = Nocturne.accent(0.28f),
            onTertiaryContainer = Nocturne.accentText,
            background = Nocturne.canvasDeep,
            onBackground = Nocturne.text,
            surface = Nocturne.panel,
            onSurface = Nocturne.text,
            surfaceVariant = Nocturne.pinFill,
            surfaceContainerHigh = Nocturne.raised,
            surfaceContainerHighest = Nocturne.pinFill,
            onSurfaceVariant = Nocturne.textTertiary,
            outline = Nocturne.hairline(0.16f),
            error = Nocturne.warning,
        ),
        content = content,
    )
}
