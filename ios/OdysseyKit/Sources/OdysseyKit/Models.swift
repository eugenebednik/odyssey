import Foundation

// Wire models for docs/api-contract.md (v1). Keep these in lockstep with that file.

public struct Coordinate: Codable, Sendable, Hashable {
    public var lat: Double
    public var lng: Double

    public init(lat: Double, lng: Double) {
        self.lat = lat
        self.lng = lng
    }
}

// MARK: - Session

public enum ClientKind: String, Codable, Sendable {
    case web, ios
}

public struct SessionRequest: Codable, Sendable, Equatable {
    public var client: ClientKind

    public init(client: ClientKind = .ios) {
        self.client = client
    }
}

public struct Session: Codable, Sendable, Equatable {
    public var token: String
    public var tokenType: String
    public var expiresAt: Date
    /// Which sign-in providers this deployment can use. Describes the deployment, not the
    /// caller — Sign in with Apple needs a paid developer enrolment, so it may legitimately
    /// be absent, and a button that can only fail should not be offered.
    public var signInProviders: [String]

    public init(token: String, tokenType: String = "Bearer", expiresAt: Date, signInProviders: [String] = []) {
        self.token = token
        self.tokenType = tokenType
        self.expiresAt = expiresAt
        self.signInProviders = signInProviders
    }

    /// An installed app can meet an older API that predates this field, so its absence means
    /// "we were not told", not a broken response.
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        token = try container.decode(String.self, forKey: .token)
        tokenType = try container.decodeIfPresent(String.self, forKey: .tokenType) ?? "Bearer"
        expiresAt = try container.decode(Date.self, forKey: .expiresAt)
        signInProviders = try container.decodeIfPresent([String].self, forKey: .signInProviders) ?? []
    }

    enum CodingKeys: String, CodingKey {
        case token, tokenType, expiresAt, signInProviders
    }
}

// MARK: - Locations

public struct LocationResult: Codable, Sendable, Hashable {
    public var label: String
    /// The town / city part of the label; `null` when the place could not be named.
    public var city: String?
    /// Which one it is ("Illinois, United States"), when a search finds more than one.
    public var detail: String?
    public var lat: Double
    public var lng: Double

    public init(label: String, city: String? = nil, detail: String? = nil, lat: Double, lng: Double) {
        self.label = label
        self.city = city
        self.detail = detail
        self.lat = lat
        self.lng = lng
    }

    public var coordinate: Coordinate { Coordinate(lat: lat, lng: lng) }
}

public struct LocationSearchRequest: Codable, Sendable, Equatable {
    public var query: String

    public init(query: String) {
        self.query = query
    }
}

public struct LocationSearchResponse: Codable, Sendable, Equatable {
    public var results: [LocationResult]

    public init(results: [LocationResult]) {
        self.results = results
    }
}

public struct ReverseGeocodeResponse: Codable, Sendable, Equatable {
    public var location: LocationResult

    public init(location: LocationResult) {
        self.location = location
    }
}

// MARK: - Context (weather / daylight tiles)

public struct ContextRequest: Codable, Sendable, Equatable {
    public var location: Coordinate
    public var localTime: String

    public init(location: Coordinate, localTime: String) {
        self.location = location
        self.localTime = localTime
    }
}

public struct Weather: Codable, Sendable, Equatable {
    public var temperatureC: Double
    public var temperatureF: Double
    public var condition: String

    public init(temperatureC: Double, temperatureF: Double, condition: String) {
        self.temperatureC = temperatureC
        self.temperatureF = temperatureF
        self.condition = condition
    }
}

public struct Daylight: Codable, Sendable, Equatable {
    public var sunrise: String
    public var sunset: String
    public var remainingMinutes: Int

    public init(sunrise: String, sunset: String, remainingMinutes: Int) {
        self.sunrise = sunrise
        self.sunset = sunset
        self.remainingMinutes = remainingMinutes
    }
}

public struct ContextResponse: Codable, Sendable, Equatable {
    public var weather: Weather?
    public var daylight: Daylight?
    public var timeZone: String?

    public init(weather: Weather? = nil, daylight: Daylight? = nil, timeZone: String? = nil) {
        self.weather = weather
        self.daylight = daylight
        self.timeZone = timeZone
    }
}

// MARK: - Venue search

public struct SearchLocation: Codable, Sendable, Equatable {
    public var lat: Double
    public var lng: Double
    public var label: String?

    public init(lat: Double, lng: Double, label: String? = nil) {
        self.lat = lat
        self.lng = lng
        self.label = label
    }
}

public struct VenueSearchRequest: Codable, Sendable, Equatable {
    public var location: SearchLocation
    public var localTime: String
    public var radius: Radius
    public var query: String
    public var limit: Int?
    /// Only affects clock times the server writes into `summary` and `blurb`; omitted = 24h.
    public var timeFormat: TimeFormat?

    public init(location: SearchLocation, localTime: String, radius: Radius, query: String, limit: Int? = nil, timeFormat: TimeFormat? = nil) {
        self.location = location
        self.localTime = localTime
        self.radius = radius
        self.query = query
        self.limit = limit
        self.timeFormat = timeFormat
    }
}

public struct Intent: Codable, Sendable, Equatable {
    /// One of `cycling | museums | eating | exploring | other`; kept as a string so a new
    /// server-side key never breaks decoding.
    public var key: String
    public var label: String

    public init(key: String, label: String) {
        self.key = key
        self.label = label
    }
}

public enum HoursStatus: String, Codable, Sendable, Equatable {
    case open
    case closingSoon = "closing_soon"
    case closed
    case unknown

    public init(from decoder: Decoder) throws {
        let raw = try decoder.singleValueContainer().decode(String.self)
        self = HoursStatus(rawValue: raw) ?? .unknown
    }
}

public struct HoursWindow: Codable, Sendable, Hashable {
    /// `HH:mm`. `close` ≤ `open` means the venue closes after midnight.
    public var open: String
    public var close: String

    public init(open: String, close: String) {
        self.open = open
        self.close = close
    }
}

public struct DatedWindows: Codable, Sendable, Equatable {
    /// `YYYY-MM-DD`
    public var date: String
    /// Empty = closed that day.
    public var windows: [HoursWindow]

    public init(date: String, windows: [HoursWindow]) {
        self.date = date
        self.windows = windows
    }
}

public struct WeekdayWindows: Codable, Sendable, Equatable {
    /// 1 = Monday to 7 = Sunday.
    public var weekday: Int
    public var windows: [HoursWindow]

    public init(weekday: Int, windows: [HoursWindow]) {
        self.weekday = weekday
        self.windows = windows
    }
}

public struct Hours: Codable, Sendable, Equatable {
    public var status: HoursStatus
    public var statusText: String
    public var alwaysOpen: Bool
    /// The windows of the date asked about.
    public var today: [HoursWindow]
    /// 7 dates from the asked one on, holidays included. Nil = unknown.
    public var week: [DatedWindows]?
    /// An ordinary week, 7 entries. Nil = unknown.
    public var usual: [WeekdayWindows]?

    public init(
        status: HoursStatus, statusText: String, alwaysOpen: Bool, today: [HoursWindow],
        week: [DatedWindows]? = nil, usual: [WeekdayWindows]? = nil
    ) {
        self.status = status
        self.statusText = statusText
        self.alwaysOpen = alwaysOpen
        self.today = today
        self.week = week
        self.usual = usual
    }
}

/// Something specific worth trying at a venue — a dish, a drink, an exhibit. Server-verified:
/// either the venue's own reviews mention it, or it is well-established common knowledge.
public struct TryThis: Codable, Sendable, Equatable, Hashable, Identifiable {
    public enum Source: String, Codable, Sendable, Equatable {
        /// Praised in this venue's reviews / review summary / editorial text.
        case reviews
        /// Common knowledge for a famous place.
        case wellKnown = "well_known"

        public init(from decoder: Decoder) throws {
            let raw = try decoder.singleValueContainer().decode(String.self)
            self = Source(rawValue: raw) ?? .wellKnown
        }
    }

    public var name: String
    public var source: Source

    public init(name: String, source: Source) {
        self.name = name
        self.source = source
    }

    public var id: String { name }
}

public struct Venue: Codable, Sendable, Equatable, Identifiable {
    public var id: String
    public var name: String
    public var kind: String
    public var blurb: String
    /// What the place is known or famous for (≤120 chars), or nil.
    public var knownFor: String?
    /// 0–3 verified things worth trying. Often empty.
    public var tryThis: [TryThis]
    public var location: Coordinate
    public var address: String?
    public var distanceMeters: Double
    public var walkMinutes: Int
    public var rating: Double?
    public var ratingCount: Int?
    public var priceLevel: Int?
    public var hours: Hours
    public var googleMapsUrl: String
    public var websiteUrl: String?

    public init(
        id: String, name: String, kind: String, blurb: String, knownFor: String? = nil,
        tryThis: [TryThis] = [], location: Coordinate,
        address: String? = nil, distanceMeters: Double, walkMinutes: Int,
        rating: Double? = nil, ratingCount: Int? = nil, priceLevel: Int? = nil,
        hours: Hours, googleMapsUrl: String, websiteUrl: String? = nil
    ) {
        self.id = id
        self.name = name
        self.kind = kind
        self.blurb = blurb
        self.knownFor = knownFor
        self.tryThis = tryThis
        self.location = location
        self.address = address
        self.distanceMeters = distanceMeters
        self.walkMinutes = walkMinutes
        self.rating = rating
        self.ratingCount = ratingCount
        self.priceLevel = priceLevel
        self.hours = hours
        self.googleMapsUrl = googleMapsUrl
        self.websiteUrl = websiteUrl
    }

    /// `tryThis` is absent on older payloads — an empty list, not a decoding failure.
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(String.self, forKey: .id)
        name = try container.decode(String.self, forKey: .name)
        kind = try container.decode(String.self, forKey: .kind)
        blurb = try container.decode(String.self, forKey: .blurb)
        knownFor = try container.decodeIfPresent(String.self, forKey: .knownFor)
        tryThis = try container.decodeIfPresent([TryThis].self, forKey: .tryThis) ?? []
        location = try container.decode(Coordinate.self, forKey: .location)
        address = try container.decodeIfPresent(String.self, forKey: .address)
        distanceMeters = try container.decode(Double.self, forKey: .distanceMeters)
        walkMinutes = try container.decode(Int.self, forKey: .walkMinutes)
        rating = try container.decodeIfPresent(Double.self, forKey: .rating)
        ratingCount = try container.decodeIfPresent(Int.self, forKey: .ratingCount)
        priceLevel = try container.decodeIfPresent(Int.self, forKey: .priceLevel)
        hours = try container.decode(Hours.self, forKey: .hours)
        googleMapsUrl = try container.decodeIfPresent(String.self, forKey: .googleMapsUrl) ?? ""
        websiteUrl = try container.decodeIfPresent(String.self, forKey: .websiteUrl)
    }
}

public struct SearchProviders: Codable, Sendable, Equatable {
    public var llm: String
    public var places: String

    public init(llm: String, places: String) {
        self.llm = llm
        self.places = places
    }
}

public struct SearchMeta: Codable, Sendable, Equatable {
    public var radiusMeters: Double
    public var candidatesChecked: Int
    public var providers: SearchProviders

    public init(radiusMeters: Double, candidatesChecked: Int, providers: SearchProviders) {
        self.radiusMeters = radiusMeters
        self.candidatesChecked = candidatesChecked
        self.providers = providers
    }
}

public struct VenueSearchResponse: Codable, Sendable, Equatable {
    public var intent: Intent
    public var summary: String
    public var venues: [Venue]
    public var meta: SearchMeta

    public init(intent: Intent, summary: String, venues: [Venue], meta: SearchMeta) {
        self.intent = intent
        self.summary = summary
        self.venues = venues
        self.meta = meta
    }
}

// MARK: - Travel times

public enum TravelMode: String, Codable, Sendable, CaseIterable {
    case walk, drive

    /// SF Symbol for the mode glyph.
    public var symbolName: String { self == .walk ? "figure.walk" : "car.fill" }
    public var label: String { self == .walk ? "On foot" : "By car" }
    /// `travelmode` in a Google Maps directions link.
    public var googleMapsValue: String { self == .walk ? "walking" : "driving" }
}

public struct TravelDestination: Codable, Sendable, Equatable {
    public var id: String
    public var lat: Double
    public var lng: Double

    public init(id: String, lat: Double, lng: Double) {
        self.id = id
        self.lat = lat
        self.lng = lng
    }
}

public struct TravelTimesRequest: Codable, Sendable, Equatable {
    /// The traveller's actual position.
    public var origin: Coordinate
    public var mode: TravelMode
    public var destinations: [TravelDestination]

    public init(origin: Coordinate, mode: TravelMode, destinations: [TravelDestination]) {
        self.origin = origin
        self.mode = mode
        self.destinations = destinations
    }
}

public struct TravelTime: Codable, Sendable, Equatable {
    public var id: String
    public var minutes: Int
    public var distanceMeters: Double
    /// No route was available: a straight-line estimate.
    public var estimated: Bool

    public init(id: String, minutes: Int, distanceMeters: Double, estimated: Bool) {
        self.id = id
        self.minutes = minutes
        self.distanceMeters = distanceMeters
        self.estimated = estimated
    }
}

public struct TravelTimesResponse: Codable, Sendable, Equatable {
    public var mode: TravelMode
    /// `google` or `estimate`.
    public var source: String
    public var results: [TravelTime]

    public init(mode: TravelMode, source: String, results: [TravelTime]) {
        self.mode = mode
        self.source = source
        self.results = results
    }
}

// MARK: - Error envelope

public struct ErrorEnvelope: Codable, Sendable, Equatable {
    public struct Body: Codable, Sendable, Equatable {
        public var code: String
        public var message: String
        public var details: [String: [String]]?

        public init(code: String, message: String, details: [String: [String]]? = nil) {
            self.code = code
            self.message = message
            self.details = details
        }
    }

    public var error: Body

    public init(error: Body) {
        self.error = error
    }
}
