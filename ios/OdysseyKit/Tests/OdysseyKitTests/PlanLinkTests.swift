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
        // With what a mail program has taken into it from the sentence around it.
        ("https://odyssey.eugenebednik.com/p/K7M2PQ4TXH.", AppLink.plan(id: "K7M2PQ4TXH")),
        ("https://odyssey.eugenebednik.com/t/K7M2PQ4T),", AppLink.trip(code: "K7M2PQ4T")),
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

@Suite("Opening a day someone sent")
@MainActor
struct PlanLinkModelTests {
    private let id = "K7M2PQ4TXH"
    private let api = FakeAPI()
    private let timers = FakeTimers()

    /// The day of the link: two stops in New York, on 23 December.
    private func link(date: String? = Fixtures.date) -> PlanLink {
        PlanLink(
            id: "K7M2PQ4TXH", title: "SoHo, Dec 23", shareUrl: "https://odyssey.example/p/K7M2PQ4TXH", sharedAt: "2026-12-23T16:00:00Z",
            expiresAt: "2027-01-22T17:40:00Z", plan: TripPlan(date: date, mode: .walk, stops: [
                TripStop(name: "City Museum of Art", kind: "Art museum", lat: 40.727838, lng: -73.995807, arrive: "11:50", depart: "13:20"),
                TripStop(name: "Market Hall", kind: "Food hall", lat: 40.726276, lng: -73.999308, arrive: "15:29", depart: "16:09"),
            ])
        )
    }

    private func opened(_ link: PlanLink, zone: TimeZone = Fixtures.newYork) async -> PlanLinkModel {
        api.openedLinks.usual = { _ in link }
        let model = PlanLinkModel(api: api, timers: timers, deviceTimeZone: zone)
        await model.open(id: link.id)
        return model
    }

    @Test func showsItsStopsWithTheirTimesAndDirectionsFromOneToTheNext() async throws {
        let model = await opened(link())
        #expect(model.openID == id)
        #expect(model.link?.whenText(.h12) == "Wed, Dec 23, 11:50\(nb)AM – 4:09\(nb)PM")
        #expect(model.link?.summary == "2 stops, on foot.")
        #expect(model.link?.until == Format.lastDay("2027-01-22T17:40:00Z"))
        let rows = model.rows(.h12)
        #expect(rows.map(\.number) == [1, 2])
        #expect(rows.map(\.time) == ["11:50\(nb)AM – 1:20\(nb)PM", "3:29 – 4:09\(nb)PM"])
        #expect(rows.map(\.state) == [.next, .later])
        // From where the phone is to the first one, then from stop to stop.
        #expect(rows[0].directions?.absoluteString.contains("origin") == false)
        #expect(rows[1].directions?.absoluteString.contains("origin=40.727838,-73.995807") == true)
        #expect(model.rows(.h24)[1].time == "15:29 – 16:09")
    }

    @Test func onTheDayItselfTheWayToTheNextStopIsWhatToDo() async throws {
        let model = await opened(link())
        guard case .directions(let text, let name, let url) = model.mainAction else {
            Issue.record("expected directions, got \(model.mainAction)")
            return
        }
        #expect(text == "Directions to stop 1")
        #expect(name == "City Museum of Art")
        #expect(url?.absoluteString.contains("origin") == false)

        timers.now = Fixtures.moment("2026-12-23T19:00:00Z") // 2 PM there
        model.tick()
        #expect(model.nextIndex == 1)
        #expect(model.rows(.h12).map(\.state) == [.done, .next])

        timers.now = Fixtures.moment("2026-12-23T22:00:00Z")
        model.tick()
        #expect(model.nextIndex == nil)
        #expect(model.mainAction == .planOwn(text: "Plan a day of my own"))
    }

    @Test func aNightOutGoesOnAfterMidnight() async {
        let night = PlanLink(
            id: id, title: "A day out, Dec 23", shareUrl: "https://odyssey.example/p/\(id)", sharedAt: nil, expiresAt: "2027-01-22T17:40:00Z",
            plan: TripPlan(date: Fixtures.date, mode: .walk, stops: [
                TripStop(name: "Bar", lat: 40.727838, lng: -73.995807, arrive: "22:00", depart: "23:30"),
                TripStop(name: "Club", lat: 40.726276, lng: -73.999308, arrive: "23:45", depart: "02:00"),
            ])
        )
        timers.now = Fixtures.moment("2026-12-24T06:30:00Z") // half past one at the place
        let model = await opened(night)
        guard case .directions("Directions to stop 2", "Club", _) = model.mainAction else {
            Issue.record("expected directions, got \(model.mainAction)")
            return
        }
        timers.now = Fixtures.moment("2026-12-24T07:01:00Z")
        model.tick()
        #expect(model.mainAction == .planOwn(text: "Plan a day of my own"))
    }

    @Test func onAnyOtherDayItIsADayOfOnesOwn() async {
        #expect(await opened(link(date: "2026-12-26")).mainAction == .planOwn(text: "Plan a day of my own"))
        #expect(await opened(link(date: nil)).mainAction == .planOwn(text: "Plan a day of my own"))
    }

    // A link does not say which zone its times are in, so the place is asked.
    @Test func theClockAtTheFirstStopDecidesNotThePhones() async throws {
        let tokyo = try #require(TimeZone(identifier: "Asia/Tokyo"))
        let model = await opened(link(), zone: tokyo)
        #expect(api.contexts.last?.at == Coordinate(lat: 40.727838, lng: -73.995807))
        #expect(model.zone == Fixtures.newYorkZone)
        #expect(model.nextIndex == 0)

        // Without an answer the phone's clock is the best there is: tomorrow already.
        api.contexts.usual = { _ in throw APIError.offline }
        let guessed = await opened(link(), zone: tokyo)
        #expect(guessed.zone == nil)
        #expect(guessed.nextIndex == nil)
    }

    @Test func anExpiredLinkSaysSoRatherThanBlamingTheConnection() async {
        let model = PlanLinkModel(api: api, timers: timers)
        await model.open(id: id)
        #expect(model.state == .gone)
    }

    @Test func noConnectionCanBeRetried() async {
        api.openedLinks.fail(APIError.offline)
        let day = link()
        let model = await opened(day)
        #expect(model.state == .failed("You seem to be offline."))
        await model.retry()
        #expect(model.link == day)
        model.close()
        #expect(model.openID == nil)
        #expect(model.link == nil)
        await model.retry()
        #expect(api.openedLinks.count == 2)
    }

    @Test func aLateAnswerDoesNotOpenAPageThatWasClosed() async {
        let slow = api.openedLinks.wait()
        let model = PlanLinkModel(api: api, timers: timers)
        let opening = Task { await model.open(id: id) }
        await settle()
        #expect(model.state == .loading)
        model.close()
        slow.resolve(link())
        await opening.value
        #expect(model.link == nil)
        #expect(api.contexts.count == 0)
    }
}
