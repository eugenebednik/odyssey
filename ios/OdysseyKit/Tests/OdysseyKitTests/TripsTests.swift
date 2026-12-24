import Foundation
import Testing
@testable import OdysseyKit

@Suite("Trips as the API sends them")
struct TripDecodingTests {
    private let json = """
    {"trip":{"code":"K7M2PQ4T","name":"SoHo, Dec 23","shareUrl":"https://odyssey.example/t/K7M2PQ4T","expiresAt":"2027-01-22T17:40:00Z","youAreHost":false,
     "sharedPlan":{"title":"SoHo, Dec 23","setBy":"Ana","setAt":"2026-12-23T16:20:00Z","plan":{"date":"2026-12-23","mode":"walk","timeZone":"America/New_York",
       "stops":[{"name":"Market Hall","kind":"Food hall","lat":40.726276,"lng":-73.999308,"arrive":"15:29","depart":"16:09"}]}},
     "members":[{"id":"m1","displayName":"Ana","isHost":true,"isYou":false,"sharing":true,"position":{"lat":40.7,"lng":-74,"accuracyM":12,"at":"2026-12-23T17:40:00Z"}},
                {"id":"m2","displayName":"Ben","isHost":false,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-2"}
    """

    @Test func aTripWithADayAndTwoPeople() throws {
        let response = try APIClient.decode(TripResponse.self, from: Data(json.utf8))
        let trip = response.trip
        #expect(response.tripToken == "pass-2")
        #expect(trip.sharedPlan?.plan.timeZone == "America/New_York")
        #expect(trip.sharedPlan?.plan.stops.first?.depart == "16:09")
        #expect(trip.pins.map(\.displayName) == ["Ana"])
        #expect(trip.you?.displayName == "Ben")
        #expect(trip.members.map(\.title) == ["Ana, started the trip", "Ben (you)"])
        #expect(trip.members.map(\.status) == ["On the map", "Not on the map"])
    }

    @Test func whenATripIsOverIsReadAsAMoment() throws {
        let trip = try APIClient.decode(Trip.self, from: Data("""
        {"code":"K7M2PQ4T","name":"x","shareUrl":"u","expiresAt":"2027-01-28T05:00:00Z","lastDay":"2026-12-28","timeZone":"America/New_York",
         "endsAt":"2026-12-29T05:00:00Z","over":true,"now":"2026-12-29T05:00:01.000Z","youAreHost":false,"members":[]}
        """.utf8))
        #expect(trip.lastDay == "2026-12-28" && trip.timeZone == "America/New_York" && trip.over == true)
        #expect(trip.endsAt == Fixtures.moment("2026-12-29T05:00:00Z"))
        #expect(trip.now == Fixtures.moment("2026-12-29T05:00:01Z"))
        // None was set: over and deleted at the same moment.
        let open = try APIClient.decode(Trip.self, from: Data(#"{"code":"K7M2PQ4T","name":"x","shareUrl":"u","expiresAt":"2027-01-22T17:40:00Z","lastDay":null,"timeZone":null,"endsAt":"2027-01-22T17:40:00Z","over":false,"now":"2026-12-23T17:40:00Z","youAreHost":false,"members":[]}"#.utf8))
        #expect(open.lastDay == nil && open.timeZone == nil && open.over == false)
    }

    @Test func whoIsBlockedWhatWasReportedAndWhetherTheInviteIsOpen() throws {
        func read(_ invite: String, _ person: String, _ day: String) throws -> Trip {
            try APIClient.decode(Trip.self, from: Data("""
            {"code":"K7M2PQ4T","name":"SoHo","shareUrl":"u","expiresAt":"2027-01-22T17:40:00Z","youAreHost":true\(invite),
             "sharedPlan":{"title":"SoHo","setBy":"Ben","setAt":"2026-12-23T16:20:00Z","plan":{"stops":[]}\(day)},
             "members":[{"id":"m2","displayName":"Ben","isHost":false,"isYou":false,"sharing":false,"position":null\(person)}]}
            """.utf8))
        }
        let now = try read(#","inviteOpen":false"#, #","blocked":true,"reports":["offensive","spam"]"#, #","reports":["unkind"]"#)
        #expect(now.inviteOpen == false)
        #expect(now.members[0].status == "Blocked")
        #expect(now.sharedPlan?.reports == ["unkind"])
        // One that this version does not know yet breaks nothing.
        #expect(ReportReason.reported(now.members[0].reports) == "offensive name or words, something else")
        // Taken off the map once the trip is over, they are still blocked.
        #expect(now.ended.members[0].blocked == true)

        // An older server says nothing about any of it.
        let old = try read("", "", "")
        #expect(old.inviteOpen == nil && old.members[0].blocked == nil && old.sharedPlan?.reports == nil)
        #expect(old.members[0].status == "Not on the map")
        #expect(ReportReason.reported(old.members[0].reports) == nil)
    }

    @Test func theReasonsOfAReportInTheWordsOfTheButtons() {
        #expect(ReportReason.reasonsFor(day: false).map(\.label) == ["Unkind or threatening", "Offensive name or words", "Nobody knows this person", "Something else"])
        #expect(ReportReason.reasonsFor(day: true).map(\.rawValue) == ["unkind", "offensive", "other"])
        // Two that nobody knows yet are one thing to read.
        #expect(ReportReason.reported(["spam", "other", "stranger", "scam"]) == "something else, nobody knows this person")
        #expect(ReportReason.reported([]) == nil)
    }

    // Sent by an app from before a plan had a date, a way of getting there or times.
    @Test func anOlderPlanStillReads() throws {
        let plan = try APIClient.decode(TripPlan.self, from: Data(#"{"stops":[{"name":"Market Hall","lat":40.7,"lng":-74}]}"#.utf8))
        #expect(plan == TripPlan(stops: [TripStop(name: "Market Hall", lat: 40.7, lng: -74)]))
    }

    @Test func aRouteToTheGroup() throws {
        let route = try APIClient.decode(MemberRoute.self, from: Data("""
        {"stop":{"index":1,"name":"Museum of Design","lat":40.72483,"lng":-74.011453,"arrive":"13:42","depart":"15:12"},
         "minutes":12,"distanceMeters":950,"encodedPolyline":null,"estimated":true}
        """.utf8))
        #expect(route.stop.index == 1)
        #expect(route.estimated)
        #expect(route.encodedPolyline == nil)
    }
}

@Suite("What a phone remembers about trips")
struct TripStoresTests {
    private func withDefaults(_ body: (UserDefaults) throws -> Void) throws {
        let suite = "odyssey.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        try body(defaults)
    }

    // A guest who opens the app again must not become a second pin, which is the whole reason the
    // pass is kept apart from the session token.
    @Test func aPassIsKeptPerTripAndAllOfThemGoAtOnce() throws {
        try withDefaults { defaults in
            let passes = UserDefaultsTripPasses(defaults: defaults)
            passes.setPass("pass-1", for: "K7M2PQ4T")
            passes.setPass("pass-2", for: "AAAA2222")
            passes.setPass(nil, for: "K7M2PQ4T")
            #expect(passes.pass(for: "K7M2PQ4T") == nil)
            #expect(passes.pass(for: "AAAA2222") == "pass-2")

            defaults.set("12h", forKey: "odyssey.time.format")
            passes.setPass("pass-1", for: "K7M2PQ4T")
            passes.clear()
            #expect(passes.pass(for: "K7M2PQ4T") == nil)
            #expect(passes.pass(for: "AAAA2222") == nil)
            // Nothing but the passes.
            #expect(defaults.string(forKey: "odyssey.time.format") == "12h")
        }
    }

    @Test func theTripThatWasLeftIsACodeAndAName() throws {
        try withDefaults { defaults in
            let store = UserDefaultsLeftTrip(defaults: defaults)
            #expect(store.left() == nil)
            store.remember(KnownTrip(code: "K7M2PQ4T", name: "SoHo, Dec 23"))
            #expect(UserDefaultsLeftTrip(defaults: defaults).left() == KnownTrip(code: "K7M2PQ4T", name: "SoHo, Dec 23"))
            store.remember(nil)
            #expect(store.left() == nil)
            defaults.set(Data("not json".utf8), forKey: "odyssey.left-trip")
            #expect(store.left() == nil)
        }
    }

    @Test func theTripsThisPhoneIsInAreKeptNextToTheirPasses() throws {
        try withDefaults { defaults in
            let passes = UserDefaultsTripPasses(defaults: defaults)
            passes.setPass("pass-1", for: "K7M2PQ4T")
            let trip = KnownTrip(code: "K7M2PQ4T", name: "A day out, Dec 23", until: Fixtures.moment("2026-12-24T05:00:00Z"))
            let other = KnownTrip(code: "AAAA2222", name: "Porto")
            passes.rememberOpened([trip, other])
            let again = UserDefaultsTripPasses(defaults: defaults)
            #expect(again.all() == ["K7M2PQ4T": "pass-1"])
            #expect(again.opened() == [trip, other])
            // Kept by a version that knew of a single one, and not when it is over.
            defaults.set(Data(#"{"code":"K7M2PQ4T","name":"A day out, Dec 23"}"#.utf8), forKey: "odyssey.opened-trip")
            #expect(again.opened() == [KnownTrip(code: "K7M2PQ4T", name: "A day out, Dec 23")])
            again.clear()
            #expect(again.opened().isEmpty && again.all().isEmpty)
            #expect(defaults.data(forKey: "odyssey.opened-trip") == nil)
        }
    }

    /// The keychain outlives the app: whoever installs it next need not be who deleted it.
    @Test func aSignInFromAnEarlierInstallIsForgotten() throws {
        try withDefaults { defaults in
            let store = InMemoryAccountTokenStore(token: "somebody")
            store.forgetEarlierInstall(defaults)
            #expect(store.read() == nil)
            store.write("me")
            store.forgetEarlierInstall(defaults)
            #expect(store.read() == "me")
        }
        // An update is no new install.
        try withDefaults { defaults in
            defaults.set("12h", forKey: "odyssey.time.format")
            let store = InMemoryAccountTokenStore(token: "me")
            store.forgetEarlierInstall(defaults)
            #expect(store.read() == "me")
        }
    }

    @Test func aStoredSignInComesBackAndSigningOutErasesIt() {
        let store = InMemoryAccountTokenStore()
        #expect(store.read() == nil)
        store.write("token")
        #expect(store.read() == "token")
        store.write(nil)
        #expect(store.read() == nil)
    }
}
