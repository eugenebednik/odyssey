package com.eugenebednik.odyssey.map

import android.graphics.Point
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.GeoBounds
import com.eugenebednik.odyssey.core.MapCameraCommand
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.theme.Nocturne
import com.google.android.gms.maps.CameraUpdate
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMapOptions
import com.google.android.gms.maps.Projection
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.Dash
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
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
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/**
 * Google Maps SDK for Android, styled to the Nocturne canvas. The map is always freely pannable
 * and zoomable (rotate and tilt off); everything drawn on it (radius circle, venue badges,
 * members, route) is a geographic overlay. The camera only moves programmatically through
 * [MapCameraModel] commands.
 *
 * @param onViewport user position and radius length on screen, for the radar and pin layered
 *   above the map.
 */
@Composable
fun GoogleMapView(
    scene: MapScene,
    camera: MapCameraModel,
    onSelect: (String) -> Unit,
    onViewport: (MapViewport?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val latestScene by rememberUpdatedState(scene)
    val latestCamera by rememberUpdatedState(camera)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnViewport by rememberUpdatedState(onViewport)

    val cameraState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(scene.user?.lat ?: 38.7118, scene.user?.lng ?: -9.13), 14f)
    }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    var loaded by remember { mutableStateOf(false) }
    var handledCommandId by remember { mutableIntStateOf(0) }
    // Fitting needs a laid-out, loaded map.
    val ready = loaded && mapSize.width > 1 && mapSize.height > 1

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

    /** The region in view inside the padding, from the projection itself. */
    fun visible(projection: Projection?): GeoBounds? {
        projection ?: return null
        val inset = latestScene.padding.inPixels(density.density)
        val leading = inset.leading.toInt()
        val left = if (layoutDirection == LayoutDirection.Ltr) leading else 0
        val right = mapSize.width - if (layoutDirection == LayoutDirection.Ltr) 0 else leading
        val top = inset.top.toInt()
        val bottom = max(top, mapSize.height - inset.bottom.toInt())
        val corners = listOf(Point(left, top), Point(right, top), Point(left, bottom), Point(right, bottom))
            .map { projection.fromScreenLocation(it) }
        return GeoBounds.of(corners.map { Coordinate(it.latitude, it.longitude) })
    }

    suspend fun animate(update: CameraUpdate) {
        try {
            cameraState.animate(update)
        } catch (cancelled: CancellationException) {
            // A finger, or the next command, took over the camera: that is not a failure.
            currentCoroutineContext().ensureActive()
        } catch (_: IllegalStateException) {
            // The map lost its size in between (a rotation): the next command will frame it.
        }
    }

    fun fit(bounds: GeoBounds, paddingDp: Int): CameraUpdate =
        CameraUpdateFactory.newLatLngBounds(bounds.toLatLngBounds(), with(density) { paddingDp.dp.roundToPx() })

    // Camera commands, once each. Padding lands first: fitting, the visible region and the
    // Google logo all respect it.
    LaunchedEffect(scene.commandId, ready) {
        if (!ready) return@LaunchedEffect
        val current = latestScene
        val command = current.command ?: return@LaunchedEffect
        if (current.commandId == handledCommandId) return@LaunchedEffect
        handledCommandId = current.commandId
        withFrameNanos { }
        when (command) {
            is MapCameraCommand.Frame -> animate(fit(GeoBounds.around(command.center, command.radiusMeters), 24))
            is MapCameraCommand.Fit -> animate(fit(command.bounds, 36))
            is MapCameraCommand.MoveTo -> animate(CameraUpdateFactory.newLatLng(command.coordinate.toLatLng()))
            is MapCameraCommand.EnsureRadar -> {
                // The live radius slider: zoom out only once the radar outgrows what is visible.
                if (MapCameraModel.radarOutgrows(command.center, command.radiusMeters, visible(cameraState.projection))) {
                    animate(fit(GeoBounds.around(command.center, command.radiusMeters), 24))
                }
            }
            is MapCameraCommand.Reveal -> {
                if (MapCameraModel.needsReveal(command.coordinate, visible(cameraState.projection))) {
                    animate(fit(command.bounds, 48))
                }
            }
        }
    }

    // A finger moved the map: never fight it, just offer the re-centre button.
    LaunchedEffect(cameraState) {
        snapshotFlow { cameraState.isMoving && cameraState.cameraMoveStartedReason == CameraMoveStartedReason.GESTURE }
            .collect { byGesture -> if (byGesture) latestCamera.userDidMoveMap() }
    }

    // Where the user and the radius edge are on screen, on every camera move. Restarted when the
    // padding changes, which moves the picture without moving the camera.
    LaunchedEffect(scene.user, scene.radiusMeters, scene.padding, ready) {
        val user = scene.user
        if (user == null || !ready) {
            latestOnViewport(null)
            return@LaunchedEffect
        }
        // Let the new padding reach the map before projecting through it.
        withFrameNanos { }
        withFrameNanos { }
        snapshotFlow { cameraState.position }.collect {
            val projection = cameraState.projection ?: return@collect
            val point = projection.toScreenLocation(user.toLatLng())
            // Mercator-correct at the user's latitude, so the radar's edge is the radius.
            val eastward = user.lng + scene.radiusMeters / (111_320 * max(0.01, cos(user.lat * PI / 180)))
            val edge = projection.toScreenLocation(LatLng(user.lat, eastward))
            latestOnViewport(
                MapViewport(
                    userPoint = Offset(point.x.toFloat(), point.y.toFloat()),
                    radiusPx = hypot((edge.x - point.x).toFloat(), (edge.y - point.y).toFloat()),
                ),
            )
        }
    }

    val padding = scene.padding
    GoogleMap(
        modifier = modifier.onSizeChanged { mapSize = it },
        cameraPositionState = cameraState,
        googleMapOptionsFactory = { GoogleMapOptions().backgroundColor(Nocturne.canvas.toArgb()) },
        properties = properties,
        uiSettings = uiSettings,
        onMapLoaded = { loaded = true },
        contentPadding = PaddingValues(start = padding.leading.dp, top = padding.top.dp, bottom = padding.bottom.dp),
        mapColorScheme = ComposeMapColorScheme.DARK,
    ) {
        // The radius circle is geographic. The "you are here" pin itself is drawn by MapCanvas
        // (projected through the viewport) so that it always sits above the radar layers.
        scene.user?.let { user ->
            Circle(
                center = user.toLatLng(),
                radius = scene.radiusMeters,
                strokeColor = Nocturne.accent(0.45f),
                fillColor = Nocturne.accent(0.05f),
                strokeWidth = with(density) { 1.dp.toPx() },
                clickable = false,
            )
        }

        // The accent route: a dashed line from the user to the selected venue, or, while a day
        // plan is shown, the planned loop as a solid line (decoded road geometry when the API
        // sent it). The marching dashes are placeholder-only: a map polyline cannot animate.
        val route = scene.routeCoordinates
        if (route.size >= 2) {
            val dash = with(density) { 6.dp.toPx() }
            Polyline(
                points = route.map { it.toLatLng() },
                color = Nocturne.accent,
                width = with(density) { (if (scene.planRoute.isEmpty()) 2.dp else 3.5.dp).toPx() },
                pattern = if (scene.planRoute.isEmpty()) listOf(Dash(dash), Gap(dash)) else null,
                geodesic = false,
                zIndex = 1f,
            )
        }

        for (pin in scene.pins) {
            key(pin.id) {
                MarkerComposable(
                    pin,
                    state = rememberUpdatedMarkerState(position = pin.coordinate.toLatLng()),
                    contentDescription = "${pin.name}, pin ${pin.indexText}",
                    anchor = Offset(0.5f, (PIN_PADDING + PIN_HEIGHT) / (PIN_PADDING * 2 + PIN_HEIGHT)),
                    zIndex = if (pin.isSelected) 4f else 2f,
                    // Handled: no info window, no automatic camera jump.
                    onClick = {
                        latestOnSelect(pin.id)
                        true
                    },
                ) {
                    // Room around the 30 × 40 badge so its glow is not clipped by the bitmap.
                    PinBadge(pin, Modifier.padding(PIN_PADDING.dp))
                }
            }
        }

        // The others in a group trip. Keyed by their own ids, so a member leaving removes only
        // their pin, and a member id can never collide with a venue id.
        for (member in scene.members) {
            key("member-${member.id}") {
                MarkerComposable(
                    member,
                    state = rememberUpdatedMarkerState(position = member.coordinate.toLatLng()),
                    contentDescription = if (member.isHost) "${member.name}, host" else member.name,
                    // TripMemberPin centres its dot, and the padding is even all round.
                    anchor = Offset(0.5f, 0.5f),
                    // Below the venue pins and the user: useful, not the point of the screen.
                    zIndex = 1f,
                    onClick = { true },
                ) {
                    TripMemberPin(member.name, Modifier.padding(PIN_PADDING.dp), isHost = member.isHost)
                }
            }
        }
    }
}

private const val PIN_PADDING = 12f
private const val PIN_HEIGHT = 40f

private fun Coordinate.toLatLng() = LatLng(lat, lng)

private fun GeoBounds.toLatLngBounds() = LatLngBounds(LatLng(south, west), LatLng(north, east))

private fun MapPadding.inPixels(density: Float) = MapPadding(top * density, bottom * density, leading * density)

/**
 * Dark style close to the canvas: #12141f land, slightly lighter roads, muted labels,
 * deep-indigo water.
 */
object NocturneMapStyle {
    const val JSON = """
    [
      {"elementType":"geometry","stylers":[{"color":"#12141f"}]},
      {"elementType":"labels.icon","stylers":[{"visibility":"off"}]},
      {"elementType":"labels.text.fill","stylers":[{"color":"#75798c"}]},
      {"elementType":"labels.text.stroke","stylers":[{"color":"#0f1019"}]},
      {"featureType":"administrative","elementType":"geometry","stylers":[{"color":"#292b31"}]},
      {"featureType":"administrative.locality","elementType":"labels.text.fill","stylers":[{"color":"#b2b6ca"}]},
      {"featureType":"poi","stylers":[{"visibility":"off"}]},
      {"featureType":"poi.park","elementType":"geometry","stylers":[{"visibility":"on"},{"color":"#141a24"}]},
      {"featureType":"road","elementType":"geometry","stylers":[{"color":"#1d2030"}]},
      {"featureType":"road","elementType":"geometry.stroke","stylers":[{"color":"#161826"}]},
      {"featureType":"road","elementType":"labels.text.fill","stylers":[{"color":"#595d6c"}]},
      {"featureType":"road.highway","elementType":"geometry","stylers":[{"color":"#262a44"}]},
      {"featureType":"road.arterial","elementType":"geometry","stylers":[{"color":"#20233a"}]},
      {"featureType":"transit","stylers":[{"visibility":"off"}]},
      {"featureType":"water","elementType":"geometry","stylers":[{"color":"#15183a"}]},
      {"featureType":"water","elementType":"labels.text.fill","stylers":[{"color":"#5d5294"}]}
    ]
    """
}
