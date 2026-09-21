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

    public init(token: String, tokenType: String = "Bearer", expiresAt: Date) {
        self.token = token
        self.tokenType = tokenType
        self.expiresAt = expiresAt
    }
}

// MARK: - Locations

public struct LocationResult: Codable, Sendable, Hashable {
    public var label: String
    /// The town / city part of the label; `null` when the place could not be named.
    public var city: String?
    public var lat: Double
    public var lng: Double

    public init(label: String, city: String? = nil, lat: Double, lng: Double) {
        self.label = label
        self.city = city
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

    public init(location: SearchLocation, localTime: String, radius: Radius, query: String, limit: Int? = nil) {
        self.location = location
        self.localTime = localTime
        self.radius = radius
        self.query = query
        self.limit = limit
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

public struct Hours: Codable, Sendable, Equatable {
    public var status: HoursStatus
    public var statusText: String
    public var alwaysOpen: Bool
    public var today: [HoursWindow]

    public init(status: HoursStatus, statusText: String, alwaysOpen: Bool, today: [HoursWindow]) {
        self.status = status
        self.statusText = statusText
        self.alwaysOpen = alwaysOpen
        self.today = today
    }
}

public struct Venue: Codable, Sendable, Equatable, Identifiable {
    public var id: String
    public var name: String
    public var kind: String
    public var blurb: String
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
        id: String, name: String, kind: String, blurb: String, location: Coordinate,
        address: String? = nil, distanceMeters: Double, walkMinutes: Int,
        rating: Double? = nil, ratingCount: Int? = nil, priceLevel: Int? = nil,
        hours: Hours, googleMapsUrl: String, websiteUrl: String? = nil
    ) {
        self.id = id
        self.name = name
        self.kind = kind
        self.blurb = blurb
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
    public var label: String { self == .walk ? "WALK" : "DRIVE" }
    /// Detail-card caption: "6 min on foot" / "7 min by car".
    public var caption: String { self == .walk ? "on foot" : "by car" }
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
    /// No route was available: a straight-line estimate, shown with a leading "≈".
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
