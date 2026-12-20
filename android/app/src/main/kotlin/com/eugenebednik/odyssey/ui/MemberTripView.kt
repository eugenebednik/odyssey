package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import kotlinx.coroutines.launch

/**
 * What the app is for somebody who joined a trip rather than made one.
 *
 * No prompt, no results, no "Plan my day": they are on a day somebody else planned, and a
 * second planner would only invite them to make a plan nobody is following. What replaces it
 * is the question they actually have: where am I supposed to be, and how do I get there from
 * where I am standing.
 *
 * [onOpenTrip] opens the trip sheet: who is here, the invite to pass on.
 */
@Composable
fun MemberTripView(model: PlannerModel, trips: TripModel, onOpenTrip: () -> Unit, modifier: Modifier = Modifier) {
    val scope = LocalAppScope.current
    // Leaving is not a thing to do by brushing a button, and not a thing to hide either: it is
    // how somebody gets their own app back. It asks first, and says what happens.
    var confirmingLeave by rememberSaveable { mutableStateOf(false) }

    val hostName = trips.members.firstOrNull { it.isHost }?.displayName ?: trips.trip?.name ?: "the host"
    val title = trips.trip?.sharedPlan?.title ?: trips.trip?.name ?: ""
    val route = trips.route
    val eta = route?.let {
        val prefix = if (it.estimated) "≈" else ""
        "$prefix${Format.walk(it.minutes)} · ${Format.distance(it.distanceMeters, model.radius.unit)}"
    }

    suspend fun head(index: Int?) {
        trips.routeToStop(index, model.location?.coordinate, model.travelMode, model.planningTime.localTimeString)
    }

    // Everything a member's route is measured from: which plan, from where, and by what means.
    val routeKey = run {
        val plan = trips.trip?.sharedPlan?.setAt ?: "none"
        val here = model.location?.let { "${it.coordinate.lat},${it.coordinate.lng}" } ?: "nowhere"
        "$plan|$here|${model.travelMode.wire}"
    }
    // Opening the trip, the host changing the plan under us, or a first GPS fix arriving: the
    // question is "where am I supposed to be?", answered without waiting for a tap. The fix
    // matters: opening an invite link before the device knows where it is, is the ordinary case,
    // and the card would otherwise sit on "Odyssey needs to know where you are" long after it
    // did. Keyed like the iPhone's `.task(id:)`, so a newer key cancels the older request
    // rather than letting a stale route land after it.
    LaunchedEffect(routeKey) { head(trips.route?.stop?.index) }

    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MonoLabel("On $hostName’s trip")

        val error = trips.error
        when {
            route != null -> {
                // The one thing a member wants: where to go now, and how long it takes them.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, Nocturne.accent(0.40f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    MonoLabel("Head for")
                    Text(route.stop.name, style = OdyType.body(16))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (eta != null) MonoLabel(eta, color = Nocturne.accentText)
                        route.stop.arrive?.let { MonoLabel("group there $it") }
                    }
                    // Changing walk/drive asks for the same route the other way round: the mode
                    // is part of routeKey, so the effect above runs again on its own.
                    TravelModeControl(model)
                }
            }
            error != null -> {
                // Members never see the group panel, which is where errors used to surface. A
                // failed route that says nothing leaves the card claiming the device does not
                // know where it is, which is a different problem entirely.
                Text(
                    error,
                    style = OdyType.body(12, color = Nocturne.warning),
                    modifier = Modifier
                        .border(1.dp, Nocturne.warning.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            trips.routing -> Text("Working out your way there…", style = OdyType.body(12, color = Nocturne.muted))
            trips.sharedStops.isEmpty() -> Text(
                "$hostName has not shared a plan yet. You will see it here, and everyone's pins on the map.",
                style = sheetBody(12.5f, color = Nocturne.textSecondary),
            )
            else -> Text(
                if (model.location == null) {
                    "Odyssey needs to know where you are before it can show you the way there."
                } else {
                    "Could not work out your way there. It will try again in a moment."
                },
                style = OdyType.body(12, color = Nocturne.muted),
            )
        }

        // Joining shared nothing; this is where a member chooses to be seen. Without it the
        // host's map shows a name with no pin and nobody on this phone can say why.
        TripShareToggle(trips)

        val stops = trips.sharedStops
        if (stops.isNotEmpty()) {
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                MonoLabel(title, modifier = Modifier.weight(1f).padding(end = 8.dp))
                MonoLabel("${stops.size} ${if (stops.size == 1) "stop" else "stops"}")
            }

            // Tappable, because "next by the clock" is a good default and a bad rule: people
            // double back, skip ahead, and arrive out of order.
            Column {
                stops.forEachIndexed { index, stop ->
                    val heading = route?.stop?.index == index
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = Nocturne.hitTarget)
                            .sheetTopHairline(0.10f)
                            .clickable(
                                remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = { scope.launch { head(index) } },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MonoLabel(Format.index(index + 1), color = if (heading) Nocturne.accent else Nocturne.mutedDim)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            stop.name,
                            style = sheetBody(12.5f, color = if (heading) Nocturne.text else Nocturne.textTertiary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        stop.arrive?.let {
                            Spacer(Modifier.width(10.dp))
                            MonoLabel(it)
                        }
                    }
                }
            }
        }

        // Who else is here and the invite to pass on live in the trip sheet.
        Box(Modifier.padding(top = 4.dp)) { TripEntryRow(trips, action = onOpenTrip) }

        Box(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = Nocturne.hitTarget)
                .alpha(if (trips.busy) 0.45f else 1f)
                .clickable(
                    remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !trips.busy,
                    role = Role.Button,
                    onClick = { confirmingLeave = true },
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text("Leave trip", style = OdyType.body(14, color = Nocturne.warning))
        }
    }

    if (confirmingLeave) {
        AlertDialog(
            onDismissRequest = { confirmingLeave = false },
            title = { Text("Leave this trip?", style = OdyType.body(17, FontWeight.Medium)) },
            text = {
                Text(
                    "Your pin and your name go. The trip carries on without you, and you can rejoin from this phone.",
                    style = sheetBody(14f, color = Nocturne.textSecondary, lineSpacing = 3f),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmingLeave = false
                    scope.launch { trips.leave() }
                }) { Text("Leave trip", style = OdyType.body(14, FontWeight.Medium, Nocturne.warning)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingLeave = false }) {
                    Text("Cancel", style = OdyType.body(14, FontWeight.Medium, Nocturne.accentText))
                }
            },
            containerColor = Nocturne.panel,
            titleContentColor = Nocturne.text,
            textContentColor = Nocturne.textSecondary,
            shape = RoundedCornerShape(Nocturne.Radius.card),
        )
    }
}
