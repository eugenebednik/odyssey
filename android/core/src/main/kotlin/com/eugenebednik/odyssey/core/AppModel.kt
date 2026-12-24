package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a trip is started around, or gets for another day. */
data class DayToSend(val title: String, val plan: TripPlan)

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
        lookInto = ::lookInto,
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
        // Left open, the Menu is looked at anew.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { if (planner.sheet == Sheet.Menu) trips.menuOpened() else trips.restore() }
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
            snapshotFlow { trips.hosted }.collect { trip -> planner.groupPlan = trip?.let { GroupPlan(it.sharedPlan?.plan, it.lastDay) } }
        }
        scope.launch { snapshotFlow { Triple(trips.trip?.code, trips.isOnScreen, trips.over) }.collect { followInTrip() } }
        // Its screen says so by itself, and the switch that was there a moment ago is gone.
        scope.launch { snapshotFlow { trips.isOnScreen && trips.over }.collect { if (it) planner.announce("The trip is over. Nobody is on the map any more.") } }
        // It shows whose account this is, and which trips they have.
        scope.launch { snapshotFlow { planner.sheet == Sheet.Menu }.collect { if (it) trips.menuOpened() } }
    }

    /** The one message strip. What is about the person's own day is not said over a sent day or a group trip. */
    val message: Message? get() = planner.message?.takeUnless { it.own && (links.openId != null || trips.viewing) }?.takeIf { it.holds() }

    /**
     * Seeing a trip is reason enough to know the way to it, but not to ask for the location: only where that is
     * allowed already. Once it is over, or its screen is closed, only a day that starts where they are needs it.
     */
    private fun followInTrip() {
        if (!onScreen) return
        if (trips.isOnScreen && !trips.over) {
            if (planner.permission == PermissionState.Granted) planner.follow()
        } else if (planner.place == null || planner.placeSource != PlaceSource.Device) {
            planner.unfollow()
        }
    }

    // endregion

    // region The people in a trip

    private var personId: String? by mutableStateOf(null)

    /** Whose sheet is open: what can be done when somebody should not be in the trip. Null = they have left. */
    val person: TripMember? get() = trips.members.firstOrNull { it.id == personId }

    fun openPerson(id: String) {
        personId = id
        if (person != null) planner.openSheet(Sheet.Person)
    }

    /** "Look", beside "Somebody reported Sam.": the trip, and what can be done about them. With null it is the day, which the trip shows. */
    private fun lookInto(code: String, id: String?) {
        planner.dismissMessage()
        links.close()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!trips.isOnScreen || trips.trip?.code != code) trips.open(code)
            // They may have gone somewhere else while it was opened.
            if (id != null && trips.isOnScreen && trips.trip?.code == code) openPerson(id)
        }
    }

    // endregion

    // region From a trip to the three steps

    /** For the group's next day, or for one of this person's own. Their old one goes when there is nothing left of it to do. */
    fun planAnotherDay() {
        val isNextDay = trips.awaitsNextDay
        val start = trips.nextDayStart
        trips.leaveView()
        if (planner.day != null && (planner.dayOver || planner.nextStop == null)) planner.clearDay()
        if (isNextDay && planner.day == null) planner.startAt(start)
    }

    // endregion

    // region From a day to a trip

    /** The day on screen as a group gets it, with the clock at its place: one that somebody sent, or this person's own. */
    val dayToSend: DayToSend?
        get() = when {
            links.openId != null -> links.link?.let { DayToSend(it.title, it.plan.copy(mode = it.plan.mode ?: TravelMode.Walk, timeZone = it.plan.timeZone ?: links.zone)) }
            else -> planner.day?.let { DayToSend(planner.dayTexts?.title.orEmpty(), DayPlanning.sharedDay(it.response, planner.dayZone)) }
        }

    private var waitsForClock: Boolean by mutableStateOf(false)

    /** A trip is being started, or a day is on its way to one. */
    val sendingDay: Boolean get() = waitsForClock || trips.busy

    /** Starts a trip around that day. True = it is there, and its screen is up. */
    suspend fun startTrip(name: String, lastDay: String): Boolean {
        val day = dayWithClock() ?: return false
        return trips.createAround(name, day.title, day.plan, lastDay.coerceIn(trips.lastDays(day.plan)))
    }

    /** Puts that day on the trip [code]. False = nothing was sent. What went wrong is in [TripModel.error]. */
    suspend fun sendDay(code: String): Boolean {
        val day = dayWithClock() ?: return false
        trips.sharePlan(day.title, day.plan, code)
        return true
    }

    /** "Send the new day to the group", on the steps. When it works, the trip says so. */
    suspend fun tellGroup() {
        if (sendingDay) return
        val code = trips.hosted?.code ?: return
        planner.dismissMessage()
        send(dayWithClock() ?: return, code)
    }

    /**
     * The trip has a screen of its own, so on the steps the strip says what went wrong, for as long as both that day
     * and that trip are there. "Try again" is about the two of them, whatever is open by then.
     */
    private suspend fun send(day: DayToSend, code: String) {
        val own = planner.day?.response
        trips.sharePlan(day.title, day.plan, code)
        val wrong = trips.error?.takeUnless { trips.viewing } ?: return
        val retry = {
            if (!sendingDay) {
                planner.dismissMessage()
                scope.launch(start = CoroutineStart.UNDISPATCHED) { send(day, code) }
            }
        }
        val canRetry = trips.canRetry
        trips.dismissError()
        planner.tell(
            Message(wrong, retry = retry.takeIf { canRetry }, seconds = if (canRetry) null else 10, own = true, holds = { planner.day?.response == own && trips.hosted?.code == code }),
        )
    }

    /** The end of the trip and the next stop are read by that clock on every phone, so it is worth a short wait. */
    private suspend fun dayWithClock(): DayToSend? {
        if (sendingDay || dayToSend == null) return null
        val link = links.openId
        waitsForClock = true
        try {
            if (link != null) links.zoneReady() else planner.dayZoneReady()
        } finally {
            waitsForClock = false
        }
        // Closed meanwhile: what is on screen now is another day.
        return dayToSend.takeIf { links.openId == link }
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

    /** One step back: what lies on top goes first. A trip that is left this way goes on, and is there again behind an invite. */
    fun back(): Boolean {
        when {
            planner.sheet != null -> return planner.back()
            links.openId != null -> links.close()
            trips.viewing -> trips.back()
            else -> return planner.back()
        }
        return true
    }

    // endregion

    /** What the map shows. Null = there is nothing to show, so no map is loaded. See [MapScene.of] for [compact]. */
    fun mapScene(compact: Boolean): MapScene? = when {
        links.openId != null -> links.link?.let { MapScene.of(it, links.nextIndex) }
        trips.viewing -> trips.mapScene.takeIf { trips.isOnScreen }
        else -> MapScene.of(planner, compact)
    }

    companion object {
        /** The clock on screen moves this often. */
        const val TICK_MS = 10_000L
    }
}
