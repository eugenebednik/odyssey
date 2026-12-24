package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.CalendarDay
import com.eugenebednik.odyssey.core.Format
import com.eugenebednik.odyssey.core.Message
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.TemperatureUnit
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.Trip
import com.eugenebednik.odyssey.core.UnitSystem
import com.eugenebednik.odyssey.theme.Divider
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.ListRow
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.TwoWay
import java.time.Instant
import java.time.ZoneId

/** Everything that is needed once or never, so that it is on no other screen. */
@Composable
fun MenuScreen(app: AppModel<*>, onPage: (LegalPage) -> Unit) {
    val planner = app.planner
    val trips = app.trips
    SheetBody("Menu", planner::closeSheet) {
        Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
            // Not the one that is on screen under the menu: its line would lead nowhere.
            val others = trips.trips.filterNot { trips.viewing && it.code == trips.trip?.code }
            // The one opened last, while nothing more than its name is known.
            val opened = trips.opened?.takeIf { last -> !trips.viewing && trips.trips.none { it.code == last.code } }
            val left = trips.left?.takeIf { gone -> trips.trips.none { it.code == gone.code } }
            if (others.isNotEmpty() || opened != null || left != null) {
                Group("Your group trips") {
                    for (trip in others) {
                        TripLine(app, trip.code, trip.name, if (trips.isOver(trip)) "Over" else "${Format.plural(trip.members.size, "person", "people")}${untilText(trip)}")
                    }
                    if (opened != null) TripLine(app, opened.code, opened.name, null)
                    if (left != null) TripLine(app, left.code, left.name, "You left this trip. You can join again.")
                }
            }
            if (planner.keptUntil != null) Group("Your day") { KeptLine(planner) }
            Account(app)
            Group("Units and clock") {
                Setting("Distance") { TwoWay(UnitSystem.entries.sortedByDescending { it == UnitSystem.Imperial }.map { it to it.label }, planner.units, planner::setUnits) }
                Setting("Temperature") {
                    TwoWay(TemperatureUnit.entries.sortedByDescending { it == TemperatureUnit.Fahrenheit }.map { it to it.label }, planner.temperatureUnit, planner::setTemperatureUnit)
                }
                Setting("Clock") { TwoWay(TimeFormat.entries.sortedByDescending { it == TimeFormat.H12 }.map { it to it.label }, planner.timeFormat, planner::setTimeFormat) }
            }
            Group("About Odyssey") {
                for ((index, page) in LegalPage.entries.withIndex()) {
                    if (index > 0) Divider()
                    ListRow(page.title, onClick = { onPage(page) })
                }
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(title, style = OdyType.body(14, FontWeight.Medium, Nocturne.accentText), modifier = Modifier.padding(bottom = 4.dp).semantics { heading() })
        content()
    }
}

@Composable
private fun TripLine(app: AppModel<*>, code: String, name: String, detail: String?) {
    val open = rememberAction { app.trips.open(code) }
    ListRow(name, detail = detail, icon = OdyIcons.group, onClick = {
        app.planner.closeSheet()
        app.links.close()
        open()
    })
}

/** The last day is a date at the place. A trip without one goes on until it is deleted. */
private fun untilText(trip: Trip): String {
    val day = trip.lastDay ?: runCatching { Instant.parse(trip.expiresAt) }.getOrNull()?.atZone(ZoneId.systemDefault())?.toLocalDate()?.toString()
    return day?.let { ", until ${CalendarDay.monthDay(it)}" }.orEmpty()
}

@Composable
private fun Account(app: AppModel<*>) {
    val planner = app.planner
    val trips = app.trips
    val account = trips.account
    val word = LocalPhone.current.word
    if (!trips.isSignedIn) {
        Group("Sign in") {
            Sub("Only needed to start a group trip.", Modifier.padding(bottom = 10.dp))
            SignInButton(app)
        }
        return
    }
    Group("Your account") {
        // "google", or "apple" of whoever signed in before Android had one way only. Whose sign-in it is
        // may not be known yet, without a connection; it can be ended all the same.
        Sub(if (account == null) "You are signed in." else "${account.displayName}, signed in with ${account.provider.replaceFirstChar(Char::uppercase)}")
        LinkButton("Sign out", onClick = {
            val inTrip = trips.trip != null
            trips.signOut()
            planner.tell(Message(if (inTrip) "You are signed out. Your group trip is closed on this $word." else "You are signed out.", seconds = 6))
        })
        // Somebody else may have this phone next.
        if (planner.keptUntil != null) Small("This also clears the day kept on this $word.")
        if (account != null) LinkButton("Delete my account", onClick = { planner.openSheet(Sheet.DeleteAccount) })
    }
}

@Composable
private fun Setting(name: String, choice: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = OdyType.body(15), modifier = Modifier.weight(1f))
        choice()
    }
}
