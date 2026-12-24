import Foundation

// "Plan my day" — wire models for POST /v1/plans and its PDF, and the decoding of the route's line.

// MARK: - Request

public struct PlanOrigin: Codable, Sendable, Equatable {
    public var lat: Double
    public var lng: Double
    public var label: String?

    public init(lat: Double, lng: Double, label: String? = nil) {
        self.lat = lat
        self.lng = lng
        self.label = label
    }
}

/// Of a venue's hours only what a plan needs: `today` holds the windows of the date being planned.
public struct PlanStopHours: Codable, Sendable, Equatable {
    public var status: HoursStatus
    public var alwaysOpen: Bool
    public var today: [HoursWindow]

    public init(status: HoursStatus, alwaysOpen: Bool, today: [HoursWindow]) {
        self.status = status
        self.alwaysOpen = alwaysOpen
        self.today = today
    }
}

public struct PlanRequestStop: Codable, Sendable, Equatable {
    public var id: String
    public var name: String
    public var kind: String
    public var lat: Double
    public var lng: Double
    public var hours: PlanStopHours
    /// The stay the person chose, 15 to 480. Wins over the advice.
    public var dwellMinutes: Int?
    /// Passed through as received so the plan can show where to go, why, and what to try. All
    /// optional; the stop echoes them back.
    public var address: String?
    public var knownFor: String?
    public var tryThis: [TryThis]?

    /// A picked place as a plan is asked for with it, for the day and time `at`.
    public init(venue: Venue, at time: WallClock, dwellMinutes: Int? = nil) {
        id = venue.id
        name = String(venue.name.prefix(160))
        kind = String(venue.kind.prefix(80))
        lat = venue.location.lat
        lng = venue.location.lng
        let status: HoursStatus = switch HoursLogic.status(venue.hours, at: time).kind {
        case .open: .open
        case .soon: .closingSoon
        case .later, .closed: .closed
        case .unknown: .unknown
        }
        // The hours of the day being planned, which need not be the day that was searched for. Shut
        // on that day is shut, also for a place that is open around the clock on all others.
        let today = HoursLogic.windows(venue.hours, on: time.dateKey)
        hours = PlanStopHours(status: status, alwaysOpen: venue.hours.alwaysOpen && today?.isEmpty != true, today: today ?? [])
        self.dwellMinutes = dwellMinutes
        address = venue.address.map { String($0.prefix(240)) }
        knownFor = venue.knownFor.map { String($0.prefix(160)) }
        tryThis = Array(venue.tryThis.prefix(3))
    }
}

public struct PlanRequest: Codable, Sendable, Equatable {
    /// Where the day starts and ends.
    public var origin: PlanOrigin
    public var localTime: String
    public var mode: TravelMode
    /// The stops stay in the order given, and no model is asked. Omitted = false.
    public var keepOrder: Bool?
    /// Only affects clock times the server writes into its sentences; omitted = 24h.
    public var timeFormat: TimeFormat?
    /// 2 to 8 (1 to 8 with `keepOrder`), unique ids.
    public var stops: [PlanRequestStop]

    public init(
        origin: PlanOrigin, localTime: String, mode: TravelMode, keepOrder: Bool? = nil,
        timeFormat: TimeFormat? = nil, stops: [PlanRequestStop]
    ) {
        self.origin = origin
        self.localTime = localTime
        self.mode = mode
        self.keepOrder = keepOrder
        self.timeFormat = timeFormat
        self.stops = stops
    }
}

public struct PlanPdfRequest: Codable, Sendable, Equatable {
    public var units: UnitSystem
    public var timeFormat: TimeFormat?
    public var locationLabel: String
    public var plan: DayPlan

    public init(units: UnitSystem, timeFormat: TimeFormat? = nil, locationLabel: String, plan: DayPlan) {
        self.units = units
        self.timeFormat = timeFormat
        self.locationLabel = locationLabel
        self.plan = plan
    }
}

// MARK: - Response

public struct PlanStop: Codable, Sendable, Equatable, Identifiable {
    public var id: String
    public var order: Int
    public var name: String
    public var kind: String
    public var location: Coordinate
    /// Echoed back from the request (nullable).
    public var address: String?
    public var knownFor: String?
    public var tryThis: [TryThis]
    /// The leg TO this stop.
    public var travelMinutes: Int
    public var distanceMeters: Double
    /// When the visit starts. `waitMinutes` is already in it: never add the two.
    public var arrive: String
    public var depart: String
    /// At the door before it opens.
    public var waitMinutes: Int
    /// Already shortened when the place closes before the stay is over.
    public var dwellMinutes: Int
    /// The stay before it was shortened: the number to send back as `dwellMinutes`.
    public var intendedMinutes: Int
    /// "" for a day changed by hand: the note from before is kept, by `id`.
    public var note: String
    public var warning: String?

    public init(
        id: String, order: Int, name: String, kind: String, location: Coordinate,
        address: String? = nil, knownFor: String? = nil, tryThis: [TryThis] = [], travelMinutes: Int,
        distanceMeters: Double, arrive: String, depart: String, waitMinutes: Int = 0, dwellMinutes: Int,
        intendedMinutes: Int? = nil, note: String = "", warning: String? = nil
    ) {
        self.id = id
        self.order = order
        self.name = name
        self.kind = kind
        self.location = location
        self.address = address
        self.knownFor = knownFor
        self.tryThis = tryThis
        self.travelMinutes = travelMinutes
        self.distanceMeters = distanceMeters
        self.arrive = arrive
        self.depart = depart
        self.waitMinutes = waitMinutes
        self.dwellMinutes = dwellMinutes
        self.intendedMinutes = intendedMinutes ?? dwellMinutes
        self.note = note
        self.warning = warning
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        order = try container.decode(Int.self, forKey: .order)
        name = try container.decode(String.self, forKey: .name)
        kind = try container.decode(String.self, forKey: .kind)
        location = try container.decode(Coordinate.self, forKey: .location)
        address = try container.decodeIfPresent(String.self, forKey: .address)
        knownFor = try container.decodeIfPresent(String.self, forKey: .knownFor)
        tryThis = try container.decodeIfPresent([TryThis].self, forKey: .tryThis) ?? []
        travelMinutes = try container.decode(Int.self, forKey: .travelMinutes)
        distanceMeters = try container.decode(Double.self, forKey: .distanceMeters)
        arrive = try container.decode(String.self, forKey: .arrive)
        depart = try container.decode(String.self, forKey: .depart)
        waitMinutes = try container.decodeIfPresent(Int.self, forKey: .waitMinutes) ?? 0
        dwellMinutes = try container.decode(Int.self, forKey: .dwellMinutes)
        intendedMinutes = try container.decodeIfPresent(Int.self, forKey: .intendedMinutes) ?? dwellMinutes
        note = try container.decodeIfPresent(String.self, forKey: .note) ?? ""
        warning = try container.decodeIfPresent(String.self, forKey: .warning)
    }
}

public struct PlanReturnLeg: Codable, Sendable, Equatable {
    public var travelMinutes: Int
    public var distanceMeters: Double
    public var arrive: String

    public init(travelMinutes: Int, distanceMeters: Double, arrive: String) {
        self.travelMinutes = travelMinutes
        self.distanceMeters = distanceMeters
        self.arrive = arrive
    }
}

public struct PlanMeta: Codable, Sendable, Equatable {
    public struct Providers: Codable, Sendable, Equatable {
        public var llm: String?
        public var routing: String?
        /// `llm` when the model's order was kept, `optimizer` when it was corrected, `person` for
        /// a day changed by hand.
        public var orderedBy: String?

        public init(llm: String? = nil, routing: String? = nil, orderedBy: String? = nil) {
            self.llm = llm
            self.routing = routing
            self.orderedBy = orderedBy
        }
    }

    public var providers: Providers?

    public init(providers: Providers? = nil) {
        self.providers = providers
    }
}

public struct DayPlan: Codable, Sendable, Equatable {
    /// Nil for a day changed by hand.
    public var headline: String?
    public var mode: TravelMode
    public var date: String
    /// When to leave. It can be later than the time asked for, so comparing the two says nothing.
    public var startTime: String
    public var endTime: String
    public var endsNextDay: Bool
    public var totalMinutes: Int
    public var travelMinutes: Int
    public var visitMinutes: Int
    public var waitMinutes: Int
    public var distanceMeters: Double
    /// In visiting order.
    public var stops: [PlanStop]
    public var returnLeg: PlanReturnLeg
    /// Road geometry of the whole loop (Google encoded polyline, precision 5), or nil.
    public var encodedPolyline: String?
    public var meta: PlanMeta?

    public init(
        headline: String? = nil, mode: TravelMode, date: String, startTime: String, endTime: String, endsNextDay: Bool = false,
        totalMinutes: Int, travelMinutes: Int, visitMinutes: Int, waitMinutes: Int = 0, distanceMeters: Double,
        stops: [PlanStop], returnLeg: PlanReturnLeg, encodedPolyline: String? = nil, meta: PlanMeta? = nil
    ) {
        self.headline = headline
        self.mode = mode
        self.date = date
        self.startTime = startTime
        self.endTime = endTime
        self.endsNextDay = endsNextDay
        self.totalMinutes = totalMinutes
        self.travelMinutes = travelMinutes
        self.visitMinutes = visitMinutes
        self.waitMinutes = waitMinutes
        self.distanceMeters = distanceMeters
        self.stops = stops
        self.returnLeg = returnLeg
        self.encodedPolyline = encodedPolyline
        self.meta = meta
    }

    /// The loop on the map: the road geometry when there is one, otherwise straight segments
    /// origin → stops → origin.
    public func route(from origin: Coordinate) -> [Coordinate] {
        if let encodedPolyline, case let decoded = Polyline.decode(encodedPolyline), decoded.count >= 2 {
            return decoded
        }
        return [origin] + stops.map(\.location) + [origin]
    }
}

// MARK: - Polyline

public enum Polyline {
    /// Google's encoded polyline algorithm. Malformed tails are dropped rather than thrown on —
    /// a slightly short route beats no route.
    public static func decode(_ encoded: String, precision: Int = 5) -> [Coordinate] {
        let factor = pow(10, Double(precision))
        let bytes = Array(encoded.utf8)
        var index = 0
        var lat = 0, lng = 0
        var coordinates: [Coordinate] = []

        func nextDelta() -> Int? {
            var result = 0, shift = 0
            while index < bytes.count {
                let value = Int(bytes[index]) - 63
                index += 1
                guard value >= 0, shift < 60 else { return nil }
                result |= (value & 0x1F) << shift
                shift += 5
                if value < 0x20 {
                    return (result & 1) != 0 ? ~(result >> 1) : result >> 1
                }
            }
            return nil // ran out mid-number
        }

        while index < bytes.count {
            guard let dLat = nextDelta(), let dLng = nextDelta() else { break }
            lat += dLat
            lng += dLng
            let coordinate = Coordinate(lat: Double(lat) / factor, lng: Double(lng) / factor)
            guard abs(coordinate.lat) <= 90, abs(coordinate.lng) <= 180 else { break }
            coordinates.append(coordinate)
        }
        return coordinates
    }
}
