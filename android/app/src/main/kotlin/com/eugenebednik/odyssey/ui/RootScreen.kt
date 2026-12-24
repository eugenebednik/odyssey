package com.eugenebednik.odyssey.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.AppModel
import com.eugenebednik.odyssey.core.BarKind
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.MapScene
import com.eugenebednik.odyssey.core.PlanLinkModel
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.core.PressGuard
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Search
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.TripMember
import com.eugenebednik.odyssey.theme.LinkButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.Strip
import com.eugenebednik.odyssey.theme.textBreaks
import kotlinx.coroutines.launch

/**
 * All of Odyssey: which screen is up, in the one frame they share, with the choices and the texts over
 * it. The screens are the three steps of a day, a group trip, and a day somebody sent.
 */
@Composable
fun RootScreen(
    app: AppModel<*>,
    legal: LegalModel,
    page: LegalPage?,
    onPage: (LegalPage?) -> Unit,
    /** Asks the phone, if need be, and shows this person to the others in the trip. */
    onShareLocation: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Nocturne.canvasDeep)) {
        val frame = FrameLayout.of(maxWidth, maxHeight, textBreaks())
        CompositionLocalProvider(LocalFrame provides frame, LocalPresses provides remember { PressGuard(SystemClock::uptimeMillis) }) {
            BackHandler(enabled = page != null || app.canGoBack) { if (page != null) onPage(null) else app.back() }
            // What is typed in a sheet: the Terms are read from the name of a trip, and then it goes on.
            val typed = rememberSaveableStateHolder()
            // Until it is known whether there is a day to come back to, nothing: the question would flash up.
            if (app.planner.ready) {
                Screens(app, onPage, onShareLocation)
                if (page == null) SheetLayer(app, typed, legal.content.contactUrl, onPage)
                val isClosed = app.planner.sheet == null
                LaunchedEffect(isClosed) { if (isClosed) typed.removeState(IN_THE_SHEET) }
            }
            if (page != null) LegalPanelView(legal, page, onDone = { onPage(null) })
        }
    }
}

@Composable
private fun Screens(app: AppModel<*>, onPage: (LegalPage) -> Unit, onShareLocation: () -> Unit) {
    val planner = app.planner
    val trips = app.trips
    val links = app.links
    val camera = remember { MapCameraModel() }
    var look by remember { mutableStateOf<Look?>(null) }
    /** The stop of a sent day whose pin was pressed. */
    var pressed by remember(links.openId) { mutableStateOf<Look?>(null) }
    val scope = LocalAppScope.current

    // Left or ended: there is nothing on that screen any more, and what happened is in the message.
    val isOver = trips.viewing && !trips.isOnScreen && trips.joining == null && !trips.dead && !trips.opening && !trips.busy && trips.error == null
    LaunchedEffect(isOver) { if (isOver) trips.leaveView() }

    val view = when {
        links.openId != null -> linkView(app, pressed)
        trips.viewing && !isOver -> tripView(app, onShareLocation, onShow = { look = Look(it?.id, look?.times?.plus(1) ?: 0) }, onTerms = { onPage(LegalPage.Terms) })
        else -> plannerView(app, onPrivacy = { onPage(LegalPage.Privacy) })
    }
    val scene = lookedAt(app.mapScene(compact = !LocalFrame.current.wide), look.takeIf { trips.viewing })
    AppFrame(
        view.withMessage(app), scene, camera, planner.announcement,
        onPin = { id ->
            val stop = id.removePrefix("stop-").toIntOrNull()
            when {
                links.openId != null -> pressed = Look(id, pressed?.times?.plus(1) ?: 0)
                trips.viewing -> if (stop != null) scope.launch { trips.showStop(stop) }
                else -> press(planner, id)
            }
        },
        onPerson = { look = Look(it, look?.times?.plus(1) ?: 0) },
        looks = look?.times,
    )
}

/** Somebody pressed "Show", or something on the map. Counted, so that pressing it again moves the map again. */
internal data class Look(val id: String?, val times: Int)

/** The map looks at one person, or at everyone who is on it. */
private fun lookedAt(scene: MapScene?, look: Look?): MapScene? {
    if (scene == null || look == null) return scene
    val people = scene.people.map { it.id to it.at }
    // This person has no pin among the others, but a white dot.
    val at = if (look.id == null) people.map { it.second } + scene.marks.map { it.at } else listOfNotNull(people.firstOrNull { it.first == look.id }?.second ?: scene.marks.firstOrNull()?.at)
    return if (at.isEmpty()) scene else scene.copy(fit = at, focus = "person ${look.id} ${look.times}")
}

private fun press(planner: PlannerModel, id: String) {
    when (planner.screen) {
        Screen.Day -> planner.openStop(id)
        // A list that is about to be replaced cannot be opened, on the map as little as in the panel.
        Screen.Pick -> if (!planner.searching && planner.current?.state != Search.State.Empty) planner.openRow(id)
        Screen.Say -> planner.openRow(id)
        Screen.Where -> {}
    }
}

/** One message at a time, above the next thing to do; or by itself, where there is none. */
private fun FrameView.withMessage(app: AppModel<*>): FrameView {
    val message = app.message ?: return this
    val action = bar
    return copy(bar = {
        MessageStrip(app.planner, message)
        action?.invoke()
    })
}

// region The three steps

private fun plannerView(app: AppModel<*>, onPrivacy: () -> Unit): FrameView {
    val planner = app.planner
    // A trip goes on while somebody plans, and after Odyssey was closed. This is the way back to it.
    val strip: (@Composable () -> Unit)? = app.trips.running?.let {
        // Nobody is on somebody's map without reading so on every step.
        val where = if (app.trips.isOnMap && it.code == app.trips.trip?.code) "You're on the group's map" else "You're in a group trip"
        { Strip(AnnotatedString("$where: ${it.name}"), Modifier.padding(bottom = 12.dp)) { LinkButton("Open it", rememberAction { app.trips.open(it.code) }) } }
    }
    val top: @Composable () -> Unit = { StepBar(planner) }
    return when (planner.screen) {
        // It has a bar only once there is something to plan.
        Screen.Say -> FrameView("say", "Say it", PanelShape.Card, top = top, bar = if (planner.bar.kind == BarKind.None) null else pickBar(planner)) { SayScreen(planner, it, onPrivacy, strip) }
        Screen.Where -> FrameView("where", "Where should I look?", PanelShape.Card, top = top, bar = null) { WhereScreen(planner, it, onBack = { app.back() }) }
        // Each list is a screen of its own, with its own place to be scrolled to.
        Screen.Pick -> FrameView(
            "pick ${planner.current?.id ?: 0}", "Pick places", if (planner.pickIsShort) PanelShape.Content else PanelShape.Sheet, 0.67f to 0.69f, top, pickBar(planner),
            // While something new is looked for, that is said at the top.
            listKey = "pick ${planner.current?.id ?: 0} ${planner.searching}",
        ) { PickScreen(planner, it, strip) }
        Screen.Day -> FrameView(
            "day", "Your day", PanelShape.Sheet, 0.67f to 0.72f, top, dayBar(app),
            // A day that was worked out anew is read from its top.
            listKey = "day ${planner.plans}",
        ) { DayScreen(planner, it, strip) }
    }
}

// endregion

// region From a link

private fun linkView(app: AppModel<*>, pressed: Look?): FrameView {
    val links = app.links
    val menu = { app.planner.openSheet(Sheet.Menu) }
    fun message(key: String, title: String, text: String?, button: String?, run: @Composable () -> () -> Unit) =
        FrameView("link $key", title, PanelShape.Card, top = null, bar = null) { LinkMessage(it, title, text, button, run()) }
    return when (val state = links.state) {
        PlanLinkModel.State.Loading -> message("opening", "Opening the day", null, null) { {} }
        PlanLinkModel.State.Gone ->
            message("gone", "This link doesn't work any more", "Shared days are deleted after 30 days. Ask your friend to send it again.", ownDayText(app)) { links::close }
        is PlanLinkModel.State.Failed -> message("failed", "I couldn't open this day", state.text, "Try again") { rememberAction(links::retry) }
        is PlanLinkModel.State.Ready -> FrameView(
            "link ${state.link.id}", state.link.title, PanelShape.Sheet, 0.67f to 0.72f, top = { TripBar("Odyssey", onMyDay = null, menu) }, bar = planLinkBar(app),
        ) { PlanLinkView(app, state.link, it, pressed) }
    }
}

private fun tripView(app: AppModel<*>, onShareLocation: () -> Unit, onShow: (TripMember?) -> Unit, onTerms: () -> Unit): FrameView {
    val trips = app.trips
    val planner = app.planner
    fun message(key: String, title: String, text: String?, button: String?, run: @Composable () -> () -> Unit) =
        FrameView("trip $key", title, PanelShape.Card, top = null, bar = null) { LinkMessage(it, title, text, button, run()) }
    // What was asked for comes first: an invite is never hidden by the trip this person is in.
    val trip = trips.trip?.takeIf { trips.isOnScreen }
    val code = trips.joining
    val error = trips.error
    return when {
        trips.opening -> message("opening", "Opening the trip", null, null) { {} }
        code != null -> FrameView("invite $code", "A friend invited you to a group trip", PanelShape.Card, top = null, bar = null) { InviteScreen(trips, code, it, onTerms) }
        trips.dead && trips.removed -> message("removed", "You're not in this trip any more", "Your name and your place on the map are deleted.", OWN_DAY) { trips::leaveView }
        trips.dead -> if (trips.ended) {
            message(
                "ended", if (trips.endedByHost) "The host ended this trip" else "This trip has ended", "Everyone's place on the map is deleted, and the link doesn't work any more.", OWN_DAY,
            ) { trips::leaveView }
        } else {
            message("dead", "This invite doesn't work any more", "The trip has ended, or part of the link is missing. Ask your friend to send it again.", OWN_DAY) { trips::leaveView }
        }
        trip != null -> FrameView(
            "trip ${trip.code}", "Group trip: ${trip.name}", PanelShape.Sheet, 0.62f to 0.66f,
            top = {
                TripBar(
                    trip.name,
                    onMyDay = if (planner.hasOwnDay) ({
                        trips.leaveView()
                        if (planner.day != null && planner.screen != Screen.Day) planner.goTo(Screen.Day)
                    }) else null,
                    onMenu = { planner.openSheet(Sheet.Menu) },
                )
            },
            bar = tripBar(app),
        ) { TripScreen(app, it, onShareLocation, onShow) }
        error != null -> message("failed", "I couldn't open this trip", error, "Try again") { rememberAction(trips::retry) }
        else -> message("opening", "Opening the trip", null, null) { {} }
    }
}

// endregion
