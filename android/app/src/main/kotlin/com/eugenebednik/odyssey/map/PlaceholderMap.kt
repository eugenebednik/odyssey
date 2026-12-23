package com.eugenebednik.odyssey.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.FlatMapCamera
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.MapPoint
import com.eugenebednik.odyssey.core.MapSize
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Keyless stand-in for Google Maps, so the app runs on an emulator with zero keys. It behaves
 * like the real thing: drag to pan, pinch to zoom, never locked; pins, the radius circle, the
 * route and the user dot are all anchored to coordinates through [FlatMapCamera].
 */
@Composable
fun PlaceholderMap(
    scene: MapScene,
    camera: MapCameraModel,
    onSelect: (String) -> Unit,
    onViewport: (MapViewport?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val reduceMotion = rememberReduceMotion()
    val scope = rememberCoroutineScope()
    val latestScene by rememberUpdatedState(scene)
    val latestCamera by rememberUpdatedState(camera)
    val latestOnViewport by rememberUpdatedState(onViewport)

    var flat by remember { mutableStateOf(FlatMapCamera(Coordinate(38.7118, -9.13), 12.0)) }
    // In dp, like everything FlatMapCamera works in.
    var size by remember { mutableStateOf(MapSize(0.0, 0.0)) }
    var handledCommandId by remember { mutableIntStateOf(0) }
    val moving = remember { CameraMove() }

    /** Programmatic moves from [MapCameraModel]. Gestures never go through here. */
    fun apply(force: Boolean) {
        val current = latestScene
        val command = current.command ?: return
        if (size.width <= 1 || size.height <= 1) return
        if (force) {
            if (latestCamera.hasPannedAway) return
        } else if (current.commandId == handledCommandId) {
            return
        }
        handledCommandId = current.commandId
        val next = flat.applying(command, size, current.padding)
        if (next == flat) return
        moving.job?.cancel()
        if (reduceMotion) {
            flat = next
            return
        }
        val from = flat
        moving.job = scope.launch {
            animate(0f, 1f, animationSpec = tween(Nocturne.Motion.SHEET_MILLIS, easing = Nocturne.Motion.sheet)) { t, _ ->
                flat = from.towards(next, t.toDouble())
            }
        }
    }

    LaunchedEffect(scene.commandId) { apply(force = false) }

    fun point(coordinate: Coordinate): Offset {
        val p = flat.point(coordinate, size, scene.padding)
        return Offset((p.x * density).toFloat(), (p.y * density).toFloat())
    }

    val user = scene.user
    val viewport = if (user != null && size.width > 1) {
        MapViewport(point(user), (flat.points(scene.radiusMeters) * density).toFloat())
    } else {
        null
    }
    LaunchedEffect(viewport) { latestOnViewport(viewport) }

    Box(
        modifier
            .background(Nocturne.canvas)
            .onSizeChanged {
                val first = size.width <= 1 || size.height <= 1
                size = MapSize(it.width / density.toDouble(), it.height / density.toDouble())
                // The first real size runs the waiting command; later ones re-frame it, unless
                // the user has moved the map since.
                apply(force = !first)
            },
    ) {
        GeoGrid(
            camera = flat,
            focus = FlatMapCamera.focus(size, scene.padding),
            modifier = Modifier
                .matchParentSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        moving.job?.cancel()
                        latestCamera.userDidMoveMap()
                        flat = flat.panned(pan.x / density.toDouble(), pan.y / density.toDouble()).zoomed(zoom.toDouble())
                    }
                },
        )

        if (user != null && viewport != null) {
            val radius = viewport.radiusPx
            val center = viewport.userPoint
            Canvas(Modifier.matchParentSize().clearAndSetSemantics { }) {
                drawCircle(Nocturne.accent(0.05f), radius = radius, center = center)
                val line = 1.dp.toPx()
                drawCircle(
                    Nocturne.accent(0.45f),
                    radius = (radius - line / 2).coerceAtLeast(0f),
                    center = center,
                    style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()))),
                )
            }

            // The others in a group trip. Drawn under the venue pins and the "you" dot: useful,
            // but not what the screen is primarily about.
            for (member in scene.members) {
                key(member.id) {
                    TripMemberPin(member.name, Modifier.placedAt { point(member.coordinate) }, isHost = member.isHost)
                }
            }

            val route = scene.routeCoordinates.map(::point)
            if (route.size >= 2) {
                RouteLine(route, isLoop = scene.planRoute.isNotEmpty(), Modifier.matchParentSize())
            }
            // The "you are here" pin is drawn by MapCanvas, above the radar.
        }

        scene.pins.forEachIndexed { index, pin ->
            key(pin.id) {
                PinButton(
                    pin = pin,
                    index = index,
                    reduceMotion = reduceMotion,
                    onClick = { onSelect(pin.id) },
                    // The stem's tip sits on the coordinate.
                    position = { point(pin.coordinate) },
                )
            }
        }

        Text(
            "Placeholder map · set mapsApiKey for Google Maps".uppercase(),
            style = OdyType.mono(Nocturne.mutedDeep),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 14.dp, top = (scene.padding.top + 4).dp)
                .clearAndSetSemantics { },
        )
    }
}

/** The running programmatic camera animation, cancelled the moment a finger touches the map. */
private class CameraMove {
    var job: Job? = null
}

/** A step of the way from this camera to [target]: the centre slides, the scale zooms evenly. */
private fun FlatMapCamera.towards(target: FlatMapCamera, t: Double): FlatMapCamera = FlatMapCamera(
    Coordinate(
        lat = center.lat + (target.center.lat - center.lat) * t,
        lng = center.lng + (target.center.lng - center.lng) * t,
    ),
    metersPerPoint * (target.metersPerPoint / metersPerPoint).pow(t),
)

/** A venue pin with a full-size touch target, fading up in list order as the results arrive. */
@Composable
private fun PinButton(
    pin: MapScene.Pin,
    index: Int,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    position: () -> Offset,
) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        shown.animateTo(
            1f,
            if (reduceMotion) {
                tween(200, easing = EaseOut)
            } else {
                tween(Nocturne.Motion.FADE_UP_MILLIS, delayMillis = index * Nocturne.Motion.STAGGER_MILLIS, easing = EaseOut)
            },
        )
    }
    Box(
        Modifier
            .zIndex(if (pin.isSelected) 2f else 1f)
            .offset {
                val target = position()
                val side = Nocturne.hitTarget.toPx()
                IntOffset((target.x - side / 2).roundToInt(), (target.y - side).roundToInt())
            }
            .size(Nocturne.hitTarget)
            .graphicsLayer {
                alpha = shown.value
                translationY = if (reduceMotion) 0f else (1f - shown.value) * 6.dp.toPx()
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = "${pin.name}, pin ${pin.indexText}"
                role = Role.Button
                selected = pin.isSelected
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        PinBadge(pin)
    }
}

/** A grid anchored to geography rather than the screen, so panning and zooming read as movement. */
@Composable
private fun GeoGrid(camera: FlatMapCamera, focus: MapPoint, modifier: Modifier) {
    Canvas(
        modifier.semantics { contentDescription = "Map. Drag to pan, pinch to zoom" },
    ) {
        val density = density.toDouble()
        // Pick a spacing (in metres) that lands between ~68 and ~136 dp on screen.
        val majorMeters = 2.0.pow(log2(camera.metersPerPoint * 96).roundedHalfAway())
        val major = majorMeters / camera.metersPerPoint
        val minor = major / 4

        // Metres east / north of a fixed origin, at a latitude quantised so the grid does not
        // shimmer while panning north–south.
        val referenceLatitude = (camera.center.lat / 2).roundedHalfAway() * 2
        val east = camera.center.lng * 111_320 * cos(referenceLatitude * Math.PI / 180)
        val north = camera.center.lat * 111_320

        fun DrawScope.lines(step: Double, alpha: Float) {
            if (step <= 6) return
            val phaseX = -(east / camera.metersPerPoint).rem(step)
            val phaseY = (north / camera.metersPerPoint).rem(step)
            val width = size.width / density
            val height = size.height / density
            val color = Nocturne.text.copy(alpha = alpha)
            val stroke = 1.dp.toPx()
            var x = focus.x + phaseX - ceil(focus.x / step) * step
            while (x <= width) {
                val px = (x * density).toFloat()
                drawLine(color, Offset(px, 0f), Offset(px, size.height), stroke)
                x += step
            }
            var y = focus.y + phaseY - ceil(focus.y / step) * step
            while (y <= height) {
                val py = (y * density).toFloat()
                drawLine(color, Offset(0f, py), Offset(size.width, py), stroke)
                y += step
            }
        }

        lines(minor, 0.035f)
        lines(major, 0.07f)
    }
}

/**
 * The accent route: dashed with a marching dash offset (`odyDash`, 1s) from the user to the
 * selected venue; a solid glowing loop for a day plan.
 */
@Composable
private fun RouteLine(points: List<Offset>, isLoop: Boolean, modifier: Modifier) {
    val reduceMotion = rememberReduceMotion()
    val phase = if (reduceMotion || isLoop) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "dash")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 12f,
            animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing)),
            label = "dash",
        )
        value
    }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Canvas(modifier.clearAndSetSemantics { }) {
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (point in points.drop(1)) lineTo(point.x, point.y)
        }
        val dp = 1.dp.toPx()
        paint.apply {
            style = android.graphics.Paint.Style.STROKE
            color = Nocturne.accent.toArgb()
            strokeWidth = (if (isLoop) 2.5f else 1.5f) * dp
            strokeCap = if (isLoop) android.graphics.Paint.Cap.ROUND else android.graphics.Paint.Cap.BUTT
            strokeJoin = if (isLoop) android.graphics.Paint.Join.ROUND else android.graphics.Paint.Join.MITER
            // The glow under the line (shadow radius 4 for the loop, 2 for the dashed leg).
            setShadowLayer((if (isLoop) 4f else 2f) * dp, 0f, 0f, Nocturne.accent(0.8f).toArgb())
            // dashPhase -12 over 1s: the dashes march from the user towards the venue.
            pathEffect = if (isLoop) null else android.graphics.DashPathEffect(floatArrayOf(6 * dp, 6 * dp), -phase * dp)
        }
        drawIntoCanvas { it.nativeCanvas.drawPath(path.asAndroidPath(), paint) }
    }
}

/** Swift's `rounded()`: halves away from zero, so the grid snaps where the iPhone's does. */
private fun Double.roundedHalfAway(): Double = if (this >= 0) floor(this + 0.5) else -floor(-this + 0.5)
