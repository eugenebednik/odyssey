import Foundation
import Testing
@testable import OdysseyKit

@Suite("The planner: the way back")
@MainActor
struct PlannerBackTests {
    private let art = Fixtures.art, design = Fixtures.design, market = Fixtures.market

    @Test func backShowsTheListBefore() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.setReach(Reach(mode: .drive, minutes: 20))
        await settle()
        planner.setPlace(Fixtures.midtown)
        await settle()
        planner.search("lunch")
        await settle()
        planner.setWhen(.local("2026-12-24T10:00"))
        let calls = rig.api.searches.count
        let state = { [planner.wordsOnScreen, planner.placeName, planner.howFarText] }
        #expect(state() == ["lunch", "Midtown", "20 min drive"])
        planner.back()
        #expect(state() == ["museums", "Midtown", "20 min drive"])
        planner.back()
        #expect(state() == ["museums", "SoHo", "20 min drive"])
        planner.back()
        #expect(state() == ["museums", "SoHo", "30 min walk"])
        // The time has nothing to do with the list.
        #expect(planner.when == .local("2026-12-24T10:00"))
        await settle()
        #expect(rig.api.searches.count == calls)
        #expect(planner.back())
        #expect(planner.screen == .say)
        #expect(!planner.back())
    }

    @Test func fromASheetOverAnOpenStopToTheQuestionNoScreenComesTwice() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.search("lunch")
        await settle()
        rig.pick(art, market)
        planner.openDay()
        await settle()
        planner.openStop(art.id)
        planner.openSheet(.share)
        var seen: [String] = []
        repeat {
            let words = planner.screen == .pick ? planner.wordsOnScreen : ""
            seen.append("\(planner.screen)\(words)\(planner.editStopID == nil ? "" : "+")\(planner.sheet.map { ":\($0)" } ?? "")")
        } while planner.back()
        // The sheet took the place of the open stop: one step closes both.
        #expect(seen == ["day:share", "day", "picklunch", "pickmuseums", "say"])
        #expect(planner.picks.count == 2)
    }

    @Test func entriesHoldNoWordsAndNoPlace() async throws {
        let rig = await Rig.withDay(permission: .granted), planner = rig.planner
        planner.openStop(art.id)
        planner.goTo(.pick)
        planner.openRow(Fixtures.maritime.id)
        planner.openSheet(.where)
        planner.typePlace("Lisbon")
        await settle()
        planner.startNewDay()
        await settle()
        planner.openSheet(.menu)
        #expect(rig.trail.entries.count >= 4)
        for entry in rig.trail.entries {
            let fields = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(entry)) as? [String: Any])
            #expect(Set(fields.keys).isSubset(of: ["run", "screen", "n", "open", "edit", "sheet"]))
            #expect(entry.n < 100)
            #expect(entry.run < 1_000_000)
        }
    }

    @Test func entriesOfAnEarlierLoadAreSkipped() async {
        // An app brought back by the system may still have the steps of the run before.
        let trail = MemoryTrail()
        for n in 1...2 { trail.push(Entry(run: 1, screen: .pick, n: n, open: false, edit: false, sheet: nil)) }
        let api = FakeAPI()
        let planner = PlannerModel(
            api: api, location: FakeLocation(), trail: trail, timers: FakeTimers(), preferences: MemoryPreferences(), dayStore: MemoryDayStore(),
            locale: Locale(identifier: "en_US"), deviceTimeZone: Fixtures.newYork, run: 2
        )
        planner.start()
        #expect(planner.screen == .say)
        planner.setPlace(Fixtures.soho)
        planner.say("parks")
        await settle()
        #expect(planner.screen == .pick)
        #expect(planner.back())
        #expect(planner.screen == .say)
        // The old "pick 1" was another list than this one.
        #expect(!planner.canGoBack)
        #expect(!planner.back())
        #expect(planner.screen == .say)
    }

    @Test func anOpenRowLeavesOneEntry() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.openRow(art.id)
        planner.openRow(design.id)
        #expect(rig.steps == ["say", "pick1", "pick1+"])
        planner.search("lunch")
        await settle()
        #expect(planner.openVenueID == nil)
        #expect(rig.steps == ["say", "pick1", "pick2"])
        planner.back()
        #expect(planner.wordsOnScreen == "museums")
        #expect(planner.openVenueID == nil)
        planner.openRow(art.id)
        planner.back()
        #expect(planner.openVenueID == nil)
        #expect(planner.screen == .pick)
    }

    @Test func tappedAgainARowAndAStopClose() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.openStop(art.id)
        planner.back()
        #expect(planner.editStopID == nil)
        planner.openStop(art.id)
        #expect(planner.editStopID == art.id)
        planner.openStop(art.id)
        #expect(planner.editStopID == nil)

        planner.goTo(.pick)
        planner.openRow(art.id)
        planner.openRow(art.id)
        #expect(planner.openVenueID == nil)
        planner.openRow(art.id)
        // The step that is on screen already: closes what lies over it.
        planner.goTo(.pick)
        #expect(planner.openVenueID == nil)
        #expect(rig.steps == ["say", "pick1", "day", "pick1"])
    }

    @Test func theStepBarGoesToTheLastListThereIsWithItsOwnPlaceAndDistance() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.goTo(.say)
        planner.setReach(Reach(mode: .drive, minutes: 20))
        planner.setPlace(Fixtures.midtown)
        await settle()
        #expect(planner.canOpen(.pick))
        planner.goTo(.pick)
        #expect(planner.placeName == "SoHo")
        #expect(planner.howFarText == "30 min walk")
        #expect(rig.api.searches.count == 1)

        // Without one there is nothing to go to.
        let fresh = Rig()
        fresh.planner.goTo(.pick)
        #expect(fresh.planner.screen == .say)
    }

    @Test func backWhileSomethingIsUnderWayIsStop() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.api.searches.wait()
        planner.search("lunch")
        await settle()
        planner.back()
        #expect(!planner.searching)
        #expect(planner.wordsOnScreen == "museums")
        rig.pick(art, design)
        rig.api.plans.wait()
        planner.openDay()
        await settle()
        planner.back()
        #expect(planner.screen == .pick)
        #expect(planner.dayWork == .none)
        #expect(planner.picks.count == 2)
    }

    @Test func theQuestionWhereIsNeverGoneBackToOnceAPlaceIsKnown() async {
        let rig = Rig()
        rig.planner.say("museums")
        rig.planner.setPlace(Fixtures.soho)
        await settle()
        #expect(rig.steps == ["say", "pick1"])
    }

    @Test func aSheetClosesEachWayToTheScreenUnderIt() async {
        let rig = await Rig.withList(), planner = rig.planner
        let ways: [() -> Void] = [
            { planner.back() }, { planner.escape() }, { planner.closeSheet() }, { planner.setWhen(.local("2026-12-24T10:00")) },
        ]
        for close in ways {
            planner.openSheet(.when)
            #expect(planner.sheet == .when)
            close()
            await settle()
            #expect(planner.sheet == nil)
            #expect(planner.screen == .pick)
            #expect(rig.steps == ["say", "pick1"])
        }
        #expect(!planner.escape())
    }

    @Test func aRowOpenedAtOnceAfterClosingAnotherStaysOpen() async {
        let planner = await Rig.withList().planner
        planner.openRow(art.id)
        planner.escape()
        planner.openRow(design.id)
        await settle()
        #expect(planner.openVenueID == design.id)
    }

    @Test func keepsTheLastFiveListsAndAnOlderStepIsPassedOver() async {
        let rig = await Rig.withList(), planner = rig.planner
        for words in ["lunch", "parks", "bikes", "books", "music"] {
            planner.search(words)
            await settle()
        }
        #expect(planner.searches.map(\.words) == ["lunch", "parks", "bikes", "books", "music"])
        for _ in 0..<4 { planner.back() }
        #expect(planner.wordsOnScreen == "lunch")
        planner.back()
        #expect(planner.screen == .say)
    }
}

@Suite("lateAnswersAreDropped")
@MainActor
struct LateAnswersTests {
    private let art = Fixtures.art, market = Fixtures.market

    @Test func lateAnswersAreDroppedForASearch() async {
        let rig = await Rig.withList(), planner = rig.planner
        let slow = rig.api.searches.wait()
        planner.search("parks")
        await settle()
        planner.search("lunch")
        await settle()
        slow.resolve(Fixtures.response([Fixtures.park]))
        await settle()
        #expect(planner.shown?.words == "lunch")
        #expect(planner.shown?.venues == Fixtures.lunch)
        #expect(planner.announcement == "2 places found. Pick the places you like.")
    }

    @Test func whatWasStoppedBeforeItWasSentIsNeverSent() async {
        let rig = Rig(), planner = rig.planner
        rig.api.contexts.hang()
        planner.setPlace(Fixtures.lisbon)
        planner.say("museums")
        planner.stop()
        await rig.timers.advance(PlannerModel.zoneWait)
        #expect(rig.api.searches.count == 0)

        planner.say("museums")
        await rig.timers.advance(PlannerModel.zoneWait)
        rig.pick(art, Fixtures.design)
        planner.openDay()
        planner.stop()
        await rig.timers.advance(PlannerModel.zoneWait)
        #expect(rig.api.plans.count == 0)
    }

    @Test func aWiderSearchLeftForAnotherStepTakesItsDistanceWithIt() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.api.searches.wait()
        planner.setReach(Reach(mode: .drive, minutes: 20))
        #expect(planner.howFarText == "20 min drive")
        planner.goTo(.say)
        #expect(planner.howFarText == "30 min walk")
    }

    @Test func lateAnswersAreDroppedForAPlan() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let slow = rig.api.plans.wait()
        planner.setDayMode(.drive)
        await settle()
        let late = rig.lastPlan
        planner.stop()
        let day = planner.day
        slow.resolve(Fixtures.answer(late))
        await settle()
        #expect(planner.day == day)
        #expect(planner.dayWork == .none)
    }

    @Test func nobodyIsToldOfLateFailures() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let plan = rig.api.plans.wait()
        planner.setDayMode(.drive)
        await settle()
        planner.stop()
        let edit = rig.api.plans.wait()
        planner.goFirst(market.id)
        await rig.timers.advance(PlannerModel.editWait)
        planner.undo()
        planner.goTo(.pick)
        let search = rig.api.searches.wait()
        planner.search("lunch")
        await settle()
        planner.stop()
        planner.announcement = ""
        plan.reject(APIError.broken)
        edit.reject(APIError.broken)
        search.reject(APIError.broken)
        await settle()
        #expect(planner.dayError == nil)
        #expect(planner.problem == nil)
        #expect(planner.message == nil)
        #expect(planner.announcement == "")
    }

    @Test func lateAnswersAreDroppedForAChangeByHand() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let day = planner.day
        let slow = rig.api.plans.wait()
        planner.goFirst(market.id)
        await rig.timers.advance(PlannerModel.editWait)
        planner.undo()
        slow.resolve(Fixtures.answer(rig.lastPlan))
        await settle()
        #expect(planner.day == day)
        #expect(planner.message == nil)
    }

    @Test func lateAnswersAreDroppedForANameAndForTheWeather() async {
        let rig = Rig(), planner = rig.planner
        let name = rig.api.names.wait()
        let weather = rig.api.contexts.wait()
        planner.useDevice()
        await settle()
        planner.setPlace(Fixtures.lisbon)
        await settle()
        name.resolve(Fixtures.soho)
        weather.resolve(Fixtures.context())
        await settle()
        #expect(planner.placeName == "Alfama")
        #expect(planner.zone == Fixtures.lisbonZone)
    }
}

@Suite("The planner: the person's own pin")
@MainActor
struct PlannerPinTests {
    private let here = FakeLocation.here

    private func nearMe() async -> Rig {
        let rig = Rig(permission: .granted)
        rig.planner.say("museums")
        await settle()
        return rig
    }

    @Test func followsThemWithoutSearchingAgainAndIgnoresJitter() async {
        let rig = await nearMe(), planner = rig.planner
        rig.location.move(to: here.offset(east: 10))
        #expect(planner.here == here)
        let there = here.offset(east: 200)
        rig.location.move(to: there)
        #expect(planner.here == there)
        // The place is where the search was made, and the day starts there.
        #expect(planner.place?.coordinate == here)
        await settle()
        #expect(rig.api.searches.count == 1)
    }

    @Test func theNextSearchStartsFromWhereTheyAreByThen() async {
        let rig = await nearMe(), planner = rig.planner
        let there = here.offset(east: 900)
        rig.location.move(to: there)
        planner.search("lunch")
        await settle()
        #expect(rig.api.searches.last?.query == "lunch")
        #expect(rig.api.searches.last?.location.lat == there.lat)
        #expect(rig.api.searches.last?.location.lng == there.lng)
        // Back shows the first list, with the place it was made for.
        planner.back()
        #expect(planner.place?.coordinate == here)
    }

    @Test func isNotAskedForWhereTheLocationIsBlockedAndGivesUpWhenItIs() async {
        let blocked = Rig(permission: .denied)
        blocked.planner.follow()
        #expect(!blocked.location.isWatched)
        let rig = Rig(permission: .granted)
        rig.planner.follow()
        rig.location.fail(.unavailable)
        #expect(rig.location.isWatched)
        rig.location.fail(.denied)
        #expect(!rig.location.isWatched)
    }

    @Test func aTypedPlaceIsNobodysPosition() async {
        let rig = Rig(permission: .granted)
        rig.planner.useDevice()
        await settle()
        #expect(rig.location.isWatched)
        rig.planner.setPlace(Fixtures.lisbon)
        #expect(!rig.location.isWatched)
    }
}

@Suite("The planner: settings")
@MainActor
struct PlannerSettingsTests {
    @Test func startWithWhatTheRegionUsesAndKeepWhatThePersonChose() {
        #expect(Rig(locale: "en_US").planner.units == .imperial)
        let lisbon = Rig(locale: "pt_PT").planner
        #expect(lisbon.units == .metric)
        #expect(lisbon.timeFormat == .h24)
        #expect(lisbon.temperatureUnit == .celsius)
        #expect(lisbon.howFarText == "30 min walk")

        let saved = Rig(preferences: Preferences(units: .metric, timeFormat: .h24, temperatureUnit: .fahrenheit, reach: Reach(mode: .drive, minutes: 40)))
        #expect(saved.planner.howFarText == "40 min drive")
        saved.planner.setTimeFormat(.h12)
        #expect(saved.preferences.stored == Preferences(units: .metric, timeFormat: .h12, temperatureUnit: .fahrenheit, reach: Reach(mode: .drive, minutes: 40)))
    }

    @Test func unitsClockAndTemperatureOnlyChangeHowThingsRead() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let day = planner.day
        planner.setUnits(.metric)
        planner.setTimeFormat(.h24)
        planner.setTemperatureUnit(.celsius)
        await settle()
        #expect(planner.dayTexts?.summary == "3 stops, 40 min walking. 8°C, dark from 16:32.")
        #expect(planner.stopRows[0].time == "12:50 – 13:50")
        #expect(planner.stopRows[0].leg?.text == "10 min walk, 800 m")
        #expect(planner.day == day)
        #expect(rig.api.plans.count == 1)
        #expect(rig.api.searches.count == 1)
    }

    @Test func messagesGoByThemselvesExceptThoseWithSomethingToDo() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.search("museums")
        #expect(planner.message != nil)
        await rig.timers.advance(.seconds(6))
        #expect(planner.message == nil)
        rig.pick(Fixtures.art, Fixtures.design)
        planner.clearDay()
        await rig.timers.advance(.seconds(60))
        #expect(planner.message?.undo != nil)
    }
}
