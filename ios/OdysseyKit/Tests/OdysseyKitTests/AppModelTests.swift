import Foundation
import Testing
@testable import OdysseyKit

private let code = "K7M2PQ4T"

/// The whole app on one phone: what the wiring alone decides.
@MainActor
private final class Phone {
    let api = FakeAPI()
    let timers = FakeTimers()
    let location: FakeLocation
    let store: MemoryDayStore
    let passes: MemoryPasses
    let app: AppModel
    var planner: PlannerModel { app.planner }
    var trips: TripModel { app.trips }

    init(permission: LocationPermission = .granted, signedIn: Bool = false, inTrip: Bool = false, store: MemoryDayStore = MemoryDayStore(), passes: MemoryPasses = MemoryPasses()) {
        self.passes = passes
        api.isSignedIn = signedIn
        location = FakeLocation(permission)
        self.store = store
        if inTrip { passes.kept[code] = "pass-1" }
        app = AppModel(
            api: api, location: location, timers: timers, preferences: MemoryPreferences(), dayStore: store,
            passes: passes, leftTrips: MemoryLeftTrip(), locale: Locale(identifier: "en_US"), deviceTimeZone: Fixtures.newYork
        )
    }

    func start() async {
        app.cameOnScreen()
        await settle()
    }

    func openTrip() async {
        app.open(URL(string: "https://odyssey.eugenebednik.com/t/\(code)")!)
        await settle()
    }

    /// A planned day, the way a person gets to one.
    func planDay() async {
        planner.setPlace(Fixtures.soho)
        planner.say("museums")
        await settle()
        planner.togglePick(Fixtures.art)
        planner.togglePick(Fixtures.market)
        planner.openDay()
        await settle()
        #expect(planner.day != nil)
    }

    var asked: Int {
        api.locations.count + api.names.count + api.searches.count + api.travel.count + api.plans.count + api.mine.count + api.tripsRead.count
    }
}

@Suite("The app: opening it")
@MainActor
struct AppStartTests {
    @Test func doesNothingBeforeItIsOnScreen() async {
        let phone = Phone(signedIn: true, inTrip: true)
        await settle()
        #expect(!phone.planner.ready)
        #expect(phone.asked + phone.api.contexts.count + phone.api.accounts.count + phone.api.providersAsked.count == 0)
        #expect(phone.timers.running == 0)
        #expect(!phone.location.isWatched)
    }

    @Test func asksWhoIsSignedInButNotForTheLocationAndOpensNoTrip() async {
        let phone = Phone(permission: .prompt, signedIn: true, inTrip: true)
        await phone.start()
        phone.app.cameOnScreen()
        await settle()
        #expect(phone.planner.ready)
        #expect(phone.trips.providers == ["apple", "google"])
        #expect(phone.trips.account == Fixtures.ana)
        #expect(phone.api.accounts.count == 1)
        #expect(phone.location.fixes.count == 0)
        #expect(!phone.location.isWatched)
        #expect(phone.trips.trip == nil)
        #expect(!phone.trips.viewing)
    }

    @Test func showsTheDayThisPhoneKeptWithoutAskingForOne() async {
        let before = Phone()
        await before.start()
        await before.planDay()
        let again = Phone(store: before.store)
        await again.start()
        #expect(again.planner.screen == .day)
        #expect(again.planner.day == before.planner.day)
        #expect(again.asked == 0)
    }
}

@Suite("The app: on screen and off")
@MainActor
struct AppScreenTests {
    @Test func thePinFollowsThePersonWhileItIsSeenAndNotAMomentLonger() async {
        let phone = Phone()
        await phone.start()
        phone.planner.useDevice()
        await settle()
        #expect(phone.location.isWatched)
        phone.app.leftScreen()
        #expect(!phone.location.isWatched)
        #expect(phone.timers.running == 0)
        phone.app.cameOnScreen()
        await settle()
        #expect(phone.location.isWatched)
    }

    /// Started on a train, in a tunnel: nobody could be asked who this is.
    @Test func theAccountIsLoadedWhenOdysseyComesBack() async {
        let phone = Phone(signedIn: true)
        phone.api.accounts.fail(APIError.offline)
        phone.api.providersAsked.fail(APIError.offline)
        await phone.start()
        #expect(phone.trips.account == nil)
        // There is a sign-in all the same, to use and to sign out of.
        #expect(phone.trips.isSignedIn)
        phone.app.leftScreen()
        phone.app.cameOnScreen()
        await settle()
        #expect(phone.trips.account == Fixtures.ana)
        #expect(phone.trips.providers == ["apple", "google"])
        // Known by now: not asked again.
        phone.app.leftScreen()
        phone.app.cameOnScreen()
        await settle()
        #expect(phone.api.accounts.count == 2)

        // The Menu asks as well, as it opens.
        let menu = Phone(signedIn: true)
        menu.api.accounts.fail(APIError.offline)
        await menu.start()
        await menu.trips.restore()
        #expect(menu.trips.account == Fixtures.ana)
        // A sign-in that is not taken any more is none.
        let refused = Phone(signedIn: true)
        refused.api.accounts.usual = { [api = refused.api] _ in
            api.isSignedIn = false
            throw APIError.says("sign_in_required", 401)
        }
        await refused.start()
        #expect(!refused.trips.isSignedIn)
    }

    // Answers come when they come, also after the app has gone to the background.
    @Test func anAnswerThatComesOffScreenStartsNothing() async {
        let phone = Phone(signedIn: true, inTrip: true)
        let account = phone.api.accounts.wait(), fix = phone.location.fixes.wait(), trip = phone.api.tripsRead.wait()
        await phone.start()
        phone.planner.useDevice()
        await phone.openTrip()
        phone.app.leftScreen()
        account.resolve(Fixtures.ana)
        fix.resolve(FakeLocation.here)
        trip.resolve(phone.api.trip)
        await settle()
        #expect(phone.planner.placeSource == .device)
        #expect(phone.trips.trip != nil)
        #expect(!phone.location.isWatched)
        #expect(phone.timers.running == 0)

        // Back again, all of it goes on.
        phone.app.cameOnScreen()
        await settle()
        #expect(phone.location.isWatched)
        #expect(phone.timers.running == 2) // the clock, and the look at the trip
    }

    @Test func theClockGoesOnWhileItIsSeen() async {
        let phone = Phone()
        await phone.start()
        await phone.timers.advance(.seconds(60))
        #expect(phone.planner.localNow.clockText == "12:41")
        phone.app.leftScreen()
        await phone.timers.advance(.seconds(600))
        #expect(phone.planner.localNow.clockText == "12:41")
        phone.app.cameOnScreen()
        #expect(phone.planner.localNow.clockText == "12:51")
    }

    @Test func inATripThePinFollowsTooButOnlyWhereTheLocationIsAllowedAlready() async {
        let phone = Phone(permission: .prompt, inTrip: true)
        await phone.start()
        await phone.openTrip()
        #expect(phone.trips.viewing)
        #expect(!phone.location.isWatched)
        phone.location.answer(.granted)
        await settle()
        #expect(phone.location.isWatched)
        // Seeing where you are is not showing it.
        phone.location.move(to: FakeLocation.here)
        await settle()
        #expect(phone.api.positions.count == 0)
    }

    @Test func sharingStopsOffScreenAndGoesOnWhenItIsBackIfItWasTurnedOnHere() async {
        let phone = Phone(inTrip: true)
        await phone.start()
        await phone.openTrip()
        phone.trips.startSharing()
        phone.location.move(to: FakeLocation.here)
        await settle()
        #expect(phone.trips.switchState == .on)
        #expect(phone.api.positions.count == 1)

        phone.app.leftScreen()
        #expect(!phone.trips.sharing)
        #expect(!phone.location.isWatched)
        #expect(phone.timers.running == 0)
        await phone.timers.advance(.seconds(30))
        #expect(phone.api.positions.count == 1)

        phone.app.cameOnScreen()
        await settle()
        phone.location.move(to: FakeLocation.here)
        await settle()
        #expect(phone.trips.switchState == .on)
        #expect(phone.api.positions.count == 2)
    }

    @Test func sharingNeverStartsByItselfAndWhatTheOthersSeeIsLookedAtAtOnce() async {
        let phone = Phone(inTrip: true)
        phone.api.put(FakeLocation.here) // from before the app was closed
        await phone.start()
        await phone.openTrip()
        #expect(phone.trips.switchState == .old)
        phone.app.leftScreen()
        phone.api.put(nil) // too old to be shown by now
        phone.app.cameOnScreen()
        await settle()
        phone.location.move(to: FakeLocation.here)
        await settle()
        #expect(phone.api.positions.count == 0)
        #expect(phone.trips.switchState == .off)
    }

    // The question about the location covers the app. Taking that for leaving it would drop the
    // very thing that was asked for.
    @Test func theQuestionAboutTheLocationIsNotLeavingTheApp() async {
        let phone = Phone(permission: .prompt, inTrip: true)
        await phone.start()
        await phone.openTrip()
        phone.trips.startSharing()
        phone.app.cameOnScreen() // active again, never having been in the background
        await phone.timers.advance(.seconds(40))
        #expect(phone.trips.switchState == .waiting)
        #expect(phone.location.isWatched)
        phone.location.answer(.granted)
        phone.location.move(to: FakeLocation.here)
        await settle()
        #expect(phone.trips.switchState == .on)
    }

    @Test func theHostIsAskedToSendADayTheGroupDoesNotHaveYetAGuestIsNot() async {
        let phone = Phone(inTrip: true)
        await phone.start()
        #expect(phone.planner.groupPlan == .noTrip)
        await phone.openTrip()
        #expect(phone.planner.groupPlan == .hosting(nil))
        phone.api.trip = Fixtures.trip(host: false)
        await phone.trips.refresh()
        #expect(phone.planner.groupPlan == .noTrip)
    }
}

@Suite("The app: from a trip to the steps")
@MainActor
struct AppTripDayTests {
    private func day(_ date: String) -> TripPlan {
        TripPlan(date: date, mode: .walk, timeZone: Fixtures.newYorkZone, stops: [TripStop(name: "Market Hall", lat: 40.726276, lng: -73.999308, arrive: "09:00", depart: "10:00")])
    }

    /// The host has a day on the trip, and a last day after it.
    private func host(_ date: String = Fixtures.date) async -> Phone {
        let phone = Phone(inTrip: true)
        phone.api.setPlan(day(date))
        phone.api.end(on: "2027-06-30", Fixtures.newYorkZone)
        await phone.start()
        await phone.planDay()
        await phone.openTrip()
        return phone
    }

    @Test func theNextDayOfTheGroupStartsWithoutTheOneThatIsOver() async {
        let phone = await host()
        #expect(phone.trips.awaitsNextDay)
        // Something is left of it to do: it is kept.
        #expect(phone.app.hasOwnDay)
        phone.app.planAnotherDay()
        #expect(!phone.trips.viewing)
        #expect(phone.planner.day != nil)

        await phone.openTrip()
        phone.timers.now = Fixtures.moment("2026-12-24T04:00:00Z") // eleven in the evening
        phone.app.leftScreen()
        phone.app.cameOnScreen()
        await settle()
        #expect(!phone.app.hasOwnDay)
        phone.app.planAnotherDay()
        #expect(!phone.trips.viewing)
        #expect(phone.planner.day == nil && phone.planner.screen == .say)
        #expect(phone.app.message?.undo != nil)
    }

    /// A trip for the summer, started in winter: today is not the group's business.
    @Test func aDayLongBeforeTheOneOfTheGroupIsPlannedAsIfThereWereNoTrip() async {
        let near = await host("2026-12-30"), far = await host("2026-12-31")
        #expect(near.app.groupTrip?.code == code)
        #expect(near.planner.mainAction == .sendToGroup(text: "Send the new day to the group"))
        #expect(far.trips.hosted?.code == code)
        #expect(far.app.groupTrip == nil)
        #expect(far.planner.mainAction != .sendToGroup(text: "Send the new day to the group"))
    }
}

@Suite("The app: signing out, links and the way back")
@MainActor
struct AppWayTests {
    /// Closing Odyssey loses neither the trip nor that the day is the group's.
    @Test func aHostsDayStillBelongsToTheirTripAfterwards() async {
        let before = Phone(inTrip: true)
        await before.start()
        await before.planDay()
        await before.openTrip()
        let again = Phone(store: before.store, passes: before.passes)
        await again.start()
        #expect(again.planner.screen == .day)
        #expect(!again.trips.viewing)
        #expect(again.trips.running?.code == code)
        #expect(again.planner.groupPlan == .hosting(nil))
        #expect(again.planner.mainAction == .sendToGroup(text: "Send the new day to the group"))
        #expect(again.api.positions.count == 0)
        // Its day passes while the phone lies in a pocket: it is no running trip any more.
        again.api.setPlan(TripPlan(date: Fixtures.date, mode: .walk, timeZone: Fixtures.newYorkZone, stops: [
            TripStop(name: "Market Hall", lat: 40.726276, lng: -73.999308, arrive: "15:29", depart: "16:09"),
        ]))
        again.app.leftScreen()
        again.timers.now = Fixtures.moment("2026-12-24T05:00:00Z")
        again.app.cameOnScreen()
        await settle()
        #expect(again.trips.running == nil)
        #expect(again.planner.groupPlan == .noTrip)
    }

    @Test func aMessageAboutTheDayStaysOnTheSteps() async {
        let phone = Phone(inTrip: true)
        await phone.start()
        await phone.planDay()
        phone.planner.removeStop(Fixtures.art.id)
        #expect(phone.app.message?.own == true)
        await phone.openTrip()
        #expect(phone.planner.message != nil)
        #expect(phone.app.message == nil)
        // What the trip says is no part of the day.
        phone.planner.tell(Message(text: "Ben joined the trip.", seconds: 6))
        #expect(phone.app.message?.text == "Ben joined the trip.")
    }

    @Test func signingOutClearsTheDayOnThisPhone() async {
        let phone = Phone(signedIn: true)
        await phone.start()
        await phone.planDay()
        #expect(phone.trips.isSignedIn)
        #expect(phone.store.data != nil)
        await phone.trips.signOut()
        await settle()
        #expect(phone.store.data == nil)
        #expect(phone.planner.day == nil)
        #expect(phone.planner.place == nil)
        #expect(phone.planner.picks.isEmpty)
        #expect(phone.planner.screen == .say)
        #expect(!phone.api.isSignedIn)
    }

    private let shared = PlanLink(
        id: "K7M2PQ4TXH", title: "SoHo, Dec 23", shareUrl: "https://odyssey.example/p/K7M2PQ4TXH", sharedAt: nil, expiresAt: "2027-01-22T17:40:00Z",
        plan: TripPlan(date: Fixtures.date, mode: .walk, stops: [TripStop(name: "Market Hall", lat: 40.726276, lng: -73.999308, arrive: "15:29", depart: "16:09")])
    )

    @Test func aLinkOpensWhatItIsForAndTheMapShowsThat() async throws {
        let phone = Phone(inTrip: true), day = shared
        phone.api.openedLinks.usual = { _ in day }
        await phone.start()
        await phone.planDay()
        #expect(phone.app.mapScene()?.pins.count == 2)

        #expect(phone.app.open(try #require(URL(string: "odyssey://p/K7M2PQ4TXH"))))
        await settle()
        #expect(phone.app.links.link == day)
        #expect(phone.app.mapScene()?.pins.map(\.name) == ["Market Hall"])

        await phone.openTrip()
        #expect(phone.app.links.openID == nil)
        #expect(phone.trips.viewing)

        #expect(!phone.app.open(try #require(URL(string: "https://odyssey.eugenebednik.com/privacy"))))
        #expect(phone.trips.viewing)
    }

    @Test func backTakesWhatLiesOnTopFirstAndATripGoesOn() async throws {
        let phone = Phone(inTrip: true), day = shared
        phone.api.openedLinks.usual = { _ in day }
        await phone.start()
        #expect(!phone.app.canGoBack)
        #expect(!phone.app.back())
        await phone.planDay()

        await phone.openTrip()
        phone.planner.openSheet(.leaveTrip)
        #expect(phone.app.back())
        #expect(phone.planner.sheet == nil)
        #expect(phone.trips.viewing)
        #expect(phone.app.back())
        #expect(!phone.trips.viewing)
        #expect(phone.trips.trip != nil)

        // Under it the day is as it was left.
        #expect(phone.planner.screen == .day)
        #expect(phone.app.canGoBack)
        #expect(phone.app.back())
        #expect(phone.planner.screen == .pick)

        phone.app.open(try #require(URL(string: "odyssey://p/K7M2PQ4TXH")))
        await settle()
        #expect(phone.app.back())
        #expect(phone.app.links.openID == nil)
        #expect(phone.planner.screen == .pick)
    }
}

@Suite("The way back in memory")
@MainActor
struct MemoryTrailTests {
    private func entry(_ screen: Screen = .pick, n: Int = 1) -> Entry { Entry(run: 7, screen: screen, n: n) }

    @Test func goesBackOneStepAtATimeAndNotBeyondTheFirst() {
        let trail = MemoryTrail()
        var shown: [Entry?] = []
        trail.listen { shown.append($0) }
        #expect(!trail.back())
        trail.push(entry(.say, n: 0))
        trail.push(entry())
        trail.replace(entry(n: 2))
        #expect(trail.current == entry(n: 2))
        #expect(trail.entries.count == 2)
        #expect(trail.back())
        #expect(!trail.back())
        #expect(shown == [entry(.say, n: 0)])
    }
}
