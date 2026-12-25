package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.core.reasonsFor
import com.eugenebednik.odyssey.core.reported
import com.eugenebednik.odyssey.theme.LinkedText
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OptionButton
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.Wrong

/**
 * One person in a group trip, and what can be done when they should not be there. Every line says what
 * it does before it is pressed. [contact] is where to write to us.
 */
@Composable
internal fun PersonSheet(app: AppModel<*>, contact: String) {
    val planner = app.planner
    val trips = app.trips
    val phone = LocalPhone.current
    ErrorOfItsOwn(trips)
    val person = app.person
    CloseWhen(app, gone = person == null)
    if (person == null) return
    val name = person.displayName
    val isHosted = trips.trip?.youAreHost == true
    val reports = reported(person.reports)
    SheetBody(name, planner::closeSheet) {
        if (reports != null) Sub("Reported: $reports.", Modifier.padding(bottom = 10.dp), color = Nocturne.warning)
        WhatWentWrong(trips)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isHosted) Does(trips, "Remove $name from the trip", "$name is out at once, and the link lets nobody new in.") { planner.openSheet(Sheet.RemovePerson) }
            if (reports != null) Does(trips, "Keep $name in the trip", "Everything is fine. The report is deleted.", thenClose(app) { dismissReports(person) })
            if (trips.canReport(person)) {
                Does(trips, "Report $name", "${trips.host?.displayName ?: "Whoever"} started the trip and reads it. $name isn't told.") { planner.openSheet(Sheet.Report) }
            }
            if (person.blocked) Does(trips, "Unblock $name", "You see each other on the map again.", thenClose(app) { setBlocked(person, false) })
            else Does(trips, "Block $name", "You don't see each other on the map any more. $name isn't told.", thenClose(app) { setBlocked(person, true) })
            // They would be the one to read a report.
            if (person.isHost) Does(trips, "Something wrong with $name?", "$name started the trip and would read a report. Write to us instead.") { phone.openPage(contact) }
        }
    }
}

/** Reporting a person, or the [day], to whoever started the trip. One tap sends it. */
@Composable
internal fun ReportSheet(app: AppModel<*>, day: Boolean, contact: String) {
    val trips = app.trips
    val phone = LocalPhone.current
    ErrorOfItsOwn(trips)
    // Also once they have left: then the answer says so.
    val member = remember { app.person.takeUnless { day } }
    CloseWhen(app, gone = trips.trip == null || (!day && member == null))
    SheetBody(if (day) "What is wrong with this day?" else "What is wrong with ${member?.displayName}?", app.planner::closeSheet) {
        Sub("${trips.host?.displayName ?: "Whoever started the trip"} sees this, but not who sent it.", Modifier.padding(bottom = 10.dp))
        WhatWentWrong(trips)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (reason in reasonsFor(day)) Does(trips, reason.label, null, thenClose(app) { report(member, reason) })
        }
        LinkedText("Is it serious? ", "Write to us", " as well.", onClick = { phone.openPage(contact) }, Modifier.padding(top = 14.dp))
    }
}

/** "Remove Kim from the trip?" */
@Composable
internal fun RemovePersonSheet(app: AppModel<*>) {
    val person = app.person
    CloseWhen(app, gone = person == null)
    val name = person?.displayName ?: return
    TripQuestion(
        app, "Remove $name from the trip?", "$name's name and place on the map are deleted. The link lets nobody new in until you open it again.", "Keep $name", "Remove $name",
    ) { removeMember(person) }
}

/** Under the button that is the yes to it: no box to tick, so nothing to miss. [by] is "joining" or "starting it". */
@Composable
internal fun AgreeLine(by: String, onTerms: () -> Unit, modifier: Modifier = Modifier) =
    LinkedText("By $by you agree to the ", "Terms", ": be kind, and use a name the others know.", onTerms, modifier.fillMaxWidth(), align = TextAlign.Center)

/** What went wrong here is said here, and nowhere else. */
@Composable
internal fun ErrorOfItsOwn(trips: TripModel) = DisposableEffect(Unit) {
    trips.dismissError()
    onDispose { trips.dismissError() }
}

@Composable
private fun WhatWentWrong(trips: TripModel) {
    trips.error?.let { Wrong("That didn't work. $it", Modifier.padding(bottom = 10.dp)) }
}

/** What the sheet is about is not there any more: they have left, or this person has. */
@Composable
private fun CloseWhen(app: AppModel<*>, gone: Boolean) = LaunchedEffect(gone) { if (gone) app.planner.closeSheet() }

/** What can be done, and [detail] what comes of it. It waits while something is on its way. */
@Composable
private fun Does(trips: TripModel, what: String, detail: String?, onClick: () -> Unit) =
    OptionButton(what, detail, chosen = null, onClick, Modifier.fillMaxWidth(), enabled = !trips.busy)

/** The sheet goes when it worked. */
@Composable
private fun thenClose(app: AppModel<*>, work: suspend TripModel.() -> Boolean): () -> Unit = rememberAction { if (!app.trips.busy && app.trips.work()) app.planner.closeSheet() }
