import Foundation
import Testing
@testable import OdysseyKit

// What six reviewers found in the finished build: section 15 of the plan. The names are those of the
// website's tests.

private let art = Fixtures.art, design = Fixtures.design, market = Fixtures.market, maritime = Fixtures.maritime

@Suite("The planner: something open over what is under way")
@MainActor
struct PlannerSheetOverTests {
    private static let closers: [(String, @MainActor (PlannerModel) -> Void)] = [
        ("cross", { $0.closeSheet() }), ("Escape", { $0.escape() }), ("Back", { $0.back() }),
    ]
    private static let sheets: [Sheet] = [.where, .when, .reach, .menu]

    @Test func aSheetOverASearchChangesNothing() async {
        for (name, close) in Self.closers {
            for sheet in Self.sheets {
                let rig = await Rig.withList(), planner = rig.planner, what: Comment = "\(sheet) closed by \(name)"
                let answer = rig.api.searches.wait()
                planner.say("lunch")
                await settle()
                planner.openSheet(sheet)
                close(planner)
                await settle()
                #expect(planner.sheet == nil, what)
                #expect(planner.screen == .pick, what)
                #expect(planner.searching, what)
                #expect(planner.wordsOnScreen == "lunch", what)
                #expect(rig.steps == ["say", "pick1", "pick2"], what)
                answer.resolve(Fixtures.response(Fixtures.lunch))
                await settle()
                #expect(planner.rows.map(\.venue.name) == [market.name, Fixtures.kitchen.name], what)
                planner.back()
                #expect(planner.wordsOnScreen == "museums", what)
            }
        }
    }

    @Test func stopAndBackDoWhatTheyAlwaysDoAfterwards() async {
        let ends: [@MainActor (PlannerModel) -> Void] = [{ $0.stop() }, { $0.back() }]
        for (name, close) in Self.closers {
            for sheet in Self.sheets {
                for end in ends {
                    let rig = await Rig.withList(), planner = rig.planner
                    rig.api.searches.wait()
                    planner.say("lunch")
                    await settle()
                    planner.openSheet(sheet)
                    close(planner)
                    await settle()
                    end(planner)
                    await settle()
                    #expect(planner.screen == .pick && !planner.searching && planner.wordsOnScreen == "museums", "\(sheet) closed by \(name)")
                    #expect(rig.steps == ["say", "pick1"])
                }
            }
        }
    }

    @Test func aSheetOverAPlanChangesNothing() async {
        for (name, close) in Self.closers {
            for sheet in Self.sheets {
                let rig = await Rig.withList(), planner = rig.planner, what: Comment = "\(sheet) closed by \(name)"
                let answer = rig.api.plans.wait()
                rig.pick(art, design)
                planner.openDay()
                await settle()
                planner.openSheet(sheet)
                close(planner)
                await settle()
                #expect(planner.sheet == nil, what)
                #expect(planner.screen == .day, what)
                #expect(planner.dayWork == .making, what)
                answer.resolve(Fixtures.answer(rig.lastPlan))
                await settle()
                #expect(planner.day != nil, what)
                #expect(rig.steps == ["say", "pick1", "day"], what)
            }
        }
    }

    @Test func anOpenStopThatIsClosedDoesNotStopTheNewTimes() async {
        let closers: [@MainActor (PlannerModel) -> Void] = [{ $0.escape() }, { $0.back() }]
        for close in closers {
            let rig = await Rig.withDay(), planner = rig.planner
            rig.api.plans.wait()
            planner.openStop(art.id)
            planner.startFromNow()
            await settle()
            close(planner)
            #expect(planner.editStopID == nil)
            #expect(planner.screen == .day)
            #expect(planner.dayWork == .making)
        }
    }

    @Test func aFirstPlanThatFailsUnderASheetGoesBackToTheListAndSoDoesStop() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        let answer = rig.api.plans.wait()
        planner.openDay()
        await settle()
        planner.openSheet(.menu)
        answer.reject(APIError.broken)
        await settle()
        #expect(planner.screen == .pick)
        #expect(planner.sheet == nil)
        #expect(planner.problem?.title == "I couldn't plan your day.")
        rig.api.plans.wait()
        planner.openDay()
        await settle()
        planner.openSheet(.menu)
        planner.stop()
        await settle()
        #expect(planner.screen == .pick)
        #expect(planner.dayWork == .none)
        #expect(rig.steps == ["say", "pick1"])
    }

    @Test func whileThePlaceIsBeingFoundTooAndTypeAPlaceInsteadWithoutAPlaceGoesOnFinding() async {
        let rig = Rig(permission: .granted), planner = rig.planner
        rig.location.fixes.hang()
        planner.say("museums")
        await settle()
        planner.openSheet(.where)
        planner.closeSheet()
        await settle()
        #expect(planner.screen == .pick && planner.searching && planner.locating == .finding)
        planner.openSheet(.where)
        planner.stopFinding()
        planner.back()
        await settle()
        #expect(planner.screen == .pick && planner.searching && planner.locating == .finding)
        #expect(rig.location.fixes.count == 2)
        planner.stop()
        await settle()
        #expect(planner.screen == .say)
        #expect(!planner.searching)
    }

    @Test func whateverIsPressedInWhateverOrderThereIsAWayOn() async {
        // A small random walk, the same in every run.
        var seed = 20_261_223
        func random(_ below: Int) -> Int {
            seed = (seed * 1_103_515_245 + 12345) % 2_147_483_648
            return Int(Double(seed) / 2_147_483_648 * Double(below))
        }
        for walk in 0..<40 {
            let rig = await Rig.withList(permission: walk % 3 == 0 ? .granted : .prompt), planner = rig.planner
            rig.api.searches.usual = { [api = rig.api] request in
                for _ in 0..<random(80) { await Task.yield() }
                if random(6) == 0 { throw APIError.offline }
                return Fixtures.response(api.lists[request.query] ?? Fixtures.museums)
            }
            rig.api.plans.usual = { request in
                for _ in 0..<random(80) { await Task.yield() }
                if random(6) == 0 { throw APIError.broken }
                return Fixtures.answer(request)
            }
            let free = { planner.sheet == nil }
            let presses: [(String, @MainActor () -> Void)] = [
                ("say", { if free() { planner.say(["lunch", "museums", "nothing", "parks"][random(4)]) } }),
                ("add", { if free(), !planner.searching, !planner.rows.isEmpty { planner.togglePick(planner.rows[random(planner.rows.count)].venue) } }),
                ("day", { if free() { planner.openDay() } }),
                ("sheet", { planner.openSheet([Sheet.where, .when, .reach, .menu, .share][random(5)]) }),
                ("cross", { planner.closeSheet() }), ("escape", { planner.escape() }), ("back", { planner.back() }),
                ("stop", { if free() { planner.stop() } }),
                ("pick", { if free(), planner.canOpen(.pick) { planner.goTo(.pick) } }),
                ("step 1", { if free() { planner.goTo(.say) } }), ("retry", { planner.retry() }),
                ("stay", { if let first = planner.stopRows.first { planner.changeStay(first.id, by: 15) } }),
                ("undo", { planner.undo() }), ("wait", {}),
            ]
            var did: [String] = []
            for _ in 0..<25 {
                let (name, press) = presses[random(presses.count)]
                did.append(name)
                press()
                await rig.timers.advance(.milliseconds(random(3) * 200))
            }
            if planner.sheet != nil { planner.closeSheet() }
            await rig.timers.advance(.seconds(5))
            await settle()
            await settle()
            let what: Comment = "\(did.joined(separator: ", ")) -> \(planner.screen)"
            // Nothing goes on for ever, and no step stands there empty.
            #expect(!planner.searching, what)
            #expect(planner.dayWork == .none, what)
            if planner.screen == .day { #expect(planner.day != nil, what) }
            if planner.screen == .pick { #expect(planner.current != nil, what) }
            #expect(rig.trail.entries.last?.screen == planner.screen, what)
            #expect(rig.trail.entries.last?.sheet == nil, what)
        }
    }
}

@Suite("The planner: when it is closed")
@MainActor
struct PlannerClosedTests {
    /// 8 PM in New York. All of the list is closed from 6 PM; on the 24th one opens again, on the 26th two.
    private let evening = Fixtures.moment("2026-12-24T01:00:00Z")
    private let gallery = Fixtures.venue("gallery", "Gallery", hours: Fixtures.hours(onDates: ["2026-12-24": []]))
    private let library = Fixtures.venue("library", "Library", hours: Fixtures.hours(onDates: ["2026-12-24": [], "2026-12-25": []]))
    private let archive = Fixtures.venue("archive", "Archive", hours: Fixtures.hours(onDates: ["2026-12-24": [], "2026-12-25": []]))
    private func bar(_ id: String) -> Venue { Fixtures.venue(id, "Bar", hours: Fixtures.hours([("18:00", "24:00")])) }
    private let never = Fixtures.venue("never", "Never", hours: Fixtures.hours([]))

    private func withShut(_ venues: [Venue], now: Date? = nil, zone: TimeZone = Fixtures.newYork) async -> Rig {
        let rig = Rig(zone: zone, now: now ?? evening)
        rig.api.lists["closed"] = venues
        rig.planner.setPlace(Fixtures.soho)
        await settle()
        rig.planner.say("closed")
        await settle()
        return rig
    }

    @Test func whenEverythingIsClosedTheBarGoesToAnotherDay() async {
        let rig = await withShut([gallery, library, archive]), planner = rig.planner
        #expect(planner.pickNote?.text == "These places are closed now.")
        #expect(planner.pickNote?.link == "Choose a day")
        // One is open on the 25th, two on the 26th: a day needs two.
        #expect(planner.bar == Bar(kind: .anotherDay, text: "See what's open Sat, Dec 26, 10\(nb)AM", glows: true))
        planner.seeAnotherDay()
        #expect(planner.chosen.localTimeString == "2026-12-26T10:00")
        #expect(planner.rows.allSatisfy { $0.canAdd })
        #expect(planner.pickNote?.text == "Hours are for Sat, Dec 26, 10\(nb)AM.")
        #expect(planner.pickNote?.link == nil)
        #expect(planner.announcement == "Hours are now for Sat, Dec 26, 10\(nb)AM.")
        #expect(planner.bar.kind == .none)
        #expect(rig.api.searches.count == 1)
    }

    @Test func fromAChosenEveningItLooksAtTheDaysAfterThatAndOnePlaceIsBetterThanNone() async {
        let planner = await withShut([gallery, never], now: Fixtures.now).planner
        planner.setWhen(.local("2026-12-24T20:00"))
        #expect(planner.pickNote?.text == "Hours are for tomorrow, 8\(nb)PM. These places are closed then.")
        #expect(planner.pickNote?.link == "Choose a day")
        #expect(planner.openAgain?.localTimeString == "2026-12-25T10:00")
    }

    @Test func aPlaceThatNeverOpensLeadsToOtherWords() async {
        let planner = await withShut([never]).planner
        #expect(planner.bar == Bar(kind: .none, text: "Choose another day, or try other words.", glows: false))
    }

    @Test func withADayToGoBackToThatIsWhatTheBarDoes() async {
        let rig = await Rig.withDay()
        rig.api.lists["closed"] = [never]
        rig.planner.say("closed")
        await settle()
        #expect(rig.planner.bar.kind == .back)
    }

    @Test func whenMostIsClosedAnotherDayIsOffered() async {
        let planner = await withShut([gallery, library, bar("b1"), bar("b2")]).planner
        #expect(planner.pickNote?.text == "Most of these are closed now. Planning ahead?")
        #expect(planner.pickNote?.link == "Choose a day")
        // Here as well as far away, where the clock is another.
        let far = await withShut([gallery, library, bar("b1")], zone: TimeZone(identifier: Fixtures.lisbonZone)!).planner
        #expect(far.zoneDiffers)
        #expect(far.pickNote?.text == "Most of these are closed now. Planning ahead?")
        #expect(await withShut([gallery, bar("b1"), bar("b2")]).planner.pickNote == nil)
    }

    @Test func closedPicksAreSaidBeforePlanning() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design, market)
        #expect(planner.closedPicks == nil)
        planner.setWhen(.local("2026-12-24T19:00"))
        #expect(planner.closedPicks == "City Museum of Art is closed then.")
        planner.setWhen(.local("2026-12-24T21:00"))
        #expect(planner.closedPicks == "Your 3 places are closed then.")
        let late = await Rig.withList()
        late.pick(art, maritime, market)
        late.pass(minutes: 6 * 60)
        #expect(late.planner.closedPicks == "2 of your 3 places are closed now.")
    }

    @Test func aDayOfClosedPlacesOffersAnotherTime() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        planner.setWhen(.local("2026-12-24T21:00"))
        planner.openDay()
        await settle()
        #expect(planner.stopRows.map(\.warningFix) == [.anotherTime, .anotherTime])
        #expect(planner.announcement == "Your 2 places are closed then. You can choose another time.")
        // One of them can be visited: then it is about that one.
        planner.setWhen(.local("2026-12-24T18:30"))
        await settle()
        #expect(planner.stopRows.map(\.warningFix) == [.remove, nil])
        // After midnight they are not closed "since", but not open yet: as closed as before.
        planner.setWhen(.local("2026-12-24T23:10"))
        await settle()
        #expect(planner.stopRows.map(\.warningFix) == [.anotherTime, .anotherTime])
        #expect(planner.announcement == "Your 2 places are closed then. You can choose another time.")
    }

    @Test func aShortenedVisitOffersNoFix() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        rig.api.plans.usual = { request in
            var plan = Fixtures.answer(request)
            plan.stops[1].dwellMinutes = 20
            plan.stops[1].warning = "Closes at 2:00 PM, only 20 min after you get there."
            return plan
        }
        planner.openDay()
        await settle()
        #expect(planner.stopRows[1].warning != nil)
        #expect(planner.stopRows[1].warningFix == nil)
    }
}

@Suite("The planner: a day under way")
@MainActor
struct PlannerUnderWayTests {
    @Test func aDayUnderWayGoesOnFromHere() async {
        // 12:50 to 1:50 PM, 2 to 3 PM, 3:10 to 4:10 PM.
        let rig = await Rig.withDay(), planner = rig.planner
        planner.setOff()
        rig.pass(minutes: 75) // 1:55 PM
        #expect(planner.stopRows.map(\.done) == [true, false, false])
        #expect(planner.stopRows.map(\.time) == ["12:50 – 1:50\(nb)PM, done", "2 – 3\(nb)PM", "3:10 – 4:10\(nb)PM"])
        planner.setDayMode(.drive)
        await settle()
        #expect(rig.lastPlan.stops.map(\.id) == [design.id, market.id])
        #expect(planner.message?.text == "City Museum of Art is done, so I left it out.")
        #expect(planner.message?.action?.label == "Put it back")
        #expect(rig.pickNames == [design.name, market.name])
        #expect(!planner.dayChanged)
        // It is under way still, whatever the clock says.
        #expect(planner.day?.started == true)

        // The same for a place that is added: two stops are over by then.
        rig.pass(minutes: 75)
        planner.goTo(.pick)
        rig.pick(maritime)
        planner.openDay()
        await settle()
        #expect(rig.stopNames == [market.name, maritime.name])
        #expect(planner.message?.text == "Museum of Design is done, so I left it out.")
    }

    @Test func aStopThatWasLeftOutCanBePutBack() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.setOff()
        rig.pass(minutes: 145) // 3:05 PM: two are over
        planner.setDayMode(.drive)
        await settle()
        #expect(planner.message?.text == "2 stops are done, so I left them out.")
        #expect(planner.message?.action?.label == "Put them back")
        rig.api.plans.fail(APIError.offline)
        planner.message?.action?.run()
        await settle()
        // They are asked for again, also the second time.
        planner.message?.retry?()
        await settle()
        #expect(rig.stopNames.count == 3)
        #expect(planner.day?.response.mode == .drive)
        #expect(planner.message == nil)
    }

    /// The market first, with a longer stay, and over by now: the way by car leaves it out.
    private func marketLeftOut() async -> Rig {
        let rig = await Rig.withDay()
        rig.planner.goFirst(market.id)
        rig.planner.changeStay(market.id, by: 15)
        await rig.timers.advance(PlannerModel.editWait)
        rig.planner.setOff()
        rig.pass(minutes: 90)
        rig.planner.setDayMode(.drive)
        await settle()
        #expect(rig.stopNames == [art.name, design.name])
        #expect(rig.planner.message?.text == "Market Hall is done, so I left it out.")
        return rig
    }

    @Test func aStopPutBackComesWithTheOrderAndTheStaysMadeByHand() async {
        let rig = await marketLeftOut(), planner = rig.planner
        planner.message?.action?.run()
        await settle()
        #expect(rig.lastPlan.keepOrder == true)
        #expect(rig.lastPlan.stops.map(\.id) == [market.id, art.id, design.id])
        #expect(rig.lastPlan.stops.map(\.dwellMinutes) == [75, 60, 60])
        #expect(planner.day?.own == true)
        #expect(planner.day?.dwell == [market.id: 75])
        #expect(planner.day?.started == true)
        // What was said about it, too.
        #expect(planner.stopRows.first?.stop.note == "About Market Hall.")
        #expect(planner.message == nil)
    }

    @Test func aStopThatCouldNotBePutBackIsOfferedAgain() async {
        let rig = await marketLeftOut(), planner = rig.planner
        let day = planner.day
        rig.api.plans.wait()
        planner.message?.action?.run()
        await settle()
        #expect(planner.dayWork == .making)
        planner.stop()
        await settle()
        #expect(planner.day == day)
        #expect(rig.pickNames == [art.name, design.name])
        #expect(!planner.dayChanged)
        #expect(planner.message?.text == "Nothing changed. Market Hall is done, so I left it out.")
        #expect(planner.message?.action?.label == "Put it back")

        rig.api.plans.fail(APIError.offline)
        planner.message?.action?.run()
        await settle()
        #expect(planner.day == day)
        #expect(!planner.dayChanged)
        #expect(planner.problem == nil)
        #expect(planner.message?.text == "That change didn't work. You seem to be offline. Your day is as it was.")
        planner.message?.retry?()
        await settle()
        #expect(rig.lastPlan.stops.map(\.id) == [market.id, art.id, design.id])
        #expect(rig.lastPlan.stops.first?.dwellMinutes == 75)
        #expect(!planner.dayChanged)
    }

    /// Another time chosen while it is being put back: the stop comes along, and goes again when that
    /// does not work.
    @Test func anotherTimeWhileAStopIsPutBackKeepsTheDayAsItWas() async {
        let rig = await marketLeftOut(), planner = rig.planner
        let day = planner.day
        rig.api.plans.wait()
        planner.message?.action?.run()
        await settle()
        rig.api.plans.fail(APIError.offline)
        planner.setWhen(.local("2026-12-24T10:00"))
        await settle()
        #expect(rig.lastPlan.stops.map(\.id) == [market.id, art.id, design.id])
        #expect(planner.day == day)
        #expect(rig.pickNames == [art.name, design.name])
        #expect(!planner.dayChanged)
        #expect(planner.message?.text == "That change didn't work. You seem to be offline. Your day is as it was.")
    }

    /// From another place it is another day in any case, and "Try again" still means all of the stops.
    @Test func putBackFromAnotherPlaceAndTriedAgainItIsStillThere() async {
        let rig = await marketLeftOut(), planner = rig.planner
        planner.setPlace(Fixtures.midtown)
        await settle()
        rig.api.plans.fail(APIError.offline)
        planner.message?.action?.run()
        await settle()
        #expect(planner.problem?.title == "I couldn't plan your day.")
        planner.retry()
        await settle()
        #expect(rig.lastPlan.origin.lat == Fixtures.midtown.lat)
        #expect(rig.stopNames == [market.name, art.name, design.name])
    }

    @Test func nothingIsLeftOutOfADayNobodySetOffForThatBeginsAnewOrThatIsAllOver() async {
        let idle = await Rig.withDay()
        idle.pass(minutes: 75)
        #expect(!idle.planner.stopRows.contains { $0.done })
        idle.planner.setDayMode(.drive)
        await settle()
        #expect(idle.stopNames.count == 3)

        let anew = await Rig.withDay()
        anew.planner.setOff()
        anew.pass(minutes: 75)
        anew.planner.startFromNow()
        await settle()
        #expect(anew.stopNames.count == 3)
        #expect(anew.planner.day?.started == false)

        let over = await Rig.withDay()
        over.planner.setOff()
        over.pass(minutes: 4 * 60)
        over.planner.setDayMode(.drive)
        await settle()
        #expect(over.stopNames.count == 3)
    }

    @Test func anOrderMadeByHandStaysForWhatIsLeftOfIt() async {
        let rig = await Rig.withDay()
        rig.planner.goFirst(market.id)
        await rig.timers.advance(PlannerModel.editWait)
        rig.planner.setOff()
        rig.pass(minutes: 75)
        rig.planner.setDayMode(.drive)
        await settle()
        #expect(rig.lastPlan.keepOrder == true)
        #expect(rig.lastPlan.stops.map(\.id) == [art.id, design.id])
    }

    @Test func aTimeThatHasPassedBecomesNow() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.setWhen(.local("\(Fixtures.date)T13:00"))
        rig.pick(art, design)
        rig.pass(minutes: 40) // 1:20 PM: a little late is still that time
        planner.openDay()
        await settle()
        #expect(planner.day?.asked.localTimeString == "\(Fixtures.date)T13:00")
        rig.pass(minutes: 1)
        planner.setDayMode(.drive)
        await settle()
        #expect(planner.day?.asked.localTimeString == "\(Fixtures.date)T13:21")
        #expect(planner.message?.text == "1\(nb)PM has passed, so this is for now.")
        // The same for a search.
        let list = await Rig.withList()
        list.planner.setWhen(.local("\(Fixtures.date)T13:00"))
        list.pass(minutes: 45)
        list.planner.say("lunch")
        await settle()
        #expect(list.api.searches.last?.localTime == "\(Fixtures.date)T13:25")
        #expect(list.planner.message?.text == "1\(nb)PM has passed, so this is for now.")
    }

    @Test func aPassedTimeIsNotSaidAboutTheGroup() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.setWhen(.local("\(Fixtures.date)T13:00"))
        rig.pass(minutes: 45)
        let answer = rig.api.searches.wait()
        planner.say("lunch")
        // It arrives before the search has got that far.
        planner.tell(Message(text: "Cara joined the trip."))
        await settle()
        #expect(planner.message?.text == "1\(nb)PM has passed, so this is for now.")
        #expect(planner.message?.own == true)
        answer.resolve(Fixtures.response())
        await settle()
    }

    @Test func aStoppedPlanSaysSo() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        rig.api.plans.wait()
        planner.openDay()
        await settle()
        planner.stop()
        await settle()
        #expect(planner.screen == .pick)
        #expect(planner.message?.text == "Stopped. Your 2 places are still here.")
    }

    /// The phone cuts the connection of an app that is put away. Back again, it is asked once more.
    @Test func whatIsStoppedWhileOdysseyIsAwayIsNotAskedAgain() async {
        let rig = await Rig.withList(), planner = rig.planner
        let cut = rig.api.searches.wait()
        let asked = rig.api.searches.count
        planner.say("lunch")
        await settle()
        planner.offScreen()
        cut.reject(APIError.lost)
        await settle()
        planner.stop()
        planner.backOnScreen()
        await settle()
        #expect(rig.api.searches.count == asked + 1)
        #expect(!planner.searching)
    }

    @Test func whatWasCutOffWhileOdysseyWasAwayIsAskedAgain() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        let first = rig.api.plans.wait()
        planner.openDay()
        await settle()
        planner.offScreen()
        first.reject(APIError.lost)
        await settle()
        #expect(planner.dayWork == .making)
        #expect(rig.api.plans.count == 1)
        planner.backOnScreen()
        await settle()
        #expect(rig.api.plans.count == 2)
        #expect(planner.day != nil)

        // The error can come after the person has: the same.
        let cut = rig.api.searches.wait()
        planner.say("lunch")
        await settle()
        planner.offScreen()
        planner.backOnScreen()
        cut.reject(APIError.lost)
        await settle()
        #expect(planner.current?.state == .ok)

        // On screen all the time, it is said.
        rig.api.searches.fail(APIError.lost)
        planner.say("museums")
        await settle()
        #expect(planner.problem?.text.hasPrefix("The connection was lost.") == true)
        #expect(rig.api.searches.count == 4)
    }
}

@Suite("The planner: when the day is")
@MainActor
struct PlannerDayDateTests {
    @Test func theDayCellSaysWhenTheDayStarts() async {
        let rig = await Rig.withDay(), planner = rig.planner
        rig.pass(minutes: 5)
        #expect(planner.whenCell == "Today, 12:40\(nb)PM")
        #expect(!planner.isPlanned)
        // On the list "Now" is now.
        planner.goTo(.pick)
        #expect(planner.whenCell == "Now, 12:45\(nb)PM")
        planner.goTo(.day)
        // Chosen, and not worked out yet.
        let answer = rig.api.plans.wait()
        planner.setWhen(.local("2026-12-26T09:00"))
        #expect(planner.whenCell == "Sat, 9\(nb)AM")
        #expect(planner.isPlanned)
        await settle()
        answer.resolve(Fixtures.answer(rig.lastPlan))
        await settle()
        // The day itself: it leaves later than asked, as the first place opens at ten.
        #expect(planner.whenCell == "Sat, Dec 26, 9:50\(nb)AM")
        rig.pass(minutes: 2 * 24 * 60)
        #expect(planner.whenCell == "Tomorrow, 9:50\(nb)AM")
        rig.pass(minutes: 2 * 24 * 60)
        #expect(planner.whenCell == "Yesterday, 9:50\(nb)AM")
    }

    @Test func yesterdaysDayOffersANewOne() async {
        let rig = await Rig.withDay(), planner = rig.planner
        rig.pass(minutes: 11 * 60) // 11:40 PM: still the same date
        #expect(!planner.dayOver)
        rig.pass(minutes: 60)
        #expect(planner.dayTexts?.late == "This day was yesterday.")
        #expect(planner.mainAction == .newDay(text: "Plan a new day"))
        planner.clearDay()
        #expect(planner.screen == .say)
        #expect(planner.message?.text == "Your day is cleared.")
        planner.undo()
        planner.startFromNow()
        await settle()
        #expect(planner.day?.response.date == "2026-12-24")
        #expect(planner.dayTexts?.late == nil)
    }

    @Test func aNightOutIsNotOverAtMidnight() async {
        // 22:40 in New York; the last stop is over at 1 AM, and they are back at 1:10.
        let rig = await Rig.withDay([
            Fixtures.venue("bar", "Bar", hours: Fixtures.hours([("18:00", "03:00")])), Fixtures.venue("club", "Club", hours: Fixtures.hours([("20:00", "05:00")])),
        ], now: Fixtures.moment("2026-12-24T03:40:00Z"))
        rig.pass(minutes: 145) // 1:05 AM
        #expect(!rig.planner.dayOver)
        rig.pass(minutes: 5)
        #expect(rig.planner.dayOver)
    }

    @Test func aDayThatIsOverGoesWhenSomebodyComesBack() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.offScreen()
        rig.timers.now = Fixtures.moment("2026-12-25T04:59:00Z")
        planner.backOnScreen()
        #expect(planner.day != nil)
        planner.offScreen()
        rig.timers.now = Fixtures.moment("2026-12-25T05:00:00Z")
        planner.backOnScreen()
        await settle()
        #expect(planner.day == nil)
        #expect(planner.picks.isEmpty)
        #expect(planner.screen == .say)
        #expect(rig.store.data == nil)
        // It is over: nobody has to be told, and nothing to undo.
        #expect(planner.message == nil)
        #expect(planner.keptUntil == nil)
    }

    @Test func theTitleDoesNotSayWhereTheDayStarts() async {
        let planner = await Rig.withDay().planner
        #expect(planner.placeName == "SoHo")
        #expect(planner.dayTexts?.title.contains("SoHo") == false)
        // The person's own page does say it.
        #expect(planner.dayTexts?.leave.contains("SoHo") == true)
    }

    @Test func directionsKeepTheDevicesPositionOut() async {
        let rig = Rig(permission: .granted)
        rig.planner.say("museums")
        await settle()
        rig.pick(art, design)
        rig.planner.openDay()
        await settle()
        func origin(_ url: URL?) -> String? {
            url.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false) }?.queryItems?.first { $0.name == "origin" }?.value
        }
        #expect(rig.planner.stopRows.allSatisfy { $0.directions != nil })
        #expect(origin(rig.planner.stopRows[0].directions) == nil)
        #expect(origin(rig.planner.stopRows[1].directions) == "\(art.location.lat),\(art.location.lng)")
        guard case .directions(_, 1, _, let url) = rig.planner.mainAction else {
            Issue.record("\(String(describing: rig.planner.mainAction))")
            return
        }
        #expect(url?.absoluteString.contains("\(FakeLocation.here.lat)") == false)
        // From a place somebody typed, the way there is what they want to see.
        let typed = await Rig.withDay()
        #expect(origin(typed.planner.stopRows[0].directions) == "\(Fixtures.soho.lat),\(Fixtures.soho.lng)")
        // The place has changed since, the day has not: it still begins where the phone was then.
        rig.planner.setPlace(Fixtures.midtown)
        await settle()
        #expect(rig.planner.day != nil)
        #expect(origin(rig.planner.stopRows[0].directions) == nil)
    }

    /// Only a place that is not open yet is a reason to wait.
    @Test func aLaterStartIsExplainedOnlyWithOpeningHours() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        // The server starts later than asked, though the first place is open.
        rig.api.plans.usual = { request in
            var later = request
            later.localTime = "\(Fixtures.date)T13:30"
            return Fixtures.answer(later)
        }
        planner.openDay()
        await settle()
        #expect(planner.dayTexts?.leave == "Leave SoHo at 1:30\(nb)PM")
        #expect(planner.dayTexts?.leaveNote == nil)
    }
}

@Suite("The planner: on \"Say it\"")
@MainActor
struct PlannerSayTests {
    @Test func theFirstStepCanPlanWhatIsPicked() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art)
        planner.goTo(.say)
        #expect(planner.bar == Bar(kind: .none, text: "", glows: false))
        planner.goTo(.pick)
        rig.pick(design)
        planner.goTo(.say)
        #expect(planner.bar == Bar(kind: .plan, text: "Plan my day · 2 places", glows: true))
        // Typing goes on to "Search".
        planner.typeWords("lunch")
        #expect(planner.bar.kind == .plan)
        #expect(!planner.bar.glows)
        #expect(planner.pickedRows.map(\.venue.name) == [art.name, design.name])
        #expect(planner.pickedRows.allSatisfy { $0.picked })
        planner.typeWords("")
        planner.openDay()
        await settle()
        #expect(planner.screen == .day)
        planner.goTo(.say)
        #expect(planner.bar == Bar(kind: .back, text: "Back to my day", glows: true))
        rig.pick(art)
        #expect(planner.message?.text == "City Museum of Art taken out.")
        #expect(planner.bar == Bar(kind: .update, text: "Update my day · 1 place", glows: true))
    }

    @Test func whatWasTypedStaysAndWhatWasEmptiedStaysEmpty() async {
        let planner = await Rig.withList().planner
        planner.goTo(.say)
        #expect(planner.fieldWords == "museums")
        planner.typeWords("a quiet caf")
        planner.goTo(.pick)
        planner.goTo(.say)
        #expect(planner.fieldWords == "a quiet caf")
        planner.typeWords("")
        #expect(planner.fieldWords == "")
        planner.say("lunch")
        await settle()
        planner.goTo(.say)
        #expect(planner.fieldWords == "lunch")
    }
}

@Suite("The planner: a new area")
@MainActor
struct PlannerNewAreaTests {
    @Test func aNewDayElsewhereCanBeUndone() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.goTo(.pick)
        let before = (day: planner.day, picks: planner.picks, place: planner.place, lists: planner.searches)
        planner.openSheet(.where)
        planner.typePlace("lisbon")
        await settle()
        #expect(planner.sheet == .newDay)
        #expect(planner.newDayQuestion
            == "Alfama is far from the 3 places you picked in New York. A day can only be in one area, so a new day there removes your 3 places and your day in New York.")
        planner.startNewDay()
        await settle()
        #expect(planner.message?.text == "New day in Alfama.")
        #expect(planner.message?.seconds == nil)
        #expect(planner.whereText == "Alfama")
        #expect(planner.picks.isEmpty && planner.day == nil)
        #expect(planner.rows.count == 3)
        planner.undo()
        await settle()
        #expect(planner.day == before.day)
        #expect(planner.picks == before.picks)
        #expect(planner.place == before.place)
        #expect(planner.searches == before.lists)
        #expect(planner.screen == .pick)
        #expect(planner.wordsOnScreen == "museums")
        #expect(!planner.dayChanged)
        #expect(planner.localNow.localTimeString == "\(Fixtures.date)T12:40")
        #expect(rig.stored?.picks.count == 3)
        planner.back()
        await settle()
        #expect(planner.day == before.day)
    }
}

@Suite("The planner: a time that has passed, in a new area")
@MainActor
struct PlannerPassedElsewhereTests {
    @Test func aTimeThatHasPassedIsSaidWithANewDayElsewhereToo() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.setWhen(.local("\(Fixtures.date)T13:00"))
        rig.pick(art)
        rig.pass(minutes: 45)
        planner.openSheet(.where)
        planner.typePlace("lisbon")
        await settle()
        planner.startNewDay()
        await settle()
        #expect(planner.when == .now)
        #expect(planner.message?.text == "New day in Alfama. 1\(nb)PM has passed, so this is for now.")
        // It is one message, and what it takes back is all of it.
        planner.undo()
        await settle()
        #expect(planner.when == .local("\(Fixtures.date)T13:00"))
        #expect(rig.pickNames == [art.name])
        #expect(planner.whereText == "SoHo")
    }
}

@Suite("The planner: where the person is, opened again")
@MainActor
struct PlannerOpenedAgainTests {
    /// Picked where the phone was then, and opened again somewhere else.
    private func reopened(permission: LocationPermission = .granted, at: Coordinate = FakeLocation.here) async -> Rig {
        let rig = Rig(permission: .granted)
        rig.planner.say("museums")
        await settle()
        rig.pick(art, design)
        await settle()
        let again = rig.reopen(permission: permission)
        await settle()
        again.location.fixes.usual = { _ in at }
        return again
    }

    @Test func theFirstSearchAfterAReloadLooksWhereThePersonIs() async {
        let walked = FakeLocation.here.offset(east: 900)
        let rig = await reopened(at: walked), planner = rig.planner
        #expect(rig.location.fixes.count == 0)
        planner.say("lunch")
        await settle()
        #expect(rig.location.fixes.count == 1)
        #expect(rig.api.searches.last?.location.lng == walked.lng)
        #expect(planner.current?.state == .ok)
        #expect(planner.current?.place.coordinate == walked)
        #expect(planner.picks.count == 2)
        // From then on it is known.
        planner.say("museums")
        await settle()
        #expect(rig.location.fixes.count == 1)
    }

    @Test func aFewStepsAreNoNewPlaceAndAPhoneThatDoesNotAnswerHoldsNobodyUp() async {
        let near = await reopened(at: FakeLocation.here.offset(east: 300))
        near.planner.say("lunch")
        await settle()
        #expect(near.api.searches.last?.location.lng == FakeLocation.here.lng)
        let silent = await reopened()
        silent.location.fixes.hang()
        silent.planner.say("lunch")
        await silent.timers.advance(PlannerModel.freshFixWait - .milliseconds(1))
        #expect(silent.api.searches.count == 0)
        await silent.timers.advance(.milliseconds(1))
        #expect(silent.api.searches.count == 1)
    }

    @Test func anotherCityIsAskedAboutAndNoListIsLostForIt() async {
        let rig = await reopened(at: Fixtures.lisbon.coordinate), planner = rig.planner
        planner.say("lunch")
        await settle()
        #expect(planner.sheet == .newDay)
        #expect(rig.api.searches.count == 0)
        #expect(rig.steps.last == "say:newDay")
        planner.keepDay()
        await settle()
        #expect(planner.screen == .say)
        #expect(planner.picks.count == 2)
        #expect(!planner.searching)
        planner.say("lunch")
        await settle()
        #expect(rig.api.searches.count == 1)
    }

    @Test func withoutPermissionNobodyIsAsked() async {
        let rig = await reopened(permission: .prompt)
        rig.planner.say("lunch")
        await settle()
        #expect(rig.location.fixes.count == 0)
        #expect(rig.api.searches.count == 1)
    }

    @Test func afterAReloadTheLocationCanBeUsedAgain() async {
        let walked = FakeLocation.here.offset(east: 900)
        let rig = await reopened(at: walked), planner = rig.planner
        #expect(planner.placeSource == .device)
        #expect(planner.here == nil)
        planner.openSheet(.where)
        planner.useDevice()
        await settle()
        #expect(planner.here == walked)
        #expect(planner.place?.coordinate == walked)
        #expect(planner.sheet == nil)
    }
}
