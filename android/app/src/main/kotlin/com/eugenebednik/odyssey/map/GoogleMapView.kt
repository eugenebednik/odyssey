package com.eugenebednik.odyssey.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.GeoBounds
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.core.MapPoint
import com.eugenebednik.odyssey.core.MapScene
import com.eugenebednik.odyssey.core.MapSize
import com.eugenebednik.odyssey.core.PlacedPin
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.reducedMotion
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMapOptions
import com.google.android.gms.maps.Projection
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.Dash
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.CameraMoveStartedReason
import com.google.maps.android.compose.Circle
import com.google.maps.android.compose.ComposeMapColorScheme
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.MarkerComposable
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.maps.android.compose.rememberUpdatedMarkerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow

/**
 * Google Maps SDK for Android, styled to the Nocturne canvas. The map is always freely pannable
 * and zoomable (rotate and tilt off); everything drawn on it (the ring, pins, people, the way) is
 * a geographic overlay. The camera only moves by itself when [MapCameraModel] says so.
 */
@Composable
internal fun GoogleMapView(
    scene: MapScene,
    camera: MapCameraModel,
    padding: MapPadding?,
    names: Boolean,
    onPin: (String) -> Unit,
    onPerson: (String) -> Unit,
    onProjection: (MapProjection?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val still = reducedMotion()
    val latestOnPin by rememberUpdatedState(onPin)
    val latestOnPerson by rememberUpdatedState(onPerson)
    val latestOnProjection by rememberUpdatedState(onProjection)
    val free = padding ?: MapPadding()

    val cameraState = rememberCameraPositionState {
        val start = GeoBounds.of(scene.fit)?.center ?: Coordinate(0.0, 0.0)
        position = CameraPosition.fromLatLngZoom(start.toLatLng(), 13f)
    }
    var pixels by remember { mutableStateOf(IntSize.Zero) }
    val size = with(density) { MapSize(pixels.width.toDp().value.toDouble(), pixels.height.toDp().value.toDouble()) }
    var loaded by remember { mutableStateOf(false) }
    var handledMove by remember { mutableIntStateOf(0) }
    // Fitting needs a laid-out, loaded map, and to know which part of it is free.
    val ready = loaded && pixels.width > 1 && pixels.height > 1 && padding != null

    val properties = remember {
        MapProperties(
            isBuildingEnabled = false,
            isIndoorEnabled = false,
            mapStyleOptions = MapStyleOptions(NocturneMapStyle.JSON),
            minZoomPreference = 3f,
            maxZoomPreference = 20f,
        )
    }
    val uiSettings = remember {
        MapUiSettings(
            compassEnabled = false,
            indoorLevelPickerEnabled = false,
            mapToolbarEnabled = false,
            myLocationButtonEnabled = false,
            rotationGesturesEnabled = false,
            scrollGesturesEnabled = true,
            tiltGesturesEnabled = false,
            zoomControlsEnabled = false,
            zoomGesturesEnabled = true,
        )
    }

    // Each move once.
    LaunchedEffect(camera.moveId, ready) {
        val target = camera.target
        if (!ready || target == null || camera.moveId == handledMove) return@LaunchedEffect
        val first = handledMove == 0
        handledMove = camera.moveId
        // The new padding reaches the map first: the middle of the free part is what it centres on.
        withFrameNanos { }
        val view = fitting(target, size, free)
        val update = CameraUpdateFactory.newLatLngZoom(view.center.toLatLng(), zoomFor(view.metersPerPoint, view.center.lat))
        try {
            if (first || still) cameraState.move(update) else cameraState.animate(update, Nocturne.Motion.SHEET_MILLIS)
        } catch (cancelled: CancellationException) {
            // A finger, or the next move, took over the camera: that is not a failure.
            currentCoroutineContext().ensureActive()
        } catch (_: IllegalStateException) {
            // The map lost its size in between (a rotation): the next move will frame it.
        }
    }

    // A finger moved the map: never fight it, just offer "Show all".
    LaunchedEffect(cameraState) {
        snapshotFlow { cameraState.isMoving && cameraState.cameraMoveStartedReason == CameraMoveStartedReason.GESTURE }
            .collect { byGesture -> if (byGesture) camera.userDidMoveMap() }
    }

    // Where things are on screen. Restarted when the padding changes, which moves the picture without
    // moving the camera. While the camera moves only the radar follows, each time; which pins have
    // room for a name is worked out when it stands still.
    var resting by remember { mutableStateOf<Projection?>(null) }
    LaunchedEffect(padding, ready) {
        if (!ready) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        snapshotFlow { cameraState.position to cameraState.isMoving }.collect { (position, moving) ->
            val projection = cameraState.projection ?: return@collect
            val metersPerPixel = metersPerPixel(position, density.density)
            latestOnProjection(MapProjection(metersPerPixel) { projection.toScreenLocation(it.toLatLng()).let { at -> Offset(at.x.toFloat(), at.y.toFloat()) } })
            if (!moving) resting = projection
        }
    }
    val now = resting
    val placed = if (now == null) emptyMap() else placePins(scene, size, free, names) { at ->
        now.toScreenLocation(at.toLatLng()).let { MapPoint((it.x / density.density).toDouble(), (it.y / density.density).toDouble()) }
    }

    GoogleMap(
        modifier = modifier.onSizeChanged { pixels = it },
        cameraPositionState = cameraState,
        googleMapOptionsFactory = { GoogleMapOptions().backgroundColor(Nocturne.canvas.toArgb()) },
        properties = properties,
        uiSettings = uiSettings,
        onMapLoaded = { loaded = true },
        contentPadding = PaddingValues(start = free.leading.dp, top = free.top.dp, end = free.trailing.dp, bottom = free.bottom.dp),
        mapColorScheme = ComposeMapColorScheme.DARK,
    ) {
        scene.ring?.let { ring ->
            Circle(
                center = ring.center.toLatLng(), radius = ring.meters, strokeColor = Nocturne.accent(0.6f), fillColor = Nocturne.accent(0.05f),
                strokeWidth = with(density) { 1.dp.toPx() }, clickable = false,
            )
        }

        // The way: solid for the roads of a day, dashed for a straight line that is only a sketch.
        val path = scene.path.orEmpty()
        if (path.size >= 2) {
            val dash = with(density) { 6.dp.toPx() }
            Polyline(
                points = path.map { it.toLatLng() }, color = Nocturne.accent, width = with(density) { (if (scene.sketch) 2.dp else 3.5.dp).toPx() },
                pattern = if (scene.sketch) listOf(Dash(dash), Gap(dash)) else null, geodesic = false, zIndex = 1f,
            )
        }

        for (pin in scene.pins) {
            val place = placed[pin.id] ?: PlacedPin(dot = false)
            key(pin.id) {
                MarkerComposable(
                    pin, place,
                    state = rememberUpdatedMarkerState(position = pin.at.toLatLng()),
                    contentDescription = "${pin.name}, ${pin.status}",
                    anchor = if (place.dot) Offset(0.5f, 0.5f) else Offset(0.5f, (AROUND + PIN_HEIGHT) / (AROUND * 2f + PIN_HEIGHT)),
                    zIndex = 6f - pin.rank.ordinal,
                    // Handled: no info window, no automatic camera jump.
                    onClick = {
                        latestOnPin(pin.id)
                        true
                    },
                ) {
                    // Room around it, so that neither its glow nor a name that stands to one side is
                    // cut off by the edge of the picture.
                    PinBadge(pin, place, Modifier.padding(horizontal = (AROUND + abs(place.nameShift ?: 0.0)).dp, vertical = AROUND.dp))
                }
            }
        }

        // The others in a group trip. Keyed by their own ids, so a member leaving removes only
        // their pin, and a member id can never collide with that of a place.
        for (person in scene.people) {
            key("person ${person.id}") {
                MarkerComposable(
                    person,
                    state = rememberUpdatedMarkerState(position = person.at.toLatLng()),
                    contentDescription = person.name,
                    anchor = Offset(0.5f, 0.5f),
                    zIndex = 7f,
                    onClick = {
                        latestOnPerson(person.id)
                        true
                    },
                ) { PersonPin(person, Modifier.padding(AROUND.dp)) }
            }
        }
        for (mark in scene.marks) {
            key("mark ${mark.label}") {
                MarkerComposable(
                    mark.label,
                    state = rememberUpdatedMarkerState(position = mark.at.toLatLng()),
                    contentDescription = mark.label,
                    anchor = Offset(0.5f, 0.5f),
                    zIndex = 8f,
                    onClick = { true },
                ) { MarkPin(mark, Modifier.padding(AROUND.dp)) }
            }
        }
    }
}

private const val AROUND = 12

private fun Coordinate.toLatLng() = LatLng(lat, lng)

private fun metersPerPixel(position: CameraPosition, density: Float): Double =
    2 * PI * 6_378_137 / 256 * cos(position.target.latitude * PI / 180) / 2.0.pow(position.zoom.toDouble()) / density

/**
 * Dark style close to the canvas: #12141f land, slightly lighter roads, muted labels,
 * deep-indigo water.
 */
object NocturneMapStyle {
    const val JSON = """
    [
      {"elementType":"geometry","stylers":[{"color":"#12141f"}]},
      {"elementType":"labels.icon","stylers":[{"visibility":"off"}]},
      {"elementType":"labels.text.fill","stylers":[{"color":"#9397ab"}]},
      {"elementType":"labels.text.stroke","stylers":[{"color":"#0f1019"}]},
      {"featureType":"administrative","elementType":"geometry","stylers":[{"color":"#292b31"}]},
      {"featureType":"administrative.locality","elementType":"labels.text.fill","stylers":[{"color":"#b2b6ca"}]},
      {"featureType":"poi","stylers":[{"visibility":"off"}]},
      {"featureType":"poi.park","elementType":"geometry","stylers":[{"visibility":"on"},{"color":"#141a24"}]},
      {"featureType":"road","elementType":"geometry","stylers":[{"color":"#1d2030"}]},
      {"featureType":"road","elementType":"geometry.stroke","stylers":[{"color":"#161826"}]},
      {"featureType":"road","elementType":"labels.text.fill","stylers":[{"color":"#7d8196"}]},
      {"featureType":"road.highway","elementType":"geometry","stylers":[{"color":"#262a44"}]},
      {"featureType":"road.arterial","elementType":"geometry","stylers":[{"color":"#20233a"}]},
      {"featureType":"transit","stylers":[{"visibility":"off"}]},
      {"featureType":"water","elementType":"geometry","stylers":[{"color":"#15183a"}]},
      {"featureType":"water","elementType":"labels.text.fill","stylers":[{"color":"#5d5294"}]}
    ]
    """
}
