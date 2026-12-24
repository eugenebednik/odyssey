package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.theme.Brand
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.SentenceLink
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub

/**
 * Step 1. The first time there is one question and nothing else: no map, no location, no settings.
 * Later, with a place, the three settings stand under it.
 */
@Composable
fun SayScreen(planner: PlannerModel, state: LazyListState, onPrivacy: () -> Unit, strip: (@Composable () -> Unit)? = null) {
    val first = planner.place == null
    val picked = planner.picks.size
    val open = planner.openVenueId
    // Opened from its pin: it has to be there to be seen.
    LaunchedEffect(open) {
        if (open == null) return@LaunchedEffect
        planner.showEarlier(true)
        // Above the rows: a trip that is running, the name of the app, the question, and "Hide".
        val above = 2 + (if (strip != null) 1 else 0) + if (first) 1 else 0
        state.reveal(open) { planner.pickedRows.indexOfFirst { it.venue.id == open }.takeIf { it >= 0 }?.let { above + it } }
    }
    PanelList(state) {
        if (strip != null) item("trip") { strip() }
        if (first) item("brand") { Brand(Modifier.padding(bottom = 14.dp)) }
        item("question") { Heading(if (picked > 0) "What else do you feel like?" else "What do you feel like doing?", Modifier.stepHeading()) }
        if (picked > 0) {
            item("stay") {
                PickedLine(AnnotatedString("${Format.yourPlaces(picked, "stays", "stay")} in your day."), planner.earlierOpen, planner::showEarlier, Modifier.padding(top = 10.dp))
            }
            if (planner.earlierOpen) {
                val rows = planner.pickedRows
                items(rows.size, key = { rows[it].venue.id }) { index ->
                    val row = rows[index]
                    PlaceRowView(row, onOpen = { planner.openRow(row.venue.id) }, onToggle = { planner.togglePick(row.venue) }, Modifier.padding(top = 7.dp), earlier = true)
                }
            }
        } else if (first) {
            item("why") {
                Sub("Say it in your own words. I'll show what's open nearby, you pick what you like, and I'll put it in order for your day.", Modifier.padding(top = 6.dp))
            }
        }
        item("field") { SearchField(planner.fieldWords, glow = !planner.bar.glows, onSearch = planner::say, modifier = Modifier.padding(top = 14.dp), onType = planner::typeWords) }
        item("or") { Small("Or tap one:", Modifier.padding(top = 14.dp, bottom = 8.dp)) }
        item("ideas") { IdeaTiles(PlannerModel.IDEAS, onPick = { planner.say(it) }) }
        if (first) {
            item("foot") { SentenceLink("No account needed. Your searches aren't kept.", "Privacy", onPrivacy, Modifier.padding(top = 8.dp)) }
        } else {
            item("settings") { SettingCells(planner, Modifier.padding(top = 14.dp)) }
        }
        val sky = planner.weatherLine
        if (!first && sky != null) item("weather") { if (!LocalFrame.current.sideways) Small(sky, Modifier.padding(top = 10.dp)) }
    }
}
