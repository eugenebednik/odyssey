package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.CalendarDay
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.Message
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.Reach
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.core.WallClock
import com.eugenebednik.odyssey.core.When
import com.eugenebednik.odyssey.core.longName
import com.eugenebednik.odyssey.core.shortName
import com.eugenebednik.odyssey.theme.Heading
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyIcon
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.OptionButton
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.Wrong
import com.eugenebednik.odyssey.theme.textBreaks
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Where [SheetLayer] keeps what is typed in the open sheet. */
internal const val IN_THE_SHEET = "sheet"

/**
 * What lies over the screen: a sheet from the bottom on a phone held upright, a box in the middle where
 * there is room beside it. It closes with its X, with Back, and with a tap beside it. [typed] keeps what
 * is typed in it while something else is on the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetLayer(app: AppModel<*>, typed: SaveableStateHolder, contact: String, onPage: (LegalPage) -> Unit) {
    val planner = app.planner
    val openPage by rememberUpdatedState(onPage)
    val writeTo by rememberUpdatedState(contact)
    // One content for both, so that what is typed in it is still there after the phone is turned.
    // Kept from in here: when the phone is turned a sheet goes before the screen does, and one kept from outside would be empty by then.
    val content = remember(app, typed) { movableContentOf { sheet: Sheet -> typed.SaveableStateProvider(IN_THE_SHEET) { SheetContent(app, sheet, writeTo) { openPage(it) } } } }
    // A dialog and a sheet each keep what they hold for themselves. What is typed belongs to neither.
    val registry = LocalSaveableStateRegistry.current
    val sheet = planner.sheet ?: return
    if (LocalFrame.current.wide) {
        Dialog(planner::closeSheet, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            val shape = RoundedCornerShape(Nocturne.Radius.card)
            // A dialog as large as the window does not see a tap beside its box as one outside of itself.
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { planner.closeSheet() } }.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.widthIn(max = 440.dp).pointerInput(Unit) { detectTapGestures { } }.clip(shape).background(Nocturne.panel).border(1.dp, Nocturne.hairline(), shape)) {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { content(sheet) }
                }
            }
        }
    } else {
        ModalBottomSheet(
            // Closed, or as high as what is in it: never half of it.
            onDismissRequest = planner::closeSheet, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)), sheetMaxWidth = 560.dp,
            shape = RoundedCornerShape(topStart = Nocturne.Radius.sheet, topEnd = Nocturne.Radius.sheet), containerColor = Nocturne.panel, contentColor = Nocturne.text,
            scrimColor = Nocturne.canvasDeep.copy(alpha = 0.66f), dragHandle = null, contentWindowInsets = { WindowInsets.navigationBars.only(WindowInsetsSides.Bottom) },
        ) { CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { content(sheet) } }
    }
}

@Composable
private fun SheetContent(app: AppModel<*>, sheet: Sheet, contact: String, onPage: (LegalPage) -> Unit) {
    val planner = app.planner
    when (sheet) {
        Sheet.Where -> WhereSheet(planner)
        Sheet.When -> WhenSheet(planner)
        Sheet.Reach -> ReachSheet(planner)
        Sheet.Mode -> ModeSheet(planner)
        Sheet.NewDay -> NewDaySheet(planner)
        // A link goes straight to the phone's own menu, so there is no sheet for one that is ready.
        Sheet.Share, Sheet.Sent -> ShareSheet(app)
        Sheet.SignIn -> SignInSheet(app)
        Sheet.TripName -> TripNameSheet(app, onTerms = { onPage(LegalPage.Terms) })
        Sheet.LastDay -> LastDaySheet(app)
        Sheet.Menu -> MenuScreen(app, onPage)
        Sheet.DeleteAccount -> DeleteAccountSheet(app)
        Sheet.LeaveTrip -> TripQuestion(
            // Nobody is on the map of a trip that is over, and nobody can join it any more.
            app, "Leave this trip?", if (app.trips.over) "Your name is deleted from the trip." else "Your name and place on the map are deleted. You can join again with the same link.",
            "Stay", "Leave the trip", TripModel::leave,
        )
        Sheet.EndTrip -> TripQuestion(
            app, "End the trip for everyone?", "The link stops working, and everyone's place on the map is deleted. This can't be undone.", "Keep the trip", "End it for everyone",
            TripModel::end,
        )
        Sheet.RemovePlan -> TripQuestion(app, "Take the day off for everyone?", null, "Keep it", "Take it off", TripModel::unsharePlan)
        Sheet.Person -> PersonSheet(app, contact)
        Sheet.Report -> ReportSheet(app, day = false, contact)
        Sheet.ReportDay -> ReportSheet(app, day = true, contact)
        Sheet.RemovePerson -> RemovePersonSheet(app)
    }
}

/** The heading with the X, what is asked, and under it the button that answers it. */
@Composable
fun SheetBody(title: String, onClose: () -> Unit, foot: (@Composable ColumnScope.() -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) {
    val side = 18.dp
    Column(Modifier.fillMaxWidth().semantics { paneTitle = title }) {
        Row(Modifier.padding(start = side, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Heading(title, Modifier.weight(1f).padding(vertical = 8.dp))
            Box(Modifier.size(Nocturne.hitTarget).clickable(role = Role.Button, onClick = onClose).semantics { contentDescription = "Close" }, contentAlignment = Alignment.Center) {
                OdyIcon(OdyIcons.close, Nocturne.textTertiary)
            }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = side, end = side, top = 4.dp, bottom = if (foot == null) 20.dp else 8.dp), content = body)
        if (foot != null) Column(Modifier.padding(start = side, end = side, top = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = foot)
    }
}

// region Where, when, how far, how

/** Another place for the same words. */
@Composable
private fun WhereSheet(planner: PlannerModel) = SheetBody(planner.whereTitle, planner::closeSheet) {
    val now = planner.place?.longName?.let { "Now: $it." } ?: "Now: where you are."
    val words = planner.wordsOnScreen.takeIf { planner.screen == Screen.Pick && it.isNotEmpty() }
    Sub(
        if (planner.choices != null) "There is more than one." else if (words == null) now else "$now I'll look for \"$words\" at the new place.", Modifier.padding(bottom = 14.dp),
    )
    WhereForm(planner)
}

/**
 * Always the clock of the place. Three answers are one tap. For any other day or time there are the
 * phone's own calendar and clock, and one button.
 */
@Composable
private fun WhenSheet(planner: PlannerModel) = SheetBody("When do you want to go?", planner::closeSheet) {
    val now = planner.localNow
    val format = planner.timeFormat
    val evening = now.thisEvening
    val morning = now.tomorrowMorning
    val at = (planner.`when` as? When.At)?.local
    val own = at != null && at != evening && at != morning
    var other by rememberSaveable { mutableStateOf(own) }
    var wrong by rememberSaveable { mutableStateOf<String?>(null) }

    fun choose(next: When) {
        if (!planner.setWhen(next)) wrong = "That time has passed. Choose a later one."
    }
    if (planner.zoneDiffers) {
        Sub("Times are ${planner.placeName?.let { "$it time" } ?: "the time there"}. It's ${now.clockText(format)} there now.", Modifier.padding(bottom = 12.dp))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OptionButton("Now", now.clockText(format), at == null && !other, onClick = { choose(When.Now) }, Modifier.fillMaxWidth())
        if (evening != null) OptionButton("This evening", evening.clockText(format), at == evening && !other, onClick = { choose(When.At(evening)) }, Modifier.fillMaxWidth())
        OptionButton("Tomorrow morning", morning.clockText(format), at == morning && !other, onClick = { choose(When.At(morning)) }, Modifier.fillMaxWidth())
        if (!other) OptionButton("Another day or time", "Choose from the calendar", false, onClick = { other = true }, Modifier.fillMaxWidth())
    }
    if (other) {
        val start = at?.takeIf { own } ?: now.anotherTime
        var date by rememberSaveable { mutableStateOf(start.dateKey) }
        var minutes by rememberSaveable { mutableIntStateOf(start.minutesOfDay) }
        OtherTime(
            date, minutes, planner.today, format,
            onDate = {
                date = it
                wrong = null
            },
            onMinutes = {
                minutes = it
                wrong = null
            },
        )
        wrong?.let { Wrong(it, Modifier.padding(top = 10.dp)) }
        OdyButton("Use this time", onClick = { choose(When.At(WallClock.at(date, minutes))) }, Modifier.fillMaxWidth().padding(top = 12.dp), glow = true)
    }
}

private enum class Picking { Day, Time }

/** Two cells that say what is chosen, each with Android's own way of choosing it behind it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OtherTime(date: String, minutes: Int, today: String, format: TimeFormat, onDate: (String) -> Unit, onMinutes: (Int) -> Unit) {
    var picking by rememberSaveable { mutableStateOf<Picking?>(null) }
    val fields = @Composable { modifier: Modifier ->
        Field("Day", CalendarDay.text(date), { picking = Picking.Day }, modifier)
        Field("Time", WallClock.at(date, minutes).clockText(format), { picking = Picking.Time }, modifier)
    }
    if (textBreaks().stacked) {
        Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { fields(Modifier.fillMaxWidth()) }
    } else {
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { fields(Modifier.weight(1f)) }
    }
    val close = { picking = null }
    when (picking) {
        // Planning ahead is a year at most: the hours of a place are not known for longer.
        Picking.Day -> DayPicker(date, today..CalendarDay.adding(365, today), onDate, onClose = close)
        Picking.Time -> {
            // The clock of the Menu, which need not be the one of the phone.
            val state = rememberTimePickerState(minutes / 60, minutes % 60, is24Hour = format == TimeFormat.H24)
            TimePickerDialog(
                onDismissRequest = close, title = { Text("Time", style = OdyType.h2, modifier = Modifier.padding(bottom = 16.dp)) },
                confirmButton = {
                    LinkButton("Choose this time", onClick = {
                        onMinutes(state.hour * 60 + state.minute)
                        close()
                    })
                },
                dismissButton = { LinkButton("Cancel", close, color = Nocturne.textTertiary) },
            ) { TimePicker(state) }
        }
        null -> {}
    }
}

/** Android's own calendar. Only these [days] can be chosen in it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayPicker(date: String, days: ClosedRange<String>, onDate: (String) -> Unit, onClose: () -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = millisOf(date),
        selectableDates = remember(days) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = dateOf(utcTimeMillis) in days
                override fun isSelectableYear(year: Int) = year in days.start.take(4).toInt()..days.endInclusive.take(4).toInt()
            }
        },
    )
    DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = {
            LinkButton("Choose this day", enabled = state.selectedDateMillis != null, onClick = {
                state.selectedDateMillis?.let { onDate(dateOf(it)) }
                onClose()
            })
        },
        dismissButton = { LinkButton("Cancel", onClose, color = Nocturne.textTertiary) },
    ) { DatePicker(state, Modifier.verticalScroll(rememberScrollState()), title = null) }
}

/** Until when a group trip goes on. Asked for when it starts, and when its host changes it. */
@Composable
internal fun LastDayField(date: String, days: ClosedRange<String>, onDate: (String) -> Unit, modifier: Modifier = Modifier) {
    var picking by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        Field("Last day", CalendarDay.text(date), { picking = true }, Modifier.fillMaxWidth())
        Small("Going for several days? Choose the last one. After it, nobody is shown on the map.", Modifier.padding(top = 6.dp))
    }
    if (picking) DayPicker(date, days, onDate, onClose = { picking = false })
}

private fun dateOf(utcMillis: Long): String = Instant.ofEpochMilli(utcMillis).atOffset(ZoneOffset.UTC).toLocalDate().toString()

private fun millisOf(date: String): Long = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

@Composable
private fun Field(name: String, value: String, onClick: () -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Small(name)
        OdyButton(value, onClick, Modifier.fillMaxWidth(), size = 16.0, label = "$name, $value")
    }
}

/**
 * How far, in minutes: people know how long they want to walk, not how many miles. One tap says both
 * the distance and how to get there, and looks for the same words again.
 */
@Composable
private fun ReachSheet(planner: PlannerModel) = SheetBody("How far can it be?", planner::closeSheet) {
    for (mode in TravelMode.entries) {
        Row(Modifier.padding(top = if (mode == TravelMode.Walk) 4.dp else 18.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OdyIcon(OdyIcons.of(mode), Nocturne.textTertiary, size = 16.dp)
            Text(mode.label, style = OdyType.body(14, FontWeight.Medium, Nocturne.textTertiary))
        }
        val reaches = Reach.all.filter { it.mode == mode }
        // Four beside each other, and two when the words are larger.
        for (row in reaches.chunked(if (textBreaks().large) 1 else if (textBreaks().stacked) 2 else 4)) {
            Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (reach in row) {
                    OptionButton(
                        "${reach.minutes} min", Format.distance(reach.meters, planner.units.distanceUnit), reach == planner.reach, onClick = { planner.setReach(reach) }, Modifier.weight(1f),
                        centred = true,
                    )
                }
            }
        }
    }
    if (planner.picks.isNotEmpty()) Small("${Format.yourPlaces(planner.picks.size, "stays", "stay")} in your day.", Modifier.padding(top = 6.dp))
}

/** On foot or by car, for the day on screen. It gets new times at once. */
@Composable
private fun ModeSheet(planner: PlannerModel) = SheetBody("How do you get around?", planner::closeSheet) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (mode in TravelMode.entries) {
            OptionButton(mode.label, null, planner.mode == mode, onClick = { planner.setDayMode(mode) }, Modifier.fillMaxWidth(), icon = OdyIcons.of(mode))
        }
    }
}

/** A day can only be in one area. What somebody picked is never thrown away without asking. */
@Composable
private fun NewDaySheet(planner: PlannerModel) {
    val there = planner.pendingPlace?.shortName
    val old = planner.place?.city?.trim()?.ifEmpty { null } ?: planner.placeName ?: "the first area"
    val picked = if (planner.picks.size == 1) "place" else "${planner.picks.size} places"
    val goes = "your $picked" + if (planner.day != null) " and your day in $old" else ""
    SheetBody(
        if (there != null) "Start a new day in $there?" else "Start a new day where you are?", planner::keepDay,
        foot = {
            OdyButton(if (there != null) "Start a new day in $there" else "Start a new day here", planner::startNewDay, Modifier.fillMaxWidth(), glow = true)
            OdyButton("Keep my day in $old", planner::keepDay, Modifier.fillMaxWidth(), plain = true)
        },
    ) {
        Sub("${if (there != null) "$there is" else "You are"} far from the $picked you picked in $old. A day can only be in one area, so a new day ${if (there != null) "there" else "here"} removes $goes.")
    }
}

// endregion

// region Questions that are asked once

/** Before something in a group trip that cannot be taken back, or that the others notice. */
@Composable
internal fun TripQuestion(app: AppModel<*>, title: String, text: String?, no: String, yes: String, run: suspend TripModel.() -> Unit) {
    val trips = app.trips
    ErrorOfItsOwn(trips)
    val go = rememberAction {
        trips.run()
        if (trips.error == null) app.planner.closeSheet()
    }
    SheetBody(title, app.planner::closeSheet, foot = { TwoAnswers(no, app.planner::closeSheet, yes, go, trips.busy) }) {
        if (text != null) Sub(text)
        trips.error?.let { Wrong("That didn't work. $it", Modifier.padding(top = 10.dp)) }
    }
}

/** "Change", beside the last day of a trip. Also once the trip is over: then a later day is what makes it go on. */
@Composable
private fun LastDaySheet(app: AppModel<*>) {
    val trips = app.trips
    val days = remember { trips.lastDays(trips.plan, trips.trip?.timeZone ?: trips.plan?.timeZone) }
    var day by rememberSaveable { mutableStateOf(trips.trip?.lastDay?.takeIf { it >= days.start } ?: days.start) }
    ErrorOfItsOwn(trips)
    val save = rememberAction {
        trips.changeLastDay(day)
        if (trips.error == null) app.planner.closeSheet()
    }
    SheetBody(
        "When does the trip end?", app.planner::closeSheet,
        foot = { OdyButton("Save", save, Modifier.fillMaxWidth(), glow = true, enabled = !trips.busy) },
    ) {
        LastDayField(day, days, onDate = { day = it })
        trips.error?.let { Wrong("That didn't work. $it", Modifier.padding(top = 10.dp)) }
    }
}

@Composable
private fun DeleteAccountSheet(app: AppModel<*>) {
    val planner = app.planner
    val trips = app.trips
    ErrorOfItsOwn(trips)
    val delete = rememberAction {
        trips.deleteAccount()
        if (trips.error == null) {
            planner.closeSheet()
            planner.tell(Message("Your account is deleted.", seconds = 6))
        }
    }
    SheetBody("Delete your account?", planner::closeSheet, foot = { TwoAnswers("Keep my account", planner::closeSheet, "Delete it", delete, trips.busy) }) {
        Sub("Your account and the trips you started are deleted at once, and you leave the trips you joined. This can't be undone.")
        if (planner.keptUntil != null) Sub("This also clears the day kept on this ${LocalPhone.current.word}.", Modifier.padding(top = 6.dp))
        trips.error?.let { Wrong("Your account is still there. $it", Modifier.padding(top = 10.dp)) }
    }
}

/** Neither glows: nobody should be led to the one that deletes something. It is amber, and says what it does. */
@Composable
private fun TwoAnswers(no: String, onNo: () -> Unit, yes: String, onYes: () -> Unit, busy: Boolean) {
    OdyButton(no, onNo, Modifier.fillMaxWidth())
    OdyButton(yes, onYes, Modifier.fillMaxWidth(), enabled = !busy, danger = true)
}

// endregion
