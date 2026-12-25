package com.eugenebednik.odyssey.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.CalendarDay
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.SharedStopRow
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.SwitchState
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.Trip
import com.eugenebednik.odyssey.core.TripCard
import com.eugenebednik.odyssey.core.TripMember
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.core.reported
import com.eugenebednik.odyssey.map.initial
import com.eugenebednik.odyssey.theme.Divider
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.NumberBadge
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyIcon
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.OutlinedBox
import com.eugenebednik.odyssey.theme.SentenceLink
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.reducedMotion

/** Only the one who started it is in it, and there is a day to come along for: then the next thing is to send the invite, if it lets anybody in. */
internal val TripModel.isAlone: Boolean get() = members.size == 1 && trip?.youAreHost == true && !over && !asksForDay && inviteOpen

/**
 * A group trip, from the most to the least urgent: where the group is next, whether the others see
 * this person, who is in it, the rest of the day, and the ways out.
 */
@Composable
fun TripScreen(
    app: AppModel<*>,
    state: LazyListState,
    onShareLocation: () -> Unit,
    /** To their place on the map. Null = to everyone. */
    onShow: (TripMember?) -> Unit,
) {
    val trips = app.trips
    val planner = app.planner
    val trip = trips.trip ?: return
    val phone = LocalPhone.current
    // The stop that was tapped is in the card above, so that is what has to be seen.
    val card = trips.cardIndex
    LaunchedEffect(card) { state.animateScrollToItem(0) }
    val invite = { phone.send(inviteText(trip.name, trip.shareUrl)) }

    PanelList(state) {
        item("card") {
            Column {
                NextStop(trips, onLastDay = { planner.openSheet(Sheet.LastDay) })
                trips.timesThere?.let { Small(it, Modifier.padding(top = 6.dp)) }
            }
        }
        if (!trips.over) item("switch") { SharingSwitch(app, onShareLocation, Modifier.padding(top = 10.dp)) }
        // With a sheet over it, the sheet says what went wrong in it.
        val error = trips.error
        if (error != null && planner.sheet == null) {
            item("problem") {
                OutlinedBox(Modifier.padding(top = 10.dp), Nocturne.warning.copy(alpha = 0.5f)) {
                    Sub(error, color = Nocturne.warning)
                    if (trips.canRetry) LinkButton("Try again", rememberAction(trips::retry))
                }
            }
        }
        item("people") { GroupTitle(Format.plural(trips.members.size, "person", "people"), if (trips.pins.size >= 2) "Show everyone" else null, onLink = { onShow(null) }) }
        items(trips.members.size, key = { trips.members[it].id }) { index ->
            val member = trips.members[index]
            if (index > 0) Divider()
            Person(member, onShow = { onShow(member) }, onMore = { app.openPerson(member.id) }.takeUnless { trips.over || member.isYou }, inset = !trips.over && trips.members.size > 1)
        }
        if (!trips.isAlone && !trips.over) {
            if (trips.inviteOpen) item("invite") { LinkButton("Invite more people", invite, icon = OdyIcons.plus) }
            else if (trip.youAreHost) item("invite closed") {
                SentenceLink("The link lets nobody new in.", "Let people join again", rememberAction { trips.openInvite() }, color = Nocturne.textTertiary, size = 14.0)
            }
        }
        item("last day") { LastDay(trip, onChange = { planner.openSheet(Sheet.LastDay) }) }

        val stops = trips.stopRows
        if (stops.isNotEmpty()) {
            item("day") { GroupTitle(trips.plan?.date?.let { "The day, ${CalendarDay.text(it)}" } ?: "The day", null) { } }
            reported(trip.sharedPlan?.reports.orEmpty())?.let { item("day reported") { ReportedDay(it, onTakeOff = { planner.openSheet(Sheet.RemovePlan) }, onKeep = rememberAction { trips.dismissReports(null) }) } }
            items(stops.size, key = { "stop ${stops[it].index}" }) { index ->
                if (index > 0) Divider()
                TripStopRow(stops[index], rememberAction { trips.showStop(stops[index].index) })
            }
        }
        item("ways out") {
            Column(Modifier.padding(top = 18.dp)) {
                if (!trip.youAreHost && !planner.hasOwnDay && !trips.over) LinkButton(OWN_DAY, trips::leaveView)
                if (trips.canTakeOff) LinkButton("Take this day off the trip", onClick = { planner.openSheet(Sheet.RemovePlan) })
                if (trips.canReportDay) LinkButton("Report this day", onClick = { planner.openSheet(Sheet.ReportDay) })
                if (trip.youAreHost) LinkButton("End the trip for everyone", onClick = { planner.openSheet(Sheet.EndTrip) })
                else LinkButton("Leave the trip", onClick = { planner.openSheet(Sheet.LeaveTrip) })
            }
        }
    }
}

/** Somebody with a day of their own goes back to it, rather than being asked to make one. */
internal val PlannerModel.hasOwnDay: Boolean get() = day != null || picks.isNotEmpty()

/** What everybody asks first: where am I supposed to be? */
@Composable
private fun NextStop(trips: TripModel, onLastDay: () -> Unit) {
    val card = trips.card
    val isHost = trips.trip?.youAreHost == true
    val phone = LocalPhone.current
    OutlinedBox(color = Nocturne.accent(0.6f)) {
        when {
            trips.over -> {
                Heading("The trip is over.", Modifier.stepHeading(), small = true)
                Sub("Nobody is on the map any more.", Modifier.padding(top = 3.dp))
                if (isHost) SentenceLink("Going on?", "Change the last day.", onLastDay)
            }
            // Somebody who tapped a stop wants to see that one, alone or not.
            trips.isAlone && (card?.isNext != false || trips.dayDone) -> {
                Heading("Your trip is ready", Modifier.stepHeading(), small = true)
                Sub("Send the link to the people coming with you. They only type a name.", Modifier.padding(top = 3.dp))
            }
            card != null && !trips.dayDone -> StopOfTheDay(trips, card, Modifier.stepHeading())
            trips.awaitsNextDay -> {
                Heading("This day is over.", Modifier.stepHeading(), small = true)
                Sub("The next one shows here once it is added.", Modifier.padding(top = 3.dp))
            }
            trips.dayDone -> Heading("The day is done", Modifier.stepHeading(), small = true)
            else -> {
                Heading("No plan yet", Modifier.stepHeading(), small = true)
                Sub(if (isHost) "Plan a day and send it to the group." else "It shows here by itself when someone adds one.", Modifier.padding(top = 3.dp))
            }
        }
        // Looking back at a stop does not bring the day back: what is said of it stays, and so does the next thing to do.
        if (card != null && trips.dayDone && !trips.over) {
            Column(Modifier.padding(top = 12.dp)) { StopOfTheDay(trips, card) }
            OdyButton("Directions", { phone.openMaps(card.directions) }, Modifier.fillMaxWidth().padding(top = 8.dp), icon = OdyIcons.go)
        }
    }
}

/** Which one it is, when the group is there, and how far that is for this person. */
@Composable
private fun StopOfTheDay(trips: TripModel, card: TripCard, modifier: Modifier = Modifier) {
    Small(if (card.isNext) "Next stop for everyone" else "Stop ${card.number}")
    Text(card.stop.name, style = OdyType.body(18, FontWeight.Medium), modifier = modifier.semantics { heading() })
    card.time?.let { Sub(it, Modifier.padding(top = 2.dp)) }
    val other = if (trips.mode == TravelMode.Walk) TravelMode.Drive else TravelMode.Walk
    val way = card.way ?: "Working out your way.".takeIf { trips.routing }
    // By car it is no nearer on foot.
    if (way != null && card.far && other == TravelMode.Walk) Sub(way, Modifier.padding(vertical = 6.dp))
    else if (way != null) SentenceLink(way, if (other == TravelMode.Drive) "Go by car" else "Go on foot", rememberAction { trips.setMode(other) }, color = Nocturne.textTertiary, size = 14.0)
}

/** After it nobody is on the map. Everyone reads the same date, wherever they are; the host can move it, also when it has passed. */
@Composable
private fun LastDay(trip: Trip, onChange: () -> Unit) {
    val text = "Last day: ${trip.lastDay?.let(CalendarDay::text) ?: "not set"}"
    if (trip.youAreHost) SentenceLink(text, "Change", onChange, color = Nocturne.textTertiary, size = 14.0, label = "Change the last day")
    else if (trip.lastDay != null) Sub(text, Modifier.padding(vertical = 6.dp))
}

/** What the switch says in each of its states: what the others see, not what was pressed. */
internal class SwitchWords(val title: String, val line: String, val on: Boolean, val waits: Boolean = false, val warns: Boolean = false)

/** [device] is "phone" or "tablet". [until] is when an older position goes from the map of the others. */
internal fun switchWords(state: SwitchState, device: String, until: String? = null): SwitchWords = when (state) {
    SwitchState.Off -> SwitchWords("Show me on the map", "Off. The others see only your name.", on = false)
    SwitchState.Waiting -> SwitchWords("Show me on the map", "Finding you. Nobody sees you yet.", on = false, waits = true)
    SwitchState.On -> SwitchWords("You're on the map", "The others see you while Odyssey is open, until the trip is over.", on = true)
    SwitchState.Paused -> SwitchWords("You're on the map", "Paused: no signal. The others don't see you right now.", on = true, waits = true)
    SwitchState.Old -> SwitchWords("Show me on the map", "Off since Odyssey was closed. The others see your last place until ${until ?: "it is 5 minutes old"}.", on = false)
    SwitchState.Blocked -> SwitchWords("Show me on the map", "Off. Your $device is blocking your location. Allow it in Settings, then switch this on again.", on = false, warns = true)
    SwitchState.Stuck -> SwitchWords("You're still on the map", "I couldn't take you off. Trying again.", on = true, warns = true)
}

/** "You're on the map" only once the server says so, and until it says otherwise. */
@Composable
private fun SharingSwitch(app: AppModel<*>, onShareLocation: () -> Unit, modifier: Modifier) {
    val trips = app.trips
    val phone = LocalPhone.current
    val state = trips.switchState
    val now = switchWords(state, phone.word, trips.seenUntil)
    val stop = rememberAction(trips::stopSharing)
    val shape = RoundedCornerShape(Nocturne.Radius.row)
    Column(modifier.fillMaxWidth().clip(shape).border(1.dp, Nocturne.hairline(), shape)) {
        Row(
            Modifier
                // While it is still looking, a second press takes back the first.
                .toggleable(now.on, role = Role.Switch) { if (now.on || state == SwitchState.Waiting) stop() else onShareLocation() }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(now.title, style = OdyType.body(15, FontWeight.Medium))
                Small(now.line, color = if (now.warns) Nocturne.warning else Nocturne.textTertiary)
            }
            Knob(now.on, waits = now.waits || trips.switching)
        }
        if (state == SwitchState.Blocked) OdyButton("Open Settings", phone::openSettings, Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
    }
}

/** It fades in and out while nobody knows yet. Its line says so too. */
@Composable
private fun Knob(on: Boolean, waits: Boolean) {
    val alpha = if (waits && !reducedMotion()) {
        rememberInfiniteTransition(label = "waits").animateFloat(1f, 0.4f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "waits").value
    } else {
        1f
    }
    Box(
        Modifier.size(50.dp, 30.dp).alpha(alpha).clip(CircleShape).background(if (on) Nocturne.accent(0.35f) else Color.Transparent)
            .border(1.5.dp, if (on) Nocturne.accent else Nocturne.muted, CircleShape),
        contentAlignment = Alignment.CenterStart,
    ) { Box(Modifier.offset(x = if (on) 24.dp else 5.dp).size(if (on) 21.dp else 20.dp).background(if (on) Nocturne.accentText else Nocturne.muted, CircleShape)) }
}

@Composable
private fun GroupTitle(text: String, link: String?, onLink: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).defaultMinSize(minHeight = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Heading(text, Modifier.weight(1f), small = true)
        if (link != null) LinkButton(link, onLink)
    }
}

/** For the host, over the stops. What it was, and never who said so. */
@Composable
private fun ReportedDay(reports: String, onTakeOff: () -> Unit, onKeep: () -> Unit) {
    OutlinedBox(Modifier.padding(bottom = 6.dp), Nocturne.warning.copy(alpha = 0.5f)) {
        Sub("This day was reported: $reports.", color = Nocturne.warning)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            LinkButton("Take this day off the trip", onTakeOff)
            LinkButton("Keep it", onKeep)
        }
    }
}

/** One's own row has no [onMore]. With [inset] the others have it, and "Show" stands under theirs all the same. */
@Composable
private fun Person(member: TripMember, onShow: () -> Unit, onMore: (() -> Unit)?, inset: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        PersonRow(member, onShow, Modifier.weight(1f).padding(end = if (onMore == null && inset) Nocturne.hitTarget else 0.dp))
        if (onMore != null) {
            Box(
                Modifier.size(Nocturne.hitTarget).clip(CircleShape).clickable(role = Role.Button, onClick = onMore).semantics { contentDescription = "More about ${member.displayName}" },
                contentAlignment = Alignment.Center,
            ) { OdyIcon(OdyIcons.more, Nocturne.textTertiary) }
        }
    }
}

/** Somebody who is not on the map cannot be shown there, so then it is no button. */
@Composable
private fun PersonRow(member: TripMember, onShow: () -> Unit, modifier: Modifier) {
    val onMap = member.position != null
    Row(
        modifier.then(if (onMap) Modifier.clickable(role = Role.Button, onClickLabel = "show on the map", onClick = onShow) else Modifier)
            .semantics(mergeDescendants = true) { }.defaultMinSize(minHeight = 56.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.defaultMinSize(34.dp, 34.dp).clip(CircleShape).border(1.5.dp, if (onMap) Nocturne.accentTextStrong else Nocturne.line, CircleShape).clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) { Text(initial(member.displayName), style = OdyType.body(14, FontWeight.Medium, if (onMap) Nocturne.text else Nocturne.muted)) }
        Column(Modifier.weight(1f)) {
            Text(member.title, style = OdyType.body(15))
            Small(member.status)
            reported(member.reports)?.let { Small("Reported: $it", color = Nocturne.warning) }
        }
        if (onMap) Text("Show", style = OdyType.body(14, FontWeight.Medium, Nocturne.accentTextStrong))
    }
}

/** Tapping it makes it the one in the card. */
@Composable
private fun TripStopRow(row: SharedStopRow, onClick: () -> Unit) {
    val state = when (row.state) {
        SharedStopRow.State.Done -> "done"
        SharedStopRow.State.Next -> "next"
        SharedStopRow.State.Later -> null
    }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "show it above", onClick = onClick).semantics(mergeDescendants = true) { if (row.shown) stateDescription = "Shown above" }
            .defaultMinSize(minHeight = 56.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        NumberBadge(row.number.toString(), lit = row.shown)
        Column(Modifier.weight(1f)) {
            Text(row.stop.name, style = OdyType.body(15))
            listOfNotNull(row.time, state).joinToString(", ").takeIf { it.isNotEmpty() }?.let { Small(it) }
        }
    }
}

/** The one next thing in a trip. Null when the day is done, or there is none yet. */
fun tripBar(app: AppModel<*>): (@Composable () -> Unit)? {
    val trips = app.trips
    val trip = trips.trip ?: return null
    if (trips.over) return { BarButton(OWN_DAY, onClick = app::planAnotherDay) }
    if (trips.asksForDay) return { BarButton(if (trips.plan == null) "Plan a day" else "Plan the next day", onClick = app::planAnotherDay) }
    if (trips.isAlone) {
        return {
            val phone = LocalPhone.current
            BarButton("Send the invite", onClick = { phone.send(inviteText(trip.name, trip.shareUrl)) }, icon = OdyIcons.share)
        }
    }
    val card = trips.card?.takeUnless { trips.dayDone } ?: return null
    return {
        val phone = LocalPhone.current
        BarButton(
            if (card.isNext) "Directions to the group" else "Directions to stop ${card.number}", onClick = { phone.openMaps(card.directions) }, detail = card.stop.name, icon = OdyIcons.go,
        )
    }
}

/** The link alone would say nothing about what it is. */
internal fun inviteText(name: String, url: String) = "Join \"$name\" on Odyssey: $url"
