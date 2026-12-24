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
    /// The When cell. On "Your day" it says when that day starts, until another time has been chosen
    /// for it.
    public var whenCell: String {
        guard screen == .day, let day, when == day.basis.when else { return whenText }
        let start = WallClock(dateKey: day.response.date, minutes: HoursLogic.minutes(day.response.startTime) ?? 0)
        return Format.dayStart(start, now: localNow, timeFormat)
    }
    public var whenText: String {
        if case .at(let time) = when { return Format.when(time, now: localNow, timeFormat) }
        return Format.when(nil, now: localNow, timeFormat)
    }
    /// Another time than now. Shown in amber; the words say it too.
    public var isPlanned: Bool {
        guard screen == .day, let day, when == day.basis.when else { return when != .now }
        return when != .now || day.response.date != today
    }
    public var howFarText: String { reach.text }
    /// How to get around on the day.
    public var mode: TravelMode { dayMode ?? reach.mode }

    public var weatherLine: String? {
        chosen.dateKey == today ? Format.weather(context, unit: temperatureUnit, timeFormat) : nil
    }

    /// Under the heading of the list, when the hours are not about right now or right here, or when
    /// most is closed. `link` opens the "When" sheet.
    public var pickNote: (text: String, link: String?)? {
        let link = "Choose a day"
        if case .at(let time) = when {
            let text = "Hours are for \(Format.whenInSentence(time, now: localNow, timeFormat))."
            return allClosed ? ("\(text) These places are closed then.", link) : (text, nil)
        }
        if allClosed { return ("These places are closed now.", link) }
        let venues = shown?.venues ?? [], closed = venues.filter { isClosed($0, at: chosen) }.count
        if closed > 0, closed * 2 >= venues.count { return ("Most of these are closed now. Planning ahead?", link) }
        return zoneDiffers ? ("It's \(localNow.clockText(timeFormat)) there now. Planning ahead?", link) : nil
    }

    /// Said before a day is planned with them: picked for another time than the one chosen now.
    public var closedPicks: String? {
        let closed = picks.filter { isClosed($0, at: chosen) }
        guard let first = closed.first else { return nil }
        let then = when == .now ? "now" : "then"
        if closed.count == 1 { return "\(first.name) is closed \(then)." }
        return closed.count == picks.count
            ? "Your \(closed.count) places are closed \(then)." : "\(closed.count) of your \(picks.count) places are closed \(then)."
    }

    /// "Start a new day in …?": what would go with it.
    public var newDayQuestion: String? {
        guard let there = pendingPlace else { return nil }
        let places = picks.count == 1 ? "place" : "\(picks.count) places"
        let day = day == nil ? "" : " and your day in \(oldArea)"
        let away = there.shortName.map { "\($0) is" } ?? "You are"
        return "\(away) far from the \(places) you picked in \(oldArea). A day can only be in one area, so a new day \(there.shortName == nil ? "here" : "there") removes your \(places)\(day)."
    }

    /// Where the day is that would go. Between two areas the city says more than the part of it.
    public var oldArea: String {
        if let city = place?.city?.trimmingCharacters(in: .whitespaces), !city.isEmpty { return city }
        return placeName ?? "the first area"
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

    private func onArrival(_ id: String, in plan: DayPlan) -> PlaceStatus? {
        guard let index = plan.stops.firstIndex(where: { $0.id == id }) else { return nil }
        return status(of: id, on: plan.date, at: DayPlanning.timeline(plan)[index].arrive)
    }

    /// Not one of them can be visited when one would get there.
    var nothingOpen: Bool {
        guard let plan = day?.response else { return false }
        return plan.stops.allSatisfy { stop in
            let kind = onArrival(stop.id, in: plan)?.kind
            return kind == .closed || kind == .later
        }
    }

    /// Where a link for directions begins. Nil = where the phone is: Google finds that out for itself,
    /// and it stays out of the link.
    private var linkStart: MapPlace? {
        guard let start = dayPlace, (start == place ? placeSource : day?.placeSource) == .typed else { return nil }
        return MapPlace(start.coordinate)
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
        guard let day else { return [] }
        let plan = day.response
        let doneStops = doneStops, nothingOpen = nothingOpen, linkStart = linkStart
        let stops = Dictionary(plan.stops.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let times = Dictionary(zip(plan.stops.map(\.id), DayPlanning.timeline(plan)), uniquingKeysWith: { first, _ in first })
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
            let done = !dim && doneStops.contains(id)
            return StopRow(
                stop: stop, number: index + 1, leg: leg(previous?.id, id),
                time: "\(Format.clockRange(stop.arrive, stop.depart, timeFormat))\(done ? ", done" : "")", done: done, dim: dim,
                stay: stay, stayText: "\(Format.minutes(stay)) here\(openText(onArrival))",
                // Cut short because the place closes: a longer wish would change nothing.
                canStayLonger: stay < Self.stayRange.upperBound && (changed || stop.dwellMinutes >= stop.intendedMinutes),
                canStayShorter: stay > Self.stayRange.lowerBound,
                canGoEarlier: index > 0, canGoLater: index < order.count - 1,
                warning: warning,
                warningFix: warning == nil ? nil : fix(id, plan, onArrival, isFirst: index == 0, nothingOpen: nothingOpen),
                open: id == editStopID,
                directions: Format.directionsURL(
                    to: MapPlace(stop.location, id: id), mode: plan.mode,
                    from: previous.map { MapPlace($0.location, id: $0.id) } ?? linkStart
                )
            )
        }
    }

    private func openText(_ status: PlaceStatus?) -> String {
        guard let status else { return "" }
        switch status.kind {
        case .closed, .later: return ""
        case .unknown: return ", hours unknown"
        case .open, .soon: return status.closes.map { ", open until \(clockText($0))" } ?? (status.neverCloses ? ", open 24 hours" : ", open past midnight")
        }
    }

    /// Open when one gets there: the visit is only cut short, and nothing has to be put right.
    private func fix(_ id: String, _ plan: DayPlan, _ onArrival: PlaceStatus?, isFirst: Bool, nothingOpen: Bool) -> StopRow.Fix? {
        if let kind = onArrival?.kind, kind != .closed, kind != .later { return nil }
        if !isFirst, helpsToGoFirst(id, plan, onArrival) { return .goFirst }
        return nothingOpen ? .anotherTime : .remove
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
        // Only a place that is not open yet is a reason to wait; there are others to start later.
        let opens = status(of: first.id, on: day.asked.dateKey, at: day.asked.minutesOfDay)?.opens
        var late: String?
        if dayOver {
            late = "This day was \(plan.date == CalendarDay.adding(-1, to: today) ? "yesterday" : "on \(CalendarDay.text(plan.date))")."
        } else if startLate {
            late = "This day was to start at \(clockText(plan.startTime))."
        }
        let travel = "\(Format.plural(order.count, "stop")), \(Format.minutes(plan.travelMinutes)) \(plan.mode == .walk ? "walking" : "driving")."
        return DayTexts(
            when: "\(CalendarDay.text(plan.date)), \(Format.clockRange(plan.startTime, plan.endTime, timeFormat))",
            summary: [travel, sky].compactMap { $0 }.joined(separator: " "),
            leave: "Leave \(name.map { "\($0) " } ?? "")at \(clockText(plan.startTime))",
            leaveNote: day.asked.minutes(to: leave) > 10 ? opens.map { "No need to go sooner: it opens at \(clockText($0))." } : nil,
            back: "Back \(name.map { "in \($0)" } ?? "at the start") at \(clockText(plan.endTime))",
            backLeg: leg(order.last, nil),
            late: late,
            title: "A day out, \(CalendarDay.monthDay(plan.date))"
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
        case .lost: return "The connection was lost."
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
        // On "Say it" there is only the day that can be planned already.
        let listed = screen == .say ? nil : current
        if listed?.state == .failed, shown == nil { return button(.retry, "Try again") }
        if listed?.state == .empty {
            return wider.map { button(.widen, "Look within a \($0.text)") } ?? quiet("Try other words above, or another place.")
        }
        if screen == .say, day == nil, picks.count < Self.minStops { return quiet("") }
        // Something else glows already: "Add" of the open row, or "Try again"; and once somebody types,
        // "Search" is the next thing.
        let glows = screen == .say
            ? (typedWords ?? "").allSatisfy(\.isWhitespace) : problem == nil && !rows.contains { $0.open && $0.canAdd && !$0.picked }
        if screen != .say, allClosed {
            guard let openAgain else { return quiet("Choose another day, or try other words.") }
            return Bar(kind: .anotherDay, text: "See what's open \(Format.whenInSentence(openAgain, now: localNow, timeFormat))", glows: glows)
        }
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
        if dayOver { return .newDay(text: "Plan a new day") }
        let plan = day.response
        if case .hosting(let theirs, let lastDay) = groupPlan, dayWork == .none,
           !DayPlanning.isApart(plan.date, from: theirs, until: lastDay), !DayPlanning.isSame(plan, as: theirs) {
            return .sendToGroup(text: "Send the new day to the group")
        }
        let now = DayPlanning.minutes(into: plan.date, at: localNow)
        guard let number = nextStop else {
            if now - (DayPlanning.timeline(plan).last?.depart ?? 0) < Self.homewardMinutes {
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
            return .directions(
                text: "Directions to stop \(number)", number: number, name: stop.name,
                url: Format.directionsURL(to: MapPlace(stop.location, id: stop.id), mode: plan.mode, from: number == 1 ? linkStart : nil)
            )
        }
        return .share(text: "Share this day")
    }
}
