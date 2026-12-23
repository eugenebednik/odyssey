package com.eugenebednik.odyssey.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.TemperatureUnit
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.UnitSystem
import com.eugenebednik.odyssey.theme.OdySegmentedControl
import com.eugenebednik.odyssey.theme.Segment
import kotlinx.coroutines.launch

/**
 * "KM · MI": the unit choice on the main screen. Distances, the radius chip, slider and radar
 * label and the weather all follow it; switching never triggers a search.
 */
@Composable
fun UnitControl(model: PlannerModel, modifier: Modifier = Modifier, solid: Boolean = false) {
    OdySegmentedControl(
        segments = UnitSystem.entries.map { Segment(it, it.label, it.accessibilityName) },
        selection = model.unitSystem,
        onSelect = model::setUnitSystem,
        modifier = modifier.group("Units"),
        solid = solid,
    )
}

/** WALK / DRIVE: re-times the venues on screen with routed minutes; the search is not re-run. */
@Composable
fun TravelModeControl(model: PlannerModel, modifier: Modifier = Modifier, showsLabels: Boolean = true) {
    val scope = LocalAppScope.current
    OdySegmentedControl(
        segments = TravelMode.entries.map {
            Segment(
                value = it,
                label = if (showsLabels) it.label else "",
                accessibilityName = if (it == TravelMode.Walk) "Walking" else "Driving",
                icon = it.icon,
            )
        },
        selection = model.travelMode,
        onSelect = { mode -> scope.launch { model.setTravelMode(mode) } },
        modifier = modifier.group("Travel mode"),
    )
}

/** "12H · 24H": display only; the API always speaks 24-hour. */
@Composable
fun TimeFormatControl(model: PlannerModel, modifier: Modifier = Modifier) {
    OdySegmentedControl(
        segments = listOf(TimeFormat.H12, TimeFormat.H24).map { Segment(it, it.label, it.accessibilityName) },
        selection = model.timeFormat,
        onSelect = model::setTimeFormat,
        modifier = modifier.group("Clock format"),
    )
}

/** "°C · °F": its own preference, independent of KM · MI. */
@Composable
fun TemperatureControl(model: PlannerModel, modifier: Modifier = Modifier) {
    OdySegmentedControl(
        segments = TemperatureUnit.entries.map { Segment(it, it.label, it.accessibilityName) },
        selection = model.temperatureUnit,
        onSelect = model::setTemperatureUnit,
        modifier = modifier.group("Temperature unit"),
    )
}

/** Names the control as a whole, the way the iPhone's `.accessibilityLabel` on the container does. */
private fun Modifier.group(name: String) = semantics {
    isTraversalGroup = true
    contentDescription = name
}

/**
 * The travel mode's glyph: a walking figure, or a car. Drawn here because the app carries no
 * icon library; 24-unit viewport, recoloured by whoever draws it.
 */
val TravelMode.icon: ImageVector
    get() = if (this == TravelMode.Walk) TravelIcons.walk else TravelIcons.car

private object TravelIcons {
    val walk: ImageVector by lazy {
        ImageVector.Builder("walk", 24.dp, 24.dp, 24f, 24f).apply {
            // Head.
            path(fill = SolidColor(Color.Black)) {
                moveTo(11f, 4f)
                arcToRelative(2.2f, 2.2f, 0f, true, false, 4.4f, 0f)
                arcToRelative(2.2f, 2.2f, 0f, true, false, -4.4f, 0f)
                close()
            }
            // Body, arms and legs, mid-stride.
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.6f, 8.2f); lineTo(10.6f, 14.4f)
                moveTo(7.6f, 12.2f); lineTo(9.4f, 9.4f); lineTo(12.6f, 8.2f); lineTo(14.6f, 11.4f); lineTo(17f, 12.4f)
                moveTo(10.6f, 14.4f); lineTo(8.2f, 21f)
                moveTo(10.6f, 14.4f); lineTo(13.6f, 17f); lineTo(14.6f, 21f)
            }
        }.build()
    }

    val car: ImageVector by lazy {
        ImageVector.Builder("car", 24.dp, 24.dp, 24f, 24f).apply {
            // Body with the windows cut out.
            path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
                moveTo(5f, 10.6f)
                lineTo(6.9f, 6.3f)
                quadTo(7.4f, 5.2f, 8.6f, 5.2f)
                lineTo(15.4f, 5.2f)
                quadTo(16.6f, 5.2f, 17.1f, 6.3f)
                lineTo(19f, 10.6f)
                quadTo(21f, 11f, 21f, 12.8f)
                lineTo(21f, 16f)
                quadTo(21f, 17f, 20f, 17f)
                lineTo(4f, 17f)
                quadTo(3f, 17f, 3f, 16f)
                lineTo(3f, 12.8f)
                quadTo(3f, 11f, 5f, 10.6f)
                close()
                moveTo(7.3f, 10.2f)
                lineTo(8.6f, 7.1f)
                lineTo(15.4f, 7.1f)
                lineTo(16.7f, 10.2f)
                close()
            }
            // Wheels.
            path(fill = SolidColor(Color.Black)) {
                moveTo(5f, 17.6f)
                arcToRelative(2.1f, 2.1f, 0f, true, false, 4.2f, 0f)
                arcToRelative(2.1f, 2.1f, 0f, true, false, -4.2f, 0f)
                close()
                moveTo(14.8f, 17.6f)
                arcToRelative(2.1f, 2.1f, 0f, true, false, 4.2f, 0f)
                arcToRelative(2.1f, 2.1f, 0f, true, false, -4.2f, 0f)
                close()
            }
        }.build()
    }
}
