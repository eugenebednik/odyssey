import Foundation
import Observation

// The way back. One entry per step a person took, so that Back (the step bar, an X, the phone's own
// Back) goes one step back inside Odyssey instead of leaving it.
//
// An entry holds names and small numbers only. Never words, a place, a place id or a coordinate.

public enum Screen: String, Codable, CaseIterable, Sendable {
    case say, `where`, pick, day
}

/// Everything that lies over a screen. Those of a group trip are here too: Back closes them alike.
public enum Sheet: String, Codable, CaseIterable, Sendable {
    case `where`, when, reach, mode, newDay, share, sent, signIn, tripName, lastDay, menu
    case deleteAccount, leaveTrip, endTrip, removePlan
    /// Somebody who should not be in the trip, or a day that should not.
    case person, report, reportDay, removePerson
}

public struct Entry: Codable, Hashable, Sendable {
    /// A random number per launch: an entry of an earlier one has nothing to show any more.
    public var run: Int
    public var screen: Screen
    /// Which search is on screen, counted from 1. 0 = none.
    public var n: Int
    /// A row of the list is open. Which one is remembered in memory only.
    public var open: Bool
    /// A stop of the day is open. The same.
    public var edit: Bool
    public var sheet: Sheet?

    public init(run: Int, screen: Screen, n: Int = 0, open: Bool = false, edit: Bool = false, sheet: Sheet? = nil) {
        self.run = run
        self.screen = screen
        self.n = n
        self.open = open
        self.edit = edit
        self.sheet = sheet
    }
}

/// The planner's side of it: `listen` hands over the entry a person went back to.
@MainActor
public protocol Trail: AnyObject {
    func push(_ entry: Entry)
    func replace(_ entry: Entry)
    /// One step back; the planner is told through `listen`. False = there is nothing to go back to.
    @discardableResult func back() -> Bool
    /// Oldest first; the last one is what the app is on now.
    var entries: [Entry] { get }
    func listen(_ show: @escaping @MainActor (Entry?) -> Void)
}

/// A plain list: the one the apps use, and the tests.
@MainActor
@Observable
public final class MemoryTrail: Trail {
    public private(set) var entries: [Entry] = []
    @ObservationIgnored private var listeners: [@MainActor (Entry?) -> Void] = []

    public init() {}

    /// What the app is on now.
    public var current: Entry? { entries.last }

    public func push(_ entry: Entry) {
        entries.append(entry)
    }

    public func replace(_ entry: Entry) {
        _ = entries.popLast()
        entries.append(entry)
    }

    @discardableResult
    public func back() -> Bool {
        guard entries.count > 1 else { return false }
        entries.removeLast()
        for show in listeners { show(entries.last) }
        return true
    }

    public func listen(_ show: @escaping @MainActor (Entry?) -> Void) {
        listeners.append(show)
    }
}
