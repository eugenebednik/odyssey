package com.eugenebednik.odyssey.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.MapCameraCommand
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Trip

/**
 * Everything either map implementation needs, as one value, so Google Maps and the keyless
 * placeholder are driven identically.
 */
data class MapScene(
    val user: Coordinate?,
    val radiusMeters: Double,
    /** `2 km` / `1.2 mi`, in the chosen units: shown on the radar's edge. */
    val radiusLabel: String,
    val pins: List<Pin>,
    val members: List<Member> = emptyList(),
    /**
     * The planned loop (road geometry, or straight segments): drawn as the accent route while a
     * plan is shown. Empty otherwise: the route is then user → selected venue.
     */
    val planRoute: List<Coordinate> = emptyList(),
    /** Screen space under the top controls and the sheet, in dp; content is framed in what is left. */
    val padding: MapPadding,
    /** Latest programmatic camera move; acted on when [commandId] changes. */
    val command: MapCameraCommand?,
    val commandId: Int,
) {
    data class Pin(
        val id: String,
        /** The list index, or the visiting order while a plan is shown. */
        val indexText: String,
        val name: String,
        val coordinate: Coordinate,
        val isClosed: Boolean,
        val isSelected: Boolean,
        /** Ticked for "Plan my day" (or a stop of the shown plan): accent ring. */
        val isInDay: Boolean = false,
        /** A plan is shown and this venue is not part of it. */
        val isDimmed: Boolean = false,
    )

    /**
     * Another person in a group trip, where they are right now. Absent from the list entirely
     * when there is nothing worth drawing: not sharing, or gone quiet.
     */
    data class Member(
        val id: String,
        val name: String,
        val isHost: Boolean,
        val coordinate: Coordinate,
    )

    val selected: Pin? get() = pins.firstOrNull { it.isSelected }

    /** What the accent route connects: the planned loop, else user → selected venue. */
    val routeCoordinates: List<Coordinate>
        get() {
            if (planRoute.size >= 2) return planRoute
            val user = user ?: return emptyList()
            val selected = selected ?: return emptyList()
            return listOf(user, selected.coordinate)
        }

    companion object {
        /**
         * @param safe the system bars and cut-outs; only the top and bottom are used.
         * @param leadingInset landscape only: the sidebar covers this much of the map.
         * @param memberRoute a member's own way to the group. Drawn instead of the host's loop,
         *   which was built from the host's doorstep and traces a path this person is not on.
         * @param headingFor which stop they are heading for, so the map and the itinerary agree
         *   about "next".
         */
        fun of(
            model: PlannerModel,
            safe: PaddingValues,
            trip: Trip? = null,
            leadingInset: Dp = 0.dp,
            memberRoute: List<Coordinate> = emptyList(),
            headingFor: Int? = null,
        ): MapScene {
            val members = trip?.pins.orEmpty().mapNotNull { member ->
                val position = member.position ?: return@mapNotNull null
                Member(member.id, member.displayName, member.isHost, position.coordinate)
            }

            // A member has no venues of their own: they did not search for anything. What
            // belongs on their map is the plan the group agreed on, numbered the way the
            // itinerary is.
            val sharedStops = if (trip?.youAreHost == false) trip.sharedPlan?.plan?.stops.orEmpty() else emptyList()

            val pins: List<Pin>
            val planRoute: List<Coordinate>
            if (sharedStops.isEmpty()) {
                pins = model.venues.map {
                    Pin(
                        id = it.id, indexText = it.badgeText, name = it.venue.name, coordinate = it.venue.location,
                        isClosed = it.hours.isClosed, isSelected = it.isSelected,
                        isInDay = it.isInDay || it.planOrder != null, isDimmed = it.isDimmed,
                    )
                }
                planRoute = model.planRoute
            } else {
                pins = sharedStops.mapIndexed { index, stop ->
                    Pin(
                        id = "shared-$index", indexText = Format.index(index + 1), name = stop.name,
                        coordinate = stop.coordinate, isClosed = false, isSelected = headingFor == index,
                        isInDay = true, isDimmed = false,
                    )
                }
                planRoute = memberRoute
            }

            // The map is full-bleed, so the gesture-bar area counts as covered too.
            val top = safe.calculateTopPadding().value.toDouble()
            val bottom = safe.calculateBottomPadding().value.toDouble()
            val base = model.mapPadding
            val padding = when {
                // Landscape: the panel is beside the map, not over it, so the only vertical
                // obstructions are the system's own. Keeping the sheet's height here left the
                // radar riding high in the visible area with empty map beneath it.
                leadingInset > 0.dp -> MapPadding(top = top, bottom = bottom, leading = leadingInset.value.toDouble())
                model.hasLocation -> MapPadding(top = base.top, bottom = base.bottom + bottom)
                else -> MapPadding(top = top, bottom = bottom)
            }

            return MapScene(
                user = model.location?.coordinate,
                radiusMeters = model.radius.meters,
                radiusLabel = model.radius.displayText,
                pins = pins,
                members = members,
                planRoute = planRoute,
                padding = padding,
                command = model.camera.command,
                commandId = model.camera.commandId,
            )
        }
    }
}
