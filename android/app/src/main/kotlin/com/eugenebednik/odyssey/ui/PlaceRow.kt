package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.PlaceRow
import com.eugenebednik.odyssey.core.StatusKind
import com.eugenebednik.odyssey.core.Venue
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.NumberBadge
import com.eugenebednik.odyssey.theme.OdyIcon
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.halo
import com.eugenebednik.odyssey.theme.textBreaks

/**
 * One place: what it is, whether it is open then, how far it is, and "Add". A tap on the rest of the
 * row opens it where it stands, with everything one needs to decide.
 */
@Composable
fun PlaceRowView(
    row: PlaceRow,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    /** Picked from another list: a tick stands for the number. */
    earlier: Boolean = false,
    /** The next thing to do is to add it. */
    glow: Boolean = false,
    /** The list is about to be replaced. */
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(Nocturne.Radius.row)
    val line = when {
        row.open -> Nocturne.accent(0.6f)
        row.picked -> Nocturne.accent(0.75f)
        else -> Nocturne.hairline(0.08f)
    }
    val under = textBreaks().large
    val offers = row.canAdd || row.picked
    Column(
        modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(if (row.open) Nocturne.accent(0.10f) else Nocturne.hairline(0.028f))
            .border(1.dp, line, shape),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = if (row.open) "close" else "read more", onClick = onOpen)
                    // Not "open" and "closed": that is what its hours say, in the same breath.
                    .semantics(mergeDescendants = true) { stateDescription = if (row.open) "Expanded" else "Collapsed" }
                    .padding(start = 11.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                NumberBadge(row.number.toString(), lit = row.picked, tick = earlier)
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    NameWithArrow(row.venue.name, row.open)
                    Text(row.statusText, style = OdyType.body(13.5, color = colorOf(row.status.kind)))
                    Small("${row.way} · ${row.venue.kind}")
                }
            }
            if (offers && !under) AddButton(row.venue, row.picked, glow, enabled, onToggle, Modifier.padding(end = 9.dp))
        }
        // With large text there is no room for it beside the words.
        if (offers && under) AddButton(row.venue, row.picked, glow, enabled, onToggle, Modifier.fillMaxWidth().padding(start = 11.dp, end = 11.dp, bottom = 11.dp))
        if (row.open) More(row, Modifier.padding(start = if (under) 11.dp else 52.dp, end = 12.dp, bottom = 6.dp))
    }
}

private fun colorOf(status: StatusKind): Color = when (status) {
    StatusKind.Open -> Nocturne.accentTextStrong
    StatusKind.Soon -> Nocturne.warning
    StatusKind.Later -> Nocturne.textSecondary
    StatusKind.Unknown, StatusKind.Closed -> Nocturne.muted
}

/** The arrow stays with the last word when the name takes two lines. */
@Composable
private fun NameWithArrow(name: String, open: Boolean) {
    val arrow = mapOf(
        ARROW to InlineTextContent(Placeholder(17.sp, 15.sp, PlaceholderVerticalAlign.TextCenter)) {
            OdyIcon(if (open) OdyIcons.opened else OdyIcons.open, Nocturne.muted, size = 15.dp)
        },
    )
    Text(
        buildAnnotatedString {
            append(name)
            append(NO_BREAK)
            // An empty stand-in would be left out, and any other is read aloud.
            appendInlineContent(ARROW, NO_BREAK)
        },
        style = OdyType.body(15.5, FontWeight.Medium), inlineContent = arrow,
    )
}

private const val ARROW = "arrow"
private const val NO_BREAK = "\u00A0"

/** Reacts at once: no request is behind it. */
@Composable
private fun AddButton(venue: Venue, picked: Boolean, glow: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(11.dp)
    val lit = glow && !picked && enabled
    Row(
        modifier
            .then(if (lit) Modifier.halo(Nocturne.accent(0.42f), 12.dp, 11.dp) else Modifier)
            .clip(shape)
            .background(Nocturne.accent(if (pressed) 0.28f else if (picked) 0.18f else if (lit) 0.12f else 0f))
            .border(1.dp, if (picked || lit) Nocturne.accent else Nocturne.accent(0.5f), shape)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = "${if (picked) "Added" else "Add"}: ${venue.name}"
                stateDescription = if (picked) "In your day" else "Not in your day"
            }
            .defaultMinSize(minWidth = 76.dp, minHeight = 44.dp)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OdyIcon(if (picked) OdyIcons.check else OdyIcons.plus, Nocturne.accentText, size = 15.dp)
        Text(if (picked) "Added" else "Add", style = OdyType.body(14, FontWeight.Medium, Nocturne.accentText))
    }
}

@Composable
private fun More(row: PlaceRow, modifier: Modifier) {
    val phone = LocalPhone.current
    val venue = row.venue
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (venue.blurb.isNotEmpty()) Sub(venue.blurb, color = Nocturne.textSecondary)
        venue.knownFor?.takeIf { it.isNotEmpty() }?.let { Sub("Known for: $it", color = Nocturne.textSecondary) }
        for (item in venue.tryThis.take(3)) Sub(Format.tryText(item), color = Nocturne.textSecondary)
        row.rating?.let { Small(it) }
        Small("${venue.address?.takeIf { it.isNotEmpty() }?.let { "$it · " } ?: ""}${row.distance} away")
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            LinkButton("Directions", onClick = { phone.openMaps(row.directions) }, label = "Directions to ${venue.name}")
            // It comes from a place's own entry, so it is a web address only if it looks like one.
            val website = venue.websiteUrl?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
            if (website != null) LinkButton("Website", onClick = { phone.openPage(website) }, label = "Website of ${venue.name}")
        }
    }
}
