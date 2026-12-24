package com.eugenebednik.odyssey.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PinLabels
import com.eugenebednik.odyssey.core.PinRank
import com.eugenebednik.odyssey.core.PlacedPin
import com.eugenebednik.odyssey.core.SceneMark
import com.eugenebednik.odyssey.core.ScenePerson
import com.eugenebednik.odyssey.core.ScenePin
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType

// What stands on the map. Its size is that of the design whatever the text size is: a number that
// grows would spill out of its pin, and pins that grow would cover each other. The list says it all
// in the size somebody has chosen.

/** The box of a pin is 30 dp high, on a stem of 12. */
internal const val PIN_HEIGHT = 42

internal val pinNameStyle = OdyType.body(13, FontWeight.Medium)

/** The number of its row or stop, or a tick; with its name beside it where there is room; or only a dot. */
@Composable
fun PinBadge(pin: ScenePin, placed: PlacedPin, modifier: Modifier = Modifier) {
    val open = pin.rank == PinRank.Open
    if (placed.dot) {
        Box(modifier.size(14.dp).background(if (pin.closed) Nocturne.closedFill else Nocturne.line, CircleShape).border(2.dp, Nocturne.canvas, CircleShape))
        return
    }
    val lit = open || pin.picked
    val foreground = when {
        open -> Nocturne.canvas
        pin.closed && !pin.picked -> Nocturne.muted
        else -> Nocturne.text
    }
    val shape = RoundedCornerShape(10.dp)
    val shift = placed.nameShift
    FixedSize {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier
                    // As far to the side as its name has to be, while the stem stays where it is.
                    .offset(x = (shift ?: 0.0).dp)
                    .softShadow(if (lit) Nocturne.accent(0.5f) else Color.Black.copy(alpha = 0.5f), if (open) 9.dp else 6.dp, 10.dp, if (lit) 0.dp else 3.dp)
                    .background(if (open) Nocturne.accent else if (pin.closed && !pin.picked) Nocturne.closedFill else Nocturne.pinFill, shape)
                    .border(if (lit) 1.5.dp else 1.dp, if (lit) Nocturne.accent else Nocturne.line, shape)
                    .padding(start = if (shift == null) 0.dp else 3.dp, end = if (shift == null) 0.dp else 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) { Text(pin.label, style = OdyType.number(foreground), maxLines = 1) }
                if (shift != null) {
                    Text(pin.name, style = pinNameStyle.copy(color = foreground), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = PinLabels.NAME_MAX_WIDTH.dp))
                }
            }
            Box(Modifier.size(1.5.dp, 12.dp).background(Brush.verticalGradient(listOf(if (lit) Nocturne.accent else Nocturne.muted, Nocturne.muted.copy(alpha = 0.2f)))))
        }
    }
}

/** Another person in a group trip: the first letter of their name, the same as in the list. */
@Composable
fun PersonPin(person: ScenePerson, modifier: Modifier = Modifier) {
    FixedSize {
        Box(
            modifier.size(36.dp).softShadow(Color.Black.copy(alpha = 0.5f), 6.dp, 18.dp, 2.dp).background(Nocturne.canvas, CircleShape).border(2.dp, Nocturne.accentTextStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text(initial(person.name), style = OdyType.body(15, FontWeight.Medium), maxLines = 1) }
    }
}

internal fun initial(name: String): String = name.trim().let { if (it.isEmpty()) "?" else it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }

/** "You" or "Start": a white dot with the word under it. The dot, not the word, is on the place. */
@Composable
fun MarkPin(mark: SceneMark, modifier: Modifier = Modifier) {
    FixedSize {
        Column(
            modifier.centredOnTopDot(DOT / 2).clearAndSetSemantics { contentDescription = if (mark.label == "You") "You are here" else "The start of the day" },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(
                Modifier.size(DOT.dp).softShadow(Nocturne.accent, 9.dp, (DOT / 2).dp).background(Nocturne.accent, CircleShape).padding(4.dp).background(Color.White, CircleShape),
            )
            Text(
                mark.label, style = OdyType.body(12, FontWeight.Medium, Nocturne.canvas), maxLines = 1,
                modifier = Modifier.background(Color(0xFFE9E9ED), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 1.dp),
            )
        }
    }
}

private const val DOT = 22

/** Grows the layout upwards so that the centre of the dot drawn at its top is its centre. */
private fun Modifier.centredOnTopDot(radius: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val below = placeable.height - radius.dp.roundToPx()
    layout(placeable.width, below * 2) { placeable.place(0, below - radius.dp.roundToPx()) }
}

/** The same size for everybody: see the top of this file. */
@Composable
private fun FixedSize(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, 1f), content = content)
}
