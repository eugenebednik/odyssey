import Foundation

// What the screens show: every word and number that depends on what the planner knows.

extension PlannerModel {
    func timeZone(_ zone: String?) -> TimeZone {
        zone.flatMap(TimeZone.init(identifier:)) ?? deviceTimeZone
    }

    func clockText(_ hhmm: String) -> String { Format.clock(hhmm, timeFormat) }

    // MARK: The clock at the place

    public var localNow: WallClock { WallClock(date: clock, in: timeZone(zone)) }
    /// The date at the place.
    public var today: String { localNow.dateKey }
    /// The time it is all about.
    public var chosen: WallClock {
        if case .at(let time) = when { return time }
        return localNow
    }
    /// The clocks there and here disagree. Two zones that read the same (Lisbon, London) do not
    /// count.
    public var zoneDiffers: Bool { localNow != WallClock(date: clock, in: deviceTimeZone) }

    // MARK: The cells

    /// "SoHo"; nil while it has no name.
    public var placeName: String? { place?.shortName }
    /// The Where cell.
    public var whereText: String { place == nil ? "" : placeName ?? "Near you" }
    /// The end of a sentence: "near SoHo", "near you".
    public var nearText: String { placeName.map { "near \($0)" } ?? "near you" }
    public var whenText: String {
        if case .at(let time) = when { return Format.when(time, now: localNow, timeFormat) }
        return Format.when(nil, now: localNow, timeFormat)
    }
    /// Another time than now. Shown in amber; the words say it too.
    public var isPlanned: Bool { when != .now }
    public var howFarText: String { reach.text }
    /// How to get around on the day.
    public var mode: TravelMode { dayMode ?? reach.mode }

    public var weatherLine: String? {
        chosen.dateKey == today ? Format.weather(context, unit: temperatureUnit, timeFormat) : nil
    }

    /// Under the heading of the list, when the hours are not about right now or right here.
    /// `link` opens the "When" sheet.
    public var pickNote: (text: String, link: String?)? {
        if case .at(let time) = when { return ("Hours are for \(Format.whenInSentence(time, now: localNow, timeFormat)).", nil) }
        return zoneDiffers ? ("It's \(localNow.clockText(timeFormat)) there now. Planning ahead?", "Choose a day") : nil
    }

    /// Which steps can be opened from the step bar.
    public func canOpen(_ step: Screen) -> Bool {
        switch step {
        case .say: return true
        case .where: return false
        case .pick: return searches.contains { $0.state == .ok && isNear($0.place.coordinate) }
        case .day: return canPlan
        }
    }

    /// "Dec 24", when the day is kept on this phone; nil when it is not, or could not be.
    public var keptUntil: String? { kept.map { CalendarDay.monthDay($0.keptUntil(device: deviceTimeZone)) } }

    // MARK: The day

    private func status(of id: String, on date: String, at minutes: Int) -> PlaceStatus? {
        picks.first { $0.id == id }.map {
            HoursLogic.status($0.hours, on: CalendarDay.adding(minutes / 1440, to: date), at: minutes % 1440)
        }
    }

    /// "11 min walk, 0.5 mi"
    private func leg(_ from: String?, _ to: String?) -> StopRow.Leg? {
        guard let plan = day?.response, let leg = DayPlanning.leg(in: plan, from: from, to: to) else { return nil }
        return StopRow.Leg(
            minutes: leg.minutes, meters: leg.meters,
            text: "\(Format.travel(minutes: leg.minutes, mode: plan.mode)), \(Format.distance(meters: leg.meters, unit: units.distanceUnit))"
        )
    }

    /// The stops as they were tapped, with the times the server last gave: it alone reckons times.
    public var stopRows: [StopRow] {
        guard let day, let start = dayPlace else { return [] }
        let plan = day.response
        let stops = Dictionary(plan.stops.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let times = Dictionary(zip(plan.stops.map(\.id), DayPlanning.timeline(plan.stops)), uniquingKeysWith: { first, _ in first })
        let order = (draft?.order ?? plan.stops.map(\.id)).filter { stops[$0] != nil }
        func changedStay(_ id: String) -> Bool { draft != nil && draft?.dwell[id] != day.dwell[id] }
        // Any change before a stop moves its times. A shorter day (the last stop taken out) moves none.
        let firstChange = draft == nil ? nil : order.indices.first { !plan.stops.indices.contains($0) || order[$0] != plan.stops[$0].id || changedStay(order[$0]) }

        return order.enumerated().map { index, id in
            let stop = stops[id]!
            let previous = index == 0 ? nil : stops[order[index - 1]]
            let onArrival = status(of: id, on: plan.date, at: times[id]?.arrive ?? 0)
            let dim = firstChange.map { index >= $0 } ?? false
            let changed = changedStay(id)
            let stay = (changed ? draft?.dwell[id] : nil) ?? stop.dwellMinutes
            let warning = dim ? nil : stop.warning
            return StopRow(
                stop: stop, number: index + 1, leg: leg(previous?.id, id),
                time: Format.clockRange(stop.arrive, stop.depart, timeFormat), dim: dim,
                stay: stay, stayText: "\(Format.minutes(stay)) here\(openText(onArrival))",
                // Cut short because the place closes: a longer wish would change nothing.
                canStayLonger: stay < Self.stayRange.upperBound && (changed || stop.dwellMinutes >= stop.intendedMinutes),
                canStayShorter: stay > Self.stayRange.lowerBound,
                canGoEarlier: index > 0, canGoLater: index < order.count - 1,
                warning: warning,
                warningFix: warning == nil ? nil : index > 0 && helpsToGoFirst(id, plan, onArrival) ? .goFirst : .remove,
                open: id == editStopID,
                directions: Format.directionsURL(
                    to: MapPlace(stop.location, id: id), mode: plan.mode,
                    from: previous.map { MapPlace($0.location, id: $0.id) } ?? MapPlace(start.coordinate)
                )
            )
        }
    }

    private func openText(_ status: PlaceStatus?) -> String {
        guard let status else { return "" }
        switch status.kind {
        case .closed, .later: return ""
        case .unknown: return ", hours unknown"
        case .open, .soon: return status.closes.map { ", open until \(clockText($0))" } ?? ", open 24 hours"
        }
    }

    /// It is over by the time one gets there, but was not when the day began.
    private func helpsToGoFirst(_ id: String, _ plan: DayPlan, _ onArrival: PlaceStatus?) -> Bool {
        guard onArrival?.kind == .closed else { return false }
        return status(of: id, on: plan.date, at: HoursLogic.minutes(plan.startTime) ?? 0)?.kind != .closed
    }

    /// The words around the stops. Nil without a day.
    public var dayTexts: DayTexts? {
        guard let day, let first = day.response.stops.first else { return nil }
        let plan = day.response
        let name = dayPlace?.shortName
        let order = draft?.order ?? plan.stops.map(\.id)
        let sky = plan.date == today ? Format.weather(context, unit: temperatureUnit, timeFormat, short: true) : nil
        let leave = WallClock(dateKey: plan.date, minutes: HoursLogic.minutes(plan.startTime) ?? 0)
        let opens = status(of: first.id, on: day.asked.dateKey, at: day.asked.minutesOfDay)?.opens ?? first.arrive
        let travel = "\(Format.plural(order.count, "stop")), \(Format.minutes(plan.travelMinutes)) \(plan.mode == .walk ? "walking" : "driving")."
        return DayTexts(
            when: "\(CalendarDay.text(plan.date)), \(Format.clockRange(plan.startTime, plan.endTime, timeFormat))",
            summary: [travel, sky].compactMap { $0 }.joined(separator: " "),
            leave: "Leave \(name.map { "\($0) " } ?? "")at \(clockText(plan.startTime))",
            leaveNote: day.asked.minutes(to: leave) > 10 ? "No need to go sooner: it opens at \(clockText(opens))." : nil,
            back: "Back \(name.map { "in \($0)" } ?? "at the start") at \(clockText(plan.endTime))",
            backLeg: leg(order.last, nil),
            late: startLate ? "This day was to start at \(clockText(plan.startTime))." : nil,
            title: String("\(name ?? "My day"), \(CalendarDay.monthDay(plan.date))".prefix(80))
        )
    }

    // MARK: What went wrong, in words

    public var placeErrorText: String? {
        guard let placeError else { return nil }
        switch placeError.kind {
        case .empty: return "Type a city, an area or an address first."
        case .missing: return "I can't find \"\(placeError.typed)\". Check the spelling, or add the country."
        case .noFix: return "I couldn't find where you are. Type a place, or try again."
        case .failed:
            return "I couldn't look for \"\(placeError.typed)\". \(placeError.failure.map(reasonText) ?? "")"
        }
    }

    private var failureOnScreen: ApiFailure? {
        dayError ?? (current?.state == .failed ? current?.error : nil) ?? placeError?.failure
    }

    /// Seconds until trying again can work. 0 = now.
    public var retryIn: Int {
        guard let at = failureOnScreen?.retryAt else { return 0 }
        return max(0, Int(at.timeIntervalSince(max(countdown, clock)).rounded(.up)))
    }

    func reasonText(_ failure: ApiFailure) -> String {
        switch failure.kind {
        case .offline: return "You seem to be offline."
        case .timeout: return "It took too long."
        case .tooMany:
            return "That was a lot of searches in a minute. You can try again \(retryIn > 0 ? "in \(Format.plural(retryIn, "second"))" : "now")."
        case .server: return "Something went wrong on our side."
        }
    }

    /// The box with "Try again".
    public var problem: Problem? {
        if let dayError { return Problem(title: "I couldn't plan your day.", text: reasonText(dayError), boxed: true) }
        guard screen == .pick, let failed = current, failed.state == .failed, let error = failed.error else { return nil }
        let reason = reasonText(error)
        guard let shown else { return Problem(title: "I couldn't look for that", text: "\(reason) Your words are still here.", boxed: false) }
        let safe = picks.isEmpty ? "" : picks.count == 1 ? ", and your place is safe" : ", and your \(picks.count) places are safe"
        return Problem(title: "I couldn't look for \"\(failed.words)\"", text: "\(reason) The places below are from \"\(shown.words)\"\(safe).", boxed: true)
    }

    // MARK: The one thing to do next

    public var bar: Bar {
        let places = Format.plural(picks.count, "place")
        func quiet(_ text: String) -> Bar { Bar(kind: .none, text: text, glows: false) }
        func button(_ kind: Bar.Kind, _ text: String) -> Bar { Bar(kind: kind, text: text, glows: true) }
        if searching { return button(.stop, "Stop") }
        if current?.state == .failed, shown == nil { return button(.retry, "Try again") }
        if current?.state == .empty {
            return wider.map { button(.widen, "Look within a \($0.text)") } ?? quiet("Try other words above, or another place.")
        }
        // Something else glows already: "Add" of the open row, or "Try again".
        let glows = problem == nil && (openVenueID.map(isPicked) ?? true)
        if picks.isEmpty { return quiet("Add 2 or more places to plan your day.") }
        if day != nil {
            return dayChanged ? Bar(kind: .update, text: "Update my day · \(places)", glows: glows) : Bar(kind: .back, text: "Back to my day", glows: glows)
        }
        if picks.count == 1 { return quiet("1 place added. Add 1 more to plan your day.") }
        return Bar(kind: .plan, text: "Plan my day · \(places)", glows: glows)
    }

    public var mainAction: MainAction? {
        if dayWork == .making { return .stop(text: "Stop") }
        guard let day, let start = dayPlace else { return nil }
        if dayError != nil { return .retry(text: "Try again") }
        // Reached by Back: it is still the old day, and nothing is worked out without being asked.
        if dayChanged { return .update(text: "Update my day · \(Format.plural(picks.count, "place"))") }
        let plan = day.response
        if case .hosting(let theirs) = groupPlan, dayWork == .none, !DayPlanning.isSame(plan, as: theirs) {
            return .sendToGroup(text: "Send the new day to the group")
        }
        let now = DayPlanning.minutes(into: plan.date, at: localNow)
        guard let number = nextStop else {
            if now - (DayPlanning.timeline(plan.stops).last?.depart ?? 0) < Self.homewardMinutes {
                return .directionsBack(
                    text: "Directions back to \(start.shortName ?? "the start")",
                    url: Format.directionsURL(to: MapPlace(start.coordinate), mode: plan.mode)
                )
            }
            return .share(text: "Share this day")
        }
        let rows = stopRows
        if now >= (HoursLogic.minutes(plan.startTime) ?? 0) - Self.soonMinutes, rows.indices.contains(number - 1) {
            let stop = rows[number - 1].stop
            // On the way the phone knows best where from. Before setting off from a typed place, the
            // place does.
            let from = number == 1 && placeSource == .typed ? MapPlace(start.coordinate) : nil
            return .directions(
                text: "Directions to stop \(number)", number: number, name: stop.name,
                url: Format.directionsURL(to: MapPlace(stop.location, id: stop.id), mode: plan.mode, from: from)
            )
        }
        return .share(text: "Share this day")
    }
}
