package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.eugenebednik.odyssey.core.LegalContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The four texts about Odyssey. */
@RunWith(RobolectricTestRunner::class)
class LegalPagesTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun eachTextIsAPageWithAWayBack() = with(Screens(compose)) {
        show()
        for (next in LegalPage.entries) {
            press("Menu")
            press(next.title)
            assertEquals(next, page)
            shows(next.title, "Back to Odyssey")
            assertFalse(has("Units and clock"))
            press("Back to Odyssey")
            assertNull(page)
            // Back where it was opened.
            shows("Units and clock")
            press("Close")
        }
    }

    @Test
    fun aNewerTextIsOnlyAskedForByWhoeverReadsIt() = with(Screens(compose)) {
        show()
        assertFalse("GET /v1/legal" in server.asked)
        page = LegalPage.Privacy
        settle()
        assertTrue("GET /v1/legal" in server.asked)
    }

    @Test
    fun theContentsNameEveryPart() {
        val content = LegalContent.bundled
        val privacy = legalParts(content, LegalPage.Privacy).map { it.heading }
        assertEquals("In short", privacy.first())
        assertEquals("Data and services", privacy.last())
        assertEquals(content.privacy.detail.map { it.heading }, privacy.drop(1).dropLast(1))
        val kept = legalParts(content, LegalPage.Cookies).last()
        assertEquals("What is kept, and for how long", kept.heading)
        // The day is on that list, as everything else that is kept.
        assertTrue(kept.items.any { "odyssey.day" in it.name })
        assertEquals(null, legalParts(content, LegalPage.How).single().heading)
    }
}
