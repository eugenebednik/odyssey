package com.eugenebednik.odyssey.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eugenebednik.odyssey.core.PlannerLocation
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.TimeSource
import com.eugenebednik.odyssey.core.WallClock
import com.eugenebednik.odyssey.theme.ChipButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyTextField
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.glass
import com.eugenebednik.odyssey.theme.glow
import kotlinx.coroutines.launch

/**
 * Under the status bar: the centred location pill (+ the time pill beside it), the prompt field
 * with its 40dp arrow button, and the idle-state suggestion chips.
 *
 * [isTripMember]: true when this person joined somebody else's trip. The prompt and the
 * suggestion chips are the planner, and the planner is not theirs to use. The location pill
 * stays, because where they are is exactly what their own way to the group is measured from.
 *
 * [onUnitsInTopRow] reports whether the unit control found room in the pill row; if not, the
 * sheet's header row shows it as its leading control.
 */
@Composable
fun TopControls(
    model: PlannerModel,
    onChangeTime: () -> Unit,
    isTripMember: Boolean,
    onUnitsInTopRow: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = LocalAppScope.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val prompt = rememberModelTextFieldState(model.prompt) { model.prompt = it }

    // Results come up in the sheet, which the keyboard would cover.
    fun submit() {
        keyboard?.hide()
        focus.clearFocus()
        scope.launch { model.submit() }
    }

    Column(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PillRow(model, onChangeTime, onUnitsInTopRow)

        if (!isTripMember) {
            OdyTextField(
                state = prompt,
                placeholder = "What do you feel like?",
                fill = Nocturne.glassTint.copy(alpha = 0.85f),
                onSubmit = ::submit,
                modifier = Modifier.fillMaxWidth(),
                trailing = { ArrowButton(onClick = ::submit) },
            )
        }

        AnimatedVisibility(
            visible = model.isIdle && !isTripMember,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(200)),
        ) {
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    // Chips keep a full-size touch target without adding visual height.
                    .trimVertical((Nocturne.hitTarget - 30.dp) / 2),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PlannerModel.QUICK_PROMPTS.forEach { quick ->
                    ChipButton(quick.chip, solid = true, onClick = {
                        keyboard?.hide()
                        focus.clearFocus()
                        scope.launch { model.runQuick(quick.prompt) }
                    })
                }
            }
        }
    }
}

/**
 * Units sit in the pill row when the row fits the width at its natural size (short place names
 * on a typical phone); otherwise the sheet's header row carries them. The iPhone picks with
 * ViewThatFits; here the three pills are measured unconstrained first, then the row is built.
 */
@Composable
private fun PillRow(model: PlannerModel, onChangeTime: () -> Unit, onUnitsInTopRow: (Boolean) -> Unit) {
    var unitsFit by remember { mutableStateOf<Boolean?>(null) }
    val report by rememberUpdatedState(onUnitsInTopRow)
    LaunchedEffect(unitsFit) { unitsFit?.let { report(it) } }

    val location = @Composable { modifier: Modifier, natural: Boolean ->
        // Opens the change-location sheet; nothing is reset until a new place resolves.
        LocationPill(model.location, onClick = model::beginChangeLocation, modifier = modifier, natural = natural)
    }
    val time = @Composable {
        TimePill(model.planningTime, model.planningClockText, model.placeTime, model.timeSource, onChangeTime)
    }
    val units = @Composable { UnitControl(model, solid = true) }

    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val spacing = 8.dp.roundToPx()
        // Natural widths: nothing weighted, so nothing is squeezed to fit an unbounded row.
        val natural = subcompose("probe") {
            location(Modifier, true)
            time()
            units()
        }.map { it.measure(Constraints()) }
        val fits = natural.sumOf { it.width } + spacing * (natural.size - 1) <= constraints.maxWidth
        if (unitsFit != fits) unitsFit = fits

        val row = subcompose("row") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The place name gives way first; the time and the units never wrap.
                location(Modifier.weight(1f, fill = false), false)
                time()
                if (fits) units()
            }
        }.map { it.measure(constraints.copy(minWidth = 0)) }
        val width = constraints.maxWidth
        val height = row.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            row.forEach { it.placeRelative((width - it.width) / 2, 0) }
        }
    }
}

// region Pills

/**
 * The location changer, present in every post-gate state. Tapping opens the change sheet: a
 * detected location is never assumed correct.
 */
@Composable
private fun LocationPill(location: PlannerLocation?, onClick: () -> Unit, modifier: Modifier = Modifier, natural: Boolean = false) {
    val edited = location?.source?.isEdited == true
    PillButton(
        description = "Location: ${location?.pillText ?: "unknown"}${if (edited) ", edited" else ""}",
        actionLabel = "Change location",
        onClick = onClick,
        startPadding = 10.dp,
        endPadding = 12.dp,
        modifier = modifier,
    ) {
        // In the row, the name takes what is left and ends in "…"; measured alone, its full width.
        val giveWay = if (natural) Modifier else Modifier.weight(1f, fill = false)
        Box(
            Modifier
                .size(7.dp)
                .glow(Nocturne.accent(0.8f), 5.dp, 3.5.dp)
                .clip(CircleShape)
                .background(Nocturne.accent),
        )
        Spacer(Modifier.width(8.dp))
        if (location != null && location.isCoordinateOnly && !location.isNaming) {
            // No place name: labelled coordinates, in mono.
            Text(
                location.pillText,
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, letterSpacing = 0.6.sp, color = Nocturne.text),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = giveWay,
            )
        } else {
            Text(
                location?.pillText ?: "",
                style = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = if (edited) Nocturne.warning else Nocturne.text),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = giveWay,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text("✎", style = OdyType.body(11, color = if (edited) Nocturne.warning else Nocturne.textTertiary))
    }
}

/** The time setter's entry point: the same glass pill language as the location pill. */
@Composable
private fun TimePill(time: WallClock, clockText: String, placeTime: WallClock, source: TimeSource, onClick: () -> Unit) {
    // Already in the user's 12h / 24h format. "Today" is today at the place.
    val text = if (time.dateKey == placeTime.dateKey) clockText else "${shortPlanDate(time)} · $clockText"
    PillButton(
        description = "Planning time $text${if (source.isEdited) ", edited" else ""}",
        actionLabel = "Change time",
        onClick = onClick,
        startPadding = 12.dp,
        endPadding = 12.dp,
    ) {
        Text(
            text,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                letterSpacing = 0.6.sp,
                color = if (source.isEdited) Nocturne.warning else Nocturne.accent,
            ),
            maxLines = 1,
            softWrap = false,
        )
        if (source.isEdited) {
            Spacer(Modifier.width(8.dp))
            Text("✎", style = OdyType.body(11, color = Nocturne.warning))
        }
    }
}

/** A 36dp glass capsule inside a full-size touch target, spoken as one button. */
@Composable
private fun PillButton(
    description: String,
    actionLabel: String,
    onClick: () -> Unit,
    startPadding: Dp,
    endPadding: Dp,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = description
                onClick(label = actionLabel) { onClick(); true }
            }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .defaultMinSize(minHeight = 36.dp)
                .glass(CircleShape)
                .background(Nocturne.text.copy(alpha = if (pressed) 0.08f else 0f))
                .padding(start = startPadding, end = endPadding),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

// endregion

/** The 40dp glow button at the field's end, in a full-size touch target. */
@Composable
private fun ArrowButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(11.dp)
    Box(
        Modifier
            .size(Nocturne.hitTarget)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "Search"
                onClick { onClick(); true }
            }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .glow(Nocturne.accent(if (pressed) 0.45f else 0.28f), 18.dp, 11.dp)
                .clip(shape)
                .background(Nocturne.accent(if (pressed) 0.28f else 0.08f))
                .border(1.dp, Nocturne.accent, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(ArrowIcon.vector, contentDescription = null, tint = Nocturne.accent, modifier = Modifier.size(15.dp))
        }
    }
}

private object ArrowIcon {
    val vector: ImageVector by lazy {
        ImageVector.Builder("arrow", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 12f); lineTo(20f, 12f)
                moveTo(13.5f, 5.5f); lineTo(20f, 12f); lineTo(13.5f, 18.5f)
            }
        }.build()
    }
}

/** Takes [amount] off the top and the bottom of the measured height, like a negative padding. */
private fun Modifier.trimVertical(amount: Dp) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val trim = amount.roundToPx()
    val height = (placeable.height - trim * 2).coerceAtLeast(0)
    layout(placeable.width, height) { placeable.place(0, -trim) }
}
