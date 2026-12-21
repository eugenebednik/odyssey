package com.eugenebednik.odyssey.ui

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.HoursBarSegment
import com.eugenebednik.odyssey.core.HoursStatus
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.TryThis
import com.eugenebednik.odyssey.core.VenuePresentation
import com.eugenebednik.odyssey.core.provenanceText
import com.eugenebednik.odyssey.theme.GlowButton
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.SecondaryButton
import com.eugenebednik.odyssey.theme.StatusDot
import com.eugenebednik.odyssey.theme.glow
import kotlinx.coroutines.launch
import java.util.Locale

/** open #b5abfc · closing soon #e4c78a · closed / unknown #9397ab */
private val HoursStatus.textColor: Color
    get() = when (this) {
        HoursStatus.Open -> Nocturne.accentTextStrong
        HoursStatus.ClosingSoon -> Nocturne.warning
        HoursStatus.Closed, HoursStatus.Unknown -> Nocturne.muted
    }

private val HoursStatus.dotColor: Color
    get() = when (this) {
        HoursStatus.Open -> Nocturne.accent
        HoursStatus.ClosingSoon -> Nocturne.warning
        HoursStatus.Closed, HoursStatus.Unknown -> Nocturne.mutedDeep
    }

/**
 * Mobile result row: 30dp mono index badge, name, status line, travel time. 60dp tall.
 * [canTick] is false once 8 stops are ticked (unticking still works).
 */
@Composable
fun VenueRow(
    item: VenuePresentation,
    canTick: Boolean,
    onTick: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The checkbox is a sibling of the row button, not inside it: ticking never focuses the
    // row, and focusing never ticks.
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        DayCheckbox(isOn = item.isInDay, isEnabled = canTick, name = item.venue.name, onClick = onTick, modifier = Modifier.sheetOutset(start = 6.dp))
        VenueRowButton(item, onClick, Modifier.weight(1f))
    }
}

@Composable
private fun VenueRowButton(item: VenuePresentation, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(Nocturne.Radius.row)
    val badgeShape = RoundedCornerShape(9.dp)
    val statusLine = statusLine(item)
    val label = "${item.indexText}. ${item.venue.name}. $statusLine. ${spoken(item)}"
    Row(
        modifier
            .defaultMinSize(minHeight = 60.dp)
            .then(if (item.isSelected) Modifier.glow(Nocturne.accent(0.15f), 10.dp, Nocturne.Radius.row) else Modifier)
            .clip(shape)
            .background(if (item.isSelected) Nocturne.accent(0.10f) else Color.Transparent)
            .border(1.dp, if (item.isSelected) Nocturne.accent else Nocturne.hairline(0.05f), shape)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                selected = item.isSelected
                onClick { onClick(); true }
            }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(30.dp)
                .then(if (item.isSelected) Modifier.glow(Nocturne.accent(0.6f), 6.dp, 9.dp) else Modifier)
                .clip(badgeShape)
                .background(if (item.isSelected) Nocturne.accent else Nocturne.badgeFill)
                .border(1.dp, Nocturne.hairline(if (item.isSelected) 0f else 0.08f), badgeShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                item.indexText,
                style = OdyType.mono(if (item.isSelected) Nocturne.panel else Nocturne.textSecondary, 11, 0.0),
            )
        }

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.venue.name, style = OdyType.body(14, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(item.hours.status.dotColor, 5.dp)
                Spacer(Modifier.width(6.dp))
                Text(statusLine, style = OdyType.body(12, color = Nocturne.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.travelText, style = sheetMono(tracking = 0.4f), maxLines = 1)
            Icon(item.travelMode.sheetIcon, contentDescription = null, tint = Nocturne.mutedDim, modifier = Modifier.size(10.dp))
        }
    }
}

private fun statusLine(item: VenuePresentation): String =
    if (item.hours.hoursText.isEmpty()) item.hours.statusText else "${item.hours.statusText} · ${item.hours.hoursText}"

/** "about 6 min on foot" / "7 min by car" / "travel time loading". */
private fun spoken(item: VenuePresentation): String {
    if (item.travelText == "…") return "travel time loading"
    return "${item.travelText.replace("≈", "about ")} ${item.travelMode.caption}"
}

/**
 * In-sheet detail card for the selected venue, above the list. The body scrolls if it outgrows
 * the sheet; the kicker row and the buttons stay pinned.
 */
@Composable
fun VenueDetailCard(model: PlannerModel, item: VenuePresentation, nowMarker: Double, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(Nocturne.Radius.card)
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboard.current
    val scope = LocalAppScope.current
    val venue = item.venue

    Column(
        modifier
            .fillMaxWidth()
            .glow(Nocturne.accent(0.12f), 12.dp, Nocturne.Radius.card)
            .clip(shape)
            .background(Nocturne.accent(0.08f))
            .border(1.dp, Nocturne.accent(0.45f), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoLabel(kicker(item), color = Nocturne.accent, modifier = Modifier.weight(1f).padding(end = 4.dp))
            // A full-size touch target without growing the card.
            TravelModeControl(model, modifier = Modifier.sheetOutset(top = 10.dp, bottom = 10.dp), showsLabels = false)
        }

        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                venue.name,
                style = sheetBody(19f, FontWeight.Medium, tracking = -0.19f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp, bottom = 5.dp),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(item.hours.status.dotColor)
                Spacer(Modifier.width(6.dp))
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = item.hours.status.textColor)) { append(item.hours.statusText) }
                        append(" ")
                        withStyle(SpanStyle(color = Nocturne.mutedDim)) { append(detailLine(item)) }
                    },
                    style = OdyType.body(12),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val address = venue.address
            if (!address.isNullOrEmpty()) {
                AddressRow(address, Modifier.padding(top = 8.dp)) {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Address", address))) }
                    // From Android 13 the system confirms every copy itself; a second toast on
                    // top of it would say the same thing twice.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) model.showToast("Address copied")
                }
            }

            HoursBar(
                segments = item.barSegments,
                nowMarker = nowMarker,
                isSelected = true,
                isClosed = item.hours.isClosed,
                modifier = Modifier.padding(top = 9.dp),
            )

            if (venue.blurb.isNotEmpty()) {
                Text(
                    venue.blurb,
                    style = sheetBody(13f, color = Nocturne.textTertiary, lineSpacing = 3f),
                    modifier = Modifier.padding(top = 9.dp),
                )
            }

            val knownFor = venue.knownFor
            if (!knownFor.isNullOrEmpty()) {
                Column(
                    Modifier
                        .padding(top = 10.dp)
                        .semantics(mergeDescendants = true) { },
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    MonoLabel("Known for", color = Nocturne.accent)
                    Text(knownFor, style = sheetBody(13f, color = Nocturne.textSecondary, lineSpacing = 3f))
                }
            }

            if (venue.tryThis.isNotEmpty()) {
                TryThisBlock(venue.tryThis, Modifier.padding(top = 10.dp))
            }
        }

        Row(
            Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // From the user's real position, in the chosen mode.
            GlowButton(
                "Directions",
                onClick = { uriHandler.openUri(model.directionsUrl(venue)) },
                modifier = Modifier.weight(1f),
                fillWidth = true,
            )
            SecondaryButton(
                if (item.isInDay) "In your day ✓" else "Add to day",
                onClick = { model.toggleDaySelection(item.id) },
                enabled = item.isInDay || !model.dayLimitReached,
                color = if (item.isInDay) Nocturne.accentText else Nocturne.text,
                modifier = Modifier.semantics { selected = item.isInDay },
            )
        }
    }
}

private fun kicker(item: VenuePresentation): String {
    val rating = item.venue.rating ?: return item.venue.kind
    val count = item.venue.ratingCount?.let { " (${compactCount(it)})" } ?: ""
    return "${item.venue.kind} · ★ ${String.format(Locale.ROOT, "%.1f", rating)}$count"
}

private fun detailLine(item: VenuePresentation): String {
    val hours = if (item.hours.hoursText.isEmpty()) "" else "· ${item.hours.hoursText} "
    return "$hours· ${item.distanceText} · ${item.travelText} ${item.travelMode.caption}"
}

private fun compactCount(count: Int): String =
    if (count < 1_000) "$count" else String.format(Locale.ROOT, "%.1fk", count / 1_000.0)

/** Address with a copy button (the row itself copies too). */
@Composable
private fun AddressRow(address: String, modifier: Modifier = Modifier, onCopy: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = "Address: $address"
                role = Role.Button
                onClick(label = "Copy the address") { onCopy(); true }
            }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onCopy),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            address,
            style = sheetBody(12.5f, color = Nocturne.muted, lineSpacing = 2f),
            modifier = Modifier.weight(1f).padding(end = 6.dp),
        )
        Box(
            Modifier
                .sheetOutset(end = 12.dp, top = 7.dp, bottom = 7.dp)
                .size(width = Nocturne.hitTarget, height = 30.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onCopy),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = Nocturne.accentText, modifier = Modifier.size(13.dp))
        }
    }
}

/** Verified things worth trying, as non-interactive chips with their provenance. */
@Composable
private fun TryThisBlock(items: List<TryThis>, modifier: Modifier = Modifier) {
    val provenance = items.provenanceText
    Column(
        modifier.clearAndSetSemantics {
            contentDescription = "Try: ${items.joinToString(", ") { it.name }}. ${provenance ?: ""}"
        },
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        MonoLabel("Try", color = Nocturne.accent)
        // Wrapping row of chips: the block is decorative, so a plain layout beats a scroller.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { item ->
                Text(
                    item.name,
                    style = OdyType.body(12, color = Nocturne.accentText),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Nocturne.accent(0.06f))
                        .border(1.dp, Nocturne.accent(0.35f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
        if (provenance != null) {
            Text(provenance.uppercase(), style = sheetMono())
        }
    }
}

/** 3dp hours track on the 08:00–24:00 scale with a 1dp white "now" marker. */
@Composable
fun HoursBar(
    segments: List<HoursBarSegment>,
    nowMarker: Double,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
    isClosed: Boolean = false,
) {
    val fill = when {
        isSelected -> Nocturne.accent
        isClosed -> Nocturne.closedFill
        else -> Nocturne.accentDeep
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(3.dp)
            .clearAndSetSemantics { },
    ) {
        val track = size.height
        val round = CornerRadius(track / 2, track / 2)
        drawRoundRect(Nocturne.text.copy(alpha = 0.06f), cornerRadius = round)
        segments.forEach { segment ->
            val x = (size.width * segment.start / 100).toFloat()
            val width = maxOf(2.dp.toPx(), (size.width * segment.width / 100).toFloat())
            // The segment's glow (`shadow(color: fill, radius: 3)`), then the segment itself.
            val halo = 3.dp.toPx()
            drawRoundRect(
                fill.copy(alpha = 0.3f),
                topLeft = Offset(x - halo / 2, -halo / 2),
                size = Size(width + halo, track + halo),
                cornerRadius = CornerRadius((track + halo) / 2, (track + halo) / 2),
            )
            drawRoundRect(fill, topLeft = Offset(x, 0f), size = Size(width, track), cornerRadius = round)
        }
        val markerX = (size.width * nowMarker / 100).toFloat()
        val markerHeight = 7.dp.toPx()
        drawRect(
            Nocturne.text,
            topLeft = Offset(markerX, (track - markerHeight) / 2),
            size = Size(1.dp.toPx(), markerHeight),
        )
    }
}
