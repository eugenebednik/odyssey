package com.eugenebednik.odyssey.ui

import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.eugenebednik.odyssey.RecordedServer
import com.eugenebednik.odyssey.core.ApiClient
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.DayStore
import com.eugenebednik.odyssey.core.InMemoryAccountTokenStore
import com.eugenebednik.odyssey.core.KnownTrip
import com.eugenebednik.odyssey.core.LeftTripStoring
import com.eugenebednik.odyssey.core.LegalContent
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.LegalStoring
import com.eugenebednik.odyssey.core.LocationError
import com.eugenebednik.odyssey.core.LocationProviding
import com.eugenebednik.odyssey.core.LocationWatch
import com.eugenebednik.odyssey.core.LocationWatching
import com.eugenebednik.odyssey.core.MemoryDayStore
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.Prefs
import com.eugenebednik.odyssey.core.PreferencesStoring
import com.eugenebednik.odyssey.core.StoredLegal
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TripPassStoring
import com.eugenebednik.odyssey.map.LocalGoogleMaps
import com.eugenebednik.odyssey.theme.Glows
import com.eugenebednik.odyssey.theme.OdysseyTheme
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** 12:40 in New York. */
val NOW: Instant = Instant.parse("2026-12-23T17:40:00Z")
val SOHO = Coordinate(40.7233, -74.0)

/** Writes down what the screens asked of the phone. */
class PhoneOnPaper : Phone {
    val asked = mutableListOf<String>()
    override fun openMaps(url: String) { asked += "maps $url" }
    override fun openPage(url: String) { asked += "page $url" }
    override fun openSettings() { asked += "settings" }
    override fun send(text: String) { asked += "send $text" }
    override fun signInWithGoogle() { asked += "sign in with Google" }
    override var signInProblem: String? by mutableStateOf(null)
    override var locationIsOff = false
    override var isTablet = false
}

/** A phone in SoHo. */
class PhoneLocation : LocationProviding, LocationWatching {
    var at: Coordinate? = SOHO
    override suspend fun currentLocation(): Coordinate = at ?: throw LocationError.Denied
    override fun watch(onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit): LocationWatch {
        at?.let { onFix(it, 12) } ?: onError(LocationError.Denied)
        return LocationWatch { }
    }
}

private class MemoryPrefs : PreferencesStoring {
    private var prefs = Prefs()
    override fun load() = prefs
    override fun save(prefs: Prefs) { this.prefs = prefs }
}

class MemoryTrips : TripPassStoring, LeftTripStoring {
    private val passes = mutableMapOf<String, String>()
    private var left: KnownTrip? = null
    private var known: List<KnownTrip> = emptyList()
    override fun pass(code: String) = passes[code]
    override fun setPass(pass: String?, code: String) { if (pass == null) passes -= code else passes[code] = pass }
    override fun all() = passes.toMap()
    override fun opened() = known
    override fun rememberOpened(trips: List<KnownTrip>) { known = trips }
    override fun clear() {
        passes.clear()
        known = emptyList()
    }
    override fun left() = left
    override fun remember(trip: KnownTrip?) { left = trip }
}

private object NoLegal : LegalStoring {
    override fun load(): StoredLegal? = null
    override fun save(content: LegalContent, etag: String?) = Unit
    override fun touch(etag: String?) = Unit
}

/**
 * The app as it is, on a phone that is not there: real screens and real models, the server's own
 * answers, and a clock that stands still at 12:40 in New York.
 */
class Screens(
    private val rule: ComposeTestRule, signedIn: Boolean = false, val dayStore: DayStore = MemoryDayStore(),
    /** What the phone keeps of its trips. The app opened again has the same. */
    val trips: MemoryTrips = MemoryTrips(), private val now: Instant = NOW,
) {
    val server = RecordedServer()
    val phone = PhoneOnPaper()
    val location = PhoneLocation()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val api = ApiClient("https://odyssey.example", server, { now }, InMemoryAccountTokenStore(if (signedIn) "account-session" else null))
    val app = AppModel(
        api = api, location = location, watcher = location, preferences = MemoryPrefs(), dayStore = dayStore, passes = trips, leftTrips = trips, scope = scope,
        locale = Locale.US, defaultTimeFormat = TimeFormat.H12, now = { now }, deviceZone = { ZoneId.of("America/New_York") },
    )
    val planner get() = app.planner
    val legal = LegalModel(api, NoLegal)
    var page: LegalPage? by mutableStateOf(null)

    fun show(permission: PermissionState = PermissionState.Granted): Screens {
        // "Remove animations": what moves for ever would never be done.
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        app.permissionChanged(permission)
        app.cameOnScreen()
        (rule as ComposeContentTestRule).setContent {
            OdysseyTheme {
                CompositionLocalProvider(LocalAppScope provides scope, LocalPhone provides phone, LocalGoogleMaps provides false) {
                    RootScreen(app, legal, page, onPage = { page = it }, onShareLocation = app.trips::startSharing)
                }
            }
        }
        settle()
        return this
    }

    /** As when the system closes it: whatever was going on stops. */
    fun close() = scope.cancel()

    /** Lets everything happen that was going to within this time. */
    fun settle(ms: Long = 1200) {
        rule.waitForIdle()
        // The models wait on the clock of the phone, the screens on the one of Compose.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    /** Written with ordinary spaces: a time has one where no line breaks. A field counts with its label. */
    private fun reads(text: String, substring: Boolean = false) = SemanticsMatcher("reads \"$text\"") { node ->
        val words = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
        words.map { it.replace('\u00A0', ' ').trimEnd() }.any { if (substring) text in it else it == text }
    }

    fun has(text: String, substring: Boolean = false) = rule.onAllNodes(reads(text, substring)).fetchSemanticsNodes().isNotEmpty()

    /** Not only there, but in sight: a list also holds what has been scrolled away. */
    fun sees(text: String): Boolean = rule.onAllNodes(reads(text)).let { all -> all.fetchSemanticsNodes().indices.any { all[it].isDisplayed() } }

    /** How far down it stands. */
    fun top(text: String): Float = rule.onAllNodes(reads(text)).fetchSemanticsNodes().first().boundsInRoot.top

    fun shows(vararg words: String) = words.forEach { check(has(it)) { "\"$it\" is not on screen" } }

    /** The thing with these words that can be pressed, on what lies on top; scrolled to first, where that is needed. */
    fun button(text: String): SemanticsNodeInteraction {
        val match = hasClickAction() and reads(text)
        if (rule.onAllNodes(match).fetchSemanticsNodes().isEmpty()) scrollTo(text)
        return rule.onAllNodes(match).onLast()
    }

    /** Whether a row is folded, as a screen reader says it. */
    fun stateOf(text: String): String? =
        rule.onAllNodes(reads(text)).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.StateDescription) }

    fun press(text: String) {
        val node = button(text)
        val _ = runCatching { node.performScrollTo() }
        node.performClick()
        settle()
    }

    fun scrollTo(text: String) {
        val lists = rule.onAllNodes(hasScrollToNodeAction())
        for (i in lists.fetchSemanticsNodes().indices) {
            val _ = runCatching { lists[i].performScrollToNode(reads(text)) }
        }
        settle(100)
    }

    private fun SemanticsNode.top(): SemanticsNode = generateSequence(this) { it.parent }.last()

    /** What glows: the one thing to press next. Under a sheet everything is dark, so then only the sheet counts. */
    fun glowing(): List<String> {
        // A halo can also lie around something that is no button, or inside one that says what it is by itself.
        val halos = rule.onAllNodes(SemanticsMatcher.keyIsDefined(Glows), useUnmergedTree = true).fetchSemanticsNodes().size
        val named = rule.onAllNodes(SemanticsMatcher.keyIsDefined(Glows) and hasClickAction()).fetchSemanticsNodes().size
        check(halos == named) { "$halos things glow, and only $named of them can be pressed" }
        val sheet = if (planner.sheet == null) null else rule.onAllNodes(reads("Close") and hasClickAction()).fetchSemanticsNodes().last().top().id
        return rule.onAllNodes(SemanticsMatcher.keyIsDefined(Glows)).fetchSemanticsNodes().filter { sheet == null || it.top().id == sheet }.map { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        }
    }

    fun search(words: String) {
        planner.search(words)
        settle()
    }

    /** The day of the recording: two museums and the market hall. */
    fun planDay() {
        search("museums")
        val museums = planner.current!!.venues
        planner.togglePick(museums[0])
        planner.togglePick(museums[1])
        search("lunch")
        planner.togglePick(planner.current!!.venues[0])
        settle()
        planner.openDay()
        settle()
    }
}
