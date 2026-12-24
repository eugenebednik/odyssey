import Foundation

// What the map shows, as data. The Google map and the placeholder draw the same scene, and a screen
// says what is in it without knowing which of the two is there.

public struct ScenePin: Sendable, Equatable, Identifiable {
    public var id: String
    public var at: Coordinate
    /// The number of its row or stop. A tick for a place picked from an earlier list.
    public var label: String
    public var name: String
    /// Read out after the name: "Open until 6 PM", "Stop 2".
    public var status: String
    /// Decides who keeps their number and their name when there is no room for all.
    public var rank: PinRank
    public var picked: Bool
    public var closed: Bool

    public init(id: String, at: Coordinate, label: String, name: String, status: String, rank: PinRank, picked: Bool, closed: Bool = false) {
        self.id = id
        self.at = at
        self.label = label
        self.name = name
        self.status = status
        self.rank = rank
        self.picked = picked
        self.closed = closed
    }
}

public struct ScenePerson: Sendable, Equatable, Identifiable {
    public var id: String
    public var at: Coordinate
    public var name: String

    public init(id: String, at: Coordinate, name: String) {
        self.id = id
        self.at = at
        self.name = name
    }
}

public struct MapScene: Sendable, Equatable {
    public struct Mark: Sendable, Equatable {
        /// "You" or "Start"
        public var label: String
        public var at: Coordinate

        public init(label: String, at: Coordinate) {
            self.label = label
            self.at = at
        }
    }

    public struct Ring: Sendable, Equatable {
        public var center: Coordinate
        public var meters: Double

        public init(center: Coordinate, meters: Double) {
            self.center = center
            self.meters = meters
        }
    }

    /// A new step of the person's own: the map fits what has to be in view, even after a pan.
    public var step: String
    /// Has to be in view.
    public var fit: [Coordinate] = []
    /// The row, stop or person that is open: opening one is a reason to move the map, closing it
    /// is not.
    public var focus: String?
    public var pins: [ScenePin] = []
    public var people: [ScenePerson] = []
    /// White dots. The first is the one the names keep clear of.
    public var marks: [Mark] = []
    public var ring: Ring?
    /// Something is being looked for: only now does the radar turn.
    public var searching = false
    /// The way of a day, or to the group.
    public var path: [Coordinate]?
    /// Not the way to go (yet): the straight line to an open row, or a day that is being measured.
    public var sketch = false

    public init(step: String) {
        self.step = step
    }

    /// Nearer than this, "You" and "Start" are the same spot.
    static let sameSpotMeters = 40.0
}

extension PlannerModel {
    /// What the map draws: the roads, or straight lines from stop to stop while there are none.
    public var path: [Coordinate]? {
        guard let day, screen == .day else { return nil }
        if draft == nil, let line = day.response.encodedPolyline, case let road = Polyline.decode(line), road.count >= 2 { return road }
        return [day.basis.place] + stopRows.map(\.stop.location) + [day.basis.place]
    }

    /// The planner's part of the map. Nil = no place is known, so there is no map (and none is
    /// loaded). `compact` = there is little room beside the sheet: of a day only the stop being
    /// changed is shown, with the one before and the one after it.
    public func mapScene(compact: Bool = false) -> MapScene? {
        guard let place, screen != .where else { return nil }
        if screen == .day, let day { return dayScene(day, compact: compact) }
        return listScene(place)
    }

    private func listScene(_ place: LocationResult) -> MapScene {
        let start = place.coordinate
        // "Say it" keeps the map clear, but for what is picked already.
        let all = rows
        let listed = screen == .pick && current?.state != .empty ? all : []
        let ids = Set(listed.map(\.id))
        let picked = (earlierRows + (listed.isEmpty ? all.filter(\.picked) : [])).filter { !ids.contains($0.id) }
        let pins = (listed + picked).map { row in
            ScenePin(
                id: row.id, at: row.venue.location, label: ids.contains(row.id) ? String(row.number) : "✓", name: row.venue.name,
                status: row.statusText, rank: row.open ? .open : row.picked ? .picked : row.canAdd ? .other : .closed,
                picked: row.picked, closed: !row.canAdd
            )
        }
        let open = pins.first { $0.id == openVenueID }
        let ring = MapScene.Ring(center: start, meters: reach.meters)
        // Not the statuses: a place that closes while somebody looks at the map moves nothing.
        var scene = MapScene(step: "\(screen) \(current?.id ?? 0) \(searching ? "busy" : current.map { "\($0.state)" } ?? "") \(start.lat) \(start.lng) \(ring.meters)")
        if let open {
            scene.fit = [start, open.at]
        } else if !listed.isEmpty, !searching {
            // What can be visited or is picked; all of it when that is nothing.
            let wanted = listed.filter { $0.picked || $0.canAdd }
            scene.fit = [start] + (wanted.isEmpty ? listed : wanted).map(\.venue.location)
        } else {
            let box = GeoBounds(center: start, radiusMeters: ring.meters)
            scene.fit = [box.southWest, box.northEast]
        }
        scene.focus = openVenueID
        scene.pins = pins
        scene.marks = marks(start, placeSource == .device ? "You" : "Start")
        scene.ring = ring
        scene.searching = searching
        scene.path = open.map { [start, $0.at] }
        scene.sketch = true
        return scene
    }

    private func dayScene(_ day: Day, compact: Bool) -> MapScene {
        let start = day.basis.place
        let stops = stopRows
        var scene = MapScene(step: (["day", "\(start.lat)", "\(start.lng)"] + stops.map(\.id)).joined(separator: " "))
        if compact, let index = stops.firstIndex(where: { $0.id == editStopID }) {
            scene.fit = [index - 1, index, index + 1].map { stops.indices.contains($0) ? stops[$0].stop.location : start }
        } else {
            scene.fit = [start] + stops.map(\.stop.location)
        }
        scene.focus = editStopID
        scene.pins = stops.map {
            ScenePin(
                id: $0.id, at: $0.stop.location, label: String($0.number), name: $0.stop.name, status: "Stop \($0.number)",
                rank: $0.open ? .open : .picked, picked: true
            )
        }
        scene.marks = marks(start, "Start")
        scene.path = path
        scene.sketch = dayWork != .none || draft != nil || dayChanged
        return scene
    }

    /// Where it starts and, once they have moved away from there, where the person is.
    private func marks(_ start: Coordinate, _ label: String) -> [MapScene.Mark] {
        // For a typed place the phone is not followed, so what is known of it may be old.
        guard placeSource == .device, let here, start.distance(to: here) >= MapScene.sameSpotMeters else {
            return [MapScene.Mark(label: label, at: start)]
        }
        return [MapScene.Mark(label: "Start", at: start), MapScene.Mark(label: "You", at: here)]
    }
}
