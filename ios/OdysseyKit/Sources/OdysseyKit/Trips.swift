import Foundation

// Accounts and group trips. Everything here is optional to the app: planning works signed out
// and our servers store nothing for it. Signing in unlocks starting a trip, and nothing else.

public struct Account: Codable, Sendable, Equatable, Identifiable {
    public let id: String
    public let displayName: String
    public let email: String?
    public let provider: String

    public init(id: String, displayName: String, email: String?, provider: String) {
        self.id = id
        self.displayName = displayName
        self.email = email
        self.provider = provider
    }
}

/// Where one member is right now.
///
/// Null whenever there is nothing worth drawing — not opted in, opted out, or gone quiet — and
/// the map draws the same nothing for all three. There is no previous position to ask for:
/// the server keeps one per person and overwrites it.
public struct TripPosition: Codable, Sendable, Equatable {
    public let lat: Double
    public let lng: Double
    public let accuracyM: Int?
    public let at: String

    public var coordinate: Coordinate { Coordinate(lat: lat, lng: lng) }
}

public struct TripMember: Codable, Sendable, Equatable, Identifiable {
    public let id: String
    public let displayName: String
    public let isHost: Bool
    public let isYou: Bool
    public let sharing: Bool
    public let position: TripPosition?

    /// "Ana, started the trip", "Ana (you)"
    public var title: String {
        displayName + (isHost ? ", started the trip" : "") + (isYou ? " (you)" : "")
    }

    /// Beside the name.
    public var status: String { position != nil ? "On the map" : "Not on the map" }
}

/// One stop of a day a trip is sharing, or of one sent as a link.
///
/// Deliberately thinner than `PlanStop`: what a group needs is the order, the names and the times,
/// and the rest (legs, waits, warnings) is about a position nobody else is standing at.
public struct TripStop: Codable, Sendable, Equatable, TimedStop {
    public let name: String
    public let kind: String?
    public let lat: Double
    public let lng: Double
    /// "HH:MM", and absent on plans shared before the timetable was kept. What lets a member
    /// arriving late be sent to the stop the group is at *now* rather than to the start.
    public let arrive: String?
    public let depart: String?

    public init(name: String, kind: String? = nil, lat: Double, lng: Double, arrive: String? = nil, depart: String? = nil) {
        self.name = name
        self.kind = kind
        self.lat = lat
        self.lng = lng
        self.arrive = arrive
        self.depart = depart
    }

    public var coordinate: Coordinate { Coordinate(lat: lat, lng: lng) }
    public var starts: String? { arrive }
    public var ends: String? { depart }
}

/// What a trip or a link keeps of a day: never where it starts, and no route, which would show it.
public struct TripPlan: Codable, Sendable, Equatable {
    public let date: String?
    public let mode: TravelMode?
    /// The zone the times are in, from `POST /v1/context`. It decides which stop is next. A link
    /// does not keep it.
    public let timeZone: String?
    /// When the day sets off. A day that does so shortly before midnight has its first stop on the
    /// next morning.
    public let startTime: String?
    public let stops: [TripStop]

    public init(date: String? = nil, mode: TravelMode? = nil, timeZone: String? = nil, startTime: String? = nil, stops: [TripStop]) {
        self.date = date
        self.mode = mode
        self.timeZone = timeZone
        self.startTime = startTime
        self.stops = stops
    }

    /// The parts of a planned day that a group or a friend gets to see.
    public init(_ plan: DayPlan, timeZone: String?) {
        self.init(date: plan.date, mode: plan.mode, timeZone: timeZone, startTime: plan.startTime, stops: plan.stops.map { stop in
            TripStop(
                name: String(stop.name.prefix(120)), kind: String(stop.kind.prefix(80)),
                lat: stop.location.lat, lng: stop.location.lng, arrive: stop.arrive, depart: stop.depart
            )
        })
    }
}

/// A member's own way to where the group is going.
///
/// The trip's plan is a loop from whoever made it. This is the other question — the one
/// somebody who joined actually has.
public struct MemberRoute: Codable, Sendable, Equatable {
    public struct Stop: Codable, Sendable, Equatable {
        public let index: Int
        public let name: String
        public let lat: Double
        public let lng: Double
        public let arrive: String?
        public let depart: String?

        public var coordinate: Coordinate { Coordinate(lat: lat, lng: lng) }
    }

    public let stop: Stop
    public let minutes: Int
    public let distanceMeters: Double
    /// Null when no route came back; draw a straight line instead.
    public let encodedPolyline: String?
    public let estimated: Bool
}

/// The one day plan a trip is sharing, and who put it there.
public struct SharedPlan: Codable, Sendable, Equatable {
    public let title: String
    public let setBy: String
    public let setAt: String
    public let plan: TripPlan
}

public struct Trip: Codable, Sendable, Equatable, Identifiable {
    public let code: String
    public let name: String
    public let shareUrl: String
    public let expiresAt: String
    public let youAreHost: Bool
    /// Absent on older responses, so decoding must not depend on it.
    public let sharedPlan: SharedPlan?
    public let members: [TripMember]

    public var id: String { code }

    /// Everyone with something worth drawing on the map.
    public var pins: [TripMember] { members.filter { $0.position != nil } }

    public var you: TripMember? { members.first(where: { $0.isYou }) }

    public var shareURL: URL? { URL(string: shareUrl) }
}

/// Joining or creating hands back the pass that proves membership on later calls.
public struct TripResponse: Codable, Sendable, Equatable {
    public let trip: Trip
    public let tripToken: String
}

/// What the sign-in endpoint hands back: a session token that carries the account.
public struct SignInResult: Codable, Sendable, Equatable {
    public let token: String
    public let expiresAt: String
    public let account: Account
}
