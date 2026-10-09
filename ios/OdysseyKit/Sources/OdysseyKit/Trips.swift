import Foundation

// Accounts and group trips. Everything here is optional to the app: planning works signed out
// and stores nothing. Signing in unlocks hosting a trip and keeping a plan, and nothing else.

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

    /// What to show beside the name: the same three states the web panel shows.
    public var status: String {
        if position != nil { return "On the map" }
        return sharing ? "Gone quiet" : "Not sharing"
    }
}

/// One stop in a plan a trip is sharing.
///
/// Deliberately thinner than `PlanStop`: what a group needs from a shared plan is the order and
/// the names, and the rest (legs, waits, warnings) is computed against a position nobody else
/// is standing at.
public struct SharedPlanStop: Codable, Sendable, Equatable {
    public let name: String
    public let lat: Double
    public let lng: Double
    /// "HH:MM", and absent on plans shared before the timetable was kept. What lets a member
    /// arriving late be sent to the stop the group is at *now* rather than to the start.
    public let arrive: String?
    public let depart: String?

    // Spelled out because the app target builds a plan to hand over, and a synthesised
    // memberwise initialiser is internal to this package.
    public init(name: String, lat: Double, lng: Double, arrive: String? = nil, depart: String? = nil) {
        self.name = name
        self.lat = lat
        self.lng = lng
        self.arrive = arrive
        self.depart = depart
    }

    public var coordinate: Coordinate { Coordinate(lat: lat, lng: lng) }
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

public struct SharedPlanPayload: Codable, Sendable, Equatable {
    public let stops: [SharedPlanStop]

    public init(stops: [SharedPlanStop]) {
        self.stops = stops
    }
}

/// The one day plan a trip is sharing, and who put it there.
public struct SharedPlan: Codable, Sendable, Equatable {
    public let title: String
    public let setBy: String
    public let setAt: String
    public let plan: SharedPlanPayload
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

public struct SavedPlanSummary: Codable, Sendable, Equatable, Identifiable {
    public let id: String
    public let title: String
    public let savedAt: String
}

/// What the sign-in endpoint hands back: a session token that carries the account.
public struct SignInResult: Codable, Sendable, Equatable {
    public let token: String
    public let expiresAt: String
    public let account: Account
}
