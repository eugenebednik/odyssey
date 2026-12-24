package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyIcon
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyTextField
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Wrong
import com.eugenebednik.odyssey.theme.textBreaks
import kotlinx.coroutines.flow.drop

/**
 * What somebody feels like, in their own words. [words] are those it starts with; the first letter of
 * new ones replaces them. [onType] is told what is typed, where that is to stay.
 */
@Composable
fun SearchField(words: String, glow: Boolean, onSearch: (String) -> Boolean, modifier: Modifier = Modifier, onType: (String) -> Unit = {}) {
    val state = rememberTextFieldState(words)
    var shown by rememberSaveable { mutableStateOf(words) }
    var empty by remember { mutableStateOf(false) }
    val focus = rememberFocus()
    val focusManager = LocalFocusManager.current

    // Another list has other words. What is being typed is only replaced by that.
    LaunchedEffect(words) {
        if (shown == words) return@LaunchedEffect
        shown = words
        if (state.text.toString() != words) state.setTextAndPlaceCursorAtEnd(words)
    }
    val type by rememberUpdatedState(onType)
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.drop(1).collect { type(it) } }
    LaunchedEffect(state.text.isEmpty()) { if (state.text.isNotEmpty()) empty = false }

    fun search() {
        // The keyboard goes, so that what comes can be seen.
        if (onSearch(state.text.toString())) {
            focusManager.clearFocus()
        } else {
            empty = true
            focus.requestFocus()
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        OdyTextField(
            state, placeholder = "Museums, lunch, a park", label = "What do you feel like doing?", modifier = Modifier.focusRequester(focus),
            autoCorrect = true, selectOnFocus = true, onSubmit = ::search,
            trailing = { place -> OdyButton("Search", ::search, place, glow = glow, minHeight = 46.dp, size = 15.0) },
        )
        if (empty) Wrong("Type a few words, or tap one of the ideas.")
    }
}

/** A tap searches at once, with exactly these words. */
@Composable
fun IdeaTiles(ideas: List<String>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val columns = if (textBreaks().large) 1 else if (LocalFrame.current.sideways) ideas.size.coerceAtMost(4) else 2
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in ideas.chunked(columns)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (idea in row) Tile(idea, compact = columns > 2, onClick = { onPick(idea) }, Modifier.weight(1f))
                // An odd one is as wide as the others.
                repeat(columns - row.size) { Row(Modifier.weight(1f)) { } }
            }
        }
    }
}

@Composable
private fun Tile(idea: String, compact: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(13.dp)
    Row(
        modifier
            .fillMaxHeight()
            .clip(shape)
            .background(Nocturne.accent(if (pressed) 0.18f else 0.05f))
            .border(1.dp, Nocturne.accent(0.38f), shape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = if (compact) 48.dp else 52.dp)
            .padding(horizontal = if (compact) 6.dp else 14.dp, vertical = 8.dp),
        horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!compact) OdyIcon(OdyIcons.ofIdea(idea), Nocturne.accentText)
        Text(idea, style = OdyType.body(if (compact) 13.5 else 15.0, FontWeight.Medium, Nocturne.accentText))
    }
}
