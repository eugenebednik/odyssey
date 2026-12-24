package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.StopRow
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.NumberBadge
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyIcon
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.textBreaks

/** What is written about a stop, whether it is one's own day or one somebody sent. */
class ShownStop(val number: Int, val name: String, val time: String, val stay: String, val dim: Boolean = false, val done: Boolean = false)

/** What can be changed about a stop. Null on a day that is only to be looked at. */
class StopEdit(
    val row: StopRow,
    val onOpen: () -> Unit,
    val onStay: (Int) -> Unit,
    val onMove: (Int) -> Unit,
    val onFirst: () -> Unit,
    val onRemove: () -> Unit,
    val onTime: () -> Unit,
)

/** The thread the day hangs on: it runs behind the numbers, from leaving to being back. */
internal fun Modifier.thread(from: Float = 0f, to: Float = 1f): Modifier = drawBehind {
    val x = THREAD.dp.toPx()
    drawLine(Nocturne.accent(0.55f), Offset(x, size.height * from), Offset(x, size.height * to), 1.5.dp.toPx())
}

/** The middle of the numbers, from the left edge. */
private const val THREAD = 26

@Composable
fun DayStop(stop: ShownStop, modifier: Modifier = Modifier, edit: StopEdit? = null) {
    val open = edit?.row?.open == true
    val shape = RoundedCornerShape(Nocturne.Radius.row)
    val under = textBreaks().large
    Column(
        modifier
            .fillMaxWidth()
            .thread()
            .then(if (open) Modifier.clip(shape).background(Nocturne.raised).border(1.dp, Nocturne.accent(0.6f), shape) else Modifier),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .then(
                    if (edit == null) Modifier.semantics(mergeDescendants = true) { }
                    else Modifier
                        .clickable(role = Role.Button, onClickLabel = if (open) "close" else "change", onClick = edit.onOpen)
                        // Not "open" and "closed": that is what its hours say, in the same breath.
                        .semantics(mergeDescendants = true) { stateDescription = if (open) "Expanded" else "Collapsed" },
                )
                .padding(horizontal = 11.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NumberBadge(stop.number.toString(), lit = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(stop.name, style = OdyType.body(15.5, FontWeight.Medium))
                if (stop.time.isNotEmpty()) Text(stop.time, style = OdyType.body(14, color = if (stop.done) Nocturne.muted else Nocturne.accentTextStrong), modifier = Modifier.dimmed(stop.dim))
                if (stop.stay.isNotEmpty()) Small(stop.stay)
                if (edit != null && under) ChangeWord(open)
            }
            if (edit != null && !under) ChangeWord(open)
        }
        val warning = edit?.row?.warning
        if (warning != null) Warning(warning, edit)
        if (edit != null && open) Edit(edit)
    }
}

/** Times from before a change that the server has not answered yet. */
internal fun Modifier.dimmed(dim: Boolean): Modifier = if (dim) alpha(0.45f) else this

@Composable
private fun ChangeWord(open: Boolean) {
    Text(if (open) "Done" else "Change", style = OdyType.body(14, FontWeight.Medium, Nocturne.accentTextStrong), modifier = Modifier.padding(top = 5.dp))
}

/** The server's sentence, and the one thing that puts it right. */
@Composable
private fun Warning(text: String, edit: StopEdit) {
    Column(Modifier.padding(start = 53.dp, end = 12.dp, bottom = 4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            OdyIcon(OdyIcons.clock, Nocturne.warning, Modifier.padding(top = 2.dp), size = 16.dp)
            Sub(text, color = Nocturne.warning)
        }
        when (edit.row.warningFix) {
            StopRow.Fix.GoFirst -> LinkButton("Go here first", edit.onFirst, label = "Go to ${edit.row.stop.name} first")
            StopRow.Fix.AnotherTime -> LinkButton("Choose another time", edit.onTime)
            // Open, the stop has a "Remove" already.
            StopRow.Fix.Remove -> if (!edit.row.open) LinkButton("Remove it", edit.onRemove, label = "Remove ${edit.row.stop.name}")
            null -> {}
        }
    }
}

@Composable
private fun Edit(edit: StopEdit) {
    val row = edit.row
    Column(Modifier.padding(start = 11.dp, end = 11.dp, bottom = 11.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (row.stop.note.isNotEmpty()) Sub(row.stop.note, color = Nocturne.textSecondary)
        val shape = RoundedCornerShape(12.dp)
        Row(
            Modifier.fillMaxWidth().clip(shape).border(1.dp, Nocturne.hairline(0.16f), shape).height(IntrinsicSize.Min).defaultMinSize(minHeight = Nocturne.hitTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Quarter(OdyIcons.minus, "Stay 15 minutes less", row.canStayShorter) { edit.onStay(-1) }
            Text(
                buildAnnotatedString {
                    append("Stay ")
                    withStyle(SpanStyle(color = Nocturne.text, fontWeight = FontWeight.Medium)) { append(Format.minutes(row.stay)) }
                },
                style = OdyType.body(14.5, color = Nocturne.textTertiary), textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            Quarter(OdyIcons.plus, "Stay 15 minutes longer", row.canStayLonger) { edit.onStay(1) }
        }
        val moves = listOf(
            Triple("Go earlier", row.canGoEarlier) { edit.onMove(-1) }, Triple("Go later", row.canGoLater) { edit.onMove(1) }, Triple("Remove", true, edit.onRemove),
        )
        if (textBreaks().large) {
            for ((name, enabled, run) in moves) OdyButton(name, run, Modifier.fillMaxWidth(), enabled = enabled, minHeight = 46.dp, size = 14.0)
        } else {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for ((name, enabled, run) in moves) OdyButton(name, run, Modifier.weight(1f).fillMaxHeight(), enabled = enabled, minHeight = 46.dp, size = 14.0)
            }
        }
    }
}

/** A quarter of an hour more or less. */
@Composable
private fun Quarter(icon: ImageVector, name: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.width(52.dp).fillMaxHeight().defaultMinSize(minHeight = Nocturne.hitTarget).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { OdyIcon(icon, Nocturne.accentText, Modifier.alpha(if (enabled) 1f else 0.4f)) }
}

/** The way from one stop to the next: how long, how far, and directions for just this part. */
@Composable
fun DayLeg(
    mode: TravelMode,
    /** "11 min walk, 0.5 mi" */
    text: String,
    /** Null where the glowing button leads there already. */
    directions: String?,
    /** Where it leads, for whoever hears "Directions" five times in a row. */
    to: String,
    enabled: Boolean = true,
    onGo: () -> Unit = {},
) {
    val phone = LocalPhone.current
    Row(
        Modifier.fillMaxWidth().thread().defaultMinSize(minHeight = 44.dp).padding(start = 53.dp, end = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        OdyIcon(OdyIcons.of(mode), Nocturne.muted, size = 16.dp)
        Small(text, Modifier.weight(1f).padding(vertical = 6.dp))
        if (directions != null) {
            LinkButton(
                "Directions", enabled = enabled, color = Nocturne.textTertiary, label = "Directions to $to",
                onClick = {
                    onGo()
                    phone.openMaps(directions)
                },
            )
        }
    }
}

/** Leaving, and being back: the two ends of the thread. The time stands out. */
@Composable
fun DayEnd(text: String, first: Boolean, dim: Boolean = false) {
    val at = text.lastIndexOf(" at ") + 4
    Row(
        Modifier.fillMaxWidth().thread(from = if (first) 0.5f else 0f, to = if (first) 1f else 0.5f).defaultMinSize(minHeight = 38.dp).padding(start = 19.dp, end = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(14.dp).background(Nocturne.panel, CircleShape).border(1.5.dp, Nocturne.accent, CircleShape))
        Text(
            buildAnnotatedString {
                append(text.take(at))
                withStyle(SpanStyle(color = if (dim) Nocturne.text.copy(alpha = 0.5f) else Nocturne.text, fontWeight = FontWeight.Medium)) { append(text.drop(at)) }
            },
            style = OdyType.body(14.5, color = Nocturne.textSecondary), modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}
