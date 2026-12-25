import Foundation

// What the planner knows, and what its screens show.

/// Always a time on the clock of the place, never of the phone.
public enum When: Hashable, Sendable {
    case now
    case at(WallClock)
}

extension When: Codable {
    private enum Keys: String, CodingKey { case kind, local }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: Keys.self)
        switch try container.decode(String.self, forKey: .kind) {
        case "now": self = .now
        case "at": self = .at(try container.decode(WallClock.self, forKey: .local))
        default: throw DecodingError.dataCorruptedError(forKey: .kind, in: container, debugDescription: "Not a time")
        }
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: Keys.self)
        switch self {
        case .now: try container.encode("now", forKey: .kind)
        case .at(let time):
            try container.encode("at", forKey: .kind)
            try container.encode(time, forKey: .local)
        }
    }
}

public enum PlaceSource: String, Codable, Sendable {
    case device, typed
}

public struct ApiFailure: Equatable, Sendable {
    /// `lost` = there is a connection, but not to an answer.
    public enum Kind: Sendable { case offline, lost, timeout, tooMany, server }

    public var kind: Kind
    /// From when on trying again can work; `tooMany` only.
    public var retryAt: Date?
}

public struct Search: Equatable, Sendable, Identifiable {
    public enum State: Sendable { case busy, ok, empty, failed }

    /// Counted from 1. It is the `n` of the entry that shows this list.
    public let id: Int
    public var words: String
    public var place: LocationResult
    public var placeSource: PlaceSource
    public var reach: Reach
    public var state: State = .busy
    public var venues: [Venue] = []
    public var error: ApiFailure?
    /// Routed times by venue id, once they are known. Until then they are reckoned from the distance.
    public var travel: [String: TravelTime]?
    /// What a stopped search puts back.
    var before: Settings

    struct Settings: Equatable, Sendable {
        var reach: Reach
        var dayMode: TravelMode?
    }
}

/// What a day was made for. Something else now, and it is out of date.
public struct Basis: Codable, Equatable, Sendable {
    public var place: Coordinate
    public var when: When
    public var mode: TravelMode
    /// Sorted: the order is not what makes it another day.
    public var ids: [String]
    /// The clock "now" was read by.
    public var zone: String?
}

/// Always as the server last confirmed it. What was tapped since is in `draft`.
public struct Day: Codable, Equatable, Sendable {
    public var response: DayPlan
    public var basis: Basis
    /// Where it starts and ends.
    public var place: LocationResult
    /// Minutes, only of the stops whose stay the person set.
    public var dwell: [String: Int]
    /// The person has put it in this order by hand: it stays so as long as the places are the same.
    public var own: Bool
    /// The time it was asked for. A change by hand asks for the same one, not for the time it is
    /// by then.
    public var asked: WallClock
    /// Somebody asked for directions, so it is under way.
    public var started: Bool
    /// Where `place` came from. Nil in a day kept by an older version.
    public var placeSource: PlaceSource?
}

/// Taps on the day that the server has not answered yet.
public struct Draft: Codable, Equatable, Sendable {
    public var order: [String]
    public var dwell: [String: Int]
}

public struct PlaceError: Equatable, Sendable {
    public enum Kind: Sendable { case empty, missing, noFix, failed }

    public var kind: Kind
    public var typed: String = ""
    public var failure: ApiFailure?
}

/// The one message strip of the app.
public struct Message: Identifiable {
    public struct Action {
        public var label: String
        public var run: @MainActor () -> Void
    }

    public let id = UUID()
    public var text: String
    public var undo: (@MainActor () -> Void)?
    public var retry: (@MainActor () -> Void)?
    /// Another way on, by name ("Join again", "Look").
    public var action: Action?
    /// Goes by itself after this long; nil = stays until something else happens.
    public var seconds: Int?
    /// The stop it is about: the focus goes there after Undo.
    public var stopID: String?
    /// About the person's own day: only the three steps show it, not a sent day or a group trip.
    public var own: Bool
    /// The trip that what can be pressed is about. The message goes when another one is opened.
    public var trip: String?
    /// False = there is nothing left to do about it, and the message goes. Asked when a trip has changed.
    public var holds: (@MainActor () -> Bool)?

    public init(
        text: String, undo: (@MainActor () -> Void)? = nil, retry: (@MainActor () -> Void)? = nil,
        action: Action? = nil, seconds: Int? = nil, stopID: String? = nil, own: Bool = false, trip: String? = nil,
        holds: (@MainActor () -> Bool)? = nil
    ) {
        self.text = text
        self.undo = undo
        self.retry = retry
        self.action = action
        self.seconds = seconds
        self.stopID = stopID
        self.own = own
        self.trip = trip
        self.holds = holds
    }
}

/// A link to the day, with the last date it works.
public struct DayLink: Equatable, Sendable {
    public var url: URL
    /// "Jan 22"
    public var until: String
}

/// Finished, and to be handed to the system's share menu.
public enum HandOver: Equatable, Sendable, Identifiable {
    case link(DayLink)
    case pdf(data: Data, filename: String)

    public var id: String {
        switch self {
        case .link(let link): return link.url.absoluteString
        case .pdf(_, let filename): return filename
        }
    }
}

// MARK: - What the screens show

public struct PlaceRow: Identifiable, Equatable, Sendable {
    public var venue: Venue
    /// The same as on its pin.
    public var number: Int
    public var status: PlaceStatus
    public var statusText: String
    /// "12 min walk"
    public var way: String
    /// "0.7 mi"
    public var distance: String
    /// "★ 4.8 from 5,210 reviews · medium prices"
    public var rating: String?
    public var picked: Bool
    /// False = closed then: nothing to add.
    public var canAdd: Bool
    public var open: Bool
    public var directions: URL?

    public var id: String { venue.id }
}

public struct StopRow: Identifiable, Equatable, Sendable {
    public struct Leg: Equatable, Sendable {
        public var minutes: Int
        public var meters: Double
        /// "11 min walk, 0.5 mi"
        public var text: String
    }

    /// The one thing that puts a warning right: "Go here first", "Choose another time" or "Remove it".
    public enum Fix: Sendable { case goFirst, anotherTime, remove }

    public var stop: PlanStop
    public var number: Int
    /// The way to it. Nil right after a change by hand, when nobody has measured it yet.
    public var leg: Leg?
    /// "12:51 – 1:36 PM", and ", done" once it is over.
    public var time: String
    public var done: Bool
    /// The times are those from before a change that is still being worked out.
    public var dim: Bool
    /// Minutes.
    public var stay: Int
    /// "45 min here, open until 5 PM"
    public var stayText: String
    public var canStayLonger: Bool
    public var canStayShorter: Bool
    public var canGoEarlier: Bool
    public var canGoLater: Bool
    /// The server's sentence, as sent.
    public var warning: String?
    /// Nil when nothing has to be put right.
    public var warningFix: Fix?
    public var open: Bool
    /// From the stop before it, or from the start; without one when the phone is the start.
    public var directions: URL?

    public var id: String { stop.id }
}

public struct Bar: Equatable, Sendable {
    public enum Kind: Sendable {
        /// Only words: too few places, or nothing further to try.
        case none
        case stop, retry, widen, anotherDay, plan, back, update
    }

    public var kind: Kind
    public var text: String
    /// One thing glows per screen.
    public var glows: Bool
}

/// The one thing to do next on "Your day".
public enum MainAction: Equatable, Sendable {
    case stop(text: String)
    case retry(text: String)
    case update(text: String)
    case newDay(text: String)
    case sendToGroup(text: String)
    case share(text: String)
    case directions(text: String, number: Int, name: String, url: URL?)
    case directionsBack(text: String, url: URL?)

    public var text: String {
        switch self {
        case .stop(let text), .retry(let text), .update(let text), .newDay(let text), .sendToGroup(let text), .share(let text): return text
        case .directions(let text, _, _, _): return text
        case .directionsBack(let text, _): return text
        }
    }
}

/// The words around the stops.
public struct DayTexts: Equatable, Sendable {
    /// "Wed, Dec 23, 12:40 – 5:45 PM"
    public var when: String
    /// "4 stops, 1 h 5 min walking. 46°F, dark from 4:32 PM."
    public var summary: String
    public var leave: String
    /// Why it starts later than asked: the first place is not open yet.
    public var leaveNote: String?
    public var back: String
    /// The way back, when it has been measured.
    public var backLeg: StopRow.Leg?
    /// "This day was to start at 12:40 PM.", "This day was yesterday."
    public var late: String?
    /// What a trip or a link is called: "A day out, Dec 23". Never the place it starts from, which can
    /// be where somebody lives.
    public var title: String
}

/// The box with "Try again".
public struct Problem: Equatable, Sendable {
    public var title: String
    public var text: String
    /// There is something usable under it.
    public var boxed: Bool
}

// MARK: - Places in words

extension LocationResult {
    /// "SoHo" of "SoHo · New York"; nil while it has no name.
    public var shortName: String? {
        let name = Format.isCoordinateLabel(label) ? city ?? "" : label.components(separatedBy: " · ")[0]
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        return trimmed.isEmpty ? nil : trimmed
    }

    /// "SoHo, New York"
    public var longName: String? {
        guard !Format.isCoordinateLabel(label) else { return shortName }
        return label.components(separatedBy: " · ").map { $0.trimmingCharacters(in: .whitespaces) }.joined(separator: ", ")
    }

    /// A fix of the phone that nobody has named yet.
    static func unnamed(_ at: Coordinate) -> LocationResult {
        LocationResult(label: String(format: "%.4f, %.4f", at.lat, at.lng), lat: at.lat, lng: at.lng)
    }

    /// What is sent of it. A place with no name goes without one: the label is read by the
    /// language model, and coordinates are not a name.
    var sentLabel: String? { Format.isCoordinateLabel(label) ? nil : String(label.prefix(120)) }
}

extension Reach {
    /// "30 min walk"
    public var text: String { "\(minutes) min \(mode.rawValue)" }
}
