package com.eugenebednik.odyssey.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eugenebednik.odyssey.R
import com.eugenebednik.odyssey.core.LeftTrip
import com.eugenebednik.odyssey.core.SharedPlan
import com.eugenebednik.odyssey.core.Trip
import com.eugenebednik.odyssey.core.TripMember
import com.eugenebednik.odyssey.core.TripModel
import com.eugenebednik.odyssey.services.hasLocationPermission
import com.eugenebednik.odyssey.theme.GhostButton
import com.eugenebednik.odyssey.theme.GlowButton
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyTextField
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.SecondaryButton
import com.eugenebednik.odyssey.theme.glow
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.ceil
import kotlinx.coroutines.launch

/**
 * Group trips on the phone, in a sheet of their own.
 *
 * On the iPhone this used to sit at the bottom of the idle sheet, which is a fixed height: on
 * most phones it was cut off at the sign-in note, and the invite form, the sharing switch and
 * "End trip" were never on screen at all. Its own sheet scrolls, rises above the keyboard, and
 * has room for one step at a time: sign in, start or join, invite, put yourself on the map.
 * The host wraps this in that scrolling sheet; nothing here scrolls by itself.
 *
 * Same order as the web panel, because it is the same job. The one thing that cannot be undone
 * is kept apart at the bottom, and it asks first.
 *
 * Android signs in with Google only, so [onSignIn] takes no choice: the host runs Credential
 * Manager and hands the token to [TripModel.signIn].
 */
@Composable
fun GroupTripView(
    trips: TripModel,
    onSignIn: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = LocalAppScope.current
    var asking by rememberSaveable { mutableStateOf<TripQuestion?>(null) }
    val tripName = rememberTextFieldState()
    val joinName = rememberTextFieldState()
    val rejoinName = rememberTextFieldState()

    Column(
        modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(trips, onDone, onDeleteAccount = { asking = TripQuestion.DeleteAccount })

        // An ended trip is news, not a warning: the accent as a line, never the amber an error
        // wears, and it stays until it is dismissed because it is read after the map has
        // emptied rather than before.
        trips.notice?.let { notice -> NoticeBanner(notice, onDismiss = trips::dismissNotice) }

        trips.error?.let { error -> Problem(error, sharingBlocked = trips.sharingBlocked) }

        // Offered before anything else when there is no trip open: somebody who just left is
        // the likeliest person to want back in, and without this the only way back is whoever
        // still has the link.
        val left = trips.left
        if (trips.trip == null && trips.joiningCode == null && left != null) {
            Rejoin(trips, left, rejoinName)
        }

        val code = trips.joiningCode
        val trip = trips.trip
        when {
            code != null && trip == null -> Joining(trips, code, joinName, onDone)
            trip != null -> Live(trips, trip, onAsk = { asking = it })
            trips.account != null -> Creating(trips, tripName)
            else -> SignedOut(trips, onSignIn)
        }
    }

    asking?.let { question ->
        ConfirmDialog(
            question,
            onConfirm = {
                asking = null
                scope.launch {
                    when (question) {
                        TripQuestion.End -> trips.end()
                        TripQuestion.Leave -> trips.leave()
                        TripQuestion.RemovePlan -> trips.unsharePlan()
                        TripQuestion.DeleteAccount -> trips.deleteAccount()
                    }
                }
            },
            onDismiss = { asking = null },
        )
    }
}

/**
 * Everything here that destroys something asks first, in a dialog that says what is about to go
 * and cannot be brushed through by a second tap that was meant for something else.
 */
private enum class TripQuestion(val title: String, val action: String, val message: String) {
    End(
        "End this trip for everyone?",
        "End trip",
        "This deletes the trip, everyone in it and their positions, and tells them it has ended. It cannot be undone.",
    ),
    Leave(
        "Leave this trip?",
        "Leave trip",
        "Your pin and your name go. The trip carries on without you, and you can rejoin from this phone.",
    ),
    RemovePlan(
        "Take the plan off this trip?",
        "Take plan off",
        "Nobody in the trip sees it any more. You can add a plan again at any time.",
    ),
    DeleteAccount(
        "Delete your Odyssey account?",
        "Delete account",
        "This deletes your account, the trips you started with everyone in them, and the plans you kept. It cannot be undone.",
    ),
}

// region Header

@Composable
private fun Header(trips: TripModel, onDone: () -> Unit, onDeleteAccount: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "Group trip",
            style = OdyType.body(17, FontWeight.Medium),
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        // Account things live up here, as far as they can be from "End trip": one forgets this
        // phone, the other deletes a trip for everyone.
        trips.account?.let { account -> AccountMenu(account.displayName, trips, onDeleteAccount) }
        // While an invite is open its own "Not now" is the way out: two buttons that both close
        // the sheet, one keeping the invite and one dropping it, is one too many.
        if (trips.joiningCode == null || trips.trip != null) {
            GhostButton("Done", onDone, Modifier.defaultMinSize(minWidth = Nocturne.hitTarget))
        }
    }
}

@Composable
private fun AccountMenu(name: String, trips: TripModel, onDeleteAccount: () -> Unit) {
    val scope = LocalAppScope.current
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier
                .size(Nocturne.hitTarget)
                .clip(CircleShape)
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = "Account, signed in as $name" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.AccountCircle,
                contentDescription = null,
                tint = Nocturne.textTertiary,
                modifier = Modifier.size(22.dp),
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(Nocturne.Radius.row),
            containerColor = Nocturne.panel,
            border = BorderStroke(1.dp, Nocturne.hairline(0.16f)),
        ) {
            // The menu's section title on the iPhone: whose account this is.
            Text(
                name,
                style = OdyType.body(12, color = Nocturne.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            DropdownMenuItem(
                text = { Text("Sign out", style = OdyType.body(14)) },
                onClick = {
                    open = false
                    scope.launch { trips.signOut() }
                },
            )
            DropdownMenuItem(
                text = { Text("Delete account…", style = OdyType.body(14, color = Nocturne.warning)) },
                onClick = {
                    open = false
                    onDeleteAccount()
                },
            )
        }
    }
}

@Composable
private fun NoticeBanner(text: String, onDismiss: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Nocturne.accent(0.40f), RoundedCornerShape(10.dp))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Read out as soon as it appears, like the announcement the iPhone posts.
        Text(
            text,
            style = OdyType.body(13, color = Nocturne.accentText),
            modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        GhostButton("Dismiss", onDismiss, color = Nocturne.textTertiary)
    }
}

@Composable
private fun Problem(text: String, sharingBlocked: Boolean) {
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Nocturne.warning.copy(alpha = 0.40f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text,
            style = OdyType.body(13, color = Nocturne.warning),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        // Location refused is fixed in one place only, so the way there is right here.
        if (sharingBlocked) {
            GhostButton(
                "Open Settings",
                onClick = { openAppSettings(context) },
                color = Nocturne.warning,
                modifier = Modifier.offset(x = (-6).dp),
            )
        }
    }
}

// endregion

// region A link was opened

@Composable
private fun Joining(trips: TripModel, code: String, joinName: TextFieldState, onDone: () -> Unit) {
    val scope = LocalAppScope.current
    val name = joinName.text.toString().trim()
    val join = {
        if (name.isNotEmpty()) scope.launch { trips.join(code, name) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("You’re invited to a trip", style = OdyType.body(15, FontWeight.Medium))
            Text(
                "Say what to call you. The others see this name next to your pin.",
                style = OdyType.body(13, color = Nocturne.muted),
            )
        }

        OdyTextField(
            joinName,
            placeholder = "Your name",
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Go,
            onSubmit = { join() },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "Your name"
                    contentType = ContentType.PersonFirstName
                },
        )

        GlowButton(
            if (trips.busy) "Joining…" else "Join trip",
            onClick = { join() },
            enabled = !trips.busy && name.isNotEmpty(),
            fillWidth = true,
        )

        GhostButton(
            "Not now",
            onClick = {
                trips.cancelJoining()
                onDone()
            },
            color = Nocturne.textTertiary,
            modifier = Modifier.fillMaxWidth(),
        )

        TripNote("Joining shares nothing. Putting yourself on the map is a separate switch.")
    }
}

// endregion

// region In a trip

@Composable
private fun Live(trips: TripModel, trip: Trip, onAsk: (TripQuestion) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row {
            Text(
                trip.name,
                style = OdyType.body(15, FontWeight.Medium),
                modifier = Modifier
                    .weight(1f)
                    .alignByBaseline(),
            )
            Spacer(Modifier.width(8.dp))
            MonoLabel(expiry(trip), Modifier.alignByBaseline())
        }

        InviteCard(trip)

        TripNote("Anyone with the link can join and see the map until the trip ends.")

        TripShareToggle(trips)

        // What the group agreed to do, if anyone has said. Above the roster because the plan is
        // the reason to open the panel; the roster is who is coming.
        trip.sharedPlan?.let { shared -> SharedPlanCard(shared, onRemove = { onAsk(TripQuestion.RemovePlan) }) }

        Roster(trips, trip)

        val host = trip.youAreHost
        Box(
            Modifier
                .fillMaxWidth()
                .topHairline()
                .padding(top = 4.dp)
                .defaultMinSize(minHeight = Nocturne.hitTarget)
                .alpha(if (trips.busy) 0.45f else 1f)
                .clickable(enabled = !trips.busy, role = Role.Button) {
                    onAsk(if (host) TripQuestion.End else TripQuestion.Leave)
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(if (host) "End trip for everyone" else "Leave trip", style = OdyType.body(14, color = Nocturne.warning))
        }
    }
}

/**
 * Inviting is the first thing a new trip needs, so it is the one glowing button. The code is
 * what gets read aloud; the link is what gets sent. On a narrow phone with large text the
 * button drops below the code rather than squeezing it.
 */
@Composable
private fun InviteCard(trip: Trip) {
    val context = LocalContext.current
    FlowRow(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Nocturne.hairline(0.12f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .padding(end = 12.dp)
                .semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            MonoLabel("Invite code")
            SelectionContainer {
                Text(trip.code, style = OdyType.mono(Nocturne.accentText, size = 16, tracking = 0.16), maxLines = 1)
            }
        }
        if (trip.shareUrl.isNotBlank()) {
            GlowButton(
                "Share invite",
                onClick = { shareInvite(context, trip.shareUrl) },
                icon = Icons.Outlined.Share,
            )
        }
    }
}

@Composable
private fun SharedPlanCard(shared: SharedPlan, onRemove: () -> Unit) {
    val stops = shared.plan.stops
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Nocturne.accent(0.28f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.padding(end = 6.dp)) {
            Text(
                shared.title,
                style = OdyType.body(13, FontWeight.Medium, Nocturne.accentText),
                modifier = Modifier
                    .weight(1f)
                    .alignByBaseline(),
            )
            Spacer(Modifier.width(8.dp))
            MonoLabel("${stops.size} ${if (stops.size == 1) "stop" else "stops"}", Modifier.alignByBaseline())
        }
        stops.forEachIndexed { index, stop ->
            Row(
                Modifier.padding(end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MonoLabel((index + 1).toString().padStart(2, '0'))
                Text(
                    stop.name,
                    style = OdyType.body(13, color = Nocturne.textSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Added by ${shared.setBy}",
                style = OdyType.body(12, color = Nocturne.muted),
                modifier = Modifier.weight(1f),
            )
            GhostButton("Take off trip", onRemove, color = Nocturne.textTertiary)
        }
    }
}

@Composable
private fun Roster(trips: TripModel, trip: Trip) {
    Column {
        Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MonoLabel("Who’s here", Modifier.weight(1f))
            MonoLabel("${trips.pins.size} of ${trips.members.size} on the map")
        }
        ordered(trip).forEach { member -> MemberRow(member) }
    }
}

@Composable
private fun MemberRow(member: TripMember) {
    val placed = member.position != null
    Row(
        Modifier
            .fillMaxWidth()
            .topHairline()
            .defaultMinSize(minHeight = 40.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                member.displayName,
                style = body(13.5f, color = if (placed) Nocturne.text else Nocturne.textTertiary),
                modifier = Modifier.weight(1f, fill = false),
            )
            when {
                member.isYou -> MonoLabel("you")
                member.isHost -> MonoLabel("host")
            }
        }
        MonoLabel(member.status, color = if (placed) Nocturne.accent else Nocturne.mutedDim)
    }
}

// endregion

// region Signed in, no trip

/** The way back into a trip this device left. */
@Composable
private fun Rejoin(trips: TripModel, left: LeftTrip, rejoinName: TextFieldState) {
    val scope = LocalAppScope.current
    // A guest has no account to take a name from, so they give one again.
    val needsName = trips.account == null
    val name = trips.account?.displayName ?: rejoinName.text.toString().trim()
    val rejoin = {
        if (name.isNotEmpty()) scope.launch { trips.rejoin(name) }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Nocturne.accent(0.28f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("You left ${left.name}", style = OdyType.body(14, FontWeight.Medium))
            Text("It is still running. You can go back in.", style = body(12.5f, color = Nocturne.muted))
        }
        if (needsName) {
            OdyTextField(
                rejoinName,
                placeholder = "Your name",
            capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Go,
                onSubmit = { rejoin() },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = "Your name"
                        contentType = ContentType.PersonFirstName
                    },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SecondaryButton(
                "Rejoin",
                onClick = { rejoin() },
                enabled = !trips.busy && name.isNotEmpty(),
                fillWidth = true,
                modifier = Modifier.weight(1f),
            )
            GhostButton("Forget it", trips::forgetLeftTrip, color = Nocturne.textTertiary)
        }
    }
}

@Composable
private fun Creating(trips: TripModel, tripName: TextFieldState) {
    val scope = LocalAppScope.current
    val name = tripName.text.toString().trim()
    val create = {
        if (name.isNotEmpty()) {
            tripName.clearText()
            scope.launch { trips.create(name) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Start a trip", style = OdyType.body(15, FontWeight.Medium))
            Text(
                "Give it a name, then share the link with the people you are with.",
                style = OdyType.body(13, color = Nocturne.muted),
            )
        }

        OdyTextField(
            tripName,
            placeholder = "For example, Lisbon weekend",
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Go,
            onSubmit = { create() },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Trip name" },
        )

        GlowButton(
            if (trips.busy) "Starting…" else "Start trip",
            onClick = { create() },
            enabled = !trips.busy && name.isNotEmpty(),
            fillWidth = true,
        )

        TripNote("The link works for 30 days, then the trip deletes itself.")

        if (trips.myTrips.isNotEmpty()) {
            Column(Modifier.padding(top = 4.dp)) {
                MonoLabel("Your trips", Modifier.padding(bottom = 6.dp))
                trips.myTrips.forEach { mine ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .topHairline()
                            .defaultMinSize(minHeight = Nocturne.hitTarget)
                            .clickable(role = Role.Button) { scope.launch { trips.open(mine.code) } }
                            .clearAndSetSemantics { contentDescription = "Open ${mine.name}" },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            mine.name,
                            style = body(13.5f, color = Nocturne.textSecondary),
                            modifier = Modifier.weight(1f),
                        )
                        MonoLabel(mine.code)
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = Nocturne.mutedDim,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

// endregion

// region Signed out

@Composable
private fun SignedOut(trips: TripModel, onSignIn: () -> Unit) {
    val scope = LocalAppScope.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("See where everyone is", style = OdyType.body(15, FontWeight.Medium))
            Text(
                "Start a trip, send the link, and each of you shows up on the map. Planning on your own needs no account.",
                style = OdyType.body(13, color = Nocturne.muted),
            )
        }

        when {
            trips.providersUnavailable -> {
                // Offline is not the same as "not offered", and saying the second when it is the
                // first sends people looking for a setting that does not exist.
                TripNote("Couldn’t reach Odyssey, so signing in isn’t available right now. Check your connection and try again.")
                SecondaryButton("Try again", onClick = { scope.launch { trips.reloadProviders() } }, fillWidth = true)
            }
            // Only what this deployment can actually use: a button that can only fail is not
            // offered at all. Android signs in with Google only, so a deployment offering Apple
            // alone has nothing to show here.
            "google" in trips.providers -> {
                GoogleSignInButton(onClick = onSignIn, enabled = !trips.busy)
                TripNote("No password. We keep your name, and your email if the provider gives us one.")
            }
            else -> TripNote("Group trips aren’t available in this version yet. Everything else works as usual.")
        }
    }
}

/**
 * Google's own dark-theme button: #131314 fill, a #8E918F hairline, #E3E3E3 title in the system
 * face (Roboto), and their mark unaltered beside their wording, as their branding requires. Full
 * width and a full touch target tall, so it reads as the one thing to do here.
 */
@Composable
private fun GoogleSignInButton(onClick: () -> Unit, enabled: Boolean) {
    val shape = RoundedCornerShape(Nocturne.Radius.button)
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .alpha(if (enabled) 1f else 0.6f)
            .clip(shape)
            .background(GoogleButton.fill)
            .border(1.dp, GoogleButton.stroke, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GoogleMark()
        Spacer(Modifier.width(10.dp))
        Text(
            "Sign in with Google",
            style = TextStyle(
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                color = GoogleButton.title,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

private object GoogleButton {
    val fill = Color(0xFF131314)
    val stroke = Color(0xFF8E918F)
    val title = Color(0xFFE3E3E3)
}

/**
 * Google's mark, unaltered, as their branding requires: shipped as their own vector rather than
 * approximated with shapes, because an inexact logo is a branding violation and a letter "G" is
 * not their mark at all.
 */
@Composable
private fun GoogleMark() {
    Image(
        painterResource(R.drawable.ic_google_mark),
        contentDescription = null,
        modifier = Modifier.size(20.dp),
    )
}

// endregion

// region Pieces shared with the member view and the planner

/**
 * Opens the system's page for Odyssey, where location access is switched back on. Android asks
 * at most twice; after a second "Don't allow", this is the only way back.
 */
fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * Small print that still has to be read: what a choice shares, keeps or deletes. In the muted
 * grey rather than the label grey, which is too faint for a sentence on the glass.
 */
@Composable
fun TripNote(text: String, modifier: Modifier = Modifier) {
    Text(text, style = OdyType.body(12, color = Nocturne.muted), modifier = modifier)
}

/**
 * "Put me on the map". The label follows what has actually reached the server: permission can
 * be granted and still produce no position, and a switch claiming you are on the map when you
 * are not is worse than one that admits it failed.
 *
 * Android asks for location here, the first time the switch is turned on, rather than at
 * launch: it is the moment the reason is obvious. A refusal still goes through the model, which
 * says plainly that nothing was shared and offers the way to Settings.
 */
@Composable
fun TripShareToggle(trips: TripModel, modifier: Modifier = Modifier) {
    val scope = LocalAppScope.current
    val context = LocalContext.current
    val askForLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        trips.startSharing()
    }

    val label = when {
        !trips.sharing -> "Put me on the map"
        trips.awaitingFix -> "Finding your position…"
        else -> "You are on the map"
    }
    val dot = when {
        trips.awaitingFix -> Nocturne.warning
        trips.sharing -> Nocturne.accent
        else -> Nocturne.mutedDeep
    }
    val lit = trips.sharing && !trips.awaitingFix
    val shape = RoundedCornerShape(12.dp)

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = Nocturne.hitTarget)
                .clip(shape)
                .background(if (lit) Nocturne.accent(0.10f) else Color.Transparent)
                .border(1.dp, if (trips.sharing) Nocturne.accent(0.75f) else Nocturne.hairline(0.16f), shape)
                .toggleable(value = trips.sharing, enabled = !trips.busy, role = Role.Switch) { on ->
                    when {
                        !on -> scope.launch { trips.stopSharing() }
                        context.hasLocationPermission() -> trips.startSharing()
                        else -> askForLocation.launch(
                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                        )
                    }
                }
                .clearAndSetSemantics {
                    contentDescription = "Put me on the map"
                    stateDescription = when {
                        trips.awaitingFix -> "Finding your position"
                        trips.sharing -> "On"
                        else -> "Off"
                    }
                }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .then(if (lit) Modifier.glow(Nocturne.accent(0.7f), 4.dp, 4.dp) else Modifier)
                    .clip(CircleShape)
                    .background(dot),
            )
            Text(
                label,
                style = OdyType.body(14),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 12.dp),
            )
            MonoLabel(if (trips.sharing) "On" else "Off", color = if (trips.sharing) Nocturne.accent else Nocturne.mutedDim)
        }

        TripNote(
            if (trips.awaitingFix) {
                "Waiting for your device. Nothing has been shared yet."
            } else {
                "Only while Odyssey is open. Switch it off and your position is erased."
            },
        )
    }
}

/**
 * Whether the planner should show [TripEntryRow] at all. Nothing to offer means no row: a row
 * that opens onto "not available" is a dead end.
 */
fun isTripEntryWorthShowing(trips: TripModel): Boolean =
    trips.trip != null || trips.joiningCode != null || trips.account != null || trips.left != null ||
        trips.notice != null || trips.providersUnavailable || trips.providers.isNotEmpty()

/**
 * The planner's one way into the trip sheet: what the trip is doing, in a line, and a chevron
 * that says there is more behind it.
 */
@Composable
fun TripEntryRow(trips: TripModel, action: () -> Unit, modifier: Modifier = Modifier) {
    val inviteOpen = trips.joiningCode != null && trips.trip == null
    val title = if (inviteOpen) "You’re invited to a trip" else trips.trip?.name ?: "Group trip"
    val detail = entryDetail(trips, inviteOpen)
    val highlighted = trips.joiningCode != null || (trips.trip != null && trips.sharing)
    val shape = RoundedCornerShape(Nocturne.Radius.row)

    Row(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .then(if (highlighted) Modifier.glow(Nocturne.accent(0.18f), 10.dp, Nocturne.Radius.row) else Modifier)
            .clip(shape)
            .border(1.dp, if (highlighted) Nocturne.accent(0.55f) else Nocturne.hairline(0.12f), shape)
            .clickable(role = Role.Button, onClickLabel = "open the group trip", onClick = action)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Outlined.Group,
            contentDescription = null,
            tint = if (highlighted) Nocturne.accent else Nocturne.textTertiary,
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = OdyType.body(14, FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                detail,
                style = OdyType.body(12, color = if (trips.error != null) Nocturne.warning else Nocturne.muted),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = Nocturne.mutedDim,
            modifier = Modifier.size(20.dp),
        )
    }
}

private fun entryDetail(trips: TripModel, inviteOpen: Boolean): String {
    trips.error?.let { return it }
    if (inviteOpen) return "Open to join, or say not now."
    trips.notice?.let { return it }
    if (trips.trip != null) {
        val onMap = "${trips.pins.size} of ${trips.members.size} on the map."
        return if (trips.sharing) "$onMap You are sharing." else onMap
    }
    trips.left?.let { return "You left ${it.name}. Open to rejoin." }
    if (trips.account != null) return "Start one and invite people with a link."
    return "Sign in to start one and see where everyone is."
}

// endregion

// region Helpers

@Composable
private fun ConfirmDialog(question: TripQuestion, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(Nocturne.Radius.card)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(question.action, style = OdyType.body(14, FontWeight.Medium, Nocturne.warning))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = OdyType.body(14, FontWeight.Medium, Nocturne.textSecondary))
            }
        },
        title = { Text(question.title, style = OdyType.body(17, FontWeight.Medium)) },
        text = { Text(question.message, style = OdyType.body(14, color = Nocturne.textTertiary)) },
        shape = shape,
        containerColor = Nocturne.panel,
        tonalElevation = 0.dp,
        modifier = Modifier.border(1.dp, Nocturne.hairline(0.16f), shape),
    )
}

/** The system share sheet with the invite link: Messages, WhatsApp, email, Copy… */
private fun shareInvite(context: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "Join my trip on Odyssey: $url")
        putExtra(Intent.EXTRA_TITLE, "Join my trip on Odyssey")
    }
    context.startActivity(Intent.createChooser(send, null))
}

/** Members on the map first, in the order the server gave; the rest after them. */
private fun ordered(trip: Trip): List<TripMember> = trip.members.sortedByDescending { it.position != null }

private fun expiry(trip: Trip, now: Instant = Instant.now()): String {
    val ends = try {
        OffsetDateTime.parse(trip.expiresAt).toInstant()
    } catch (_: Exception) {
        return ""
    }
    val days = maxOf(0, ceil(Duration.between(now, ends).seconds / 86_400.0).toInt())
    return if (days <= 1) "Ends tomorrow" else "Ends in $days days"
}

/** A 1dp hairline along the top edge, the divider between rows. */
private fun Modifier.topHairline(color: Color = Nocturne.hairline()): Modifier = drawBehind {
    drawRect(color, size = Size(size.width, 1.dp.toPx()))
}

/** Body text at the half sizes the iPhone uses (13.5, 12.5), which [OdyType.body] cannot take. */
private fun body(size: Float, weight: FontWeight = FontWeight.Normal, color: Color = Nocturne.text): TextStyle =
    OdyType.body(size.toInt(), weight, color).copy(fontSize = size.sp)

// endregion
