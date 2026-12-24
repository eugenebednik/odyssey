package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.BarKind
import com.eugenebednik.odyssey.core.Message
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Search
import com.eugenebednik.odyssey.core.When
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Strip
import kotlinx.coroutines.delay

/**
 * The bottom bar: the one next action, or one plain sentence that says what to do first. Every
 * screen with something to do next has it in the same place.
 */
@Composable
fun BarButton(
    text: String, onClick: () -> Unit, glow: Boolean = true, detail: String? = null, icon: ImageVector? = null, enabled: Boolean = true,
    /** What it does, where that changes under the finger. */
    kind: Any? = null,
) {
    // The second tap of a double tap on "Plan my day" is not meant for the "Stop" that has taken its place.
    var meant by remember(kind) { mutableStateOf(false) }
    LaunchedEffect(kind) {
        delay(SECOND_TAP_MS)
        meant = true
    }
    OdyButton(text, { if (meant) onClick() }, Modifier.fillMaxWidth(), glow = glow, detail = detail, icon = icon, enabled = enabled, minHeight = 52.dp)
}

private const val SECOND_TAP_MS = 700L

/** What was just done, with the way back; or what went wrong, with "Try again". Read out by the frame's live region. */
@Composable
fun MessageStrip(planner: PlannerModel, message: Message) {
    val action: Pair<String, () -> Unit>? = when {
        message.undo != null -> "Undo" to planner::undo
        message.retry != null -> "Try again" to { message.retry?.invoke() }
        else -> message.action?.let { it.label to it.run }
    }
    Strip(AnnotatedString(message.text), trailing = action?.let { (label, run) -> { LinkButton(label, run) } })
}

/** Step 2: from "Add 2 or more places" to "Plan my day". Null when there is nothing to say either. Step 1 has it too, once there is something to plan. */
fun pickBar(planner: PlannerModel): (@Composable () -> Unit)? {
    val bar = planner.bar
    if (bar.kind == BarKind.None) {
        // With nothing further out to look at, the list says what else to try.
        return if (planner.current?.state == Search.State.Empty) null else ({ Hint(bar.text, planner.picks.size) })
    }
    val wait = if (bar.kind == BarKind.Retry) planner.retryIn else 0
    return {
        BarButton(
            if (wait > 0) "Try again in $wait s" else bar.text,
            onClick = {
                when (bar.kind) {
                    BarKind.Stop -> planner.stop()
                    BarKind.Retry -> planner.retry()
                    BarKind.Widen -> planner.widen()
                    BarKind.AnotherDay -> planner.openAgain?.let { planner.setWhen(When.At(it)) }
                    BarKind.None, BarKind.Plan, BarKind.Back, BarKind.Update -> planner.openDay()
                }
            },
            // Stopping is there for whoever wants it. It is not what to do next.
            glow = bar.glows && bar.kind != BarKind.Stop, enabled = wait == 0, kind = bar.kind,
        )
    }
}

/** No button but a sentence, with a circle for each place there has to be: so many are filled. */
@Composable
private fun Hint(text: String, filled: Int) {
    // "Add 2 or more places", which is what to do; the rest says why.
    val split = Regex(" to plan|(?<=added\\.) ").find(text)?.range?.first ?: 0
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Circles(filled)
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = Nocturne.text, fontWeight = FontWeight.Medium)) { append(text.take(split)) }
                append(text.drop(split))
            },
            style = OdyType.sub, modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun Circles(filled: Int) {
    Canvas(Modifier.size(74.dp, 22.dp).clearAndSetSemantics { }) {
        val dp = 1.dp.toPx()
        val y = size.height / 2
        val line = Stroke(1.5f * dp)
        fun way(from: Float, to: Float) = drawLine(Nocturne.line, Offset(from * dp, y), Offset(to * dp, y), 1.5f * dp)
        drawCircle(Nocturne.muted, 3 * dp, Offset(4 * dp, y))
        way(8f, 14f)
        way(30f, 40f)
        way(56f, 64f)
        drawCircle(Nocturne.muted, 3 * dp, Offset(68 * dp, y))
        for ((index, x) in listOf(22f, 48f).withIndex()) {
            val center = Offset(x * dp, y)
            if (index >= filled) {
                drawCircle(Nocturne.muted, 7 * dp, center, style = Stroke(1.5f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.7f * dp, 2.7f * dp))))
                continue
            }
            drawCircle(Nocturne.accent, 7 * dp, center, style = line)
            val tick = Path().apply {
                moveTo((x - 3) * dp, y)
                relativeLineTo(2.2f * dp, 2.3f * dp)
                relativeLineTo(4 * dp, -4.6f * dp)
            }
            drawPath(tick, Nocturne.accentText, style = Stroke(1.5f * dp, cap = StrokeCap.Round))
        }
    }
}
