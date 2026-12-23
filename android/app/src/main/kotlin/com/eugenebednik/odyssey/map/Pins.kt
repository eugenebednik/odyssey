package com.eugenebednik.odyssey.map

import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eugenebednik.odyssey.theme.LogoMark
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.glass
import com.eugenebednik.odyssey.theme.glow

/** 30dp square badge pin with a hairline stem: the mobile pin spec. Shared by both maps. */
@Composable
fun PinBadge(pin: MapScene.Pin, modifier: Modifier = Modifier) {
    val fill = when {
        pin.isSelected -> Nocturne.accent
        pin.isClosed -> Nocturne.closedFill
        else -> Nocturne.pinFill
    }
    val foreground = when {
        pin.isSelected -> Nocturne.panel
        pin.isClosed -> Nocturne.muted
        else -> Nocturne.text
    }
    val accented = pin.isSelected || pin.isInDay
    val shape = RoundedCornerShape(10.dp)

    Column(modifier.alpha(if (pin.isDimmed) 0.38f else 1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(30.dp)
                .softShadow(
                    color = if (accented) Nocturne.accent(0.55f) else Color.Black.copy(alpha = 0.5f),
                    radius = if (pin.isSelected) 9.dp else 6.dp,
                    cornerRadius = 10.dp,
                    offsetY = if (accented) 0.dp else 4.dp,
                )
                // Ticked for the day: an accent ring just outside the badge.
                .drawBehind {
                    if (!pin.isInDay) return@drawBehind
                    val gap = 3.dp.toPx()
                    val line = 1.dp.toPx()
                    drawRoundRect(
                        color = Nocturne.accent(0.55f),
                        topLeft = Offset(-gap + line / 2, -gap + line / 2),
                        size = Size(size.width + gap * 2 - line, size.height + gap * 2 - line),
                        cornerRadius = CornerRadius(13.dp.toPx() - line / 2),
                        style = Stroke(line),
                    )
                }
                .background(fill, shape)
                .border(
                    width = if (pin.isInDay && !pin.isSelected) 1.5.dp else 1.dp,
                    color = if (accented) Nocturne.accent else Nocturne.mutedDeep,
                    shape = shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            // A fixed size, as on the iPhone: the badge is a fixed 30dp, so the number must not
            // grow with the font setting and spill out of it.
            val fixed = with(LocalDensity.current) { 11.dp.toSp() }
            Text(pin.indexText, style = OdyType.mono(foreground, tracking = 0.0).copy(fontSize = fixed), maxLines = 1)
        }
        Box(
            Modifier
                .size(width = 1.dp, height = 10.dp)
                .background(Brush.verticalGradient(listOf(fill, Color.Transparent))),
        )
    }
}

/**
 * Another person in a group trip: their name on a hairline stem over an accent dot, the same
 * language as the "you" pin, quieter, so a glance separates you from everyone else. The name is
 * always shown, because an anonymous dot tells the host nothing.
 *
 * The dot, not the label, sits on the coordinate: the layout is made twice the dot's height
 * from the top, so the dot's centre is the centre of the whole, and both maps simply centre it
 * on the member's position.
 */
@Composable
fun TripMemberPin(name: String, modifier: Modifier = Modifier, isHost: Boolean = false) {
    Column(
        modifier
            .centredOnBottomDot(dotRadius = 4)
            .clearAndSetSemantics { contentDescription = if (isHost) "$name, host" else name },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier
                .widthIn(max = 130.dp)
                .background(Nocturne.glassTint.copy(alpha = 0.86f), RoundedCornerShape(7.dp))
                .border(1.dp, Nocturne.accent(0.45f), RoundedCornerShape(7.dp))
                .padding(horizontal = 7.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                name,
                style = memberLabel(Nocturne.accentText),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (isHost) Text("·", style = memberLabel(Nocturne.accent, tracking = 0.0))
        }
        Box(
            Modifier
                .size(width = 1.dp, height = 10.dp)
                .background(Brush.verticalGradient(listOf(Nocturne.accent(0.8f), Nocturne.accent(0.15f)))),
        )
        Box(
            Modifier
                .size(8.dp)
                .softShadow(Nocturne.accent(0.9f), radius = 5.dp, cornerRadius = 4.dp)
                .background(Nocturne.accent, CircleShape),
        )
    }
}

/** 9.5 mono, 0.8pt tracking, not uppercased: a name keeps its own case. */
private fun memberLabel(color: Color, tracking: Double = 0.084) =
    OdyType.mono(color, size = 10, tracking = tracking).copy(fontSize = 9.5.sp)

/** Grows the layout downwards so the centre of a dot drawn at its bottom is its centre. */
private fun Modifier.centredOnBottomDot(dotRadius: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val dotCentre = placeable.height - dotRadius.dp.roundToPx()
    layout(placeable.width, dotCentre * 2) { placeable.place(0, 0) }
}

/**
 * "You are here", in the venue-pin language: a 30dp glass badge with the ring-dot glyph on a
 * short hairline stem that ends in the white dot with its accent pulse and glow. The dot, not
 * the badge, sits on the coordinate: the composable is the dot's 12dp, and the badge rides
 * above it.
 */
@Composable
fun UserPin(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(12.dp)
            .clearAndSetSemantics { contentDescription = "You are here" },
        contentAlignment = Alignment.Center,
    ) {
        UserDot()
        Column(
            Modifier
                // The stem ends on the dot.
                .graphicsLayer { translationY = -21.dp.toPx() }
                .requiredSize(width = 30.dp, height = 42.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(30.dp)
                    .glow(Nocturne.accent(0.35f), 8.dp, 10.dp)
                    .glass(RoundedCornerShape(10.dp), tint = 0.8f)
                    .border(1.dp, Nocturne.accent(0.55f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                LogoMark(size = 14.dp)
            }
            Box(
                Modifier
                    .size(width = 1.dp, height = 12.dp)
                    .background(Brush.verticalGradient(listOf(Nocturne.accent, Nocturne.text.copy(alpha = 0.9f)))),
            )
        }
    }
}

/** 12dp white dot with an accent pulse (`odyPulse`, 2.2s). */
@Composable
private fun UserDot() {
    val reduceMotion = rememberReduceMotion()
    Box(Modifier.size(12.dp), contentAlignment = Alignment.Center) {
        if (!reduceMotion) {
            val transition = rememberInfiniteTransition(label = "pulse")
            val progress by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(2200, easing = EaseOut)),
                label = "pulse",
            )
            Box(
                Modifier
                    .size(12.dp)
                    .graphicsLayer {
                        val scale = 1f + 2f * progress
                        scaleX = scale
                        scaleY = scale
                        alpha = 0.7f * (1f - progress)
                    }
                    .background(Nocturne.accent, CircleShape),
            )
        }
        Box(
            Modifier
                .size(12.dp)
                .softShadow(Nocturne.accent, radius = 9.dp, cornerRadius = 6.dp)
                .background(Nocturne.text, CircleShape)
                // The canvas-coloured ring around the dot, so it reads on any map colour.
                .drawBehind {
                    drawCircle(Nocturne.canvas, radius = size.minDimension / 2 + 1.5.dp.toPx(), style = Stroke(3.dp.toPx()))
                },
        )
    }
}

/**
 * Mono radius label riding the ring's east edge ("2 km" / "1.2 mi"). Not interactive: the
 * radius slider is how the search area is resized.
 */
@Composable
fun RadarEdgeLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = OdyType.mono(Nocturne.accentText, size = 10, tracking = 0.08),
        maxLines = 1,
        modifier = modifier
            .background(Nocturne.glassTint.copy(alpha = 0.85f), CircleShape)
            .border(1.dp, Nocturne.accent(0.45f), CircleShape)
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .clearAndSetSemantics { contentDescription = "Search radius $text" },
    )
}

