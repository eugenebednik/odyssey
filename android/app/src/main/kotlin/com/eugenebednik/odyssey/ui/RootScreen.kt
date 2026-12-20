package com.eugenebednik.odyssey.ui

import android.Manifest
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.eugenebednik.odyssey.AppViewModel
import com.eugenebednik.odyssey.core.PlannerPhase
import com.eugenebednik.odyssey.core.WallClock
import com.eugenebednik.odyssey.map.MapCanvas
import com.eugenebednik.odyssey.map.MapScene
import com.eugenebednik.odyssey.map.RecenterButton
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.SheetHandle
import com.eugenebednik.odyssey.theme.SheetShape
import com.eugenebednik.odyssey.theme.glass
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Design 2b: full-bleed map, location gate first, then the glass sheet over the map. One state
 * machine (`PlannerModel`) drives every layer. The Compose twin of the iPhone's RootView.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RootScreen(app: AppViewModel, onSignIn: () -> Unit) {
    val model = app.planner
    val trips = app.trips
    val legal = app.legal
    val links = app.links
    val scope = LocalAppScope.current
    val context = LocalContext.current

    var showTimeSetter by rememberSaveable { mutableStateOf(false) }
    var showRadius by rememberSaveable { mutableStateOf(false) }
    var showTrip by rememberSaveable { mutableStateOf(false) }
    var legalSection by rememberSaveable { mutableStateOf<LegalPanelSection?>(null) }
    var unitsInTopRow by remember { mutableStateOf(true) }
    /** "Start a group trip from this" closes the plan sheet first; the trip sheet follows. */
    var tripAfterPlanLink by remember { mutableStateOf(false) }

    // The location provider asks through app.locationPermission and waits; only a screen can
    // show the system dialog, so it is shown from here. After a refusal Android may answer
    // straight away without a dialog, and the gate explains what to do instead.
    val permission = app.locationPermission
    val askForLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permission.answer(result.values.any { it })
    }
    LaunchedEffect(permission.pending) {
        if (permission.pending != null && !permission.isShowing) {
            permission.isShowing = true
            askForLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
    val useMyLocation: () -> Unit = { scope.launch { model.useDeviceLocation() } }

    // On launch, try the device first; the gate appears only if that fails.
    LaunchedEffect(Unit) {
        if (!app.triedDeviceLocation) {
            app.triedDeviceLocation = true
            useMyLocation()
        }
    }

    // Keeps the device clock current, waking on each minute boundary while Odyssey is on screen.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = LocalDateTime.now()
                model.tick(WallClock.of(now))
                delay(maxOf(1, 60 - now.second) * 1_000L)
            }
        }
    }

    // Debug builds: a panel named on the launch intent (see MainActivity).
    LaunchedEffect(app.debugPanel) {
        val raw = app.debugPanel ?: return@LaunchedEffect
        if (raw == "trip") showTrip = true else legalSection = LegalPanelSection.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        app.debugPanel = null
    }

    // An invite link was opened: the next step is joining, so it is what comes up, rather than a
    // row somebody would have to notice first.
    LaunchedEffect(trips.joiningCode) {
        if (trips.joiningCode != null) showTrip = true
    }

    // The plan sheet stepped aside for "Start a group trip from this": the trip sheet takes its place.
    LaunchedEffect(links.openId) {
        if (links.openId == null && tripAfterPlanLink) {
            tripAfterPlanLink = false
            showTrip = true
        }
    }

    val sharePlan: () -> Unit = {
        scope.launch {
            val url = model.sharePlanLink() ?: return@launch
            // Messages, Gmail, Quick Share, Copy…: the system share sheet, with the plan's link.
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
            context.startActivity(Intent.createChooser(send, null))
        }
    }

    // Back undoes the topmost thing, the way people expect on Android: the change-location
    // sheet, then a shown plan, then a selected venue. With none of those, back leaves the app.
    BackHandler(enabled = model.isChangingLocation && model.hasLocation) { model.cancelChangeLocation() }
    BackHandler(enabled = !model.isChangingLocation && model.isShowingPlan && !model.isPlanning) { model.backToResults() }
    BackHandler(enabled = !model.isChangingLocation && !model.isShowingPlan && model.hasSelection) {
        model.selectedVenue?.let { model.toggleSelection(it.id) }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Nocturne.canvas)) {
        val safe = WindowInsets.safeDrawing.asPaddingValues()
        val direction = LocalLayoutDirection.current
        val screenHeight = maxHeight
        val sidebar = prefersSidebar(maxWidth)
        val sidebarWidth = sidebarWidth(maxWidth) + safe.calculateStartPadding(direction)
        var topControlsHeight by remember { mutableStateOf(0.dp) }
        val topInset = safe.calculateTopPadding() + topControlsHeight + 12.dp

        // The camera frames content between the top controls and the sheet.
        LaunchedEffect(topInset) { model.camera.topInset = topInset.value.toDouble() }

        val dim by animateFloatAsState(if (model.isMapDimmed) 1f else 0f, tween(600), label = "mapDim")
        MapCanvas(
            scene = MapScene.of(
                model = model,
                safe = safe,
                trip = trips.trip,
                // Landscape only: the sidebar covers this much of the map.
                leadingInset = if (sidebar) sidebarWidth else 0.dp,
                memberRoute = trips.routePath(model.location?.coordinate),
                headingFor = trips.route?.stop?.index,
            ),
            camera = model.camera,
            onSelect = model::toggleSelection,
            modifier = Modifier.fillMaxSize(),
        )
        // The gate dims the map (on the web: brightness .55, saturate .6, blur 2px over .6s). A
        // scrim does it here: a Google map draws on its own surface, which colour filters miss.
        if (dim > 0f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f * dim))
                    // While dimmed the map is scenery: touches stop here.
                    .then(if (model.isMapDimmed) Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } } else Modifier),
            )
        }

        when (model.phase) {
            PlannerPhase.NeedsLocation -> LocationGateView(model, bottomInset = safe.calculateBottomPadding(), onUseMyLocation = useMyLocation)
            // State B: the centred glass toast, as on the iPhone.
            PlannerPhase.Locating -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LocatingToast(model.locatingMessage) }
            else -> if (sidebar) {
                SidebarLayers(
                    app = app,
                    width = sidebarWidth,
                    onChangeTime = { showTimeSetter = true },
                    onUnitsInTopRow = { unitsInTopRow = it },
                    showsUnits = !unitsInTopRow,
                    onChangeRadius = { showRadius = true },
                    onOpenTrip = { showTrip = true },
                    onOpenLegal = { legalSection = it },
                    onSharePlan = sharePlan,
                )
            } else {
                // Top controls, measured so the sheet and the camera know what they cover.
                val density = LocalDensity.current
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = safe.calculateTopPadding() + 6.dp)
                        .onSizeChanged { topControlsHeight = with(density) { it.height.toDp() } },
                ) {
                    TopControls(model, onChangeTime = { showTimeSetter = true }, isTripMember = trips.isMember, onUnitsInTopRow = { unitsInTopRow = it })
                }

                // Appears once the user has panned away; returns to their position.
                AnimatedVisibility(
                    visible = model.camera.hasPannedAway,
                    enter = fadeIn() + scaleIn(initialScale = 0.85f),
                    exit = fadeOut() + scaleOut(targetScale = 0.85f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = min(model.sheetHeight.dp, screenHeight * 0.6f) + 12.dp),
                ) { RecenterButton(onClick = { model.recenterMap() }) }

                // Rises with the keyboard, so the field being typed in stays visible.
                Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
                    BottomSheet(
                        model = model,
                        maxHeight = max(200.dp, screenHeight - topControlsHeight - safe.calculateTopPadding() - 24.dp),
                        bottomInset = safe.calculateBottomPadding(),
                        showsUnits = !unitsInTopRow,
                        onChangeRadius = { showRadius = true },
                        legal = legal,
                        trips = trips,
                        onOpenTrip = { showTrip = true },
                        onOpenLegal = { legalSection = it },
                        onSharePlan = sharePlan,
                    )
                }
            }
        }

        // Change-location sheet over everything: map, results, selection and plan stay exactly
        // as they are underneath until a new location actually resolves.
        AnimatedVisibility(
            visible = model.isChangingLocation && model.hasLocation,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut() + slideOutVertically { it / 3 },
        ) {
            LocationGateView(model, bottomInset = safe.calculateBottomPadding(), onUseMyLocation = useMyLocation)
        }

        val toast = model.toast
        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = topInset + 4.dp, start = 16.dp, end = 16.dp),
        ) {
            if (toast != null) ToastView(toast, onDismiss = { model.dismissToast() })
        }
    }

    if (showTimeSetter) {
        GlassSheet(onDismiss = { showTimeSetter = false }) { TimeSetterView(model, onDone = { showTimeSetter = false }) }
    }
    if (showRadius) {
        GlassSheet(onDismiss = { showRadius = false }) { RadiusSheet(model, onDone = { showRadius = false }) }
    }
    legalSection?.let { section ->
        GlassSheet(onDismiss = { legalSection = null }, full = true) {
            LegalPanelView(legal, section, onDone = { legalSection = null })
        }
    }
    // A plan someone sent. Its one button starts a group trip from it, which is the trip sheet's
    // job, so this sheet steps aside first and the trip sheet takes its place.
    if (links.openId != null) {
        GlassSheet(onDismiss = { links.close() }, scrolls = true) {
            PlanLinkView(
                links = links,
                trips = trips,
                timeFormat = model.timeFormat,
                onStartTrip = { link ->
                    scope.launch {
                        if (trips.trip != null) trips.sharePlan(link.title, link.tripStops) else trips.startTrip(link.title, link.tripStops)
                    }
                    tripAfterPlanLink = true
                    links.close()
                },
                onDone = { links.close() },
            )
        }
    }
    // The group trip, in a sheet of its own: it scrolls and rises above the keyboard.
    if (showTrip) {
        GlassSheet(
            onDismiss = {
                showTrip = false
                // Closed without signing in: "Start a group trip from this" is off.
                trips.forgetPendingPlan()
            },
            scrolls = true,
        ) {
            GroupTripView(trips, onSignIn = onSignIn, onDone = {
                showTrip = false
                trips.forgetPendingPlan()
            })
        }
    }
}

/**
 * Wide enough for a sidebar beside the map, rather than a sheet over it. The question is the
 * width actually given, not the orientation: a tablet in split screen is landscape while holding
 * a slice narrower than a phone, and a tablet in portrait is wider than a phone held sideways.
 */
private fun prefersSidebar(width: Dp): Boolean = width >= 700.dp

/** Never less than a portrait phone's width, or the controls row squeezes; never so much of a tablet that the map becomes the smaller half. */
private fun sidebarWidth(width: Dp): Dp = min(460.dp, max(400.dp, width * 0.38f))

/**
 * A bottom sheet over a short, wide screen eats most of it and leaves a letterbox of map. Given
 * the width, the same content becomes a left sidebar instead: the shape the desktop web console
 * already uses, for the same reason. The map is the thing, and it wants the width.
 */
@Composable
private fun SidebarLayers(
    app: AppViewModel,
    width: Dp,
    onChangeTime: () -> Unit,
    onUnitsInTopRow: (Boolean) -> Unit,
    showsUnits: Boolean,
    onChangeRadius: () -> Unit,
    onOpenTrip: () -> Unit,
    onOpenLegal: (LegalPanelSection) -> Unit,
    onSharePlan: () -> Unit,
) {
    val model = app.planner
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    Row(Modifier.fillMaxSize()) {
        // The panel runs under the status bar and the camera cut-out so no strip of map shows
        // along either edge; the content is inset instead.
        Column(
            Modifier
                .width(width)
                .fillMaxHeight()
                .glass(androidx.compose.ui.graphics.RectangleShape, tint = 0.88f)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = safe.calculateStartPadding(direction),
                    top = safe.calculateTopPadding() + 10.dp,
                    bottom = safe.calculateBottomPadding(),
                ),
        ) {
            TopControls(model, onChangeTime = onChangeTime, isTripMember = app.trips.isMember, onUnitsInTopRow = onUnitsInTopRow)
            SheetContent(
                model = model,
                showsUnits = showsUnits,
                onChangeRadius = onChangeRadius,
                legal = app.legal,
                trips = app.trips,
                onOpenTrip = onOpenTrip,
                onOpenLegal = onOpenLegal,
                onSharePlan = onSharePlan,
            )
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Nocturne.hairline()))
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(end = safe.calculateEndPadding(direction) + 16.dp, bottom = safe.calculateBottomPadding() + 16.dp),
            contentAlignment = Alignment.BottomEnd,
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = model.camera.hasPannedAway,
                enter = fadeIn() + scaleIn(initialScale = 0.85f),
                exit = fadeOut() + scaleOut(targetScale = 0.85f),
            ) { RecenterButton(onClick = { model.recenterMap() }) }
        }
    }
}

/** The system sheet dressed as a Nocturne glass panel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlassSheet(
    onDismiss: () -> Unit,
    full: Boolean = false,
    scrolls: Boolean = false,
    content: @Composable () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // A full sheet opens all the way; the others can rest half open.
        sheetState = rememberBottomSheetState(
            SheetValue.Hidden,
            if (full) setOf(SheetValue.Hidden, SheetValue.Expanded) else setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded),
        ),
        shape = SheetShape,
        containerColor = Nocturne.glassTint.copy(alpha = 0.97f),
        contentColor = Nocturne.text,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        dragHandle = { SheetHandle(Modifier.padding(top = 8.dp, bottom = 4.dp)) },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier),
        ) { content() }
    }
}
