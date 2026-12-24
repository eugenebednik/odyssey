package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull

/** A stop of a day that is not this person's own to change: one sent as a link, or a trip's. */
data class SharedStopRow(
    val stop: TripStop,
    val index: Int,
    /** "12:51 – 1:36 PM" of a link, "2:21 PM" of a trip; null when the day has no times. */
    val time: String?,
    val state: State,
    val directions: String,
    /** It is the one in the card. */
    val shown: Boolean = false,
) {
    val number: Int get() = index + 1

    enum class State {
        Done, Next, Later;

        companion object {
            fun of(index: Int, next: Int?): State = when {
                next == null || index < next -> Done
                index == next -> Next
                else -> Later
            }
        }
    }
}

/**
 * A day someone sent, opened from its link. Read-only: nobody owns it, so nothing here can change
 * it. Its screen is up while [openId] is set.
 */
class PlanLinkModel(
    private val api: OdysseyApi,
    private val now: () -> Instant = Instant::now,
    private val deviceZone: () -> ZoneId = ZoneId::systemDefault,
) {
    sealed interface State {
        data object Loading : State
        data class Ready(val link: PlanLink) : State

        /** Expired, or never existed: the API answers both alike, and so does the app. */
        data object Gone : State

        /** Could not be asked, and why. [retry] asks again. */
        data class Failed(val text: String) : State
    }

    /** The one thing to do next. */
    sealed interface MainAction {
        val text: String

        data class Directions(override val text: String, val name: String, val url: String) : MainAction
        data class PlanOwn(override val text: String = "Plan a day of my own") : MainAction
    }

    var openId: String? by mutableStateOf(null)
        private set
    var state: State by mutableStateOf(State.Loading)
        private set

    /**
     * The time zone at the first stop. A link does not store one, and which stop is next is decided
     * by the clock there. Null = not known: the phone's clock stands in.
     */
    var zone: String? by mutableStateOf(null)
        private set
    private var clock: Instant by mutableStateOf(now())
    private var generation = 0

    /** The question about that zone, while it is under way. */
    private var asking: Job? = null

    val link: PlanLink? get() = (state as? State.Ready)?.link
    private val localNow: WallClock get() = WallClock.of(clock, zoneOrNull(zone) ?: deviceZone())

    /** The stop the day is at, or due at next; the first one before it begins. Null = it is over. */
    val nextIndex: Int? get() = link?.plan?.let { DayPlanning.nextStopIndex(it, localNow) }

    fun rows(format: TimeFormat): List<SharedStopRow> {
        val plan = link?.plan ?: return emptyList()
        return plan.stops.mapIndexed { index, stop ->
            SharedStopRow(
                stop = stop,
                index = index,
                time = when {
                    stop.arrive.isNullOrEmpty() -> null
                    stop.depart.isNullOrEmpty() -> Format.clock(stop.arrive, format)
                    else -> Format.clockRange(stop.arrive, stop.depart, format)
                },
                state = SharedStopRow.State.of(index, nextIndex),
                // From the stop before it; the first one from where the phone is.
                directions = Format.directionsUrl(
                    MapPlace(stop.coordinate), plan.mode ?: TravelMode.Walk, plan.stops.getOrNull(index - 1)?.let { MapPlace(it.coordinate) },
                ),
            )
        }
    }

    /** It is that day, by the clock at the place. */
    private fun isOn(plan: TripPlan): Boolean =
        plan.date != null && DayPlanning.minutesInto(plan.date, localNow) >= 0 && !DayPlanning.hasPassed(plan, localNow)

    /** On the day itself the way to the next stop; else a day of one's own. */
    val mainAction: MainAction
        get() {
            val plan = link?.plan?.takeIf(::isOn) ?: return MainAction.PlanOwn()
            val index = nextIndex ?: return MainAction.PlanOwn()
            val stop = plan.stops[index]
            return MainAction.Directions(
                "Directions to stop ${index + 1}", stop.name, Format.directionsUrl(MapPlace(stop.coordinate), plan.mode ?: TravelMode.Walk),
            )
        }

    suspend fun open(id: String) {
        openId = id
        load(id)
    }

    suspend fun retry() {
        load(openId ?: return)
    }

    fun close() {
        generation += 1
        openId = null
        zone = null
        state = State.Loading
    }

    /** The clock moves on. */
    fun tick() {
        clock = now()
    }

    private suspend fun load(id: String) {
        generation += 1
        val mine = generation
        state = State.Loading
        zone = null
        tick()
        val next = try {
            State.Ready(api.planLink(id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if ((error as? ApiError)?.status == 404) State.Gone else State.Failed(describeError(error))
        }
        // A link opened after this one, or a closed screen, wins over a late answer.
        if (mine != generation) return
        state = next
        askZone()
    }

    private suspend fun askZone() {
        val first = link?.plan?.stops?.firstOrNull() ?: return
        val mine = generation
        val request = Job()
        asking = request
        try {
            val known = api.context(first.coordinate, localNow.localTimeString).timeZone
            if (mine == generation && zoneOrNull(known) != null) zone = known
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Quietly: without it the phone's own clock is the best there is.
        } finally {
            request.complete()
        }
    }

    /** For a trip that is started around this day: waits for its clock, briefly, and asks again when it could not be told before. */
    suspend fun zoneReady() {
        if (zone != null) return
        withTimeoutOrNull(PlannerModel.ZONE_WAIT_MS) { asking?.takeIf { it.isActive }?.join() ?: askZone() }
    }
}
