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
    func planDay(_ when: When = .now) async {
        planner.setPlace(Fixtures.soho)
        planner.setWhen(when)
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

    @Test func theLocationIsNotWatchedForNothing() async {
        let phone = Phone(inTrip: true)
        phone.api.clock = { [timers = phone.timers] in timers.now }
        phone.api.end(on: Fixtures.date, Fixtures.newYorkZone)
        await phone.start()
        phone.planner.setPlace(Fixtures.soho)
        await phone.openTrip()
        #expect(phone.location.isWatched)
        // Its screen is closed, and the day is planned somewhere else.
        phone.trips.leaveView()
        #expect(!phone.location.isWatched)
        await phone.openTrip()
        #expect(phone.location.isWatched)
        // It is over, and its screen still open.
        phone.timers.now = Fixtures.moment("2026-12-24T04:59:58Z")
        phone.app.leftScreen()
        phone.app.cameOnScreen()
        await settle()
        #expect(phone.location.isWatched)
        await phone.timers.advance(.seconds(3))
        #expect(phone.trips.over && !phone.location.isWatched)

        // "Where I am" goes on without the trip, and with no place at all nobody needs to know.
        for isHere in [true, false] {
            let own = Phone(inTrip: true)
            await own.start()
            if isHere { own.planner.useDevice() }
            await settle()
            await own.openTrip()
            own.location.move(to: FakeLocation.here)
            own.trips.leaveView()
            #expect(own.location.isWatched == isHere)
            own.app.leftScreen()
            own.app.cameOnScreen()
            await settle()
            #expect(own.location.isWatched == isHere)
        }
        let rig = Rig(permission: .granted)
        rig.planner.follow()
        rig.location.move(to: FakeLocation.here)
        rig.planner.offScreen()
        rig.planner.backOnScreen()
        #expect(rig.planner.here != nil && !rig.location.isWatched)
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
        #expect(phone.planner.groupPlan == .hosting(nil, until: nil))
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
        // For the day after the one that is over.
        #expect(phone.planner.when == .local("2026-12-24T10:00"))
    }

    @Test func theNextDayIsPlannedForTheNextDay() async {
        // The afternoon of the 23rd, and either side of ten on the 24th.
        let morning = When.local("2026-12-24T10:00")
        for (now, when) in [("2026-12-23T18:00:00Z", morning), ("2026-12-24T14:59:00Z", morning), ("2026-12-24T15:01:00Z", When.now)] {
            let phone = Phone(inTrip: true)
            phone.timers.now = Fixtures.moment(now)
            phone.api.setPlan(day(Fixtures.date))
            phone.api.end(on: "2026-12-28", Fixtures.newYorkZone)
            await phone.start()
            await phone.openTrip()
            #expect(phone.trips.next == .nextDay)
            phone.app.planAnotherDay()
            #expect(phone.planner.when == when)
            #expect(!phone.trips.viewing && phone.app.message == nil)
            // It can be another one.
            #expect(phone.planner.setWhen(.local("2026-12-25T09:00")))
            #expect(phone.planner.when == .local("2026-12-25T09:00"))
        }
        // The first day of a trip is for whenever they say.
        let first = Phone(inTrip: true)
        first.api.end(on: "2026-12-28", Fixtures.newYorkZone)
        await first.start()
        await first.openTrip()
        #expect(first.trips.next == .firstDay)
        first.app.planAnotherDay()
        #expect(first.planner.when == .now && !first.trips.viewing)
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

    /// The host of a trip that ends on that day has planned one for `mine`.
    private func ending(_ lastDay: String?, now: String = "2026-12-23T17:40:00Z", mine: When, host: Bool = true) async -> Phone {
        let phone = Phone(inTrip: true)
        phone.timers.now = Fixtures.moment(now)
        phone.api.clock = { [timers = phone.timers] in timers.now }
        phone.api.trip = Fixtures.trip(host: host, members: [Fixtures.member(host: host)])
        phone.api.setPlan(day(lastDay ?? Fixtures.date))
        if let lastDay { phone.api.end(on: lastDay, Fixtures.newYorkZone) }
        await phone.start()
        await phone.planDay(mine)
        await phone.openTrip()
        phone.trips.leaveView()
        return phone
    }

    @Test func aDayLongAfterTheTripIsPlannedAlone() async {
        let near = await ending(Fixtures.date, mine: .local("2026-12-30T10:00")), far = await ending(Fixtures.date, mine: .local("2026-12-31T10:00"))
        #expect(near.app.groupTrip?.code == code)
        #expect(near.planner.mainAction == .sendToGroup(text: "Send the new day to the group"))
        #expect(far.trips.hosted?.code == code && far.app.groupTrip == nil)
        #expect(far.planner.mainAction != .sendToGroup(text: "Send the new day to the group"))
        // The last day counts, not the one the group sees.
        let long = await ending("2026-12-25", mine: .local("2027-01-01T10:00"))
        #expect(long.app.groupTrip?.code == code)
    }

    @Test func aTripThatIsOverCanGoOn() async {
        let phone = await ending(Fixtures.date, now: "2026-12-24T15:00:00Z", mine: .now)
        #expect(phone.trips.over && phone.app.groupTrip == nil)
        #expect(phone.app.tripToGoOn?.name == "SoHo, Dec 23")
        // "Share your day" stays the button.
        #expect(phone.planner.mainAction != .sendToGroup(text: "Send the new day to the group"))
        phone.api.shared.fail(APIError.offline)
        #expect(await phone.app.sendDay() == false)
        #expect(phone.planner.message?.text == "You seem to be offline." && phone.planner.message?.retry != nil)
        #expect(await phone.app.sendDay())
        #expect(phone.api.shared.last?.plan.date == "2026-12-24")
        #expect(!phone.trips.over && phone.app.groupTrip?.code == code && phone.app.tripToGoOn == nil)
        #expect(phone.api.created.count == 0)

        // Up to a week after its end, for a day after its last one, by the host.
        let last = await ending(Fixtures.date, now: "2026-12-30T15:00:00Z", mine: .now)
        #expect(last.app.tripToGoOn != nil)
        last.timers.now = Fixtures.moment("2026-12-31T05:00:01Z")
        last.trips.tick()
        #expect(last.planner.day != nil && last.app.tripToGoOn == nil)
        #expect(await ending(Fixtures.date, now: "2026-12-31T05:01:00Z", mine: .now).app.tripToGoOn == nil)
        #expect(await ending(Fixtures.date, now: "2026-12-24T15:00:00Z", mine: .local("2026-12-31T10:00")).app.tripToGoOn == nil)
        #expect(await ending(Fixtures.date, now: "2026-12-24T15:00:00Z", mine: .now, host: false).app.tripToGoOn == nil)
        #expect(await ending(nil, now: "2026-12-24T15:00:00Z", mine: .now).app.tripToGoOn == nil)
        // One that goes on has "Send it to the group".
        #expect(await ending("2026-12-28", mine: .now).app.tripToGoOn == nil)
        // Its last day is not a day after it.
        let same = await ending("2026-12-24", mine: .local("2026-12-24T10:00"))
        same.timers.now = Fixtures.moment("2026-12-25T05:00:01Z")
        same.trips.tick()
        await settle()
        #expect(same.trips.over && same.app.tripToGoOn == nil)
    }

    @Test func tryingAgainSendsTheSameDayToTheSameTrip() async throws {
        let friends = PlanLink(
            id: "K7M2PQ4TXH", title: "Alfama", shareUrl: "https://odyssey.example/p/K7M2PQ4TXH", sharedAt: nil, expiresAt: "2027-01-22T17:40:00Z", plan: day("2026-12-30")
        )
        /// The host has planned one, with a trip in Porto and a link of a friend at hand.
        func ready() async -> Phone {
            let phone = await ending("2026-12-28", mine: .now)
            phone.api.openedLinks.usual = { _ in friends }
            phone.api.second = Fixtures.trip("AAAA2222", name: "Porto")
            phone.passes.kept["AAAA2222"] = "pass-2"
            return phone
        }
        func leave(_ phone: Phone, for other: String) async {
            if other == "Porto" { await phone.trips.open(code: "AAAA2222") } else { phone.app.open(URL(string: "odyssey://p/K7M2PQ4TXH")!) }
            await settle()
        }
        func mine(_ phone: Phone) -> [TripPlan] { phone.api.shared.asked.map(\.plan) }

        for other in ["", "Porto", "a friend's day"] {
            let phone = await ready()
            phone.api.shared.fail(APIError.offline)
            #expect(await phone.app.sendDay() == false)
            #expect(phone.app.message?.text == "You seem to be offline.")
            let again = try #require(phone.app.message?.retry)
            if !other.isEmpty {
                await leave(phone, for: other)
                // It is not about what is on screen now.
                #expect(phone.planner.message == nil)
            }
            again()
            await settle()
            #expect(phone.api.sharedIn == (other == "Porto" ? [code] : [code, code]))
            #expect(Set(mine(phone).map(\.date)) == [Fixtures.date] && Set(mine(phone).map(\.stops.count)) == [2])
            #expect(phone.trips.error == nil)
        }

        // They left before it had failed.
        for other in ["Porto", "a friend's day"] {
            let phone = await ready(), late = phone.api.shared.wait()
            let sending = Task { await phone.app.sendDay() }
            await settle()
            await leave(phone, for: other)
            late.reject(APIError.offline)
            _ = await sending.value
            #expect(phone.planner.message == nil && phone.trips.error == nil && !phone.trips.canRetry && !phone.app.isSending)
            #expect(phone.api.sharedIn == [code])
        }

        // The day was changed or cleared since: there is another one to send, or none.
        for clear in [true, false] {
            let phone = await ready()
            phone.api.shared.fail(APIError.offline)
            await phone.app.sendDay()
            if clear { phone.planner.clearDay() } else { phone.planner.removeStop(Fixtures.art.id) }
            await phone.timers.advance(.seconds(2))
            #expect(phone.planner.message?.retry == nil)
        }
    }

    @Test func replacingADayThatGoesOnCanBeUndone() async throws {
        func texts(_ phone: Phone) -> String? { phone.app.message?.text }
        // The group's day is for tomorrow, which is the last one.
        func sent() async throws -> (Phone, undo: @MainActor () -> Void) {
            let phone = await ending("2026-12-24", mine: .local("2026-12-25T10:00"))
            #expect(await phone.app.sendDay())
            let message = try #require(phone.app.message)
            #expect(message.text == "The group sees Fri, Dec 25 now, instead of Thu, Dec 24. The last day is now Fri, Dec 25.")
            #expect(message.seconds == 12)
            return (phone, try #require(message.undo))
        }
        let (phone, undo) = try await sent()
        await phone.timers.advance(.seconds(11.9))
        #expect(phone.app.message != nil)
        // First the day, then the end of the trip.
        let slow = phone.api.shared.wait()
        undo()
        await settle()
        #expect(phone.api.shared.last?.plan == day("2026-12-24") && phone.api.lastDays.count == 0)
        phone.api.setPlan(day("2026-12-24"))
        slow.resolve(phone.api.trip)
        await settle()
        #expect(phone.trips.plan == day("2026-12-24"))
        #expect(phone.api.lastDays.asked.map(\.lastDay) == ["2026-12-24"] && phone.trips.trip?.lastDay == "2026-12-24")
        // Both in one message.
        #expect(texts(phone) == "The group sees Thu, Dec 24 again. The last day is now Thu, Dec 24." && phone.app.message?.undo == nil)
        await phone.timers.advance(.seconds(6.1))
        #expect(phone.app.message == nil)

        // The day could not be put back: that is tried again, and the end goes along.
        let (offline, back) = try await sent()
        offline.api.shared.fail(APIError.offline)
        back()
        await settle()
        #expect(texts(offline) == "You seem to be offline." && offline.api.lastDays.count == 0)
        offline.app.message?.retry?()
        await settle()
        #expect(offline.trips.plan == day("2026-12-24") && offline.trips.trip?.lastDay == "2026-12-24")
        #expect(texts(offline) == "The group sees Thu, Dec 24 again. The last day is now Thu, Dec 24.")
        // The day could, and its end could not: only that is left to do.
        let (half, undoHalf) = try await sent()
        half.api.lastDays.fail(APIError.offline)
        undoHalf()
        await settle()
        #expect(texts(half) == "You seem to be offline." && half.trips.plan == day("2026-12-24"))
        let count = half.api.shared.count
        half.app.message?.retry?()
        await settle()
        #expect(half.api.shared.count == count && half.trips.trip?.lastDay == "2026-12-24" && half.trips.error == nil)
        #expect(texts(half) == "The group sees Thu, Dec 24 again. The last day is now Thu, Dec 24.")

        // Somebody has moved the end by hand since: that stays.
        let (moved, undoMoved) = try await sent()
        await moved.trips.changeLastDay(to: "2026-12-29")
        undoMoved()
        await settle()
        #expect(moved.trips.plan == day("2026-12-24") && moved.trips.trip?.lastDay == "2026-12-29" && moved.api.lastDays.count == 1)
        #expect(texts(moved) == "The group sees Thu, Dec 24 again.")
        // Another trip is opened: the message goes, and what it offered with it.
        let (other, undoOther) = try await sent()
        other.api.second = Fixtures.trip("AAAA2222", name: "Porto")
        other.passes.kept["AAAA2222"] = "pass-2"
        await other.trips.open(code: "AAAA2222")
        #expect(other.planner.message == nil)
        undoOther()
        await settle()
        #expect(other.api.sharedIn == [code])

        // It goes on, and the last day was no matter.
        let long = await ending("2026-12-28", mine: .local("2026-12-25T10:00"))
        await long.app.sendDay()
        #expect(texts(long) == "The group sees Fri, Dec 25 now, instead of Mon, Dec 28.")
        long.app.message?.undo?()
        await settle()
        #expect(long.trips.plan == day("2026-12-28") && long.api.lastDays.count == 0)
        #expect(texts(long) == "The group sees Mon, Dec 28 again.")

        // The day of the group is over, though its date is not; or it is the same date.
        let over = await host()
        over.trips.leaveView()
        over.planner.clearDay()
        await over.planDay(.local("2026-12-24T10:00"))
        await over.app.sendDay()
        #expect(over.api.shared.last?.plan.date == "2026-12-24")
        #expect(texts(over) == "The group sees this day now." && over.app.message?.undo == nil)
        let same = await ending("2026-12-24", mine: .local("2026-12-24T10:00"))
        await same.app.sendDay()
        #expect(texts(same) == "The group sees this day now." && same.app.message?.undo == nil)
    }

    /// The message strip lies under the sheet.
    @Test func whatDidNotWorkInTheShareSheetIsSaidInIt() async {
        let phone = await ending(Fixtures.date, now: "2026-12-24T15:00:00Z", mine: .now)
        phone.planner.openSheet(.share)
        phone.api.shared.fail(APIError.offline)
        #expect(await phone.app.sendDay() == false)
        #expect(phone.app.sendProblem == "That didn't work. You seem to be offline.")
        #expect(phone.planner.message == nil && phone.trips.error == nil)
        // Pressed again it is old news. The sheet is closed before the answer: then the strip says it.
        let late = phone.api.shared.wait()
        let sending = Task { await phone.app.sendDay() }
        await settle()
        #expect(phone.app.sendProblem == nil)
        phone.planner.closeSheet()
        late.reject(APIError.offline)
        #expect(await sending.value == false)
        #expect(phone.app.message?.text == "You seem to be offline." && phone.app.message?.retry != nil && phone.app.sendProblem == nil)
        phone.app.message?.retry?()
        await settle()
        #expect(!phone.trips.over && phone.trips.plan?.date == "2026-12-24")
    }

    /// A day in Lisbon planned in New York, while nobody knows yet what time it is in Lisbon.
    private func lisbonDay(inTrip: Bool) async -> (Phone, Later<ContextResponse>) {
        let phone = Phone(signedIn: true, inTrip: inTrip), clock = phone.api.contexts.wait()
        await phone.start()
        if inTrip {
            await phone.openTrip()
            phone.trips.leaveView()
        }
        phone.planner.setPlace(Fixtures.lisbon)
        phone.planner.say("museums")
        await phone.timers.advance(PlannerModel.zoneWait)
        phone.planner.togglePick(Fixtures.art)
        phone.planner.togglePick(Fixtures.market)
        phone.planner.openDay()
        await phone.timers.advance(PlannerModel.zoneWait)
        #expect(phone.planner.day != nil && phone.planner.zone == nil)
        return (phone, clock)
    }

    @Test func startingATripWaitsForTheClockThere() async throws {
        let (phone, clock) = await lisbonDay(inTrip: false)
        let starting = Task { await phone.app.startTrip(name: "Lisbon", lastDay: Fixtures.date) }
        await settle()
        // The button says so, and a second press does nothing.
        #expect(phone.app.isSending)
        #expect(await phone.app.startTrip(name: "Lisbon", lastDay: Fixtures.date) == false)
        #expect(phone.api.created.count == 0)
        clock.resolve(Fixtures.context(zone: Fixtures.lisbonZone))
        #expect(await starting.value)
        #expect(phone.api.created.last?.timeZone == Fixtures.lisbonZone)
        #expect(phone.api.shared.last?.plan.timeZone == Fixtures.lisbonZone)
        #expect(phone.api.created.count == 1 && !phone.app.isSending)

        // Three seconds, and no longer: then this phone's clock is the best there is.
        let (late, _) = await lisbonDay(inTrip: false)
        let waited = Task { await late.app.startTrip(name: "Lisbon", lastDay: Fixtures.date) }
        await late.timers.advance(PlannerModel.zoneWait - .milliseconds(1))
        #expect(late.api.created.count == 0)
        await late.timers.advance(.milliseconds(1))
        #expect(await waited.value)
        #expect(late.api.created.last?.timeZone == Fixtures.newYorkZone)

        // The same for a day that is sent to a trip there is.
        let (host, there) = await lisbonDay(inTrip: true)
        let sending = Task { await host.app.sendDay() }
        await settle()
        #expect(host.app.isSending && host.api.shared.count == 0)
        there.resolve(Fixtures.context(zone: Fixtures.lisbonZone))
        #expect(await sending.value)
        #expect(host.api.shared.last?.plan.timeZone == Fixtures.lisbonZone)

        // Another trip was opened meanwhile: the day is not for those people.
        let (moved, slow) = await lisbonDay(inTrip: true)
        let other = Task { await moved.app.sendDay() }
        await settle()
        moved.api.second = Fixtures.trip("AAAA2222", name: "Porto")
        moved.passes.kept["AAAA2222"] = "pass-2"
        await moved.trips.open(code: "AAAA2222")
        slow.resolve(Fixtures.context(zone: Fixtures.lisbonZone))
        #expect(await other.value == false)
        #expect(moved.trips.trip?.code == "AAAA2222" && moved.api.shared.count == 0)

        // It was cleared meanwhile: there is nothing to send any more.
        let (cleared, open) = await lisbonDay(inTrip: false)
        let nothing = Task { await cleared.app.startTrip(name: "Lisbon", lastDay: Fixtures.date) }
        await settle()
        cleared.planner.clearDay()
        open.resolve(Fixtures.context(zone: Fixtures.lisbonZone))
        #expect(await nothing.value == false)
        #expect(cleared.api.created.count == 0 && !cleared.app.isSending)
    }

    /// Of a day somebody sent the clock is asked for once more, when the first answer was none.
    @Test func startingATripWithASentDayWaitsForTheClockThereToo() async throws {
        for first in [nil, Fixtures.context(zone: nil)] as [ContextResponse?] {
            let phone = Phone(signedIn: true)
            let plan = TripPlan(date: Fixtures.date, mode: .walk, stops: day(Fixtures.date).stops)
            phone.api.openedLinks.usual = { id in
                PlanLink(id: id, title: "Alfama", shareUrl: "https://odyssey.example/p/\(id)", sharedAt: nil, expiresAt: "2027-01-22T17:40:00Z", plan: plan)
            }
            if let first { phone.api.contexts.next(first) } else { phone.api.contexts.fail(APIError.offline) }
            await phone.start()
            phone.app.open(try #require(URL(string: "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH")))
            await settle()
            #expect(phone.app.groupDay?.title == "Alfama" && phone.app.groupDay?.plan.timeZone == nil)
            let clock = phone.api.contexts.wait()
            let starting = Task { await phone.app.startTrip(name: "Alfama", lastDay: Fixtures.date) }
            await settle()
            #expect(phone.app.isSending && phone.api.created.count == 0)
            clock.resolve(Fixtures.context(zone: Fixtures.lisbonZone))
            #expect(await starting.value)
            #expect(phone.api.created.last?.timeZone == Fixtures.lisbonZone)
            #expect(phone.api.contexts.count == 2 && phone.app.links.openID == nil)
        }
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
        #expect(again.planner.groupPlan == .hosting(nil, until: nil))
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

@Suite("The app: somebody who should not be there")
@MainActor
struct AppReportTests {
    /// The host's phone, just started: the trip is known, and nobody looks at it.
    private func host(_ trip: Trip) async -> Phone {
        let phone = Phone(passes: {
            let passes = MemoryPasses()
            passes.kept[code] = "pass-1"
            passes.known = [KnownTrip(code: code, name: "SoHo, Dec 23", until: nil)]
            return passes
        }())
        phone.api.trip = trip
        await phone.start()
        return phone
    }

    /// "Somebody reported Ben." is said anywhere; "Look" leads to what can be done about it.
    @Test func theOrganizerLooksIntoAReport() async throws {
        var ben = TripRig.ben
        ben.reports = ["offensive"]
        let phone = await host(Fixtures.trip(members: [Fixtures.member(), ben]))
        #expect(!phone.trips.viewing)
        let message = try #require(phone.app.message)
        #expect(message.text == "Somebody reported Ben.")
        #expect(message.action?.label == "Look")
        #expect(message.seconds == nil)
        message.action?.run()
        await settle()
        #expect(phone.trips.viewing)
        #expect(phone.planner.sheet == .person)
        #expect(phone.app.person?.displayName == "Ben")
        #expect(phone.app.message == nil)

        // They leave while it is open: then there is nothing left to do about them.
        phone.api.trip = Fixtures.trip()
        await phone.trips.refresh()
        #expect(phone.planner.sheet == nil)
        phone.app.openPerson(ben.id)
        #expect(phone.planner.sheet == nil)
    }

    @Test func lookingIntoAReportedDayShowsTheDay() async throws {
        var shared = SharedPlan(title: "SoHo", setBy: "Ben", setAt: "2026-12-23T16:20:00Z", plan: TripPlan(date: Fixtures.date, mode: .walk, timeZone: Fixtures.newYorkZone, stops: []))
        shared.reports = ["other"]
        let phone = await host(Fixtures.trip(plan: shared, members: [Fixtures.member(), TripRig.ben]))
        #expect(phone.app.message?.text == "Somebody reported the day.")
        phone.app.message?.action?.run()
        await settle()
        #expect(phone.trips.viewing)
        #expect(phone.planner.sheet == nil)
        #expect(phone.app.looksAtDay)
        phone.app.dayWasShown()
        #expect(!phone.app.looksAtDay)
    }

    /// Dealt with from the list, there is nothing to look into any more.
    @Test func theMessageGoesOnceTheReportIsDealtWith() async throws {
        var ben = TripRig.ben
        ben.reports = ["offensive"]
        let phone = await host(Fixtures.trip(members: [Fixtures.member(), ben]))
        await phone.openTrip()
        #expect(phone.app.message?.text == "Somebody reported Ben.")
        #expect(await phone.trips.dismissReports(ben))
        #expect(phone.app.message == nil)
        #expect(phone.trips.members.last?.reports == [])
    }
}

@Suite("The app: deleting the account")
@MainActor
struct AppDeletionTests {
    private let confirmation = AppleConfirmation(authorizationCode: "code-1", identityToken: "token-1")

    private func signedIn(withApple: Bool = true) async -> Phone {
        let phone = Phone(signedIn: true)
        phone.api.confirmsWithApple = withApple
        await phone.start()
        #expect(phone.trips.confirmsWithApple == withApple)
        return phone
    }

    @Test func appleIsAskedFirstAndWhatItGaveGoesAlong() async {
        let phone = await signedIn()
        var asked = 0
        await phone.app.deleteAccount {
            asked += 1
            #expect(phone.app.isAskingApple)
            #expect(phone.api.deletions.count == 0)
            return .confirmed(confirmation)
        } open: { _ in }
        #expect(asked == 1)
        #expect(!phone.app.isAskingApple)
        #expect(phone.api.confirmations == [confirmation])
        #expect(!phone.trips.isSignedIn && !phone.trips.confirmsWithApple)
        #expect(phone.app.message?.text == "Your account is deleted.")
        #expect(phone.app.message?.seconds == 6)
    }

    @Test func appleSheetClosedSendsNothingAndDeletesNothing() async {
        let phone = await signedIn()
        await phone.app.deleteAccount { .cancelled } open: { _ in }
        #expect(phone.api.deletions.count == 0)
        #expect(phone.trips.isSignedIn)
        #expect(phone.app.message == nil)
        #expect(phone.trips.error == nil)
    }

    @Test func withoutAppleItIsDeletedAllTheSameAndTheRestIsSaid() async throws {
        let phone = await signedIn()
        phone.api.deletions.next(false)
        var opened: [URL] = []
        await phone.app.deleteAccount { .unreachable } open: { opened.append($0) }
        #expect(phone.api.confirmations == [nil])
        #expect(!phone.trips.isSignedIn)
        let message = try #require(phone.app.message)
        #expect(message.text == "Your account is deleted. Apple may still list Odyssey among your apps.")
        #expect(message.action?.label == "Take it off there")
        #expect(message.seconds == nil)
        message.action?.run()
        #expect(opened.map(\.absoluteString) == ["https://support.apple.com/en-us/102571"])
    }

    @Test func nobodyIsSentToAppleWhoDidNotSignInThere() async {
        let phone = await signedIn(withApple: false)
        await phone.app.deleteAccount {
            Issue.record("Apple was asked")
            return .cancelled
        } open: { _ in }
        #expect(phone.api.confirmations == [nil])
        #expect(phone.app.message?.text == "Your account is deleted.")
    }

    @Test func whatWentWrongIsSaidAndTheAccountIsStillThere() async {
        let phone = await signedIn()
        phone.api.deletions.fail(APIError.offline)
        await phone.app.deleteAccount { .confirmed(confirmation) } open: { _ in }
        #expect(phone.trips.error == APIError.offline.userMessage)
        #expect(phone.trips.isSignedIn)
        #expect(phone.app.message == nil)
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
