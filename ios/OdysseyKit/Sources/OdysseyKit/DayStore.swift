import Foundation

// The day somebody is putting together, kept on their own phone so that closing the app does not lose
// it. It is never sent anywhere by being kept. What is NOT in it is as much the point: no words of a
// search, no result lists, no messages, and nobody's position in a group trip.

public struct StoredDay: Codable, Sendable, Equatable {
    public static let currentVersion = 1
    /// Never kept longer than this after the last change, whatever day it is for.
    public static let maxDays = 30

    public var version: Int
    /// When it was last changed.
    public var changedAt: Date
    public var picks: [Venue]
    public var day: Day?
    public var place: LocationResult
    public var placeSource: PlaceSource
    public var zone: String?
    public var when: When
    public var reach: Reach
    public var dayMode: TravelMode?
    /// A change by hand that the server had not answered yet: worked out when Odyssey is opened
    /// again. `picks` and `day` are still those from before it.
    public var draft: Draft?

    public init(
        changedAt: Date, picks: [Venue], day: Day?, place: LocationResult, placeSource: PlaceSource,
        zone: String?, when: When, reach: Reach, dayMode: TravelMode?, draft: Draft? = nil
    ) {
        version = Self.currentVersion
        self.changedAt = changedAt
        self.picks = picks
        self.day = day
        self.place = place
        self.placeSource = placeSource
        self.zone = zone
        self.when = when
        self.reach = reach
        self.dayMode = dayMode
        self.draft = draft
    }

    /// The date at the place at a moment; by `device`'s clock as long as the place's is not known.
    private func date(of moment: Date, device: TimeZone) -> String {
        WallClock(date: moment, in: zone.flatMap(TimeZone.init(identifier:)) ?? device).dateKey
    }

    /// The last date it is kept for: the day after the one it is about, by the clock at the place.
    public func keptUntil(device: TimeZone = .current) -> String {
        let changedOn = date(of: changedAt, device: device)
        var about = changedOn
        if case .at(let time) = when { about = time.dateKey }
        if let day {
            // The day asked for is about its own date, however late something was changed.
            let isMade = day.basis.when == when && day.basis.ids == picks.map(\.id).sorted()
            about = isMade ? day.response.date : max(about, day.response.date)
        }
        return min(CalendarDay.adding(1, to: about), CalendarDay.adding(Self.maxDays, to: changedOn))
    }

    public func isOver(at now: Date, device: TimeZone = .current) -> Bool {
        date(of: now, device: device) > keptUntil(device: device)
    }

    // MARK: Reading it back

    /// What comes out of storage is untrusted: another version of the app wrote it. What does not
    /// fit is no day at all.
    public static func parse(_ data: Data) -> StoredDay? {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard var stored = try? decoder.decode(StoredDay.self, from: data) else { return nil }
        // One bad link is no reason to lose the place, let alone the day.
        for index in stored.picks.indices {
            if !isWebAddress(stored.picks[index].googleMapsUrl) { stored.picks[index].googleMapsUrl = "" }
            if !isWebAddress(stored.picks[index].websiteUrl) { stored.picks[index].websiteUrl = nil }
        }
        // Neither is a change that does not belong to it.
        if !stored.draftFits { stored.draft = nil }
        return stored.fits ? stored : nil
    }

    /// Throws for what `parse` would not take back: nobody may be told that it is kept.
    public func encoded() throws -> Data {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        let data = try encoder.encode(self)
        guard Self.parse(data) != nil else { throw CocoaError(.coderInvalidValue) }
        return data
    }

    /// The types are right by now; this is about the values. Without a picked place there is no
    /// day: a place and settings alone are not kept.
    private var fits: Bool {
        version == Self.currentVersion
            && (1...PlannerModel.maxStops).contains(picks.count)
            && picks.allSatisfy(Self.fits)
            && Self.isOnTheGlobe(place.coordinate)
            && reach.isKnown
            && (day.map(Self.fits) ?? true)
    }

    private var draftFits: Bool {
        guard let draft else { return true }
        guard let day, !draft.order.isEmpty, Set(draft.order).count == draft.order.count else { return false }
        return draft.order.allSatisfy { id in picks.contains { $0.id == id } && day.response.stops.contains { $0.id == id } }
            && draft.dwell.values.allSatisfy(PlannerModel.stayRange.contains)
    }

    private static func isOnTheGlobe(_ at: Coordinate) -> Bool {
        abs(at.lat) <= 90 && abs(at.lng) <= 180
    }

    private static func isDate(_ text: String) -> Bool {
        CalendarDay.fields(text) != nil
    }

    private static func areTimes(_ texts: String...) -> Bool {
        texts.allSatisfy { HoursLogic.minutes($0) != nil }
    }

    /// It is opened when somebody taps it: "javascript:" or "tel:" is not a web address.
    private static func isWebAddress(_ text: String?) -> Bool {
        guard let text, let url = URL(string: text), let host = url.host() else { return false }
        return ["http", "https"].contains(url.scheme?.lowercased()) && !host.isEmpty
    }

    private static func fits(_ windows: [HoursWindow]) -> Bool {
        windows.count <= 10 && windows.allSatisfy { areTimes($0.open, $0.close) }
    }

    private static func fits(_ venue: Venue) -> Bool {
        isOnTheGlobe(venue.location) && fits(venue.hours.today)
            && (venue.hours.week ?? []).allSatisfy { isDate($0.date) && fits($0.windows) }
            && (venue.hours.usual ?? []).allSatisfy { fits($0.windows) }
    }

    private static func fits(_ day: Day) -> Bool {
        let plan = day.response
        return (1...PlannerModel.maxStops).contains(plan.stops.count)
            && isDate(plan.date) && areTimes(plan.startTime, plan.endTime, plan.returnLeg.arrive)
            && plan.stops.allSatisfy { isOnTheGlobe($0.location) && areTimes($0.arrive, $0.depart) }
            && isOnTheGlobe(day.basis.place) && isOnTheGlobe(day.place.coordinate)
            && day.basis.ids.count <= PlannerModel.maxStops
    }
}

/// Where it is kept: the app's private storage. All of it may fail, and everything has to work
/// without it.
@MainActor
public protocol DayStore: AnyObject {
    /// Nil when there is none. What does not fit is removed and counts as none.
    func load() -> StoredDay?
    /// False = it could not be kept, so nobody may be told that it was.
    func save(_ day: StoredDay) -> Bool
    func clear()
}

/// One file in Application Support: readable only while the phone is unlocked, never part of a
/// backup, never synced.
@MainActor
public final class FileDayStore: DayStore {
    public let file: URL

    /// `directory` is made when it is not there yet; the app's own private one unless a test says
    /// otherwise.
    public init(directory: URL? = nil) {
        let home = directory ?? URL.applicationSupportDirectory.appending(path: "Odyssey", directoryHint: .isDirectory)
        file = home.appending(path: "day.json", directoryHint: .notDirectory)
    }

    public func load() -> StoredDay? {
        // Not there, or the phone is locked. The second is no reason to throw anything away.
        guard let data = try? Data(contentsOf: file) else { return nil }
        guard let stored = StoredDay.parse(data) else {
            clear()
            return nil
        }
        return stored
    }

    public func save(_ day: StoredDay) -> Bool {
        do {
            var directory = file.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try leaveOutOfBackups(&directory)
            try day.encoded().write(to: file, options: [.atomic, .completeFileProtection])
            // Set on the file as well, and each time: an atomic write makes a new one.
            var written = file
            try leaveOutOfBackups(&written)
            return true
        } catch CocoaError.fileWriteNoPermission {
            // Locked, a moment after the last tap. What was kept before is still theirs, and the
            // planner tries again when Odyssey is back on screen.
            return false
        } catch {
            // Full, or not allowed. An older day that is still there would come back in place of
            // this one.
            clear()
            return false
        }
    }

    public func clear() {
        try? FileManager.default.removeItem(at: file)
    }

    private func leaveOutOfBackups(_ url: inout URL) throws {
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try url.setResourceValues(values)
    }
}

/// For tests and previews: nothing leaves the process.
@MainActor
public final class MemoryDayStore: DayStore {
    /// What would be in the file.
    public var data: Data?
    /// False = as a phone without room.
    public var works: Bool

    public init(_ stored: StoredDay? = nil, works: Bool = true) {
        self.works = works
        data = try? stored?.encoded()
    }

    public func load() -> StoredDay? {
        guard works, let data else { return nil }
        guard let stored = StoredDay.parse(data) else {
            clear()
            return nil
        }
        return stored
    }

    public func save(_ day: StoredDay) -> Bool {
        guard works, let encoded = try? day.encoded() else {
            clear()
            return false
        }
        data = encoded
        return true
    }

    public func clear() {
        data = nil
    }
}
