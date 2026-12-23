import Foundation
import Testing
@testable import OdysseyKit

@Suite("Links into the app")
struct AppLinkTests {
    @Test(arguments: [
        ("https://odyssey.eugenebednik.com/t/K7M2PQ4T", AppLink.trip(code: "K7M2PQ4T")),
        ("https://odyssey.eugenebednik.com/p/K7M2PQ4TXH", AppLink.plan(id: "K7M2PQ4TXH")),
        ("odyssey://t/K7M2PQ4T", AppLink.trip(code: "K7M2PQ4T")),
        ("odyssey://p/K7M2PQ4TXH", AppLink.plan(id: "K7M2PQ4TXH")),
    ])
    func readsBothKindsOfLink(text: String, expected: AppLink) throws {
        #expect(AppLink(url: try #require(URL(string: text))) == expected)
    }

    @Test(arguments: [
        "https://odyssey.eugenebednik.com/",
        "https://odyssey.eugenebednik.com/privacy",
        "https://odyssey.eugenebednik.com/p/",
        "https://odyssey.eugenebednik.com/p/A/B",
        "https://odyssey.eugenebednik.com/x/K7M2PQ4T",
        "mailto:someone@example.com",
    ])
    func ignoresEverythingElse(text: String) throws {
        #expect(AppLink(url: try #require(URL(string: text))) == nil)
    }
}

@Suite("Opening a plan someone sent")
@MainActor
struct PlanLinkModelTests {
    private let base = URL(string: "https://api.test")!
    private let linkJSON = #"{"sharedPlan":{"id":"K7M2PQ4TXH","title":"Museums · Sat 19 Dec","shareUrl":"https://x/p/K7M2PQ4TXH","sharedAt":"2026-12-20T10:00:00Z","expiresAt":"2027-01-19T10:00:00Z","plan":{"date":"2026-12-19","mode":"walk","stops":[{"name":"Museu do Fado","kind":"Museum","lat":38.7118,"lng":-9.1264,"arrive":"10:00","depart":"11:15"},{"name":"Ponto Final","lat":38.689,"lng":-9.172}]}}}"#

    private func model(_ transport: FakeTransport) -> PlanLinkModel {
        PlanLinkModel(api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()))
    }

    @Test func showsThePlanAndCanHandItToATrip() async throws {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, linkJSON)
        let links = model(transport)

        await links.open(id: "K7M2PQ4TXH")

        let link = try #require(links.link)
        #expect(links.openID == "K7M2PQ4TXH")
        #expect(link.title == "Museums · Sat 19 Dec")
        #expect(link.plan.mode == .walk)
        #expect(link.plan.stops[1].kind == nil)
        #expect(link.tripStops.map(\.name) == ["Museu do Fado", "Ponto Final"])
        #expect(link.tripStops[0].arrive == "10:00")
    }

    @Test func anExpiredLinkSaysSoRatherThanBlamingTheConnection() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(404, #"{"error":{"code":"shared_plan_not_found","message":"That plan link has expired or is not valid."}}"#)
        let links = model(transport)

        await links.open(id: "K7M2PQ4TXH")

        #expect(links.state == .gone)
    }

    @Test func noConnectionCanBeRetried() async {
        let transport = FakeTransport()
        transport.enqueue(error: URLError(.notConnectedToInternet))
        let links = model(transport)

        await links.open(id: "K7M2PQ4TXH")
        #expect(links.state == .offline)

        transport.enqueueSession()
        transport.enqueue(200, linkJSON)
        await links.retry()
        #expect(links.link?.id == "K7M2PQ4TXH")

        links.close()
        #expect(links.openID == nil)
        #expect(links.link == nil)
    }
}

@Suite("Sharing a plan as a link")
@MainActor
struct SharePlanLinkTests {
    private func plannedModel(_ api: FakeAPI) async -> PlannerModel {
        api.searchResult = .success(Fixtures.response(Fixtures.manyVenues(3)))
        let model = PlannerModel(api: api, locator: FakeLocator(), preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        await model.planDay()
        return model
    }

    @Test func makesALinkFromTheStopsAlone() async throws {
        let api = FakeAPI()
        let model = await plannedModel(api)
        let plan = try #require(model.plan)

        let url = await model.sharePlanLink()

        #expect(url?.absoluteString == "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH")
        let sent = try #require(api.planLinkRequests.first)
        #expect(sent.title == model.planTitle)
        #expect(sent.plan.stops.map(\.name) == plan.stops.map(\.name))
        #expect(sent.plan.stops[0].arrive == plan.stops[0].arrive)
        #expect(sent.plan.date == plan.date)
        #expect(!model.isSharingPlan)
    }

    @Test func aFailedLinkSaysWhyAndHandsNothingToTheShareSheet() async {
        let api = FakeAPI()
        let model = await plannedModel(api)
        api.planLinkResult = .failure(APIError.transport(message: "offline"))

        let url = await model.sharePlanLink()

        #expect(url == nil)
        #expect(model.toast == Toast("Can’t reach Odyssey. Check your connection.", kind: .problem))
    }
}
