package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.services.dayFile
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The day that is kept on this phone, through the file it is really kept in: the system closes the
 * app, and a new one, which knows nothing but that file, has the day again.
 */
@RunWith(RobolectricTestRunner::class)
class KeptDayTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()
    private val file get() = File(context.noBackupFilesDir, "odyssey.day")

    /** Another app, before this one: it plans the day of the recording, and is gone. */
    private fun planAndClose(picksOnly: Boolean = false) {
        val before = Screens(compose, dayStore = dayFile(context))
        before.app.permissionChanged(PermissionState.Granted)
        before.app.cameOnScreen()
        before.settle()
        if (picksOnly) {
            before.search("museums")
            before.planner.togglePick(before.planner.current!!.venues[0])
            before.settle()
        } else {
            before.planDay()
        }
        before.app.leftScreen()
        before.close()
    }

    @Test
    fun theDayIsThereAgainAfterTheSystemClosedTheApp() {
        planAndClose()
        assertTrue(file.exists())
        with(Screens(compose, dayStore = dayFile(context))) {
            show()
            assertEquals(Screen.Day, planner.screen)
            shows("Your day", "Leave SoHo at 12:40 PM", "Maritime Museum")
            // It is only read: no question about the location, no search and no planning.
            assertFalse(server.asked.any { "venues" in it || "plans" in it || "locations" in it })
            scrollTo("Clear my day")
            shows("Kept on this phone until Dec 24.", "Clear my day")
            assertTrue(app.back())
            settle()
            assertEquals(Screen.Say, planner.screen)
            assertFalse(app.canGoBack)
        }
    }

    @Test
    fun placesWithoutADayAreStillInTheDay() {
        planAndClose(picksOnly = true)
        with(Screens(compose, dayStore = dayFile(context))) {
            show()
            assertEquals(Screen.Say, planner.screen)
            shows("Your place stays in your day.")
        }
    }

    @Test
    fun clearingTheDayDeletesTheFile() {
        planAndClose()
        with(Screens(compose, dayStore = dayFile(context))) {
            show()
            press("Clear my day")
            shows("Your day is cleared.", "What do you feel like doing?")
            assertFalse(file.exists())
            assertNull(planner.day)
            press("Undo")
            assertNotNull(planner.day)
            assertTrue(file.exists())
        }
    }

    @Test
    fun theFileHoldsNoWordsOfASearch() {
        planAndClose()
        val kept = file.readText()
        assertTrue("Maritime Museum" in kept)
        assertFalse("lunch" in kept)
        // In the list, and not picked.
        assertFalse("Museum of Design" in kept)
    }

    @Test
    fun aFileThatDoesNotFitIsNone() {
        file.parentFile!!.mkdirs()
        file.writeText("""{"version":1,"picks":"none"}""")
        with(Screens(compose, dayStore = dayFile(context))) {
            show()
            shows("What do you feel like doing?")
            assertFalse(has("Clear my day"))
            assertFalse(file.exists())
        }
    }
}
