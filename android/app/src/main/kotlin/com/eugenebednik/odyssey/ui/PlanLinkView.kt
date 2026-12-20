package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Directions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PlanLink
import com.eugenebednik.odyssey.core.PlanLinkModel
import com.eugenebednik.odyssey.core.PlanLinkStop
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.GhostButton
import com.eugenebednik.odyssey.theme.GlowButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.PulsingDots
import kotlinx.coroutines.launch

/**
 * A plan someone sent, opened from its link.
 *
 * Read-only, and about one thing: going. Each stop opens directions from wherever the phone is,
 * and the one button turns the plan into a group trip, so the people it was sent to can follow
 * it together. Nobody owns a shared plan, so nothing here can change it. The host wraps this in
 * a scrolling sheet.
 */
@Composable
fun PlanLinkView(
    links: PlanLinkModel,
    trips: TripModel,
    timeFormat: TimeFormat,
    /** Start a group trip with this plan on it (or add it to the trip already open). */
    onStartTrip: (PlanLink) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = LocalAppScope.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Shared plan",
                style = OdyType.body(17, FontWeight.Medium),
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            GhostButton("Done", onDone, Modifier.defaultMinSize(minWidth = Nocturne.hitTarget))
        }

        when (val state = links.state) {
            PlanLinkModel.State.Loading -> Row(
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 120.dp)
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PulsingDots()
                Spacer(Modifier.width(10.dp))
                Text("Opening the plan…", style = OdyType.body(14, color = Nocturne.textTertiary))
            }

            PlanLinkModel.State.Gone -> Problem(
                title = "This plan link has stopped working",
                detail = "Plan links last 30 days, so this one has expired or was copied wrong. Ask whoever sent it for a new one.",
                action = "Done",
                onAction = onDone,
            )

            PlanLinkModel.State.Offline -> Problem(
                title = "Couldn't open the plan",
                detail = "Odyssey didn't answer. Check your connection, then try again.",
                action = "Try again",
                onAction = { scope.launch { links.retry() } },
            )

            is PlanLinkModel.State.Ready -> Plan(state.link, trips, timeFormat, onStartTrip)
        }
    }
}

@Composable
private fun Problem(title: String, detail: String, action: String, onAction: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = OdyType.body(19, FontWeight.Medium))
        Text(detail, style = OdyType.body(14, color = Nocturne.textTertiary))
        GlowButton(action, onClick = onAction, fillWidth = true, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Plan(link: PlanLink, trips: TripModel, timeFormat: TimeFormat, onStartTrip: (PlanLink) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(link.title, style = OdyType.body(20, FontWeight.Medium))
            Text(link.summary, style = OdyType.body(14, color = Nocturne.textTertiary))
        }
        AccentHairline(opacity = 0.8f)

        Column {
            link.plan.stops.forEachIndexed { index, stop ->
                if (index > 0) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(Nocturne.hairline(0.07f)),
                    )
                }
                StopRow(number = index + 1, stop = stop, mode = link.plan.mode, timeFormat = timeFormat)
            }
        }

        GlowButton(
            if (trips.trip == null) "Start a group trip from this" else "Add to my trip",
            onClick = { onStartTrip(link) },
            enabled = !trips.busy,
            fillWidth = true,
        )

        TripNote(
            if (trips.isSignedIn || trips.trip != null) {
                "Everyone in the trip sees this plan and where the others are on the map."
            } else {
                "You'll sign in first. Then everyone you invite sees this plan and where the others are."
            },
        )
        TripNote("This link works until ${link.expiresText}. It shows the stops only, not where the plan was made.")
    }
}

/** One stop: tapping it opens directions to it from wherever the phone is. */
@Composable
private fun StopRow(number: Int, stop: PlanLinkStop, mode: TravelMode?, timeFormat: TimeFormat) {
    val uriHandler = LocalUriHandler.current
    val times = stop.timesText(timeFormat)
    val meta = listOf(times, stop.kind.orEmpty()).filter { it.isNotEmpty() }
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clickable(role = Role.Button, onClickLabel = "open directions") {
                // No maps app and no browser is rare, and there is nothing better to offer then.
                try {
                    uriHandler.openUri(stop.directionsUrl(mode))
                } catch (_: IllegalArgumentException) {
                }
            }
            .clearAndSetSemantics {
                contentDescription = "$number. ${stop.name}"
                if (times.isNotEmpty()) stateDescription = times
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier
                .sizeIn(minWidth = 28.dp, minHeight = 28.dp)
                .border(1.dp, Nocturne.accent(0.6f), CircleShape)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("$number", style = OdyType.mono(Nocturne.accentText, size = 12, tracking = 0.0))
        }
        Column(
            Modifier
                .weight(1f)
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stop.name, style = OdyType.body(15, FontWeight.Medium))
            if (meta.isNotEmpty()) {
                Text(
                    meta.joinToString("   "),
                    style = OdyType.body(13, color = Nocturne.muted).copy(fontFeatureSettings = "tnum"),
                )
            }
        }
        Icon(
            Icons.Outlined.Directions,
            contentDescription = null,
            tint = Nocturne.accent,
            modifier = Modifier.size(20.dp),
        )
    }
}
