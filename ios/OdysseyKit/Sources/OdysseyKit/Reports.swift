import Foundation

// What somebody can say is wrong, in the words of the buttons. No words of their own: nobody has to
// read them, and nothing is kept that somebody wrote in anger.

public enum ReportReason: String, CaseIterable, Sendable {
    case unkind, offensive, stranger, other

    public var label: String {
        switch self {
        case .unkind: "Unkind or threatening"
        case .offensive: "Offensive name or words"
        case .stranger: "Nobody knows this person"
        case .other: "Something else"
        }
    }

    /// Of a day nobody is a stranger.
    public static func reasonsFor(day: Bool) -> [ReportReason] { allCases.filter { !day || $0 != .stranger } }

    /// "offensive name or words, something else": for the host, in a sentence. One that is not known yet
    /// is something else.
    public static func reported(_ reasons: [String]?) -> String? {
        guard let reasons, !reasons.isEmpty else { return nil }
        var words: [String] = []
        for label in reasons.map({ (ReportReason(rawValue: $0) ?? .other).label }) where !words.contains(label) { words.append(label) }
        return words.map { $0.prefix(1).lowercased() + $0.dropFirst() }.joined(separator: ", ")
    }
}

/// What Apple hands out when somebody confirms that it is them. The code is good once, and for five
/// minutes.
public struct AppleConfirmation: Codable, Sendable, Equatable {
    public let authorizationCode: String
    public let identityToken: String

    public init(authorizationCode: String, identityToken: String) {
        self.authorizationCode = authorizationCode
        self.identityToken = identityToken
    }
}

/// How it ended when Apple was asked.
public enum AppleAnswer: Sendable, Equatable {
    case confirmed(AppleConfirmation)
    /// Apple's sheet was closed: they have thought better of it.
    case cancelled
    /// There is nobody to ask, and that must not keep anybody from deleting their account.
    case unreachable
}
