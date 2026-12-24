import Foundation
import Testing
@testable import OdysseyKit

@Suite("The planner: another place")
@MainActor
struct PlannerAnotherPlaceTests {
    /// Straight north of the nearest pick.
    private func north(_ meters: Double) -> LocationResult {
        let at = Fixtures.art.location.offset(north: meters)
        return LocationResult(label: "North", lat: at.lat, lng: at.lng)
    }

    @Test func aFarPlaceAsksFirst() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.goTo(.pick)
        planner.openSheet(.where)
        let before = (picks: planner.picks, day: planner.day, place: planner.place, searches: planner.searches)
        planner.setPlace(Fixtures.lisbon)
        await settle()
        #expect(planner.sheet == .newDay)
        #expect(planner.pendingPlace == Fixtures.lisbon)
        #expect(planner.place == before.place)

        // No: nothing has changed.
        planner.keepDay()
        #expect(planner.sheet == nil)
        #expect(planner.pendingPlace == nil)
        #expect(planner.picks == before.picks)
        #expect(planner.day == before.day)
        #expect(planner.place == before.place)
        #expect(planner.searches == before.searches)
        #expect(rig.api.searches.count == 1)

        // Yes: a new day there, for the same words.
        planner.setPlace(Fixtures.lisbon)
        planner.startNewDay()
        await settle()
        #expect(planner.picks.isEmpty)
        #expect(planner.day == nil)
        #expect(planner.place == Fixtures.lisbon)
        #expect(planner.sheet == nil)
        #expect(planner.searches.map(\.words) == ["museums"])
        #expect(planner.searches.map(\.place) == [Fixtures.lisbon])
    }

    @Test(arguments: [(99_990.0, false), (101_000.0, true)])
    func oneHundredKilometresIsNearAndMoreIsFar(meters: Double, asks: Bool) async {
        let rig = await Rig.withList()
        rig.pick(Fixtures.art)
        rig.planner.setPlace(north(meters))
        #expect((rig.planner.pendingPlace != nil) == asks)
        #expect(rig.pickNames == [Fixtures.art.name])
    }

    @Test func whoeverHasTravelledOnAndKeepsTheirDayStaysWithItsArea() async {
        let rig = Rig(permission: .granted), planner = rig.planner
        planner.say("museums")
        await settle()
        rig.pick(Fixtures.art)
        rig.location.move(to: Fixtures.lisbon.coordinate)
        planner.search("lunch")
        #expect(planner.pendingPlace?.coordinate == Fixtures.lisbon.coordinate)
        planner.keepDay()
        #expect(planner.placeSource == .typed)
        #expect(!rig.location.isWatched)
        // Asked once: from here on the search is about that area.
        planner.search("lunch")
        await settle()
        #expect(planner.pendingPlace == nil)
        #expect(planner.shown?.words == "lunch")
    }

    @Test func withoutPicksThereIsNoQuestion() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.setPlace(Fixtures.lisbon)
        // The list of the other city is no stand-in while this one is looked for.
        #expect(planner.shown == nil)
        await settle()
        #expect(planner.pendingPlace == nil)
        #expect(rig.api.searches.last?.query == "museums")
        #expect(rig.api.searches.last?.location.label == Fixtures.lisbon.label)
    }

    @Test func aPlaceNearbyKeepsThePicksAndSearchesTheSameWordsThere() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.goTo(.pick)
        planner.openSheet(.where)
        planner.setPlace(north(2_000))
        await settle()
        #expect(planner.picks.count == 3)
        #expect(rig.api.searches.last?.query == "museums")
        #expect(planner.bar.kind == .update)
        #expect(planner.bar.text == "Update my day · 3 places")
    }
}

@Suite("The planner: picking")
@MainActor
struct PlannerPickTests {
    @Test func picksFromTwoSearchesArePlannedTogether() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(Fixtures.art)
        planner.search("lunch")
        await settle()
        rig.pick(Fixtures.market)
        #expect(planner.earlierRows.map(\.venue) == [Fixtures.art])
        planner.openDay()
        await settle()
        let noon = WallClock(string: "\(Fixtures.date)T12:40")!
        #expect(rig.lastPlan == PlanRequest(
            origin: PlanOrigin(lat: Fixtures.soho.lat, lng: Fixtures.soho.lng, label: "SoHo · New York"), localTime: "\(Fixtures.date)T12:40",
            mode: .walk, timeFormat: .h12,
            stops: [PlanRequestStop(venue: Fixtures.art, at: noon), PlanRequestStop(venue: Fixtures.market, at: noon)]
        ))
        #expect(rig.lastPlan.stops.map(\.hours) == [
            PlanStopHours(status: .open, alwaysOpen: false, today: Fixtures.windows([("10:00", "18:00")])),
            PlanStopHours(status: .open, alwaysOpen: false, today: Fixtures.windows([("08:00", "20:00")])),
        ])
    }

    @Test func aDayForAnotherDateIsAskedForWithTheHoursOfThatDate() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(Fixtures.venue("eve", hours: Fixtures.hours(onDates: ["2026-12-24": [("10:00", "14:00")]])), Fixtures.park)
        planner.setWhen(.local("2026-12-24T09:00"))
        planner.openDay()
        await settle()
        #expect(rig.lastPlan.stops.map(\.hours) == [
            PlanStopHours(status: .closed, alwaysOpen: false, today: Fixtures.windows([("10:00", "14:00")])),
            PlanStopHours(status: .unknown, alwaysOpen: false, today: []),
        ])
    }

    @Test func aNinthPickIsRefusedWithWords() async {
        let rig = await Rig.withList(), planner = rig.planner
        let many = (0...PlannerModel.maxStops).map { Fixtures.venue("v\($0)", "Place \($0)") }
        rig.pick(Array(many.prefix(PlannerModel.maxStops)))
        #expect(planner.message == nil)
        rig.pick(many[PlannerModel.maxStops])
        #expect(planner.picks.count == PlannerModel.maxStops)
        #expect(planner.message?.text == "A day holds 8 places. Take one out first.")
        // They are not in the list on screen, so there is a way to them.
        #expect(planner.message?.action?.label == "Show my places")
        planner.message?.action?.run()
        #expect(planner.earlierOpen)
        #expect(planner.message == nil)
        // Taking one out needs no question.
        rig.pick(many[0])
        #expect(planner.picks.count == PlannerModel.maxStops - 1)
    }

    @Test func anEarlierPlaceCanBePutBack() async {
        let art = Fixtures.art, design = Fixtures.design
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        // In the list on screen "Add" is still there, so there is nothing to say.
        rig.pick(design)
        #expect(planner.message == nil)
        rig.pick(design)
        planner.say("lunch")
        await settle()
        rig.pick(art)
        #expect(rig.pickNames == [design.name])
        #expect(planner.message?.text == "City Museum of Art taken out.")
        #expect(planner.message?.seconds == nil)
        planner.undo()
        // At its old place, too.
        #expect(rig.pickNames == [art.name, design.name])
        #expect(planner.message == nil)
    }

    @Test func aPlaceThatIsShutThenCannotBeAdded() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(Fixtures.venue("shut", hours: Fixtures.hours([])))
        #expect(planner.picks.isEmpty)
        // Too few for a day: there is nothing to open yet.
        rig.pick(Fixtures.art)
        planner.openDay()
        #expect(planner.screen == .pick)
    }

    @Test func theBarSaysWhatIsMissingThenWhatComesNext() async {
        let rig = await Rig.withList(), planner = rig.planner
        #expect(planner.bar == Bar(kind: .none, text: "Add 2 or more places to plan your day.", glows: false))
        #expect(planner.canOpen(.pick))
        #expect(!planner.canOpen(.day))
        rig.pick(Fixtures.art)
        #expect(planner.bar.text == "1 place added. Add 1 more to plan your day.")
        #expect(planner.announcement == "City Museum of Art added. 1 place in your day.")
        rig.pick(Fixtures.design)
        #expect(planner.bar == Bar(kind: .plan, text: "Plan my day · 2 places", glows: true))
        // "Add" of an open row glows instead.
        planner.openRow(Fixtures.maritime.id)
        #expect(!planner.bar.glows)
        planner.openRow(Fixtures.art.id)
        #expect(planner.bar.glows)
    }

    @Test func changedPicksMakeUpdate() async {
        let rig = await Rig.withDay([Fixtures.art, Fixtures.design]), planner = rig.planner
        planner.goTo(.pick)
        #expect(planner.bar.kind == .back)
        rig.pick(Fixtures.maritime)
        #expect(planner.bar == Bar(kind: .update, text: "Update my day · 3 places", glows: true))
        // Out again: it is the day for these places again, whatever the order they were tapped in.
        rig.pick(Fixtures.maritime)
        #expect(planner.bar == Bar(kind: .back, text: "Back to my day", glows: true))
        rig.pick(Fixtures.art)
        #expect(planner.bar.text == "Update my day · 1 place")
        rig.pick(Fixtures.art)
        #expect(planner.bar.kind == .back)
    }

    /// The day in SoHo is no day to update with a place in Lisbon.
    @Test(arguments: [Screen.say, .pick])
    func theLastPlaceTakesTheOldDayWithIt(from screen: Screen) async {
        let rig = await Rig.withDay([Fixtures.art, Fixtures.design]), planner = rig.planner
        planner.setOff()
        let before = (day: planner.day, picks: planner.picks)
        planner.goTo(screen)
        rig.pick(Fixtures.art, Fixtures.design)
        #expect(planner.day == nil)
        #expect(planner.message?.text == "Museum of Design taken out. Your day is empty.")
        #expect(planner.message?.seconds == nil)
        planner.undo()
        #expect(planner.day == before.day)
        #expect(rig.pickNames == [Fixtures.design.name])
        #expect(planner.screen == screen)
        rig.pick(Fixtures.art)
        #expect(planner.day == before.day)

        rig.pick(Fixtures.art, Fixtures.design)
        planner.setPlace(Fixtures.lisbon)
        await settle()
        #expect(planner.sheet == nil)
        planner.say("museums")
        await settle()
        rig.pick(Fixtures.market)
        #expect(planner.bar.text == "1 place added. Add 1 more to plan your day.")
        rig.pick(Fixtures.design)
        #expect(planner.bar.text == "Plan my day · 2 places")
        planner.openDay()
        await settle()
        #expect(planner.day?.started == false)
    }
}
