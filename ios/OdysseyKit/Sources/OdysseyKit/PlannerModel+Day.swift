import Foundation

// "Your day": working it out, changing it by hand, sharing it, clearing it.

extension PlannerModel {
    private func basis(at place: Coordinate, with places: [Venue]) -> Basis {
        Basis(place: place, when: when, mode: mode, ids: places.map(\.id).sorted(), zone: zone)
    }

    /// Something it was made for is different now. A clock that moves on is not.
    public var dayChanged: Bool {
        guard let day, let place else { return false }
        let now = basis(at: place.coordinate, with: picks)
        let ids = draft?.order.sorted() ?? day.basis.ids
        if day.basis.place != now.place || day.basis.mode != now.mode || ids != now.ids || day.basis.when != now.when { return true }
        // "Now" was read by the wrong clock. A zone that arrives late and reads the same changes
        // nothing.
        return now.when == .now && WallClock(date: clock, in: timeZone(day.basis.zone)) != localNow
    }

    public var canPlan: Bool {
        place != nil && (picks.count >= Self.minStops || (day != nil && !picks.isEmpty))
    }

    public var canEdit: Bool { day != nil && dayWork != .making && !dayChanged }

    /// The number of the stop the day is at, or due at next. Nil = all of them are over.
    public var nextStop: Int? {
        day.flatMap { DayPlanning.nextStopIndex($0.response, at: localNow) }.map { $0 + 1 }
    }

    /// The place a day starts from, by its latest name.
    public var dayPlace: LocationResult? {
        guard let day else { return nil }
        if let place, place.coordinate == day.basis.place { return place }
        return day.place
    }

    /// Its date has passed, and one would be back by now.
    public var dayOver: Bool {
        guard let day, day.response.date < today else { return false }
        let last = DayPlanning.timeline(day.response).last?.depart ?? 0
        var back = HoursLogic.minutes(day.response.endTime) ?? 0
        while back < last { back += 1440 }
        return DayPlanning.minutes(into: day.response.date, at: localNow) >= back
    }

    /// Made for now, not started, and "Leave" is well over.
    private var notSetOff: Bool {
        guard let day, day.basis.when == .now, !day.started else { return false }
        return DayPlanning.minutes(into: day.response.date, at: localNow) > (HoursLogic.minutes(day.response.startTime) ?? 0) + Self.lateMinutes
    }

    /// The same, to be said. The day never moves by itself.
    public var startLate: Bool { notSetOff && !dayOver && dayWork == .none }

    /// The stops whose end has passed. A day that nobody has set off for has none.
    var doneStops: Set<String> {
        guard let day, !notSetOff else { return [] }
        let now = DayPlanning.minutes(into: day.response.date, at: localNow)
        return Set(zip(day.response.stops, DayPlanning.timeline(day.response)).filter { $0.1.depart <= now }.map(\.0.id))
    }

    // MARK: Working it out

    /// Shows it, working it out first when it is not (or no longer) the day for what is picked.
    public func openDay() {
        guard canPlan else { return }
        if screen == .day {
            closeLayer()
            if dayChanged { plan(from: .day) }
            return
        }
        let upToDate = day != nil && !dayChanged
        cancelSearch()
        dismissMessage()
        dayError = nil
        go(.day)
        if !upToDate { plan(from: .list) }
    }

    public func makeDay() {
        plan(from: screen == .day ? .day : .list)
    }

    /// `anew`: the day begins now. `putBack`: also the stops that are over, because somebody wants them.
    func plan(from: PlanFrom, anew: Bool = false, putBack: LeftOut? = nil) {
        guard place != nil, canPlan else { return }
        // Another time chosen while they are being put back: they still are.
        let putBack = putBack ?? (dayWork == .making ? planHow.putBack : nil)
        planHow = (anew, putBack)
        cancelEditRequest()
        planAbort?.abort()
        let abort = Abort()
        planAbort = abort
        planFrom = from
        dayWork = .making
        dayError = nil
        dismissMessage()
        startSlow()
        let wanted = (when: when, dayMode: dayMode)
        let explain: @MainActor (ApiFailure) -> Void = { [weak self] in self?.dayError = $0 }
        let again: @MainActor () -> Void = { [weak self] in
            self?.when = wanted.when
            self?.dayMode = wanted.dayMode
            self?.plan(from: .day, anew: anew, putBack: putBack)
        }

        abort.task = Task {
            defer {
                if planAbort === abort {
                    planAbort = nil
                    endSlow()
                }
            }
            await zoneReady()
            guard !abort.aborted, let at = place else { return }
            let passed = dropPastTime()
            // What was made by hand is put back with the stop: the order, the stays and what was said of it.
            let old = putBack?.day ?? day, taps = putBack == nil ? draft : putBack?.draft
            let started = day?.started == true
            if let putBack { picks = putBack.picks }
            // Who is under way goes on from here: what is over is not planned a second time.
            let over = putBack != nil || anew || when != .now ? [] : doneStops
            let done = picks.filter { over.contains($0.id) }
            let left = done.count < picks.count ? done : []
            let places = picks.filter { !left.contains($0) }
            // The order the person made, with what they tapped a moment ago in it.
            let order = taps?.order ?? old?.response.stops.map(\.id) ?? []
            let own = taps != nil || old?.own == true
            let stays = taps?.dwell ?? old?.dwell ?? [:]
            announcement = "Putting your \(Format.plural(places.count, "place")) in order"
            let what = left.count == 1 ? "\(left[0].name) is done, so I left it out." : "\(left.count) stops are done, so I left them out."
            let leftOut = left.isEmpty ? nil : old.map {
                LeftOut(picks: picks, day: $0, draft: taps, text: what, link: left.count == 1 ? "Put it back" : "Put them back")
            }
            let asked = chosen
            let basis = basis(at: at.coordinate, with: places)
            let dwell = stays.filter { basis.ids.contains($0.key) }
            // The person's order stands as long as the places are the same. One place has only one
            // order.
            let rest = order.filter { id in !left.contains { $0.id == id } }
            let asBefore = own && rest.sorted() == basis.ids
            let keepOrder = asBefore || places.count == 1
            let intended = Self.intendedStays(old)
            let stops = asBefore ? rest.compactMap { id in places.first { $0.id == id } } : places
            let request = PlanRequest(
                origin: PlanOrigin(lat: at.lat, lng: at.lng, label: at.sentLabel),
                localTime: asked.localTimeString, mode: mode, keepOrder: keepOrder ? true : nil, timeFormat: timeFormat,
                // Without the model there is no advice on how long to stay, so every stay goes along.
                stops: stops.map { PlanRequestStop(venue: $0, at: asked, dwellMinutes: dwell[$0.id] ?? (keepOrder ? intended[$0.id] : nil)) }
            )
            do {
                let response = try await patiently(abort) { try await self.api.plan(request) }
                if abort.aborted { return }
                draft = nil
                editBase = nil
                picks = places
                day = Day(
                    response: DayPlanning.withNotes(response, from: old?.response), basis: basis, place: at, dwell: dwell,
                    own: asBefore, asked: asked, started: !anew && basis.when == .now && started, placeSource: placeSource
                )
                dayWork = .none
                let said = [passed, leftOut?.text].compactMap { $0 }.joined(separator: " ")
                if let leftOut { offer(leftOut, after: passed) } else if let passed { tellPlain(passed) }
                let ready = nothingOpen
                    ? "\(response.stops.count == 1 ? "Your place is" : "Your \(response.stops.count) places are") closed then. You can choose another time."
                    : "Your day is ready. \(Format.plural(response.stops.count, "stop")), back at \(clockText(response.endTime))."
                announcement = said.isEmpty ? ready : "\(said) \(ready)"
            } catch {
                if abort.aborted { return }
                let failure = failure(of: error)
                dayWork = .none
                dropDraft()
                // Another time, or another way to get around: the day that is there is the day again,
                // with all its buttons.
                if from == .day, day != nil {
                    dayAsItWas()
                    if !dayChanged {
                        tell(Message(text: "That change didn't work. \(reasonText(failure)) Your day is as it was.", retry: again, own: true))
                        return
                    }
                }
                // The places are others too, so it is not: what was asked for stays, for "Try again".
                when = wanted.when
                dayMode = wanted.dayMode
                // Without an old day there is nothing to show here: back to the list, and said there.
                if day == nil, screen == .day {
                    goBack(applied: false) { explain(failure) }
                } else {
                    dayError = failure
                }
                announcement = "I couldn't plan your day. \(reasonText(failure))"
            }
        }
    }

    /// The day is there without them; "Put it back" plans it once more as it was with them.
    func offer(_ leftOut: LeftOut, after first: String? = nil) {
        tell(Message(
            text: [first, leftOut.text].compactMap { $0 }.joined(separator: " "),
            action: Message.Action(label: leftOut.link) { [weak self] in self?.plan(from: .day, putBack: leftOut) }, own: true
        ))
    }

    private static func intendedStays(_ day: Day?) -> [String: Int] {
        Dictionary(day?.response.stops.map { ($0.id, $0.intendedMinutes) } ?? [], uniquingKeysWith: { first, _ in first })
    }

    func cancelPlan() {
        guard dayWork == .making else { return }
        planAbort?.abort()
        planAbort = nil
        dayWork = .none
        endSlow()
        dropDraft()
        if planFrom == .day { dayAsItWas() }
    }

    /// A new time, another way to get around or a stop to be put back, and nothing came of it: the old
    /// day is the day again.
    private func dayAsItWas() {
        guard let day else { return }
        when = day.basis.when
        dayMode = day.basis.mode == reach.mode ? nil : day.basis.mode
        if planHow.putBack != nil { picks = picks.filter { day.basis.ids.contains($0.id) } }
    }

    // MARK: Changing it by hand

    func cancelEditRequest() {
        editTimer?.cancel()
        editAbort?.abort()
        editAbort = nil
        if dayWork == .measuring { dayWork = .none }
    }

    /// Taps nobody confirmed are undone, with the picks that went with them.
    private func dropDraft() {
        if let editBase { picks = editBase.picks }
        editBase = nil
        draft = nil
    }

    /// Drawn at once from what is known; sent when no more taps come for half a second. `change`
    /// gets the order and the stays as they are on screen and says how they are to be, or nil for
    /// "not possible".
    private func edit(_ id: String, _ change: (Draft) -> Draft?, _ text: ([String]) -> String) {
        guard let day, canEdit else { return }
        guard let next = change(draft ?? Draft(order: day.response.stops.map(\.id), dwell: day.dwell)) else { return }
        let base = editBase ?? Before(day: day, picks: picks), ground = ground
        cancelEditRequest()
        let after = picks.filter { next.order.contains($0.id) }
        let said = text(next.order)

        if next.order.isEmpty {
            draft = nil
            editBase = nil
            picks = after
            self.day = nil
            // The step before: the list it came from, or the question when there is none.
            let back: Screen = shown == nil ? .say : .pick
            if back == .pick { orderAt = chosen }
            go(back, replace: true)
            tell(Message(text: "\(said) Your day is empty.", undo: { [weak self] in
                self?.putBack(ground)
                self?.putBack(base, showIt: true)
            }, own: true))
            return
        }
        send(Edit(base: base, next: next, after: after, said: said, id: id), wait: Self.editWait)
    }

    struct Edit {
        var base: Before
        var next: Draft
        var after: [Venue]
        /// Nil: made before Odyssey was closed, and finished without a word.
        var said: String?
        var id: String?
    }

    func send(_ edit: Edit, wait: Duration) {
        editBase = edit.base
        draft = edit.next
        picks = edit.after
        dayWork = .measuring
        if let said = edit.said {
            tell(Message(text: said, undo: { [weak self] in self?.putBack(edit.base, showIt: false) }, stopID: edit.id, own: true))
        }
        editTimer = timers.after(wait) { [weak self] in self?.measure(edit) }
    }

    private func measure(_ edit: Edit) {
        guard let day = edit.base.day else { return }
        let abort = Abort()
        editAbort = abort
        let intended = Self.intendedStays(day)
        let saying = message
        let request = PlanRequest(
            origin: PlanOrigin(lat: day.basis.place.lat, lng: day.basis.place.lng), localTime: day.asked.localTimeString,
            mode: day.basis.mode, keepOrder: true, timeFormat: timeFormat,
            stops: edit.next.order.compactMap { id in
                edit.after.first { $0.id == id }.map { PlanRequestStop(venue: $0, at: day.asked, dwellMinutes: edit.next.dwell[id] ?? intended[id]) }
            }
        )
        let again: @MainActor () -> Void = { [weak self] in
            guard let self, self.day == day, dayWork == .none else { return }
            send(edit, wait: .zero)
        }
        abort.task = Task {
            defer { if editAbort === abort { editAbort = nil } }
            do {
                let response = try await patiently(abort) { try await self.api.plan(request) }
                if abort.aborted { return }
                var next = day
                next.response = DayPlanning.withNotes(response, from: day.response)
                next.dwell = edit.next.dwell
                next.own = true
                next.basis.ids = edit.next.order.sorted()
                self.day = next
                draft = nil
                editBase = nil
                dayWork = .none
                // Gone by now, when the person went on to something else.
                if let said = edit.said, let saying, message?.id == saying.id {
                    tell(Message(text: "\(said) Back at \(clockText(response.endTime)).", undo: saying.undo, stopID: edit.id, own: true))
                }
            } catch {
                if abort.aborted { return }
                _ = failure(of: error)
                dayWork = .none
                dropDraft()
                tell(Message(text: "That change didn't work. Your day is as it was.", retry: again, stopID: edit.id, own: true))
            }
        }
    }

    /// Undo: nothing is asked, because the day from before is still known.
    func putBack(_ before: Before, showIt: Bool) {
        cancelEditRequest()
        editBase = nil
        draft = nil
        picks = before.picks
        day = before.day
        dismissMessage()
        announcement = "Your day is as it was."
        if showIt, day != nil { go(.day) }
    }

    private func name(of id: String) -> String {
        day?.response.stops.first { $0.id == id }?.name ?? ""
    }

    /// `by` is ±15 minutes.
    public func changeStay(_ id: String, by: Int) {
        guard let row = stopRows.first(where: { $0.id == id }), by < 0 || row.canStayLonger else { return }
        let stay = min(Self.stayRange.upperBound, max(Self.stayRange.lowerBound, row.stay + by.signum() * Self.stayStep))
        guard stay != row.stay else { return }
        let name = name(of: id)
        edit(id, { draft in
            var draft = draft
            draft.dwell[id] = stay
            return draft
        }, { _ in "\(Format.minutes(stay)) at \(name)." })
    }

    private func move(_ id: String, to target: (Int) -> Int) {
        let name = name(of: id)
        edit(id, { draft in
            guard let index = draft.order.firstIndex(of: id), case let to = target(index), to != index, draft.order.indices.contains(to) else { return nil }
            var draft = draft
            draft.order.remove(at: index)
            draft.order.insert(id, at: to)
            return draft
        }, { order in "\(name) is now stop \((order.firstIndex(of: id) ?? 0) + 1)." })
    }

    /// `by` is 1 or -1.
    public func moveStop(_ id: String, by: Int) { move(id) { $0 + by } }
    public func goFirst(_ id: String) { move(id) { _ in 0 } }

    public func removeStop(_ id: String) {
        let name = name(of: id)
        if editStopID == id, (draft?.order.count ?? day?.response.stops.count ?? 0) > 1 { closeLayer() }
        edit(id, { draft in
            guard draft.order.contains(id) else { return nil }
            var draft = draft
            draft.order.removeAll { $0 == id }
            draft.dwell[id] = nil
            return draft
        }, { _ in "\(name) removed." })
    }

    /// "Start from now", for a day that was to start a while ago.
    public func startFromNow() {
        when = .now
        plan(from: .day, anew: true)
    }

    /// Somebody asked for the way: this day is under way, whatever the clock says.
    public func setOff() {
        if day?.started == false { day?.started = true }
    }

    // MARK: Sharing it

    /// The day as a group gets it, with the clock at the place as far as it is known.
    var groupDay: (title: String, plan: TripPlan)? {
        guard let day, let title = dayTexts?.title else { return nil }
        return (title, TripPlan(day.response, timeZone: day.basis.zone ?? zone))
    }

    /// A link to the stops and their times, handed over in `handOver` when it is there. The same day
    /// gets the same link.
    public func makeLink() {
        guard let day, !linking else { return }
        if let link, link.of == day.response {
            handOver = .link(link.link)
            return
        }
        guard let sent = groupDay else { return }
        linking = true
        dismissMessage()
        let again: @MainActor () -> Void = { [weak self] in self?.makeLink() }
        Task {
            defer { linking = false }
            do {
                let made = try await api.createPlanLink(title: sent.title, plan: sent.plan)
                guard let url = URL(string: made.shareUrl) else { throw APIError(code: "decoding_failed", status: 200) }
                // Cleared, or another day by now, while it was being made.
                guard self.day?.response == day.response else { return }
                let link = DayLink(url: url, until: Format.lastDay(made.expiresAt, in: deviceTimeZone))
                self.link = (link, day.response)
                handOver = .link(link)
            } catch {
                tell(Message(text: "I couldn't make the link. \(reasonText(failure(of: error)))", retry: again, own: true))
            }
        }
    }

    public func savePdf() {
        guard let day, !exporting else { return }
        exporting = true
        dismissMessage()
        let request = PlanPdfRequest(
            units: units, timeFormat: timeFormat, locationLabel: String((dayPlace?.longName ?? "My day").prefix(120)), plan: day.response
        )
        let again: @MainActor () -> Void = { [weak self] in self?.savePdf() }
        Task {
            defer { exporting = false }
            do {
                let data = try await api.planPdf(request)
                guard self.day?.response == day.response else { return }
                // Our own name for it: what the server calls it is nothing to build a path from.
                handOver = .pdf(data: data, filename: "odyssey-day-\(day.response.date).pdf")
            } catch {
                tell(Message(text: "I couldn't make the PDF. \(reasonText(failure(of: error)))", retry: again, own: true))
            }
        }
    }

    /// The system's share menu was closed. `sent` = something was done with it.
    public func handedOver(sent: Bool) {
        if sent, case .link(let link) = handOver { tellPlain("Anyone with the link can see it until \(link.until).") }
        handOver = nil
    }
}
