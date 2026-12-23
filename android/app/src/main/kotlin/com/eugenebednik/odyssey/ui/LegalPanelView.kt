package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.LegalContent
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import kotlinx.coroutines.launch

/** The four texts about Odyssey, each a page of its own. */
enum class LegalPage(val title: String) { How("How it works"), Privacy("Privacy"), Cookies("Cookies"), Terms("Terms") }

/** A piece of one of them: it is what the table of contents leads to. */
internal class LegalPart(val heading: String?, val text: List<String>, val items: List<Item> = emptyList()) {
    class Item(val name: String, val kind: String?, val text: List<String>)
}

internal fun legalParts(content: LegalContent, page: LegalPage): List<LegalPart> {
    // The policy points to it by this name, so it is on that page too.
    val services = LegalPart("Data and services", emptyList(), content.attributions.map { LegalPart.Item(it.name, null, listOf(it.detail)) })
    return when (page) {
        LegalPage.How -> listOf(LegalPart(null, content.about))
        LegalPage.Privacy -> listOf(LegalPart("In short", content.privacy.summary)) + content.privacy.detail.map { LegalPart(it.heading, listOf(it.body)) } + services
        LegalPage.Cookies -> listOf(
            LegalPart("In short", content.cookies.summary),
            LegalPart("What is kept, and for how long", emptyList(), content.cookies.detail.map { LegalPart.Item(it.name, it.kind, listOf(it.purpose, it.retention)) }),
        )
        LegalPage.Terms -> content.disclaimer.map { LegalPart(it.heading, listOf(it.body)) } + services
    }
}

/**
 * One of the texts, over everything else, with its own table of contents and the way back. All of it
 * comes from the API and is shown as text; the address of the contact form is the only link in it.
 */
@Composable
fun LegalPanelView(legal: LegalModel, page: LegalPage, onDone: () -> Unit) {
    val app = LocalAppScope.current
    // The copy on this phone is there at once. Whether there is a newer one is asked now, and not before anybody reads it.
    LaunchedEffect(legal) { app.launch { legal.refreshOnce() } }
    val content = legal.content
    val parts = remember(content, page) { legalParts(content, page) }
    val contents = parts.withIndex().filter { it.value.heading != null }
    val scope = rememberCoroutineScope()
    key(page) {
        val state = rememberLazyListState()
        Box(
            // What lies under it is not to be pressed through it.
            Modifier.fillMaxSize().background(Nocturne.canvas).pointerInput(Unit) { }.semantics { paneTitle = page.title }.windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                LinkButton("Back to Odyssey", onDone, Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp), icon = OdyIcons.back)
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state, contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp)) {
                    item("title") { Heading(page.title, Modifier.padding(bottom = 6.dp)) }
                    if (contents.size > 1) {
                        item("contents") {
                            Column(Modifier.padding(bottom = 8.dp)) {
                                for ((index, part) in contents) LinkButton(part.heading.orEmpty(), onClick = { scope.launch { state.animateScrollToItem(index + 2) } })
                            }
                        }
                    }
                    items(parts.size) { Part(parts[it], content.contactUrl) }
                    item("copyright") { Small(content.copyright, Modifier.padding(top = 24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun Part(part: LegalPart, contact: String) {
    Column(Modifier.fillMaxWidth()) {
        part.heading?.let { Text(it, style = OdyType.body(17, FontWeight.Medium), modifier = Modifier.padding(top = 20.dp, bottom = 6.dp).semantics { heading() }) }
        for (text in part.text) Paragraph(text, contact)
        for (item in part.items) {
            Column(Modifier.padding(vertical = 8.dp).semantics(mergeDescendants = true) { }) {
                Text(item.name, style = OdyType.body(15, FontWeight.Medium, Nocturne.textSecondary))
                item.kind?.let { Small(it) }
                for (text in item.text) Sub(text, Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
private fun Paragraph(text: String, contact: String) {
    val phone = LocalPhone.current
    val pieces = if (contact.isEmpty()) listOf(text) else text.split(contact)
    Text(
        buildAnnotatedString {
            for ((index, piece) in pieces.withIndex()) {
                if (index > 0) {
                    val look = TextLinkStyles(SpanStyle(color = Nocturne.accentTextStrong, textDecoration = TextDecoration.Underline))
                    withLink(LinkAnnotation.Clickable("contact", look) { phone.openPage(contact) }) { append(contact.removePrefix("https://")) }
                }
                append(piece)
            }
        },
        style = OdyType.body(15, color = Nocturne.textTertiary), modifier = Modifier.padding(bottom = 10.dp),
    )
}
