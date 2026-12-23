package com.eugenebednik.odyssey.core

// What the map shows, as data. The live Google map and the placeholder draw the same scene, and a
// screen says what is in it without knowing which of the two is there.

data class ScenePin(
    val id: String,
    val at: Coordinate,
    /** The number of its row or stop. A tick for a place picked from an earlier list. */
    val label: String,
    val name: String,
    /** Read out after the name: "Open until 6 PM", "Stop 2". */
    val status: String,
    /** Decides who keeps their number and their name when there is no room for all. */
    val rank: PinRank,
    val picked: Boolean,
    val closed: Boolean,
)

data class ScenePerson(val id: String, val name: String, val at: Coordinate)

/** A white dot: "You" or "Start". */
data class SceneMark(val label: String, val at: Coordinate)

data class SceneRing(val center: Coordinate, val meters: Double)

data class MapScene(
    /** A new step of the person's own: the map fits what has to be in view, even after a pan. */
    val step: String,
    /** Has to be in view. */
    val fit: List<Coordinate> = emptyList(),
    /** The row, stop or person that is open: opening one is a reason to move the map, closing it is not. */
    val focus: String? = null,
    val pins: List<ScenePin> = emptyList(),
    val people: List<ScenePerson> = emptyList(),
    /** The first is the one the names keep clear of. */
    val marks: List<SceneMark> = emptyList(),
    val ring: SceneRing? = null,
    /** Something is being looked for: only now does the radar turn. */
    val searching: Boolean = false,
    /** The way of a day, or to the group. */
    val path: List<Coordinate>? = null,
    /** Not the way to go (yet): the straight line to an open row, or a day that is being measured. */
    val sketch: Boolean = false,
) {
    companion object {
        /** Nearer than this, "You" and "Start" are the same spot. */
        private const val SAME_SPOT_METERS = 40.0

        /**
         * The planner's screens. Null = no place is known, so there is no map (and none is loaded).
         * [compact] = there is little room beside the sheet: of a day only the stop being changed is
         * shown, with the one before and the one after it.
         */
        fun of(planner: PlannerModel, compact: Boolean): MapScene? {
            val place = planner.place ?: return null
            if (planner.screen == Screen.Where) return null
            val day = planner.day.takeIf { planner.screen == Screen.Day }
            return if (day != null) ofDay(planner, day, compact) else ofList(planner, place)
        }

        private fun ofList(planner: PlannerModel, place: LocationResult): MapScene {
            val current = planner.current
            val screen = planner.screen
            // "Say it" keeps the map clear, but for what is picked already.
            val rows = if (screen == Screen.Pick && current?.state != Search.State.Empty) planner.rows else emptyList()
            val listed = rows.map { it.venue.id }.toSet()
            val picked = planner.earlierRows + if (rows.isEmpty()) planner.rows.filter { it.picked } else emptyList()
            val pins = (rows + picked.filter { it.venue.id !in listed }).map { row ->
                ScenePin(
                    id = row.venue.id,
                    at = row.venue.location,
                    label = if (row.venue.id in listed) row.number.toString() else "✓",
                    name = row.venue.name,
                    status = row.statusText,
                    rank = when {
                        row.open -> PinRank.Open
                        row.picked -> PinRank.Picked
                        row.canAdd -> PinRank.Other
                        else -> PinRank.Closed
                    },
                    picked = row.picked,
                    closed = !row.canAdd,
                )
            }
            val open = pins.firstOrNull { it.id == planner.openVenueId }
            val ring = SceneRing(place.coordinate, planner.reach.meters)
            return MapScene(
                // Not the statuses: a place that closes while somebody looks at the map moves nothing.
                step = listOf(screen, current?.id, if (planner.searching) "busy" else current?.state, place.coordinate, ring.meters).joinToString(" "),
                fit = when {
                    open != null -> listOf(place.coordinate, open.at)
                    rows.isNotEmpty() && !planner.searching -> planner.mapPoints
                    else -> GeoBounds.around(ring.center, ring.meters).let { listOf(it.southWest, it.northEast) }
                },
                focus = planner.openVenueId,
                pins = pins,
                marks = marks(planner, place.coordinate, if (planner.placeSource == PlaceSource.Device) "You" else "Start"),
                ring = ring,
                searching = planner.searching,
                path = open?.let { listOf(place.coordinate, it.at) },
                sketch = true,
            )
        }

        private fun ofDay(planner: PlannerModel, day: Day, compact: Boolean): MapScene {
            val start = day.basis.place
            val stops = planner.stopRows
            val index = stops.indexOfFirst { it.stop.id == planner.editStopId }
            val near = (index - 1..index + 1).map { stops.getOrNull(it)?.stop?.location ?: start }
            return MapScene(
                step = (listOf("day", start) + stops.map { it.stop.id }).joinToString(" "),
                fit = if (compact && index >= 0) near else planner.mapPoints,
                focus = planner.editStopId,
                pins = stops.map { row ->
                    ScenePin(
                        id = row.stop.id, at = row.stop.location, label = row.number.toString(), name = row.stop.name, status = "Stop ${row.number}",
                        rank = if (row.open) PinRank.Open else PinRank.Picked, picked = true, closed = false,
                    )
                },
                marks = marks(planner, start, "Start"),
                path = planner.path,
                sketch = planner.dayWork != DayWork.None || planner.draft != null || planner.dayChanged,
            )
        }

        /** Where it starts and, once they have moved away from there, where the person is. */
        private fun marks(planner: PlannerModel, start: Coordinate, label: String): List<SceneMark> {
            val here = planner.here
            // For a typed place the phone is not followed, so what is known of it may be old.
            if (planner.placeSource != PlaceSource.Device || here == null || Ground.meters(start, here) < SAME_SPOT_METERS) {
                return listOf(SceneMark(label, start))
            }
            return listOf(SceneMark("Start", start), SceneMark("You", here))
        }

        /** A day sent as a link: the stops, straight from one to the next. It does not say which roads, or where it starts. */
        fun of(link: PlanLink, nextIndex: Int?): MapScene? {
            val pins = link.plan.stops.mapIndexed { index, stop ->
                ScenePin(
                    id = "stop-$index", at = stop.coordinate, label = "${index + 1}", name = stop.name, status = "Stop ${index + 1}",
                    rank = if (index == nextIndex) PinRank.Open else PinRank.Picked, picked = true, closed = false,
                )
            }
            val points = pins.map { it.at }.ifEmpty { return null }
            return MapScene(step = "link ${link.id}", fit = points, pins = pins, path = points, sketch = true)
        }
    }
}
