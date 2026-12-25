package com.eugenebednik.odyssey.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// region Glass and glow

/** `.ody-glass`: the panel tint over the map, a 1dp hairline and a deep shadow. */
fun Modifier.glass(shape: Shape): Modifier = this
    .shadow(18.dp, shape, ambientColor = Color.Black.copy(alpha = 0.6f), spotColor = Color.Black.copy(alpha = 0.6f))
    .clip(shape)
    .background(Nocturne.glass)
    .border(1.dp, Brush.verticalGradient(listOf(Nocturne.hairline(0.14f), Nocturne.hairline(0.08f))), shape)

/** `.ody-hair`: accent hairline that fades out at both ends, along the top of a panel. */
@Composable
fun AccentHairline(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Brush.horizontalGradient(0f to Color.Transparent, 0.3f to Nocturne.accent, 0.7f to Nocturne.accent, 1f to Color.Transparent))
            .clearAndSetSemantics { },
    )
}

/**
 * A soft halo around a shape, and nothing inside it: the glow the design asks for instead of fills.
 * It is for the one next thing to press. Whatever else is accent has a line and no halo.
 */
fun Modifier.halo(color: Color, radius: Dp, cornerRadius: Dp): Modifier = semantics { this[Glows] = true }.drawBehind {
    val corner = cornerRadius.toPx()
    val inside = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(corner))) }
    clipPath(inside, ClipOp.Difference) {
        for (step in 1..STEPS) {
            val grow = radius.toPx() * step / STEPS
            drawRoundRect(
                color = color.copy(alpha = color.alpha / STEPS * (1.4f - step.toFloat() / STEPS)),
                topLeft = Offset(-grow, -grow),
                size = Size(size.width + grow * 2, size.height + grow * 2),
                cornerRadius = CornerRadius(corner + grow),
            )
        }
    }
}

private const val STEPS = 8

/** Set by every [halo]. Read by the tests, which allow only one on a screen. */
val Glows = SemanticsPropertyKey<Boolean>("Glows")

// endregion

// region Words

/** The heading of a screen. TalkBack goes here after each step: see `StepFocus`. */
@Composable
fun Heading(text: String, modifier: Modifier = Modifier, small: Boolean = false) {
    Text(text, style = if (small) OdyType.h2 else OdyType.h1, modifier = modifier.semantics { heading() })
}

@Composable
fun Sub(text: String, modifier: Modifier = Modifier, color: Color = Nocturne.textTertiary) {
    Text(text, style = OdyType.sub.copy(color = color), modifier = modifier)
}

@Composable
fun Small(text: String, modifier: Modifier = Modifier, color: Color = Nocturne.muted) {
    Text(text, style = OdyType.small.copy(color = color), modifier = modifier)
}

/** What is wrong with what was just typed or pressed: in amber, in words, and read out at once. */
@Composable
fun Wrong(text: String, modifier: Modifier = Modifier) {
    Text(text, style = OdyType.sub.copy(color = Nocturne.warning), modifier = modifier.semantics { liveRegion = LiveRegionMode.Assertive })
}

/**
 * A sentence with a link at its end. The link is a button of its own: what is lower than a finger needs
 * is reached from around it as well, which Compose sees to.
 */
@Composable
fun SentenceLink(
    text: String, link: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Nocturne.muted, size: Double = 13.0, enabled: Boolean = true, label: String? = null,
) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text(text, style = OdyType.body(size, color = color))
        LinkButton(link, onClick, enabled = enabled, label = label, size = size + 0.5, minHeight = 34.dp)
    }
}

/** A link among the words of a sentence. It is smaller than a finger, so a touch just beside it counts as well. */
@Composable
fun LinkedText(before: String, link: String, after: String, onClick: () -> Unit, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Unspecified) {
    val latest by rememberUpdatedState(onClick)
    Text(
        buildAnnotatedString {
            append(before)
            withLink(LinkAnnotation.Clickable(link, linkLook) { latest() }) { append(link) }
            append(after)
        },
        style = OdyType.small, textAlign = align, modifier = modifier,
    )
}

/** How a link looks that stands in a text. */
val linkLook = TextLinkStyles(SpanStyle(color = Nocturne.accentTextStrong, textDecoration = TextDecoration.Underline))

// endregion

// region Buttons

/**
 * A button of the full height. [glow] is for the one next thing on a screen. A [detail] stands
 * small under the words.
 */
@Composable
fun OdyButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    glow: Boolean = false,
    detail: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    /** No outline: the way out beside the one that glows. */
    plain: Boolean = false,
    minHeight: Dp = 50.dp,
    size: Double = 15.5,
    label: String? = null,
    /** It deletes something: amber, and never lit. */
    danger: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(Nocturne.Radius.button)
    val lit = glow && enabled
    Row(
        modifier
            .then(if (lit) Modifier.halo(Nocturne.accent(if (pressed) 0.6f else 0.42f), 14.dp, Nocturne.Radius.button) else Modifier)
            .clip(shape)
            .background(
                when {
                    lit -> Nocturne.accent(if (pressed) 0.24f else 0.12f)
                    pressed -> Nocturne.text.copy(alpha = 0.10f)
                    else -> Color.Transparent
                },
            )
            .then(if (plain) Modifier else Modifier.border(1.dp, if (lit) Nocturne.accent else if (danger) Nocturne.warning.copy(alpha = 0.5f) else Nocturne.hairline(0.16f), shape))
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                if (label != null) contentDescription = label
            }
            .defaultMinSize(minHeight = minHeight)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (danger) Nocturne.warning else if (lit || plain) Nocturne.accentText else Nocturne.text
        if (icon != null) OdyIcon(icon, color)
        Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, style = OdyType.body(size, FontWeight.Medium, color), textAlign = TextAlign.Center)
            if (detail != null) Text(detail, style = OdyType.body(12.5, color = Nocturne.textTertiary), textAlign = TextAlign.Center)
        }
    }
}

/** Words that can be pressed. No outline, but a target of the full size. */
@Composable
fun LinkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    color: Color = Nocturne.accentTextStrong,
    /** For a screen reader, where the words alone do not say what they are about. */
    label: String? = null,
    size: Double = 14.0,
    minHeight: Dp = Nocturne.hitTarget,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier
            // Its words stand in line with the text above them, so what shows the press reaches out.
            .drawBehind {
                val out = 7.dp.toPx()
                if (pressed) drawRoundRect(Nocturne.accent(0.16f), Offset(-out, 0f), Size(this.size.width + 2 * out, this.size.height), CornerRadius(10.dp.toPx()))
            }
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (label != null) contentDescription = label }
            .defaultMinSize(minHeight = minHeight)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(vertical = if (minHeight < Nocturne.hitTarget) 2.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) OdyIcon(icon, color, size = 16.dp)
        Text(text, style = OdyType.body(size, FontWeight.Medium, color), modifier = Modifier.weight(1f, fill = false))
    }
}

/** One of a few answers: the one that holds now has a tick and an accent line. With [chosen] null each of them does something, and none of them holds. */
@Composable
fun OptionButton(
    text: String, detail: String?, chosen: Boolean?, onClick: () -> Unit, modifier: Modifier = Modifier, centred: Boolean = false, icon: ImageVector? = null, enabled: Boolean = true,
) {
    val holds = chosen == true
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .clip(shape)
            .background(Nocturne.accent(if (pressed) 0.2f else if (holds) 0.12f else 0f))
            .border(1.dp, if (holds) Nocturne.accent else Nocturne.hairline(), shape)
            .then(
                if (chosen == null) Modifier.clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
                else Modifier.selectable(chosen, interaction, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onClick),
            )
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = if (centred) 4.dp else 14.dp, vertical = if (chosen == null) 8.dp else 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) OdyIcon(icon, if (holds) Nocturne.accentText else Nocturne.textTertiary)
        Column(Modifier.weight(1f), horizontalAlignment = if (centred) Alignment.CenterHorizontally else Alignment.Start) {
            Text(text, style = OdyType.body(14.5, FontWeight.Medium, if (holds) Nocturne.accentText else Nocturne.text))
            if (detail != null) Text(detail, style = OdyType.body(12.5, color = Nocturne.textTertiary))
        }
        if (holds && !centred) OdyIcon(OdyIcons.check, Nocturne.accentText, size = 16.dp)
    }
}

/** A line of a list that leads somewhere. */
@Composable
fun ListRow(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier
            .fillMaxWidth()
            .background(Nocturne.accent(if (pressed) 0.12f else 0f))
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) OdyIcon(icon, Nocturne.accentTextStrong)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text, style = OdyType.body(15))
            if (detail != null) Small(detail)
        }
        OdyIcon(OdyIcons.forward, Nocturne.muted, size = 16.dp)
    }
}

@Composable
fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Nocturne.hairline(0.09f)))
}

/** Two sides of one setting. */
@Composable
fun <T> TwoWay(options: List<Pair<T, String>>, selection: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(11.dp)
    Row(modifier.clip(shape).border(1.dp, Nocturne.hairline(), shape).selectableGroup().width(IntrinsicSize.Max).height(IntrinsicSize.Min)) {
        for ((value, name) in options) {
            val chosen = value == selection
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(if (chosen) Modifier.background(Nocturne.accent(0.16f), shape).border(1.dp, Nocturne.accent, shape) else Modifier)
                    .selectable(chosen, role = Role.RadioButton, onClick = { onSelect(value) })
                    .defaultMinSize(minWidth = 60.dp, minHeight = Nocturne.hitTarget)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(name, style = OdyType.body(13.5, FontWeight.Medium, if (chosen) Nocturne.accentText else Nocturne.textTertiary), softWrap = false)
            }
        }
    }
}

// endregion

// region Input

/**
 * A field of the design: glass, an accent caret, a brighter line while it has the focus. [trailing]
 * stands inside it on the right, or under it with large text. The text lives in [state], which the
 * screen owns.
 */
@Composable
fun OdyTextField(
    state: TextFieldState,
    placeholder: String,
    /** What a screen reader calls it: a placeholder goes away with the first letter. */
    label: String,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Search,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    autoCorrect: Boolean = false,
    maxLength: Int = 200,
    /** The old words go with the first letter of the new ones. */
    selectOnFocus: Boolean = false,
    onSubmit: () -> Unit = {},
    trailing: (@Composable (Modifier) -> Unit)? = null,
) {
    val below = trailing != null && textBreaks().large
    var focused by remember { mutableStateOf(false) }
    if (selectOnFocus) {
        LaunchedEffect(focused) {
            if (!focused || state.text.isEmpty()) return@LaunchedEffect
            // The press that gave it the focus also puts the cursor somewhere: after that.
            withFrameNanos { }
            state.edit { selectAll() }
        }
    }
    val shape = RoundedCornerShape(Nocturne.Radius.input)
    val field = @Composable { inner: Modifier ->
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation.maxLengthTrim(maxLength),
            textStyle = OdyType.body(16),
            cursorBrush = SolidColor(Nocturne.accentTextStrong),
            keyboardOptions = KeyboardOptions(capitalization = capitalization, imeAction = imeAction, autoCorrectEnabled = autoCorrect),
            onKeyboardAction = { onSubmit() },
            modifier = inner.onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
            decorator = { text ->
                Row(
                    Modifier
                        .defaultMinSize(minHeight = 54.dp)
                        .clip(shape)
                        .background(Nocturne.inputFill)
                        .border(1.dp, if (focused) Nocturne.accent else Nocturne.accent(0.4f), shape)
                        .padding(start = 16.dp, end = if (trailing != null && !below) 4.dp else 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        if (state.text.isEmpty()) Text(placeholder, style = OdyType.body(16, color = Nocturne.muted), modifier = Modifier.clearAndSetSemantics { })
                        text()
                    }
                    if (trailing != null && !below) trailing(Modifier)
                }
            },
        )
    }
    if (below) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            field(Modifier.fillMaxWidth())
            trailing(Modifier.fillMaxWidth())
        }
    } else {
        field(modifier.fillMaxWidth())
    }
}

// endregion

// region Small pieces

/** The logo: a 1.5dp accent ring with a dot. No raster assets. */
@Composable
fun LogoMark(size: Dp = 22.dp) {
    Box(
        Modifier.size(size).border(1.5.dp, Nocturne.accent, CircleShape).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size * 0.4f).clip(CircleShape).background(Nocturne.accentTextStrong))
    }
}

@Composable
fun Brand(modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        LogoMark()
        Text("Odyssey", style = OdyType.body(16, FontWeight.Medium))
    }
}

/** The number of a row or a stop, the same as on its pin. */
@Composable
fun NumberBadge(text: String, modifier: Modifier = Modifier, lit: Boolean = false, tick: Boolean = false) {
    val shape = RoundedCornerShape(9.dp)
    // As large as its number: that grows with the text.
    Box(
        modifier
            .clip(shape)
            .background(Nocturne.canvas.copy(alpha = if (lit) 1f else 0f))
            .background(if (lit) Color.Transparent else Nocturne.text.copy(alpha = 0.07f))
            .then(if (lit) Modifier.border(1.dp, Nocturne.accent, shape) else Modifier)
            .defaultMinSize(30.dp, 30.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (tick) OdyIcon(OdyIcons.check, Nocturne.accentText, size = 16.dp) else Text(text, style = OdyType.number(if (lit) Nocturne.accentText else Nocturne.text))
    }
}

/** The one line that moves while something is asked for. It stands still with "Remove animations". */
@Composable
fun BusyLine(modifier: Modifier = Modifier, still: Boolean = reducedMotion()) {
    val line = modifier.fillMaxWidth().height(2.dp).clip(CircleShape).clearAndSetSemantics { }
    val brush = listOf(Color.Transparent, Nocturne.accent, Color.Transparent)
    if (still) {
        Box(line.background(Brush.horizontalGradient(brush)))
        return
    }
    val phase by rememberInfiniteTransition(label = "busy").animateFloat(-1f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "busy")
    Box(line.drawBehind { drawRect(Brush.horizontalGradient(brush, startX = phase * size.width, endX = (phase + 1) * size.width)) })
}

/** A quiet note in the panel: what is under way, a trip that runs, a message. */
@Composable
fun Strip(text: AnnotatedString, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    val shape = RoundedCornerShape(12.dp)
    val box = modifier.fillMaxWidth().clip(shape).background(Nocturne.accent(0.12f)).defaultMinSize(minHeight = 44.dp)
    val words = @Composable { inner: Modifier -> Text(text, style = OdyType.body(13.5, color = Nocturne.textSecondary), modifier = inner) }
    if (textBreaks().large && trailing != null) {
        Column(box.padding(start = 12.dp, end = 12.dp, top = 9.dp)) {
            words(Modifier)
            trailing()
        }
    } else {
        Row(box.padding(start = 12.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            words(Modifier.weight(1f).padding(vertical = 9.dp))
            trailing?.invoke()
        }
    }
}

/** A thin outline around things that belong together. Amber when something went wrong in it. */
@Composable
fun OutlinedBox(modifier: Modifier = Modifier, color: Color = Nocturne.hairline(), content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(Nocturne.Radius.row)
    Column(modifier.fillMaxWidth().clip(shape).border(1.dp, color, shape).padding(12.dp), content = content)
}

// endregion
