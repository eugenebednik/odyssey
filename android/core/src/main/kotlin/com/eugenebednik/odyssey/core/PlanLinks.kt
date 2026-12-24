package com.eugenebednik.odyssey.core

import java.net.URI
import java.net.URISyntaxException
import java.time.ZoneId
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
            if (parts.size != 2) return null
            // Both are letters and digits. A mail or chat program may have taken the full stop behind the
            // link into it.
            val id = parts[1].takeWhile { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.ifEmpty { return null }
            return when (parts[0]) {
                "t" -> Trip(id)
                "p" -> Plan(id)
                else -> null
            }
        }
    }
}

/** What `POST /v1/plans/shared` answers: the link to hand out. */
@Serializable
data class CreatedPlanLink(val id: String, val shareUrl: String, val expiresAt: String) {
    /** The last day it works, by this phone's clock: "Jan 22". Null when it cannot be read. */
    fun lastDay(zone: ZoneId = ZoneId.systemDefault()): String? =
        InstantSerializer.parseIso8601(expiresAt)?.let { CalendarDay.monthDay(WallClock.of(it, zone).dateKey) }
}

/** A day somebody sent. Nothing in it says where they started. */
@Serializable
data class PlanLink(
    val id: String,
    val title: String,
    val shareUrl: String,
    val sharedAt: String? = null,
    val expiresAt: String,
    val plan: TripPlan,
) {
    /** "Wed, Dec 23, 12:51 – 5:20 PM"; the date alone when it was sent without times. Null without a date. */
    fun whenText(format: TimeFormat): String? {
        val date = plan.date ?: return null
        val from = plan.stops.firstOrNull()?.arrive
        val to = plan.stops.lastOrNull()?.depart
        val times = if (from.isNullOrEmpty() || to.isNullOrEmpty()) "" else ", ${Format.clockRange(from, to, format)}"
        return CalendarDay.text(date) + times
    }

    /** Under that: "4 stops, on foot." */
    val summary: String get() = "${Format.plural(plan.stops.size, "stop")}${plan.mode?.let { ", ${it.label.lowercase()}" } ?: ""}."
}
