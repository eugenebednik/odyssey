package com.eugenebednik.odyssey.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import com.eugenebednik.odyssey.core.MapCameraModel
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.core.MapRect
import com.eugenebednik.odyssey.core.MapScene
import com.eugenebednik.odyssey.core.MapSize
import com.eugenebednik.odyssey.map.MapCanvas
import com.eugenebednik.odyssey.theme.AccentHairline
import com.eugenebednik.odyssey.theme.Nocturne
import com.eugenebednik.odyssey.theme.TextBreaks
import com.eugenebednik.odyssey.theme.glass
import com.eugenebednik.odyssey.theme.reducedMotion
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How the parts stand, from the size of the window: a phone held upright has a panel over the map, a
 * tablet and a phone on its side have a column beside it. The numbers are those of the website and
 * of OdysseyKit.
 */
@Immutable
data class FrameLayout(
    /** The map is beside the panel. */
    val wide: Boolean,
    /** So low that the heading and the weather go. */
    val sideways: Boolean,
    val columnWidth: Dp,
    /** Of the card in the middle, while there is no map. */
    val middleWidth: Dp,
    /** The panel has the whole screen: large text, or a window too low for half of anything. */
    val fullPanel: Boolean,
    /** Room for names on the pins. */
    val pinNames: Boolean,
) {
    val barHeight: Dp get() = if (sideways) 46.dp else if (wide) 53.dp else 52.dp

    companion object {
        fun of(width: Dp, height: Dp, breaks: TextBreaks): FrameLayout {
            val wide = width >= 700.dp
            val low = height <= 520.dp
            return FrameLayout(
                wide = wide,
                sideways = wide && low,
                columnWidth = if (low) 432.dp else if (width <= 1100.dp) 384.dp else 410.dp,
                middleWidth = if (low) 640.dp else 520.dp,
                fullPanel = breaks.huge || (!wide && low),
                pinNames = width >= 1000.dp,
            )
        }
    }
}

val LocalFrame = compositionLocalOf { FrameLayout.of(390.dp, 844.dp, TextBreaks.of(1f)) }

enum class PanelShape {
    /** Over the map, at one of three heights. */
    Sheet,

    /** As high as what is in it: a few words and one button. */
    Content,

    /** The same, under the step bar. */
    Card,
}

/** What is on screen, whichever part of the app it comes from: one frame shows them all. */
data class FrameView(
    /** A step of its own: another heading, another place in the list, and the panel at its usual height. */
    val key: String,
    /** Read out by TalkBack when it comes. */
    val name: String,
    val shape: PanelShape,
    /** Of the height of a phone; the second for one that is not higher than 700 dp. */
    val share: Pair<Float, Float> = 0.67f to 0.69f,
    val top: (@Composable () -> Unit)?,
    /** The next thing to do, and one message above it. */
    val bar: (@Composable () -> Unit)?,
    /** Another one begins at the top again, and is where it was when it comes back. */
    val listKey: String = key,
    val body: @Composable (LazyListState) -> Unit,
)

enum class SheetSize { Map, Half, Full }

/** The step bar, the panel with its bar, and the map behind or beside them. */
@Composable
fun AppFrame(
    view: FrameView,
    scene: MapScene?,
    camera: MapCameraModel,
    announcement: String,
    onPin: (String) -> Unit,
    onPerson: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** Changes when something on the map is to be looked at: a panel over all of it makes room then. */
    looks: Any? = null,
) {
    val frame = LocalFrame.current
    val density = LocalDensity.current
    val covers = remember { mutableStateMapOf<String, Rect>() }
    var all by remember { mutableStateOf(Rect.Zero) }
    var held by remember { mutableStateOf(false) }
    var padding by remember { mutableStateOf<MapPadding?>(null) }
    var size by rememberSaveable(view.key) { mutableStateOf(if (frame.fullPanel) SheetSize.Full else SheetSize.Half) }

    LaunchedEffect(looks) { if (looks != null && size == SheetSize.Full && !frame.fullPanel) size = SheetSize.Half }

    // The free part of the map, once the panel stands still: a map that follows every frame of a
    // moving sheet is busy for nothing.
    val lying = (if (frame.wide) listOf("column") else listOfNotNull("top".takeIf { view.top != null }, "panel")).mapNotNull { covers[it] }
    LaunchedEffect(lying, all, held) {
        if (held || all.isEmpty) return@LaunchedEffect
        if (padding != null) delay(80)
        val next = freePadding(all, lying, density.density)
        val hasRoom = next.hasRoom(with(density) { MapSize(all.width.toDp().value.toDouble(), all.height.toDp().value.toDouble()) })
        // Without room for a map it stays as it was, for when there is again.
        if (next == padding || (padding != null && !hasRoom)) return@LaunchedEffect
        val first = padding == null
        padding = next
        if (!first || !hasRoom) camera.freeAreaChanged(hasRoom)
    }

    val heading = remember { FocusRequester() }
    StepFocus(view.key, heading)
    val lists = rememberSaveableStateHolder()
    val current by rememberUpdatedState(view)
    // The same one in the column, in the middle and over the map: with what is typed in it, the phone
    // can be turned.
    val body = remember {
        movableContentOf {
            // Each list is where it was when it is on screen again.
            lists.SaveableStateProvider(current.listKey) { current.body(rememberLazyListState()) }
        }
    }
    fun Modifier.measured(name: String) = onGloballyPositioned { covers[name] = it.boundsInRoot() }

    Box(modifier.fillMaxSize().onGloballyPositioned { all = it.boundsInRoot() }) {
        CompositionLocalProvider(LocalHeadingFocus provides heading) {
            if (scene == null) {
                Backdrop(Modifier.fillMaxSize())
            } else {
                MapCanvas(
                    scene = scene, camera = camera, padding = padding, names = frame.pinNames,
                    onPin = {
                        // It opens something in the panel, which has to be seen.
                        if (size == SheetSize.Map) size = SheetSize.Half
                        onPin(it)
                    },
                    onPerson = onPerson,
                    // After the step bar, the panel and its bar.
                    modifier = Modifier.fillMaxSize().semantics { isTraversalGroup = true; traversalIndex = 1f },
                )
            }
            when {
                frame.wide && scene != null -> SideColumn(view, body, Modifier.align(Alignment.TopStart).measured("column"))
                frame.wide -> Middle(view, body)
                else -> PhonePanels(
                    view = view, body = body, barHeight = with(density) { (covers["top"]?.height ?: 0f).toDp() }, size = size, onSize = { size = it }, onHeld = { held = it },
                    top = Modifier.measured("top"), panel = Modifier.measured("panel"),
                )
            }
        }
        // The one polite live region: every message, and what a search or a plan came to.
        Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announcement })
    }
}

private fun freePadding(all: Rect, covers: List<Rect>, density: Float): MapPadding {
    fun Rect.inDp() = MapRect((left / density).toDouble(), (top / density).toDouble(), (right / density).toDouble(), (bottom / density).toDouble())
    return MapPadding.beside(covers.filter { !it.isEmpty }.map { it.inDp() }, all.inDp(), margin = 0.0)
}

// region The panels

/** The panel's own words, the next thing to do under them, and nothing over either. */
@Composable
private fun PanelInside(view: FrameView, body: @Composable () -> Unit, modifier: Modifier = Modifier, fill: Boolean, bottomInset: Boolean, handle: (@Composable () -> Unit)? = null) {
    Column(modifier.semantics { isTraversalGroup = true; paneTitle = view.name }) {
        AccentHairline()
        handle?.invoke()
        Box(Modifier.weight(1f, fill)) { CompositionLocalProvider(LocalUnderHandle provides (handle != null), body) }
        if (view.bar != null) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Nocturne.hairline(0.09f)))
            Column(
                Modifier.fillMaxWidth().then(if (bottomInset) Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)) else Modifier)
                    .padding(horizontal = 14.dp, vertical = if (LocalFrame.current.sideways) 8.dp else 11.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) { view.bar.invoke() }
        }
    }
}

@Composable
private fun StepBarBox(view: FrameView, modifier: Modifier = Modifier) {
    if (view.top == null) return
    Box(modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp)).semantics { isTraversalGroup = true; traversalIndex = -1f }) { view.top.invoke() }
}

@Composable
private fun SideColumn(view: FrameView, body: @Composable () -> Unit, modifier: Modifier) {
    val frame = LocalFrame.current
    val gap = if (frame.sideways) 7.dp else 14.dp
    Column(
        modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)).padding(gap).width(frame.columnWidth),
        verticalArrangement = Arrangement.spacedBy(if (frame.sideways) 6.dp else 10.dp),
    ) {
        StepBarBox(view)
        val fill = view.shape == PanelShape.Sheet
        PanelInside(view, body, Modifier.weight(1f, fill).glass(RoundedCornerShape(Nocturne.Radius.card)), fill = fill, bottomInset = false)
    }
}

/** No map yet: the one thing to answer stands in the middle. */
@Composable
private fun BoxScope.Middle(view: FrameView, body: @Composable () -> Unit) {
    val frame = LocalFrame.current
    Column(
        Modifier.align(if (frame.sideways) Alignment.TopCenter else Alignment.Center).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(if (frame.sideways) 7.dp else 14.dp).widthIn(max = frame.middleWidth),
        verticalArrangement = Arrangement.spacedBy(if (frame.sideways) 6.dp else 10.dp),
    ) {
        StepBarBox(view)
        PanelInside(view, body, Modifier.weight(1f, fill = false).glass(RoundedCornerShape(Nocturne.Radius.card)), fill = false, bottomInset = false)
    }
}

@Composable
private fun BoxScope.PhonePanels(
    view: FrameView,
    body: @Composable () -> Unit,
    /** Of the step bar, once it has been measured. */
    barHeight: Dp,
    size: SheetSize,
    onSize: (SheetSize) -> Unit,
    onHeld: (Boolean) -> Unit,
    top: Modifier,
    panel: Modifier,
) {
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    if (view.shape == PanelShape.Card) {
        Column(
            Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 9.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            StepBarBox(view, top)
            PanelInside(view, body, panel.weight(1f, fill = false).glass(RoundedCornerShape(Nocturne.Radius.card)), fill = false, bottomInset = false)
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val all = maxHeight
        val density = LocalDensity.current
        val inset = with(density) { sides.getTop(this).toDp() }
        val share = if (all > 700.dp) view.share.first else view.share.second
        // With large text the step bar has two lines.
        val full = all - inset - maxOf(LocalFrame.current.barHeight, barHeight) - 16.dp
        val shape = RoundedCornerShape(topStart = Nocturne.Radius.sheet, topEnd = Nocturne.Radius.sheet)
        val place = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        if (view.shape == PanelShape.Content) {
            Column(place.widthIn(max = 700.dp), verticalArrangement = Arrangement.Bottom) {
                PanelInside(view, body, panel.weight(1f, fill = false).heightIn(max = minOf(all * 0.75f, full)).glass(shape), fill = false, bottomInset = true)
            }
        } else {
            val sheet = rememberDraggedSheet(map = minOf(all * 0.34f, 230.dp), half = minOf(all * share, full), full = full, size = size, onSize = onSize, onHeld = onHeld)
            PanelInside(
                view, body,
                place.then(panel).height(with(density) { sheet.height.toDp() }).glass(shape).nestedScroll(sheet.scrolling),
                fill = true, bottomInset = true, handle = { Handle(sheet, size, onToggle = { onSize(if (size == SheetSize.Full) SheetSize.Half else SheetSize.Full) }) },
            )
        }
        // Over the sheet: with large text the two may meet.
        Box(Modifier.align(Alignment.TopCenter).windowInsetsPadding(sides).padding(horizontal = 9.dp, vertical = 8.dp)) { StepBarBox(view, top) }
    }
}

/** Before a place is known: dark, with a hint of a grid. No map is loaded for this. */
@Composable
private fun Backdrop(modifier: Modifier) {
    Box(
        modifier.background(Nocturne.canvasDeep).drawBehind {
            val step = 26.dp.toPx()
            val dot = 0.8.dp.toPx()
            var y = step / 2
            while (y < this.size.height) {
                var x = step / 2
                while (x < this.size.width) {
                    drawCircle(Nocturne.accent(0.14f), dot, Offset(x, y))
                    x += step
                }
                y += step
            }
        },
    )
}

// endregion

// region The sheet under the finger

/** The height of the panel on a phone, in pixels. It moves with the finger, and rests at one of three heights. */
@Stable
private class DraggedSheet(private val scope: CoroutineScope, stops: Map<SheetSize, Float>, size: SheetSize) {
    var height by mutableFloatStateOf(stops.getValue(size))
        private set
    var stops = stops
    var still = false
    var onHeld: (Boolean) -> Unit = {}
    var onSize: (SheetSize) -> Unit = {}
    private var moving: Job? = null

    fun show(size: SheetSize) {
        val to = stops.getValue(size)
        moving?.cancel()
        if (still || height == to) {
            height = to
            return
        }
        moving = scope.launch { animate(height, to, animationSpec = tween(Nocturne.Motion.SHEET_MILLIS, easing = Nocturne.Motion.sheet)) { value, _ -> height = value } }
    }

    /** Down is positive, and makes it lower. Returns how much of the way it took. */
    fun drag(dy: Float): Float {
        moving?.cancel()
        val next = (height - dy).coerceIn(stops.getValue(SheetSize.Map), stops.getValue(SheetSize.Full))
        val taken = height - next
        if (taken != 0f) onHeld(true)
        height = next
        return taken
    }

    fun letGo(velocity: Float) {
        // Where it would come to rest by itself, and the stop that is nearest to there.
        val rest = height - velocity * 0.12f
        val next = stops.minBy { abs(it.value - rest) }.key
        onHeld(false)
        onSize(next)
        show(next)
    }

    val scrolling = object : NestedScrollConnection {
        // A list in a panel that is not at its full height first pulls it up.
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0f && source == NestedScrollSource.UserInput) Offset(0f, drag(available.y)) else Offset.Zero

        // At the top of its list, a pull down lets it go again.
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y > 0f && source == NestedScrollSource.UserInput) Offset(0f, drag(available.y)) else Offset.Zero

        override suspend fun onPreFling(available: Velocity): Velocity {
            // Resting: the fling is the list's.
            if (stops.values.any { abs(it - height) < 1f }) {
                letGo(0f)
                return Velocity.Zero
            }
            letGo(available.y)
            return available
        }
    }
}

@Composable
private fun rememberDraggedSheet(map: Dp, half: Dp, full: Dp, size: SheetSize, onSize: (SheetSize) -> Unit, onHeld: (Boolean) -> Unit): DraggedSheet {
    val stops = with(LocalDensity.current) { mapOf(SheetSize.Map to map.toPx(), SheetSize.Half to half.toPx(), SheetSize.Full to full.toPx()) }
    val scope = rememberCoroutineScope()
    val sheet = remember { DraggedSheet(scope, stops, size) }
    val still = reducedMotion()
    SideEffect {
        sheet.stops = stops
        sheet.still = still
        sheet.onSize = onSize
        sheet.onHeld = onHeld
    }
    LaunchedEffect(size, stops) { sheet.show(size) }
    return sheet
}

/** The handle: a row of its own, over nothing. A tap is enough; it can also be dragged. */
@Composable
private fun Handle(sheet: DraggedSheet, size: SheetSize, onToggle: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .draggable(rememberDraggableState { sheet.drag(it) }, Orientation.Vertical, onDragStopped = { sheet.letGo(it) })
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = if (size == SheetSize.Full) "Show the map" else "Show more", onClick = onToggle)
            .semantics { contentDescription = "Panel"; stateDescription = if (size == SheetSize.Full) "Full height" else "Half height" }
            .height(26.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp, 4.dp).clip(CircleShape).background(Nocturne.line))
    }
}

// endregion

// region Where TalkBack goes

private val LocalHeadingFocus = compositionLocalOf<FocusRequester?> { null }

/** Set on the heading of a screen: this is where somebody who does not see it begins. */
@Composable
fun Modifier.stepHeading(): Modifier {
    val focus = LocalHeadingFocus.current ?: return this
    // Only for those who need it: a heading is nothing to stop at with a keyboard.
    return if (screenReaderIsOn()) focusRequester(focus).focusable() else this
}

@Composable
private fun screenReaderIsOn(): Boolean {
    val manager = LocalContext.current.getSystemService<AccessibilityManager>() ?: return false
    var isOn by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    // It can be turned on and off while Odyssey is open.
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { isOn = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return isOn
}

/** After each step, to its heading. */
@Composable
private fun StepFocus(key: String, heading: FocusRequester) {
    if (!screenReaderIsOn()) return
    LaunchedEffect(key) {
        delay(120)
        // There is none on a screen that is still being asked for.
        val _ = runCatching { heading.requestFocus() }
    }
}

// endregion

/** The handle has room of its own under it already. */
private val LocalUnderHandle = compositionLocalOf { false }

/** What is in a panel, from top to bottom. All of it scrolls. */
@Composable
fun PanelList(state: LazyListState, modifier: Modifier = Modifier, gap: Dp = 0.dp, content: LazyListScope.() -> Unit) {
    val side = if (LocalFrame.current.sideways) 14.dp else 16.dp
    LazyColumn(
        modifier.fillMaxWidth(), state,
        contentPadding = PaddingValues(start = side, end = side, top = if (LocalUnderHandle.current) 4.dp else if (LocalFrame.current.sideways) 9.dp else 14.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(gap), content = content,
    )
}

/**
 * Scrolls until all of an opened row or stop can be read, and no further. It has just been opened, so
 * its new height is only known after the next frame.
 * [index] says where it is while it is out of sight: a list does not know that.
 */
suspend fun LazyListState.reveal(key: Any, room: Int = 0, index: () -> Int?) {
    var item: LazyListItemInfo? = null
    for (frame in 1..LOOKS) {
        withFrameNanos { }
        item = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        if (item != null && frame > 1) break
    }
    // Out of sight: it was opened on the map.
    val shown = item
    if (shown == null) {
        index()?.takeIf { it in 0 until layoutInfo.totalItemsCount }?.let { animateScrollToItem(it) }
        return
    }
    val top = shown.offset - layoutInfo.viewportStartOffset - layoutInfo.beforeContentPadding
    val under = shown.offset + shown.size + room - layoutInfo.viewportEndOffset
    // The beginning wins where both do not fit.
    val by = if (top < 0) top else minOf(under, top)
    if (top < 0 || by > 0) animateScrollBy(by.toFloat())
}

private const val LOOKS = 4
