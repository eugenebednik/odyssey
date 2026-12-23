package com.eugenebednik.odyssey.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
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
    val canvasDeep = Color(0xFF0A0B14)
    val panel = Color(0xFF161826)
    val inputFill = Color(35, 37, 50).copy(alpha = 0.7f)
    val glassTint = Color(22, 24, 38)

    // Accent
    val accent = Color(0xFF9184D9)
    val accentText = Color(0xFFD2CEFD)
    val accentTextStrong = Color(0xFFB5ABFC)
    val accentDeep = Color(0xFF423A6A)

    // Semantic
    val warning = Color(0xFFE4C78A)
    val text = Color(0xFFE9E9ED)
    val textSecondary = Color(0xFFCFD3E5)
    val textTertiary = Color(0xFFB2B6CA)
    val muted = Color(0xFF9397AB)
    val mutedDim = Color(0xFF75798C)
    val mutedDeep = Color(0xFF595D6C)
    val closedFill = Color(0xFF3F424D)
    val pinFill = Color(0xFF232532)
    val badgeFill = Color(0xFF292B31)

    fun hairline(opacity: Float = 0.10f) = text.copy(alpha = opacity)
    fun accent(opacity: Float) = accent.copy(alpha = opacity)

    object Radius {
        val button = 10.dp
        val row = 12.dp
        val input = 14.dp
        val card = 16.dp
        val sheet = 28.dp
    }

    object Motion {
        /** `cubic-bezier(.2,.8,.2,1)` over .35s: the sheet curve. */
        val sheet = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
        const val SHEET_MILLIS = 350
        const val FADE_UP_MILLIS = 350
        const val MAP_DIM_MILLIS = 600
        const val STAGGER_MILLIS = 70
    }

    /** Minimum hit target on a phone (Material asks 48dp; the design's 44pt is the floor). */
    val hitTarget = 48.dp
}

/**
 * Type: Inter in the design, the system face as its documented fallback, as on the iPhone.
 * Sizes are in sp, so they follow the phone's font size setting.
 */
object OdyType {
    fun body(size: Int, weight: FontWeight = FontWeight.Normal, color: Color = Nocturne.text) = TextStyle(
        fontSize = size.sp,
        fontWeight = weight,
        color = color,
        letterSpacing = if (size >= 20) (-0.01).em else 0.em,
    )

    /** Micro label: 10sp mono, .12em tracking, uppercase in the caller, #75798c (`.ody-mono`). */
    fun mono(color: Color = Nocturne.mutedDim, size: Int = 10, tracking: Double = 0.12) = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = size.sp,
        letterSpacing = tracking.em,
        color = color,
    )
}

@Composable
fun OdysseyTheme(content: @Composable () -> Unit) {
    // Nocturne is dark whatever the phone is set to; the map, the glass and the glow are all
    // drawn for a dark canvas.
    @Suppress("UNUSED_VARIABLE") val ignored = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Nocturne.accent,
            onPrimary = Nocturne.canvasDeep,
            secondary = Nocturne.accentText,
            background = Nocturne.canvasDeep,
            onBackground = Nocturne.text,
            surface = Nocturne.panel,
            onSurface = Nocturne.text,
            surfaceVariant = Nocturne.pinFill,
            onSurfaceVariant = Nocturne.muted,
            outline = Nocturne.hairline(0.16f),
            error = Nocturne.warning,
        ),
        content = content,
    )
}
