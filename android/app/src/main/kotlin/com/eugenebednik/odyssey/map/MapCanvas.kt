package com.eugenebednik.odyssey.map

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.RadarGeometry
import com.eugenebednik.odyssey.services.AppConfig
import com.eugenebednik.odyssey.theme.LogoMark
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.glass
import kotlin.math.max

/**
 * The full-bleed, always freely pannable map with the Nocturne treatment layered on top.
 *
 * Bottom → top: the live map (Google Maps, or the keyless stand-in) with its geographic
 * overlays · translucent atmosphere (indigo bloom, accent grid, vignette) · the radar · the
 * "you are here" pin. The radar IS the search area: centred on the user and geo-scaled so its
 * edge equals the search radius at any zoom, live while the radius slider moves. Every layer
 * here ignores touches, so pan and zoom always reach the map.
 */
@Composable
fun MapCanvas(
    scene: MapScene,
    camera: MapCameraModel,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var viewport by remember { mutableStateOf<MapViewport?>(null) }
    // Kept through the fade-out, so the radar does not vanish mid-transition.
    var lastViewport by remember { mutableStateOf<MapViewport?>(null) }
    val showsRadar = scene.user != null && viewport != null
    val radarAlpha by animateFloatAsState(if (showsRadar) 1f else 0f, tween(250), label = "radar")

    Box(modifier.background(Nocturne.canvas).clipToBounds()) {
        val onViewport: (MapViewport?) -> Unit = {
            viewport = it
            if (it != null) lastViewport = it
        }
        if (AppConfig.hasMapsKey) {
            GoogleMapView(scene, camera, onSelect, onViewport, Modifier.fillMaxSize())
        } else {
            PlaceholderMap(scene, camera, onSelect, onViewport, Modifier.fillMaxSize())
        }

        NocturneAtmosphere(Modifier.matchParentSize())

        val shown = viewport ?: lastViewport
        if (shown != null && radarAlpha > 0f) {
            RadarLayers(scene, shown, Modifier.matchParentSize().alpha(radarAlpha))
        }
    }
}

@Composable
private fun RadarLayers(scene: MapScene, viewport: MapViewport, modifier: Modifier) {
    val density = LocalDensity.current.density
    // RadarGeometry's thresholds are in dp, like the iPhone's points.
    val radar = RadarGeometry.of(scene.radiusMeters, (viewport.radiusPx / density).toDouble())
    val center = viewport.userPoint
    val radius = viewport.radiusPx

    // The sweep and rings say nothing to a screen reader; the label and the pin do.
    Box(modifier) {
        if (radar.drawsSweep(scene.radiusMeters)) {
            RadarSweep(center, radius, Modifier.matchParentSize())
            RangingRing(center, radius, delayMillis = 0, Modifier.matchParentSize())
            RangingRing(center, radius, delayMillis = 1700, Modifier.matchParentSize())
        }
        if (radar.showsLabel(scene.radiusMeters)) {
            RadarEdgeLabel(scene.radiusLabel, Modifier.placedAt { Offset(center.x + radius, center.y) })
        }
        // Always above the radar layers.
        UserPin(Modifier.placedAt { center })
    }
}

/**
 * Conic radar sweep, 6s per turn; a static wedge when animations are off. Drawn across the whole
 * map rather than in a box the radar's size: zoomed in, that box would be thousands of pixels
 * square, and the mask needs an off-screen layer of it.
 */
@Composable
fun RadarSweep(center: Offset, radius: Float, modifier: Modifier = Modifier) {
    val reduceMotion = rememberReduceMotion()
    val turn = if (reduceMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "sweep")
        val angle by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(6000, easing = LinearEasing)),
            label = "sweep",
        )
        angle
    }
    val wedge = remember { Paint() }
    Canvas(modifier.clearAndSetSemantics { }) {
        if (radius <= 0f) return@Canvas
        val bounds = Rect(center, radius).intersect(Rect(Offset.Zero, size))
        if (bounds.isEmpty) return@Canvas
        drawIntoCanvas { canvas ->
            // The mask needs a layer of its own; only the visible part of the radar gets one.
            canvas.saveLayer(bounds, wedge)
            rotate(turn, pivot = center) {
                drawCircle(
                    Brush.sweepGradient(
                        0f to Nocturne.accent(0.22f), 0.28f to Color.Transparent, 1f to Color.Transparent,
                        center = center,
                    ),
                    radius = radius,
                    center = center,
                )
            }
            // A hollow centre and a soft outer edge, so the wedge reads as light, not a slice.
            drawCircle(
                Brush.radialGradient(
                    0f to Color.Transparent, 0.04f to Color.Transparent, 0.05f to Color.Black,
                    0.6f to Color.Black, 1f to Color.Transparent,
                    center = center, radius = radius,
                ),
                radius = radius,
                center = center,
                blendMode = BlendMode.DstIn,
            )
            canvas.restore()
        }
    }
}

/** Expanding accent ring (`odyRing`, 3.4s). A single faint static ring when animations are off. */
@Composable
fun RangingRing(center: Offset, radius: Float, delayMillis: Int, modifier: Modifier = Modifier) {
    val reduceMotion = rememberReduceMotion()
    val scale: Float
    val opacity: Float
    if (reduceMotion) {
        scale = 1f
        opacity = if (delayMillis == 0) 0.25f else 0f
    } else {
        val transition = rememberInfiniteTransition(label = "ring")
        val progress by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                tween(3400, easing = EaseOut),
                initialStartOffset = StartOffset(delayMillis),
            ),
            label = "ring",
        )
        scale = 0.2f + 0.8f * progress
        opacity = 0.8f * (1f - progress)
    }
    Canvas(modifier.clearAndSetSemantics { }) {
        if (opacity <= 0f || radius <= 0f) return@Canvas
        val line = 1.dp.toPx()
        // strokeBorder: the line sits inside the circle's edge.
        drawCircle(Nocturne.accent.copy(alpha = opacity), radius = max(0f, radius * scale - line / 2), center = center, style = Stroke(line))
    }
}

/**
 * The "flashy" part of `.ody-map2`, as see-through layers above the real map: indigo bloom,
 * faint accent grid, edge vignette.
 */
@Composable
fun NocturneAtmosphere(modifier: Modifier = Modifier) {
    Canvas(modifier.clearAndSetSemantics { }) {
        val reach = max(size.width, size.height)
        // radial-gradient(ellipse 55% 45% at 50% 55%, rgba(38,42,96,.55), transparent 70%)
        drawRect(
            Brush.radialGradient(
                listOf(Color(38, 42, 96).copy(alpha = 0.34f), Color.Transparent),
                center = Offset(size.width * 0.5f, size.height * 0.55f),
                radius = reach * 0.42f,
            ),
            blendMode = BlendMode.Screen,
        )

        // The accent grid, every 120dp.
        val step = 120.dp.toPx()
        val line = 1.dp.toPx()
        val grid = Path()
        var x = 0f
        while (x <= size.width) {
            grid.moveTo(x, 0f)
            grid.lineTo(x, size.height)
            x += step
        }
        var y = 0f
        while (y <= size.height) {
            grid.moveTo(0f, y)
            grid.lineTo(size.width, y)
            y += step
        }
        drawPath(grid, Nocturne.accent(0.05f), style = Stroke(line))

        // radial-gradient(ellipse 70% 60%, transparent 40%, rgba(15,16,25,.85) 100%)
        drawRect(
            Brush.radialGradient(
                0.4f to Color.Transparent,
                1f to Color(15, 16, 25).copy(alpha = 0.62f),
                center = Offset(size.width / 2, size.height / 2),
                radius = reach * 0.62f,
            ),
        )
    }
}

/** Glass re-centre button with the accent ring-dot; shown once the user has panned away. */
@Composable
fun RecenterButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(Nocturne.hitTarget)
            .glass(CircleShape)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = "Re-centre on my position"
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        LogoMark(size = 18.dp)
    }
}
