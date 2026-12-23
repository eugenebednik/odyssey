package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.LogoMark
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyIcon
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.halo
import com.eugenebednik.odyssey.theme.textBreaks

private val STEPS = listOf(Screen.Say to "Say it", Screen.Pick to "Pick places", Screen.Day to "Your day")

/**
 * The three steps, and the menu. A step that can be opened is a button; one that cannot is words, so
 * that nobody presses something dead.
 */
@Composable
fun StepBar(planner: PlannerModel) {
    val at = when (planner.screen) {
        Screen.Pick -> 1
        Screen.Day -> 2
        else -> 0
    }
    fun opens(index: Int) = index != at && when (index) {
        0 -> true
        1 -> planner.canOpen.pick
        else -> planner.canOpen.day
    }
    BarRow(onMenu = { planner.openSheet(Sheet.Menu) }) {
        if (textBreaks().large) {
            // With large text there is room for one of them.
            Arrow(OdyIcons.back, "Back to", at - 1, ::opens, planner)
            Text(
                "${at + 1} of 3: ${STEPS[at].second}", style = OdyType.body(14.5, FontWeight.Medium), textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            Arrow(OdyIcons.forward, "On to", at + 1, ::opens, planner)
        } else {
            Row(Modifier.weight(1f).fillMaxHeight(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                for ((index, step) in STEPS.withIndex()) {
                    if (index > 0) Box(Modifier.weight(1f, fill = false).width(9.dp).height(1.dp).background(Nocturne.accent(0.4f)))
                    Step(index + 1, step.second, now = index == at, done = index < at, onClick = if (opens(index)) ({ planner.goTo(step.first) }) else null)
                }
            }
        }
    }
}

/** On the page of a group trip its name stands here instead, with the way back to a day of one's own. */
@Composable
fun TripBar(name: String, onMyDay: (() -> Unit)?, onMenu: () -> Unit) {
    BarRow(onMenu) {
        Row(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onMyDay != null) LinkButton("My day", onMyDay, icon = OdyIcons.back) else LogoMark()
            Text(name, style = OdyType.body(15, FontWeight.Medium), modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        }
    }
}

@Composable
private fun BarRow(onMenu: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = LocalFrame.current.barHeight).height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 5.dp).background(Nocturne.hairline()))
        Box(
            Modifier.clickable(role = Role.Button, onClick = onMenu).fillMaxHeight().defaultMinSize(minWidth = 60.dp, minHeight = 44.dp).padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) { Text("Menu", style = OdyType.body(14, FontWeight.Medium), softWrap = false) }
    }
}

@Composable
private fun Step(number: Int, name: String, now: Boolean, done: Boolean, onClick: (() -> Unit)?) {
    val color = if (now) Nocturne.accentText else if (done || onClick != null) Nocturne.textSecondary else Nocturne.muted
    Row(
        Modifier
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .fillMaxHeight()
            .defaultMinSize(minHeight = 44.dp)
            .clearAndSetSemantics {
                contentDescription = "Step $number: $name"
                stateDescription = if (now) "You are here" else if (done) "Done" else if (onClick != null) "" else "Not yet"
                if (onClick != null) {
                    role = Role.Button
                    onClick { onClick(); true }
                }
            }
            .padding(horizontal = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (done) {
            OdyIcon(OdyIcons.check, Nocturne.accentTextStrong, size = 16.dp)
        } else {
            Box(
                Modifier
                    .then(if (now) Modifier.halo(Nocturne.accent(0.45f), 8.dp, 11.dp) else Modifier)
                    .defaultMinSize(20.dp, 20.dp)
                    .border(1.25.dp, if (now) Nocturne.accent else Nocturne.line, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Text("$number", style = OdyType.body(12, FontWeight.Medium, color)) }
        }
        Text(name, style = OdyType.body(13.5, if (now) FontWeight.Medium else FontWeight.Normal, color), softWrap = false)
    }
}

@Composable
private fun Arrow(icon: ImageVector, words: String, to: Int, opens: (Int) -> Boolean, planner: PlannerModel) {
    // The room for it stays, so that the words do not jump.
    if (to !in STEPS.indices || !opens(to)) return Box(Modifier.width(Nocturne.hitTarget))
    Box(
        Modifier.size(Nocturne.hitTarget).clickable(role = Role.Button) { planner.goTo(STEPS[to].first) }.semantics { contentDescription = "$words ${STEPS[to].second}" },
        contentAlignment = Alignment.Center,
    ) { OdyIcon(icon, Nocturne.accentTextStrong) }
}
