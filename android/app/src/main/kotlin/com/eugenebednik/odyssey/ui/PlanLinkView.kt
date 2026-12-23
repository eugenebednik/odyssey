package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.PlanLink
import com.eugenebednik.odyssey.core.PlanLinkModel
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub

/** Somebody with a day of their own goes back to it, rather than being asked to make one. */
internal fun ownDayText(app: AppModel<*>): String = if (app.planner.day != null) "Back to my day" else OWN_DAY

internal const val OWN_DAY = "Plan a day of my own"

/**
 * A day somebody sent as a link. It is "Your day" to look at: the stops and their times, without
 * anything to change, and without where it started, which a link never says.
 */
@Composable
internal fun PlanLinkView(app: AppModel<*>, link: PlanLink, state: LazyListState, pressed: Look? = null) {
    val format = app.planner.timeFormat
    val rows = app.links.rows(format)
    val action = app.links.mainAction
    val next = app.links.nextIndex.takeIf { action is PlanLinkModel.MainAction.Directions }
    val mode = link.plan.mode ?: TravelMode.Walk
    LaunchedEffect(pressed) {
        val at = rows.indexOfFirst { "stop-${it.index}" == pressed?.id }
        // Under the stops there is one thing more.
        if (at >= 0) state.reveal(rows[at].index) { state.layoutInfo.totalItemsCount - 1 - rows.size + at }
    }
    PanelList(state) {
        item("heading") { Heading(link.title, Modifier.stepHeading()) }
        link.whenText(format)?.let { item("when") { Sub(it, Modifier.padding(top = 2.dp), color = Nocturne.textSecondary) } }
        item("summary") { Small("${link.summary}.", Modifier.padding(top = 3.dp, bottom = 10.dp)) }
        items(rows.size, key = { rows[it].index }) { index ->
            val row = rows[index]
            Column {
                // The first one from wherever they are, the others from the one before.
                val directions = row.directions.takeUnless { row.index == next }
                if (index > 0 || directions != null) DayLeg(mode, if (index > 0) mode.label else "Getting there", directions, to = row.stop.name)
                DayStop(ShownStop(row.number, row.stop.name, row.time.orEmpty(), row.stop.kind.orEmpty()))
            }
        }
        item("more") {
            Column(Modifier.padding(top = 12.dp)) {
                LinkButton("Start a group trip with this day", onClick = { app.planner.openSheet(if (app.trips.isSignedIn) Sheet.TripName else Sheet.SignIn) }, icon = OdyIcons.group)
                // Where the way to a stop glows, the day of one's own stands here.
                if (action is PlanLinkModel.MainAction.Directions) LinkButton(ownDayText(app), app.links::close)
            }
        }
    }
}

/** On the day itself the way to the next stop; else a day of one's own. */
fun planLinkBar(app: AppModel<*>): @Composable () -> Unit = {
    val phone = LocalPhone.current
    when (val action = app.links.mainAction) {
        is PlanLinkModel.MainAction.Directions -> BarButton(action.text, onClick = { phone.openMaps(action.url) }, detail = action.name, icon = OdyIcons.go)
        is PlanLinkModel.MainAction.PlanOwn -> BarButton(ownDayText(app), app.links::close)
    }
}
