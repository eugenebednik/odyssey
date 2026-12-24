import Foundation
import Testing
@testable import OdysseyKit

@Suite("The planner: searching")
@MainActor
struct PlannerSearchTests {
    @Test func aSecondSearchKeepsPicksAndDay() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let day = planner.day, first = planner.shown
        planner.goTo(.pick)
        let answer = rig.api.searches.wait()
        planner.search("lunch")
        await settle()
        // The old list stays until the new one is there.
        #expect(planner.searching)
        #expect(planner.shown == first)
        #expect(planner.wordsOnScreen == "lunch")

        answer.resolve(Fixtures.response(Fixtures.lunch))
        await settle()
        #expect(planner.shown?.venues == Fixtures.lunch)
        #expect(rig.pickNames == [Fixtures.art.name, Fixtures.design.name, Fixtures.market.name])
        #expect(planner.day == day)
        #expect(planner.earlierPicks == [Fixtures.art, Fixtures.design])
        #expect(planner.earlierRows.map(\.venue.id) == [Fixtures.art.id, Fixtures.design.id])
        #expect(rig.steps == ["say", "pick1", "day", "pick1", "pick2"])
    }

    @Test func aFailedSearchKeepsTheOldList() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(Fixtures.art, Fixtures.design, Fixtures.market)
        rig.api.searches.fail(APIError.broken)
        planner.search("lunch")
        await settle()
        #expect(planner.current?.state == .failed)
        #expect(planner.shown?.words == "museums")
        #expect(planner.problem == Problem(
            title: "I couldn't look for \"lunch\"",
            text: "Something went wrong on our side. The places below are from \"museums\", and your 3 places are safe.", boxed: true
        ))
        // The bar still works; only one thing glows.
        #expect(planner.bar == Bar(kind: .plan, text: "Plan my day · 3 places", glows: false))

        planner.retry()
        await settle()
        #expect(planner.problem == nil)
        #expect(planner.shown?.words == "lunch")
        #expect(planner.bar.glows)
        #expect(rig.pickNames.count == 3)
    }

    @Test func aFirstSearchThatFailsKeepsTheWordsAndHasOneButton() async {
        let rig = Rig(), planner = rig.planner
        rig.api.searches.fail(APIError.offline)
        planner.setPlace(Fixtures.soho)
        planner.say("museums")
        await settle()
        #expect(planner.problem == Problem(title: "I couldn't look for that", text: "You seem to be offline. Your words are still here.", boxed: false))
        #expect(planner.bar == Bar(kind: .retry, text: "Try again", glows: true))
        planner.retry()
        await settle()
        #expect(planner.shown?.words == "museums")
        #expect(rig.steps == ["say", "pick2"])
    }

    @Test func takingTooLongIsSaidAsThat() async {
        let rig = await Rig.withList()
        rig.api.searches.fail(APIError.tooSlow)
        rig.planner.search("lunch")
        await settle()
        #expect(rig.planner.problem?.text == "It took too long. The places below are from \"museums\".")
    }

    @Test func tooManySearchesSaysHowLongAndDoesNotAskBefore() async throws {
        let rig = await Rig.withList(), planner = rig.planner
        rig.api.searches.fail(APIError.tooMany(2))
        planner.search("lunch")
        await settle()
        #expect(planner.retryIn == 2)
        #expect(try #require(planner.problem).text.contains("That was a lot of searches in a minute. You can try again in 2 seconds."))
        planner.retry()
        await settle()
        #expect(rig.api.searches.count == 2)
        // It counts down by itself.
        await rig.timers.advance(.milliseconds(1100))
        #expect(planner.retryIn == 1)
        await rig.timers.advance(.milliseconds(1100))
        #expect(planner.retryIn == 0)
        planner.retry()
        await settle()
        #expect(planner.shown?.words == "lunch")
    }

    @Test func aStoppedSearchLeavesNoTrace() async {
        let rig = await Rig.withList(), planner = rig.planner
        let before = (searches: planner.searches, reach: planner.reach, shown: planner.shown)
        var cancelled = false
        rig.api.searches.usual = { _ in
            do { try await Task.sleep(for: .seconds(600)) } catch { cancelled = true }
            throw CancellationError()
        }
        planner.openSheet(.reach)
        planner.setReach(Reach(mode: .drive, minutes: 20))
        await settle()
        #expect(planner.searching)
        planner.stop()
        await settle()
        #expect(cancelled)
        #expect(!planner.searching)
        #expect(planner.searches == before.searches)
        #expect(planner.shown == before.shown)
        #expect(planner.reach == before.reach)
        #expect(planner.message == nil)
        #expect(rig.steps == ["say", "pick1"])
    }

    @Test func stoppingTheFirstSearchGoesBackToTheQuestion() async {
        let rig = Rig(), planner = rig.planner
        planner.setPlace(Fixtures.soho)
        rig.api.searches.hang()
        planner.say("museums")
        await settle()
        planner.stop()
        #expect(planner.screen == .say)
        #expect(planner.searches.isEmpty)
        #expect(planner.fieldWords == "museums")
        #expect(!planner.canGoBack)
        #expect(!planner.back())
    }

    @Test func sameWordsAskNothing() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.search(" Museums ")
        await settle()
        #expect(rig.api.searches.count == 1)
        #expect(planner.message?.text == "These are the places for those words.")
        // With another distance it is another question, asked once.
        planner.setReach(Reach(mode: .walk, minutes: 45))
        await settle()
        #expect(rig.api.searches.count == 2)
        #expect(rig.api.searches.last?.query == "museums")
        #expect(rig.api.searches.last?.radius == Radius(value: 2.8, unit: .km))
    }

    @Test func theSameWordsFromSayItShowTheListThatIsThere() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.goTo(.say)
        planner.say("museums")
        await settle()
        #expect(planner.screen == .pick)
        #expect(rig.api.searches.count == 1)
        #expect(rig.steps == ["say", "pick1", "say", "pick1"])
    }

    @Test func theSameDistanceOrTheSameWayAgainAsksNothing() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.openSheet(.mode)
        planner.setDayMode(.walk)
        await settle()
        planner.goTo(.pick)
        planner.openSheet(.reach)
        planner.setReach(Reach(mode: .walk, minutes: 30))
        await settle()
        #expect(planner.sheet == nil)
        #expect(rig.api.searches.count == 1)
        #expect(rig.api.plans.count == 1)
    }

    @Test func theSameWordsUnderAFailedSearchBringTheListBackWithoutAsking() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.api.searches.fail(APIError.broken)
        planner.search("lunch")
        await settle()
        planner.search("museums")
        await settle()
        #expect(rig.api.searches.count == 2)
        #expect(planner.problem == nil)
        #expect(planner.shown?.id == planner.current?.id)
    }

    @Test func wideningAsksOnceAndReplaces() async {
        let rig = await Rig.withList(words: "nothing"), planner = rig.planner
        #expect(planner.current?.state == .empty)
        #expect(planner.problem == nil)
        #expect(planner.bar == Bar(kind: .widen, text: "Look within a 45 min walk", glows: true))
        var asked: [String] = []
        while let wider = planner.wider {
            asked.append("\(wider.mode) \(wider.minutes)")
            let calls = rig.api.searches.count
            planner.widen()
            await settle()
            #expect(rig.api.searches.count == calls + 1)
            #expect(planner.current?.words == "nothing")
        }
        #expect(asked == ["walk 45", "walk 60", "drive 20", "drive 40", "drive 60"])
        #expect(planner.bar == Bar(kind: .none, text: "Try other words above, or another place.", glows: false))
        // One step back, whatever was tried.
        #expect(rig.steps.count == 2)
        #expect(planner.searches.count == 1)
    }

    @Test func saysSoWhenItTakesLong() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.api.searches.wait()
        planner.search("lunch")
        await rig.timers.advance(PlannerModel.slowAfter - .milliseconds(1))
        #expect(!planner.slow)
        await rig.timers.advance(.milliseconds(1))
        #expect(planner.slow)
        planner.stop()
        #expect(!planner.slow)
        // An answer ends it too, a list as well as a day.
        planner.search("lunch")
        await settle()
        rig.pick(Fixtures.art, Fixtures.design)
        planner.openDay()
        await settle()
        await rig.timers.advance(PlannerModel.slowAfter * 2)
        #expect(!planner.slow)
    }

    @Test func aListWithSomethingOnItIsNotWidened() async {
        let rig = await Rig.withList()
        rig.planner.widen()
        await settle()
        #expect(rig.api.searches.count == 1)
        #expect(rig.planner.howFarText == "30 min walk")
    }

    @Test func countsEachSearchFromItsOwnBeginning() async {
        let rig = await Rig.withList(), planner = rig.planner
        let first = rig.api.searches.wait()
        planner.search("parks")
        await rig.timers.advance(PlannerModel.slowAfter - .seconds(1))
        rig.api.searches.wait()
        planner.search("lunch")
        await rig.timers.advance(.seconds(2))
        #expect(!planner.slow)
        // The first one ends; the second still takes long.
        first.resolve(Fixtures.response([Fixtures.park]))
        await rig.timers.advance(PlannerModel.slowAfter)
        #expect(planner.slow)
    }

    @Test func showsReckonedTimesAtOnceAndRoutedOnesWhenTheyCome() async {
        let rig = Rig(), planner = rig.planner
        let times = rig.api.travel.wait()
        planner.setPlace(Fixtures.soho)
        planner.say("museums")
        await settle()
        let art = { planner.rows.first { $0.venue.id == Fixtures.art.id } }
        #expect(art()?.way == "11 min walk")
        times.resolve(TravelTimesResponse(mode: .walk, source: "google", results: [
            TravelTime(id: Fixtures.art.id, minutes: 9, distanceMeters: 700, estimated: false),
        ]))
        await settle()
        #expect(art()?.way == "9 min walk")
        #expect(art()?.distance == "0.4 mi")
    }
}

@Suite("The planner: time")
@MainActor
struct PlannerTimeTests {
    /// Shut on Christmas Eve; the park says nothing about its hours.
    private let museum = Fixtures.venue("shut", "Shut on the 24th", hours: Fixtures.hours(onDates: ["2026-12-24": []]))

    @Test func aNewTimeSearchesNothing() async throws {
        let rig = Rig(), planner = rig.planner
        rig.api.lists["museums"] = [museum, Fixtures.kitchen, Fixtures.park, Fixtures.design]
        planner.setPlace(Fixtures.soho)
        planner.say("museums")
        await settle()
        #expect(planner.rows.map(\.venue.name) == [museum.name, Fixtures.design.name, Fixtures.kitchen.name, Fixtures.park.name])
        rig.pick(museum)
        let calls = { rig.api.searches.count + rig.api.contexts.count + rig.api.travel.count }
        let before = calls()

        #expect(planner.setWhen(.local("2026-12-24T18:30")))
        await settle()
        #expect(calls() == before)
        #expect(planner.rows.map { "\($0.venue.name): \($0.statusText)" } == [
            "Nordic Kitchen: Open until 12\(nb)AM", "Museum of Design: Closes soon, at 8\(nb)PM", "Riverside Park: Hours unknown",
            "Shut on the 24th: Closed on Thursday",
        ])
        // Picked before and shut then: it stays picked, and can be taken out but not added.
        let last = try #require(planner.rows.last)
        #expect(last.picked)
        #expect(!last.canAdd)
        #expect(planner.pickNote?.text == "Hours are for tomorrow, 6:30\(nb)PM.")
        #expect(planner.whenText == "Tomorrow, 6:30\(nb)PM")
        #expect(planner.isPlanned)

        // Further away than the dated week: an ordinary Monday.
        planner.setWhen(.local("2027-01-04T12:00"))
        #expect(planner.rows.first { $0.venue.id == "shut" }?.statusText == "Open until 6\(nb)PM")
    }

    @Test func aTimeThatIsOverIsNotTaken() async {
        let planner = await Rig.withList().planner
        #expect(!planner.setWhen(.local("\(Fixtures.date)T12:39")))
        #expect(planner.when == .now)
        #expect(planner.setWhen(.local("\(Fixtures.date)T12:40")))
    }

    @Test func aChosenDayThatIsOverIsNowAgainWhenSomethingIsAskedFor() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.setWhen(.local("2026-12-24T10:00"))
        rig.timers.now = Fixtures.moment("2026-12-25T15:00:00Z")
        planner.tick()
        planner.search("lunch")
        await settle()
        #expect(planner.when == .now)
        #expect(rig.api.searches.last?.localTime == "2026-12-25T10:00")
    }

    @Test func thePlacesClockDecides() async throws {
        let rig = await Rig.withList(place: Fixtures.lisbon), planner = rig.planner
        // The search waited to learn what time it is there.
        #expect(rig.api.searches.asked.first?.localTime == "\(Fixtures.date)T17:40")
        #expect(planner.whenText == "Now, 5:40\(nb)PM")
        let note = try #require(planner.pickNote)
        #expect(note.text == "It's 5:40\(nb)PM there now. Planning ahead?")
        #expect(note.link == "Choose a day")
        #expect(planner.rows.map(\.statusText) == ["Closes soon, at 6\(nb)PM", "Open until 8\(nb)PM", "Closed since 5\(nb)PM"])
        rig.pass(minutes: 30)
        #expect(planner.whenText == "Now, 6:10\(nb)PM")
    }

    @Test func theListDoesNotShuffleAsTheClockMovesOn() async {
        let rig = await Rig.withList(), planner = rig.planner
        #expect(planner.rows.first?.venue.id == Fixtures.maritime.id)
        rig.pass(minutes: 5 * 60)
        #expect(planner.rows.first?.venue.id == Fixtures.maritime.id)
        #expect(planner.rows.first?.statusText == "Closed since 5\(nb)PM")
        // Opened again it is in order.
        planner.goTo(.say)
        planner.goTo(.pick)
        #expect(planner.rows.first?.venue.id == Fixtures.art.id)
    }

    @Test func aZoneThatTakesTooLongIsNotWaitedFor() async {
        let rig = Rig(), planner = rig.planner
        let zone = rig.api.contexts.wait()
        planner.setPlace(Fixtures.lisbon)
        planner.say("museums")
        await rig.timers.advance(PlannerModel.zoneWait - .milliseconds(1))
        #expect(rig.api.searches.count == 0)
        await rig.timers.advance(.milliseconds(1))
        #expect(rig.api.searches.last?.localTime == "\(Fixtures.date)T12:40")
        rig.pick(Fixtures.art, Fixtures.design)
        let venues = planner.shown?.venues
        // When it comes, only the times change.
        zone.resolve(Fixtures.context(zone: Fixtures.lisbonZone))
        await settle()
        #expect(planner.localNow.localTimeString == "\(Fixtures.date)T17:40")
        #expect(planner.shown?.venues == venues)
        // In order for that time: the maritime museum is shut by then.
        #expect(planner.rows.map(\.venue.id) == [Fixtures.art.id, Fixtures.design.id, Fixtures.maritime.id])
        #expect(planner.picks.count == 2)
        #expect(rig.api.searches.count == 1)
    }

    /// 4 PM is over in Lisbon and still to come by this phone's clock, 12:40.
    @Test func aChosenTimeIsNotJudgedByTheWrongClock() async {
        let rig = Rig(), planner = rig.planner
        let zone = rig.api.contexts.wait()
        planner.setPlace(Fixtures.lisbon)
        planner.setWhen(.local("\(Fixtures.date)T16:00"))
        planner.say("museums")
        await settle()
        #expect(rig.api.searches.count == 0)
        zone.resolve(Fixtures.context(zone: Fixtures.lisbonZone))
        await settle()
        #expect(rig.api.searches.last?.localTime == "\(Fixtures.date)T17:40")
        #expect(planner.message?.text == "4\(nb)PM has passed, so this is for now.")

        // The other way round, for the day as well: 10 AM is over here, and still to come in Honolulu.
        let honolulu = LocationResult(label: "Waikiki · Honolulu", city: "Honolulu", lat: 21.28, lng: -157.83)
        for answer in ["Pacific/Honolulu", nil] {
            let far = Rig(), planner = far.planner
            far.api.contexts.hang()
            planner.setPlace(honolulu)
            #expect(planner.setWhen(.local("\(Fixtures.date)T10:00")))
            let late = far.api.contexts.wait()
            planner.say("museums")
            await settle()
            if answer != nil { late.resolve(Fixtures.context(zone: answer)) }
            await far.timers.advance(PlannerModel.zoneWait)
            #expect(far.api.searches.last?.localTime == "\(Fixtures.date)T10:00")
            far.pick(Fixtures.art, Fixtures.design)
            planner.openDay()
            await far.timers.advance(PlannerModel.zoneWait)
            #expect(far.lastPlan.localTime == "\(Fixtures.date)T10:00")
            #expect(planner.when == .local("\(Fixtures.date)T10:00"))
            #expect(planner.message == nil)
        }
    }

    @Test func whereThePhoneIsNeedsNoZone() async {
        let phone = Rig(permission: .granted)
        phone.api.contexts.hang()
        phone.planner.say("museums")
        await settle()
        #expect(phone.api.searches.last?.localTime == "\(Fixtures.date)T12:40")
    }

    @Test func aZoneThatCouldNotBeFetchedIsAskedForAgainByTheNextSearch() async {
        let rig = Rig()
        rig.api.contexts.fail(APIError.offline)
        rig.planner.setPlace(Fixtures.lisbon)
        await settle()
        #expect(rig.planner.zone == nil)
        rig.planner.say("museums")
        await settle()
        #expect(rig.api.contexts.count == 2)
        #expect(rig.api.searches.last?.localTime == "\(Fixtures.date)T17:40")
    }

    /// The weather came, the clock did not: that is no answer about the clock.
    @Test func anEmptyAnswerAboutTheClockIsAskedAgain() async {
        let rig = Rig(), planner = rig.planner
        rig.api.contexts.next(Fixtures.context(zone: nil))
        planner.setPlace(Fixtures.lisbon)
        await settle()
        #expect(planner.context != nil && planner.zone == nil)
        rig.api.contexts.usual = { _ in Fixtures.context(zone: Fixtures.lisbonZone) }
        planner.say("museums")
        await settle()
        #expect(rig.api.contexts.count == 2 && planner.zone == Fixtures.lisbonZone)
        #expect(rig.api.searches.last?.localTime == "\(Fixtures.date)T17:40")
        // Nor does a later one take away what is known by then.
        rig.api.contexts.usual = { _ in Fixtures.context(zone: nil) }
        rig.pass(minutes: 24 * 60)
        planner.loadContext()
        await settle()
        #expect(rig.api.contexts.count == 3 && planner.zone == Fixtures.lisbonZone)
        // Another place does.
        planner.setPlace(Fixtures.soho)
        await settle()
        #expect(planner.zone == nil)
    }

    @Test(arguments: [nil, "Mars/Olympus_Mons"] as [String?])
    func withoutAZoneThisPhoneKnowsItsOwnClockStandsIn(zone: String?) async {
        let rig = Rig()
        rig.api.contexts.usual = { _ in Fixtures.context(zone: zone) }
        rig.planner.setPlace(Fixtures.lisbon)
        await settle()
        #expect(rig.planner.localNow.localTimeString == "\(Fixtures.date)T12:40")
        #expect(!rig.planner.zoneDiffers)
    }

    @Test(arguments: [(Fixtures.lisbonZone, true), ("America/Toronto", false)])
    func aDayMadeOnTheWrongClockIsOutOfDateOnceTheZoneIsKnown(zone: String, changed: Bool) async {
        let rig = Rig(), planner = rig.planner
        let answer = Later<ContextResponse>()
        rig.api.contexts.usual = { _ in try await answer.value() }
        planner.setPlace(Fixtures.soho)
        planner.say("museums")
        await rig.timers.advance(PlannerModel.zoneWait)
        rig.pick(Fixtures.art, Fixtures.design)
        planner.openDay()
        await rig.timers.advance(PlannerModel.zoneWait)
        #expect(planner.day != nil)
        answer.resolve(Fixtures.context(zone: zone))
        await settle()
        #expect(planner.dayChanged == changed)
        #expect(rig.api.plans.count == 1)
    }

    @Test func asksForTheWeatherAndTheClockOfAPlaceOnce() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.search("lunch")
        await settle()
        planner.back()
        planner.goTo(.say)
        await settle()
        #expect(rig.api.contexts.count == 1)
        // Not even by going back and forth between two places.
        planner.setPlace(Fixtures.lisbon)
        await settle()
        planner.setPlace(Fixtures.soho)
        await settle()
        #expect(planner.zone == Fixtures.newYorkZone)
        #expect(rig.api.contexts.count == 2)
        #expect(planner.weatherLine == "46°F and clear. Dark from 4:32\(nb)PM.")
        // It is about today.
        planner.setWhen(.local("2026-12-24T10:00"))
        #expect(planner.weatherLine == nil)
    }
}
