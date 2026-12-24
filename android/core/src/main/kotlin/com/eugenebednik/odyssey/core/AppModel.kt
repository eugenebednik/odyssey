package com.eugenebednik.odyssey.core

import androidx.compose.runtime.snapshotFlow
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Everything the app's screens stand on, wired together: the planner, group trips, a day opened from
 * a link, and what happens as Odyssey comes onto the screen and leaves it.
 */
class AppModel<Api>(
    api: Api,
    location: LocationProviding,
    watcher: LocationWatching,
    preferences: PreferencesStoring,
    dayStore: DayStore,
    passes: TripPassStoring,
    leftTrips: LeftTripStoring,
    private val scope: CoroutineScope,
    locale: Locale = Locale.getDefault(),
    /** The phone's own 12- or 24-hour switch, which its language does not tell. */
    defaultTimeFormat: TimeFormat = TimeFormat.default(locale),
    now: () -> Instant = Instant::now,
    deviceZone: () -> ZoneId = ZoneId::systemDefault,
) where Api : OdysseyApi, Api : TripApi {
    val planner = PlannerModel(api, location, preferences, dayStore, scope, watcher, now, deviceZone, locale, defaultTimeFormat)
    val trips = TripModel(
        api, watcher, passes, leftTrips, scope,
        permission = { planner.permission },
        here = { planner.here },
        travelMode = { planner.mode },
        timeFormat = { planner.timeFormat },
        units = { planner.units },
        tell = planner::tell,
        forgetDay = planner::forgetDay,
        now = now,
        deviceZone = deviceZone,
    )
    val links = PlanLinkModel(api, now, deviceZone)

    private var ticking: Job? = null
    private var onScreen = false

    // region On screen and off

    /**
     * Each time the app comes to the front (`onStart`), after [permissionChanged]. The first time
     * also begins: what is kept on this phone is read. Who is signed in is asked until it is known: the
     * first time there may have been no connection. It opens no trip and shares nothing.
     */
    fun cameOnScreen() {
        if (onScreen) return
        onScreen = true
        val first = !planner.ready
        if (first) trips.begin()
        planner.start()
        if (first) listen()
        planner.backOnScreen()
        ticking = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            while (true) {
                planner.tick()
                trips.tick()
                links.tick()
                delay(TICK_MS)
            }
        }
        followInTrip()
        scope.launch(start = CoroutineStart.UNDISPATCHED) { trips.backOnScreen() }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { trips.restore() }
    }

    /**
     * The app went to the background (`onStop`, but not while the phone is only being turned). From
     * here on its location is not used, by anything.
     */
    fun leftScreen() {
        if (!onScreen) return
        onScreen = false
        ticking?.cancel()
        planner.offScreen()
        trips.offScreen()
    }

    /**
     * Whether the location may be used. To be told before the first [cameOnScreen], after the phone's
     * own question, and whenever the app comes to the front: it can have been changed in Settings.
     */
    fun permissionChanged(state: PermissionState) {
        if (state == planner.permission) return
        planner.permissionChanged(state)
        trips.permissionChanged(state)
        followInTrip()
    }

    private fun listen() {
        // The way to the group is measured from where they are, so it cannot be asked for until they
        // are somewhere; and again once they are somewhere else.
        scope.launch { snapshotFlow { planner.here }.collect { trips.keepRoute() } }
        scope.launch {
            // What the group sees, for "Send the new day to the group". Only the host is asked to.
            snapshotFlow { trips.hosted }.collect { trip -> planner.groupPlan = trip?.let { GroupPlan(it.sharedPlan?.plan) } }
        }
        scope.launch { snapshotFlow { trips.trip to trips.viewing }.collect { followInTrip() } }
        // Its screen says so by itself, and the switch that was there a moment ago is gone.
        scope.launch { snapshotFlow { trips.viewing && trips.over }.collect { if (it) planner.announce("The trip is over. Nobody is on the map any more.") } }
        // It shows whose account this is, and which trips they have.
        scope.launch { snapshotFlow { planner.sheet == Sheet.Menu }.collect { if (it) trips.restore() } }
    }

    /** The one message strip. What is about the person's own day is not said over a sent day or a group trip. */
    val message: Message? get() = planner.message?.takeUnless { it.own && (links.openId != null || trips.viewing) }

    /** Seeing a trip is reason enough to know the way to it, but not to ask for the location: only where that is allowed already. */
    private fun followInTrip() {
        if (onScreen && trips.trip != null && trips.viewing && planner.permission == PermissionState.Granted) planner.follow()
    }

    // endregion

    // region From a trip to the three steps

    /** For the group's next day, or for one of this person's own. Their old one goes when there is nothing left of it to do. */
    fun planAnotherDay() {
        trips.leaveView()
        if (planner.day != null && (planner.dayOver || planner.nextStop == null)) planner.clearDay()
    }

    // endregion

    // region Links

    /** A tapped link. False = it is none of ours. */
    fun open(url: String): Boolean {
        val link = AppLink.parse(url) ?: return false
        planner.closeSheet()
        when (link) {
            is AppLink.Trip -> {
                links.close()
                scope.launch(start = CoroutineStart.UNDISPATCHED) { trips.open(link.code) }
            }
            is AppLink.Plan -> {
                trips.leaveView()
                scope.launch(start = CoroutineStart.UNDISPATCHED) { links.open(link.id) }
            }
        }
        return true
    }

    // endregion

    // region Back

    /** Whether [back] would do anything. False = it is Android's, and leaves the app. */
    val canGoBack: Boolean get() = planner.sheet != null || links.openId != null || trips.viewing || planner.canGoBack

    /** One step back: what lies on top goes first. A trip that is left this way goes on. */
    fun back(): Boolean {
        when {
            planner.sheet != null -> return planner.back()
            links.openId != null -> links.close()
            trips.viewing -> trips.leaveView()
            else -> return planner.back()
        }
        return true
    }

    // endregion

    /** What the map shows. Null = there is nothing to show, so no map is loaded. See [MapScene.of] for [compact]. */
    fun mapScene(compact: Boolean): MapScene? = when {
        links.openId != null -> links.link?.let { MapScene.of(it, links.nextIndex) }
        trips.viewing -> trips.mapScene
        else -> MapScene.of(planner, compact)
    }

    companion object {
        /** The clock on screen moves this often. */
        const val TICK_MS = 10_000L
    }
}
