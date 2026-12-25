package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.theme.Brand
import com.eugenebednik.odyssey.theme.BusyLine
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyTextField
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.Wrong
import kotlinx.coroutines.flow.drop

/** Somebody was sent a link to a group trip, and is not in it yet: one name, one button. */
@Composable
fun InviteScreen(trips: TripModel, code: String, state: LazyListState, onTerms: () -> Unit) {
    val name = rememberTextFieldState(trips.inviteName)
    val focus = rememberFocus()
    // What was wrong with it is old with the next letter.
    LaunchedEffect(name) { snapshotFlow { name.text.toString() }.drop(1).collect { trips.dismissError() } }
    val join = rememberAction { if (!trips.busy && !trips.join(code, name.text.toString())) focus.requestFocus() }
    PanelList(state) {
        item("brand") { Brand(Modifier.padding(bottom = 14.dp)) }
        item("heading") { Heading("A friend invited you to a group trip", Modifier.stepHeading()) }
        item("why") { Sub("You'll see the plan for the day and where to meet the others. No account needed.", Modifier.padding(top = 6.dp, bottom = 16.dp)) }
        item("name") {
            val label = "Your name, so the others know who joined"
            Text(label, style = OdyType.small, modifier = Modifier.padding(bottom = 6.dp).clearAndSetSemantics { })
            OdyTextField(
                name, placeholder = "For example: Sam", label = label, modifier = Modifier.focusRequester(focus), imeAction = ImeAction.Go, capitalization = KeyboardCapitalization.Words,
                maxLength = 40, onSubmit = join,
            )
            trips.error?.let { Wrong(it, Modifier.padding(top = 7.dp)) }
        }
        item("join") {
            OdyButton(if (trips.busy) "Joining" else "Agree and join", join, Modifier.fillMaxWidth().padding(top = 12.dp), glow = true, enabled = !trips.busy)
        }
        item("agree") { AgreeLine("joining", onTerms, Modifier.padding(top = 8.dp)) }
        item("foot") { Small("Nobody sees where you are unless you turn that on inside.", Modifier.padding(top = 12.dp)) }
    }
}

/** A link that was opened and has nothing to show: it is still being asked for, it leads nowhere, or it could not be asked. */
@Composable
fun LinkMessage(state: LazyListState, title: String, text: String?, button: String?, onButton: () -> Unit) {
    PanelList(state) {
        item("brand") { Brand(Modifier.padding(bottom = 14.dp)) }
        item("heading") { Heading(title, Modifier.stepHeading()) }
        if (text != null) item("text") { Sub(text, Modifier.padding(top = 6.dp)) }
        if (button == null) item("busy") { BusyLine(Modifier.padding(top = 14.dp)) } else {
            item("button") { OdyButton(button, onButton, Modifier.fillMaxWidth().padding(top = 16.dp), glow = true) }
        }
    }
}
