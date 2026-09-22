import Foundation
import Observation

// The About / Legal text lives server-side so the web and iPhone apps cannot drift apart, and is
// cached aggressively: it changes at most once in a while, and the panel has to work offline.

public struct LegalSection: Codable, Sendable, Equatable, Identifiable {
    public var heading: String
    public var body: String

    public init(heading: String, body: String) {
        self.heading = heading
        self.body = body
    }

    public var id: String { heading }
}

public struct LegalAttribution: Codable, Sendable, Equatable, Identifiable {
    public var name: String
    public var detail: String

    public init(name: String, detail: String) {
        self.name = name
        self.detail = detail
    }

    public var id: String { name }
}

/// One entry in the cookies-and-storage table: what is kept, where, why and for how long.
public struct LegalStorageItem: Codable, Sendable, Equatable, Identifiable {
    public var name: String
    public var kind: String
    public var purpose: String
    public var retention: String

    public init(name: String, kind: String, purpose: String, retention: String) {
        self.name = name
        self.kind = kind
        self.purpose = purpose
        self.retention = retention
    }

    public var id: String { name }
}

/// A prose summary plus, for cookies, the table of what is stored.
public struct LegalPolicy<Detail: Codable & Sendable & Equatable>: Codable, Sendable, Equatable {
    public var summary: [String]
    public var detail: [Detail]

    public init(summary: [String] = [], detail: [Detail] = []) {
        self.summary = summary
        self.detail = detail
    }

    public var isEmpty: Bool { summary.isEmpty && detail.isEmpty }
}

public struct LegalContent: Codable, Sendable, Equatable {
    public var app: String
    public var tagline: String
    public var authors: [String]
    public var year: Int
    /// Computed per request server-side, so the notice stays current on its own.
    public var copyright: String
    /// Where a privacy or GDPR rights request goes.
    public var contactEmail: String
    public var about: [String]
    public var privacy: LegalPolicy<LegalSection>
    public var cookies: LegalPolicy<LegalStorageItem>
    public var disclaimer: [LegalSection]
    public var attributions: [LegalAttribution]

    public init(
        app: String, tagline: String, authors: [String] = [], year: Int, copyright: String,
        contactEmail: String = "", about: [String] = [], privacy: LegalPolicy<LegalSection> = .init(),
        cookies: LegalPolicy<LegalStorageItem> = .init(), disclaimer: [LegalSection] = [],
        attributions: [LegalAttribution] = []
    ) {
        self.app = app
        self.tagline = tagline
        self.authors = authors
        self.year = year
        self.copyright = copyright
        self.contactEmail = contactEmail
        self.about = about
        self.privacy = privacy
        self.cookies = cookies
        self.disclaimer = disclaimer
        self.attributions = attributions
    }

    /// Spelled out rather than synthesised: the nested policies are decoded by hand below,
    /// which needs these keys to be nameable.
    enum CodingKeys: String, CodingKey {
        case app, tagline, authors, year, copyright, contactEmail, about, privacy, cookies, disclaimer, attributions
    }

    /// Lists may be absent on an older payload — empty, not a decoding failure.
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        app = try container.decodeIfPresent(String.self, forKey: .app) ?? "Odyssey"
        tagline = try container.decodeIfPresent(String.self, forKey: .tagline) ?? ""
        authors = try container.decodeIfPresent([String].self, forKey: .authors) ?? []
        year = try container.decodeIfPresent(Int.self, forKey: .year) ?? Calendar(identifier: .gregorian).component(.year, from: Date())
        copyright = try container.decodeIfPresent(String.self, forKey: .copyright) ?? ""
        contactEmail = try container.decodeIfPresent(String.self, forKey: .contactEmail) ?? ""
        about = try container.decodeIfPresent([String].self, forKey: .about) ?? []
        privacy = Self.policy(container, CodingKeys.privacy, itemsKey: "sections")
        cookies = Self.policy(container, CodingKeys.cookies, itemsKey: "items")
        disclaimer = try container.decodeIfPresent([LegalSection].self, forKey: .disclaimer) ?? []
        attributions = try container.decodeIfPresent([LegalAttribution].self, forKey: .attributions) ?? []
    }

    /// Mirrors `init(from:)`, and has to: encoding used to be synthesised, which wrote
    /// `LegalPolicy`'s own property name — `detail` — where the decoder looks for "sections"
    /// and "items". Nothing noticed until a copy made the round trip, and
    /// `UserDefaultsLegalStore` re-encodes the fetched content to keep it between launches. So
    /// from the second launch on, the privacy sections and the cookies table came back empty
    /// and the panel rendered prose alone, looking finished.
    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(app, forKey: .app)
        try container.encode(tagline, forKey: .tagline)
        try container.encode(authors, forKey: .authors)
        try container.encode(year, forKey: .year)
        try container.encode(copyright, forKey: .copyright)
        try container.encode(contactEmail, forKey: .contactEmail)
        try container.encode(about, forKey: .about)
        try Self.encodePolicy(privacy, into: &container, forKey: .privacy, itemsKey: "sections")
        try Self.encodePolicy(cookies, into: &container, forKey: .cookies, itemsKey: "items")
        try container.encode(disclaimer, forKey: .disclaimer)
        try container.encode(attributions, forKey: .attributions)
    }

    private static func encodePolicy<Detail: Codable & Sendable & Equatable>(
        _ policy: LegalPolicy<Detail>, into container: inout KeyedEncodingContainer<CodingKeys>,
        forKey key: CodingKeys, itemsKey: String
    ) throws {
        guard let summaryKey = PolicyKey(stringValue: "summary"),
              let detailKey = PolicyKey(stringValue: itemsKey)
        else { return }
        var nested = container.nestedContainer(keyedBy: PolicyKey.self, forKey: key)
        try nested.encode(policy.summary, forKey: summaryKey)
        try nested.encode(policy.detail, forKey: detailKey)
    }

    /// The API nests each policy under its own item key ("sections", "items"); an older
    /// payload may send a bare array of strings, which still decodes as a summary.
    private static func policy<Detail: Codable & Sendable & Equatable>(
        _ container: KeyedDecodingContainer<CodingKeys>, _ key: CodingKeys, itemsKey: String
    ) -> LegalPolicy<Detail> {
        // An older payload sent a bare array of strings; that still reads as a summary.
        if let strings = try? container.decode([String].self, forKey: key) {
            return LegalPolicy(summary: strings)
        }
        guard let nested = try? container.nestedContainer(keyedBy: PolicyKey.self, forKey: key),
              let summaryKey = PolicyKey(stringValue: "summary"),
              let detailKey = PolicyKey(stringValue: itemsKey)
        else {
            return LegalPolicy()
        }
        let summary = (try? nested.decode([String].self, forKey: summaryKey)) ?? []
        var detail = (try? nested.decode([Detail].self, forKey: detailKey)) ?? []
        // A copy stored by the build that encoded this as "detail" still reads, so an installed
        // app heals on the next launch instead of waiting for a fetch to replace the cache.
        if detail.isEmpty, let storedKey = PolicyKey(stringValue: "detail") {
            detail = (try? nested.decode([Detail].self, forKey: storedKey)) ?? []
        }
        return LegalPolicy(summary: summary, detail: detail)
    }

    private struct PolicyKey: CodingKey {
        var stringValue: String
        var intValue: Int? { nil }
        init?(stringValue: String) { self.stringValue = stringValue }
        init?(intValue: Int) { nil }
    }

    /// The last known response, compiled in so the panel works before the first fetch and with
    /// no network at all. The server's copy wins whenever one has been fetched.
    public static let bundled: LegalContent = {
        (try? JSONDecoder().decode(LegalContent.self, from: Data(bundledJSON.utf8)))
            ?? LegalContent(app: "Odyssey", tagline: "What is open around you, right now.", year: 2026, copyright: "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.")
    }()

    static let bundledJSON = #"""
    {
      "app": "Odyssey",
      "tagline": "What is open around you, right now.",
      "authors": [
        "Roman Javadyan",
        "Eugene Bednik"
      ],
      "year": 2026,
      "copyright": "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
      "contactEmail": "zaedra.eve@gmail.com",
      "about": [
        "Odyssey is a travel companion. Tell it what you feel like doing — museums, a bike ride, somewhere to eat — and it works out where you are, what is actually open at the time you choose, and where those places sit on the map.",
        "Pick a few and it plans the day: a single loop out from where you are and back again, ordered to keep the travelling short and to reach each place while it is still open. You can export the result as a PDF to carry with you.",
        "Built by Roman Javadyan and Eugene Bednik."
      ],
      "privacy": {
        "summary": [
          "Odyssey has no accounts, no profiles and no advertising, and it stores no personal data about you. There is nothing to log into and nothing to delete.",
          "It needs two things to answer a question: roughly where you are, and what you asked for. Both are used for that answer and then let go."
        ],
        "sections": [
          {
            "heading": "What is collected, and why",
            "body": "Your approximate location — from your device, or whatever place you type in — and the words of your request, plus your device clock and the display choices you make. These exist to answer the question in front of you: to find what is open near you at the time you picked, and to order a route between the places you choose. Nothing is collected for any other purpose."
          },
          {
            "heading": "What is not collected",
            "body": "No name, email address, phone number, account or password. No advertising or analytics identifiers, no cross-site tracking, no device fingerprinting, and no history of your searches or your movements. We cannot tell one visitor from another, and we do not try to."
          },
          {
            "heading": "Lawful basis",
            "body": "Processing your location and request is necessary to deliver the service you have asked for at the moment you ask for it. Where consent is the appropriate basis — for example your browser or phone asking whether to share your location — you give it to your device, and you can withdraw it there at any time. Odyssey works without location access: you can type a place instead."
          },
          {
            "heading": "Who else sees it",
            "body": "Answering a search means sending the search area and your request to the services listed under \"Data and services\" below: Google Maps Platform for places, addresses, opening hours, travel times and the map itself, and a large language model provider for interpreting the request and writing the descriptions. They act as processors for that request and are bound by their own terms; we ask the model provider not to retain the request for training. Nothing is sold, rented or shared with anyone for marketing."
          },
          {
            "heading": "How long anything is kept",
            "body": "Answers are cached briefly — around fifteen minutes — under a one-way hash of a rounded location and the request text, so that repeating a search does not repeat the work. That cache holds no identifier of any kind and expires by itself. Review text from venues is never cached or stored. Server logs record that a request happened, not what it contained: coordinates never appear in a URL or a log line."
          },
          {
            "heading": "Your rights",
            "body": "Under the GDPR and similar laws you may ask for access to, correction of, or erasure of your personal data, and may object to its processing or ask for it to be restricted or ported. Requests go to zaedra.eve@gmail.com. Because Odyssey holds nothing that identifies you, there is in practice nothing for us to hand over, correct or erase. The display choices kept in your browser are removed whenever you clear your browser data, and you can revoke location access in your browser or phone settings. You may also complain to your local data protection authority."
          },
          {
            "heading": "Children",
            "body": "Odyssey is not directed at children and asks for no personal information from anyone, of any age."
          },
          {
            "heading": "Changes and contact",
            "body": "If this policy changes, the version here changes with it — it is served live rather than bundled, so what you are reading is current. For any privacy question, or to exercise any of the rights above, write to zaedra.eve@gmail.com. We will answer within one month, as the GDPR requires."
          }
        ]
      },
      "cookies": {
        "summary": [
          "Odyssey sets no cookies. There is no analytics, no advertising and no tracking of any kind, and nothing is shared with anyone for those purposes.",
          "Two things are kept on your device so the app behaves the way you left it — in local storage in your browser, or in the app's own settings on a phone. Both stay on your device, are readable only by Odyssey, and are never sent to us. Clearing your browser data, or the app's data, removes them.",
          "Because these only remember choices you made yourself, they are what the ePrivacy rules call strictly necessary, and no consent is required for them. We tell you about them anyway.",
          "The map is loaded from Google Maps, and Google may set its own cookies or storage when it does. That is outside our control and is governed by Google's own privacy policy."
        ],
        "items": [
          {
            "name": "odyssey.prefs",
            "kind": "On your device · first-party",
            "purpose": "Your display choices: search radius, kilometres or miles, °C or °F, the 12- or 24-hour clock, and walking or driving. Nothing about you or where you have been.",
            "retention": "Until you clear your browser or app data."
          },
          {
            "name": "odyssey.legal",
            "kind": "On your device · first-party",
            "purpose": "A copy of this notice and its version tag, so the About and Legal panels open instantly and work offline.",
            "retention": "Until you clear your browser or app data."
          },
          {
            "name": "Session token",
            "kind": "In memory only",
            "purpose": "A short-lived anonymous token that lets the app call our API. It is held in memory, never written to disk, and identifies a session rather than a person.",
            "retention": "Discarded when you close the tab or quit the app."
          }
        ]
      },
      "disclaimer": [
        {
          "heading": "No warranty",
          "body": "Odyssey is provided as is and as available, without warranty of any kind, whether express or implied, including any implied warranty of merchantability, fitness for a particular purpose or non-infringement. We do not promise that it will be accurate, available or uninterrupted."
        },
        {
          "heading": "Information can be wrong",
          "body": "Opening hours, addresses, ratings, travel times and suggestions come from third-party sources and from automated language models. They may be incomplete, out of date or simply incorrect. Confirm opening hours, prices, access and suitability with the venue itself before you set out, and treat every time and distance shown here as an estimate rather than a promise."
        },
        {
          "heading": "Your decisions are your own",
          "body": "You are responsible for your own safety and for what you choose to do, where you travel and how you get there. Obey local laws, road rules and posted guidance, take sensible precautions, and do not use the app while driving or otherwise operating a vehicle."
        },
        {
          "heading": "Limitation of liability",
          "body": "To the maximum extent permitted by law, the authors of Odyssey accept no liability for any loss, damage, injury, cost, delay or inconvenience arising out of or connected with your use of the app or your reliance on anything it shows you, whether direct, indirect, incidental, special or consequential, and whether or not such loss was foreseeable."
        },
        {
          "heading": "No affiliation or endorsement",
          "body": "Odyssey is not affiliated with, endorsed by, sponsored by or acting on behalf of any venue, business or organisation it lists. Appearing in a result or a plan is not a recommendation, and names and trade marks belong to their respective owners."
        },
        {
          "heading": "Where local law says otherwise",
          "body": "Some jurisdictions do not allow the exclusion of certain warranties or the limitation of certain liabilities, so parts of the above may not apply to you. Nothing here excludes or limits any liability that cannot lawfully be excluded or limited, including liability for death or personal injury caused by negligence, or for fraud."
        }
      ],
      "attributions": [
        {
          "name": "Google Maps Platform",
          "detail": "Maps, places, addresses, opening hours, ratings, travel times and weather. Subject to Google’s own terms."
        },
        {
          "name": "Large language models",
          "detail": "Descriptions, summaries and day plans are generated automatically. Suggestions of what to try are checked against the venue’s own reviews before they are shown, and labelled with where they came from."
        }
      ]
    }
    """#
}

/// What a conditional GET came back with.
public enum LegalFetch: Sendable, Equatable {
    case modified(LegalContent, etag: String?)
    /// `304`: the stored copy is still current.
    case notModified
}

/// Where the fetched copy is kept between launches. Not user data — the same public text
/// everyone receives.
public protocol LegalStoring: Sendable {
    func load() -> (content: LegalContent, etag: String?)?
    func save(_ content: LegalContent, etag: String?)
    /// A 304 refreshes nothing but the knowledge that the copy is current.
    func touch(etag: String?)
}

public final class UserDefaultsLegalStore: LegalStoring, @unchecked Sendable {
    private let defaults: UserDefaults
    private let contentKey = "odyssey.legal.payload"
    private let etagKey = "odyssey.legal.etag"

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func load() -> (content: LegalContent, etag: String?)? {
        guard let data = defaults.data(forKey: contentKey),
              let content = try? JSONDecoder().decode(LegalContent.self, from: data)
        else { return nil }
        return (content, defaults.string(forKey: etagKey))
    }

    public func save(_ content: LegalContent, etag: String?) {
        guard let data = try? JSONEncoder().encode(content) else { return }
        defaults.set(data, forKey: contentKey)
        if let etag {
            defaults.set(etag, forKey: etagKey)
        } else {
            defaults.removeObject(forKey: etagKey)
        }
    }

    public func touch(etag: String?) {
        guard defaults.data(forKey: contentKey) != nil, let etag else { return }
        defaults.set(etag, forKey: etagKey)
    }
}

/// Feeds the About / Legal panel. Renders instantly from the stored (or bundled) copy and
/// revalidates once per launch in the background — never blocking anything.
@MainActor
@Observable
public final class LegalModel {
    public private(set) var content: LegalContent
    /// True once this launch has fetched or revalidated; the panel does not wait for it.
    public private(set) var hasRefreshed = false

    @ObservationIgnored private let api: OdysseyAPI
    @ObservationIgnored private let store: LegalStoring
    @ObservationIgnored private var etag: String?
    @ObservationIgnored private var refreshing = false

    public init(api: OdysseyAPI, store: LegalStoring = UserDefaultsLegalStore()) {
        self.api = api
        self.store = store
        if let stored = store.load() {
            content = stored.content
            etag = stored.etag
        } else {
            content = .bundled
        }
    }

    /// At most one network call per launch. Failures are silent: whatever is on screen stays.
    public func refreshOnce() async {
        guard !hasRefreshed, !refreshing else { return }
        refreshing = true
        defer { refreshing = false }

        do {
            switch try await api.legal(ifNoneMatch: etag) {
            case .modified(let fresh, let newETag):
                content = fresh
                etag = newETag
                store.save(fresh, etag: newETag)
            case .notModified:
                store.touch(etag: etag)
            }
            hasRefreshed = true
        } catch {
            // Offline, rate-limited, anything: the stored or bundled copy is already showing.
        }
    }

    /// The footer's copyright line.
    public var copyright: String { content.copyright }
}
