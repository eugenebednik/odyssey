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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.theme.Divider
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.textBreaks

private class Cell(val sheet: Sheet, val name: String, val value: String, val planned: Boolean = false, val weight: Float = 1f)

/**
 * What it is all about: where, when, how far. Each cell says it, and opens one short list. On "Your
 * day" the distance no longer matters, so there are two: when, and how to get around.
 */
@Composable
fun SettingCells(planner: PlannerModel, modifier: Modifier = Modifier, day: Boolean = false) {
    // A time of one's own is amber; the words say it too.
    val at = if (day) planner.dayCell else planner.whenCell
    val cells = if (day) {
        listOf(Cell(Sheet.When, "When", at.text, at.planned), Cell(Sheet.Mode, "Getting around", planner.mode.label))
    } else {
        listOf(
            Cell(Sheet.Where, "Where", planner.whereText.ifEmpty { "Near you" }, weight = 0.95f), Cell(Sheet.When, "When", at.text, at.planned, weight = 1.25f),
            Cell(Sheet.Reach, "How far", planner.howFarText),
        )
    }
    val shape = RoundedCornerShape(12.dp)
    val box = modifier.fillMaxWidth().clip(shape).background(Nocturne.text.copy(alpha = 0.02f)).border(1.dp, Nocturne.hairline(), shape)
    if (textBreaks().stacked) {
        Column(box) {
            for ((index, cell) in cells.withIndex()) {
                if (index > 0) Divider()
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { planner.openSheet(cell.sheet) }.defaultMinSize(minHeight = Nocturne.hitTarget).padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(cell.name, style = OdyType.body(13, color = Nocturne.textTertiary))
                    Text(cell.value, style = value(cell), textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
            }
        }
    } else {
        Row(box.height(IntrinsicSize.Min)) {
            for ((index, cell) in cells.withIndex()) {
                if (index > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Nocturne.hairline()))
                Column(
                    Modifier.weight(cell.weight).fillMaxHeight().clickable(role = Role.Button) { planner.openSheet(cell.sheet) }.defaultMinSize(minHeight = 50.dp)
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(cell.name, style = OdyType.body(12, color = Nocturne.textTertiary))
                    Text(cell.value, style = value(cell))
                }
            }
        }
    }
}

private fun value(cell: Cell) = OdyType.body(13.5, FontWeight.Medium, if (cell.planned) Nocturne.warning else Nocturne.accentText)
