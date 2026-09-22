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

public struct LegalContent: Codable, Sendable, Equatable {
    public var app: String
    public var tagline: String
    public var authors: [String]
    public var year: Int
    /// Computed per request server-side, so the notice stays current on its own.
    public var copyright: String
    public var about: [String]
    public var privacy: [String]
    public var disclaimer: [LegalSection]
    public var attributions: [LegalAttribution]

    public init(
        app: String, tagline: String, authors: [String] = [], year: Int, copyright: String,
        about: [String] = [], privacy: [String] = [], disclaimer: [LegalSection] = [], attributions: [LegalAttribution] = []
    ) {
        self.app = app
        self.tagline = tagline
        self.authors = authors
        self.year = year
        self.copyright = copyright
        self.about = about
        self.privacy = privacy
        self.disclaimer = disclaimer
        self.attributions = attributions
    }

    /// Lists may be absent on an older payload — empty, not a decoding failure.
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        app = try container.decodeIfPresent(String.self, forKey: .app) ?? "Odyssey"
        tagline = try container.decodeIfPresent(String.self, forKey: .tagline) ?? ""
        authors = try container.decodeIfPresent([String].self, forKey: .authors) ?? []
        year = try container.decodeIfPresent(Int.self, forKey: .year) ?? Calendar(identifier: .gregorian).component(.year, from: Date())
        copyright = try container.decodeIfPresent(String.self, forKey: .copyright) ?? ""
        about = try container.decodeIfPresent([String].self, forKey: .about) ?? []
        privacy = try container.decodeIfPresent([String].self, forKey: .privacy) ?? []
        disclaimer = try container.decodeIfPresent([LegalSection].self, forKey: .disclaimer) ?? []
        attributions = try container.decodeIfPresent([LegalAttribution].self, forKey: .attributions) ?? []
    }

    /// The last known response, compiled in so the panel works before the first fetch and with
    /// no network at all. The server's copy wins whenever one has been fetched.
    public static let bundled: LegalContent = {
        (try? JSONDecoder().decode(LegalContent.self, from: Data(bundledJSON.utf8)))
            ?? LegalContent(app: "Odyssey", tagline: "What is open around you, right now.", year: 2026, copyright: "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.")
    }()

    static let bundledJSON = """
    {
      "app": "Odyssey",
      "tagline": "What is open around you, right now.",
      "authors": [
        "Roman Javadyan",
        "Eugene Bednik"
      ],
      "year": 2026,
      "copyright": "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
      "about": [
        "Odyssey is a travel companion. Tell it what you feel like doing — museums, a bike ride, somewhere to eat — and it works out where you are, what is actually open at the time you choose, and where those places sit on the map.",
        "Pick a few and it plans the day: a single loop out from where you are and back again, ordered to keep the travelling short and to reach each place while it is still open. You can export the result as a PDF to carry with you.",
        "Built by Roman Javadyan and Eugene Bednik."
      ],
      "privacy": [
        "Odyssey has no accounts and keeps no personal data. There is no profile, no history and no advertising.",
        "Your location and your request are used to answer the question in front of you. Searches are cached for a short time under a one-way hash of the rounded location and the request text, so a repeated search can be answered without asking the same question again. Nothing in that cache identifies you, and it expires on its own.",
        "Answering a search means sending the request and the surrounding area to the services listed below."
      ],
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
    """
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
