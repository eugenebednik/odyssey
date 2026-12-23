package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.theme.Brand
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.SentenceLink
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub

/** "Your place stays", "Your 3 places stay": the promise that nothing picked is ever lost. */
internal fun yourPlaces(count: Int, one: String, many: String): String = if (count == 1) "Your place $one" else "Your $count places $many"

/**
 * Step 1. The first time there is one question and nothing else: no map, no location, no settings.
 * Later, with a place, the three settings stand under it.
 */
@Composable
fun SayScreen(planner: PlannerModel, state: LazyListState, onPrivacy: () -> Unit, strip: (@Composable () -> Unit)? = null) {
    val first = planner.place == null
    val picked = planner.picks.size
    PanelList(state) {
        if (strip != null) item("trip") { strip() }
        if (first) item("brand") { Brand(Modifier.padding(bottom = 14.dp)) }
        item("question") { Heading(if (picked > 0) "What else do you feel like?" else "What do you feel like doing?", Modifier.stepHeading()) }
        if (picked > 0) {
            item("stay") { Sub("${yourPlaces(picked, "stays", "stay")} in your day.", Modifier.padding(top = 5.dp)) }
        } else if (first) {
            item("why") {
                Sub("Say it in your own words. I'll show what's open nearby, you pick what you like, and I'll put it in order for your day.", Modifier.padding(top = 6.dp))
            }
        }
        item("field") { SearchField(planner.fieldWords, glow = true, onSearch = planner::say, modifier = Modifier.padding(top = 14.dp)) }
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
