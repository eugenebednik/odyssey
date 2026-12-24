import Foundation
import Testing
@testable import OdysseyKit

private let payload = """
{
  "updated": "2099-01-01",
  "app": "Odyssey",
  "tagline": "What is open around you, right now.",
  "authors": ["Roman Javadyan", "Eugene Bednik"],
  "year": 2026,
  "copyright": "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
  "about": ["Odyssey is a travel companion.", "Pick a few and it plans the day."],
  "privacy": ["Odyssey has no accounts and keeps no personal data."],
  "disclaimer": [ { "heading": "No warranty", "body": "Provided as is." } ],
  "attributions": [ { "name": "Google Maps Platform", "detail": "Maps, places, hours." } ]
}
"""

private let nestedPayload = #"""
{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c","contactUrl":"https://a.example/contact",
 "privacy":{"summary":["No accounts."],"sections":[{"heading":"Your rights","body":"Write through https://a.example/contact."}]},
 "cookies":{"summary":["No cookies."],"items":[{"name":"odyssey.prefs","kind":"Local storage","purpose":"Choices.","retention":"Until cleared."}]}}
"""#

/// The shape the synthesised encoder wrote into UserDefaults before `encode(to:)` existed.
private let legacyStoredPayload = #"""
{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c",
 "cookies":{"summary":["No cookies."],"detail":[{"name":"odyssey.prefs","kind":"Local storage","purpose":"Choices.","retention":"Until cleared."}]}}
"""#

@Suite("Legal content: decoding and the bundled copy")
struct LegalContentTests {
    @Test func decodesTheContractPayload() throws {
        let content = try APIClient.decode(LegalContent.self, from: Data(payload.utf8))
        #expect(content.app == "Odyssey")
        #expect(content.tagline == "What is open around you, right now.")
        #expect(content.authors == ["Roman Javadyan", "Eugene Bednik"])
        #expect(content.year == 2026)
        #expect(content.copyright == "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.")
        #expect(content.about.count == 2)
        #expect(content.privacy.summary == ["Odyssey has no accounts and keeps no personal data."])
        #expect(content.disclaimer == [LegalSection(heading: "No warranty", body: "Provided as is.")])
        #expect(content.attributions == [LegalAttribution(name: "Google Maps Platform", detail: "Maps, places, hours.")])
    }

    @Test func nestedPoliciesDecode() throws {
        let json = #"""
        {"app":"Odyssey","tagline":"t","year":2026,"copyright":"c","contactUrl":"https://a.example/contact",
         "privacy":{"summary":["No accounts."],"sections":[{"heading":"Your rights","body":"Write through https://a.example/contact."}]},
         "cookies":{"summary":["No cookies."],"items":[{"name":"odyssey.prefs","kind":"Local storage","purpose":"Choices.","retention":"Until cleared."}]}}
        """#
        let content = try APIClient.decode(LegalContent.self, from: Data(json.utf8))

        #expect(content.contactUrl == "https://a.example/contact")
        #expect(content.privacy.summary == ["No accounts."])
        #expect(content.privacy.detail.first?.heading == "Your rights")
        #expect(content.cookies.detail.first?.name == "odyssey.prefs")
        #expect(content.cookies.detail.first?.retention == "Until cleared.")
    }

    @Test func aBarePolicyArrayStillReadsAsASummary() throws {
        // Tolerates the shape the API used before the policies gained their own sections.
        let json = #"{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c","privacy":["Old flat text."]}"#
        let content = try APIClient.decode(LegalContent.self, from: Data(json.utf8))

        #expect(content.privacy.summary == ["Old flat text."])
        #expect(content.privacy.detail.isEmpty)
    }

    // UserDefaultsLegalStore keeps the fetched copy by re-encoding it, so anything the encoder
    // drops is gone from the second launch onwards — which is how the cookies table and the
    // privacy sections went missing on a device while the first run looked correct.
    @Test func aStoredCopySurvivesTheRoundTrip() throws {
        let original = try APIClient.decode(LegalContent.self, from: Data(nestedPayload.utf8))

        let encoded = try JSONEncoder().encode(original)
        let reloaded = try JSONDecoder().decode(LegalContent.self, from: encoded)

        // Stored under the API's own key names, so the cached copy and a fresh response are the
        // same shape. Synthesised encoding wrote LegalPolicy's property name, "detail", instead.
        let json = try #require(String(data: encoded, encoding: .utf8))
        #expect(json.contains("\"items\""))
        #expect(json.contains("\"sections\""))
        #expect(!json.contains("\"detail\""))
        #expect(reloaded == original)
        #expect(reloaded.privacy.detail.first?.heading == "Your rights")
        #expect(reloaded.cookies.detail.first?.name == "odyssey.prefs")
    }

    // A copy already stored in the shape the old encoder wrote still reads, so an app that has
    // been run before heals on its next launch rather than showing prose with no table.
    @Test func aCopyStoredUnderTheOldKeyStillReads() throws {
        let content = try JSONDecoder().decode(LegalContent.self, from: Data(legacyStoredPayload.utf8))

        #expect(content.cookies.detail.first?.name == "odyssey.prefs")
    }

    // The compiled-in copy is what the panel shows before the first fetch, so it has to carry
    // the cookies table too — not just the prose. Decoding of that nested shape is covered by
    // nestedPoliciesDecode above; this guards the bundled copy going stale against it.
    @Test func theBundledCopyCarriesTheCookiesTable() {
        let names = LegalContent.bundled.cookies.detail.map(\.name)

        // Every durable thing Odyssey puts on a device, including the day itself and what
        // came with accounts and group trips. Named rather than counted, so adding one is a deliberate act.
        #expect(names.contains("odyssey.prefs"))
        #expect(names.contains("odyssey.legal"))
        #expect(names.contains("Sign-in token"))
        #expect(names.contains("Trip pass"))
        #expect(names.contains("odyssey.day"))
        #expect(names.contains("The trip you left"))
    }

    // The day is kept on the phone. A text that says nothing is stored would be untrue, and so
    // would one that does not say for how long and how to clear it.
    @Test func theBundledCopySaysThatTheDayStaysOnThisPhone() throws {
        let bundled = LegalContent.bundled
        #expect(bundled.privacy.summary.contains { $0.contains("on your own phone") && $0.contains("you can clear them whenever you like") })
        let section = try #require(bundled.privacy.detail.first { $0.heading == "The day kept on your own device" })
        #expect(section.body.contains("Clear my day"))
        #expect(section.body.contains("30 days"))
        let row = try #require(bundled.cookies.detail.first { $0.name == "odyssey.day" })
        #expect(row.purpose.contains("Not the words of your searches"))
        #expect(row.retention.contains("sign out"))
    }

    @Test func missingListsDecodeAsEmpty() throws {
        let sparse = try APIClient.decode(LegalContent.self, from: Data(#"{"app":"Odyssey","tagline":"t","year":2026,"copyright":"c"}"#.utf8))
        #expect(sparse.about.isEmpty)
        #expect(sparse.privacy.isEmpty)
        #expect(sparse.disclaimer.isEmpty)
        #expect(sparse.attributions.isEmpty)
        #expect(sparse.authors.isEmpty)
    }

    @Test func theBundledCopyIsUsable() {
        let bundled = LegalContent.bundled
        #expect(bundled.app == "Odyssey")
        #expect(!bundled.tagline.isEmpty)
        #expect(!bundled.copyright.isEmpty)
        #expect(bundled.about.count >= 2)
        #expect(!bundled.privacy.isEmpty)
        #expect(bundled.privacy.detail.count >= 5)
        #expect(bundled.privacy.detail.allSatisfy { !$0.heading.isEmpty && !$0.body.isEmpty })
        #expect(!bundled.cookies.isEmpty)
        #expect(bundled.cookies.detail.contains { $0.name == "odyssey.prefs" })
        #expect(bundled.contactUrl.hasPrefix("https://"))
        // The policy has to say where a rights request goes.
        #expect(bundled.privacy.detail.contains { $0.body.contains(bundled.contactUrl) })
        // That route is a contact form: the compiled-in copy carries no email address.
        #expect(!LegalContent.bundledJSON.contains("@"))
        #expect(bundled.disclaimer.count >= 4)
        #expect(bundled.disclaimer.allSatisfy { !$0.heading.isEmpty && !$0.body.isEmpty })
        #expect(bundled.attributions.contains { $0.name == "Google Maps Platform" })
        // It really is the compiled-in JSON, not the emergency stub.
        #expect(LegalContent.bundledJSON.contains("\"disclaimer\""))
    }
}

@Suite("Legal endpoint: unauthenticated, conditional")
struct LegalClientTests {
    private let base = URL(string: "https://api.example.test")!

    private func client(_ transport: FakeTransport) -> APIClient {
        APIClient(baseURL: base, transport: transport, now: { Date(timeIntervalSince1970: 0) })
    }

    @Test func sendsNoTokenAndNoSessionRequest() async throws {
        let transport = FakeTransport()
        transport.enqueue(200, payload, headers: ["ETag": "W/\"abc\""])

        let fetch = try await client(transport).legal(ifNoneMatch: nil)

        guard case .modified(let content, let etag) = fetch else {
            Issue.record("expected .modified")
            return
        }
        #expect(content.app == "Odyssey")
        #expect(etag == "W/\"abc\"")
        // No /v1/session, and nothing that could identify the caller.
        #expect(transport.paths == ["/v1/legal"])
        let request = transport.requests[0]
        #expect(request.httpMethod == nil || request.httpMethod == "GET")
        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(request.value(forHTTPHeaderField: "If-None-Match") == nil)
        #expect(request.httpBody == nil)
    }

    @Test func revalidatesWithIfNoneMatch() async throws {
        let transport = FakeTransport()
        transport.enqueue(304, "")

        #expect(try await client(transport).legal(ifNoneMatch: "W/\"abc\"") == .notModified)
        #expect(transport.requests[0].value(forHTTPHeaderField: "If-None-Match") == "W/\"abc\"")
        #expect(transport.requests[0].value(forHTTPHeaderField: "Authorization") == nil)
    }

    @Test func anEmptyStoredETagIsNotSent() async throws {
        let transport = FakeTransport()
        transport.enqueue(200, payload)

        _ = try await client(transport).legal(ifNoneMatch: "")
        #expect(transport.requests[0].value(forHTTPHeaderField: "If-None-Match") == nil)
    }

    @Test func aResponseWithoutAnETagIsStillUsable() async throws {
        let transport = FakeTransport()
        transport.enqueue(200, payload)

        guard case .modified(_, let etag) = try await client(transport).legal(ifNoneMatch: nil) else {
            Issue.record("expected .modified")
            return
        }
        #expect(etag == nil)
    }

    @Test func errorsAreMappedAsUsual() async {
        let transport = FakeTransport()
        transport.enqueue(503, #"{"error":{"code":"upstream_failed","message":"down"}}"#)
        let api = client(transport)

        await #expect(throws: APIError(code: "upstream_failed", status: 503, message: "down")) {
            try await api.legal(ifNoneMatch: nil)
        }
    }
}

@MainActor
@Suite("LegalModel: cache first, revalidate once")
struct LegalModelTests {
    private func makeModel(_ api: FakeAPI, store: MemoryLegalStore = MemoryLegalStore()) -> (LegalModel, MemoryLegalStore) {
        (LegalModel(api: api, store: store), store)
    }

    @Test func rendersTheBundledCopyBeforeAnythingIsFetched() {
        let (model, _) = makeModel(FakeAPI())
        #expect(model.content == LegalContent.bundled)
        #expect(model.copyright == LegalContent.bundled.copyright)
        #expect(!model.hasRefreshed)
    }

    @Test func rendersTheStoredCopyInstantlyAndStoresAFreshOne() async throws {
        let api = FakeAPI()
        let stored = try APIClient.decode(LegalContent.self, from: Data(payload.utf8))
        let store = MemoryLegalStore(content: stored, etag: "W/\"old\"")
        let (model, _) = makeModel(api, store: store)

        // Instantly: no await needed.
        #expect(model.content == stored)

        var fresh = stored
        fresh.copyright = "© 2027 …"
        api.legalTexts.next(.modified(fresh, etag: "W/\"new\""))
        await model.refreshOnce()

        #expect(model.content.copyright == "© 2027 …")
        #expect(store.saved?.content == fresh)
        #expect(store.saved?.etag == "W/\"new\"")
        #expect(api.legalTexts.asked == ["W/\"old\""])
        #expect(model.hasRefreshed)
    }

    /// A copy from before the texts changed says things about Odyssey that are not true any more.
    @Test func anOlderCopyOfTheTextsIsNotUsed() async throws {
        let api = FakeAPI()
        var old = LegalContent.bundled
        old.updated = "2026-12-01"
        old.copyright = "old"
        let (model, store) = makeModel(api, store: MemoryLegalStore(content: old, etag: "W/\"old\""))
        #expect(model.content == LegalContent.bundled)
        // Nor one from a server that is behind, or from one that does not say.
        for updated in ["2026-12-01", ""] {
            old.updated = updated
            api.legalTexts.next(.modified(old, etag: "W/\"older\""))
            let (next, _) = makeModel(api, store: store)
            await next.refreshOnce()
            #expect(next.content == LegalContent.bundled)
        }
        #expect(store.saveCount == 0)
    }

    @Test func a304KeepsWhatIsAlreadyThere() async throws {
        let api = FakeAPI()
        let stored = try APIClient.decode(LegalContent.self, from: Data(payload.utf8))
        let store = MemoryLegalStore(content: stored, etag: "W/\"abc\"")
        api.legalTexts.next(.notModified)
        let (model, _) = makeModel(api, store: store)

        await model.refreshOnce()

        #expect(model.content == stored)
        #expect(store.saveCount == 0)   // nothing rewritten
        #expect(store.touched == ["W/\"abc\""])
        #expect(model.hasRefreshed)
    }

    @Test func atMostOneFetchPerLaunch() async {
        let api = FakeAPI()
        let (model, _) = makeModel(api)

        await model.refreshOnce()
        await model.refreshOnce()
        await model.refreshOnce()

        #expect(api.legalTexts.count == 1)
    }

    @Test func failureFallsBackToTheStoredCopy() async throws {
        let api = FakeAPI()
        api.legalTexts.fail(APIError.offline)
        let stored = try APIClient.decode(LegalContent.self, from: Data(payload.utf8))
        let (model, store) = makeModel(api, store: MemoryLegalStore(content: stored, etag: nil))

        await model.refreshOnce()

        #expect(model.content == stored)
        #expect(store.saveCount == 0)
        #expect(!model.hasRefreshed) // a failed attempt may be retried later
    }

    @Test func failureWithNothingStoredFallsBackToTheBundledCopy() async {
        let api = FakeAPI()
        api.legalTexts.fail(APIError.offline)
        let (model, _) = makeModel(api)

        await model.refreshOnce()

        #expect(model.content == LegalContent.bundled)
        #expect(!model.content.about.isEmpty) // the panel still has something to show
    }

    @Test func userDefaultsStoreRoundTrip() throws {
        let suite = "odyssey.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = UserDefaultsLegalStore(defaults: defaults)
        let content = try APIClient.decode(LegalContent.self, from: Data(payload.utf8))

        #expect(store.load() == nil)
        store.save(content, etag: "W/\"abc\"")
        #expect(store.load()?.content == content)
        #expect(store.load()?.etag == "W/\"abc\"")

        // A later response without an ETag must not leave the old one behind.
        store.save(content, etag: nil)
        #expect(store.load()?.etag == nil)

        store.touch(etag: "W/\"xyz\"")
        #expect(store.load()?.etag == "W/\"xyz\"")

        // Corrupt payload: fall through to the bundled copy rather than crash.
        defaults.set(Data("not json".utf8), forKey: "odyssey.legal.payload")
        #expect(store.load() == nil)
        #expect(LegalModel(api: FakeAPI(), store: store).content == LegalContent.bundled)
    }

    @Test func touchOnAnEmptyStoreStoresNothing() throws {
        let suite = "odyssey.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = UserDefaultsLegalStore(defaults: defaults)

        store.touch(etag: "W/\"abc\"")
        #expect(store.load() == nil)
        #expect(defaults.string(forKey: "odyssey.legal.etag") == nil)
    }
}

final class MemoryLegalStore: LegalStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var content: LegalContent?
    private var etag: String?
    private var saves = 0
    private var touches: [String] = []

    init(content: LegalContent? = nil, etag: String? = nil) {
        self.content = content
        self.etag = etag
    }

    var saved: (content: LegalContent, etag: String?)? { lock.withLock { content.map { ($0, etag) } } }
    var saveCount: Int { lock.withLock { saves } }
    var touched: [String] { lock.withLock { touches } }

    func load() -> (content: LegalContent, etag: String?)? { saved }

    func save(_ new: LegalContent, etag newETag: String?) {
        lock.withLock {
            content = new
            etag = newETag
            saves += 1
        }
    }

    func touch(etag newETag: String?) {
        lock.withLock {
            if let newETag { touches.append(newETag) }
            etag = newETag ?? etag
        }
    }
}
