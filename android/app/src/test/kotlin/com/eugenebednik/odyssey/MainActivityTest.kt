package com.eugenebednik.odyssey

import android.Manifest
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import com.eugenebednik.odyssey.core.LocationResult
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.WallClock
import com.eugenebednik.odyssey.services.dayFile
import com.eugenebednik.odyssey.ui.Screens
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val UPRIGHT = "w390dp-h844dp-port-xhdpi"
private const val SIDEWAYS = "w844dp-h390dp-land-xhdpi"

/** The app as Android starts it, with everything that is really behind it but a network. */
@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()

    /**
     * Android's own factory keeps the first application it meets, which in a real process is the only
     * one. Here every test has another, and its files would be looked for in the folder of the first.
     */
    @BeforeTest
    fun anotherApplication() {
        ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").apply { isAccessible = true }.set(null, null)
    }

    // Nothing answers there, so every request fails at once and none leaves this computer.
    @BeforeTest
    fun offline() {
        System.setProperty("http.proxyHost", "127.0.0.1")
        System.setProperty("http.proxyPort", "9")
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    @AfterTest
    fun online() {
        System.clearProperty("http.proxyHost")
        System.clearProperty("http.proxyPort")
    }

    private fun intent() = Intent(context, MainActivity::class.java)

    /** A real request ends on a thread of its own. */
    private fun until(text: String) {
        repeat(100) {
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            if (compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(50)
        }
        error("\"$text\" did not come on screen")
    }

    private fun press(text: String) {
        compose.onAllNodes(hasText(text)).onFirst().performClick()
        compose.waitForIdle()
    }

    @Test
    fun startsWithOneQuestionAndAsksThePhoneForNothing() {
        ActivityScenario.launch<MainActivity>(intent()).use { app ->
            until("What do you feel like doing?")
            app.onActivity { assertNull(shadowOf(it).lastRequestedPermission) }
            // Turned: the same, from the same models.
            app.recreate()
            until("What do you feel like doing?")
        }
    }

    @Test
    fun theLocationIsAskedForOnlyOnceSomethingIsLookedFor() {
        ActivityScenario.launch<MainActivity>(intent()).use { app ->
            until("Museums")
            press("Museums")
            until("Where should I look?")
            press("Use my location")
            app.onActivity {
                val asked = assertNotNull(shadowOf(it).lastRequestedPermission).requestedPermissions.toList()
                assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), asked)
            }
        }
    }

    private fun turn(app: ActivityScenario<MainActivity>, qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        app.recreate()
        compose.waitForIdle()
    }

    private val field get() = compose.onAllNodes(hasSetTextAction()).onLast()

    @Test
    @Config(qualifiers = UPRIGHT)
    fun whatIsTypedIsStillThereAfterThePhoneIsTurned() {
        ActivityScenario.launch<MainActivity>(intent()).use { app ->
            until("What do you feel like doing?")
            field.performTextInput("quiet museums")
            turn(app, SIDEWAYS)
            field.assertTextContains("quiet museums")
            turn(app, UPRIGHT)
            field.assertTextContains("quiet museums")
            // A place, on the screen that asks for one.
            press("Museums")
            until("Where should I look?")
            field.performTextInput("Alfama")
            turn(app, SIDEWAYS)
            field.assertTextContains("Alfama")
        }
    }

    @Test
    @Config(qualifiers = UPRIGHT)
    fun whatIsTypedInASheetIsStillThereAfterThePhoneIsTurned() {
        ActivityScenario.launch<MainActivity>(intent()).use { app ->
            until("What do you feel like doing?")
            app.onActivity {
                with(ViewModelProvider(it)[AppViewModel::class.java].app.planner) {
                    setPlace(LocationResult(lat = 40.7233, lng = -74.0, label = "SoHo · New York", city = "New York"))
                    openSheet(Sheet.Where)
                }
            }
            until("Now: SoHo, New York.")
            field.performTextInput("Alfama")
            turn(app, SIDEWAYS)
            until("Now: SoHo, New York.")
            field.assertTextContains("Alfama")
            turn(app, UPRIGHT)
            field.assertTextContains("Alfama")
        }
    }

    @Test
    fun theBarsOfThePhoneAreLightOnDarkWhateverItsTheme() {
        for (theme in listOf("notnight", "night")) {
            RuntimeEnvironment.setQualifiers(theme)
            ActivityScenario.launch<MainActivity>(intent()).use { app ->
                app.onActivity {
                    val bars = WindowCompat.getInsetsController(it.window, it.window.decorView)
                    assertFalse(bars.isAppearanceLightStatusBars, theme)
                    assertFalse(bars.isAppearanceLightNavigationBars, theme)
                }
            }
        }
    }

    @Test
    fun aLinkOpensWhatItIsAbout() {
        val link = Intent(Intent.ACTION_VIEW, "https://odyssey.eugenebednik.com/t/K7M2PQ4T".toUri(), context, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(link).use {
            until("I couldn't open this trip")
            until("Try again")
        }
    }

    @Test
    fun theDayIsThereAgainAfterTheSystemClosedTheApp() {
        // Planned in an app before this one. It is about today, as the kept day of the recording is long over.
        val store = dayFile(context)
        with(Screens(compose, dayStore = store)) {
            app.permissionChanged(PermissionState.Granted)
            app.cameOnScreen()
            settle()
            planDay()
            close()
        }
        val kept = assertNotNull(store.load())
        val today = WallClock.of(Instant.now(), ZoneId.of(kept.zone)).dateKey
        assertTrue(store.save(kept.copy(changedAt = Instant.now(), day = kept.day!!.let { it.copy(response = it.response.copy(date = today)) })))

        ActivityScenario.launch<MainActivity>(intent()).use { app ->
            until("Your day")
            until("Maritime Museum")
            app.recreate()
            until("Maritime Museum")
        }
    }

    @Test
    fun theWayAndTheInviteLeaveTheAppAsTheyShould() {
        ActivityScenario.launch<MainActivity>(intent()).use { app ->
            app.onActivity {
                it.openMaps("https://www.google.com/maps/dir/?api=1&destination=40.72,-74.0")
                assertEquals(Intent.ACTION_VIEW, shadowOf(it).nextStartedActivity.action)
                it.send("Join \"SoHo\" on Odyssey: https://odyssey.example/t/K7M2PQ4T")
                val menu = shadowOf(it).nextStartedActivity
                assertEquals(Intent.ACTION_CHOOSER, menu.action)
                @Suppress("DEPRECATION") val sent = menu.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                assertContains(assertNotNull(sent?.getStringExtra(Intent.EXTRA_TEXT)), "/t/K7M2PQ4T")
                it.openSettings()
                assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(it).nextStartedActivity.action)
            }
        }
    }
}
