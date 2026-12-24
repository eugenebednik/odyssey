import Foundation
import Testing
@testable import OdysseyKit

private let newYork = Fixtures.newYork

@MainActor
private func makeStored(
    when: When = .now, zone: String? = Fixtures.newYorkZone, withDay: Bool = true, for date: String = Fixtures.date,
    placeSource: PlaceSource = .typed, dayMode: TravelMode? = .drive
) -> StoredDay {
    let picks = [Fixtures.art, Fixtures.kitchen, Fixtures.park]
    let asked = WallClock(string: "\(date)T12:40")!
    let place = Fixtures.soho.coordinate
    let day = Day(
        response: Fixtures.answer(PlanRequest(
            origin: PlanOrigin(lat: place.lat, lng: place.lng, label: Fixtures.soho.label), localTime: asked.localTimeString, mode: .walk,
            timeFormat: .h12, stops: picks.map { PlanRequestStop(venue: $0, at: asked) }
        )),
        basis: Basis(place: place, when: .now, mode: .walk, ids: picks.map(\.id), zone: Fixtures.newYorkZone),
        place: Fixtures.soho, dwell: [Fixtures.art.id: 90], own: true, asked: asked, started: false
    )
    return StoredDay(
        changedAt: Fixtures.now, picks: picks, day: withDay ? day : nil, place: Fixtures.soho, placeSource: placeSource, zone: zone, when: when,
        reach: Reach(mode: .walk, minutes: 30), dayMode: dayMode
    )
}

/// The stored day as somebody else might have written it: `change` gets it as plain JSON.
private func spoiled(_ stored: StoredDay, _ change: (inout [String: Any]) -> Void) throws -> Data {
    var json = try #require(JSONSerialization.jsonObject(with: stored.encoded()) as? [String: Any])
    change(&json)
    return try JSONSerialization.data(withJSONObject: json)
}

@Suite("How long a day is kept")
@MainActor
struct StoredDayTimeTests {
    @Test func untilTheEndOfTheDayAfterTheOneItIsFor() {
        #expect(makeStored().keptUntil(device: newYork) == "2026-12-24")
        #expect(makeStored(when: .local("2026-12-31T10:00"), withDay: false).keptUntil(device: newYork) == "2027-01-01")
        // Planned for Saturday, and "Now" chosen again since: the day itself is still for Saturday.
        #expect(makeStored(for: "2026-12-26").keptUntil(device: newYork) == "2026-12-27")
    }

    @Test func aDayCountsFromItsOwnDateNotFromTheLastChange() {
        var stored = makeStored()
        stored.changedAt = Fixtures.moment("2026-12-24T17:40:00Z")
        #expect(stored.keptUntil(device: newYork) == "2026-12-24")
        // Another place was picked that day, for a day that is still to be made.
        stored.picks = [Fixtures.art, Fixtures.design]
        #expect(stored.keptUntil(device: newYork) == "2026-12-25")
        // Another date was chosen for it, and it is not worked out yet.
        stored = makeStored(when: .local("2026-12-28T10:00"))
        #expect(stored.keptUntil(device: newYork) == "2026-12-29")
    }

    @Test func neverLongerThanThirtyDaysAfterTheLastChange() {
        #expect(makeStored(when: .local("2027-06-01T10:00")).keptUntil(device: newYork) == "2027-01-22")
    }

    @Test func byTheClockAtThePlace() {
        let stored = makeStored()
        #expect(!stored.isOver(at: Fixtures.moment("2026-12-25T04:59:59Z"), device: newYork))
        #expect(stored.isOver(at: Fixtures.moment("2026-12-25T05:00:00Z"), device: newYork))
        // Changed when it was the 24th already in Tokyo.
        #expect(makeStored(zone: "Asia/Tokyo", withDay: false).keptUntil(device: newYork) == "2026-12-25")
        // The place's clock is not known yet: this phone's stands in.
        #expect(makeStored(zone: nil, withDay: false).keptUntil(device: TimeZone(identifier: "Asia/Tokyo")!) == "2026-12-25")
    }
}

@Suite("What comes out of storage")
@MainActor
struct StoredDayParsingTests {
    @Test func isWhatWentIn() throws {
        let stored = makeStored()
        #expect(StoredDay.parse(try stored.encoded()) == stored)
        let bare = makeStored(when: .local("2026-12-31T10:00"), withDay: false, placeSource: .device, dayMode: nil)
        #expect(StoredDay.parse(try bare.encoded()) == bare)
        var changed = stored
        changed.draft = Draft(order: [Fixtures.park.id, Fixtures.art.id], dwell: [Fixtures.art.id: 45])
        #expect(StoredDay.parse(try changed.encoded()) == changed)
    }

    @Test func aChangeThatDoesNotFitTheDayGoesTheDayStays() throws {
        let stored = makeStored()
        for order in [[], ["somewhere-else"], [Fixtures.art.id, Fixtures.art.id]] {
            var changed = stored
            changed.draft = Draft(order: order, dwell: [:])
            #expect(StoredDay.parse(try changed.encoded()) == stored)
        }
    }

    @Test func aLinkThatIsNoWebAddressGoesThePlaceStays() throws {
        var stored = makeStored()
        stored.picks[0].googleMapsUrl = "javascript:alert(1)"
        stored.picks[0].websiteUrl = "tel:112"
        let read = try #require(StoredDay.parse(try stored.encoded()))
        #expect(read.picks[0].googleMapsUrl == "")
        #expect(read.picks[0].websiteUrl == nil)
        #expect(read.picks.map(\.id) == stored.picks.map(\.id))
        #expect(read.day == stored.day)
    }

    @Test func orNothingWhenItIsAnythingElse() throws {
        let stored = makeStored()
        func change(_ json: inout [String: Any], _ key: String, _ inner: String, to value: Any) {
            var object = json[key] as? [String: Any] ?? [:]
            object[inner] = value
            json[key] = object
        }
        func response(_ json: inout [String: Any], _ key: String, _ value: Any) {
            var day = json["day"] as? [String: Any] ?? [:]
            var plan = day["response"] as? [String: Any] ?? [:]
            plan[key] = value
            day["response"] = plan
            json["day"] = day
        }
        let wrong: [(String, (inout [String: Any]) -> Void)] = [
            ("another version", { $0["version"] = 2 }),
            ("no picks", { $0["picks"] = [] as [Any] }),
            ("too many picks", { $0["picks"] = Array(repeating: ($0["picks"] as! [Any])[0], count: 9) }),
            ("no place", { $0["place"] = NSNull() }),
            ("a place off the globe", { change(&$0, "place", "lat", to: 400) }),
            ("a time that is none", { $0["when"] = ["kind": "at", "local": "tomorrow"] }),
            ("no such reach", { $0["reach"] = ["mode": "walk", "minutes": 7] as [String: Any] }),
            ("a date that is none", { $0["changedAt"] = "recently" }),
            ("a day without stops", { response(&$0, "stops", [] as [Any]) }),
            ("a start that is no time", { response(&$0, "startTime", "noon") }),
            ("a stay in words", { change(&$0, "day", "dwell", to: ["x": "long"]) }),
            ("a change that is none", { $0["draft"] = ["order": "first", "dwell": [String: Int]()] as [String: Any] }),
        ]
        for (what, spoil) in wrong { #expect(StoredDay.parse(try spoiled(stored, spoil)) == nil, "\(what)") }
        // The same way of writing it, unspoiled, is one.
        #expect(StoredDay.parse(try spoiled(stored) { _ in }) != nil)
        for text in ["{\"version\":1,", "", "[]", "null"] { #expect(StoredDay.parse(Data(text.utf8)) == nil, "\(text)") }
    }
}

@Suite("The file it is kept in")
@MainActor
struct FileDayStoreTests {
    /// A directory of this test alone, removed afterwards.
    private func withDirectory(_ body: (URL) throws -> Void) throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: "odyssey-\(UUID().uuidString)", directoryHint: .isDirectory)
        defer { try? FileManager.default.removeItem(at: directory) }
        try body(directory)
    }

    @Test func isPrivateToTheApp() {
        let file = FileDayStore().file
        #expect(file.path().hasPrefix(URL.applicationSupportDirectory.path()))
        #expect(file.lastPathComponent == "day.json")
    }

    @Test func isWrittenReadAndCleared() throws {
        try withDirectory { directory in
            let store = FileDayStore(directory: directory)
            #expect(store.load() == nil)
            #expect(store.save(makeStored()))
            #expect(FileDayStore(directory: directory).load() == makeStored())
            // The later one takes its place, and nothing is left beside it.
            #expect(store.save(makeStored(withDay: false)))
            #expect(store.load()?.day == nil)
            let names = try FileManager.default.contentsOfDirectory(atPath: directory.path())
            #expect(names == ["day.json"])
            store.clear()
            #expect(store.load() == nil)
            #expect(!FileManager.default.fileExists(atPath: store.file.path()))
            store.clear()
        }
    }

    @Test func isLeftOutOfBackupsAfterEveryWrite() throws {
        try withDirectory { directory in
            let store = FileDayStore(directory: directory)
            for _ in 0..<2 {
                #expect(store.save(makeStored()))
                for url in [directory, store.file] {
                    // A new URL each time: this one remembers what it was told.
                    let values = try URL(filePath: url.path()).resourceValues(forKeys: [.isExcludedFromBackupKey])
                    #expect(values.isExcludedFromBackup == true, "\(url.lastPathComponent)")
                }
            }
        }
    }

    @Test func whatDoesNotFitIsRemoved() throws {
        try withDirectory { directory in
            let store = FileDayStore(directory: directory)
            #expect(store.save(makeStored()))
            try Data("{\"version\":1,".utf8).write(to: store.file)
            #expect(store.load() == nil)
            #expect(!FileManager.default.fileExists(atPath: store.file.path()))
        }
    }

    @Test func whereNothingCanBeWrittenItSaysSo() throws {
        try withDirectory { directory in
            // A file where the directory should be.
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let taken = directory.appending(path: "taken", directoryHint: .notDirectory)
            try Data().write(to: taken)
            #expect(!FileDayStore(directory: taken).save(makeStored()))
        }
    }

    @Test func whileThePhoneIsLockedTheDayFromBeforeStays() throws {
        try withDirectory { directory in
            let store = FileDayStore(directory: directory)
            #expect(store.save(makeStored()))
            let manager = FileManager.default
            try manager.setAttributes([.posixPermissions: 0o500], ofItemAtPath: directory.path())
            defer { try? manager.setAttributes([.posixPermissions: 0o700], ofItemAtPath: directory.path()) }
            #expect(!store.save(makeStored(withDay: false)))
            #expect(store.load() == makeStored())
        }
    }
}

@Suite("The day kept on this phone")
@MainActor
struct KeptDayTests {
    private let art = Fixtures.art, design = Fixtures.design, market = Fixtures.market, maritime = Fixtures.maritime

    @Test func aReloadKeepsPicksAndDay() async {
        let rig = await Rig.withDay()
        rig.planner.goFirst(market.id)
        await rig.timers.advance(PlannerModel.editWait)
        rig.planner.setDayMode(.drive)
        await settle()
        let planner = rig.reopen().planner
        #expect(planner.ready)
        #expect(planner.screen == .day)
        #expect(planner.day == rig.planner.day)
        #expect(planner.picks == rig.planner.picks)
        #expect(planner.place == Fixtures.soho)
        #expect(planner.mode == .drive)
        #expect(!planner.dayChanged)
        #expect(planner.keptUntil == "Dec 24")
        // It goes on from there: the order made by hand is still the person's.
        #expect(planner.day?.own == true)
    }

    @Test func withPicksOnlyItIsTheQuestionAgainAndThePicksAreThere() async {
        let rig = await Rig.withList()
        rig.pick(art, design)
        await settle()
        let planner = rig.reopen().planner
        #expect(planner.screen == .say)
        #expect(planner.picks.count == 2)
        #expect(!planner.canOpen(.pick))
        #expect(planner.canOpen(.day))
        // The field is empty: the words were not kept.
        #expect(planner.fieldWords == "")
    }

    @Test func aDayThatNoLongerFitsThePicksIsNotShownAsIfItDid() async {
        let rig = await Rig.withDay()
        rig.planner.goTo(.pick)
        rig.pick(maritime)
        await settle()
        let planner = rig.reopen().planner
        #expect(planner.screen == .say)
        #expect(planner.dayChanged)
    }

    @Test func aReloadAsksForNothing() async {
        let again = await Rig.withDay(permission: .granted).reopen(permission: .granted)
        await settle()
        #expect(again.location.fixes.count == 0)
        #expect(again.api.searches.count == 0)
        #expect(again.api.plans.count == 0)
        #expect(again.api.travel.count == 0)
        #expect(again.api.locations.count == 0)
        // The weather may be.
        #expect(again.api.contexts.count == 1)
    }

    @Test func aRestoredDayGoesBackToSayIt() async {
        let rig = await Rig.withDay().reopen(), planner = rig.planner
        #expect(planner.canGoBack)
        #expect(planner.back())
        #expect(planner.screen == .say)
        #expect(planner.picks.count == 3)
        #expect(!planner.back())
    }

    @Test func aStoredDayIsForgottenTheDayAfter() async {
        let rig = await Rig.withDay()
        // Until the last minute of the 24th, by the clock in New York.
        #expect(rig.reopen(now: Fixtures.moment("2026-12-25T04:59:00Z")).planner.day != nil)
        let planner = rig.reopen(now: Fixtures.moment("2026-12-25T05:00:00Z")).planner
        #expect(planner.day == nil)
        #expect(planner.picks.isEmpty)
        #expect(planner.place == nil)
        #expect(planner.screen == .say)
        #expect(rig.store.data == nil)
    }

    @Test func aDayFurtherAheadIsKeptUntilTheDayAfterItButNeverLongerThanThirtyDays() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.setWhen(.local("2027-01-04T10:00"))
        await settle()
        #expect(planner.keptUntil == "Jan 5")
        planner.setWhen(.local("2027-03-01T10:00"))
        await settle()
        #expect(planner.keptUntil == "Jan 22")
    }

    @Test func clearingTheDayCanBeUndone() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let before = (day: planner.day, picks: planner.picks)
        planner.openSheet(.menu)
        planner.clearDay()
        await settle()
        #expect(planner.screen == .say)
        #expect(planner.picks.isEmpty)
        #expect(planner.day == nil)
        #expect(planner.message?.text == "Your day is cleared.")
        #expect(planner.message?.seconds == nil)
        #expect(rig.store.data == nil)
        #expect(planner.keptUntil == nil)

        planner.undo()
        await settle()
        #expect(planner.screen == .day)
        #expect(planner.day == before.day)
        #expect(planner.picks == before.picks)
        #expect(rig.stored?.picks.count == 3)
    }

    /// The day from before is still kept while the first search of a new one is under way.
    @Test func clearingWorksDuringASearch() async {
        let rig = await Rig.withDay(), planner = rig.planner
        let answer = rig.api.searches.wait()
        planner.goTo(.pick)
        planner.setPlace(Fixtures.lisbon)
        planner.startNewDay()
        await settle()
        #expect(planner.searching)
        #expect(planner.picks.isEmpty && planner.day == nil)
        #expect(planner.keptUntil == "Dec 24")
        planner.openSheet(.menu)
        planner.clearDay()
        #expect(rig.store.data == nil)
        #expect(planner.keptUntil == nil)
        #expect(planner.message?.text == "Your day is cleared.")
        answer.resolve(Fixtures.response())
        await settle()
        #expect(planner.screen == .say)
        #expect(!planner.searching)
        #expect(rig.store.data == nil)
        #expect(planner.message?.text == "Your day is cleared.")
    }

    @Test func aPlaceThatIsForgottenDoesNotComeBackWithItsWeather() async {
        let rig = Rig(), planner = rig.planner
        let weather = rig.api.contexts.wait()
        planner.setPlace(Fixtures.soho)
        await settle()
        planner.forgetDay()
        weather.resolve(Fixtures.context())
        await settle()
        #expect(planner.contexts.isEmpty)
        #expect(planner.context == nil)
    }

    @Test func clearedAndPutBackTheDayAfterItIsKeptNoLonger() async {
        let rig = await Rig.withDay(), planner = rig.planner
        rig.pass(minutes: 24 * 60)
        planner.clearDay()
        await settle()
        planner.undo()
        await settle()
        #expect(rig.stored?.day != nil)
        #expect(planner.keptUntil == "Dec 24")
    }

    /// Near the person themselves, with the art museum and the design museum picked there.
    private func nearMe(opened: Bool = false) async -> Rig {
        let rig = Rig(permission: .granted)
        rig.planner.say("museums")
        await settle()
        rig.pick(art, design)
        rig.planner.openDay()
        await settle()
        return opened ? rig.reopen(permission: .granted) : rig
    }

    private func goToLisbon(_ rig: Rig) async {
        rig.planner.openSheet(.where)
        rig.planner.typePlace("lisbon")
        await settle()
        #expect(rig.planner.whereText == "Alfama")
        #expect(rig.planner.placeSource == .typed)
    }

    /// Nothing is picked any more, so nobody is asked before the place is another city. Without its own
    /// place the old day would begin there.
    @Test func undoBringsThePlaceBackToo() async {
        let ways: [(String, @MainActor () async -> Rig)] = [
            ("cleared", {
                let rig = await self.nearMe()
                rig.planner.clearDay()
                return rig
            }),
            ("the last place taken out", {
                let rig = await self.nearMe()
                rig.planner.goTo(.say)
                rig.pick(self.art, self.design)
                return rig
            }),
            ("the last stop removed", {
                let rig = await self.nearMe(opened: true)
                rig.planner.removeStop(self.design.id)
                await rig.timers.advance(PlannerModel.editWait)
                rig.planner.removeStop(self.art.id)
                return rig
            }),
        ]
        for (way, empty) in ways {
            let rig = await empty(), planner = rig.planner, what: Comment = "\(way)"
            #expect(planner.picks.isEmpty && planner.screen == .say, what)
            let picks = way == "cleared" ? 2 : 1
            await goToLisbon(rig)
            // Nor does it need a connection to know the time there.
            rig.pass(minutes: 1)
            planner.contexts = []
            rig.api.contexts.hang()
            planner.undo()
            await settle()
            #expect(planner.picks.count == picks, what)
            #expect(planner.place?.coordinate == FakeLocation.here, what)
            #expect(planner.whereText == "SoHo", what)
            #expect(planner.placeSource == .device, what)
            #expect(planner.zone == Fixtures.newYorkZone, what)
            #expect(rig.stored?.place.coordinate == FakeLocation.here, what)
            #expect(rig.stored?.placeSource == .device, what)
            if way != "the last place taken out" {
                #expect(planner.screen == .day, what)
                #expect(!planner.dayChanged, what)
            }
        }
    }

    @Test func undoBringsTheTimeAndTheWayToGetAroundBackToo() async {
        let cleared = await Rig.withDay()
        cleared.planner.clearDay()
        cleared.planner.setWhen(.local("2026-12-24T10:00"))
        cleared.planner.setReach(Reach(mode: .drive, minutes: 20))
        cleared.planner.undo()
        #expect(cleared.planner.when == .now)
        #expect(cleared.planner.mode == .walk)
        // How far they want to look is a setting of theirs.
        #expect(cleared.planner.reach == Reach(mode: .drive, minutes: 20))
        #expect(!cleared.planner.dayChanged)

        let emptied = await Rig.withDay([art, design]), planner = emptied.planner
        planner.removeStop(design.id)
        await emptied.timers.advance(PlannerModel.editWait)
        planner.removeStop(art.id)
        #expect(planner.screen == .pick)
        planner.setWhen(.local("2026-12-24T10:00"))
        planner.undo()
        #expect(planner.screen == .day)
        #expect(planner.when == .now)
        #expect(!planner.dayChanged)

        // Without a day it is as in "How far", also when that is another one by now.
        let bare = await Rig.withList()
        bare.pick(art, design)
        bare.planner.clearDay()
        bare.planner.setReach(Reach(mode: .drive, minutes: 20))
        bare.planner.undo()
        #expect(bare.pickNames == [art.name, design.name])
        #expect(bare.planner.mode == .drive)
    }

    @Test func theLastPlaceTakenOutLeavesANewStartNearbyAlone() async {
        let rig = await Rig.withList(), planner = rig.planner
        rig.pick(art)
        planner.goTo(.say)
        rig.pick(art)
        planner.setPlace(Fixtures.midtown)
        await settle()
        planner.undo()
        #expect(rig.pickNames == [art.name])
        #expect(planner.place == Fixtures.midtown)
    }

    @Test func broughtBackWhereIAmIsNotTakenForWhereThePhoneIsNow() async {
        let rig = await nearMe(opened: true), planner = rig.planner
        planner.clearDay()
        await goToLisbon(rig)
        planner.undo()
        await settle()
        #expect(planner.placeSource == .device)
        #expect(planner.here == nil)
        #expect(!rig.location.isWatched)
        // The next search from there asks the phone first, as it does after opening Odyssey again.
        planner.say("lunch")
        await settle()
        #expect(rig.location.fixes.count == 1)
    }

    /// Cleared while another time was being worked out: that never came about.
    @Test func clearedWhileItIsWorkedOutTheOldDayComesBack() async {
        let rig = await Rig.withDay(), planner = rig.planner
        rig.api.plans.wait()
        planner.setWhen(.local("2026-12-24T10:00"))
        await settle()
        planner.clearDay()
        planner.undo()
        #expect(planner.when == .now)
        #expect(!planner.dayChanged)
    }

    @Test func signingOutClearsTheStoredDay() async {
        let rig = await Rig.withDay(), planner = rig.planner
        planner.forgetDay()
        await settle()
        #expect(rig.store.data == nil)
        #expect(planner.screen == .say)
        #expect(planner.message == nil)
        #expect(planner.day == nil)
        #expect(planner.place == nil)
        #expect(planner.here == nil)
        #expect(planner.shown == nil)
        #expect(planner.context == nil)
        #expect(planner.picks.isEmpty)
        #expect(planner.fieldWords == "")
        // Nor does Back bring anything of it.
        planner.back()
        #expect(planner.screen == .say)
        #expect(planner.picks.isEmpty)
    }

    @Test func thereIsNothingToClearWithoutADay() async {
        let planner = await Rig.withList().planner
        planner.clearDay()
        #expect(planner.message == nil)
        #expect(planner.screen == .pick)
    }

    @Test func aDayThatBeganWhereThePersonWasGetsItsNameAfterAReloadToo() async {
        let rig = Rig(permission: .granted)
        rig.api.names.usual = { _ in throw APIError.offline }
        rig.planner.say("museums")
        await settle()
        rig.pick(art)
        await settle()
        let again = rig.reopen()
        #expect(again.planner.whereText == "Near you")
        await settle()
        #expect(again.planner.whereText == "SoHo")
        #expect(again.location.fixes.count == 0)
    }

    @Test func theStoreHoldsNoWordsAndNoLists() async throws {
        // Near the person themselves, so that their pin follows them as well.
        let rig = Rig(permission: .granted), planner = rig.planner
        planner.say("museums")
        await settle()
        rig.pick(art, design)
        planner.openDay()
        await settle()
        planner.goTo(.pick)
        planner.search("a very particular wish")
        await settle()
        planner.openRow(maritime.id)
        let walked = FakeLocation.here.offset(east: 200, north: 250)
        rig.location.move(to: walked)
        planner.setReach(Reach(mode: .walk, minutes: 45))
        await settle()
        let data = try #require(rig.store.data)
        let json = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        #expect(Set(json.keys).isSubset(of: ["changedAt", "day", "dayMode", "draft", "picks", "place", "placeSource", "reach", "version", "when", "zone"]))
        #expect(rig.storedText.contains(art.name))
        #expect(!rig.storedText.contains("particular wish"))
        #expect(!rig.storedText.contains("museums"))
        // Where the day starts is kept; where the person has walked since is not.
        #expect(rig.stored?.place.coordinate == FakeLocation.here)
        #expect(planner.here == walked)
        #expect(!rig.storedText.contains("\(walked.lat)"))
        #expect(!rig.storedText.contains("\(walked.lng)"))
        // Neither a place that was only in the list.
        #expect(!rig.storedText.contains(maritime.name))
    }

    @Test func whatIsNotConfirmedYetIsKeptBesideTheDayNotAsTheDay() async {
        let rig = await Rig.withDay()
        let before = rig.stored
        rig.planner.removeStop(art.id)
        await rig.timers.advance(PlannerModel.editWait - .milliseconds(1))
        #expect(rig.stored?.day == before?.day)
        #expect(rig.stored?.picks == before?.picks)
        #expect(rig.stored?.draft == Draft(order: [design.id, market.id], dwell: [:]))
        await rig.timers.advance(.milliseconds(1))
        #expect(rig.stored?.draft == nil)
        #expect(rig.stored?.picks == [design, market])
    }

    @Test func aChangeUnderWayIsKept() async {
        let rig = await Rig.withDay()
        rig.planner.removeStop(art.id)
        rig.planner.changeStay(design.id, by: 15)
        await Task.yield()
        let again = rig.reopen(), planner = again.planner
        // The same as before: the new order, with times that are still being worked out.
        #expect(planner.screen == .day)
        #expect(again.stopNames == [design.name, market.name])
        #expect(planner.stopRows.first?.stay == 75)
        #expect(planner.stopRows.first?.dim == true)
        await again.timers.advance(.milliseconds(1))
        #expect(again.api.plans.count == 1)
        #expect(again.lastPlan.keepOrder == true)
        #expect(again.lastPlan.stops.map(\.id) == [design.id, market.id])
        #expect(again.lastPlan.stops.first?.dwellMinutes == 75)
        #expect(planner.day?.response.stops.count == 2)
        #expect(planner.message == nil)
        #expect(again.stored?.draft == nil)
    }

    @Test func aChangeThatDoesNotWorkAfterwardsLeavesTheDayAsItWasBeforeIt() async {
        let rig = await Rig.withDay()
        rig.planner.removeStop(art.id)
        await Task.yield()
        let again = rig.reopen()
        again.api.plans.usual = { _ in throw APIError.offline }
        await again.timers.advance(.milliseconds(1))
        #expect(again.stopNames.count == 3)
        #expect(again.planner.picks.count == 3)
        #expect(again.planner.message?.text == "That change didn't work. Your day is as it was.")
    }

    @Test func everythingThatWasKeptCanBeOpenedAgain() async {
        let rig = await Rig.withList()
        let odd = ["https://www.joe's-pizza.example/o'neill", "HTTPS://EXAMPLE.COM/Menu", "www.example.com", "http://example.com/a menu", "javascript:alert(1)", ""]
        rig.pick(odd.enumerated().map { Fixtures.venue("v\($0.offset)", "Place \($0.offset)", website: $0.element) })
        await settle()
        let again = rig.reopen()
        #expect(again.planner.picks.count == 6)
        // Only what is no address is gone. A space is none for the website; the phone writes it as %20.
        #expect(again.planner.picks.map(\.websiteUrl) == [odd[0], odd[1], nil, odd[3], nil, nil])
    }

    /// The API says null when Google has no page for it.
    @Test func aPlaceWithoutAPageAtGoogleIsAPlaceLikeAnyOther() async throws {
        let sent = try JSONEncoder().encode(Fixtures.response([art, design]))
        var json = try #require(JSONSerialization.jsonObject(with: sent) as? [String: Any])
        json["venues"] = try #require(json["venues"] as? [[String: Any]]).map { $0.merging(["googleMapsUrl": NSNull()]) { $1 } }
        let answer = try APIClient.decode(VenueSearchResponse.self, from: JSONSerialization.data(withJSONObject: json))
        let rig = await Rig.withDay(answer.venues)
        #expect(rig.stopNames == [art.name, design.name])
        await settle()
        #expect(rig.reopen().planner.day == rig.planner.day)
        // Also when that is how it was kept.
        let kept = try spoiled(try #require(rig.stored)) { json in
            json["picks"] = (json["picks"] as? [[String: Any]])?.map { $0.merging(["googleMapsUrl": NSNull()]) { $1 } }
        }
        #expect(StoredDay.parse(kept)?.picks.map(\.name) == [art.name, design.name])
    }

    @Test func aBrokenStoredDayIsIgnored() async throws {
        let good = try #require(await Rig.withDay().stored)
        let broken = [
            Data("{\"version\":1,".utf8),
            try spoiled(good) { $0["version"] = 99 },
            try spoiled(good) { $0["picks"] = [] as [Any] },
            try spoiled(good) { $0["reach"] = ["mode": "walk", "minutes": 7] as [String: Any] },
        ]
        for data in broken {
            let store = MemoryDayStore()
            store.data = data
            let planner = Rig(store: store).planner
            #expect(planner.picks.isEmpty)
            #expect(planner.screen == .say)
            #expect(store.data == nil)
        }
    }

    @Test func withoutStorageEverythingWorks() async {
        let rig = await Rig.withDay(store: MemoryDayStore(works: false)), planner = rig.planner
        #expect(rig.stopNames.count == 3)
        // Nobody is told that it is kept.
        #expect(planner.keptUntil == nil)
        planner.clearDay()
        planner.undo()
        #expect(planner.day != nil)
    }

    @Test func whatCouldNotBeKeptIsTriedAgain() async {
        // As when the phone was locked right after the last tap.
        let rig = await Rig.withDay(store: MemoryDayStore(works: false)), planner = rig.planner
        #expect(planner.keptUntil == nil)
        rig.store.works = true
        planner.tick()
        await settle()
        #expect(planner.keptUntil == "Dec 24")
        #expect(rig.stored?.picks.count == 3)
    }
}
