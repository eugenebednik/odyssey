package com.eugenebednik.odyssey.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.FlatMapCamera
import com.eugenebednik.odyssey.core.GeoBounds
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.core.MapPoint
import com.eugenebednik.odyssey.core.MapScene
import com.eugenebednik.odyssey.core.MapSize
import com.eugenebednik.odyssey.core.PinLabels
import com.eugenebednik.odyssey.core.PinToPlace
import com.eugenebednik.odyssey.core.PlacedPin
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.roundToInt

/**
 * What a map reports on every camera change, so the layers drawn above it stay anchored to
 * geography: where a coordinate is on screen, and how long a distance is there. Both in pixels of
 * the map's own layout.
 */
@Stable
class MapProjection(private val metersPerPixel: Double, private val project: (Coordinate) -> Offset) {
    fun point(at: Coordinate): Offset = project(at)
    fun length(meters: Double): Float = (meters / metersPerPixel).toFloat()
}

/** Which pins keep their number, which have a name, and which are a dot: worked out for where they are now. */
@Composable
internal fun placePins(scene: MapScene, size: MapSize, padding: MapPadding, names: Boolean, at: (Coordinate) -> MapPoint): Map<String, PlacedPin> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val called = scene.pins.map { it.name }
    // By name and not by pin: the same places are other pins once the day has become a group trip.
    val widths = remember(called, names, density) {
        if (!names) emptyMap() else called.associateWith { with(density) { measurer.measure(it, pinNameStyle).size.width.toDp().value.toDouble() } }
    }
    val pins = scene.pins.map { PinToPlace(it.id, at(it.at), it.rank, widths[it.name] ?: 0.0) }
    val you = scene.marks.firstOrNull()?.let { at(it.at) }
    return remember(pins, size, padding, names, you) { PinLabels.place(pins, padding.freeRect(size), names, you) }
}

/** Google's zoom level for a scale on screen: at level 0 the world is 256 dp wide. */
internal fun zoomFor(metersPerPoint: Double, latitude: Double): Float =
    log2(2 * PI * 6_378_137 / 256 * cos(latitude * PI / 180) / metersPerPoint).toFloat()

/**
 * The view that shows all of [bounds] in the free part of the map, with room for the pins above
 * their places. The same for both maps. [FlatMapCamera.center] is the middle of the free part.
 */
internal fun fitting(bounds: GeoBounds, size: MapSize, padding: MapPadding): FlatMapCamera {
    val room = padding.forFitting(size)
    val fit = FlatMapCamera.fitting(bounds, size, room)
    return FlatMapCamera(fit.coordinate(FlatMapCamera.focus(size, padding), size, room), fit.metersPerPoint)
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
