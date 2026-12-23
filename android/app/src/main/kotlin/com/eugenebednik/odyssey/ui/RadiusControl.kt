package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eugenebednik.odyssey.core.DistanceUnit
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Radius
import com.eugenebednik.odyssey.core.RadiusScale
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.GlowButton
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.glow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/** Chip-styled entry point in the idle sheet: `◎ 2 km`. */
@Composable
fun RadiusChip(radius: Radius, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            // One spoken element: what it is, and what tapping it does.
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "Search radius ${radius.displayText}"
                onClick(label = "Change search radius") { onClick(); true }
            }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .then(if (pressed) Modifier.glow(Nocturne.accent(0.35f), 8.dp, 15.dp) else Modifier)
                .clip(CircleShape)
                .background(Nocturne.accent(0.06f))
                .border(1.dp, Nocturne.accent(0.35f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ScopeIcon.vector, contentDescription = null, tint = Nocturne.accentText, modifier = Modifier.size(10.dp))
            Spacer(Modifier.width(5.dp))
            // A number and its unit on two lines ("1.2 / mi") reads as two numbers. In a tight
            // row the place name beside it gives way instead.
            Text(radius.displayText, style = OdyType.body(12, color = Nocturne.accentText), maxLines = 1, softWrap = false)
        }
    }
}

/**
 * Glass sheet: slider + units. The slider resizes the radar live on the map behind it (the
 * radar's edge IS the search radius); on release the current query is re-run, debounced, when
 * results are showing. The value is a preference (SharedPreferences): no user data is stored.
 *
 * [onDone] closes the sheet: Compose has no environment `dismiss`, so whoever shows the sheet
 * says how it goes away.
 */
@Composable
fun RadiusSheet(model: PlannerModel, onDone: () -> Unit = {}) {
    val scope = LocalAppScope.current
    val radius = model.radius

    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 22.dp, top = 26.dp, bottom = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLabel("Search radius", color = Nocturne.accent)
                Spacer(Modifier.weight(1f))
                // Walking time only while walkable; driving time when driving; else nothing.
                radius.travelHint(model.travelMode)?.let { hint ->
                    Text(hint, style = OdyType.mono(), maxLines = 1)
                }
            }

            Row(
                Modifier.padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                    Text(
                        radiusValueText(radius),
                        style = OdyType.body(34, FontWeight.Medium).copy(letterSpacing = (-0.7).sp),
                        maxLines = 1,
                        modifier = Modifier.alignByBaseline(),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        radius.unit.wire,
                        style = OdyType.body(15, color = Nocturne.muted),
                        maxLines = 1,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
                UnitControl(model)
            }

            // The slider moves the radar live; letting go saves and re-runs the search, once.
            // TalkBack steps through the same scale the iPhone's adjustable action does.
            Box(
                Modifier
                    .padding(top = 10.dp)
                    .clearAndSetSemantics {
                        contentDescription = "Search radius"
                        stateDescription = radius.displayText
                        progressBarRangeInfo = ProgressBarRangeInfo(sliderPosition(radius).toFloat(), 0f..1f)
                        setProgress { target ->
                            val direction = if (target > sliderPosition(radius)) 1 else -1
                            model.previewRadius(radius.stepped(direction))
                            scope.launch { model.commitRadius() }
                            true
                        }
                    },
            ) {
                // The thumb sits where the snapped radius is, so it moves in the scale's steps.
                val position = sliderPosition(radius).toFloat()
                val slider = remember { SliderState(position) }
                SideEffect { slider.value = position }
                Slider(
                    state = slider,
                    onValueChange = { model.previewRadius(radiusAt(it.toDouble(), radius.unit)) },
                    onValueChangeFinished = { scope.launch { model.commitRadius() } },
                    colors = SliderDefaults.colors(
                        thumbColor = Nocturne.text,
                        activeTrackColor = Nocturne.accent,
                        inactiveTrackColor = Nocturne.hairline(0.16f),
                        activeTickColor = Color.Transparent,
                        inactiveTickColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(Modifier.padding(top = 2.dp)) {
                MonoLabel(Radius(radius.sliderRange.start, radius.unit).displayText)
                Spacer(Modifier.weight(1f))
                MonoLabel(Radius(radius.sliderRange.endInclusive, radius.unit).displayText)
            }

            GlowButton("Done", onClick = onDone, fillWidth = true, modifier = Modifier.padding(top = 14.dp))
        }
        AccentHairline(Modifier.align(Alignment.TopCenter))
    }
}

/** `2`, or `1.2`: the big number in the sheet, without its unit. */
internal fun radiusValueText(radius: Radius): String =
    if (radius.value == radius.value.roundToInt().toDouble()) {
        radius.value.roundToInt().toString()
    } else {
        String.format(Locale.ROOT, "%.1f", radius.value)
    }

// Non-linear scale from core: 0.1 steps below 5, 0.5 to 20, 1 to 50, 5 above, so it is precise
// at walking distances yet reaches 160 km / 100 mi.
private fun sliderPosition(radius: Radius): Double = RadiusScale.position(radius.value, radius.unit)

private fun radiusAt(position: Double, unit: DistanceUnit): Radius = Radius(RadiusScale.value(position, unit), unit)

/** The `scope` glyph: a ring with crosshair ticks. */
private object ScopeIcon {
    val vector: ImageVector by lazy {
        ImageVector.Builder("scope", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.4f, strokeLineCap = StrokeCap.Round) {
                moveTo(4.5f, 12f)
                arcToRelative(7.5f, 7.5f, 0f, true, true, 15f, 0f)
                arcToRelative(7.5f, 7.5f, 0f, true, true, -15f, 0f)
                moveTo(12f, 1.5f); lineTo(12f, 6f)
                moveTo(12f, 18f); lineTo(12f, 22.5f)
                moveTo(1.5f, 12f); lineTo(6f, 12f)
                moveTo(18f, 12f); lineTo(22.5f, 12f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(10.2f, 12f)
                arcToRelative(1.8f, 1.8f, 0f, true, true, 3.6f, 0f)
                arcToRelative(1.8f, 1.8f, 0f, true, true, -3.6f, 0f)
                close()
            }
        }.build()
    }
}
