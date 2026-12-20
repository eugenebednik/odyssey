package com.eugenebednik.odyssey.core

import java.net.URI
import java.net.URISyntaxException
import kotlinx.serialization.Serializable

// A day plan sent as a link: https://odyssey.eugenebednik.com/p/{id}. See "Shared plans" and
// "Links" in docs/api-contract.md. Pressing Share is the request to keep the plan; it lasts 30
// days, needs no account, and never says where the person sharing it started.

/**
 * What a tapped link asks the app to open. Both https links (through App Links) and the
 * odyssey:// scheme arrive here, so both are read.
 */
sealed interface AppLink {
    data class Trip(val code: String) : AppLink
    data class Plan(val id: String) : AppLink

    companion object {
        fun parse(url: String): AppLink? {
            val uri = try {
                URI(url.trim())
            } catch (_: URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            val parts = (uri.path ?: "").split("/").filter { it.isNotEmpty() }.toMutableList()
            // odyssey://t/CODE puts "t" in the host and the code in the path.
            val host = uri.host
            if (scheme == "odyssey" && !host.isNullOrEmpty()) {
                parts.add(0, host)
            } else if (scheme != "https" && scheme != "http") {
                return null
            }
            if (parts.size != 2 || parts[1].isEmpty()) return null
            return when (parts[0]) {
                "t" -> Trip(parts[1])
                "p" -> Plan(parts[1])
                else -> null
            }
        }
    }
}

/**
 * One stop of a plan someone sent. Only what someone receiving the plan needs: there is no
 * origin and no route here on purpose, because a plan is a loop from where its maker stood and
 * either would say where that was.
 */
@Serializable
data class PlanLinkStop(
    val name: String,
    val kind: String? = null,
    val lat: Double,
    val lng: Double,
    /** "HH:MM". Absent when the plan was shared without a timetable. */
    val arrive: String? = null,
    val depart: String? = null,
) {
    /**
     * Google Maps directions from wherever the phone is now: no origin is sent, so the maps app
     * uses its own idea of "here" and the link never carries the sharer's.
     */
    fun directionsUrl(mode: TravelMode?): String = "https://www.google.com/maps/dir/?" + Url.query(
        listOf(
            "api" to "1",
            "destination" to "$lat,$lng",
            "travelmode" to (mode ?: TravelMode.Walk).googleMapsValue,
        ),
    )

    /** "10:00–11:15", or just the arrival when there is no departure, or nothing. */
    fun timesText(format: TimeFormat): String {
        if (arrive.isNullOrEmpty()) return ""
        if (depart.isNullOrEmpty()) return Format.clock(arrive, format)
        return "${Format.clock(arrive, format)}–${Format.clock(depart, format)}"
    }
}

@Serializable
data class PlanLinkPlan(
    val date: String? = null,
    val mode: TravelMode? = null,
    val stops: List<PlanLinkStop>,
) {
    /** The parts of a day plan that go into its link. */
    constructor(plan: DayPlan) : this(
        date = plan.date,
        mode = plan.mode,
        stops = plan.stops.map {
            PlanLinkStop(it.name, it.kind, it.location.lat, it.location.lng, it.arrive, it.depart)
        },
    )
}

/** What `POST /v1/plans/shared` answers: the link to hand out. */
@Serializable
data class CreatedPlanLink(val id: String, val shareUrl: String, val expiresAt: String)

@Serializable
data class PlanLink(
    val id: String,
    val title: String,
    val shareUrl: String,
    val sharedAt: String? = null,
    val expiresAt: String,
    val plan: PlanLinkPlan,
) {
    /** "Walking · 4 stops", with the day added when the title does not already say it. */
    val summary: String
        get() {
            val parts = mutableListOf<String>()
            plan.mode?.let { parts += if (it == TravelMode.Drive) "Driving" else "Walking" }
            parts += if (plan.stops.size == 1) "1 stop" else "${plan.stops.size} stops"
            plan.date?.let { date ->
                val day = Format.planDate(date)
                if (day.isNotEmpty() && !title.contains(day)) parts += day
            }
            return parts.joinToString(" · ")
        }

    /** The last day the link works, as a date: "Tue 19 Jan". */
    val expiresText: String get() = Format.planDate(expiresAt.take(10))

    /** The plan as a group trip holds one, for "Start a group trip from this". */
    val tripStops: List<SharedPlanStop>
        get() = plan.stops.map { SharedPlanStop(it.name, it.lat, it.lng, it.arrive, it.depart) }
}
