package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.PlaceRow
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Search
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.theme.BusyLine
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyIcon
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.OutlinedBox
import com.eugenebednik.odyssey.theme.SentenceLink
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub

/** Only words and one button: then the map is not covered with an empty sheet. */
internal val PlannerModel.pickIsShort: Boolean
    get() = !searching && (current?.state == Search.State.Empty || problem?.boxed == false)

private val PlannerModel.pickTitle: String
    get() {
        val empty = current?.takeIf { it.state == Search.State.Empty }
        return when {
            searching -> if (rows.isNotEmpty()) "Looking for \"$wordsOnScreen\"" else "Looking $nearText"
            problem != null -> problem?.title.orEmpty()
            empty != null -> "Nothing for \"${empty.words}\" within a ${empty.reach.text}"
            else -> "${Format.plural(rows.size, "place")} $nearText"
        }
    }

private val PlannerModel.pickLine: String?
    get() {
        fun stay(one: String, many: String) = if (picks.isEmpty()) null else Format.yourPlaces(picks.size, one, many)
        return when {
            searching && slow -> "Still looking. This can take up to 20 seconds."
            searching && rows.isEmpty() -> "Finding places for \"$wordsOnScreen\", then checking their hours."
            searching -> listOfNotNull(stay("stays.", "stay."), "The old list stays until the new one is here.").joinToString(" ")
            problem != null -> problem?.text
            current?.state == Search.State.Empty -> listOfNotNull(
                if (reach.next != null) "It may be further away." else "Try other words above, or another place.", stay("is still in your day.", "are still in your day."),
            ).joinToString(" ")
            else -> pickNote?.text
        }
    }

/**
 * Step 2. The list never goes away before there is a new one: while something is looked for, and
 * when that fails, the old one stays below, and what is picked stays in any case.
 */
@Composable
fun PickScreen(planner: PlannerModel, state: LazyListState, strip: (@Composable () -> Unit)? = null) {
    val searching = planner.searching
    val problem = planner.problem.takeIf { !searching }
    val empty = !searching && planner.current?.state == Search.State.Empty
    val listed = !empty && planner.rows.isNotEmpty() && problem?.boxed != false
    val earlier = planner.earlierRows

    val open = planner.openVenueId
    // An open row is in view as a whole, whether it was pressed itself or its pin.
    LaunchedEffect(open) {
        if (open == null) return@LaunchedEffect
        if (earlier.any { it.venue.id == open }) planner.showEarlier(true)
        state.reveal(open) {
            // Under the rows there is one thing more: "Something else too?"
            val end = state.layoutInfo.totalItemsCount - 1
            val at = planner.rows.indexOfFirst { it.venue.id == open }
            if (at >= 0) end - planner.rows.size + at else end - planner.rows.size - earlier.size + earlier.indexOfFirst { it.venue.id == open }
        }
    }

    fun glows(row: PlaceRow) = row.open && row.canAdd && problem == null && !searching
    PanelList(state) {
        if (strip != null) item("trip") { strip() }
        item("field") { SearchField(planner.wordsOnScreen, glow = false, onSearch = planner::say) }
        item("settings") { SettingCells(planner, Modifier.padding(top = 10.dp)) }
        item("result") { Result(planner, listed, empty, Modifier.padding(top = 14.dp)) }
        if (searching && !listed) items(3, key = { "bone $it" }) { Bone() }
        if (!listed) return@PanelList

        val closed = planner.closedPicks
        if (closed != null && !searching) {
            item("closed") {
                SentenceLink(closed, "Choose another time", onClick = { planner.openSheet(Sheet.When) }, Modifier.padding(top = 10.dp), color = Nocturne.warning, size = 14.0)
            }
        }
        if (earlier.isNotEmpty() && !searching) {
            item("earlier") { PickedLine(earlierText(earlier), planner.earlierOpen, planner::showEarlier, Modifier.padding(top = 10.dp)) }
            if (planner.earlierOpen) {
                items(earlier.size, key = { earlier[it].venue.id }) { index ->
                    val row = earlier[index]
                    PlaceRowView(
                        row, onOpen = { planner.openRow(row.venue.id) }, onToggle = { planner.togglePick(row.venue) }, Modifier.padding(top = 7.dp), earlier = true, glow = glows(row),
                    )
                }
            }
        }
        val rows = planner.rows
        items(rows.size, key = { rows[it].venue.id }) { index ->
            val row = rows[index]
            PlaceRowView(
                row, onOpen = { planner.openRow(row.venue.id) }, onToggle = { planner.togglePick(row.venue) }, Modifier.padding(top = if (index == 0) 10.dp else 7.dp),
                glow = glows(row), enabled = !searching,
            )
        }
        if (!searching) {
            item("else") {
                Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Heading("Something else too?", small = true)
                    val picked = planner.picks.size
                    if (picked > 0) Small("${Format.yourPlaces(picked, "stays", "stay")} in your day.")
                    IdeaTiles(planner.ideas, onPick = { planner.say(it) }, Modifier.padding(top = 7.dp))
                }
            }
        }
    }
}

/** One heading for all that can become of a search, so that TalkBack stays on it. */
@Composable
private fun Result(planner: PlannerModel, listed: Boolean, empty: Boolean, modifier: Modifier) {
    val searching = planner.searching
    val problem = planner.problem.takeIf { !searching }
    val title = planner.pickTitle
    val line = planner.pickLine
    if (problem?.boxed == true) {
        OutlinedBox(modifier, Nocturne.warning.copy(alpha = 0.5f)) {
            Heading(title, Modifier.stepHeading(), small = true)
            if (line != null) Sub(line, Modifier.padding(top = 3.dp, bottom = 10.dp))
            val wait = planner.retryIn
            OdyButton(if (wait > 0) "Try again in $wait s" else "Try again", planner::retry, Modifier.fillMaxWidth(), glow = wait == 0, enabled = wait == 0)
        }
        return
    }
    val low = LocalFrame.current.sideways && listed && !searching
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        when {
            // Sideways every line counts: only a screen reader needs to hear how many there are.
            low -> Box(Modifier.stepHeading().semantics { contentDescription = title; heading() }.fillMaxWidth().height(1.dp))
            else -> Heading(title, Modifier.stepHeading(), small = listed)
        }
        val link = planner.pickNote?.link
        when {
            line == null -> {}
            !searching && problem == null && !empty && link != null -> SentenceLink(line, link, onClick = { planner.openSheet(Sheet.When) })
            listed -> Small(line)
            else -> Sub(line)
        }
        if (searching) BusyLine(Modifier.padding(top = 8.dp))
    }
}

/** Where a row will be. It stands still: the line above it is what moves. */
@Composable
private fun Bone() {
    Box(
        Modifier.padding(top = 8.dp).fillMaxWidth().height(70.dp).clip(RoundedCornerShape(Nocturne.Radius.row)).background(Nocturne.text.copy(alpha = 0.05f)).clearAndSetSemantics { },
    )
}

/** Picked in another search. */
private fun earlierText(rows: List<PlaceRow>) = buildAnnotatedString {
    withStyle(SpanStyle(color = Nocturne.text, fontWeight = FontWeight.Medium)) { append(rows.singleOrNull()?.venue?.name ?: "${rows.size} earlier places") }
    append(if (rows.size == 1) " is in your day" else " are in your day")
}

/** What is picked and in no list on screen: one line, with the rows behind it. */
@Composable
internal fun PickedLine(text: AnnotatedString, open: Boolean, onShow: (Boolean) -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Nocturne.accent(0.12f))
            .clickable(role = Role.Button) { onShow(!open) }
            .semantics { stateDescription = if (open) "Shown" else "Hidden" }
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        OdyIcon(OdyIcons.check, Nocturne.accentText, size = 16.dp)
        Text(text, style = OdyType.body(13.5, color = Nocturne.textSecondary), modifier = Modifier.weight(1f))
        Text(if (open) "Hide" else "Show", style = OdyType.body(13.5, FontWeight.Medium, Nocturne.accentTextStrong))
    }
}
