package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.LocationResult
import com.eugenebednik.odyssey.core.Locating
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.PlaceError
import com.eugenebednik.odyssey.core.PlaceSource
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.theme.BusyLine
import com.eugenebednik.odyssey.theme.Divider
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.ListRow
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyTextField
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Strip
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.Wrong

private val PlannerModel.isBlocked: Boolean get() = locationBlocked || permission == PermissionState.Denied

/** The heading of the question where to look: on its screen, and in the sheet behind the Where cell. */
internal val PlannerModel.whereTitle: String
    get() = when {
        choices != null -> "Which \"$typed\"?"
        isBlocked && place == null -> "Type a place to look around"
        else -> "Where should I look?"
    }

/**
 * Only when somebody has asked for something and no place is known yet. Once one is, the search
 * starts by itself, and Back never comes here again.
 */
@Composable
fun WhereScreen(planner: PlannerModel, state: LazyListState, onBack: () -> Unit) {
    PanelList(state) {
        item("back") { LinkButton("Back", onBack, icon = OdyIcons.back) }
        item("question") { Heading(planner.whereTitle, Modifier.stepHeading()) }
        item("line") {
            val words = planner.pendingWords.orEmpty()
            Sub(
                when {
                    planner.choices != null -> "There is more than one."
                    planner.isBlocked -> "Your ${LocalPhone.current.word} isn't sharing your location. That's fine: a place works just as well. I'll look for \"$words\" there."
                    else -> "I'll look for \"$words\" around there."
                },
                Modifier.padding(top = 6.dp, bottom = 14.dp),
            )
        }
        item("form") { WhereForm(planner) }
    }
}

/**
 * Where to look: from the phone, or typed. The same form on the screen and in the sheet. One button
 * glows: "Use my location", until something is typed or the phone cannot help.
 */
@Composable
fun WhereForm(planner: PlannerModel) {
    // What was typed for the place there is now is no answer to where to look next.
    val state = rememberTextFieldState(if (planner.placeError != null || planner.choices != null) planner.typed else "")
    val focus = rememberFocus()
    val word = LocalPhone.current.word
    var another by rememberSaveable { mutableStateOf(false) }

    val blocked = planner.isBlocked
    val noFix = planner.placeError?.kind == PlaceError.Kind.NoFix
    // The field comes first when the phone cannot tell, or has told already. Told before Odyssey was
    // closed, they can be somewhere else by now.
    val fieldOnly = blocked || noFix || (planner.place != null && planner.placeSource == PlaceSource.Device && planner.here != null)
    val fieldGlows = fieldOnly || state.text.isNotBlank()
    val asks = planner.choices == null && planner.locating == Locating.No

    // Straight to it where it is the only way on, or where something is wrong with what is in it.
    LaunchedEffect(asks, planner.placeError, another, blocked) {
        if (!asks || !(planner.placeError != null || another || (blocked && planner.place == null))) return@LaunchedEffect
        withFrameNanos { }
        val _ = runCatching { focus.requestFocus() }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val choices = planner.choices
        if (choices != null) {
            Column {
                for ((index, place) in choices.withIndex()) {
                    if (index > 0) Divider()
                    val (name, region) = nameOf(place)
                    ListRow(name, onClick = { planner.setPlace(place) }, detail = region, icon = OdyIcons.pin)
                }
            }
            LinkButton("Type another place", onClick = {
                state.clearText()
                another = true
                planner.typeAnother()
            })
        } else if (planner.locating != Locating.No) {
            Strip(
                buildAnnotatedString {
                    append("Finding you. If your $word asks, choose ")
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append("Allow") }
                    append(".")
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            LinkButton("Type a place instead", onClick = {
                another = true
                planner.stopFinding()
            })
        } else {
            if (!fieldOnly) {
                OdyButton("Use my location", planner::useDevice, Modifier.fillMaxWidth(), glow = !fieldGlows, icon = OdyIcons.target)
                Small("Your $word asks first. I use it to search. If you make a day, its start stays only on this $word.", Modifier.padding(bottom = 10.dp))
            }
            val label = if (fieldOnly) "City, area or address" else "Or type a place"
            Text(label, style = OdyType.small, modifier = Modifier.clearAndSetSemantics { })
            fun look() = planner.typePlace(state.text.toString())
            OdyTextField(
                state, placeholder = if (fieldOnly) "For example: Lisbon" else "City, area or address", label = label, modifier = Modifier.focusRequester(focus),
                imeAction = ImeAction.Go, capitalization = KeyboardCapitalization.Words, onSubmit = ::look,
                trailing = { place -> OdyButton("Look here", ::look, place, glow = fieldGlows, minHeight = 46.dp, size = 15.0) },
            )
            if (planner.placeBusy) BusyLine()
            planner.placeErrorText?.let { wrong ->
                Wrong(wrong)
                if (noFix || planner.placeError?.kind == PlaceError.Kind.Failed) LinkButton("Try again", planner::retry, enabled = planner.retryIn == 0)
            }
            if (blocked) SettingsHelp()
        }
    }
}

/** For whoever would rather share it after all. Folded: a typed place works just as well. */
@Composable
private fun SettingsHelp() {
    val phone = LocalPhone.current
    var open by rememberSaveable { mutableStateOf(false) }
    LinkButton("I'd rather share my location", onClick = { open = !open }, icon = if (open) OdyIcons.opened else OdyIcons.open)
    if (open) {
        // Two switches can be off on Android: the app's, and the one for the whole phone.
        Sub(if (phone.locationIsOff) "Open Settings and turn Location on." else "Open Settings, choose Permissions, then Location.")
        OdyButton("Open Settings", phone::openSettings, Modifier.fillMaxWidth())
    }
}

/** "Springfield, Illinois" over "United States". */
internal fun nameOf(place: LocationResult): Pair<String, String?> {
    val parts = listOf(place.label.split(" · ").joinToString(", ")) + place.detail?.split(", ").orEmpty()
    return if (parts.size > 2) parts.dropLast(1).joinToString(", ") to parts.last() else parts.joinToString(", ") to null
}
