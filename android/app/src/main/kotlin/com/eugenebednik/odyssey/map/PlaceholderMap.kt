package com.eugenebednik.odyssey.map

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.FlatMapCamera
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.core.MapPoint
import com.eugenebednik.odyssey.core.MapScene
import com.eugenebednik.odyssey.core.MapSize
import com.eugenebednik.odyssey.core.PlacedPin
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.reducedMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow

/**
 * Keyless stand-in for Google Maps, so the app runs with zero keys. It behaves like the real thing:
 * drag to pan, pinch to zoom, never locked; pins, the ring, the way and the people are all anchored
 * to coordinates through [FlatMapCamera].
 */
@Composable
internal fun PlaceholderMap(
    scene: MapScene,
    camera: MapCameraModel,
    padding: MapPadding?,
    names: Boolean,
    onPin: (String) -> Unit,
    onPerson: (String) -> Unit,
    onProjection: (MapProjection?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val still = reducedMotion()
    val scope = rememberCoroutineScope()
    val latestOnProjection by rememberUpdatedState(onProjection)
    val free = padding ?: MapPadding()

    var flat by remember { mutableStateOf<FlatMapCamera?>(null) }
    // In dp, like everything FlatMapCamera works in.
    var size by remember { mutableStateOf(MapSize(0.0, 0.0)) }
    var handledMove by remember { mutableIntStateOf(0) }
    val moving = remember { CameraMove() }
    val ready = padding != null && size.width > 1 && size.height > 1

    // Each move once.
    LaunchedEffect(camera.moveId, ready) {
        val target = camera.target
        if (!ready || target == null || camera.moveId == handledMove) return@LaunchedEffect
        handledMove = camera.moveId
        val next = fitting(target, size, free)
        moving.job?.cancel()
        val from = flat
        if (still || from == null) {
            flat = next
            return@LaunchedEffect
        }
        moving.job = scope.launch {
            animate(0f, 1f, animationSpec = tween(Nocturne.Motion.SHEET_MILLIS, easing = Nocturne.Motion.sheet)) { t, _ ->
                flat = from.towards(next, t.toDouble())
            }
        }
    }

    Box(
        modifier
            .background(Nocturne.canvas)
            .onSizeChanged { size = MapSize(it.width / density.toDouble(), it.height / density.toDouble()) },
    ) {
        val seen = flat ?: return@Box
        fun point(at: Coordinate): Offset = seen.point(at, size, free).let { Offset((it.x * density).toFloat(), (it.y * density).toFloat()) }
        LaunchedEffect(seen, size, free) { latestOnProjection(MapProjection(seen.metersPerPoint / density, ::point)) }

        GeoGrid(
            camera = seen,
            focus = FlatMapCamera.focus(size, free),
            modifier = Modifier
                .matchParentSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        moving.job?.cancel()
                        camera.userDidMoveMap()
                        flat = flat?.panned(pan.x / density.toDouble(), pan.y / density.toDouble())?.zoomed(zoom.toDouble())
                    }
                },
        )

        scene.ring?.let { ring ->
            Canvas(Modifier.matchParentSize().clearAndSetSemantics { }) {
                val radius = (seen.points(ring.meters) * density).toFloat()
                drawCircle(Nocturne.accent(0.05f), radius = radius, center = point(ring.center))
                drawCircle(Nocturne.accent(0.6f), radius = radius, center = point(ring.center), style = Stroke(1.dp.toPx()))
            }
        }
        val way = scene.path.orEmpty().map(::point)
        if (way.size >= 2) WayLine(way, scene.sketch, Modifier.matchParentSize())

        for (mark in scene.marks) key("mark ${mark.label}") { MarkPin(mark, Modifier.placedAt { point(mark.at) }) }
        val placed = placePins(scene, size, free, names) { seen.point(it, size, free) }
        for (pin in scene.pins) {
            val place = placed[pin.id] ?: PlacedPin(dot = false)
            key(pin.id) { PinButton("${pin.name}, ${pin.status}", 5f - pin.rank.ordinal, place.dot, { onPin(pin.id) }, { point(pin.at) }) { PinBadge(pin, place) } }
        }
        for (person in scene.people) {
            key("person ${person.id}") { PinButton(person.name, 6f, true, { onPerson(person.id) }, { point(person.at) }) { PersonPin(person) } }
        }

        Text(
            "Placeholder map. Set mapsApiKey for Google Maps",
            style = OdyType.body(12, color = Nocturne.muted),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = (free.leading + 12).dp, top = (free.top + 4).dp)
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

/** A pin with a target of the full size. A dot and a person are on their place, a pin stands above it. */
@Composable
private fun PinButton(label: String, order: Float, centred: Boolean, onClick: () -> Unit, position: () -> Offset, content: @Composable () -> Unit) {
    Box(
        Modifier
            .zIndex(order)
            .placedAt(anchorY = if (centred) 0.5f else 1f, point = position)
            .defaultMinSize(Nocturne.hitTarget, Nocturne.hitTarget)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick { onClick(); true }
            },
        contentAlignment = if (centred) Alignment.Center else Alignment.BottomCenter,
    ) { content() }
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

/** The way: a solid, glowing line for the roads of a day; dashes for a straight line that is only a sketch. */
@Composable
private fun WayLine(points: List<Offset>, sketch: Boolean, modifier: Modifier) {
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
            strokeWidth = (if (sketch) 2f else 3f) * dp
            strokeCap = if (sketch) android.graphics.Paint.Cap.BUTT else android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
            setShadowLayer((if (sketch) 2f else 5f) * dp, 0f, 0f, Nocturne.accent(0.8f).toArgb())
            pathEffect = if (sketch) android.graphics.DashPathEffect(floatArrayOf(6 * dp, 6 * dp), 0f) else null
        }
        drawIntoCanvas { it.nativeCanvas.drawPath(path.asAndroidPath(), paint) }
    }
}

/** Swift's `rounded()`: halves away from zero, so the grid snaps where the iPhone's does. */
private fun Double.roundedHalfAway(): Double = if (this >= 0) floor(this + 0.5) else -floor(-this + 0.5)
