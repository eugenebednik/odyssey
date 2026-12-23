import Foundation

// "Your day": working it out, changing it by hand, sharing it, clearing it.

extension PlannerModel {
    private func basis(at place: Coordinate) -> Basis {
        Basis(place: place, when: when, mode: mode, ids: picks.map(\.id).sorted(), zone: zone)
    }

    /// Something it was made for is different now. A clock that moves on is not.
    public var dayChanged: Bool {
        guard let day, let place else { return false }
        let now = basis(at: place.coordinate)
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
        day.flatMap { DayPlanning.nextStopIndex($0.response.stops, date: $0.response.date, at: localNow) }.map { $0 + 1 }
    }

    /// The place a day starts from, by its latest name.
    public var dayPlace: LocationResult? {
        guard let day else { return nil }
        if let place, place.coordinate == day.basis.place { return place }
        return day.place
    }

    /// Made for now, not started, and "Leave" is well over. It never moves by itself.
    public var startLate: Bool {
        guard let day, day.basis.when == .now, !day.started, dayWork == .none else { return false }
        return DayPlanning.minutes(into: day.response.date, at: localNow) > (HoursLogic.minutes(day.response.startTime) ?? 0) + Self.lateMinutes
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

    func plan(from: PlanFrom) {
        guard place != nil, canPlan else { return }
        cancelEditRequest()
        planAbort?.abort()
        let abort = Abort()
        planAbort = abort
        planFrom = from
        dayWork = .making
        dayError = nil
        dismissMessage()
        startSlow()
        dropPastTime()
        let old = day
        // The order the person made, with what they tapped a moment ago in it.
        let order = draft?.order ?? old?.response.stops.map(\.id) ?? []
        let own = draft != nil || old?.own == true
        let stays = draft?.dwell ?? old?.dwell ?? [:]
        announcement = "Putting your \(Format.plural(picks.count, "place")) in order"
        let explain: @MainActor (ApiFailure) -> Void = { [weak self] in self?.dayError = $0 }

        abort.task = Task {
            defer {
                if planAbort === abort {
                    planAbort = nil
                    endSlow()
                }
            }
            await zoneReady()
            guard !abort.aborted, let at = place else { return }
            let asked = chosen
            let basis = basis(at: at.coordinate)
            let dwell = stays.filter { isPicked($0.key) }
            // The person's order stands as long as the places are the same. One place has only one
            // order.
            let asBefore = own && order.sorted() == basis.ids
            let keepOrder = asBefore || picks.count == 1
            let intended = Self.intendedStays(old)
            let stops = asBefore ? order.compactMap { id in picks.first { $0.id == id } } : picks
            do {
                let response = try await api.plan(PlanRequest(
                    origin: PlanOrigin(lat: at.lat, lng: at.lng, label: at.sentLabel),
                    localTime: asked.localTimeString, mode: mode, keepOrder: keepOrder ? true : nil, timeFormat: timeFormat,
                    // Without the model there is no advice on how long to stay, so every stay goes
                    // along.
                    stops: stops.map { PlanRequestStop(venue: $0, at: asked, dwellMinutes: dwell[$0.id] ?? (keepOrder ? intended[$0.id] : nil)) }
                ))
                if abort.aborted { return }
                draft = nil
                editBase = nil
                day = Day(
                    response: DayPlanning.withNotes(response, from: old?.response), basis: basis, place: at, dwell: dwell,
                    own: asBefore, asked: asked, started: false
                )
                dayWork = .none
                announcement = "Your day is ready. \(Format.plural(response.stops.count, "stop")), back at \(clockText(response.endTime))."
            } catch {
                if abort.aborted { return }
                let failure = failure(of: error)
                dayWork = .none
                dropDraft()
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
        // Asked for by a new time or another way to get around: the old day is the day again.
        if planFrom == .day, let day {
            when = day.basis.when
            dayMode = day.basis.mode == reach.mode ? nil : day.basis.mode
        }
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
        let base = editBase ?? Before(day: day, picks: picks)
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
            tell(Message(text: "\(said) Your day is empty.", undo: { [weak self] in self?.putBack(base, showIt: true) }))
            return
        }
        send(Edit(base: base, next: next, after: after, said: said, id: id), wait: Self.editWait)
    }

    private struct Edit {
        var base: Before
        var next: Draft
        var after: [Venue]
        var said: String
        var id: String
    }

    private func send(_ edit: Edit, wait: Duration) {
        editBase = edit.base
        draft = edit.next
        picks = edit.after
        dayWork = .measuring
        tell(Message(text: edit.said, undo: { [weak self] in self?.putBack(edit.base, showIt: false) }, stopID: edit.id))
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
                let response = try await api.plan(request)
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
                if let saying, message?.id == saying.id {
                    tell(Message(text: "\(edit.said) Back at \(clockText(response.endTime)).", undo: saying.undo, stopID: edit.id))
                }
            } catch {
                if abort.aborted { return }
                _ = failure(of: error)
                dayWork = .none
                dropDraft()
                tell(Message(text: "That change didn't work. Your day is as it was.", retry: again, stopID: edit.id))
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
        plan(from: .day)
    }

    /// Somebody asked for the way: this day is under way, whatever the clock says.
    public func setOff() {
        if day?.started == false { day?.started = true }
    }

    // MARK: Sharing it

    /// A link to the stops and their times, handed over in `handOver` when it is there. The same day
    /// gets the same link.
    public func makeLink() {
        guard let day, !linking else { return }
        if let link, link.of == day.response {
            handOver = .link(link.link)
            return
        }
        guard let title = dayTexts?.title else { return }
        linking = true
        dismissMessage()
        let again: @MainActor () -> Void = { [weak self] in self?.makeLink() }
        Task {
            defer { linking = false }
            do {
                let made = try await api.createPlanLink(title: title, plan: TripPlan(day.response, timeZone: day.basis.zone ?? zone))
                guard let url = URL(string: made.shareUrl) else { throw APIError(code: "decoding_failed", status: 200) }
                // Cleared, or signed out, while it was being made.
                guard self.day != nil else { return }
                let link = DayLink(url: url, until: Format.lastDay(made.expiresAt, in: deviceTimeZone))
                self.link = (link, day.response)
                handOver = .link(link)
            } catch {
                tell(Message(text: "I couldn't make the link. \(reasonText(failure(of: error)))", retry: again))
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
                guard self.day != nil else { return }
                // Our own name for it: what the server calls it is nothing to build a path from.
                handOver = .pdf(data: data, filename: "odyssey-day-\(day.response.date).pdf")
            } catch {
                tell(Message(text: "I couldn't make the PDF. \(reasonText(failure(of: error)))", retry: again))
            }
        }
    }

    /// The system's share menu was closed. `sent` = something was done with it.
    public func handedOver(sent: Bool) {
        if sent, case .link(let link) = handOver { tellPlain("Anyone with the link can see it until \(link.until).") }
        handOver = nil
    }
}
