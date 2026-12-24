import Foundation

// "Say it" and "Pick places".

extension PlannerModel {
    // MARK: Lists

    /// The search on screen. Nil on "Say it", and while the place is still being found.
    public var current: Search? { searches.indices.contains(n) ? searches[n] : nil }

    func isNear(_ at: Coordinate) -> Bool {
        guard let nearest = picks.map({ $0.location.distance(to: at) }).min() else { return true }
        return nearest <= Reach.farMeters
    }

    /// The list to read: the newest that found something, at or before the one on screen.
    public var shown: Search? {
        // A list from another part of the world is no stand-in while this one is being looked for.
        guard let found = searches.prefix(n + 1).last(where: { $0.state == .ok }), let place,
              found.place.coordinate.distance(to: place.coordinate) <= Reach.farMeters
        else { return nil }
        return found
    }

    /// The place is still being found for words already said.
    var findingOnTheWay: Bool { screen == .pick && current == nil && pendingWords != nil }
    public var searching: Bool { current?.state == .busy || findingOnTheWay }

    /// The words in the field above the list.
    public var wordsOnScreen: String { current?.words ?? pendingWords ?? "" }
    /// What the field of "Say it" starts with.
    public var fieldWords: String { typedWords ?? (picks.isEmpty ? lastWords : "") }
    public var ideas: [String] { Self.allIdeas.filter { !Self.sameWords($0, wordsOnScreen) } }

    static func sameWords(_ a: String, _ b: String) -> Bool {
        func plain(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
        return plain(a) == plain(b)
    }

    public var sortedVenues: [Venue] { shown.map { HoursLogic.sorted($0.venues, at: orderAt) } ?? [] }
    /// Picked, but not in the list on screen.
    public var earlierPicks: [Venue] {
        let listed = Set(shown?.venues.map(\.id) ?? [])
        return picks.filter { !listed.contains($0.id) }
    }
    public func isPicked(_ id: String) -> Bool { picks.contains { $0.id == id } }

    private func row(_ venue: Venue, _ number: Int, from list: Search?) -> PlaceRow {
        let status = HoursLogic.status(venue.hours, at: chosen)
        let way = list?.reach ?? reach
        let start = list?.place ?? place
        let straight = start.map { $0.coordinate.distance(to: venue.location) } ?? venue.distanceMeters
        let routed = list?.travel?[venue.id]
        return PlaceRow(
            venue: venue, number: number, status: status, statusText: status.text(today: today, timeFormat),
            way: Format.travel(minutes: routed?.minutes ?? way.estimatedMinutes(forMeters: straight), mode: way.mode),
            distance: Format.distance(meters: routed?.distanceMeters ?? straight, unit: units.distanceUnit),
            rating: Format.rating(venue), picked: isPicked(venue.id), canAdd: status.kind != .closed, open: venue.id == openVenueID,
            directions: Format.directionsURL(
                to: MapPlace(venue.location, id: venue.id), mode: way.mode,
                from: placeSource == .typed ? start.map { MapPlace($0.coordinate) } : nil
            )
        )
    }

    public var rows: [PlaceRow] {
        let list = shown
        return sortedVenues.enumerated().map { row($0.element, $0.offset + 1, from: list) }
    }

    /// "In your day": what was picked from other lists.
    public var earlierRows: [PlaceRow] {
        earlierPicks.enumerated().map { index, venue in
            row(venue, index + 1, from: searches.first { $0.place == place && $0.venues.contains { $0.id == venue.id } })
        }
    }

    /// All that is picked, for "Say it", where no list is on screen.
    public var pickedRows: [PlaceRow] {
        picks.enumerated().map { index, venue in
            row(venue, index + 1, from: searches.first { $0.venues.contains { $0.id == venue.id } })
        }
    }

    /// Nothing on the list can be visited then, and what is picked makes no day either.
    var allClosed: Bool {
        guard picks.count < Self.minStops, day == nil, let list = shown, !list.venues.isEmpty else { return false }
        return list.venues.allSatisfy { isClosed($0, at: chosen) }
    }

    func isClosed(_ venue: Venue, at time: WallClock) -> Bool {
        HoursLogic.status(venue.hours, at: time).kind == .closed
    }

    /// With everything closed: the first day after this one on which, in the morning, two of these can
    /// be visited, or at least one.
    var openAgain: WallClock? {
        guard allClosed, let venues = shown?.venues else { return nil }
        let mornings = (1...Self.daysAhead).map { WallClock(dateKey: CalendarDay.adding($0, to: chosen.dateKey), minutes: Self.morning) }
        func openOn(_ morning: WallClock) -> Int { venues.filter { !isClosed($0, at: morning) }.count }
        return mornings.first { openOn($0) >= Self.minStops } ?? mornings.first { openOn($0) > 0 }
    }

    /// "See what's open tomorrow, 10 AM": the same list, ordered for then.
    public func seeAnotherDay() {
        if let openAgain { setWhen(.at(openAgain)) }
    }

    public var wider: Reach? { reach.next }

    // MARK: Saying it

    /// What stands in the field of "Say it", before it is searched for.
    public func typeWords(_ text: String) {
        typedWords = text
    }

    /// Somebody said what they feel like. False = there was nothing in it.
    @discardableResult
    public func say(_ words: String) -> Bool {
        let query = Self.trimmed(words)
        guard !query.isEmpty else { return false }
        lastWords = query
        typedWords = nil
        dismissMessage()
        if place != nil {
            search(query)
            return true
        }
        pendingWords = query
        // Allowed already: no question to ask, the place is found on the way.
        if permission == .granted {
            n = -1
            go(.pick)
            useDevice()
        } else {
            locationBlocked = permission == .denied
            go(.where)
        }
        return true
    }

    private static func trimmed(_ words: String) -> String {
        String(words.trimmingCharacters(in: .whitespacesAndNewlines).prefix(200))
    }

    public func search(_ words: String) {
        let query = Self.trimmed(words)
        guard !query.isEmpty else { return }
        guard let at = place else {
            say(query)
            return
        }
        lastWords = query
        // "Where I am" is where the person is now, not where they were when they first asked.
        if placeSource == .device, let here, at.coordinate.distance(to: here) > Self.movedOnMeters {
            pendingWords = query
            setPlace(.unnamed(here), source: .device)
            return
        }

        if let list = shown, current?.state != .busy, Self.sameWords(list.words, query),
           list.place.coordinate == at.coordinate, list.reach == reach {
            let text = "These are the places for those words."
            if screen == .pick, current?.id == list.id, sheet == nil { return tellPlain(text) }
            // It is under a search that failed or found nothing, or this is "Say it" again.
            let replace = screen != .say
            searches = searches.prefix(n + 1).filter { $0.state == .ok }
            n = searches.firstIndex { $0.id == list.id } ?? -1
            go(.pick, replace: replace)
            return tellPlain(text)
        }
        startSearch(query)
    }

    func startSearch(_ words: String, replace: Bool = false, before: Search.Settings? = nil) {
        guard let place else { return }
        let last = current
        let before = last?.state == .busy ? last!.before : before ?? Search.Settings(reach: reach, dayMode: dayMode)
        // What is on screen without being a list (looking, failed, nothing found) is not worth a
        // step back.
        let replace = replace || screen == .where || (screen == .pick && last?.state != .ok)
        cancelPlan()
        searchAbort?.abort()
        dismissMessage()
        dayError = nil

        lastSearchID += 1
        let next = Search(id: lastSearchID, words: words, place: place, placeSource: placeSource, reach: reach, before: before)
        searches = Array((searches.prefix(n + 1).filter { $0.state == .ok } + [next]).suffix(Self.keptLists))
        n = searches.count - 1
        go(.pick, replace: replace)
        announcement = "Looking for \(words) \(nearText)"
        run(next)
    }

    private func patch(_ id: Int, _ change: (inout Search) -> Void) {
        guard let index = searches.firstIndex(where: { $0.id == id }) else { return }
        change(&searches[index])
    }

    /// "Where I am", kept since before Odyssey was closed: allowed already, the phone is asked once
    /// where that is today. The list on its way begins there, unless that is another area: then there
    /// is a question first.
    private func lookAfresh(_ asked: Search, _ abort: Abort) async {
        guard placeSource == .device, here == nil, permission == .granted, let at = await freshFix(), !abort.aborted else { return }
        here = at
        if asked.place.coordinate.distance(to: at) <= Self.movedOnMeters { return follow() }
        let now = LocationResult.unnamed(at)
        if isNear(at) {
            patch(asked.id) { $0.place = now }
            return changePlace(now, .device)
        }
        abort.abort()
        goBack(applied: false) { [weak self] in
            self?.pendingWords = asked.words
            self?.setPlace(now, source: .device)
        }
    }

    /// Nil when it does not come in time.
    private func freshFix() async -> Coordinate? {
        await withCheckedContinuation { continuation in
            var waiting: CheckedContinuation<Coordinate?, Never>? = continuation
            func goOn(_ at: Coordinate?) {
                waiting?.resume(returning: at)
                waiting = nil
            }
            let patience = timers.after(Self.freshFixWait) { goOn(nil) }
            Task {
                let at = try? await location.currentPosition()
                patience.cancel()
                goOn(at)
            }
        }
    }

    /// The phone cuts the connections of an app that is not on screen. Nothing went wrong then: what
    /// was asked is asked once more, as soon as Odyssey is back.
    func patiently<T: Sendable>(_ abort: Abort, _ ask: @MainActor () async throws -> T) async throws -> T {
        let seen = absences
        do {
            return try await ask()
        } catch let error as APIError where error.isAboutTheConnection && (away || absences != seen) {
            if away { await withCheckedContinuation { waitingForScreen.append($0) } }
            if abort.aborted { throw error }
            return try await ask()
        }
    }

    private func run(_ asked: Search) {
        let abort = Abort()
        searchAbort = abort
        startSlow()
        abort.task = Task {
            defer {
                if searchAbort === abort {
                    searchAbort = nil
                    endSlow()
                }
            }
            await lookAfresh(asked, abort)
            if !abort.aborted { await zoneReady() }
            guard !abort.aborted, let place else { return }
            if let passed = dropPastTime() {
                // "New day in Lisbon." stands there already, with its Undo. One about the group is about
                // something else.
                if var said = message, said.own {
                    said.text += " \(passed)"
                    tell(said)
                } else {
                    tellPlain(passed)
                }
            }
            let request = VenueSearchRequest(
                location: SearchLocation(lat: place.lat, lng: place.lng, label: place.sentLabel),
                localTime: chosen.localTimeString, radius: asked.reach.radius, query: asked.words, timeFormat: timeFormat
            )
            do {
                let answer = try await patiently(abort) { try await self.api.searchVenues(request) }
                if abort.aborted { return }
                // Finding nothing is an answer, not a failure.
                let venues = answer.venues
                patch(asked.id) {
                    $0.state = venues.isEmpty ? .empty : .ok
                    $0.venues = venues
                }
                orderAt = chosen
                announcement = venues.isEmpty
                    ? "Nothing for \"\(asked.words)\" within a \(asked.reach.text)"
                    : "\(Format.plural(venues.count, "place")) found. Pick the places you like."
                if !venues.isEmpty { loadTravel(asked.id) }
            } catch {
                if abort.aborted { return }
                let failure = failure(of: error)
                patch(asked.id) {
                    $0.state = .failed
                    $0.error = failure
                }
                announcement = problem.map { "\($0.title) \($0.text)" } ?? ""
            }
        }
    }

    /// Quiet: until it is there, and if it never comes, the reckoned times stand.
    private func loadTravel(_ id: Int) {
        guard let list = searches.first(where: { $0.id == id }) else { return }
        let request = TravelTimesRequest(
            origin: list.place.coordinate, mode: list.reach.mode,
            destinations: list.venues.prefix(25).map { TravelDestination(id: $0.id, lat: $0.location.lat, lng: $0.location.lng) }
        )
        Task {
            guard let answer = try? await api.travelTimes(request) else { return }
            let times = Dictionary(answer.results.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            patch(id) { $0.travel = times }
        }
    }

    /// The next distance further out, for a search that found nothing.
    public func widen() {
        guard let found = current, found.state == .empty, let wider else { return }
        let before = Search.Settings(reach: reach, dayMode: dayMode)
        reach = wider
        dayMode = nil
        savePreferences()
        startSearch(found.words, replace: true, before: before)
    }

    /// What failed, once more, in the same place.
    public func retry() {
        guard retryIn == 0 else { return }
        if dayError != nil {
            if screen == .day { plan(from: .day, anew: planHow.anew, putBack: planHow.putBack) } else { openDay() }
        } else if let current, current.state == .failed {
            startSearch(current.words, replace: true, before: current.before)
        } else if let placeError, placeError.kind == .failed {
            typePlace(placeError.typed)
        } else if placeError?.kind == .noFix {
            useDevice()
        }
    }

    /// "Stop", and Back while something is under way. What was there before is there again.
    public func stop() {
        if dayWork == .making, planFrom == .day {
            let leftOut = planHow.putBack
            cancelPlan()
            if let leftOut { offer(leftOut, after: "Nothing changed.") } else { tellPlain("Nothing changed.") }
        } else if isBusy {
            if hasLayer { return closeLayer { [weak self] in self?.stop() } }
            let first = dayWork == .making && day == nil
            // The step back puts everything in its place (`apply`). Until it has arrived, no answer
            // counts.
            searchAbort?.abort()
            planAbort?.abort()
            stopFinding()
            goBack(applied: false) { [weak self] in
                guard first, let self else { return }
                tellPlain("Stopped. \(picks.count == 1 ? "Your place is" : "Your \(picks.count) places are") still here.")
            }
        } else if locating != .no {
            stopFinding()
        }
    }

    /// What a person stops waiting for by going somewhere else. Changes by hand go on: they are
    /// made already.
    func cancelWork() {
        leavePlaceForm()
        pendingWords = nil
        cancelSearch()
        cancelPlan()
    }

    func cancelSearch() {
        let busy = current
        searchAbort?.abort()
        searchAbort = nil
        guard let busy, busy.state == .busy else { return }
        endSlow()
        searches = searches.filter { $0.id != busy.id }
        n = searches.count - 1
        if reach != busy.before.reach {
            reach = busy.before.reach
            savePreferences()
        }
        dayMode = busy.before.dayMode
    }

    // MARK: Picking

    public func togglePick(_ venue: Venue) {
        dismissMessage()
        if isPicked(venue.id) {
            let before = picks, ground = ground
            picks = before.filter { $0.id != venue.id }
            // An old day without places is nothing to update with places from somewhere else.
            if picks.isEmpty, let day {
                let base = editBase ?? Before(day: day, picks: before)
                cancelEditRequest()
                editBase = nil
                draft = nil
                self.day = nil
                return tell(Message(text: "\(venue.name) taken out. Your day is empty.", undo: { [weak self] in
                    self?.putBack(ground)
                    self?.putBack(base, showIt: false)
                }, own: true))
            }
            // Its row goes with it, when it is in no list on screen: nothing but this brings it back.
            if screen != .pick || shown?.venues.contains(where: { $0.id == venue.id }) != true {
                tell(Message(text: "\(venue.name) taken out.", undo: { [weak self] in
                    self?.picks = before
                    // It was the last one, and another area was chosen since. A day can only be in one.
                    if let self, let place, !isNear(place.coordinate) { putBackPlace(ground) }
                    self?.dismissMessage()
                    self?.announcement = "\(venue.name) is back in your day."
                }, stopID: venue.id, own: true))
            }
            announcement = "\(venue.name) taken out. \(Format.plural(picks.count, "place")) in your day."
            return
        }
        if isClosed(venue, at: chosen) { return }
        guard picks.count < Self.maxStops else {
            let text = "A day holds \(Self.maxStops) places. Take one out first."
            if earlierPicks.isEmpty { return tellPlain(text) }
            return tell(Message(text: text, action: Message.Action(label: "Show my places") { [weak self] in
                self?.earlierOpen = true
                self?.dismissMessage()
            }, own: true))
        }
        picks = picks + [venue]
        announcement = "\(venue.name) added. \(Format.plural(picks.count, "place")) in your day."
    }
}
