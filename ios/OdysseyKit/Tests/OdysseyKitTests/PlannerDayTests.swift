import Foundation
import Testing
@testable import OdysseyKit

@Suite("The planner: the day")
@MainActor
struct PlannerDayTests {
    private let art = Fixtures.art, design = Fixtures.design, market = Fixtures.market, maritime = Fixtures.maritime

    // MARK: Making it

    @Test func openingAChangedDayPlansFirst() async {
        let rig = await Rig.withDay([art, design]), planner = rig.planner
        planner.goTo(.pick)
        planner.openDay()
        await settle()
        // Nothing changed: nothing asked. Tapped again on the day itself, no second step either.
        planner.goTo(.day)
        #expect(rig.steps == ["say", "pick1", "day", "pick1", "day"])
        #expect(rig.api.plans.count == 1)
        planner.goTo(.pick)
        // The line is the day's, not the list's.
        #expect(planner.path == nil)
        rig.pick(maritime)
        let answer = rig.api.plans.wait()
        planner.openDay()
        await settle()
        #expect(planner.screen == .day)
        #expect(planner.dayWork == .making)
        #expect(planner.mainAction == .stop(text: "Stop"))
        answer.resolve(Fixtures.answer(rig.lastPlan))
        await settle()
        #expect(rig.stopNames.count == 3)
        #expect(!planner.dayChanged)
    }

    @Test func goneBackToAfterAChangeTheOldDaySaysThatItIsOne() async {
        let rig = await Rig.withDay([art, design]), planner = rig.planner
        planner.goTo(.pick)
        rig.pick(maritime)
        planner.back()
        #expect(planner.screen == .day)
        #expect(planner.mainAction == .update(text: "Update my day · 3 places"))
        // Nor can it be changed by hand, for that would be sent as if it were this one.
        #expect(!planner.canEdit)
        planner.changeStay(art.id, by: 15)
        await rig.timers.advance(PlannerModel.editWait)
        #expect(rig.api.plans.count == 1)
        planner.goTo(.day)
        await settle()
        #expect(rig.stopNames.count == 3)
    }

    @Test func readsAsTheDesignSays() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        #expect(planner.announcement == "Your day is ready. 3 stops, back at 4:20\(nb)PM.")
        let texts = try #require(planner.dayTexts)
        #expect(texts.when == "Wed, Dec 23, 12:40 – 4:20\(nb)PM")
        #expect(texts.summary == "3 stops, 40 min walking. 46°F, dark from 4:32\(nb)PM.")
        #expect(texts.leave == "Leave SoHo at 12:40\(nb)PM")
        #expect(texts.leaveNote == nil)
        #expect(texts.back == "Back in SoHo at 4:20\(nb)PM")
        #expect(texts.backLeg == StopRow.Leg(minutes: 10, meters: 800, text: "10 min walk, 0.5 mi"))
        #expect(texts.late == nil)
        #expect(texts.title == "A day out, Dec 23")
        let row = planner.stopRows[1]
        #expect(row.number == 2)
        #expect(row.time == "2 – 3\(nb)PM")
        #expect(row.stay == 60)
        #expect(row.stayText == "1 h here, open until 8\(nb)PM")
        #expect(row.leg == StopRow.Leg(minutes: 10, meters: 800, text: "10 min walk, 0.5 mi"))
        #expect(!row.dim)
        #expect(row.warning == nil)
        #expect(row.canGoEarlier && row.canGoLater && row.canStayLonger && row.canStayShorter)
        #expect(planner.path?.count == 5)
    }

    @Test func followsTheRoadsWhereTheServerKnowsThem() async {
        let rig = await Rig.withList(), planner = rig.planner
        // Three points of Google's own example for its encoding.
        rig.api.plans.usual = { Fixtures.answer($0, polyline: "_p~iF~ps|U_ulLnnqC_mqNvxq`@") }
        rig.pick(art, Fixtures.park)
        planner.openDay()
        await settle()
        #expect(planner.path?.count == 3)
        // Changed by hand, nobody knows the roads yet.
        planner.goFirst(Fixtures.park.id)
        #expect(planner.path?.count == 4)
        #expect(planner.stopRows.map(\.stayText) == ["1 h here, hours unknown", "1 h here, open until 6\(nb)PM"])
    }

    @Test func leavingLaterThanAskedIsExplained() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(design, art)
        planner.setWhen(.local("2026-12-24T09:00"))
        planner.openDay()
        await settle()
        #expect(planner.dayTexts?.leave == "Leave SoHo at 10:50\(nb)AM")
        #expect(planner.dayTexts?.leaveNote == "No need to go sooner: it opens at 11\(nb)AM.")
        #expect(planner.dayTexts?.summary == "2 stops, 30 min walking.")
        // The person asked for 9 AM and it is still that day: nothing is out of date.
        #expect(!planner.dayChanged)
    }

    @Test func aFailedPlanKeepsTheOldDay() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let day = planner.day
        planner.goTo(.pick)
        rig.pick(maritime)
        planner.setWhen(.local("2026-12-24T10:00"))
        rig.api.plans.fail(APIError.offline)
        planner.openDay()
        await settle()
        #expect(planner.day == day)
        #expect(planner.problem == Problem(title: "I couldn't plan your day.", text: "You seem to be offline.", boxed: true))
        #expect(planner.mainAction == .retry(text: "Try again"))
        planner.retry()
        await settle()
        #expect(planner.problem == nil)
        #expect(planner.day?.response.date == "2026-12-24")
    }

    @Test func aFailedNewTimePutsTheSettingBack() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let day = planner.day
        let changes: [@MainActor () -> Void] = [{ planner.setWhen(.local("2026-12-24T10:00")) }, { planner.setDayMode(.drive) }]
        for change in changes {
            rig.api.plans.fail(APIError.offline)
            change()
            await settle()
            #expect(planner.day == day)
            #expect(!planner.dayChanged)
            #expect(planner.when == .now)
            #expect(planner.mode == .walk)
            // Its buttons are all there: it can be shared and changed as before.
            #expect(planner.canEdit)
            #expect(planner.problem == nil)
            guard case .directions = planner.mainAction else {
                Issue.record("\(String(describing: planner.mainAction))")
                return
            }
            #expect(planner.message?.text == "That change didn't work. You seem to be offline. Your day is as it was.")
        }
        // The same change once more.
        planner.message?.retry?()
        await settle()
        #expect(planner.day?.response.mode == .drive)
        #expect(planner.message == nil)
    }

    /// The old day is not the day any more either way, so what was chosen for the new one stays.
    @Test func tryAgainMeansTheNewTimeAlsoWhenThePlacesHadChanged() async {
        let changes: [(@MainActor (PlannerModel) -> Void, String, TravelMode)] = [
            ({ $0.setWhen(.local("2026-12-24T10:00")) }, "2026-12-24T10:00", .walk),
            ({ $0.setDayMode(.drive) }, "\(Fixtures.date)T12:40", .drive),
        ]
        for (change, time, mode) in changes {
            let rig = await Rig.withDay(), planner = rig.planner
            planner.goTo(.pick)
            rig.pick(maritime)
            planner.back()
            #expect(planner.screen == .day && planner.dayChanged)
            rig.api.plans.fail(APIError.offline)
            change(planner)
            await settle()
            #expect(planner.problem?.title == "I couldn't plan your day.")
            #expect(planner.message == nil)
            #expect(planner.chosen.localTimeString == time)
            #expect(planner.mode == mode)
            planner.retry()
            await settle()
            #expect(rig.lastPlan.localTime == time)
            #expect(rig.lastPlan.mode == mode)
            #expect(rig.stopNames.count == 4)
            #expect(!planner.dayChanged)
        }
    }

    @Test func thatATimeHasPassedIsSaidWhenItWorksAlsoAtTheSecondTry() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        planner.setWhen(.local("\(Fixtures.date)T13:00"))
        rig.pass(minutes: 45)
        rig.api.plans.fail(APIError.offline)
        planner.openDay()
        await settle()
        planner.retry()
        await settle()
        #expect(planner.message?.text == "1\(nb)PM has passed, so this is for now.")
        #expect(rig.lastPlan.localTime == "\(Fixtures.date)T13:25")
    }

    @Test func startFromNowThatFailedCanBeTriedAgain() async {
        let rig = await Rig.withDay(), planner = rig.planner
        rig.pass(minutes: 60)
        rig.api.plans.fail(APIError.offline)
        planner.startFromNow()
        await settle()
        #expect(planner.dayTexts?.late == "This day was to start at 12:40\(nb)PM.")
        planner.message?.retry?()
        await settle()
        #expect(planner.day?.asked.localTimeString == "\(Fixtures.date)T13:40")
    }

    @Test func aFirstDayThatFailsGoesBackToTheListAndSaysSoThere() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, design)
        rig.api.plans.fail(APIError.broken)
        planner.openDay()
        await settle()
        #expect(planner.screen == .pick)
        #expect(planner.problem?.title == "I couldn't plan your day.")
        #expect(planner.picks.count == 2)
        #expect(rig.steps == ["say", "pick1"])
        planner.retry()
        await settle()
        #expect(planner.screen == .day)
        #expect(planner.day != nil)
    }

    @Test func aStoppedReplanPutsTheSettingBack() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let day = planner.day
        rig.api.plans.hang()
        planner.openSheet(.when)
        planner.setWhen(.local("2026-12-24T10:00"))
        await settle()
        planner.stop()
        #expect(planner.when == .now)
        #expect(planner.message?.text == "Nothing changed.")
        planner.setDayMode(.drive)
        await settle()
        #expect(planner.mode == .drive)
        planner.stop()
        #expect(planner.mode == .walk)
        #expect(planner.day == day)
        #expect(!planner.dayChanged)
        #expect(rig.steps == ["say", "pick1", "day"])
    }

    @Test func stoppingAnUpdateFromTheListGoesBackToItWithWhatWasChanged() async {
        let rig = await Rig.withDay([art, design]), planner = rig.planner
        planner.goTo(.pick)
        rig.pick(maritime)
        planner.setWhen(.local("2026-12-24T10:00"))
        rig.api.plans.wait()
        planner.openDay()
        await settle()
        planner.stop()
        #expect(planner.screen == .pick)
        #expect(planner.picks.count == 3)
        #expect(planner.when == .local("2026-12-24T10:00"))
        #expect(planner.bar.kind == .update)
    }

    // MARK: Changing it by hand

    @Test func threeQuickTapsSendOnePlan() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.changeStay(art.id, by: 15)
        await rig.timers.advance(PlannerModel.editWait - .milliseconds(1))
        planner.changeStay(art.id, by: 15)
        planner.changeStay(art.id, by: 15)
        #expect(planner.stopRows[0].stay == 105)
        #expect(planner.stopRows[0].dim)
        #expect(planner.message?.text == "1 h 45 min at City Museum of Art.")
        await rig.timers.advance(PlannerModel.editWait - .milliseconds(1))
        #expect(rig.api.plans.count == 1)
        #expect(planner.dayWork == .measuring)
        await rig.timers.advance(.milliseconds(1))
        #expect(rig.api.plans.count == 2)
        // Every stay goes along, and no model is asked; the start is the one that was asked for.
        #expect(rig.lastPlan.keepOrder == true)
        #expect(rig.lastPlan.localTime == "\(Fixtures.date)T12:40")
        #expect(rig.lastPlan.stops.map(\.id) == [art.id, design.id, market.id])
        #expect(rig.lastPlan.stops.map(\.dwellMinutes) == [105, 60, 60])
        #expect(planner.message?.text == "1 h 45 min at City Museum of Art. Back at 5:05\(nb)PM.")
        #expect(planner.stopRows.allSatisfy { !$0.dim })
    }

    @Test func aTapWhileTheLastOneIsBeingWorkedOutTakesItsPlace() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let slow = rig.api.plans.wait()
        planner.changeStay(art.id, by: 15)
        await rig.timers.advance(PlannerModel.editWait)
        planner.changeStay(art.id, by: 15)
        slow.resolve(Fixtures.answer(rig.lastPlan))
        await rig.timers.advance(PlannerModel.editWait)
        #expect(planner.stopRows[0].stay == 90)
        // Undo goes back to before the first of them: that is the last day anybody confirmed.
        planner.undo()
        #expect(planner.stopRows[0].stay == 60)
    }

    @Test func aHandMadeOrderIsKept() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.goFirst(market.id)
        #expect(planner.message?.text == "Market Hall is now stop 1.")
        await rig.timers.advance(PlannerModel.editWait)
        planner.changeStay(design.id, by: -15)
        await rig.timers.advance(PlannerModel.editWait)
        let mine = [market.name, art.name, design.name]
        #expect(rig.stopNames == mine)
        // The notes were not sent again, and are still there.
        #expect(planner.stopRows[0].stop.note == "About Market Hall.")

        planner.setDayMode(.drive)
        await settle()
        #expect(rig.lastPlan.keepOrder == true)
        #expect(rig.lastPlan.mode == .drive)
        planner.setWhen(.local("2026-12-24T10:00"))
        await settle()
        #expect(rig.lastPlan.keepOrder == true)
        #expect(rig.lastPlan.localTime == "2026-12-24T10:00")
        #expect(rig.stopNames == mine)
        #expect(rig.lastPlan.stops[2].dwellMinutes == 45)

        // Another place: the server finds the order again, and the stays that were set stay.
        planner.goTo(.pick)
        rig.pick(maritime)
        planner.openDay()
        await settle()
        #expect(rig.lastPlan.keepOrder == nil)
        #expect(rig.lastPlan.stops.map(\.id) == [art.id, design.id, market.id, maritime.id])
        #expect(rig.lastPlan.stops.map(\.dwellMinutes) == [nil, 45, nil, nil])
        #expect(planner.day?.own == false)
    }

    @Test func aStayThatWasCutIsSentAsItWasMeantAndALongerOneIsNotOffered() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(Fixtures.venue("early", "Early", hours: Fixtures.hours([("10:00", "13:20")])), design)
        planner.openDay()
        await settle()
        #expect(planner.stopRows[0].stay == 30)
        #expect(!planner.stopRows[0].canStayLonger)
        #expect(planner.stopRows[0].stayText == "30 min here, open until 1:20\(nb)PM")
        planner.changeStay("early", by: 15)
        #expect(planner.dayWork == .none)
        planner.moveStop("early", by: 1)
        await rig.timers.advance(PlannerModel.editWait)
        #expect(rig.lastPlan.stops.first { $0.id == "early" }?.dwellMinutes == 60)
    }

    @Test func staysGoFromFifteenMinutesToEightHours() async {
        let rig = await Rig.withDay(), planner = rig.planner
        for _ in 0..<40 { planner.changeStay(art.id, by: -15) }
        #expect(planner.stopRows[0].stay == 15)
        #expect(!planner.stopRows[0].canStayShorter)
        for _ in 0..<40 { planner.changeStay(art.id, by: 15) }
        #expect(planner.stopRows[0].stay == 480)
        #expect(!planner.stopRows[0].canStayLonger)
        await rig.timers.advance(PlannerModel.editWait)
        planner.dismissMessage()
        planner.changeStay(art.id, by: 15)
        #expect(planner.dayWork == .none)
        #expect(planner.message == nil)
    }

    @Test func whatCannotBeIsNotSent() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.moveStop(art.id, by: -1)
        planner.moveStop(market.id, by: 1)
        planner.goFirst(art.id)
        planner.removeStop("nobody")
        #expect(planner.dayWork == .none)
        #expect(planner.message == nil)
        await rig.timers.advance(PlannerModel.editWait)
        #expect(rig.api.plans.count == 1)
    }

    @Test func anOpenStopThatIsTakenOutClosesWithIt() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.openStop(design.id)
        #expect(planner.stopRows[1].open)
        planner.removeStop(design.id)
        #expect(planner.editStopID == nil)
        #expect(rig.steps == ["say", "pick1", "day"])
        #expect(rig.stopNames == [art.name, market.name])
    }

    @Test func undoAsksNothing() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let before = (day: planner.day, picks: planner.picks)
        planner.removeStop(design.id)
        #expect(planner.message?.text == "Museum of Design removed.")
        // The two others were never next to each other: nobody knows the way yet. The way to the
        // first is known.
        #expect(planner.stopRows.map(\.leg?.minutes) == [10, nil])
        await rig.timers.advance(PlannerModel.editWait)
        #expect(planner.message?.text == "Museum of Design removed. Back at 3:10\(nb)PM.")
        #expect(rig.pickNames == [art.name, market.name])
        planner.undo()
        await rig.timers.advance(PlannerModel.editWait)
        #expect(rig.api.plans.count == 2)
        #expect(planner.day == before.day)
        #expect(planner.picks == before.picks)
        // Undone before it was sent: nothing is being worked out any more.
        planner.removeStop(design.id)
        planner.undo()
        #expect(planner.dayWork == .none)
        await rig.timers.advance(PlannerModel.editWait)
        #expect(rig.api.plans.count == 2)
        planner.goTo(.pick)
        #expect(planner.rows.first { $0.venue.id == design.id }?.picked == true)
        #expect(planner.bar.kind == .back)
    }

    @Test func aFailedChangeGoesBack() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        let before = (day: planner.day, picks: planner.picks)
        rig.api.plans.fail(APIError.offline)
        planner.removeStop(design.id)
        await rig.timers.advance(PlannerModel.editWait)
        #expect(planner.message?.text == "That change didn't work. Your day is as it was.")
        #expect(planner.message?.seconds == nil)
        #expect(planner.day == before.day)
        #expect(planner.picks == before.picks)
        let again = try #require(planner.message?.retry)
        again()
        await rig.timers.advance(.zero)
        #expect(rig.stopNames == [art.name, market.name])
        #expect(planner.message?.text == "Museum of Design removed. Back at 3:10\(nb)PM.")
    }

    @Test func removingTheLastStopEmptiesTheDay() async {
        let rig = await Rig.withDay([art, design]), planner = rig.planner
        planner.removeStop(design.id)
        await rig.timers.advance(PlannerModel.editWait)
        // One stop is still a day.
        #expect(rig.stopNames == [art.name])
        planner.openStop(art.id)
        planner.removeStop(art.id)
        #expect(planner.screen == .pick)
        #expect(planner.day == nil)
        #expect(planner.picks.isEmpty)
        #expect(planner.message?.text == "City Museum of Art removed. Your day is empty.")
        #expect(planner.message?.seconds == nil)
        planner.undo()
        #expect(planner.screen == .day)
        #expect(rig.stopNames == [art.name])
        #expect(rig.pickNames == [art.name])
        await rig.timers.advance(PlannerModel.editWait)
        #expect(rig.api.plans.count == 2)
    }

    // MARK: As the day goes on

    @Test func theDayNeverChangesByItself() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let response = planner.day?.response
        rig.pass(minutes: 20)
        #expect(!planner.startLate)
        rig.pass(minutes: 1)
        #expect(planner.startLate)
        #expect(planner.dayTexts?.late == "This day was to start at 12:40\(nb)PM.")
        rig.pass(minutes: 159)
        await settle()
        #expect(planner.day?.response == response)
        #expect(!planner.dayChanged)
        #expect(rig.api.plans.count == 1)

        planner.startFromNow()
        await settle()
        #expect(rig.lastPlan.localTime == "\(Fixtures.date)T15:40")
        #expect(!planner.startLate)
    }

    @Test func aDayThatIsUnderWayIsNotLate() async {
        let rig = await Rig.withDay()
        rig.planner.setOff()
        rig.pass(minutes: 60)
        #expect(!rig.planner.startLate)
    }

    @Test func theNextStopFollowsTheClock() async {
        // 12:50 to 1:50 PM, 2 to 3 PM, 3:10 to 4:10 PM.
        let rig = await Rig.withDay(), planner = rig.planner
        #expect(planner.nextStop == 1)
        guard case .directions("Directions to stop 1", 1, art.name, _) = planner.mainAction else {
            Issue.record("\(String(describing: planner.mainAction))")
            return
        }
        rig.pass(minutes: 60) // 1:40 PM: still there
        #expect(planner.nextStop == 1)
        rig.pass(minutes: 15) // 1:55 PM: between the two
        #expect(planner.nextStop == 2)
        rig.pass(minutes: 120) // 3:55 PM
        #expect(planner.nextStop == 3)
        rig.pass(minutes: 20) // 4:15 PM: all over
        #expect(planner.nextStop == nil)
        guard case .directionsBack("Directions back to SoHo", _) = planner.mainAction else {
            Issue.record("\(String(describing: planner.mainAction))")
            return
        }
        // The next morning nobody is on the way back any more.
        rig.pass(minutes: 14 * 60)
        #expect(planner.mainAction == .newDay(text: "Plan a new day"))
    }

    @Test func theNextStopPastMidnight() async {
        // 22:40 in New York; the stops are 22:50 to 23:50 and 00:00 to 01:00.
        let rig = await Rig.withDay([
            Fixtures.venue("bar", "Bar", hours: Fixtures.hours([("18:00", "03:00")])),
            Fixtures.venue("club", "Club", hours: Fixtures.hours([("20:00", "05:00")])),
        ], now: Fixtures.moment("2026-12-24T03:40:00Z"))
        let planner = rig.planner
        #expect(planner.day?.response.stops.map(\.arrive) == ["22:50", "00:00"])
        #expect(planner.nextStop == 1)
        rig.pass(minutes: 75) // 23:55
        #expect(planner.nextStop == 2)
        rig.pass(minutes: 60) // 00:55 on the 24th
        #expect(planner.nextStop == 2)
        rig.pass(minutes: 10)
        #expect(planner.nextStop == nil)
    }

    @Test func aDayThatSetsOffBeforeMidnightIsReadRight() async {
        // 23:55 in New York; the stops are 00:05 to 01:05 and 01:15 to 02:15.
        let rig = await Rig.withDay([
            Fixtures.venue("bar", "Bar", hours: Fixtures.hours([("18:00", "03:00")])),
            Fixtures.venue("club", "Club", hours: Fixtures.hours([("20:00", "05:00")])),
        ], now: Fixtures.moment("2026-12-24T04:55:00Z"))
        let planner = rig.planner
        #expect(planner.day?.response.startTime == "23:55")
        #expect(planner.day?.response.stops.map(\.arrive) == ["00:05", "01:15"])
        #expect(planner.nextStop == 1)
        #expect(planner.stopRows.map(\.done) == [false, false])
        // The hours are those of the morning, too.
        #expect(planner.stopRows.map(\.stayText) == ["1 h here, open until 3\(nb)AM", "1 h here, open until 5\(nb)AM"])
        guard case .directions(let text, 1, "Bar", _) = planner.mainAction else { return #expect(Bool(false), "no directions to the first stop") }
        #expect(text == "Directions to stop 1")
        rig.pass(minutes: 15) // 00:10
        #expect(!planner.dayOver)
        #expect(planner.nextStop == 1)
        rig.pass(minutes: 170) // 03:00
        #expect(planner.dayOver)
    }

    @Test func aStopThatGoesOnPastMidnightDoesNotSay24Hours() async {
        let rig = await Rig.withDay([
            Fixtures.venue("kiosk", "Kiosk", hours: Fixtures.hours([("00:00", "24:00")], onDates: ["2026-12-25": []])),
            Fixtures.venue("diner", "Diner", hours: Fixtures.hours([("00:00", "24:00")])),
        ])
        #expect(rig.planner.stopRows.map(\.stayText) == ["1 h here, open past midnight", "1 h here, open 24 hours"])
    }

    @Test func longBeforeTheDayTheNextThingIsToShareIt() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.setWhen(.local("\(Fixtures.date)T15:00"))
        await settle()
        #expect(planner.mainAction == .share(text: "Share this day"))
        rig.pass(minutes: 20) // 1 PM, two hours before
        #expect(planner.mainAction?.text == "Directions to stop 1")
    }

    @Test func directionsStartFromTheTypedPlaceBeforeSettingOffAndFromThePhoneOnTheWay() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        func query(_ url: URL?) throws -> [String: String] {
            let items = URLComponents(url: try #require(url), resolvingAgainstBaseURL: false)?.queryItems ?? []
            return Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
        }
        func next() throws -> [String: String] {
            guard case .directions(_, _, _, let url) = planner.mainAction else { return [:] }
            return try query(url)
        }
        #expect(try next()["origin"] == "40.7233,-74.0")
        #expect(try next()["travelmode"] == "walking")
        rig.pass(minutes: 75)
        #expect(try next()["destination"] != nil)
        #expect(try next()["origin"] == nil)
        #expect(try query(planner.stopRows[1].directions)["origin"] == "40.727838,-73.995807")
    }

    @Test func aWarningComesWithTheOneThingThatPutsItRight() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art, Fixtures.venue("noon", "Shuts at 1:30", hours: Fixtures.hours([("10:00", "13:30")])))
        planner.openDay()
        await settle()
        #expect(planner.stopRows[1].warning == "Likely closed when you get there.")
        #expect(planner.stopRows[1].warningFix == .goFirst)
        #expect(planner.stopRows[1].stayText == "1 h here")
        planner.goFirst("noon")
        // Old times, old warnings: neither is shown as if it still held.
        #expect(planner.stopRows.map(\.warning) == [nil, nil])
        await rig.timers.advance(PlannerModel.editWait)
        #expect(planner.stopRows.map(\.warning) == [nil, nil])
    }

    @Test func isSentToTheGroupWhenItIsNotWhatTheGroupSees() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.groupPlan = .hosting(nil, until: nil)
        #expect(planner.mainAction == .sendToGroup(text: "Send the new day to the group"))
        planner.groupPlan = .hosting(TripPlan(try #require(planner.day).response, timeZone: Fixtures.newYorkZone), until: nil)
        #expect(planner.mainAction?.text == "Directions to stop 1")
        planner.changeStay(art.id, by: 15)
        await rig.timers.advance(PlannerModel.editWait)
        #expect(planner.mainAction == .sendToGroup(text: "Send the new day to the group"))
    }
}

@Suite("The planner: sharing the day")
@MainActor
struct PlannerSharingTests {
    @Test func aLinkHoldsTheStopsAndTimesNeverWhereTheDayStartsAndIsMadeOnce() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.makeLink()
        #expect(planner.linking)
        await settle()
        #expect(!planner.linking)
        #expect(planner.handOver == .link(DayLink(url: URL(string: "https://odyssey.example/p/K7M2PQ4TXH")!, until: "Jan 22")))
        let sent = try #require(rig.api.madeLinks.last)
        #expect(sent.title == "A day out, Dec 23")
        #expect(sent.plan.date == Fixtures.date)
        #expect(sent.plan.mode == .walk)
        #expect(sent.plan.timeZone == Fixtures.newYorkZone)
        #expect(sent.plan.stops.map(\.arrive) == ["12:50", "14:00", "15:10"])
        #expect(!String(decoding: try JSONEncoder().encode(sent.plan), as: UTF8.self).contains("\(Fixtures.soho.lat)"))

        // Sent, and said who can see it; the same day gets the same link.
        planner.handedOver(sent: true)
        #expect(planner.handOver == nil)
        #expect(planner.message?.text == "Anyone with the link can see it until Jan 22.")
        planner.makeLink()
        await settle()
        #expect(planner.handOver != nil)
        #expect(rig.api.madeLinks.count == 1)
        planner.handedOver(sent: false)
        // Another day is another link.
        planner.changeStay(Fixtures.art.id, by: 15)
        await rig.timers.advance(PlannerModel.editWait)
        planner.makeLink()
        await settle()
        #expect(rig.api.madeLinks.count == 2)
    }

    @Test func twoQuickTapsAskOnce() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.makeLink()
        planner.makeLink()
        planner.savePdf()
        planner.savePdf()
        await settle()
        #expect(rig.api.madeLinks.count == 1)
        #expect(rig.api.pdfs.count == 1)
    }

    @Test func aLinkOrAPdfOfADayThatIsGoneIsNotHandedOver() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let link = rig.api.madeLinks.wait(), pdf = rig.api.pdfs.wait()
        planner.makeLink()
        planner.savePdf()
        await settle()
        planner.clearDay()
        rig.pick(Fixtures.maritime, Fixtures.design)
        planner.openDay()
        await settle()
        #expect(rig.stopNames.count == 2)
        link.resolve(CreatedPlanLink(id: "K7M2PQ4TXH", shareUrl: "https://odyssey.example/p/K7M2PQ4TXH", expiresAt: "2027-01-22T17:40:00Z"))
        pdf.resolve(Data("%PDF".utf8))
        await settle()
        #expect(planner.handOver == nil)
        #expect(!planner.linking && !planner.exporting)
    }

    @Test func aLinkOrAPdfThatDidNotWorkSaysSoAndCanBeTriedAgain() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        rig.api.madeLinks.fail(APIError.offline)
        planner.makeLink()
        await settle()
        #expect(planner.handOver == nil)
        #expect(planner.message?.text == "I couldn't make the link. You seem to be offline.")
        #expect(planner.message?.seconds == nil)
        rig.api.pdfs.fail(APIError.broken)
        planner.savePdf()
        await settle()
        #expect(planner.message?.text == "I couldn't make the PDF. Something went wrong on our side.")
        let again = try #require(planner.message?.retry)
        again()
        await settle()
        #expect(planner.handOver == .pdf(data: Data("%PDF".utf8), filename: "odyssey-day-2026-12-23.pdf"))
        #expect(rig.api.pdfs.last == PlanPdfRequest(units: .imperial, timeFormat: .h12, locationLabel: "SoHo, New York", plan: try #require(planner.day).response))
        #expect(planner.message == nil)
    }
}
