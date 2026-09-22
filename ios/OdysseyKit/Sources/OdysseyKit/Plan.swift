import Foundation

// "Plan my day" — wire models for POST /v1/plans and /v1/plans/pdf, plus the pure helpers the
// plan view needs: polyline decoding, PDF file naming and display formatting.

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

/// A venue's `hours` exactly as the contract's request shows it (no display text).
public struct PlanStopHours: Codable, Sendable, Equatable {
    public var status: HoursStatus
    public var alwaysOpen: Bool
    public var today: [HoursWindow]

    public init(_ hours: Hours) {
        status = hours.status
        alwaysOpen = hours.alwaysOpen
        today = hours.today
    }
}

public struct PlanRequestStop: Codable, Sendable, Equatable {
    public var id: String
    public var name: String
    public var kind: String
    public var lat: Double
    public var lng: Double
    public var hours: PlanStopHours
    /// Passed through as received so the plan and the PDF can show where to go, why, and what
    /// to try. All optional; the stop echoes them back.
    public var address: String?
    public var knownFor: String?
    public var tryThis: [TryThis]?

    public init(venue: Venue) {
        id = venue.id
        name = venue.name
        kind = venue.kind
        lat = venue.location.lat
        lng = venue.location.lng
        hours = PlanStopHours(venue.hours)
        address = venue.address.map { String($0.prefix(240)) }
        knownFor = venue.knownFor.map { String($0.prefix(160)) }
        tryThis = venue.tryThis.isEmpty ? nil : Array(venue.tryThis.prefix(3))
    }
}

public struct PlanRequest: Codable, Sendable, Equatable {
    /// The traveller's real position: start and end of the loop.
    public var origin: PlanOrigin
    public var localTime: String
    public var mode: TravelMode
    /// Only affects clock times the server writes into notes; omitted = 24h.
    public var timeFormat: TimeFormat?
    public var stops: [PlanRequestStop]

    public init(origin: PlanOrigin, localTime: String, mode: TravelMode, timeFormat: TimeFormat? = nil, stops: [PlanRequestStop]) {
        self.origin = origin
        self.localTime = localTime
        self.mode = mode
        self.timeFormat = timeFormat
        self.stops = stops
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
    public var arrive: String
    public var depart: String
    public var waitMinutes: Int
    public var dwellMinutes: Int
    public var note: String
    public var warning: String?

    public init(
        id: String, order: Int, name: String, kind: String, location: Coordinate,
        address: String? = nil, knownFor: String? = nil, tryThis: [TryThis] = [], travelMinutes: Int,
        distanceMeters: Double, arrive: String, depart: String, waitMinutes: Int = 0, dwellMinutes: Int,
        note: String = "", warning: String? = nil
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
        /// `llm` when the model's order was kept, `optimizer` when it was corrected.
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
    public var headline: String
    public var mode: TravelMode
    public var date: String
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
        headline: String, mode: TravelMode, date: String, startTime: String, endTime: String, endsNextDay: Bool = false,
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

/// The decoded plan plus the exact JSON it came in, so the PDF export can send the plan back
/// "as received" — including fields this client does not model.
public struct PlanResult: Sendable, Equatable {
    public var plan: DayPlan
    public var rawJSON: Data

    public init(plan: DayPlan, rawJSON: Data) {
        self.plan = plan
        self.rawJSON = rawJSON
    }

    /// For fakes and previews: the raw JSON is this client's own encoding.
    public init(plan: DayPlan) {
        self.init(plan: plan, rawJSON: (try? JSONEncoder().encode(plan)) ?? Data("{}".utf8))
    }
}

public struct PlanPDF: Sendable, Equatable {
    public var data: Data
    public var filename: String

    public init(data: Data, filename: String) {
        self.data = data
        self.filename = filename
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

// MARK: - PDF file name

public enum PDFFilename {
    /// `odyssey-day-plan-2026-09-20.pdf`
    public static func fallback(date: String) -> String {
        let safe = date.filter { $0.isNumber || $0 == "-" }
        return "odyssey-day-plan-\(safe.isEmpty ? "export" : safe).pdf"
    }

    /// File name from a `Content-Disposition` header, sanitised for use in the temp directory:
    /// no path components, no control characters, always `.pdf`. `nil` when there is none.
    public static func parse(contentDisposition header: String?) -> String? {
        guard let header else { return nil }
        var plain: String?
        var extended: String?

        for part in header.split(separator: ";").dropFirst() {
            let pair = part.split(separator: "=", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces) }
            guard pair.count == 2 else { continue }
            let value = pair[1].trimmingCharacters(in: CharacterSet(charactersIn: "\""))
            switch pair[0].lowercased() {
            case "filename":
                plain = value
            case "filename*":
                // RFC 5987: charset'lang'percent-encoded
                let pieces = value.split(separator: "'", maxSplits: 2, omittingEmptySubsequences: false)
                extended = pieces.count == 3 ? String(pieces[2]).removingPercentEncoding : nil
            default:
                break
            }
        }
        return sanitise(extended ?? plain)
    }

    static func sanitise(_ name: String?) -> String? {
        guard let name else { return nil }
        // Keep only the last path component — never let a header pick the directory.
        let last = name.split(whereSeparator: { $0 == "/" || $0 == "\\" }).last.map(String.init) ?? ""
        let cleaned = String(last.unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) && $0 != ":" })
            .trimmingCharacters(in: CharacterSet(charactersIn: ". ").union(.whitespaces))
        guard !cleaned.isEmpty else { return nil }
        let stem = cleaned.lowercased().hasSuffix(".pdf") ? String(cleaned.dropLast(4)) : cleaned
        let trimmed = String(stem.prefix(80)).trimmingCharacters(in: CharacterSet(charactersIn: ". "))
        return trimmed.isEmpty ? nil : "\(trimmed).pdf"
    }
}

// MARK: - Display

/// Everything the plan view prints, in the chosen units.
public struct PlanPresentation: Sendable, Equatable {
    public struct Tile: Sendable, Equatable, Identifiable {
        public var label: String
        public var value: String
        public var caption: String?
        public var id: String { label }
    }

    public struct Stop: Sendable, Equatable, Identifiable {
        public var id: String
        public var indexText: String
        public var name: String
        public var kind: String
        /// Muted mono line above the card: `12 min · 950 m`.
        public var legText: String
        /// `10:12–11:42`
        public var timesText: String
        /// `1 h 30 min here`
        public var dwellText: String
        /// Muted line under the name; nil when the API sent none.
        public var address: String?
        /// `Known for …` / `Try …`, compact, nil when empty.
        public var knownForText: String?
        public var tryText: String?
        public var note: String
        public var warning: String?
        public var isFocused: Bool
    }

    public var headline: String
    public var tiles: [Tile]
    public var stops: [Stop]
    /// `14 min · 1.1 km · home by 15:35`
    public var returnText: String
    public var mode: TravelMode

    /// Waits this long get a client-built warning with the opening time in the user's format.
    public static let longWaitMinutes = 20

    public init(plan: DayPlan, unit: DistanceUnit, timeFormat: TimeFormat = .h24, focusedStopID: String? = nil) {
        func clock(_ text: String) -> String { Format.clock(text, timeFormat) }
        headline = plan.headline
        mode = plan.mode
        let end = plan.endsNextDay ? "\(clock(plan.endTime)) +1" : clock(plan.endTime)
        tiles = [
            Tile(label: "Start → back", value: "\(clock(plan.startTime)) → \(end)", caption: nil),
            Tile(label: "Total", value: Format.walk(minutes: plan.totalMinutes),
                 caption: plan.waitMinutes > 0 ? "\(Format.walk(minutes: plan.waitMinutes)) waiting" : "\(Format.walk(minutes: plan.visitMinutes)) visiting"),
            Tile(label: plan.mode == .walk ? "Walking" : "Driving", value: Format.walk(minutes: plan.travelMinutes), caption: nil),
            Tile(label: "Distance", value: Format.distance(meters: plan.distanceMeters, unit: unit), caption: nil),
        ]
        stops = plan.stops.enumerated().map { offset, stop in
            var warning = stop.warning?.isEmpty == false ? stop.warning : nil
            // The API's wait warning carries a 24-hour time; rebuild it in the user's format.
            if stop.waitMinutes >= Self.longWaitMinutes, let arrive = HoursLogic.minutes(stop.arrive) {
                let opens = Format.clock(minutes: arrive + stop.waitMinutes, timeFormat)
                warning = "Opens at \(opens) — about \(Format.walk(minutes: stop.waitMinutes)) to wait."
            }
            return Stop(
                id: stop.id,
                indexText: Format.index(stop.order > 0 ? stop.order : offset + 1),
                name: stop.name,
                kind: stop.kind,
                legText: "\(Format.walk(minutes: stop.travelMinutes)) · \(Format.distance(meters: stop.distanceMeters, unit: unit))",
                timesText: "\(clock(stop.arrive))–\(clock(stop.depart))",
                dwellText: "\(Format.walk(minutes: stop.dwellMinutes)) here",
                address: stop.address?.isEmpty == false ? stop.address : nil,
                knownForText: stop.knownFor?.isEmpty == false ? "Known for \(stop.knownFor!)" : nil,
                tryText: stop.tryThis.isEmpty ? nil : "Try \(stop.tryThis.map(\.name).joined(separator: " · "))",
                note: stop.note,
                warning: warning,
                isFocused: stop.id == focusedStopID
            )
        }
        returnText = "\(Format.walk(minutes: plan.returnLeg.travelMinutes)) · \(Format.distance(meters: plan.returnLeg.distanceMeters, unit: unit)) · home by \(clock(plan.returnLeg.arrive))"
    }
}
