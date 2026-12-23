package com.eugenebednik.odyssey.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.min

// region Glass

/**
 * `.ody-glass`: the panel tint over the map, a 1dp hairline and a deep shadow. Compose has no
 * backdrop blur, so the tint is a little denser than the iPhone's to keep text readable.
 */
fun Modifier.glass(shape: Shape, tint: Float = 0.86f): Modifier = this
    .shadow(20.dp, shape, ambientColor = Color.Black.copy(alpha = 0.6f), spotColor = Color.Black.copy(alpha = 0.6f))
    .clip(shape)
    .background(Nocturne.glassTint.copy(alpha = tint))
    .border(
        BorderStroke(1.dp, Brush.verticalGradient(listOf(Nocturne.hairline(0.16f), Nocturne.hairline(0.10f)))),
        shape,
    )

fun Modifier.glass(cornerRadius: Dp, tint: Float = 0.86f) = glass(RoundedCornerShape(cornerRadius), tint)

/** Top corners only: the bottom sheet. */
val SheetShape = RoundedCornerShape(topStart = Nocturne.Radius.sheet, topEnd = Nocturne.Radius.sheet)

/** `.ody-hair`: accent hairline that fades out at both ends. */
@Composable
fun AccentHairline(modifier: Modifier = Modifier, opacity: Float = 1f) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .alpha(opacity)
            .background(
                Brush.horizontalGradient(
                    0f to Color.Transparent, 0.3f to Nocturne.accent, 0.7f to Nocturne.accent, 1f to Color.Transparent,
                ),
            )
            .clearAndSetSemantics { },
    )
}

/** A soft accent halo behind a shape: the glow the design asks for instead of fills. */
fun Modifier.glow(color: Color, radius: Dp, cornerRadius: Dp): Modifier = drawBehind {
    val spread = radius.toPx()
    val corner = cornerRadius.toPx()
    for (step in 1..4) {
        val grow = spread * step / 4
        drawRoundRect(
            color = color.copy(alpha = color.alpha / (step * 2.5f)),
            topLeft = Offset(-grow / 2, -grow / 2),
            size = androidx.compose.ui.geometry.Size(size.width + grow, size.height + grow),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner + grow / 2),
        )
    }
}

// endregion

// region Buttons

/** "Glow button": outlined accent with a soft halo. The primary action on any screen. */
@Composable
fun GlowButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    fillWidth: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(Nocturne.Radius.button)
    Row(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .alpha(if (enabled) 1f else 0.45f)
            .glow(Nocturne.accent(if (pressed) 0.45f else 0.28f), 18.dp, Nocturne.Radius.button)
            .clip(shape)
            .background(Nocturne.accent(if (pressed) 0.28f else 0.08f))
            .border(1.dp, Nocturne.accent, shape)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = Nocturne.accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        // Two lines rather than a cut-off label at Android's largest text sizes.
        Text(text, style = OdyType.body(14, FontWeight.Medium, Nocturne.accent), maxLines = 2, textAlign = TextAlign.Center)
    }
}

/** Nocturne `.btn-secondary`: transparent with a divider-coloured outline. */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    fillWidth: Boolean = false,
    color: Color = Nocturne.text,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(Nocturne.text.copy(alpha = if (pressed) 0.14f else 0f))
            .border(1.dp, Nocturne.hairline(0.16f), shape)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = OdyType.body(14, FontWeight.Medium, color), maxLines = 1)
    }
}

/** Nocturne `.btn-ghost`: accent text, no border. Still a full-size touch target. */
@Composable
fun GhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Nocturne.accent,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = OdyType.body(12, FontWeight.Medium, color),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Nocturne.accent(if (pressed) 0.18f else 0f))
                .padding(horizontal = 6.dp, vertical = 6.dp),
        )
    }
}

/** `.ody-chip2`: accent-outlined pill. The visual stays 30dp tall; the touch target is full size. */
@Composable
fun ChipButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, solid: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = OdyType.body(12, color = Nocturne.accentText),
            maxLines = 1,
            modifier = Modifier
                .then(if (pressed) Modifier.glow(Nocturne.accent(0.35f), 8.dp, 15.dp) else Modifier)
                .clip(CircleShape)
                .background(if (solid) Nocturne.glassTint.copy(alpha = 0.85f) else Nocturne.accent(0.06f))
                .border(1.dp, Nocturne.accent(0.35f), CircleShape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * Compact Nocturne segmented control: mono labels (optionally with a glyph), an accent hairline
 * under the active side, 30dp tall visually with a full-size touch target per segment.
 */
data class Segment<T>(val value: T, val label: String, val accessibilityName: String, val icon: ImageVector? = null)

@Composable
fun <T> OdySegmentedControl(
    segments: List<Segment<T>>,
    selection: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    solid: Boolean = false,
) {
    val fill = if (solid) Nocturne.glassTint.copy(alpha = 0.85f) else Nocturne.accent(0.06f)
    val stroke = Nocturne.accent(0.35f)
    // The 30dp capsule is drawn behind the segments rather than laid out as a sibling, so the
    // control is exactly as wide as its segments and never takes a row's spare width.
    Box(
        modifier.drawBehind {
            val height = min(30.dp.toPx(), size.height)
            val top = (size.height - height) / 2
            val line = 1.dp.toPx()
            drawRoundRect(fill, topLeft = Offset(0f, top), size = Size(size.width, height), cornerRadius = CornerRadius(height / 2))
            drawRoundRect(
                stroke,
                topLeft = Offset(line / 2, top + line / 2),
                size = Size(size.width - line, height - line),
                cornerRadius = CornerRadius((height - line) / 2),
                style = Stroke(line),
            )
        },
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.selectableGroup()) {
            segments.forEach { segment ->
                val active = segment.value == selection
                val color = if (active) Nocturne.accentText else Nocturne.mutedDim
                Box(
                    Modifier
                        .defaultMinSize(minHeight = Nocturne.hitTarget)
                        .selectable(selected = active, role = Role.RadioButton, onClick = { onSelect(segment.value) })
                        .semantics { contentDescription = segment.accessibilityName }
                        .padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (segment.icon != null) {
                            Icon(segment.icon, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(segment.label.uppercase(), style = OdyType.mono(color, 10, 0.1))
                    }
                    AccentHairline(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 5.dp, end = 5.dp, bottom = 13.dp)
                            .width(24.dp),
                        opacity = if (active) 1f else 0f,
                    )
                }
            }
        }
    }
}

// endregion

// region Input

/**
 * `.ody-in`: 52dp glass field, accent caret, glow on focus. [trailing] sits inside the field,
 * on the right, for its button. The text lives in [state], which the screen owns.
 */
@Composable
fun OdyTextField(
    state: TextFieldState,
    placeholder: String,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Go,
    keyboardType: KeyboardType = KeyboardType.Text,
    /** [KeyboardCapitalization.Words] for a person's name. */
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    fill: Color = Nocturne.inputFill,
    onSubmit: () -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Nocturne.Radius.input)
    BasicTextField(
        state = state,
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = OdyType.body(15),
        cursorBrush = SolidColor(Nocturne.accent),
        keyboardOptions = KeyboardOptions(capitalization = capitalization, imeAction = imeAction, keyboardType = keyboardType, autoCorrectEnabled = false),
        onKeyboardAction = { onSubmit() },
        modifier = modifier
            .glow(Nocturne.accent(if (focused) 0.25f else 0.08f), if (focused) 20.dp else 12.dp, Nocturne.Radius.input)
            .onFocusChanged { focused = it.isFocused },
        decorator = { inner ->
            Row(
                Modifier
                    .defaultMinSize(minHeight = 52.dp)
                    .clip(shape)
                    .background(fill)
                    .border(1.dp, if (focused) Nocturne.accent else Nocturne.accent(0.28f), shape)
                    .padding(start = 18.dp, end = if (trailing != null) 4.dp else 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (state.text.isEmpty()) {
                        Text(placeholder, style = OdyType.body(15, color = Nocturne.mutedDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    inner()
                }
                trailing?.invoke()
            }
        },
    )
}

// endregion

// region Small pieces

/** The logo: a 1.5dp accent ring with a dot. No raster assets. */
@Composable
fun LogoMark(size: Dp = 22.dp) {
    Box(
        Modifier
            .size(size)
            .glow(Nocturne.accent(0.5f), 10.dp, size / 2)
            .border(1.5.dp, Nocturne.accent, CircleShape)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size * 0.46f).clip(CircleShape).background(Nocturne.accent))
    }
}

@Composable
fun StatusDot(color: Color, size: Dp = 6.dp) {
    Box(
        Modifier
            .size(size)
            .glow(color.copy(alpha = 0.7f), 6.dp, size / 2)
            .clip(CircleShape)
            .background(color)
            .clearAndSetSemantics { },
    )
}

/** Three pulsing dots (`odyDots`, 1.2s, staggered .2s). */
@Composable
fun PulsingDots(reduceMotion: Boolean = false) {
    val transition = rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.clearAndSetSemantics { }) {
        repeat(3) { index ->
            val alpha by transition.animateFloat(
                initialValue = 0.2f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(600, delayMillis = index * 200), RepeatMode.Reverse),
                label = "dot$index",
            )
            Box(
                Modifier
                    .size(5.dp)
                    .alpha(if (reduceMotion) 0.8f else alpha)
                    .clip(CircleShape)
                    .background(Nocturne.accent),
            )
        }
    }
}

/** 2dp shimmer bar under the thinking steps (`odyShimmer`, 1.4s). */
@Composable
fun ShimmerBar(modifier: Modifier = Modifier, reduceMotion: Boolean = false) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val phase by transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
        label = "phase",
    )
    Box(
        modifier
            .fillMaxWidth()
            .height(2.dp)
            .clip(CircleShape)
            .alpha(0.7f)
            .drawBehind {
                val shift = if (reduceMotion) 0f else phase * size.width
                drawRect(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, Nocturne.accent, Color.Transparent),
                        startX = shift,
                        endX = shift + size.width,
                    ),
                )
            }
            .clearAndSetSemantics { },
    )
}

/** Stat tile: mono label over an 18sp value (Weather / Daylight / Distance…). */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, caption: String? = null) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .clip(shape)
            .background(Nocturne.text.copy(alpha = 0.03f))
            .border(1.dp, Nocturne.hairline(0.08f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        MonoLabel(label)
        Text(value, style = OdyType.body(18, FontWeight.Medium), maxLines = 1)
        if (caption != null) {
            Text(caption, style = OdyType.body(11, color = Nocturne.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The `.ody-mono` micro label, uppercased. */
@Composable
fun MonoLabel(text: String, modifier: Modifier = Modifier, color: Color = Nocturne.mutedDim, size: Int = 10) {
    Text(text.uppercase(), style = OdyType.mono(color, size), modifier = modifier, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The drag handle at the top of the sheet: 36 × 4, #595d6c. */
@Composable
fun SheetHandle(modifier: Modifier = Modifier) {
    Box(
        modifier
            .width(36.dp)
            .height(4.dp)
            .clip(CircleShape)
            .background(Nocturne.mutedDeep),
    )
}

/** Small helper so screens can size text in sp from plain numbers. */
val Int.textSp get() = this.sp

// endregion
