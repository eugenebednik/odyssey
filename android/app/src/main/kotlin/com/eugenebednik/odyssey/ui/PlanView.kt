package com.eugenebednik.odyssey.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PlanPresentation
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.SharedPlanStop
import com.eugenebednik.odyssey.core.Toast
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.GhostButton
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.PulsingDots
import com.eugenebednik.odyssey.theme.SecondaryButton
import com.eugenebednik.odyssey.theme.StatTile
import com.eugenebednik.odyssey.theme.glass
import com.eugenebednik.odyssey.theme.glow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Plan my day" in the sheet: headline, four summary tiles, a vertical timeline (mono leg
 * lines between numbered stop cards, ending with the return leg), and the export footer.
 *
 * [trips] is here so a finished plan can be handed to the group, which is most of what a plan
 * is for when there are other people on the map. [onOpenTrip]: starting or adding to a trip
 * opens it, so the invite to pass on (or what went wrong) is on screen at once rather than
 * somewhere behind "New request".
 */
@Composable
fun PlanSheetContent(
    model: PlannerModel,
    plan: PlanPresentation,
    trips: TripModel,
    onShare: () -> Unit,
    onOpenTrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    BoxWithConstraints(modifier.fillMaxSize()) {
        // In the portrait sheet the plan scrolls above a pinned footer. In the landscape sidebar the
        // whole panel already scrolls, and a scroller inside it would have no height to work with.
        val bounded = constraints.hasBoundedHeight
        Column(if (bounded) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
            Column(
                (if (bounded) Modifier.weight(1f).verticalScroll(scroll) else Modifier)
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            ) {
                // Back sits where Android puts back: top left. It used to be the third of four
                // buttons crowded into the footer.
                BackToResults(onClick = { model.backToResults() }, modifier = Modifier.sheetOutset(start = 6.dp, top = 6.dp))

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MonoLabel("Your day", color = Nocturne.accent)
                    AccentHairline(Modifier.weight(1f), opacity = 0.5f)
                    MonoLabel("${plan.stops.size} stops")
                }

                Text(
                    plan.headline,
                    style = sheetBody(15f, FontWeight.Medium, lineSpacing = 3f),
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .semantics { heading() },
                )

                AnimatedVisibility(model.isPlanStale, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        MonoLabel("● Plan is out of date", color = Nocturne.warning, modifier = Modifier.weight(1f).padding(end = 4.dp))
                        val scope = LocalAppScope.current
                        GhostButton("Re-plan", onClick = { scope.launch { model.planDay() } })
                    }
                }

                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    plan.tiles.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { tile ->
                                StatTile(tile.label, tile.value, Modifier.weight(1f), caption = tile.caption)
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }

                Column(Modifier.padding(top = 10.dp)) {
                    plan.stops.forEachIndexed { index, stop ->
                        key(stop.id) {
                            LegLine(stop.legText, plan.mode.sheetIcon)
                            SheetFadeUp(index = index) {
                                PlanStopCard(stop) { model.focusPlanStop(stop.id) }
                            }
                        }
                    }
                    LegLine(plan.returnText, Icons.Outlined.Home, isReturn = true)
                }
            }

            PlanFooter(model, trips, onShare, onOpenTrip)
        }
    }
}

/**
 * Two actions, one of them primary: send the plan, or hand it to the group. "New request" is one
 * step back, on the results, where starting over belongs.
 *
 * Sending is a link, not a file: it opens in Odyssey for anyone who has it, and on the website
 * for anyone who does not. The PDF is the website's.
 */
@Composable
private fun PlanFooter(model: PlannerModel, trips: TripModel, onShare: () -> Unit, onOpenTrip: () -> Unit) {
    val scope = LocalAppScope.current
    val reduceMotion = rememberSheetReduceMotion()

    // The stops as the trip stores them: order, names and where they are, which is all a group
    // needs. Taken from the plan itself rather than its presentation, which holds formatted
    // text and no coordinates.
    val sharedStops = model.plan?.stops?.map { SharedPlanStop(name = it.name, lat = it.location.lat, lng = it.location.lng) } ?: emptyList()
    // This very plan is the one the trip is sharing: compared by the stops, not by identity.
    val shared = trips.trip?.sharedPlan?.plan?.stops
    val isSharedWithTrip = shared != null && shared.size == sharedStops.size &&
        shared.zip(sharedStops).all { (a, b) -> a.name == b.name }
    val trip = trips.trip
    val groupButtonTitle = when {
        isSharedWithTrip -> "Shared"
        trip == null -> "Start a group trip"
        else -> "Add to trip"
    }
    val groupButtonLabel = when {
        trip == null -> "Start a group trip around this plan"
        isSharedWithTrip -> "This plan is shared with ${trip.name}"
        else -> "Add this plan to ${trip.name}"
    }
    // What the group sees it called: what was asked for and which day ("Museums · Mon 5 Oct")
    // rather than "a plan", which is what anyone deciding whether to follow it needs.
    val sharedTitle = model.planTitle

    val shareButton = @Composable { buttonModifier: Modifier ->
        // Makes the link, then hands it to the system share sheet: Messages, Gmail, Nearby
        // Share, Copy. The icon is the platform's own share glyph.
        SheetGlowButton(
            onClick = onShare,
            enabled = !model.isSharingPlan,
            description = if (model.isSharingPlan) "Making a link to the plan" else "Share a link to this day plan",
            modifier = buttonModifier,
        ) {
            if (model.isSharingPlan) {
                PulsingDots(reduceMotion)
                Text("Making link…", style = OdyType.body(14, FontWeight.Medium, Nocturne.accent), maxLines = 1)
            } else {
                Icon(Icons.Filled.Share, contentDescription = null, tint = Nocturne.accent, modifier = Modifier.size(16.dp))
                Text("Share plan", style = OdyType.body(14, FontWeight.Medium, Nocturne.accent), maxLines = 1)
            }
        }
    }
    // A plan is worth more to a group than to one person, so handing it over sits beside
    // sharing the link rather than behind it.
    //
    // Shown whenever there is a plan, not only inside a trip: most people plan the day first and
    // think about who is coming second, and a button that is simply absent until you happen to
    // have started a trip teaches nobody that this exists.
    val showsGroupButton = trip != null || trips.isSignedIn
    val groupButton = @Composable { buttonModifier: Modifier ->
        SecondaryButton(
            if (trips.busy) "Starting…" else groupButtonTitle,
            onClick = {
                scope.launch {
                    if (trips.trip != null) trips.sharePlan(sharedTitle, sharedStops)
                    else trips.createAround(sharedTitle, sharedStops)
                    onOpenTrip()
                }
            },
            enabled = !trips.busy && !isSharedWithTrip,
            fillWidth = true,
            modifier = buttonModifier.semantics { contentDescription = groupButtonLabel },
        )
    }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .sheetTopHairline()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
    ) {
        // Side by side, as on the iPhone, until the labels would be cut off: a large font or a
        // narrow phone stacks them instead.
        val stacked = LocalDensity.current.fontScale > 1.15f || maxWidth < 320.dp
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shareButton(Modifier.fillMaxWidth())
                if (showsGroupButton) groupButton(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                shareButton(Modifier.weight(1f))
                if (showsGroupButton) groupButton(Modifier.weight(1f))
            }
        }
    }
}

/** "‹ Results", in the ghost style. */
@Composable
private fun BackToResults(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Back to results" },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Nocturne.accent(if (pressed) 0.18f else 0f))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = Nocturne.accent, modifier = Modifier.size(16.dp))
            Text("Results", style = OdyType.body(12, FontWeight.Medium, Nocturne.accent))
        }
    }
}

/** Muted mono line on the timeline's spine: `↓ 12 min · 950 m`. */
@Composable
private fun LegLine(text: String, icon: ImageVector, isReturn: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp)
            .clearAndSetSemantics { contentDescription = if (isReturn) "Then back: $text" else "Then $text" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .width(1.dp)
                    .height(26.dp)
                    .background(Brush.verticalGradient(listOf(Nocturne.accent(0.5f), Nocturne.accent(0.15f)))),
            )
        }
        Spacer(Modifier.width(10.dp))
        Icon(icon, contentDescription = null, tint = Nocturne.mutedDim, modifier = Modifier.size(10.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = sheetMono(if (isReturn) Nocturne.textTertiary else Nocturne.mutedDim, tracking = 0.6f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlanStopCard(stop: PlanPresentation.Stop, onClick: () -> Unit) {
    val shape = RoundedCornerShape(Nocturne.Radius.row)
    val badgeShape = RoundedCornerShape(9.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (stop.isFocused) Nocturne.accent(0.10f) else Nocturne.text.copy(alpha = 0.03f))
            .border(1.dp, if (stop.isFocused) Nocturne.accent else Nocturne.hairline(0.08f), shape)
            .semantics(mergeDescendants = true) { selected = stop.isFocused }
            .clickable(
                remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = "Show this stop on the map",
                onClick = onClick,
            )
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clip(badgeShape)
                .background(if (stop.isFocused) Nocturne.accent else Nocturne.accent(0.10f))
                .border(1.dp, Nocturne.accent(0.55f), badgeShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(stop.indexText, style = OdyType.mono(if (stop.isFocused) Nocturne.panel else Nocturne.accentText, 11, 0.0))
        }

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row {
                Text(
                    stop.name,
                    style = sheetBody(14.5f, FontWeight.Medium),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                        .alignByBaseline(),
                )
                Text(
                    stop.timesText,
                    style = sheetMono(Nocturne.accentTextStrong, 10.5f, 0.4f),
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Text(
                "${stop.kind} · ${stop.dwellText}",
                style = OdyType.body(12, color = Nocturne.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            stop.address?.let {
                Text(it, style = OdyType.body(12, color = Nocturne.mutedDim), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            stop.knownForText?.let {
                Text(it, style = OdyType.body(12, color = Nocturne.textTertiary), modifier = Modifier.padding(top = 2.dp))
            }
            stop.tryText?.let {
                Text(it, style = OdyType.body(12, color = Nocturne.accentText))
            }
            if (stop.note.isNotEmpty()) {
                Text(stop.note, style = sheetBody(13f, color = Nocturne.textTertiary, lineSpacing = 2.5f), modifier = Modifier.padding(top = 2.dp))
            }
            stop.warning?.let {
                Text("● $it", style = OdyType.body(12, color = Nocturne.warning), modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

/** Nocturne checkbox: rounded square with an accent hairline; checked = accent fill + dark tick. */
@Composable
fun DayCheckbox(isOn: Boolean, isEnabled: Boolean, name: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier
            .size(Nocturne.hitTarget)
            .clickable(
                remember { MutableInteractionSource() },
                indication = null,
                enabled = isEnabled || isOn,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = if (isOn) "Remove $name from your day" else "Add $name to your day"
                selected = isOn
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(20.dp)
                .alpha(if (isEnabled || isOn) 1f else 0.35f)
                .then(if (isOn) Modifier.glow(Nocturne.accent(0.45f), 5.dp, 6.dp) else Modifier)
                .clip(shape)
                .background(if (isOn) Nocturne.accent else Nocturne.accent(0.05f))
                .border(1.dp, Nocturne.accent(if (isOn) 1f else 0.55f), shape),
            contentAlignment = Alignment.Center,
        ) {
            if (isOn) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = Nocturne.panel, modifier = Modifier.size(13.dp))
            }
        }
    }
}

/**
 * Quiet toast: amber for what failed (plan / share errors, a failed device retry), plain for a
 * confirmation. Dismisses itself after four seconds, or on a tap. A polite live region, so
 * TalkBack reads it without moving focus.
 */
@Composable
fun ToastView(toast: Toast, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(toast) {
        delay(4_000)
        dismiss()
    }
    Box(modifier.padding(horizontal = 24.dp)) {
        Text(
            "● ${toast.message}",
            // The warning colour is for what went wrong; "Address copied" is not that.
            style = sheetBody(12.5f, color = if (toast.isProblem) Nocturne.warning else Nocturne.text),
            modifier = Modifier
                .glass(12.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Dismiss") { dismiss() }
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}
