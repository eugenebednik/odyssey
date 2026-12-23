package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Group trips on the phone: signing in, hosting, joining by link, and putting yourself on the
 * map for the others. The Kotlin twin of OdysseyKit's `TripModel`.
 *
 * Two behaviours here are promises the privacy policy makes out loud, not implementation
 * details: sharing runs only while Odyssey is on screen (the app calls [stopWatching] when it
 * leaves the screen), and switching it off erases the position on the server rather than merely
 * ceasing to send.
 *
 * The loops it runs (asking where everyone is, sending your own position, the first-fix
 * deadline) live in [scope], so a screen's lifecycle ends them and a test drives them on virtual
 * time. Location callbacks may arrive on any thread; they hop onto [scope] before touching state.
 */
class TripModel(
    private val api: ApiClient,
    private val watcher: LocationWatching,
    private val passes: TripPassStoring,
    private val leftTrips: LeftTripStoring,
    private val scope: CoroutineScope,
    /**
     * How long between asking where everyone is. Injectable only so a test can prove what the
     * loop does: whether an ended trip reaches the panel depends on the loop, not just on
     * [refresh].
     */
    private val refreshInterval: Duration = TripTiming.refresh,
) {
    var account: Account? by mutableStateOf(null)
        private set
    var trip: Trip? by mutableStateOf(null)
        private set
    var myTrips: List<Trip> by mutableStateOf(emptyList())
        private set
    var sharing: Boolean by mutableStateOf(false)
        private set

    /** Asked to share, but nothing has reached the server yet. */
    var awaitingFix: Boolean by mutableStateOf(false)
        private set
    var busy: Boolean by mutableStateOf(false)
        private set
    var error: String? by mutableStateOf(null)
        private set

    /**
     * What became of a trip that is no longer here, for the people who were in it.
     *
     * Kept apart from [error] because nothing failed: the request worked and the answer was that
     * the trip is over. It also has to outlive [close], since it is read after the map has
     * emptied rather than before.
     */
    var notice: String? by mutableStateOf(null)
        private set

    /**
     * This member's own way to where the group is going. Null for the host, who has their own
     * plan on screen, and null before anyone has shared one.
     */
    var route: MemberRoute? by mutableStateOf(null)
        private set
    var routing: Boolean by mutableStateOf(false)
        private set

    /**
     * The last trip left on this device, offered back as "Rejoin". Leaving is a decision about
     * today, not a door that locks behind you.
     */
    var left: LeftTrip? by mutableStateOf(leftTrips.left())
        private set

    /** Set when a share link was opened and we do not yet know what to call the person. */
    var joiningCode: String? by mutableStateOf(null)
        private set

    /**
     * A plan waiting on the sign-in that "Start a group trip from this" asked for. The trip
     * starts the moment sign-in succeeds, so nobody has to go back and find the button again.
     */
    var pendingPlan: PendingTripPlan? by mutableStateOf(null)
        private set

    /** Which sign-in buttons are worth showing at all. */
    var providers: List<String> by mutableStateOf(emptyList())
        private set

    /**
     * The panel is collapsed, but the trip is still open and still refreshing. These used to be
     * the same thing on the iPhone: "Hide" closed the trip, so everyone else's pins vanished off
     * the map, which is the opposite of what the button says it does.
     */
    var panelHidden: Boolean by mutableStateOf(false)
        private set

    /**
     * Sharing stopped because the device refused location. Kept apart from [error] so the screen
     * can offer the one thing that fixes it, which is Settings, not "Try again".
     */
    var sharingBlocked: Boolean by mutableStateOf(false)
        private set

    /**
     * The sign-in buttons could not be fetched: offline, or the API is down. Not the same as a
     * deployment with no sign-in at all, and the screen must not say that it is.
     */
    var providersUnavailable: Boolean by mutableStateOf(false)
        private set

    private var pass: String? = null
    private var watch: LocationWatch? = null
    private var refreshJob: Job? = null
    private var pingJob: Job? = null
    private var deadlineJob: Job? = null
    private var latest: Pair<Coordinate, Int?>? = null

    /** What the last failed [routeToStop] asked for (a null index is "wherever the group is") and said. */
    private data class FailedRoute(val stopIndex: Int?, val message: String)

    private var failedRoute: FailedRoute? by mutableStateOf(null)

    val isSignedIn: Boolean get() = account != null

    /** Everyone with something worth drawing. The map shows nothing for the rest. */
    val pins: List<TripMember> get() = trip?.pins ?: emptyList()
    val members: List<TripMember> get() = trip?.members ?: emptyList()

    // region Account

    suspend fun restore() {
        // The provider list comes with an anonymous session. A launch that starts signed in never
        // asks for one by itself, so it is asked for here: otherwise signing out would find the
        // list empty and the screen would say that signing in is not set up.
        reloadProviders()

        if (!api.isSignedIn) return
        try {
            account = api.me()
            loadMyTrips()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A stored token the server no longer honours simply means signed out.
            account = null
        }
    }

    suspend fun signIn(provider: String, idToken: String, name: String?) {
        guarded {
            account = api.signIn(provider, idToken, name)
            loadMyTrips()
        }
        val pending = pendingPlan
        if (isSignedIn && pending != null) {
            pendingPlan = null
            createAround(pending.title, pending.stops)
        }
    }

    /** "Start a group trip from this": now when signed in, otherwise straight after signing in. */
    suspend fun startTrip(title: String, stops: List<SharedPlanStop>) {
        if (isSignedIn) {
            pendingPlan = null
            createAround(title, stops)
        } else {
            pendingPlan = PendingTripPlan(title, stops)
        }
    }

    /**
     * The trip screen closed without signing in: the person changed their mind, and a trip they
     * did not ask for again must not appear the next time they sign in.
     */
    fun forgetPendingPlan() {
        pendingPlan = null
    }

    /**
     * A sign-in that never got as far as the API. A cancelled sheet is handled by the caller, but
     * a misconfigured client or a sheet that failed to open has to say something.
     */
    fun reportSignInProblem(message: String = "Could not sign in with Google. Try again.") {
        error = message
    }

    suspend fun signOut() {
        api.signOut()
        account = null
        pendingPlan = null
        myTrips = emptyList()
        // The buttons are about to be shown again: take what the client knows by now.
        reloadProviders()
    }

    /** Asks again which sign-in buttons to show. "Try again" after a launch with no connection. */
    suspend fun reloadProviders() {
        try {
            providers = api.loadSignInProviders()
            providersUnavailable = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            providersUnavailable = true
        }
    }

    suspend fun deleteAccount() {
        guarded {
            api.deleteAccount()
            stopWatching()
            account = null
            myTrips = emptyList()
            trip = null
            pass = null
            forgetRoute()
            // Said once, plainly, because the only other sign is that the buttons came back.
            notice = "Your account is deleted, with the trips you started and everyone's positions in them."
        }
    }

    private suspend fun loadMyTrips() {
        myTrips = try {
            api.myTrips()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    // endregion

    // region Hosting and joining

    suspend fun create(name: String) {
        guarded {
            val created = api.createTrip(name)
            adopt(created.trip, created.tripToken)
            loadMyTrips()
        }
    }

    /**
     * Starts a trip around a day plan: the thing most people actually want after planning one.
     *
     * Creating and attaching in one step rather than making someone start a trip, find it, and
     * then go back for the plan. The trip takes the plan's name, because "Museums · Mon 5 Oct" is
     * what the group is being invited to.
     */
    suspend fun createAround(title: String, stops: List<SharedPlanStop>) {
        guarded {
            val created = api.createTrip(title)
            adopt(created.trip, created.tripToken)
            update(api.sharePlan(created.trip.code, created.tripToken, title, stops))
            loadMyTrips()
        }
    }

    /**
     * Opening a share link, or reopening one of your own trips.
     *
     * A pass held on this device rejoins silently. Without one, someone signed in is rejoined
     * under their account name (the API hands a signed-in person their existing membership back),
     * so a host is never asked to join their own trip and a second device does not add a second
     * pin. Only a guest with no account has to say what to call them.
     */
    suspend fun open(code: String) {
        notice = null

        val existing = passes.pass(code)
        if (existing != null) {
            try {
                adopt(api.trip(code, existing), existing)
                return
            } catch (ended: ApiError.TripEnded) {
                // Ended means ended: there is nothing to rejoin, and trying would replace a clear
                // explanation with "that trip link is not valid any more".
                noteEnded(code)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                passes.setPass(null, code)
            }
        }

        val name = account?.displayName
        if (name != null) {
            join(code, name)
            return
        }

        joiningCode = code
    }

    /** "Not now" on an invite: nothing was joined, so there is nothing to undo. */
    fun cancelJoining() {
        joiningCode = null
    }

    suspend fun join(code: String, displayName: String) {
        guarded {
            val joined = api.joinTrip(code, displayName)
            adopt(joined.trip, joined.tripToken)
            joiningCode = null
        }
    }

    private fun adopt(next: Trip, token: String) {
        notice = null
        error = null
        forgetRoute()
        if (next.code == left?.code) remember(null)
        trip = next
        pass = token
        passes.setPass(token, next.code)
        sharing = next.you?.sharing ?: false
        startRefreshing()
    }

    suspend fun leave() {
        val code = trip?.code ?: return
        val held = pass ?: return
        val name = trip?.name ?: code
        guarded { api.leaveTrip(code, held) }
        passes.setPass(null, code)
        // Remembered so leaving is reversible from the app rather than only from whoever still
        // has the link. The row and the position are gone from the server either way.
        remember(LeftTrip(code, name))
        close()
    }

    /**
     * Back into a trip this device left. A fresh join: the old row and position went when they
     * left, so this is a new membership under the same name.
     */
    suspend fun rejoin(displayName: String) {
        val code = left?.code ?: return
        join(code, displayName)
        if (trip != null) remember(null)
    }

    fun forgetLeftTrip() {
        remember(null)
    }

    private fun remember(trip: LeftTrip?) {
        left = trip
        leftTrips.remember(trip)
    }

    suspend fun end() {
        val code = trip?.code ?: return
        val held = pass ?: return
        guarded { api.endTrip(code, held) }
        passes.setPass(null, code)
        close()
        loadMyTrips()
    }

    /**
     * You are on somebody else's trip: the planner is not yours, and the map should show your way
     * to the group rather than the host's loop.
     */
    val isMember: Boolean get() = trip != null && trip?.youAreHost == false

    val sharedStops: List<SharedPlanStop> get() = trip?.sharedPlan?.plan?.stops ?: emptyList()

    /**
     * Asks for your own way to where the group is going.
     *
     * [stopIndex] is what tapping a stop in the itinerary sends; without it the server reads the
     * plan's timetable, so three clients cannot each decide where the group is.
     */
    suspend fun routeToStop(stopIndex: Int? = null, origin: Coordinate?, mode: TravelMode, localTime: String) {
        val code = trip?.code ?: return
        val held = pass ?: return
        val plan = trip?.sharedPlan
        if (!isMember || plan == null || origin == null) {
            // Nowhere to go, or nowhere to route from. Not a failure: there is no plan, or the
            // device has not said where it is yet. Either way the old directions are over.
            forgetRoute()
            return
        }

        routing = true
        try {
            val answer = api.memberRoute(code, held, origin, mode, localTime, stopIndex)
            // The plan was taken off or swapped while this was on its way: it leads nowhere now.
            if (trip?.sharedPlan?.setAt != plan.setAt) return
            route = answer
            failedRoute = null
            error = null
        } catch (ended: ApiError.TripEnded) {
            noteEnded(code)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (trip?.sharedPlan?.setAt != plan.setAt) return
            // A route that failed is not worth throwing somebody out of a trip for: the stops are
            // still on the map and trying again is a tap away.
            error = describe(failure).also { failedRoute = FailedRoute(stopIndex, it) }
        } finally {
            routing = false
        }
    }

    /** The last [routeToStop] failed, its message is still up, and "Try again" can ask for the same stop. */
    val canRetryRoute: Boolean get() = failedRoute != null && failedRoute?.message == error

    /**
     * "Try again" after a failed [routeToStop]: the stop is the one that was asked for, everything
     * else is as it is now.
     */
    suspend fun retryRoute(origin: Coordinate?, mode: TravelMode, localTime: String) {
        val failed = failedRoute ?: return
        if (canRetryRoute) routeToStop(failed.stopIndex, origin, mode, localTime)
    }

    private fun forgetRoute() {
        // Not finding the way to a plan that is gone is no longer a problem either.
        if (canRetryRoute) error = null
        route = null
        failedRoute = null
    }

    /**
     * The trip as the server now has it. A way to the group belongs to one shared plan: when that
     * plan is taken off, or another takes its place, nobody may be sent along the old one.
     */
    private fun update(next: Trip) {
        if (next.sharedPlan?.setAt != trip?.sharedPlan?.setAt) forgetRoute()
        trip = next
    }

    /** The line to draw: their own way there, or a straight one when no geometry came back. */
    fun routePath(origin: Coordinate?): List<Coordinate> {
        val route = route ?: return emptyList()
        origin ?: return emptyList()
        val road = route.encodedPolyline?.let { Polyline.decode(it) } ?: emptyList()
        return if (road.size > 1) road else listOf(origin, route.stop.coordinate)
    }

    /** Hands the day plan to the group. One plan per trip, so this replaces whatever was there. */
    suspend fun sharePlan(title: String, stops: List<SharedPlanStop>) {
        val code = trip?.code ?: return
        val held = pass ?: return
        guarded { update(api.sharePlan(code, held, title, stops)) }
    }

    suspend fun unsharePlan() {
        val code = trip?.code ?: return
        val held = pass ?: return
        guarded { update(api.unsharePlan(code, held)) }
    }

    /** Collapses the panel. The trip stays open and the pins keep moving. */
    fun hidePanel() {
        panelHidden = true
    }

    fun showPanel() {
        panelHidden = false
        // Worth a request: the app may have been in the background with the refresh suspended.
        scope.launch { refresh() }
    }

    /**
     * Leaves the trip *view*: used when the trip is gone, or after leaving or ending it. This does
     * stop the pins, because there is no longer a trip to draw.
     */
    fun close() {
        stopWatching()
        refreshJob?.cancel()
        refreshJob = null
        trip = null
        pass = null
        forgetRoute()
        sharing = false
        panelHidden = false
    }

    // endregion

    // region Sharing where you are

    fun startSharing() {
        if (trip == null || pass == null || watch != null) return
        sharing = true
        awaitingFix = true
        error = null
        sharingBlocked = false

        watch = watcher.watch(
            onFix = { coordinate, accuracy ->
                scope.launch {
                    latest = coordinate to accuracy
                    // Send the first one at once: five seconds of nothing reads as broken.
                    if (awaitingFix) flush()
                }
            },
            onError = { failure ->
                scope.launch {
                    stopSharing()
                    // Turning location off for Odyssey is the usual reason, and the switch
                    // flicking back to off with no word said reads as a bug.
                    if (failure == LocationError.Denied) {
                        sharingBlocked = true
                        error = "Location access is off for Odyssey, so nothing was shared. " +
                            "Allow it in Settings, then switch this on again."
                    }
                }
            },
        )

        pingJob = scope.launch {
            while (isActive) {
                delay(TripTiming.ping)
                flush()
            }
        }

        deadlineJob = scope.launch {
            delay(TripTiming.firstFix)
            if (!awaitingFix) return@launch
            stopWatching()
            error = "Could not get a position from this device, so nothing was shared."
        }
    }

    private suspend fun flush() {
        val code = trip?.code ?: return
        val held = pass ?: return
        val (coordinate, accuracy) = latest ?: return
        try {
            update(api.putPosition(code, held, coordinate.lat, coordinate.lng, accuracy))
            awaitingFix = false
            deadlineJob?.cancel()
            deadlineJob = null
            clearBackgroundError()
        } catch (ended: ApiError.TripEnded) {
            noteEnded(code)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = describe(failure)
            backgroundError = error
        }
    }

    /** The message the background send last put up, which a later success may take down. */
    private var backgroundError: String? = null

    private fun clearBackgroundError() {
        if (error != null && error == backgroundError) error = null
        backgroundError = null
    }

    /** Withdrawing consent. The coordinates are erased on the server, not merely no longer sent. */
    suspend fun stopSharing() {
        val code = trip?.code
        val held = pass
        stopWatching()
        if (code == null || held == null) return
        try {
            update(api.stopSharing(code, held))
            error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = describe(failure)
        }
    }

    /**
     * Stops the device reporting without touching what the server holds. This is what leaving
     * the screen calls: closing Odyssey is not the same as withdrawing consent, and the position
     * already sent ages out by itself within a few minutes.
     */
    fun stopWatching() {
        watch?.stop()
        watch = null
        latest = null
        sharing = false
        awaitingFix = false
        pingJob?.cancel()
        pingJob = null
        deadlineJob?.cancel()
        deadlineJob = null
    }

    // endregion

    // region Seeing everyone else

    private fun startRefreshing() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            while (isActive) {
                delay(refreshInterval)
                refresh()
            }
        }
    }

    suspend fun refresh() {
        val code = trip?.code ?: return
        val held = pass ?: return
        try {
            update(api.trip(code, held))
            // A refresh that works clears the complaint of a background send that did not, and
            // only that one: a message about something the person did (no position found, a
            // failed share) stays until they act or dismiss it, not five seconds.
            clearBackgroundError()
        } catch (failure: ApiError) {
            if (failure is ApiError.TripEnded) {
                noteEnded(code)
                return
            }

            // Only a trip that is genuinely gone closes the view. A blip, a cold start, a 503 is
            // transient, and the next tick five seconds from now sorts it out: closing on any
            // failure threw someone out of a live trip and deleted the pass that would have let
            // them back in without rejoining. The web client learned this first.
            if (!isGone(failure)) return

            passes.setPass(null, code)
            close()
            // Last: closing takes down what was said about the route, which can be the same words.
            error = failure.userMessage
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Not an API answer at all: no signal about the trip, so nothing is closed.
        }
    }

    /**
     * The trip was ended while we were in it. Named, because "this trip has ended" on its own is
     * thin when someone is holding a phone that was showing a map a second ago.
     */
    private fun noteEnded(code: String) {
        val name = trip?.name
        notice = if (name != null) {
            "“$name” has ended. The host closed it, and everyone’s pins are gone."
        } else {
            "That trip has ended. The host closed it, and everyone’s pins are gone."
        }
        error = null
        passes.setPass(null, code)
        close()
        scope.launch { loadMyTrips() }
    }

    fun dismissNotice() {
        notice = null
    }

    // endregion

    // region Helpers

    private suspend fun guarded(run: suspend () -> Unit) {
        busy = true
        error = null
        try {
            run()
        } catch (ended: ApiError.TripEnded) {
            // Wherever it surfaces, an ended trip is news rather than a failed request.
            trip?.code?.let { noteEnded(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = describe(failure)
        } finally {
            busy = false
        }
    }

    private companion object {
        /** Whether an error means this trip no longer exists for us, as opposed to a bad moment. */
        fun isGone(error: ApiError): Boolean = when (error) {
            is ApiError.NotFound -> error.code == "trip_not_found"
            is ApiError.Unauthenticated -> true
            else -> false
        }

        fun describe(error: Exception): String =
            (error as? ApiError)?.userMessage ?: "Something went wrong. Try again."
    }

    // endregion
}
