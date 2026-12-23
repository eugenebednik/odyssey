package com.eugenebednik.odyssey.map

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * What a map reports on every camera change, so the layers drawn above it stay anchored to
 * geography: where the user is on screen, and how long the search radius is there. Both in
 * pixels of the map's own layout.
 */
data class MapViewport(val userPoint: Offset, val radiusPx: Float)

/**
 * The phone's "Remove animations" setting (animator duration scale 0), Android's counterpart of
 * Reduce Motion. Endless animations (the radar sweep, the rings, the pulse, the marching route)
 * are not started at all under it, rather than left to the system to freeze.
 */
@Composable
internal fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/**
 * Places the content so that the point at ([anchorX], [anchorY]) of it (fractions of its size)
 * sits on [point], in the parent's pixels: SwiftUI's `.position()`. The content is measured
 * without constraints, so a label near the edge is never squeezed by the screen.
 */
internal fun Modifier.placedAt(anchorX: Float = 0.5f, anchorY: Float = 0.5f, point: () -> Offset): Modifier =
    layout { measurable, _ ->
        val placeable = measurable.measure(Constraints())
        layout(placeable.width, placeable.height) {
            val target = point()
            placeable.place(
                (target.x - placeable.width * anchorX).roundToInt(),
                (target.y - placeable.height * anchorY).roundToInt(),
            )
        }
    }

/**
 * A blurred shadow under a rounded rectangle, SwiftUI's `.shadow(color:radius:y:)`. Drawn with
 * the canvas's own shadow layer rather than elevation, because Google Maps turns a marker into
 * a bitmap through a software canvas, which draws no elevation shadows (and an accent "shadow"
 * is really a glow, which elevation cannot colour on older phones anyway).
 */
internal fun Modifier.softShadow(color: Color, radius: Dp, cornerRadius: Dp, offsetY: Dp = 0.dp): Modifier = drawBehind {
    if (color.alpha == 0f) return@drawBehind
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb()
        setShadowLayer(radius.toPx(), 0f, offsetY.toPx(), color.toArgb())
    }
    val corner = cornerRadius.toPx()
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, corner, corner, paint)
    }
}

