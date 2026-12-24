package com.eugenebednik.odyssey.map

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.core.MapScene
import com.eugenebednik.odyssey.core.RadarGeometry
import com.eugenebednik.odyssey.core.SceneRing
import com.eugenebednik.odyssey.services.AppConfig
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.glass
import com.eugenebednik.odyssey.theme.reducedMotion
import kotlin.math.max

/** Google's map, or the drawn one that needs no key and no network. The tests always take the second. */
val LocalGoogleMaps = staticCompositionLocalOf { AppConfig.hasMapsKey }

/**
 * The map, always freely pannable, with the Nocturne treatment over it. It is only made once a place
 * is known: whoever has no scene does not call this.
 *
 * Bottom to top: the live map (Google Maps, or the keyless stand-in) with everything that has a
 * place on it · translucent atmosphere (indigo bloom, vignette) · the radar, while something is being
 * looked for and at no other time · "Show all", once somebody has moved the map. Only the last one
 * takes touches, so pan and zoom always reach the map.
 */
@Composable
fun MapCanvas(
    scene: MapScene,
    camera: MapCameraModel,
    /** What lies over the map. Null until that has been measured: before, nothing can be fitted. */
    padding: MapPadding?,
    /** There is room for names on the pins. */
    names: Boolean,
    onPin: (String) -> Unit,
    onPerson: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var projection by remember { mutableStateOf<MapProjection?>(null) }
    LaunchedEffect(scene, camera) { camera.show(scene) }

    Box(modifier.background(Nocturne.canvas).clipToBounds()) {
        if (LocalGoogleMaps.current) {
            GoogleMapView(scene, camera, padding, names, onPin, onPerson, onProjection = { projection = it }, Modifier.fillMaxSize())
        } else {
            PlaceholderMap(scene, camera, padding, names, onPin, onPerson, onProjection = { projection = it }, Modifier.fillMaxSize())
        }
        Atmosphere(Modifier.matchParentSize())

        val seen by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val ring = scene.ring
        val where = projection
        if (ring != null && where != null && scene.searching && seen.isAtLeast(Lifecycle.State.STARTED)) Radar(ring, where, Modifier.matchParentSize())

        if (camera.hasPannedAway && padding != null) {
            LinkButton(
                "Show all", camera::showAll,
                Modifier.align(Alignment.BottomEnd).padding(end = (padding.trailing + 12).dp, bottom = (padding.bottom + 12).dp).glass(RoundedCornerShape(12.dp)).padding(horizontal = 8.dp),
                color = Nocturne.accentText,
            )
        }
    }
}

/**
 * The radar over the area that is being searched: its edge is how far to look. One turn takes six
 * seconds; with "Remove animations" it is a wedge that stands still. Drawn across the whole map
 * rather than in a box the radar's size: zoomed in, that box would be thousands of pixels square, and
 * the mask needs an off-screen layer of it.
 */
@Composable
private fun Radar(ring: SceneRing, projection: MapProjection, modifier: Modifier) {
    val density = LocalDensity.current.density
    val radius = projection.length(ring.meters)
    if (!RadarGeometry.of(ring.meters, (radius / density).toDouble()).drawsSweep(ring.meters)) return
    val turn = if (RadarGeometry.turns(searching = true, onScreen = true, reducedMotion = reducedMotion())) {
        rememberInfiniteTransition(label = "sweep").animateFloat(0f, 360f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "sweep")
    } else {
        remember { mutableFloatStateOf(0f) }
    }
    val layer = remember { Paint() }
    Canvas(modifier.clearAndSetSemantics { }) {
        val center = projection.point(ring.center)
        val bounds = Rect(center, radius).intersect(Rect(Offset.Zero, size))
        if (bounds.isEmpty) return@Canvas
        drawIntoCanvas { canvas ->
            // The mask needs a layer of its own; only the visible part of the radar gets one.
            canvas.saveLayer(bounds, layer)
            rotate(turn.value - 90f, pivot = center) {
                drawCircle(
                    Brush.sweepGradient(0f to Color.Transparent, 0.78f to Color.Transparent, 1f to Nocturne.accent(0.42f), center = center),
                    radius = radius, center = center,
                )
            }
            // A hollow centre and a soft outer edge, so the wedge reads as light, not a slice.
            drawCircle(
                Brush.radialGradient(
                    0f to Color.Transparent, 0.04f to Color.Transparent, 0.05f to Color.Black, 0.7f to Color.Black, 1f to Color.Transparent,
                    center = center, radius = radius,
                ),
                radius = radius, center = center, blendMode = BlendMode.DstIn,
            )
            canvas.restore()
        }
    }
}

/** See-through layers above the real map: an indigo bloom and a vignette. They stand still. */
@Composable
private fun Atmosphere(modifier: Modifier = Modifier) {
    Canvas(modifier.clearAndSetSemantics { }) {
        val reach = max(size.width, size.height)
        // radial-gradient(ellipse 55% 45% at 50% 55%, rgba(38,42,96,.55), transparent 70%)
        drawRect(
            Brush.radialGradient(
                listOf(Color(38, 42, 96).copy(alpha = 0.34f), Color.Transparent),
                center = Offset(size.width * 0.5f, size.height * 0.55f), radius = reach * 0.42f,
            ),
            blendMode = BlendMode.Screen,
        )
        // radial-gradient(ellipse 70% 60%, transparent 40%, rgba(15,16,25,.85) 100%)
        drawRect(
            Brush.radialGradient(
                0.4f to Color.Transparent, 1f to Color(15, 16, 25).copy(alpha = 0.5f),
                center = Offset(size.width / 2, size.height / 2), radius = reach * 0.62f,
            ),
        )
    }
}
