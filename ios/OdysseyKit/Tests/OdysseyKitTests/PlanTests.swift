import Foundation
import Testing
@testable import OdysseyKit

@Suite("Plan my day: models, polyline, presentation")
struct PlanModelTests {
    static let contractJSON = """
    {
      "headline": "Museums first while they are quiet, lunch in the middle, the waterfront to finish.",
      "mode": "walk", "date": "2026-09-20", "startTime": "10:00", "endTime": "15:35", "endsNextDay": false,
      "totalMinutes": 335, "travelMinutes": 65, "visitMinutes": 270, "waitMinutes": 0, "distanceMeters": 5200,
      "stops": [ { "id": "ChIJ…", "order": 1, "name": "City Museum of Art", "kind": "Art museum",
                   "location": { "lat": 38.709, "lng": -9.128 },
                   "address": "R. Example 1, Lisboa", "knownFor": "Impressionist collection",
                   "tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],
                   "travelMinutes": 12, "distanceMeters": 950,
                   "arrive": "10:12", "depart": "11:42", "waitMinutes": 0, "dwellMinutes": 90,
                   "note": "Start here while it is quiet.", "warning": null } ],
      "returnLeg": { "travelMinutes": 14, "distanceMeters": 1100, "arrive": "15:35" },
      "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@",
      "meta": { "providers": { "llm": "claude", "routing": "google", "orderedBy": "llm" } },
      "somethingNew": { "ignored": true }
    }
    """

    /// What the API really answered for these two places at 10:00, with `timeFormat` 12h: the first
    /// closes at 11:30, the second opens at one and closes at two. The wait is already in `arrive`.
    static let waitingJSON = """
    {"headline":"A loop through your picks, ordered to keep the road time short.","mode":"walk","date":"2026-12-23",
     "startTime":"10:00","endTime":"14:15","endsNextDay":false,"totalMinutes":255,"travelMinutes":31,"visitMinutes":144,
     "waitMinutes":80,"distanceMeters":2469,
     "stops":[
       {"id":"a","order":1,"name":"City Museum","kind":"Museum","knownFor":null,"tryThis":[],"address":null,
        "location":{"lat":38.7139,"lng":-9.1334},"travelMinutes":6,"distanceMeters":489,"arrive":"10:06","depart":"11:30",
        "waitMinutes":0,"dwellMinutes":84,"note":"","warning":"Closes at 11:30 AM, so this visit is cut to 84 min."},
       {"id":"b","order":2,"name":"Old Town Grill","kind":"Restaurant","knownFor":null,"tryThis":[],"address":null,
        "location":{"lat":38.715,"lng":-9.14},"travelMinutes":10,"distanceMeters":761,"arrive":"13:00","depart":"14:00",
        "waitMinutes":80,"dwellMinutes":60,"note":"",
        "warning":"Opens at 1:00 PM — you will wait about 80 min. Closes at 2:00 PM, so this visit is cut to 60 min."}],
     "returnLeg":{"travelMinutes":15,"distanceMeters":1219,"arrive":"14:15"},"encodedPolyline":null,
     "meta":{"providers":{"llm":"heuristic","routing":"estimate","orderedBy":"optimizer"}}}
    """

    @Test func decodesTheContractResponse() throws {
        let plan = try APIClient.decode(DayPlan.self, from: Data(Self.contractJSON.utf8))
        #expect(plan.mode == .walk)
        #expect(plan.date == "2026-09-20")
        #expect(plan.endsNextDay == false)
        #expect(plan.totalMinutes == 335)
        #expect(plan.distanceMeters == 5200)
        #expect(plan.returnLeg == PlanReturnLeg(travelMinutes: 14, distanceMeters: 1100, arrive: "15:35"))
        #expect(plan.meta?.providers?.orderedBy == "llm")

        let stop = try #require(plan.stops.first)
        #expect(stop.order == 1)
        #expect(stop.location == Coordinate(lat: 38.709, lng: -9.128))
        #expect(stop.arrive == "10:12" && stop.depart == "11:42")
        #expect(stop.dwellMinutes == 90)
        #expect(stop.warning == nil)
        #expect(stop.address == "R. Example 1, Lisboa")
        #expect(stop.knownFor == "Impressionist collection")
        #expect(stop.tryThis == [TryThis(name: "Water Lilies room", source: .reviews)])
    }

    @Test func nullPolylineAndMissingMetaDecode() throws {
        let json = Self.contractJSON
            .replacingOccurrences(of: "\"_p~iF~ps|U_ulLnnqC_mqNvxq`@\"", with: "null")
            .replacingOccurrences(of: #""meta": { "providers": { "llm": "claude", "routing": "google", "orderedBy": "llm" } },"#, with: "")
        let plan = try APIClient.decode(DayPlan.self, from: Data(json.utf8))
        #expect(plan.encodedPolyline == nil)
        #expect(plan.meta == nil)
    }

    @Test func stopsWithoutTheNewKeysStillDecode() throws {
        let json = Self.contractJSON
            .replacingOccurrences(of: #""address": "R. Example 1, Lisboa", "knownFor": "Impressionist collection","#, with: "")
            .replacingOccurrences(of: #""tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],"#, with: "")
        let stop = try #require(try APIClient.decode(DayPlan.self, from: Data(json.utf8)).stops.first)
        #expect(stop.address == nil)
        #expect(stop.knownFor == nil)
        #expect(stop.tryThis.isEmpty)
    }

    @Test func requestMatchesTheContractShape() throws {
        let venue = Fixtures.venue("ChIJ1", hours: Fixtures.hours([("10:00", "18:00")]))
        let request = PlanRequest(
            origin: PlanOrigin(lat: 38.70, lng: -9.14, label: "Lisbon"), localTime: "2026-09-20T10:00", mode: .walk,
            stops: [PlanRequestStop(venue: venue)]
        )
        let object = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(request)) as? [String: Any])
        let origin = try #require(object["origin"] as? [String: Any])
        let stop = try #require((object["stops"] as? [[String: Any]])?.first)
        let hours = try #require(stop["hours"] as? [String: Any])

        #expect(Set(object.keys) == ["origin", "localTime", "mode", "stops"]) // timeFormat omitted = 24h
        #expect(origin["label"] as? String == "Lisbon")
        #expect(object["mode"] as? String == "walk")
        #expect(Set(stop.keys) == ["id", "name", "kind", "lat", "lng", "hours", "address", "knownFor", "tryThis"])
        #expect(stop["lat"] as? Double == 38.7139)
        // The three extras travel exactly as received.
        #expect(stop["address"] as? String == "R. Example 1, Lisboa")
        #expect(stop["knownFor"] as? String == "Impressionist collection and rooftop view")
        #expect((stop["tryThis"] as? [[String: String]]) == [["name": "Water Lilies room", "source": "reviews"]])

        // Absent rather than null when the venue has none.
        var bare = Fixtures.venue("ChIJ2", knownFor: nil, tryThis: [])
        bare.address = nil
        let bareStop = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(PlanRequestStop(venue: bare))) as? [String: Any])
        #expect(Set(bareStop.keys) == ["id", "name", "kind", "lat", "lng", "hours"])

        // At most three items go out.
        var many = bare
        many.tryThis = (1...5).map { TryThis(name: "Item \($0)", source: .wellKnown) }
        #expect(PlanRequestStop(venue: many).tryThis?.count == 3)
        // Hours go back as received — minus the display text.
        #expect(Set(hours.keys) == ["status", "alwaysOpen", "today"])
        #expect(hours["status"] as? String == "open")
        #expect((hours["today"] as? [[String: String]]) == [["open": "10:00", "close": "18:00"]])

        let unlabelled = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(PlanOrigin(lat: 1, lng: 2))) as? [String: Any])
        #expect(unlabelled["label"] == nil)
    }

    // MARK: Polyline

    @Test func decodesGooglesReferenceExample() {
        let points = Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        #expect(points == [Coordinate(lat: 38.5, lng: -120.2), Coordinate(lat: 40.7, lng: -120.95), Coordinate(lat: 43.252, lng: -126.453)])
    }

    @Test func decoderEdgeCases() {
        #expect(Polyline.decode("").isEmpty)
        #expect(Polyline.decode("??") == [Coordinate(lat: 0, lng: 0)])
        // A truncated tail keeps the complete points before it.
        #expect(Polyline.decode("_p~iF~ps|U_ulLnn").count == 1)
        // Garbage never crashes and never yields impossible coordinates.
        for junk in ["\u{1}\u{2}", "~~~~~~~~~~~~~~~~~~~~~~~~~~", "_p~iF", "日本語"] {
            #expect(Polyline.decode(junk).allSatisfy { abs($0.lat) <= 90 && abs($0.lng) <= 180 })
        }
        // Precision 6 reads the same digits a tenth as large.
        #expect(Polyline.decode("_p~iF~ps|U", precision: 6) == [Coordinate(lat: 3.85, lng: -12.02)])
    }

    @Test func routeUsesThePolylineOrStraightSegments() throws {
        var plan = try APIClient.decode(DayPlan.self, from: Data(Self.contractJSON.utf8))
        let origin = Coordinate(lat: 38.70, lng: -9.14)
        #expect(plan.route(from: origin).first == Coordinate(lat: 38.5, lng: -120.2))
        #expect(plan.route(from: origin).count == 3)

        plan.encodedPolyline = nil
        #expect(plan.route(from: origin) == [origin, Coordinate(lat: 38.709, lng: -9.128), origin])

        plan.encodedPolyline = "?" // undecodable → fall back rather than draw nothing
        #expect(plan.route(from: origin).count == 3)
        #expect(plan.route(from: origin).first == origin)
    }

    // MARK: Presentation

    @Test func presentationInBothUnitSystems() throws {
        let plan = try APIClient.decode(DayPlan.self, from: Data(Self.contractJSON.utf8))
        let metric = PlanPresentation(plan: plan, unit: .km, focusedStopID: "ChIJ…")

        #expect(metric.tiles.map(\.label) == ["Start → back", "Total", "Walking", "Distance"])
        #expect(metric.tiles.map(\.value) == ["10:00 → 15:35", "5 h 35 min", "1 h 5 min", "5.2 km"])
        #expect(metric.tiles[1].caption == "4 h 30 min visiting")
        #expect(metric.stops[0].indexText == "01")
        #expect(metric.stops[0].legText == "12 min · 950 m")
        #expect(metric.stops[0].timesText == "10:12–11:42")
        #expect(metric.stops[0].dwellText == "1 h 30 min here")
        #expect(metric.stops[0].address == "R. Example 1, Lisboa")
        #expect(metric.stops[0].knownForText == "Known for Impressionist collection")
        #expect(metric.stops[0].tryText == "Try Water Lilies room")
        #expect(metric.stops[0].warning == nil)
        #expect(metric.stops[0].isFocused)
        #expect(metric.returnText == "14 min · 1.1 km · home by 15:35")

        let imperial = PlanPresentation(plan: plan, unit: .mi)
        #expect(imperial.tiles[3].value == "3.2 mi")
        #expect(imperial.stops[0].legText == "12 min · 0.6 mi")
        #expect(imperial.returnText == "14 min · 0.7 mi · home by 15:35")
        #expect(!imperial.stops[0].isFocused)
    }

    @Test func stopCardLinesAreHiddenWhenEmpty() throws {
        var plan = try APIClient.decode(DayPlan.self, from: Data(Self.contractJSON.utf8))
        plan.stops[0].address = ""
        plan.stops[0].knownFor = nil
        plan.stops[0].tryThis = []
        let shown = PlanPresentation(plan: plan, unit: .km).stops[0]
        #expect(shown.address == nil)
        #expect(shown.knownForText == nil)
        #expect(shown.tryText == nil)

        plan.stops[0].tryThis = [TryThis(name: "A", source: .reviews), TryThis(name: "B", source: .wellKnown)]
        #expect(PlanPresentation(plan: plan, unit: .km).stops[0].tryText == "Try A · B")
    }

    @Test func drivingNextDayAndWaiting() throws {
        var plan = try APIClient.decode(DayPlan.self, from: Data(Self.contractJSON.utf8))
        plan.mode = .drive
        plan.endsNextDay = true
        plan.endTime = "00:40"
        plan.waitMinutes = 25
        plan.stops[0].warning = "Likely closed when you get there."
        let shown = PlanPresentation(plan: plan, unit: .km)

        #expect(shown.tiles[0].value == "10:00 → 00:40 +1")
        #expect(shown.tiles[1].caption == "25 min waiting")
        #expect(shown.tiles[2].label == "Driving")
        #expect(shown.stops[0].warning == "Likely closed when you get there.")
    }

    // `arrive` is when the visit starts, so it is also when the doors open. Adding the wait to it
    // said "Opens at 2:20 PM" beside a visit starting at one.
    @Test func aWaitIsToldAsTheServerTellsIt() throws {
        let plan = try APIClient.decode(DayPlan.self, from: Data(Self.waitingJSON.utf8))
        let shown = PlanPresentation(plan: plan, unit: .km, timeFormat: .h12)

        #expect(shown.stops[1].timesText == "1:00 PM–2:00 PM")
        #expect(shown.stops[1].dwellText == "1 h here")
        // Both sentences: what it says about closing must not be lost to the one about opening.
        #expect(shown.stops[1].warning == "Opens at 1:00 PM — you will wait about 80 min. Closes at 2:00 PM, so this visit is cut to 60 min.")
        // A shortened visit without a wait says so too.
        #expect(shown.stops[0].warning == "Closes at 11:30 AM, so this visit is cut to 84 min.")
        #expect(shown.tiles[1].caption == "1 h 20 min waiting")

        // The leg, the wait and the visit before it add up to the times shown.
        let left = try #require(HoursLogic.minutes(plan.stops[0].depart))
        #expect(left + plan.stops[1].travelMinutes + plan.stops[1].waitMinutes == HoursLogic.minutes("13:00"))
    }
}

@Suite("APIClient: plans")
struct PlanClientTests {
    private let base = URL(string: "https://api.example.test")!

    @Test func planKeepsTheRawJSON() async throws {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, PlanModelTests.contractJSON)
        let api = APIClient(baseURL: base, transport: transport, now: { Date(timeIntervalSince1970: 0) })

        let result = try await api.plan(PlanRequest(origin: PlanOrigin(lat: 1, lng: 2), localTime: "2026-09-20T10:00", mode: .walk, stops: []))

        #expect(transport.paths == ["/v1/session", "/v1/plans"])
        #expect(result.plan.stops.count == 1)
        // Fields this client does not model survive.
        #expect(String(decoding: result.rawJSON, as: UTF8.self).contains("somethingNew"))
    }

    // The one thing a plan link must never carry is where its maker was standing.
    @Test func aPlanLinkSendsTheStopsAndNotTheOrigin() async throws {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(201, #"{"sharedPlan":{"id":"K7M2PQ4TXH","shareUrl":"https://odyssey.eugenebednik.com/p/K7M2PQ4TXH","expiresAt":"2027-01-19T10:00:00Z"}}"#)
        let api = APIClient(baseURL: base, transport: transport, now: { Date(timeIntervalSince1970: 0) })
        let plan = try APIClient.decode(DayPlan.self, from: Data(PlanModelTests.contractJSON.utf8))

        let created = try await api.createPlanLink(title: "Museums · Sun 20 Sep", plan: PlanLinkPlan(plan))

        #expect(created.shareUrl == "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH")
        #expect(transport.paths == ["/v1/session", "/v1/plans/shared"])
        let body = try #require(JSONSerialization.jsonObject(with: transport.requests[1].httpBody ?? Data()) as? [String: Any])
        let sent = try #require(body["plan"] as? [String: Any])
        #expect(body["title"] as? String == "Museums · Sun 20 Sep")
        #expect(Set(sent.keys) == ["date", "mode", "stops"])
        let stop = try #require((sent["stops"] as? [[String: Any]])?.first)
        #expect(Set(stop.keys) == ["name", "kind", "lat", "lng", "arrive", "depart"])
    }

    @Test func anExpiredLinkIsNotFound() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(404, #"{"error":{"code":"shared_plan_not_found","message":"That plan link has expired or is not valid."}}"#)
        let api = APIClient(baseURL: base, transport: transport, now: { Date(timeIntervalSince1970: 0) })

        await #expect(throws: APIError.notFound(code: "shared_plan_not_found", message: "That plan link has expired or is not valid.")) {
            try await api.planLink(id: "K7M2PQ4TXH")
        }
        #expect(transport.paths.last == "/v1/plans/shared/K7M2PQ4TXH")
    }
}

@MainActor
@Suite("PlannerModel: plan my day")
struct PlannerPlanTests {
    private func makeModel(api: FakeAPI) -> PlannerModel {
        PlannerModel(api: api, locator: FakeLocator(), preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
    }

    private func modelWithResults(api: FakeAPI, venues: Int = 3) async -> PlannerModel {
        api.searchResult = .success(Fixtures.response(Fixtures.manyVenues(venues)))
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        return model
    }

    private func eventually(_ condition: () async -> Bool) async {
        for _ in 0..<2000 {
            if await condition() { return }
            await Task.yield()
        }
    }

    // MARK: Selection rules

    @Test func tickingIsIndependentOfFocusingARow() async {
        let model = await modelWithResults(api: FakeAPI())

        model.toggleDaySelection("v2")
        #expect(model.daySelection == ["v2"])
        #expect(model.isInDay("v2"))
        #expect(model.venues.map(\.isInDay) == [false, true, false])
        #expect(model.selectedVenueID == nil) // ticking does not focus
        #expect(model.sheetHeight == 320)

        model.toggleSelection("v1")           // focusing does not tick
        #expect(model.daySelection == ["v2"])

        model.toggleDaySelection("v2")
        #expect(model.daySelection.isEmpty)
        #expect(!model.toggleDaySelection("not-a-venue"))
    }

    @Test func atMostEightStops() async {
        let model = await modelWithResults(api: FakeAPI(), venues: 10)
        #expect(model.dayLimitHint == nil)

        for index in 1...8 { #expect(model.toggleDaySelection("v\(index)")) }
        #expect(model.dayLimitReached)
        #expect(model.dayLimitHint == "8 stops max")

        #expect(!model.toggleDaySelection("v9"))
        #expect(model.daySelection.count == 8)

        // Unticking still works at the limit, and frees a slot.
        #expect(model.toggleDaySelection("v3"))
        #expect(model.toggleDaySelection("v9"))
        #expect(model.daySelection.last == "v9")
        #expect(PlannerModel.maxDayStops == 8)
    }

    @Test func buttonEnablementAndTitle() async {
        let model = await modelWithResults(api: FakeAPI())
        #expect(!model.canPlanDay)
        #expect(model.planButtonTitle == "Plan my day")
        #expect(model.planRequest == nil)

        model.toggleDaySelection("v1")
        #expect(!model.canPlanDay)
        #expect(model.planButtonTitle == "Plan my day")

        model.toggleDaySelection("v2")
        #expect(model.canPlanDay)
        #expect(model.planButtonTitle == "Plan my day · 2")

        model.toggleDaySelection("v3")
        #expect(model.planButtonTitle == "Plan my day · 3")
    }

    @Test func selectionSurvivesTimeUnitAndModeChanges() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v3")

        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 18, minute: 0))
        model.setUnitSystem(.imperial)
        await model.setTravelMode(.drive)
        #expect(model.daySelection == ["v1", "v3"])

        // Even a re-run of the same query (another date, another radius) keeps the ticks of
        // venues that are still there…
        await model.setTime(WallClock(year: 2026, month: 9, day: 22, hour: 10, minute: 0))
        #expect(api.searchRequests.count == 2)
        #expect(model.daySelection == ["v1", "v3"])

        // …and drops the ones that are gone.
        api.searchResult = .success(Fixtures.response([Fixtures.venue("v1")]))
        await model.setRadius(Radius(value: 1, unit: .mi))
        #expect(model.daySelection == ["v1"])
    }

    @Test func whatClearsTheSelection() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)

        model.toggleDaySelection("v1")
        model.newRequest()
        #expect(model.daySelection.isEmpty)

        await model.runQuick("museums")
        model.toggleDaySelection("v1")
        await model.runQuick("I'm here and I want to eat") // a new search
        #expect(model.daySelection.isEmpty)

        model.toggleDaySelection("v1")
        model.beginChangeLocation()
        #expect(model.daySelection == ["v1"])              // opening the sheet clears nothing
        await model.pickLocation("Porto")                  // a new location does
        #expect(model.daySelection.isEmpty)
    }

    // MARK: Planning

    @Test func requestPayload() async throws {
        let api = FakeAPI()
        api.reverseResult = .success(LocationResult(label: "Alfama · Lisbon", city: "Lisbon", lat: 38.7118, lng: -9.13))
        let model = await modelWithResults(api: api)
        await model.setTravelMode(.drive)
        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 10, minute: 0))
        model.toggleDaySelection("v3")
        model.toggleDaySelection("v1")

        await model.planDay()

        let request = try #require(api.planRequests.first)
        #expect(request.origin == PlanOrigin(lat: 38.7118, lng: -9.13, label: "Lisbon")) // the user's real position
        #expect(request.localTime == "2026-09-20T10:00")
        #expect(request.mode == .drive)
        #expect(request.stops.map(\.id) == ["v3", "v1"])
        #expect(request.stops[0].name == "Venue 3")
        #expect(request.stops[0].kind == "Art museum")
        #expect(request.stops[0].lat == 38.7139)
        #expect(request.stops[0].hours.today == [HoursWindow(open: "10:00", close: "18:00")])
        #expect(request.stops[0].address == "R. Example 1, Lisboa")
        #expect(request.stops[0].knownFor == "Impressionist collection and rooftop view")
        #expect(request.stops[0].tryThis == [TryThis(name: "Water Lilies room", source: .reviews)])
    }

    @Test func unnamedLocationSendsNoLabel() async throws {
        let api = FakeAPI()
        api.reverseResult = .failure(APIError.upstream(message: "down"))
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        await model.planDay()
        #expect(try #require(api.planRequests.first).origin.label == nil)
    }

    @Test func loadingThenShownFullHeightWithOrderedBadges() async {
        let api = FakeAPI()
        let gate = Gate()
        api.planGate = gate
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.toggleSelection("v1")

        let planning = Task { await model.planDay() }
        await eventually { await gate.waitingCount == 1 }

        #expect(model.phase == .planning)
        #expect(model.steps.map(\.text) == [
            "Measuring the roads between your picks", "Working out how long each deserves", "Closing the loop back to you",
        ])
        #expect(model.sheetHeight == 170)
        #expect(!model.canPlanDay) // no double submit

        await gate.open()
        await planning.value

        #expect(model.phase == .plan)
        #expect(model.isShowingPlan)
        #expect(model.sheet == .full)
        #expect(model.sheetHeight == 640)
        #expect(model.selectedVenueID == nil)
        #expect(!model.isPlanStale)
        #expect(model.steps.isEmpty)

        // The fake visits in reverse: v2 first. Unplanned venues dim.
        #expect(model.venues.map(\.planOrder) == [2, 1, nil])
        #expect(model.venues.map(\.badgeText) == ["02", "01", "03"])
        #expect(model.venues.map(\.isDimmed) == [false, false, true])
        #expect(model.planPresentation?.stops.map(\.name) == ["Venue 2", "Venue 1"])
        #expect(model.planPresentation?.stops[1].warning == "Likely closed when you get there.")

        // Straight segments origin → stops → origin, and the camera fits the loop.
        let origin = Coordinate(lat: 38.7118, lng: -9.13)
        #expect(model.planRoute.first == origin && model.planRoute.last == origin)
        #expect(model.planRoute.count == 4)
        if case .fit = model.camera.command {} else { Issue.record("expected the camera to fit the loop") }

        model.toggleSheet()
        #expect(model.sheetHeight == 320)
    }

    @Test func routeComesFromThePolylineWhenThereIsOne() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        api.planResult = .success(Fixtures.plan(for: model.planRequest!, polyline: "_p~iF~ps|U_ulLnnqC_mqNvxq`@"))

        await model.planDay()

        #expect(model.planRoute.count == 3)
        #expect(model.planRoute.first == Coordinate(lat: 38.5, lng: -120.2))
    }

    @Test func errorsBecomeTheQuietToastAndResultsStay() async {
        let api = FakeAPI()
        api.planResult = .failure(APIError.rateLimited(retryAfter: 20, message: "slow"))
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")

        await model.planDay()

        #expect(model.phase == .results)
        #expect(model.plan == nil)
        #expect(model.toast == Toast("Too many requests — try again in 20s.", kind: .problem))
        #expect(model.daySelection == ["v1", "v2"])
        #expect(model.searchError == nil)

        model.dismissToast()
        #expect(model.toast == nil)
    }

    @Test func aStaleAnswerIsIgnored() async {
        let api = FakeAPI()
        let gate = Gate()
        api.planGate = gate
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")

        let planning = Task { await model.planDay() }
        await eventually { await gate.waitingCount == 1 }
        model.backToResults() // the user gave up waiting
        await gate.open()
        await planning.value

        #expect(model.phase == .results)
        #expect(model.plan == nil)
        #expect(model.daySelection == ["v1", "v2"])
    }

    @Test func backToResultsKeepsTheSelectionAndNewRequestClearsEverything() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        await model.planDay()

        model.backToResults()
        #expect(model.phase == .results)
        #expect(model.daySelection == ["v1", "v2"])
        #expect(model.sheet == .half)
        #expect(model.venues.allSatisfy { $0.planOrder == nil && !$0.isDimmed })
        #expect(model.planRoute.isEmpty)

        await model.planDay()
        model.newRequest()
        #expect(model.phase == .idle)
        #expect(model.plan == nil)
        #expect(model.daySelection.isEmpty)
    }

    @Test func tappingAStopFocusesItOnTheMap() async throws {
        let model = await modelWithResults(api: FakeAPI())
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        await model.planDay()

        model.focusPlanStop("v2")
        #expect(model.selectedVenueID == "v2")
        #expect(model.planPresentation?.stops.first?.isFocused == true)
        if case .reveal(let coordinate, _) = model.camera.command {
            #expect(coordinate == Coordinate(lat: 38.7139, lng: -9.1334))
        } else {
            Issue.record("expected a reveal")
        }

        model.focusPlanStop("v2")
        #expect(model.selectedVenueID == nil)
        model.focusPlanStop("v3") // not in the plan
        #expect(model.selectedVenueID == nil)
    }

    // MARK: Stale flag

    @Test func modeOrTimeChangesMarkThePlanStaleWithoutRefetching() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        await model.planDay()
        #expect(!model.isPlanStale)

        await model.setTravelMode(.drive)
        #expect(model.isPlanStale)
        #expect(api.planRequests.count == 1) // never automatic
        #expect(model.phase == .plan)

        await model.setTravelMode(.walk)     // back to what the plan was made with
        #expect(!model.isPlanStale)

        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 9, minute: 0))
        #expect(model.isPlanStale)
        // Another *date* would normally re-run the search — not under a shown plan.
        await model.setTime(WallClock(year: 2026, month: 9, day: 23, hour: 9, minute: 0))
        #expect(api.searchRequests.count == 1)
        #expect(model.phase == .plan)
        #expect(api.planRequests.count == 1)

        // The device clock ticking on is not a change the user made.
        await model.resetTimeToNow()
        #expect(!model.isPlanStale)
        await model.tick(WallClock(year: 2026, month: 9, day: 20, hour: 14, minute: 45))
        #expect(!model.isPlanStale)

        // Re-plan uses the new inputs and clears the flag.
        await model.setTravelMode(.drive)
        await model.planDay()
        #expect(api.planRequests.count == 2)
        #expect(api.planRequests.last?.mode == .drive)
        #expect(!model.isPlanStale)
        #expect(model.plan?.mode == .drive)
    }

    @Test func aFailedRePlanKeepsTheStalePlanOnScreen() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        await model.planDay()
        await model.setTravelMode(.drive)

        api.planResult = .failure(APIError.upstream(message: "routes down"))
        await model.planDay()

        #expect(model.phase == .plan)
        #expect(model.plan?.mode == .walk)
        #expect(model.isPlanStale)
        #expect(model.toast != nil)
    }

    // MARK: Sharing

    @Test func nothingToShareWithoutAPlan() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        #expect(await model.sharePlanLink() == nil)
        #expect(api.planLinkRequests.isEmpty)
    }

    @Test func uiConfirmationsUseTheSameQuietToastButAreNotAWarning() async {
        let model = await modelWithResults(api: FakeAPI())
        #expect(model.toast == nil)
        model.showToast("Address copied")
        #expect(model.toast == Toast("Address copied", kind: .confirmation))
        #expect(model.toast?.isProblem == false)
        model.dismissToast()
        #expect(model.toast == nil)
    }
}

@MainActor
@Suite("PlannerModel: change-location sheet")
struct ChangeLocationTests {
    private func plannedModel(api: FakeAPI, locator: FakeLocator = FakeLocator()) async -> PlannerModel {
        api.searchResult = .success(Fixtures.response(Fixtures.manyVenues(3)))
        let model = PlannerModel(api: api, locator: locator, preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        return model
    }

    @Test func doesNothingWithoutALocation() {
        let model = PlannerModel(api: FakeAPI(), locator: FakeLocator(), preferences: MemoryPreferences(), defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius)
        model.beginChangeLocation()
        #expect(!model.isChangingLocation)
        #expect(model.phase == .needsLocation) // the first-run gate is not this sheet
    }

    @Test func openingAndCancellingKeepsEverything() async {
        let api = FakeAPI()
        let model = await plannedModel(api: api)
        await model.planDay()
        model.focusPlanStop("v1")
        let camera = model.camera.commandID
        let before = (model.location, model.result, model.plan, model.daySelection, model.selectedVenueID, model.prompt, model.sheet)

        model.beginChangeLocation()
        #expect(model.isChangingLocation)
        #expect(model.phase == .plan)          // nothing reset, map not dimmed
        #expect(!model.isMapDimmed)
        model.locationText = "somewhere"

        model.cancelChangeLocation()

        #expect(!model.isChangingLocation)
        #expect(model.location == before.0)
        #expect(model.result == before.1)
        #expect(model.plan == before.2)
        #expect(model.daySelection == before.3)
        #expect(model.selectedVenueID == before.4)
        #expect(model.prompt == before.5)
        #expect(model.sheet == before.6)
        #expect(model.camera.commandID == camera)
        #expect(model.locationText.isEmpty)
        #expect(api.locationQueries.isEmpty)
    }

    @Test func onlyASuccessfulNewLocationClearsAndRecentres() async {
        let api = FakeAPI()
        let model = await plannedModel(api: api)
        await model.planDay()
        let porto = LocationResult(label: "Ribeira · Porto", city: "Porto", lat: 41.14, lng: -8.61)

        // A place that cannot be found: the error shows in the sheet, everything stays.
        model.beginChangeLocation()
        api.locationResults = .failure(APIError.notFound(code: "location_not_found", message: "No match."))
        await model.pickLocation("zzzz")
        #expect(model.isChangingLocation)
        #expect(model.locationError != nil)
        #expect(model.phase == .plan)
        #expect(model.daySelection == ["v1", "v2"])
        #expect(model.location?.label == "Alfama · Lisbon")

        api.locationResults = .success([porto])
        await model.pickLocation("Porto")

        #expect(!model.isChangingLocation)
        #expect(model.location?.label == "Ribeira · Porto")
        #expect(model.location?.source == .manual)
        #expect(model.phase == .idle)
        #expect(model.result == nil && model.plan == nil)
        #expect(model.daySelection.isEmpty)
        #expect(model.camera.command == .frame(center: porto.coordinate, radiusMeters: 2000))
        #expect(model.prompt == "museums") // the typed prompt survives
    }

    @Test func aFailedDeviceRetryIsAToastAndKeepsEverything() async {
        let api = FakeAPI()
        let model = await plannedModel(api: api)
        let denied = PlannerModel(api: api, locator: FakeLocator(result: .failure(.denied)), preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
        _ = denied // (a separate model proves the first-run copy below)
        await denied.useDeviceLocation()
        #expect(denied.locationError != nil)   // first run: inline in the gate
        #expect(denied.toast == nil)

        // Same failure with a location already known → toast only.
        api.locationResults = .success([Fixtures.lisbon])
        let retrying = PlannerModel(api: api, locator: FlakyLocator(), preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
        await retrying.useDeviceLocation()     // first call succeeds
        await retrying.runQuick("museums")
        retrying.toggleDaySelection("v1")
        retrying.beginChangeLocation()

        await retrying.useDeviceLocation()     // second call fails

        #expect(retrying.toast?.message.contains("in time") == true)
        #expect(retrying.toast?.isProblem == true)
        #expect(retrying.locationError == nil)
        #expect(retrying.location != nil)
        #expect(retrying.phase == .results)
        #expect(retrying.daySelection == ["v1"])
        #expect(retrying.isChangingLocation)   // the sheet stays open for another try
        _ = model
    }

    @Test func cancellingAbandonsALookupInFlight() async {
        let api = SlowLocationAPI()
        let model = PlannerModel(api: api, locator: FakeLocator(), preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
        await model.useDeviceLocation()
        model.beginChangeLocation()

        let lookup = Task { await model.pickLocation("Porto") }
        for _ in 0..<2000 {
            if await api.gate.waitingCount == 1 { break }
            await Task.yield()
        }
        model.cancelChangeLocation()
        await api.gate.open()
        await lookup.value

        #expect(model.location?.label == "Alfama · Lisbon")
        #expect(!model.isLocating)
        #expect(!model.isChangingLocation)
    }
}

/// Succeeds once, then times out.
private final class FlakyLocator: LocationProviding, @unchecked Sendable {
    private let lock = NSLock()
    private var calls = 0

    func currentLocation() async throws -> Coordinate {
        let call = lock.withLock { calls += 1; return calls }
        if call == 1 { return Coordinate(lat: 38.7118, lng: -9.13) }
        throw LocationError.timedOut
    }
}

/// Location search that waits on a gate.
private final class SlowLocationAPI: OdysseyAPI, @unchecked Sendable {
    let gate = Gate()
    private let inner = FakeAPI()

    func searchLocations(query: String) async throws -> [LocationResult] {
        await gate.wait()
        return [LocationResult(label: "Ribeira · Porto", city: "Porto", lat: 41.14, lng: -8.61)]
    }
    func reverseGeocode(_ coordinate: Coordinate) async throws -> LocationResult { try await inner.reverseGeocode(coordinate) }
    func context(location: Coordinate, localTime: String) async throws -> ContextResponse { try await inner.context(location: location, localTime: localTime) }
    func searchVenues(_ request: VenueSearchRequest) async throws -> VenueSearchResponse { try await inner.searchVenues(request) }
    func travelTimes(_ request: TravelTimesRequest) async throws -> TravelTimesResponse { try await inner.travelTimes(request) }
    func plan(_ request: PlanRequest) async throws -> PlanResult { try await inner.plan(request) }
    func legal(ifNoneMatch etag: String?) async throws -> LegalFetch { try await inner.legal(ifNoneMatch: etag) }
    func createPlanLink(title: String, plan: PlanLinkPlan) async throws -> CreatedPlanLink {
        try await inner.createPlanLink(title: title, plan: plan)
    }
}
