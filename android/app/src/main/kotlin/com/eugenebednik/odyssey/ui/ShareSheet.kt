package com.eugenebednik.odyssey.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.R
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.DayWork
import com.eugenebednik.odyssey.core.Message
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.theme.Divider
import com.eugenebednik.odyssey.theme.ListRow
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyButton
import com.eugenebednik.odyssey.theme.OdyIcons
import com.eugenebednik.odyssey.theme.OdyTextField
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.Small
import com.eugenebednik.odyssey.theme.Sub
import com.eugenebednik.odyssey.theme.Wrong
import com.eugenebednik.odyssey.theme.besideText

/**
 * What can become of the day: a link, a group trip, a file. The link goes to the phone's own menu
 * and the file to a folder of their choice, so each is one tap here.
 */
@Composable
fun ShareSheet(app: AppModel<*>) {
    val planner = app.planner
    val trips = app.trips
    // A change made a moment ago is still being worked out: what would be sent is the day before it.
    val waits = planner.dayWork != DayWork.None
    var asked by rememberSaveable { mutableStateOf(false) }
    var wrong by rememberSaveable { mutableStateOf<String?>(null) }
    // The strip would say it under this sheet, where nobody can press "Try again".
    val message = planner.message
    LaunchedEffect(message) {
        if (!asked || message?.retry == null) return@LaunchedEffect
        wrong = message.text
        planner.dismissMessage()
    }
    fun ask(work: () -> Unit) {
        asked = true
        wrong = null
        work()
    }
    SheetBody("Share this day", planner::closeSheet) {
        Sub("A link shows the stops and times for 30 days. It never shows where you start.")
        wrong?.let { Wrong(it, Modifier.padding(top = 8.dp)) }
        OdyButton(
            if (waits) "Working out the new times" else if (planner.linking) "Making the link" else "Send a link", onClick = { ask(planner::makeLink) },
            Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp), glow = true, icon = OdyIcons.link, enabled = !waits && !planner.linking,
        )
        // Whoever has started a trip goes together already. A day long before or after that trip has nothing to do with it.
        val date = planner.day?.response?.date
        val hosted = trips.hosted?.takeUnless { date != null && planner.groupPlan?.takes(date) == false }
        val goesOn = date?.let(trips::goesOnWith)
        if (hosted != null) {
            val open = rememberAction { trips.open(hosted.code) }
            ListRow("Open your group trip", detail = hosted.name, icon = OdyIcons.group, onClick = {
                planner.closeSheet()
                open()
            })
        } else {
            if (goesOn != null) {
                val send = rememberAction {
                    wrong = null
                    val here = planner.sheet
                    if (!app.sendDay(goesOn.code)) return@rememberAction
                    val error = trips.error
                    trips.dismissError()
                    when {
                        // Closed meanwhile: then the strip says how it went.
                        planner.sheet != here -> error?.let { planner.tell(Message(it, seconds = 10)) }
                        error == null -> planner.closeSheet()
                        else -> wrong = "That didn't work. $error"
                    }
                }
                ListRow(
                    "Send it to ${goesOn.name}", onClick = send, icon = OdyIcons.group, enabled = !waits && !app.sendingDay,
                    detail = if (app.sendingDay) "$SENDING_DAY." else "The trip goes on with the same people.",
                )
                Divider()
            }
            ListRow(
                "Go together as a group", onClick = { planner.openSheet(if (trips.isSignedIn) Sheet.TripName else Sheet.SignIn) }, icon = OdyIcons.group, enabled = !waits && !app.sendingDay,
                detail = if (goesOn != null) "Starts a new trip with a new link." else "Everyone sees this day and, if they want, each other on the map." + if (trips.isSignedIn) "" else " You sign in, they don't.",
            )
        }
        Divider()
        ListRow(
            "Save as PDF", onClick = { ask(planner::savePdf) }, icon = OdyIcons.file, enabled = !waits && !planner.exporting,
            detail = if (planner.exporting) "Making it. This takes a few seconds." else "To print, or to read without a signal.",
        )
    }
}

/**
 * "Go together as a group", signed out. Once it is known who this is, the next question comes by
 * itself: what the trip is called.
 */
@Composable
fun SignInSheet(app: AppModel<*>) {
    val planner = app.planner
    LaunchedEffect(app.trips.isSignedIn) { if (app.trips.isSignedIn) planner.openSheet(Sheet.TripName) }
    SheetBody("Sign in to start the trip", planner::closeSheet) {
        Sub("Only the person who starts a trip signs in. Your day stays right here.")
        SignInButton(app, Modifier.padding(top = 14.dp, bottom = 10.dp))
        Small("I keep your name and email for the account.")
    }
}

/** The one way to sign in on Android: Google, whose account the phone has already. */
@Composable
fun SignInButton(app: AppModel<*>, modifier: Modifier = Modifier) {
    val phone = LocalPhone.current
    // What a failed attempt said earlier is old by now.
    DisposableEffect(Unit) {
        app.trips.dismissError()
        onDispose { app.trips.dismissError() }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        GoogleButton(enabled = !app.trips.busy, onClick = phone::signInWithGoogle)
        (phone.signInProblem ?: app.trips.error)?.let { Wrong(it) }
        // The iPhone and the website have a second way in, and its trips are found there.
        Small("Signed up with Apple? Use the website for those trips.")
    }
}

/** What Google asks for on a dark page. */
@Composable
private fun GoogleButton(enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(Nocturne.Radius.button)
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
            .clip(shape)
            .background(GOOGLE_FILL)
            .border(1.dp, GOOGLE_LINE, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 50.dp)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        // Google's mark, unaltered, as their branding requires.
        Image(painterResource(R.drawable.ic_google_mark), contentDescription = null, modifier = Modifier.size(18.dp.besideText()))
        Text("Sign in with Google", style = OdyType.body(15.5, FontWeight.Medium, GOOGLE_TEXT), textAlign = TextAlign.Center)
    }
}

private val GOOGLE_FILL = Color(0xFF131314)
private val GOOGLE_LINE = Color(0xFF8E918F)
private val GOOGLE_TEXT = Color(0xFFE3E3E3)

/**
 * The last question before a group trip: what it is called, and how long it goes on. Both are filled in,
 * so one tap is enough for an outing of one day. An emptied name means the one that was suggested.
 */
@Composable
fun TripNameSheet(app: AppModel<*>, onTerms: () -> Unit) {
    val planner = app.planner
    val trips = app.trips
    val start = remember { app.dayToSend }
    val suggested = start?.title.orEmpty().take(LONGEST_NAME).ifBlank { "Our day" }
    val name = rememberTextFieldState(suggested)
    val days = remember { trips.lastDays(start?.plan) }
    var lastDay by rememberSaveable { mutableStateOf(days.start) }
    // It ran out, or somebody signed out: without an account there is no trip to start.
    LaunchedEffect(trips.isSignedIn) { if (!trips.isSignedIn) planner.openSheet(Sheet.SignIn) }
    DisposableEffect(Unit) {
        trips.dismissError()
        onDispose { trips.dismissError() }
    }
    val go = rememberAction {
        if (app.startTrip(name.text.trim().toString().ifEmpty { suggested }, lastDay)) {
            app.links.close()
            planner.closeSheet()
        }
    }
    SheetBody(
        "What should we call the trip?", planner::closeSheet,
        foot = {
            OdyButton(if (app.sendingDay) "Starting the trip" else "Agree and start the trip", go, Modifier.fillMaxWidth(), glow = true, enabled = !app.sendingDay)
            AgreeLine("starting it", onTerms)
        },
    ) {
        Sub("Your friends see this name.", Modifier.padding(bottom = 10.dp))
        OdyTextField(
            name, placeholder = suggested, label = "Name of the trip", imeAction = ImeAction.Go, capitalization = KeyboardCapitalization.Sentences, autoCorrect = true, maxLength = LONGEST_NAME,
            selectOnFocus = true, onSubmit = go,
        )
        LastDayField(lastDay, days, onDate = { lastDay = it }, Modifier.padding(top = 14.dp))
        trips.error?.let { Wrong("I couldn't start the trip. $it", Modifier.padding(top = 8.dp)) }
    }
}

/** While the day is on its way to the group, or waits for the clock at its place. */
internal const val SENDING_DAY = "Sending the new day"

/** The longest name the API takes. */
private const val LONGEST_NAME = 60
