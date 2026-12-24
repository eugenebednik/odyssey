import Foundation
import Testing
@testable import OdysseyKit

/// Times are written "12:40 PM" with a space that does not break.
let nb = "\u{00a0}"

@Suite("The planner: the place")
@MainActor
struct PlannerPlaceTests {
    @Test func aFirstRequestWaitsForThePlace() async throws {
        let rig = Rig(), planner = rig.planner
        #expect(planner.say("  museums "))
        #expect(planner.screen == .where)
        #expect(planner.pendingWords == "museums")
        #expect(rig.api.searches.count == 0)

        planner.setPlace(Fixtures.soho)
        await settle()
        #expect(rig.api.searches.asked == [VenueSearchRequest(
            location: SearchLocation(lat: Fixtures.soho.lat, lng: Fixtures.soho.lng, label: "SoHo · New York"),
            localTime: "\(Fixtures.date)T12:40", radius: Radius(value: 1.85, unit: .km), query: "museums", timeFormat: .h12
        )])
        #expect(planner.screen == .pick)
        #expect(planner.pendingWords == nil)
    }

    @Test func nothingSaidIsNothingToDo() {
        let rig = Rig()
        #expect(!rig.planner.say("   "))
        #expect(rig.planner.screen == .say)
        #expect(rig.steps == ["say"])
    }

    @Test func permissionAlreadyGivenSkipsWhere() async {
        let rig = Rig(permission: .granted), planner = rig.planner
        planner.say("museums")
        // On the way already, with "Stop" to press, before anybody knows where that is.
        #expect(planner.screen == .pick)
        #expect(planner.searching)
        #expect(planner.locating == .finding)
        #expect(planner.wordsOnScreen == "museums")
        #expect(planner.nearText == "near you")
        #expect(planner.bar.kind == .stop)
        #expect(planner.bar.text == "Stop")
        await settle()
        #expect(rig.location.fixes.count == 1)
        #expect(rig.api.searches.count == 1)
        #expect(planner.shown?.venues.count == 3)
    }

    @Test func aPhoneThatCannotFindItselfOnTheWayAsksWhere() async {
        let rig = Rig(permission: .granted), planner = rig.planner
        rig.location.fixes.fail(LocationError.unavailable)
        planner.say("museums")
        await settle()
        #expect(planner.screen == .where)
        #expect(planner.placeErrorText == "I couldn't find where you are. Type a place, or try again.")
        #expect(rig.steps == ["say", "where"])
        // Back from there goes to the question.
        #expect(planner.back())
        #expect(planner.screen == .say)
        #expect(planner.pendingWords == nil)
    }

    @Test func theQuestionHasNoDeadline() async {
        let rig = Rig(), planner = rig.planner
        let usual = rig.location.fixes.usual
        rig.location.fixes.hang()
        planner.say("museums")
        planner.useDevice()
        await rig.timers.advance(.seconds(60))
        #expect(planner.locating == .asking)
        #expect(planner.placeError == nil)

        rig.location.answer(.granted)
        #expect(planner.locating == .finding)
        await rig.timers.advance(PlannerModel.fixDeadline - .milliseconds(1))
        #expect(planner.locating == .finding)
        await rig.timers.advance(.milliseconds(1))
        #expect(planner.locating == .no)
        #expect(planner.placeError == PlaceError(kind: .noFix))
        // "Try again" asks the phone again, and the words are still waiting.
        rig.location.fixes.usual = usual
        planner.retry()
        await settle()
        #expect(planner.wordsOnScreen == "museums")
        #expect(planner.shown != nil)
    }

    @Test func aBlockedLocationLeavesOneAction() async {
        let rig = Rig(), planner = rig.planner
        rig.location.fixes.fail(LocationError.denied)
        planner.say("museums")
        planner.useDevice()
        await settle()
        #expect(planner.locationBlocked)
        #expect(planner.locating == .no)
        // Typing is the one thing left; it is not an error, and the words are kept.
        #expect(planner.placeError == nil)
        #expect(planner.pendingWords == "museums")

        // Allowed in Settings after all: it carries on by itself.
        rig.location.answer(.granted)
        #expect(!planner.locationBlocked)
        await settle()
        #expect(planner.screen == .pick)
        #expect(rig.api.searches.count == 1)
    }

    @Test func aLocationBlockedFromTheStartIsNotAskedFor() {
        let rig = Rig(permission: .denied)
        rig.planner.say("museums")
        #expect(rig.planner.screen == .where)
        #expect(rig.planner.locationBlocked)
        #expect(rig.location.fixes.count == 0)
    }

    @Test func typingInsteadStopsWaitingAndALaterFixIsIgnored() async {
        let rig = Rig(), planner = rig.planner
        let fix = rig.location.fixes.wait()
        planner.say("museums")
        planner.useDevice()
        planner.stopFinding()
        fix.resolve(FakeLocation.here)
        await settle()
        #expect(planner.place == nil)
        #expect(planner.screen == .where)
    }

    @Test func aLateNameChangesOnlyTheLabel() async throws {
        let rig = Rig(permission: .granted), planner = rig.planner
        let name = rig.api.names.wait()
        planner.say("museums")
        await settle()
        // The search did not wait, and coordinates are not a name to send to a language model.
        #expect(rig.api.searches.last?.location == SearchLocation(lat: Fixtures.soho.lat, lng: Fixtures.soho.lng))
        #expect(planner.whereText == "Near you")
        rig.pick(Fixtures.art, Fixtures.design)
        planner.openDay()
        await settle()
        let before = (venues: planner.shown?.venues, picks: planner.picks, day: planner.day)
        #expect(planner.dayTexts?.leave == "Leave at 12:40\(nb)PM")

        name.resolve(Fixtures.soho)
        await settle()
        #expect(planner.whereText == "SoHo")
        #expect(planner.dayTexts?.leave == "Leave SoHo at 12:40\(nb)PM")
        #expect(planner.shown?.venues == before.venues)
        #expect(planner.picks == before.picks)
        #expect(planner.day == before.day)
        #expect(!planner.dayChanged)
        #expect(rig.api.searches.count == 1)
        #expect(planner.place?.coordinate == FakeLocation.here)
    }

    @Test func severalPlacesAreAsked() async throws {
        let rig = Rig(), planner = rig.planner
        planner.say("museums")
        planner.typePlace(" Springfield ")
        await settle()
        #expect(planner.choices?.map(\.detail) == ["Illinois, United States", "Missouri, United States", "Massachusetts, United States"])
        #expect(planner.typed == "Springfield")
        #expect(rig.api.searches.count == 0)

        // Choosing one searches by itself.
        planner.setPlace(try #require(planner.choices?[1]))
        await settle()
        #expect(planner.choices == nil)
        #expect(rig.api.searches.last?.query == "museums")
        #expect(rig.api.searches.last?.location.lat == 37.209)
        #expect(rig.api.searches.last?.location.lng == -93.2923)
    }

    @Test func onePlaceIsNot() async {
        let rig = Rig(), planner = rig.planner
        planner.say("museums")
        planner.typePlace("SoHo")
        await settle()
        #expect(planner.choices == nil)
        #expect(planner.placeSource == .typed)
        #expect(rig.api.searches.count == 1)
    }

    @Test func notThereNothingTypedAndNoConnectionAreThreeThings() async {
        let rig = Rig(), planner = rig.planner
        planner.say("museums")
        planner.typePlace("Atlantis")
        await settle()
        #expect(planner.placeErrorText == "I can't find \"Atlantis\". Check the spelling, or add the country.")
        planner.typePlace("  ")
        #expect(planner.placeErrorText == "Type a city, an area or an address first.")
        rig.api.locations.fail(APIError.offline)
        planner.typePlace("SoHo")
        await settle()
        #expect(planner.placeErrorText == "I couldn't look for \"SoHo\". You seem to be offline.")
        planner.retry()
        await settle()
        #expect(planner.placeErrorText == nil)
        #expect(planner.screen == .pick)
    }

    @Test func allowedAlreadyTheTwelveSecondsBeginAtOnce() async {
        let rig = Rig(permission: .granted)
        rig.location.fixes.hang()
        rig.planner.say("museums")
        await rig.timers.advance(PlannerModel.fixDeadline)
        #expect(rig.planner.screen == .where)
        #expect(rig.planner.placeError?.kind == .noFix)
    }

    @Test func blockedMeansNoWaitingAndNoSecondQuestion() async {
        let rig = Rig(), planner = rig.planner
        rig.location.fixes.hang()
        planner.say("museums")
        planner.useDevice()
        planner.useDevice()
        await settle()
        #expect(rig.location.fixes.count == 1)
        rig.location.answer(.denied)
        #expect(planner.locating == .no)
        #expect(planner.locationBlocked)
        planner.useDevice()
        await settle()
        #expect(rig.location.fixes.count == 1)
        #expect(planner.locating == .no)
    }

    @Test func stopWhileFindingAndARefusalAfterItChangeNothingMore() async {
        let rig = Rig(), planner = rig.planner
        let fix = rig.location.fixes.wait()
        planner.say("museums")
        planner.useDevice()
        await settle()
        planner.stop()
        #expect(planner.locating == .no)
        fix.reject(LocationError.denied)
        await settle()
        #expect(!planner.locationBlocked)
        #expect(planner.screen == .where)
    }

    @Test(arguments: [true, false])
    func onlyTheLastPlaceTypedCounts(found: Bool) async {
        let rig = Rig(), planner = rig.planner
        planner.say("museums")
        let slow = rig.api.locations.wait()
        planner.typePlace("Paris")
        await settle()
        #expect(planner.placeBusy)
        planner.typePlace("Springfield")
        await settle()
        if found { slow.resolve([Fixtures.lisbon]) } else { slow.reject(APIError.offline) }
        await settle()
        #expect(planner.place == nil)
        #expect(planner.placeErrorText == nil)
        #expect(planner.choices?.count == 3)
        planner.typeAnother()
        #expect(planner.choices == nil)
    }

    @Test func whatWentWrongInTheFormIsGoneWhenItIsOpenedAgain() async {
        let rig = await Rig.withList(), planner = rig.planner
        planner.openSheet(.where)
        planner.typePlace("Atlantis")
        await settle()
        #expect(planner.placeErrorText != nil)
        planner.closeSheet()
        planner.openSheet(.where)
        #expect(planner.placeErrorText == nil)
    }

    @Test func aPlaceWithoutWordsWaitingLeadsBackToTheQuestion() async {
        let rig = Rig(), planner = rig.planner
        planner.say("museums")
        planner.back()
        planner.goTo(.where)
        #expect(planner.screen == .where)
        planner.setPlace(Fixtures.soho)
        await settle()
        #expect(planner.screen == .say)
        #expect(planner.shown == nil)
    }

    @Test func knowsANameFromCoordinatesAndWritesItShortAndLong() {
        let numbers = "40.7233, -74.0000"
        #expect(Format.isCoordinateLabel(numbers))
        #expect(!Format.isCoordinateLabel("SoHo · New York"))
        #expect(Fixtures.soho.shortName == "SoHo")
        #expect(Fixtures.soho.longName == "SoHo, New York")
        #expect(LocationResult(label: numbers, lat: 40.7233, lng: -74).shortName == nil)
        #expect(LocationResult(label: numbers, city: "New York", lat: 40.7233, lng: -74).shortName == "New York")
        #expect(LocationResult(label: numbers, lat: 40.7233, lng: -74).longName == nil)
        #expect(LocationResult.unnamed(FakeLocation.here).shortName == nil)
    }
}
