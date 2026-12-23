package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eugenebednik.odyssey.core.LegalAttribution
import com.eugenebednik.odyssey.core.LegalContent
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.LegalStorageItem
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.GlowButton
import com.eugenebednik.odyssey.theme.LogoMark
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyType
import kotlinx.coroutines.launch

/** Which section the panel opens on. */
enum class LegalPanelSection(
    /** The footer label. */
    val title: String,
    /** The heading the panel scrolls to: longer than the footer label where that reads better. */
    val heading: String,
) {
    About("About", "About"),
    Privacy("Privacy", "Privacy policy"),
    Cookies("Cookies", "Cookies and local storage"),
    Legal("Legal", "Legal"),
}

/**
 * About / Legal in the existing glass dialog language. The body scrolls; Close stays pinned.
 * The panel opens with [section] at the top, so "Privacy" in the footer lands on the policy.
 */
@Composable
fun LegalPanelView(
    model: LegalModel,
    section: LegalPanelSection,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = LocalAppScope.current
    val content = model.content
    val entries = remember(content) { legalEntries(content) }

    // A section's heading sits 22dp below the text before it; skip that gap so the heading
    // itself is what lands at the top.
    val gap = with(LocalDensity.current) { SECTION_GAP.roundToPx() }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = entries
            .indexOfFirst { it is LegalEntry.Heading && it.section == section }
            .coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = if (section == LegalPanelSection.About) 0 else gap,
    )

    LaunchedEffect(model) {
        scope.launch { model.refreshOnce() }
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Header(content)

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 8.dp),
            ) {
                items(entries) { entry -> Entry(entry) }
            }

            GlowButton(
                "Close",
                onClick = onDone,
                fillWidth = true,
                modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 12.dp),
            )
        }
        AccentHairline(Modifier.align(Alignment.TopCenter))
    }
}

/**
 * Quiet footer at the bottom of the idle sheet: About · Privacy · Cookies · Legal, then the
 * copyright line. Deliberately the smallest type on screen: it must not compete with the
 * controls above it. On a narrow phone with large text the links wrap onto a second line
 * rather than running off the edge.
 */
@Composable
fun LegalFooter(copyright: String, onOpen: (LegalPanelSection) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
            LegalPanelSection.entries.forEachIndexed { index, section ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (index > 0) {
                        Text(
                            "·",
                            style = OdyType.mono(Nocturne.mutedDeep),
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .clearAndSetSemantics { },
                        )
                    }
                    Box(
                        Modifier
                            .defaultMinSize(minHeight = Nocturne.hitTarget)
                            .clickable(role = Role.Button, onClickLabel = "open the ${section.title.lowercase()} panel") {
                                onOpen(section)
                            }
                            .padding(horizontal = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(section.title.uppercase(), style = OdyType.mono(Nocturne.mutedDim))
                    }
                }
            }
        }

        if (copyright.isNotEmpty()) {
            Text(
                copyright,
                style = OdyType.mono(Nocturne.mutedDeep, tracking = 0.05),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            )
        }
    }
}

private val SECTION_GAP = 22.dp

/**
 * The panel's text as one flat list, so the list can open on a section by its position: the
 * same order as the web panel and the iPhone's.
 */
private sealed interface LegalEntry {
    data class Heading(val section: LegalPanelSection, val first: Boolean) : LegalEntry
    data class Paragraph(val text: String) : LegalEntry
    data class SubHeading(val text: String) : LegalEntry
    data class Storage(val item: LegalStorageItem, val first: Boolean) : LegalEntry
    data class Attribution(val item: LegalAttribution, val first: Boolean) : LegalEntry
    data class Copyright(val text: String) : LegalEntry
}

private fun legalEntries(content: LegalContent): List<LegalEntry> = buildList {
    add(LegalEntry.Heading(LegalPanelSection.About, first = true))
    content.about.forEach { add(LegalEntry.Paragraph(it)) }

    if (!content.privacy.isEmpty) {
        add(LegalEntry.Heading(LegalPanelSection.Privacy, first = false))
        content.privacy.summary.forEach { add(LegalEntry.Paragraph(it)) }
        content.privacy.detail.forEach {
            add(LegalEntry.SubHeading(it.heading))
            add(LegalEntry.Paragraph(it.body))
        }
    }

    if (!content.cookies.isEmpty) {
        add(LegalEntry.Heading(LegalPanelSection.Cookies, first = false))
        content.cookies.summary.forEach { add(LegalEntry.Paragraph(it)) }
        content.cookies.detail.forEachIndexed { index, item -> add(LegalEntry.Storage(item, first = index == 0)) }
    }

    add(LegalEntry.Heading(LegalPanelSection.Legal, first = false))
    content.disclaimer.forEach {
        add(LegalEntry.SubHeading(it.heading))
        add(LegalEntry.Paragraph(it.body))
    }

    if (content.attributions.isNotEmpty()) {
        add(LegalEntry.SubHeading("Built with"))
        content.attributions.forEachIndexed { index, item -> add(LegalEntry.Attribution(item, first = index == 0)) }
    }

    add(LegalEntry.Copyright(content.copyright))
}

@Composable
private fun Header(content: LegalContent) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 22.dp, top = 26.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LogoMark(24.dp)
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(content.app, style = OdyType.body(17, FontWeight.Medium))
            Text(
                content.tagline,
                style = OdyType.body(12, color = Nocturne.muted),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Entry(entry: LegalEntry) {
    when (entry) {
        is LegalEntry.Heading -> Row(
            Modifier
                .fillMaxWidth()
                .padding(top = (if (entry.first) 0.dp else SECTION_GAP) + 14.dp, bottom = 8.dp)
                .semantics { heading() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(entry.section.heading.uppercase(), style = OdyType.mono(Nocturne.accent))
            AccentHairline(Modifier.weight(1f), opacity = 0.5f)
        }

        is LegalEntry.Paragraph -> Text(
            entry.text,
            style = paragraph(13, 20, Nocturne.textTertiary),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        )

        is LegalEntry.SubHeading -> Text(
            entry.text,
            style = OdyType.body(14, FontWeight.Medium),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 3.dp)
                .semantics { heading() },
        )

        is LegalEntry.Storage -> Column(
            Modifier
                .fillMaxWidth()
                .padding(top = if (entry.first) 4.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.item.name, style = OdyType.mono(Nocturne.accentText))
                Text(entry.item.kind, style = OdyType.mono(Nocturne.mutedDeep))
            }
            Text(entry.item.purpose, style = paragraph(12.5f, 18, Nocturne.textSecondary))
            Text(entry.item.retention, style = OdyType.body(12, color = Nocturne.mutedDeep))
        }

        is LegalEntry.Attribution -> Column(
            Modifier
                .fillMaxWidth()
                .padding(top = if (entry.first) 2.dp else 8.dp)
                .semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(entry.item.name, style = OdyType.body(13, FontWeight.Medium, Nocturne.textSecondary))
            Text(entry.item.detail, style = paragraph(12.5f, 18, Nocturne.muted))
        }

        is LegalEntry.Copyright -> Text(
            entry.text,
            style = OdyType.mono(Nocturne.mutedDim, tracking = 0.06),
            modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
        )
    }
}

/** Reading text: the iPhone's extra line spacing, as a line height. */
private fun paragraph(size: Number, lineHeight: Int, color: Color): TextStyle =
    OdyType.body(size.toInt(), color = color).copy(fontSize = size.toFloat().sp, lineHeight = lineHeight.sp)
