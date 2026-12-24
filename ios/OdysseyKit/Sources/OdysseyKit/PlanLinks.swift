import Foundation
import Observation

// A day sent as a link: https://odyssey.eugenebednik.com/p/{id}. See "Shared plans" and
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
        guard parts.count == 2 else { return nil }
        // Both are letters and digits. A mail or chat program may have taken the full stop behind
        // the link into it.
        let id = String(parts[1].prefix { $0.isASCII && ($0.isLetter || $0.isNumber) })
        guard !id.isEmpty else { return nil }
        switch parts[0] {
        case "t": self = .trip(code: id)
        case "p": self = .plan(id: id)
        default: return nil
        }
    }
}

// MARK: - Wire models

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
    /// Only what someone receiving the day needs. There is no start and no route here on purpose:
    /// a day is a loop from where its maker stood, and either would say where that was.
    public let plan: TripPlan

    /// Under the title: "Thu, Dec 24, 10 AM – 12:30 PM", or as much of it as is known.
    public func whenText(_ format: TimeFormat) -> String {
        var times: String?
        if let first = plan.stops.first?.arrive, let last = plan.stops.last?.depart { times = Format.clockRange(first, last, format) }
        return [plan.date.map(CalendarDay.text), times].compactMap { $0 }.joined(separator: ", ")
    }

    /// Under that: "2 stops, on foot."
    public var summary: String {
        "\(Format.plural(plan.stops.count, "stop"))\(plan.mode.map { ", \($0.label.lowercased())" } ?? "")."
    }

    /// The last day the link works: "Jan 22".
    public var until: String { Format.lastDay(expiresAt) }
}

// MARK: - Opening a link

/// A stop of a day that is not this person's own to change: one sent as a link, or a trip's.
public struct SharedStopRow: Sendable, Equatable, Identifiable {
    public enum State: Sendable { case done, next, later }

    public var stop: TripStop
    public var index: Int
    /// "12:51 – 1:36 PM" of a link, "2:21 PM" of a trip; nil when the day has no times.
    public var time: String?
    public var state: State
    /// From the stop before it; from where the phone is for the first one.
    public var directions: URL?
    /// It is the one in the card.
    public var shown = false

    public var id: Int { index }
    public var number: Int { index + 1 }
}

/// A day someone sent, opened from its link. Read-only: nobody owns it, so nothing here can change
/// it. Its page is up while `openID` is set.
@MainActor
@Observable
public final class PlanLinkModel {
    public enum State: Equatable, Sendable {
        case loading
        case ready(PlanLink)
        /// Expired, or never existed: the API answers both alike, and so does the app.
        case gone
        /// Could not be asked, and why. `retry()` asks again.
        case failed(String)
    }

    /// The one thing to do next.
    public enum MainAction: Equatable, Sendable {
        case directions(text: String, name: String, url: URL?)
        case planOwn(text: String)
    }

    public private(set) var openID: String?
    public private(set) var state: State = .loading
    /// The time zone at the first stop. A link does not store one, and which stop is next is
    /// decided by the clock there. Nil = not known: the phone's clock stands in.
    public private(set) var zone: String?
    public private(set) var clock: Date

    @ObservationIgnored private let api: any OdysseyAPI
    @ObservationIgnored private let timers: any Timers
    @ObservationIgnored private let deviceTimeZone: TimeZone
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var zoneRequest: Task<Void, Never>?

    public init(api: any OdysseyAPI, timers: any Timers = SystemTimers(), deviceTimeZone: TimeZone = .autoupdatingCurrent) {
        self.api = api
        self.timers = timers
        self.deviceTimeZone = deviceTimeZone
        clock = timers.now
    }

    public var link: PlanLink? {
        if case .ready(let link) = state { return link }
        return nil
    }

    private var localNow: WallClock {
        WallClock(date: clock, in: zone.flatMap(TimeZone.init(identifier:)) ?? deviceTimeZone)
    }

    /// The stop the day is at, or due at next; the first one before it begins. Nil = it is over.
    public var nextIndex: Int? {
        link.flatMap { DayPlanning.nextStopIndex($0.plan, at: localNow) }
    }

    public func rows(_ format: TimeFormat) -> [SharedStopRow] {
        guard let plan = link?.plan else { return [] }
        let next = nextIndex
        return plan.stops.enumerated().map { index, stop in
            let time = stop.arrive.map { arrive in
                stop.depart.map { Format.clockRange(arrive, $0, format) } ?? Format.clock(arrive, format)
            }
            return SharedStopRow(
                stop: stop, index: index, time: time,
                state: next.map { index < $0 ? .done : index == $0 ? .next : .later } ?? .done,
                directions: Format.directionsURL(
                    to: MapPlace(stop.coordinate), mode: plan.mode ?? .walk,
                    from: index == 0 ? nil : MapPlace(plan.stops[index - 1].coordinate)
                )
            )
        }
    }

    /// It is that day, by the clock at the place.
    private func isOn(_ plan: TripPlan) -> Bool {
        guard let date = plan.date else { return false }
        return DayPlanning.minutes(into: date, at: localNow) >= 0 && !DayPlanning.hasPassed(plan, at: localNow)
    }

    /// On the day itself the way to the next stop; else a day of one's own.
    public var mainAction: MainAction {
        guard let plan = link?.plan, let index = nextIndex, isOn(plan) else { return .planOwn(text: "Plan a day of my own") }
        let stop = plan.stops[index]
        return .directions(
            text: "Directions to stop \(index + 1)", name: stop.name,
            url: Format.directionsURL(to: MapPlace(stop.coordinate), mode: plan.mode ?? .walk)
        )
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
        zone = nil
        zoneRequest = nil
        state = .loading
    }

    /// The clock moves on.
    public func tick() {
        clock = timers.now
    }

    private func load(_ id: String) async {
        generation += 1
        let mine = generation
        state = .loading
        zone = nil
        zoneRequest = nil
        tick()
        let next: State
        do {
            next = .ready(try await api.planLink(id: id))
        } catch let error as APIError where error.code == "shared_plan_not_found" || error.status == 404 {
            next = .gone
        } catch {
            next = .failed(APIError.describe(error))
        }
        // A link opened after this one, or a closed page, wins over a late answer.
        guard mine == generation else { return }
        state = next
        askZone()
        await zoneRequest?.value
    }

    /// Quietly: without it the phone's own clock is the best there is.
    private func askZone() {
        guard let first = link?.plan.stops.first else { return }
        let mine = generation, time = localNow.localTimeString
        zoneRequest = Task {
            let sky = try? await api.context(location: first.coordinate, localTime: time)
            guard mine == generation else { return }
            if let known = sky?.timeZone, TimeZone(identifier: known) != nil { zone = known }
            zoneRequest = nil
        }
    }

    /// Before a trip is started with this day: waited for, briefly, and asked for again when the last
    /// attempt brought nothing.
    func zoneReady() async {
        guard zone == nil else { return }
        if zoneRequest == nil { askZone() }
        if let zoneRequest { await timers.wait(for: zoneRequest, atMost: PlannerModel.zoneWait) }
    }

    /// The day as a group gets it, with the clock at the place as far as it is known.
    var groupDay: (title: String, plan: TripPlan)? {
        guard let link else { return nil }
        let plan = link.plan
        return (link.title, TripPlan(date: plan.date, mode: plan.mode, timeZone: plan.timeZone ?? zone, startTime: plan.startTime, stops: plan.stops))
    }
}
