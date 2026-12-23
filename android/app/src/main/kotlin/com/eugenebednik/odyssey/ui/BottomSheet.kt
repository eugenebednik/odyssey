package com.eugenebednik.odyssey.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.PlannerPhase
import com.eugenebednik.odyssey.core.PlannerStep
import com.eugenebednik.odyssey.core.SheetDetent
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.core.VenuePresentation
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.GhostButton
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.SheetHandle
import com.eugenebednik.odyssey.theme.SheetShape
import com.eugenebednik.odyssey.theme.ShimmerBar
import com.eugenebednik.odyssey.theme.glass
import com.eugenebednik.odyssey.theme.glow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Whatever the sheet is showing for the current phase.
 *
 * Shared by the portrait sheet and the landscape sidebar: two layouts, one body, so a change
 * to the planner never lands in one orientation and not the other.
 */
@Composable
fun SheetContent(
    model: PlannerModel,
    showsUnits: Boolean,
    onChangeRadius: () -> Unit,
    legal: LegalModel,
    trips: TripModel,
    onOpenTrip: () -> Unit,
    onOpenLegal: (LegalPanelSection) -> Unit,
    onSharePlan: () -> Unit,
) {
    // On somebody else's trip the planner is not yours to use: no prompt, no results, no
    // "Plan my day". What replaces it is where to go and how long it takes *you*.
    if (trips.isMember && model.phase != PlannerPhase.NeedsLocation && model.phase != PlannerPhase.Locating) {
        MemberTripView(model, trips, onOpenTrip)
        return
    }
    when (model.phase) {
        PlannerPhase.Idle -> IdleSheetContent(model, showsUnits, onChangeRadius, legal, trips, onOpenTrip, onOpenLegal)
        PlannerPhase.Thinking, PlannerPhase.Planning -> ThinkingSheetContent(model.steps)
        PlannerPhase.Results -> ResultsSheetContent(model, showsUnits)
        PlannerPhase.Plan -> model.planPresentation?.let { plan ->
            PlanSheetContent(model, plan, trips, onShare = onSharePlan, onOpenTrip = onOpenTrip)
        }
        PlannerPhase.NeedsLocation, PlannerPhase.Locating -> Unit
    }
}

/**
 * The mobile glass sheet. Heights come from the model (idle · thinking · results · +selected ·
 * full) and animate on the design's `.35s cubic-bezier(.2,.8,.2,1)`.
 *
 * [maxHeight] is the tallest the sheet may get on this device (space below the top controls);
 * [bottomInset] is the navigation bar's height, which the sheet runs under. [showsUnits] is true
 * when the unit control did not fit in the top pill row.
 */
@Composable
fun BottomSheet(
    model: PlannerModel,
    maxHeight: Dp,
    bottomInset: Dp,
    showsUnits: Boolean,
    onChangeRadius: () -> Unit,
    legal: LegalModel,
    trips: TripModel,
    onOpenTrip: () -> Unit,
    onOpenLegal: (LegalPanelSection) -> Unit,
    onSharePlan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberSheetReduceMotion()
    val density = LocalDensity.current
    // How far the finger has pulled the handle, in px; eases back to 0 on release.
    var drag by remember { mutableFloatStateOf(0f) }

    val target by animateDpAsState(
        targetValue = minOf(model.sheetHeight.toFloat().dp, maxHeight),
        animationSpec = if (reduceMotion) tween(200, easing = EaseOut) else tween(Nocturne.Motion.SHEET_MILLIS, easing = Nocturne.Motion.sheet),
        label = "sheet height",
    )
    // Follow the finger a little, with resistance; the detent decides on release.
    val dragDp = with(density) { drag.toDp() }
    val height = (target - dragDp * 0.6f).coerceIn(120.dp, maxOf(120.dp, maxHeight))
    val threshold = with(density) { 40.dp.toPx() }

    Box(
        modifier
            .fillMaxWidth()
            .height(height + bottomInset)
            .glass(SheetShape),
    ) {
        // The handle sits under the content: its 48dp touch area overlaps the first row of the
        // content instead of pushing it down, and anything tappable there still wins.
        Box(
            Modifier
                .fillMaxWidth()
                .height(Nocturne.hitTarget)
                .clearAndSetSemantics {
                    contentDescription = "Sheet"
                    stateDescription = if (model.sheet == SheetDetent.Full) "Expanded" else "Collapsed"
                    role = Role.Button
                    onClick(label = if (model.canResizeSheet) "Expand or collapse the sheet" else null) {
                        model.toggleSheet()
                        true
                    }
                }
                .clickable(remember { MutableInteractionSource() }, indication = null) { model.toggleSheet() }
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { delta -> if (model.canResizeSheet) drag += delta },
                    onDragStopped = {
                        val pulled = drag
                        if (pulled < -threshold) model.setSheet(SheetDetent.Full)
                        if (pulled > threshold) model.setSheet(SheetDetent.Half)
                        if (reduceMotion) {
                            drag = 0f
                        } else {
                            animate(pulled, 0f, animationSpec = tween(Nocturne.Motion.SHEET_MILLIS, easing = Nocturne.Motion.sheet)) { value, _ ->
                                drag = value
                            }
                        }
                    },
                ),
            contentAlignment = Alignment.TopCenter,
        ) {
            SheetHandle(Modifier.padding(top = 12.dp))
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(top = 22.dp, bottom = bottomInset),
        ) {
            // Idle and on somebody else's trip, what is under the handle can be taller than the
            // sheet (larger text, a long list of stops), so it scrolls instead of being cut off.
            // Results and plans bring their own scrolling.
            if (model.phase == PlannerPhase.Idle || trips.isMember) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    SheetContent(model, showsUnits, onChangeRadius, legal, trips, onOpenTrip, onOpenLegal, onSharePlan)
                }
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                    SheetContent(model, showsUnits, onChangeRadius, legal, trips, onOpenTrip, onOpenLegal, onSharePlan)
                }
            }
        }

        AccentHairline(Modifier.align(Alignment.TopCenter))
    }
}

// region Idle (State C)

@Composable
private fun IdleSheetContent(
    model: PlannerModel,
    showsUnits: Boolean,
    onChangeRadius: () -> Unit,
    legal: LegalModel,
    trips: TripModel,
    onOpenTrip: () -> Unit,
    onOpenLegal: (LegalPanelSection) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale
            // The iPhone's single row is built for a 390pt screen. A 360dp phone, or a larger
            // font, leaves the place name a few letters wide and pushes "Change" off the edge,
            // so there the travel mode and the radius move to a second row.
            val compact = maxWidth < 340.dp || fontScale > 1.2f
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showsUnits) UnitControl(model) else MonoLabel("Located", color = Nocturne.accent)
                    // The town / city — never the raw coordinates the pill may be showing.
                    Text(
                        model.location?.placeName ?: "",
                        style = OdyType.body(13, FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                    )
                    if (!compact) {
                        TravelModeControl(model, showsLabels = false)
                        RadiusChip(model.radius, onClick = onChangeRadius)
                    }
                    GhostButton("Change", onClick = { model.beginChangeLocation() })
                }
                if (compact) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TravelModeControl(model, showsLabels = false)
                        RadiusChip(model.radius, onClick = onChangeRadius)
                    }
                }
            }
        }

        // Weather chip with its own °C · °F — independent of KM · MI.
        model.weatherChipText?.let { weather ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .sheetOutset(top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        weather,
                        style = sheetMono(Nocturne.textTertiary, 10.5f, 0.6f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    model.sunsetText?.let { sunset ->
                        Text("Sunset $sunset", style = sheetMono(size = 10.5f, tracking = 0.6f), maxLines = 1)
                    }
                }
                Spacer(Modifier.size(4.dp))
                TemperatureControl(model)
            }
        }

        val error = model.searchError
        if (error != null) {
            Text(error, style = sheetBody(13f, color = Nocturne.warning, lineSpacing = 3f))
        } else {
            Text(
                "Tell me what you feel like doing, and I’ll show what’s open around you today. Wrong place? Tap Change.",
                style = sheetBody(13f, color = Nocturne.muted, lineSpacing = 3f),
            )
        }

        // The whole trip lives in its own sheet; here is the one row that opens it.
        if (isTripEntryWorthShowing(trips)) {
            Box(Modifier.padding(top = 8.dp)) { TripEntryRow(trips, action = onOpenTrip) }
        }

        LegalFooter(copyright = legal.copyright, onOpen = onOpenLegal)
    }
}

// endregion

// region Thinking (State D)

@Composable
private fun ThinkingSheetContent(steps: List<PlannerStep>) {
    val reduceMotion = rememberSheetReduceMotion()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 16.dp)
            .clearAndSetSemantics { contentDescription = "Planning. " + steps.joinToString(". ") { it.text } },
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        steps.forEach { step ->
            key(step.id) {
                SheetFadeUp(index = step.id) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val color = if (step.isActive) Nocturne.accent else Nocturne.mutedDeep
                        Box(
                            Modifier
                                .size(14.dp)
                                .then(if (step.isActive) Modifier.glow(Nocturne.accent(0.6f), 4.dp, 7.dp) else Modifier)
                                .border(1.dp, color, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(4.dp).clip(CircleShape).background(color))
                        }
                        Spacer(Modifier.size(10.dp))
                        Text(step.text, style = sheetBody(12.5f, color = Nocturne.textTertiary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        ShimmerBar(Modifier.padding(top = 2.dp), reduceMotion = reduceMotion)
    }
}

// endregion

// region Results (State E)

@Composable
private fun ResultsSheetContent(model: PlannerModel, showsUnits: Boolean) {
    val scope = LocalAppScope.current
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // In the portrait sheet the height is the sheet's, and the list scrolls inside it. In the
        // landscape sidebar the whole panel scrolls, so the list is laid out in full instead: a
        // scroller inside a scroller has no height to work with.
        val bounded = constraints.hasBoundedHeight
        val available = if (bounded) maxHeight else windowHeight
        Column(if (bounded) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .sheetOutset(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showsUnits) UnitControl(model)
                TravelModeControl(model, showsLabels = !showsUnits)
                // The search's name and the place give way (truncate) before any control does.
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (model.result?.intent?.label ?: "").uppercase(),
                        style = sheetMono(Nocturne.accent),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val place = model.location?.placeName ?: ""
                    Box(
                        Modifier
                            .weight(1f, fill = false)
                            .defaultMinSize(minHeight = Nocturne.hitTarget)
                            .clearAndSetSemantics {
                                contentDescription = "Change location, currently $place"
                                role = Role.Button
                                onClick { model.beginChangeLocation(); true }
                            }
                            .clickable(
                                remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = { model.beginChangeLocation() },
                            ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text("$place ✎".uppercase(), style = sheetMono(Nocturne.textTertiary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                GhostButton("New request", onClick = { model.newRequest() })
            }

            model.selectedVenue?.let { selected ->
                key(selected.id) {
                    SheetFadeUp {
                        VenueDetailCard(
                            model,
                            selected,
                            model.nowMarker,
                            // Leaves the list below at least half of what is left: the card scrolls
                            // inside itself rather than pushing the other places off the sheet.
                            modifier = Modifier
                                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                                .heightIn(max = available * 0.55f),
                        )
                    }
                }
            }

            val summary = model.result?.summary
            val showsSummary = (model.sheet == SheetDetent.Full || model.venues.isEmpty()) && !summary.isNullOrEmpty()
            val summaryText = @Composable {
                Text(
                    summary.orEmpty(),
                    style = sheetBody(13.5f, color = Nocturne.textSecondary, lineSpacing = 3.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                )
            }
            val venueRow = @Composable { index: Int, item: VenuePresentation ->
                SheetFadeUp(index = index) {
                    VenueRow(
                        item = item,
                        canTick = !model.dayLimitReached,
                        onTick = { model.toggleDaySelection(item.id) },
                        onClick = { model.toggleSelection(item.id) },
                    )
                }
            }
            if (bounded) {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showsSummary) item(key = "summary") { summaryText() }
                    itemsIndexed(model.venues, key = { _, item -> item.id }) { index, item -> venueRow(index, item) }
                }
            } else {
                Column(
                    Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showsSummary) summaryText()
                    model.venues.forEachIndexed { index, item -> key(item.id) { venueRow(index, item) } }
                }
            }

            if (model.venues.isNotEmpty()) {
                // "Plan my day": disabled with 0–1 ticked, enabled with the count from 2.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .sheetTopHairline()
                        .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SheetGlowButton(
                        onClick = { scope.launch { model.planDay() } },
                        enabled = model.canPlanDay,
                        onClickLabel = "Build a round trip through the ticked places",
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(model.planButtonTitle, style = OdyType.body(14, FontWeight.Medium, Nocturne.accent), maxLines = 1)
                    }
                    val hint = model.dayLimitHint
                    when {
                        hint != null -> Text(hint.uppercase(), style = sheetMono(Nocturne.warning), maxLines = 1)
                        model.daySelection.size < PlannerModel.MIN_DAY_STOPS ->
                            Text("Tick 2+ places".uppercase(), style = sheetMono(), maxLines = 1)
                    }
                }
            }
        }
    }
}

// endregion

// region Shared by the sheet's pieces (VenueViews, PlanView, MemberTripView)

/**
 * Body text at the design's fractional sizes (12.5, 13.5…). [lineSpacing] is SwiftUI's
 * `lineSpacing`: extra points between lines, on top of the font's own line height.
 */
internal fun sheetBody(
    size: Float,
    weight: FontWeight = FontWeight.Normal,
    color: Color = Nocturne.text,
    lineSpacing: Float = 0f,
    tracking: Float? = null,
): TextStyle {
    val base = OdyType.body(size.roundToInt(), weight, color)
    return base.copy(
        fontSize = size.sp,
        lineHeight = if (lineSpacing > 0f) (size * 1.2f + lineSpacing).sp else TextUnit.Unspecified,
        letterSpacing = tracking?.sp ?: base.letterSpacing,
    )
}

/**
 * `.odyMono`: monospaced micro text. [tracking] is in points, as in the Swift (1.2 at 10 is the
 * design's .12em). Uppercasing is the caller's, because some mono lines keep their case.
 */
internal fun sheetMono(color: Color = Nocturne.mutedDim, size: Float = 10f, tracking: Float = 1.2f) = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = size.sp,
    letterSpacing = tracking.sp,
    color = color,
)

/** The phone's "Remove animations" setting (animator duration scale 0). */
@Composable
internal fun rememberSheetReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/** `odyUp`: fade up 6dp over .35s, optionally staggered (70ms per row). */
@Composable
internal fun SheetFadeUp(index: Int = 0, content: @Composable () -> Unit) {
    val reduceMotion = rememberSheetReduceMotion()
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        shown.animateTo(
            1f,
            if (reduceMotion) tween(200, easing = EaseOut)
            else tween(Nocturne.Motion.FADE_UP_MILLIS, delayMillis = index * Nocturne.Motion.STAGGER_MILLIS, easing = EaseOut),
        )
    }
    Box(
        Modifier.graphicsLayer {
            alpha = shown.value
            translationY = if (reduceMotion) 0f else (1f - shown.value) * 6.dp.toPx()
        },
    ) { content() }
}

/**
 * SwiftUI's negative padding: the content keeps its full size (a 48dp touch target, say) while
 * taking up less room in the layout, so it overlaps its neighbours instead of pushing them.
 */
internal fun Modifier.sheetOutset(start: Dp = 0.dp, top: Dp = 0.dp, end: Dp = 0.dp, bottom: Dp = 0.dp): Modifier =
    layout { measurable, constraints ->
        val s = start.roundToPx()
        val t = top.roundToPx()
        val e = end.roundToPx()
        val b = bottom.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = s + e, vertical = t + b))
        val width = (placeable.width - s - e).coerceAtLeast(0)
        val height = (placeable.height - t - b).coerceAtLeast(0)
        layout(width, height) { placeable.place(-s, -t) }
    }

/** The 1dp divider along the top of a footer (`Theme.hairline(0.08)` overlay). */
internal fun Modifier.sheetTopHairline(opacity: Float = 0.08f): Modifier = drawBehind {
    drawRect(Nocturne.hairline(opacity), size = Size(size.width, 1.dp.toPx()))
}

/** The mode's glyph: a walker or a car. */
internal val TravelMode.sheetIcon: ImageVector
    get() = if (this == TravelMode.Walk) Icons.AutoMirrored.Filled.DirectionsWalk else Icons.Filled.DirectionsCar

/**
 * [com.eugenebednik.odyssey.theme.GlowButton] with a content slot and an accessibility action
 * label, for the buttons whose content changes (dots while working) or that need to say what
 * they do when disabled.
 */
@Composable
internal fun SheetGlowButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    description: String? = null,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(Nocturne.Radius.button)
    Row(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .glow(Nocturne.accent(if (pressed) 0.45f else 0.28f), 18.dp, Nocturne.Radius.button)
            .clip(shape)
            .background(Nocturne.accent(if (pressed) 0.28f else 0.08f))
            .border(1.dp, Nocturne.accent, shape)
            .clickable(interaction, indication = null, enabled = enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

// endregion
