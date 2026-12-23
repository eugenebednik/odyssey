import CoreGraphics
import Foundation

// Which pins show their name, and which shrink to a dot. A name that covers another pin, or runs
// under the panel, is worse than none: the list says it too. Pure, so that the live map, the
// placeholder and the other clients draw the same.

/// More important ones get their place first.
public enum PinRank: Int, Sendable, Comparable {
    case open, picked, other, closed

    public static func < (lhs: PinRank, rhs: PinRank) -> Bool { lhs.rawValue < rhs.rawValue }
}

public struct PinToPlace: Sendable, Equatable {
    public var id: String
    /// Where its foot stands, in points of the map.
    public var at: CGPoint
    public var rank: PinRank
    /// Width of its name as drawn, in points.
    public var nameWidth: Double

    public init(id: String, at: CGPoint, rank: PinRank, nameWidth: Double) {
        self.id = id
        self.at = at
        self.rank = rank
        self.nameWidth = nameWidth
    }
}

public struct PlacedPin: Sendable, Equatable {
    /// A small dot that still opens its row.
    public var dot: Bool
    /// Nil = only its number. Else how far the box is shifted sideways, so that it fits.
    public var nameShift: Double?

    public init(dot: Bool, nameShift: Double? = nil) {
        self.dot = dot
        self.nameShift = nameShift
    }
}

public enum PinLabels {
    /// From this width of the window on there is room for names at all.
    public static let namesFromWidth = 1_000.0
    /// A longer name ends in "…".
    public static let nameMaxWidth = 210.0

    // The box with the number stands on a 12 pt stem and is 30 pt high.
    private static let headHalf = 15.0
    private static let headTop = 42.0
    private static let headBottom = 12.0
    /// Number, gap and padding beside the name.
    private static let nameExtra = 42.0
    private static let edge = 6.0

    private static func box(_ at: CGPoint, half: Double, pad: Double, shift: Double = 0) -> CGRect {
        CGRect(
            x: at.x + shift - half - pad, y: at.y - headTop - pad,
            width: (half + pad) * 2, height: headTop - headBottom + pad * 2
        )
    }

    private static func square(_ at: CGPoint, half: Double) -> CGRect {
        CGRect(x: at.x - half, y: at.y - half, width: half * 2, height: half * 2)
    }

    private static func touches(_ a: CGRect, _ b: CGRect) -> Bool {
        a.minX < b.maxX && a.maxX > b.minX && a.minY < b.maxY && a.maxY > b.minY
    }

    /// `free` is the part of the map nothing lies over, `you` the person's own mark, which no pin
    /// may cover either.
    public static func place(_ pins: [PinToPlace], free: CGRect, names: Bool, you: CGPoint? = nil) -> [String: PlacedPin] {
        let byRank = pins.enumerated()
            .sorted { ($0.element.rank, $0.offset) < ($1.element.rank, $1.offset) }
            .map(\.element)
        var placed: [String: PlacedPin] = [:]

        // A pin that would hide a more important one shrinks, so that no number is ever covered.
        // Those that are open or picked never do.
        var heads: [CGRect] = you.map { [square($0, half: 9)] } ?? []
        for pin in byRank {
            let head = box(pin.at, half: headHalf - 2, pad: 0)
            let dot = pin.rank > .picked && heads.contains { touches(head, $0) }
            if !dot { heads.append(head) }
            placed[pin.id] = PlacedPin(dot: dot)
        }
        guard names else { return placed }

        var taken: [String: CGRect] = [:]
        for pin in pins {
            taken[pin.id] = placed[pin.id]?.dot == true ? square(pin.at, half: 7) : box(pin.at, half: headHalf, pad: 2)
        }
        // With its label under it.
        if let you { taken[""] = CGRect(x: you.x - 22, y: you.y - 8, width: 44, height: 40) }

        for pin in byRank where placed[pin.id]?.dot == false {
            let half = (min(nameMaxWidth, pin.nameWidth) + nameExtra) / 2
            // Over its stem, or out to one side as far as the stem still meets it.
            let reach = half - headHalf
            for shift in [0, reach, -reach] {
                let spot = box(pin.at, half: half, pad: 3, shift: shift)
                if spot.minX <= free.minX + edge || spot.maxX >= free.maxX - edge { continue }
                if taken.contains(where: { $0.key != pin.id && touches(spot, $0.value) }) { continue }
                placed[pin.id]?.nameShift = shift
                taken[pin.id] = spot
                break
            }
        }
        return placed
    }
}
