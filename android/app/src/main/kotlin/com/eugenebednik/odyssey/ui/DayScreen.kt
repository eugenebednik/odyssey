package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.Day
import com.eugenebednik.odyssey.core.DayPlanning
import com.eugenebednik.odyssey.core.DayTexts
import com.eugenebednik.odyssey.core.DayWork
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.MainAction
import com.eugenebednik.odyssey.core.MapPlace
import com.eugenebednik.odyssey.core.Message
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.theme.BusyLine
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OutlinedBox
import com.eugenebednik.odyssey.theme.SentenceLink
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Strip
import com.eugenebednik.odyssey.theme.Sub

private const val SLOW = "Still working it out. This can take up to 20 seconds."

/** Two stops that have just become neighbours. */
private const val UNKNOWN_WAY = "Checking the way"

/** "Share this day" glows at the bottom, or "Share" stands at the top. Never both. */
private val PlannerModel.canShare: Boolean
    get() = mainAction.let { it is MainAction.Directions || it is MainAction.DirectionsBack || it is MainAction.SendToGroup || it is MainAction.NewDay }

/**
 * Step 3: the day as one line from top to bottom, from leaving to being back. Every change is made at
 * once and can be undone; until the server has answered, the times it would move are dim.
 */
@Composable
fun DayScreen(planner: PlannerModel, state: LazyListState, strip: (@Composable () -> Unit)? = null) {
    val day = planner.day
    val texts = planner.dayTexts
    val open = planner.editStopId
    val room = with(LocalDensity.current) { MESSAGE_ROOM.dp.roundToPx() }
    LaunchedEffect(open) {
        if (open == null) return@LaunchedEffect
        // With room under it for the message that the first change brings. Making room only then would
        // pull the button away from under the finger that is about to press it again.
        state.reveal(open, if (planner.message == null) room else 0) {
            // Each stop has the way to it above it.
            (state.layoutInfo.totalItemsCount - TAIL - planner.stopRows.size + planner.stopRows.indexOfFirst { it.stop.id == open }).takeIf { it > 0 }
        }
    }
    PanelList(state) {
        if (strip != null) item("trip") { strip() }
        if (day == null || texts == null) waiting(planner) else day(planner, day, texts)
    }
}

/** What stands under the stops: the way back, being back, "Add another place", "Kept on this phone". */
private const val TAIL = 3
private const val MESSAGE_ROOM = 60

private fun LazyListScope.waiting(planner: PlannerModel) {
    item("heading") { Heading("Putting your ${Format.plural(planner.picks.size, "place")} in order", Modifier.stepHeading()) }
    item("line") { Sub(if (planner.slow) SLOW else "Checking the way between them, and when they're open.", Modifier.padding(top = 5.dp)) }
    item("busy") { BusyLine(Modifier.padding(vertical = 12.dp)) }
    items(planner.picks.size, key = { planner.picks[it].id }) { Sub(planner.picks[it].name, Modifier.padding(vertical = 5.dp), color = Nocturne.textSecondary) }
}

private fun LazyListScope.day(planner: PlannerModel, day: Day, texts: DayTexts) {
    val making = planner.dayWork == DayWork.Making
    val dim = planner.draft != null
    val problem = planner.problem
    item("heading") {
        // Sideways the first line is the one with the date.
        val low = LocalFrame.current.sideways
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!low) Heading("Your day", Modifier.stepHeading())
                Sub(texts.whenText, (if (low) Modifier.stepHeading() else Modifier).dimmed(dim), color = Nocturne.textSecondary)
            }
            if (planner.canShare) LinkButton("Share", onClick = { planner.openSheet(Sheet.Share) }, icon = OdyIcons.share)
        }
    }
    item("summary") { if (!LocalFrame.current.sideways) Small(texts.summary, Modifier.padding(top = 3.dp)) }
    item("settings") { SettingCells(planner, Modifier.padding(top = 10.dp), day = true) }
    val late = texts.late
    if (late != null && problem == null) {
        item("late") { SentenceLink(late, "Start from now", planner::startFromNow, Modifier.padding(top = 6.dp), color = Nocturne.textSecondary, size = 14.0) }
    }
    if (problem != null) {
        // "Try again" is at the bottom, where the next thing always is.
        item("problem") {
            OutlinedBox(Modifier.padding(top = 10.dp), Nocturne.warning.copy(alpha = 0.5f)) {
                Heading(problem.title, small = true)
                Sub(if (planner.dayChanged) "${problem.text} This is still the old day." else problem.text, Modifier.padding(top = 3.dp))
            }
        }
    }
    val old = when {
        making && planner.slow -> SLOW
        making -> "Working out the new times. This is still the old day."
        planner.dayChanged && problem == null -> "This is still the old day."
        else -> null
    }
    if (old != null) item("old") { Strip(AnnotatedString(old), Modifier.padding(top = 10.dp)) }
    if (making) item("busy") { BusyLine(Modifier.padding(top = 8.dp)) }

    // What stays while something else is worked out is dim, and cannot be pressed.
    val faded = if (making) Modifier.alpha(0.45f) else Modifier
    item("leave") {
        Column(faded.padding(top = 8.dp)) {
            DayEnd(texts.leave, first = true)
            texts.leaveNote?.let { Small(it, Modifier.fillMaxWidth().thread().padding(start = 53.dp, end = 11.dp, bottom = 5.dp)) }
        }
    }
    val rows = planner.stopRows
    val action = planner.mainAction
    val mode = day.response.mode
    items(rows.size, key = { rows[it].stop.id }) { index ->
        val row = rows[index]
        val id = row.stop.id
        Column(faded) {
            DayLeg(
                mode, row.leg?.text ?: UNKNOWN_WAY, row.directions.takeUnless { action is MainAction.Directions && action.number == row.number }, to = row.stop.name,
                enabled = !making, onGo = planner::setOff,
            )
            DayStop(
                ShownStop(row.number, row.stop.name, row.time, row.stayText, row.dim, row.done),
                edit = StopEdit(
                    row, onOpen = { planner.openStop(id) }, onStay = { planner.changeStay(id, it) }, onMove = { planner.moveStop(id, it) }, onFirst = { planner.goFirst(id) },
                    onRemove = { planner.removeStop(id) }, onTime = { planner.openSheet(Sheet.When) },
                ).takeIf { planner.canEdit },
            )
        }
    }
    item("back") {
        val start = planner.dayPlace
        val last = rows.lastOrNull()?.stop
        Column(faded) {
            if (start != null && last != null) {
                DayLeg(
                    mode, texts.backLeg?.text ?: UNKNOWN_WAY,
                    Format.directionsUrl(MapPlace(start.coordinate), mode, MapPlace(last.location, last.id)).takeUnless { action is MainAction.DirectionsBack }, to = "the start",
                    enabled = !making, onGo = planner::setOff,
                )
            }
            DayEnd(texts.back, first = false, dim = dim)
        }
    }
    // After the app was closed there is no list to go back to, so it starts with what they feel like.
    item("add") {
        LinkButton("Add another place", onClick = { planner.goTo(if (planner.canOpen.pick) Screen.Pick else Screen.Say) }, Modifier.padding(top = 8.dp), icon = OdyIcons.plus)
    }
    item("kept") { KeptLine(planner) }
}

/** Where the day is kept, for how long, and the way to be rid of it. Not there when it could not be kept. */
@Composable
fun KeptLine(planner: PlannerModel, modifier: Modifier = Modifier) {
    val until = planner.keptUntil ?: return
    SentenceLink("Kept on this ${LocalPhone.current.word} until $until.", "Clear my day", planner::clearDay, modifier)
}

/** Step 3: the one next thing, as the planner sees it. */
fun dayBar(app: AppModel<*>): (@Composable () -> Unit)? {
    val planner = app.planner
    val action = planner.mainAction ?: return null
    return {
        val phone = LocalPhone.current
        val tellGroup = rememberAction { tellGroup(app) }
        val wait = if (action is MainAction.Retry) planner.retryIn else 0
        fun go(url: String) {
            planner.setOff()
            phone.openMaps(url)
        }
        BarButton(
            if (wait > 0) "Try again in $wait s" else action.text,
            onClick = {
                when (action) {
                    is MainAction.Stop -> planner.stop()
                    is MainAction.Retry -> planner.retry()
                    is MainAction.Update -> planner.openDay()
                    is MainAction.NewDay -> planner.clearDay()
                    is MainAction.Share -> planner.openSheet(Sheet.Share)
                    is MainAction.SendToGroup -> tellGroup()
                    is MainAction.Directions -> go(action.url)
                    is MainAction.DirectionsBack -> go(action.url)
                }
            },
            glow = action !is MainAction.Stop,
            detail = (action as? MainAction.Directions)?.name,
            icon = when (action) {
                is MainAction.Directions, is MainAction.DirectionsBack -> OdyIcons.go
                is MainAction.Share -> OdyIcons.share
                is MainAction.SendToGroup -> OdyIcons.group
                else -> null
            },
            enabled = wait == 0 && !(action is MainAction.SendToGroup && app.trips.busy),
            kind = action::class,
        )
    }
}

/** The trip has a screen of its own, so when it goes wrong it has to be said here. When it works, the trip says so. */
private suspend fun tellGroup(app: AppModel<*>) {
    val planner = app.planner
    val day = planner.day ?: return
    val title = planner.dayTexts?.title ?: return
    planner.dismissMessage()
    app.trips.sharePlan(title, DayPlanning.sharedDay(day.response, day.basis.zone ?: planner.zone))
    val wrong = app.trips.error ?: return
    // Pressing the button again is trying again: it is still the one that glows.
    planner.tell(Message(wrong, seconds = 10))
    app.trips.dismissError()
}
