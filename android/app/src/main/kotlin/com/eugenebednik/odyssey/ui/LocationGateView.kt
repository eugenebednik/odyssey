package com.eugenebednik.odyssey.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.eugenebednik.odyssey.core.PlannerModel
import com.eugenebednik.odyssey.services.hasLocationPermission
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.ChipButton
import com.eugenebednik.odyssey.theme.GhostButton
import com.eugenebednik.odyssey.theme.GlowButton
import com.eugenebednik.odyssey.theme.LogoMark
import com.eugenebednik.odyssey.theme.MonoLabel
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.OdyTextField
import com.eugenebednik.odyssey.theme.OdyType
import com.eugenebednik.odyssey.theme.PulsingDots
import com.eugenebednik.odyssey.theme.SheetHandle
import com.eugenebednik.odyssey.theme.SheetShape
import com.eugenebednik.odyssey.theme.glass
import com.eugenebednik.odyssey.theme.glow
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * State A, the location gate: a bottom glass sheet over the dimmed map, with a slowly rotating
 * dashed ring and amber dot standing in for the unknown position.
 *
 * The root screen owns the runtime permission request, so "Allow location access" and "Use my
 * device location" call [onUseMyLocation] rather than the model. [bottomInset] is the system
 * navigation area the sheet runs under.
 */
@Composable
fun LocationGateView(model: PlannerModel, bottomInset: Dp, onUseMyLocation: () -> Unit) {
    // A location is already known: this is the dismissible "change where you are" sheet, not
    // the first-run gate. Different copy, a Cancel button, and nothing is reset by opening it.
    val isChanging = model.isChangingLocation && model.location != null

    BackHandler(enabled = isChanging) { model.cancelChangeLocation() }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            // The sheet rises above the keyboard; its own padding already covers the navigation bar.
            .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars)),
    ) {
        if (isChanging) {
            // Tap outside = cancel. The map underneath stays live and undimmed.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.25f))
                    .clickable(remember { MutableInteractionSource() }, indication = null) { model.cancelChangeLocation() }
                    .clearAndSetSemantics { },
            )
        } else {
            UnknownPositionRing(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = maxHeight * 0.34f - 60.dp),
            )
        }

        FadeUp(Modifier.align(Alignment.BottomCenter)) {
            GateSheet(model, isChanging, bottomInset, onUseMyLocation)
        }
    }
}

@Composable
private fun GateSheet(model: PlannerModel, isChanging: Boolean, bottomInset: Dp, onUseMyLocation: () -> Unit) {
    val scope = LocalAppScope.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val place = rememberModelTextFieldState(model.locationText) { model.locationText = it }
    val canSet = model.locationText.isNotBlank()

    fun submit() {
        if (!canSet) return
        keyboard?.hide()
        focus.clearFocus()
        scope.launch { model.submitLocationText() }
    }

    // Android asks again after a first "Don't allow"; only once it has stopped asking does the
    // button that helps become the one that goes to where it is switched back on. Re-read on
    // every return to the app, since that answer changes behind our back.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumes += 1
        // Coming back from Settings with access on should just work, without a second tap.
        if (model.locationDenied && context.hasLocationPermission()) onUseMyLocation()
    }
    val canAskAgain = remember(model.locationDenied, resumes) { context.canAskForLocationAgain() }
    val sendsToSettings = model.locationDenied && !canAskAgain
    val hasAccess = remember(model.locationError, resumes) { context.hasLocationPermission() }

    var dragged by remember { mutableFloatStateOf(0f) }
    val dismissDistance = with(LocalDensity.current) { 60.dp.toPx() }

    Box(
        Modifier
            .fillMaxWidth()
            .glass(SheetShape)
            // Swipe down to dismiss: only the change sheet; the first-run gate is not dismissible.
            .draggable(
                rememberDraggableState { dragged += it },
                Orientation.Vertical,
                enabled = isChanging,
                onDragStarted = { dragged = 0f },
                onDragStopped = { if (dragged > dismissDistance) model.cancelChangeLocation() },
            )
            .semantics { if (isChanging) dismiss { model.cancelChangeLocation(); true } },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = max(34f, (bottomInset + 12.dp).value).dp),
        ) {
            Row(Modifier.padding(bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                LogoMark(22.dp)
                Spacer(Modifier.width(10.dp))
                Text("Odyssey", style = OdyType.body(16, FontWeight.Medium))
                Spacer(Modifier.weight(1f).width(10.dp))
                if (isChanging) {
                    MonoLabel("● Current location", color = Nocturne.accent)
                } else {
                    MonoLabel("● Location unavailable", color = Nocturne.warning)
                }
            }

            val location = model.location
            if (isChanging && location != null) {
                val edited = location.source.isEdited
                Text(
                    location.placeName,
                    style = OdyType.body(14, FontWeight.Medium, if (edited) Nocturne.warning else Nocturne.text),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(bottom = 10.dp)
                        .clearAndSetSemantics {
                            contentDescription = "Current location: ${location.placeName}${if (edited) ", edited" else ""}"
                        },
                )
            }

            Text(
                if (isChanging) "Change where you are?" else "Where are you?",
                style = OdyType.body(24, FontWeight.Medium).copy(letterSpacing = (-0.48).sp),
                modifier = Modifier.semantics { heading() },
            )

            Text(
                if (isChanging) {
                    "Type a place or use your device. Your results stay until a new location is set."
                } else {
                    "I couldn’t get your location. Tell me where you are and I’ll plan around it."
                },
                style = OdyType.body(13, color = Nocturne.muted).copy(fontSize = 13.5.sp, lineHeight = 19.5.sp),
                modifier = Modifier.padding(top = 6.dp, bottom = 16.dp),
            )

            OdyTextField(
                state = place,
                placeholder = "City or neighbourhood",
                imeAction = ImeAction.Done,
                onSubmit = ::submit,
                modifier = Modifier.fillMaxWidth(),
                trailing = {
                    GlowButton("Set", onClick = ::submit, enabled = canSet, modifier = Modifier.padding(end = 2.dp))
                },
            )

            AnimatedVisibility(model.locationError != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
                Text(
                    model.locationError.orEmpty(),
                    style = OdyType.body(12, color = Nocturne.warning),
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PlannerModel.QUICK_LOCATIONS.forEach { name ->
                    ChipButton(name, onClick = {
                        keyboard?.hide()
                        focus.clearFocus()
                        scope.launch { model.pickLocation(name) }
                    })
                }
            }

            DeviceLocationButton(
                text = when {
                    sendsToSettings -> "Open Settings"
                    // Access is already allowed (the phone was just slow, or location is off):
                    // "Allow" would ask for something already given.
                    isChanging || hasAccess -> "Use my device location"
                    else -> "Allow location access"
                },
                busy = model.isLocating,
                onClick = { if (sendsToSettings) context.openAppSettings() else onUseMyLocation() },
                modifier = Modifier.padding(top = 10.dp),
            )

            if (isChanging) {
                GhostButton(
                    "Cancel",
                    onClick = model::cancelChangeLocation,
                    color = Nocturne.textTertiary,
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }
        }

        Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
            AccentHairline()
            if (isChanging) SheetHandle(Modifier.padding(top = 8.dp))
        }
    }
}

/** `.btn-secondary` at 14dp corners, with the pulsing dots while the phone is asked. */
@Composable
private fun DeviceLocationButton(text: String, busy: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Nocturne.hitTarget)
            .alpha(if (busy) 0.45f else 1f)
            .clip(shape)
            .background(Nocturne.text.copy(alpha = if (pressed) 0.14f else 0f))
            .border(1.dp, Nocturne.hairline(0.16f), shape)
            .clickable(interaction, indication = null, enabled = !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) PulsingDots(rememberReducedMotion())
        Text(text, style = OdyType.body(14, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Dashed 120dp ring rotating every 20s with an amber "unknown position" dot. */
@Composable
private fun UnknownPositionRing(modifier: Modifier = Modifier) {
    val reduceMotion = rememberReducedMotion()
    val turn = rememberInfiniteTransition(label = "ring")
    val degrees by turn.animateFloat(0f, 360f, infiniteRepeatable(tween(20_000, easing = LinearEasing)), label = "turn")
    Box(modifier.size(120.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(120.dp).graphicsLayer { rotationZ = if (reduceMotion) 0f else degrees }) {
            val stroke = 1.dp.toPx()
            drawCircle(
                color = Nocturne.accent(0.5f),
                radius = size.minDimension / 2 - stroke / 2,
                center = Offset(size.width / 2, size.height / 2),
                style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))),
            )
        }
        Box(
            Modifier
                .size(6.dp)
                .glow(Nocturne.warning.copy(alpha = 0.8f), 6.dp, 3.dp)
                .clip(CircleShape)
                .background(Nocturne.warning),
        )
    }
}

/** State B: centred glass toast with three pulsing dots. */
@Composable
fun LocatingToast(message: String) {
    FadeUp {
        Row(
            Modifier
                .glass(14.dp)
                .padding(horizontal = 22.dp, vertical = 16.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PulsingDots(rememberReducedMotion())
            Text(message, style = OdyType.body(14, color = Nocturne.textSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** This app's page in the system settings, where location access is switched back on. */
private fun Context.openAppSettings() {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/**
 * After a refusal, Android still shows its permission dialog if the person has not refused
 * twice (or ticked "don't ask again"). That is when the rationale flag is true.
 */
private fun Context.canAskForLocationAgain(): Boolean {
    val activity = findActivity() ?: return false
    return ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_FINE_LOCATION) ||
        ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_COARSE_LOCATION)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
