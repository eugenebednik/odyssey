import Foundation
import Observation

// A day plan sent as a link: https://odyssey.eugenebednik.com/p/{id}. See "Shared plans" and
// "Links" in docs/api-contract.md. Pressing Share is the request to keep the plan; it lasts 30
// days, needs no account, and never says where the person sharing it started.

// MARK: - Links into the app

/// What a tapped link asks the app to open. Both https links (through Associated Domains) and
/// the odyssey:// scheme arrive here, so both are read.
public enum AppLink: Equatable, Sendable {
    case trip(code: String)
    case plan(id: String)

    public init?(url: URL) {
        var parts = url.pathComponents.filter { $0 != "/" }
        // odyssey://t/CODE puts "t" in the host and the code in the path.
        if url.scheme == "odyssey", let host = url.host, !host.isEmpty {
            parts.insert(host, at: 0)
        } else if url.scheme != "https" && url.scheme != "http" {
            return nil
        }
        guard parts.count == 2, !parts[1].isEmpty else { return nil }
        switch parts[0] {
        case "t": self = .trip(code: parts[1])
        case "p": self = .plan(id: parts[1])
        default: return nil
        }
    }
}

// MARK: - Wire models

public struct PlanLinkStop: Codable, Sendable, Equatable {
    public let name: String
    public let kind: String?
    public let lat: Double
    public let lng: Double
    /// "HH:MM". Absent when the plan was shared without a timetable.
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
}

/// Only what someone receiving the plan needs. There is no origin and no route here on
/// purpose: a plan is a loop from where its maker stood, and either would say where that was.
extension PlanLinkStop {
    /// Google Maps directions from wherever the phone is now: no origin is sent, so the maps app
    /// uses its own idea of "here" and the link never carries the sharer's.
    public func directionsURL(mode: TravelMode?) -> URL? {
        var components = URLComponents(string: "https://www.google.com/maps/dir/")
        components?.queryItems = [
            URLQueryItem(name: "api", value: "1"),
            URLQueryItem(name: "destination", value: "\(lat),\(lng)"),
            URLQueryItem(name: "travelmode", value: (mode ?? .walk).googleMapsValue),
        ]
        return components?.url
    }

    /// "10:00–11:15", or just the arrival when there is no departure, or nothing.
    public func timesText(_ format: TimeFormat) -> String {
        guard let arrive, !arrive.isEmpty else { return "" }
        guard let depart, !depart.isEmpty else { return Format.clock(arrive, format) }
        return "\(Format.clock(arrive, format))–\(Format.clock(depart, format))"
    }
}

public struct PlanLinkPlan: Codable, Sendable, Equatable {
    public let date: String?
    public let mode: TravelMode?
    public let stops: [PlanLinkStop]

    public init(date: String? = nil, mode: TravelMode? = nil, stops: [PlanLinkStop]) {
        self.date = date
        self.mode = mode
        self.stops = stops
    }

    /// The parts of a day plan that go into its link.
    public init(_ plan: DayPlan) {
        self.init(date: plan.date, mode: plan.mode, stops: plan.stops.map {
            PlanLinkStop(name: $0.name, kind: $0.kind, lat: $0.location.lat, lng: $0.location.lng, arrive: $0.arrive, depart: $0.depart)
        })
    }
}

/// What `POST /v1/plans/shared` answers: the link to hand out.
public struct CreatedPlanLink: Codable, Sendable, Equatable {
    public let id: String
    public let shareUrl: String
    public let expiresAt: String
}

public struct PlanLink: Codable, Sendable, Equatable, Identifiable {
    public let id: String
    public let title: String
    public let shareUrl: String
    public let sharedAt: String?
    public let expiresAt: String
    public let plan: PlanLinkPlan

    /// "Walking · 4 stops", with the day added when the title does not already say it.
    public var summary: String {
        var parts: [String] = []
        if let mode = plan.mode { parts.append(mode == .drive ? "Driving" : "Walking") }
        parts.append(plan.stops.count == 1 ? "1 stop" : "\(plan.stops.count) stops")
        if let date = plan.date {
            let day = Format.planDate(date)
            if !day.isEmpty, !title.contains(day) { parts.append(day) }
        }
        return parts.joined(separator: " · ")
    }

    /// The last day the link works, as a date: "Tue 19 Jan".
    public var expiresText: String {
        Format.planDate(String(expiresAt.prefix(10)))
    }

    /// The plan as a group trip holds one, for "Start a group trip from this".
    public var tripStops: [SharedPlanStop] {
        plan.stops.map { SharedPlanStop(name: $0.name, lat: $0.lat, lng: $0.lng, arrive: $0.arrive, depart: $0.depart) }
    }
}

// MARK: - Opening a link

/// A plan someone sent, opened from its link. Read-only: nobody owns it, so nothing here can
/// change it. The sheet showing it is up while `openID` is set.
@MainActor
@Observable
public final class PlanLinkModel {
    public enum State: Equatable, Sendable {
        case loading
        case ready(PlanLink)
        /// Expired, or never existed: the API answers both alike, and so does the app.
        case gone
        case offline
    }

    public private(set) var openID: String?
    public private(set) var state: State = .loading

    @ObservationIgnored private let api: APIClient
    @ObservationIgnored private var generation = 0

    public init(api: APIClient) {
        self.api = api
    }

    public var link: PlanLink? {
        if case .ready(let link) = state { return link }
        return nil
    }

    public func open(id: String) async {
        openID = id
        await load(id)
    }

    public func retry() async {
        guard let openID else { return }
        await load(openID)
    }

    public func close() {
        generation += 1
        openID = nil
        state = .loading
    }

    private func load(_ id: String) async {
        generation += 1
        let mine = generation
        state = .loading
        let next: State
        do {
            next = .ready(try await api.planLink(id: id))
        } catch let error as APIError {
            if case .notFound = error { next = .gone } else { next = .offline }
        } catch {
            next = .offline
        }
        // A link opened after this one, or a closed sheet, wins over a late answer.
        if mine == generation { state = next }
    }
}
