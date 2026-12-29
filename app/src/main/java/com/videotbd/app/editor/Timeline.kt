package com.videotbd.app.editor

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import kotlinx.coroutines.isActive
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.IntRect
import com.videotbd.app.util.Errors
import com.videotbd.app.util.spokenTime
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videotbd.app.ui.rememberHaptics
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.formatSeconds
import com.videotbd.app.util.formatSpeed
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Snap
import com.videotbd.core.Speed
import com.videotbd.core.TimelineEdit
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private enum class RowKind { MAIN, TRACK, CAPTIONS, ADD_AUDIO }

/**
 * A lane: its bar is drawn from [top] for [height], centred in a [slot] that is the lane's share of the column (the
 * pitch from one lane to the next, and its label's touch target, so labels never overlap and stay level with bars).
 */
private data class Row(val kind: RowKind, val track: Track?, val top: Float, val height: Float, val label: String = "", val slot: Float = height) {
    val bottom get() = top + height
    val centerY get() = top + height / 2
    val slotTop get() = centerY - slot / 2
    val slotBottom get() = centerY + slot / 2
    /** Stable id of the lane (label column and accessibility order). */
    val key: String get() = when (kind) {
        RowKind.MAIN -> "lane:main"
        RowKind.TRACK -> "lane:" + track!!.id
        RowKind.CAPTIONS -> "lane:captions"
        RowKind.ADD_AUDIO -> "lane:addAudio"
    }
}

/** Lanes under the main "Video" line, top to bottom (display only: compositing follows the tracks list). */
private val LANE_ORDER = listOf(TrackKind.IMAGE, TrackKind.OVERLAY, TrackKind.TEXT, TrackKind.AUDIO)

/** The name a lane's label shows: "Video", "Image", "Overlay", "Text", "Audio" (a second one: "Audio 2"). */
internal fun laneName(k: TrackKind): String = when (k) {
    TrackKind.MAIN -> "Video"
    TrackKind.IMAGE -> "Image"
    TrackKind.OVERLAY -> "Overlay"
    TrackKind.TEXT -> "Text"
    TrackKind.AUDIO -> "Audio"
}

private fun laneIcon(k: RowKind, t: TrackKind?): ImageVector = when {
    k == RowKind.CAPTIONS -> Icons.Default.ClosedCaption
    k == RowKind.ADD_AUDIO -> Icons.Default.MusicNote
    else -> when (t) {
        TrackKind.MAIN, null -> Icons.Default.Movie
        TrackKind.IMAGE -> Icons.Default.Image
        TrackKind.OVERLAY -> Icons.Default.PictureInPicture
        TrackKind.TEXT -> Icons.Default.TextFields
        TrackKind.AUDIO -> Icons.Default.MusicNote
    }
}

/** Width of the fixed lane-label column on the left of the timeline. */
private val LABEL_W = 68.dp

private sealed interface Hit {
    data class Junction(val clipId: String) : Hit
    data object Plus : Hit
    data class Trim(val clipId: String, val start: Boolean) : Hit
    data class KeyDiamond(val timeUs: Long) : Hit
    data class ClipHit(val clipId: String, val row: Row) : Hit
    data class CaptionHit(val id: String) : Hit
    data object AddAudio : Hit
    data object Empty : Hit
}

/** A trim in progress: drawing uses the playhead from its start (the preview shows the edge). */
private data class TrimState(val clipId: String, val start: Boolean, val refUs: Long, val offsetPx: Float, val main: Boolean)

/** Long-press reorder of the main track: clips become squares that follow the finger. */
private data class ReorderState(val from: Int, val anchorX: Float, val fingerX: Float, val target: Int)

/** Long-press move of an overlay clip in time and between rows. */
private data class MoveState(val clipId: String, val startUs: Long, val rowIndex: Int, val fingerY: Float)

/** Long-press move of a multi-selection: its layer clips shift together by [deltaUs]. */
private data class GroupMoveState(val ids: Set<String>, val deltaUs: Long)

/**
 * The finger during a drag that auto-scrolls at the view's edges (trim, move, reorder). An edge zone scrolls only
 * while the finger heads for that edge or holds there: a finger that comes into a zone from further in scrolls at
 * once (faster the deeper it goes), but a drag that STARTS inside a zone must first move on toward that edge, so
 * dragging inward from near an edge never runs the view the wrong way. Nothing scrolls before the touch slop.
 */
private class EdgeFinger(private val downX: Float, private val width: Float, private val zone: Float, private val slop: Float) {
    var x = downX
        private set
    private var armed = false
    // Where each zone's push begins (none there, full at the edge): the zone's inner border or, for a drag that went
    // down inside the zone, a slop past the down point, until the finger leaves the zone. Never more than half the way
    // to the edge, so a drag that starts right at the edge can still reach full speed there.
    private var leftFrom = if (downX < zone) max(downX - slop, downX / 2) else zone
    private var rightFrom = if (downX > width - zone) min(downX + slop, (downX + width) / 2) else width - zone

    fun moveTo(nx: Float) {
        x = nx
        // Past the touch slop, or on toward an edge the finger started too close to for a full slop.
        if (abs(nx - downX) > slop || nx > rightFrom || nx < leftFrom) armed = true
        if (nx >= zone) leftFrom = zone
        if (nx <= width - zone) rightFrom = width - zone
    }

    /** How hard to scroll: -1 (full speed back) to 1 (full speed on); 0 when not pushing into a zone. */
    fun push(): Float = when {
        !armed -> 0f
        x < leftFrom -> -((leftFrom - x) / max(leftFrom, 1f)).coerceAtMost(1f)
        x > rightFrom -> ((x - rightFrom) / max(width - rightFrom, 1f)).coerceAtMost(1f)
        else -> 0f
    }
}

/**
 * The timeline: a fixed playhead at the centre, a thumbnail main track with transition junctions and a "+",
 * overlay rows (video / stickers / text / audio with waveforms and beats) and a captions row.
 * Gestures: drag scrolls and seeks (with fling), pinch zooms, tap selects, the selected clip's handles trim
 * (snapping with a haptic tick), long-press drags a main clip to reorder or an overlay clip to move it.
 */
@Composable
fun Timeline(
    vm: EditorViewModel,
    project: Project,
    modifier: Modifier = Modifier,
    onAddMain: () -> Unit,
    onAddAudio: () -> Unit,
) {
    val density = LocalDensity.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer(cacheSize = 128)
    val playheadState = vm.playhead.collectAsState()
    val selection by vm.selection.collectAsState()
    val multiOn by vm.multiMode.collectAsState()
    val multiSel by vm.multi.collectAsState()
    val thumbVersion = vm.thumbs.version
    val waveVersion = vm.waves.version

    val dp = density.density
    val rulerH = 24 * dp
    val mainTop = rulerH + 10 * dp
    val mainH = 56 * dp
    // Each lane under the main line gets a 48 dp slot (its label's touch target, and the pitch of the lanes), with
    // its bar drawn centred in it.
    val laneSlot = 48 * dp
    val rowH = 40 * dp
    val capH = 32 * dp
    val handleW = 14 * dp

    // Zoom: pixels per microsecond. 1 s = 64 dp by default.
    var pxPerUs by remember { mutableFloatStateOf(64 * dp / 1_000_000f) }
    val minPxPerUs = 3 * dp / 1_000_000f
    val maxPxPerUs = 1600 * dp / 1_000_000f
    var vScroll by remember { mutableFloatStateOf(0f) }
    var trim by remember { mutableStateOf<TrimState?>(null) }
    var reorder by remember { mutableStateOf<ReorderState?>(null) }
    var move by remember { mutableStateOf<MoveState?>(null) }
    var groupMove by remember { mutableStateOf<GroupMoveState?>(null) }
    // Auto-scroll may take the view past the project's end (to drop a clip later): the playhead stops at the
    // end and this is the rest. Zero outside a drag.
    var overUs by remember { mutableLongStateOf(0L) }
    var snapLineUs by remember { mutableStateOf<Long?>(null) }
    var flingJob by remember { mutableStateOf<Job?>(null) }

    var viewHeight by remember { mutableFloatStateOf(0f) }
    var viewWidth by remember { mutableFloatStateOf(0f) }
    val projectState = rememberUpdatedState(project)
    val selState = rememberUpdatedState(selection)

    fun rows(p: Project): List<Row> {
        val out = mutableListOf(Row(RowKind.MAIN, p.main, mainTop, mainH, laneName(TrackKind.MAIN)))
        // The first slot starts so that the first bar sits 10 dp under the main line.
        var y = mainTop + mainH + 10 * dp - (laneSlot - rowH) / 2 - vScroll
        fun lane(kind: RowKind, t: Track?, h: Float, label: String) {
            out.add(Row(kind, t, y + (laneSlot - h) / 2, h, label, laneSlot)); y += laneSlot
        }
        for (k in LANE_ORDER) for ((i, t) in p.tracks.filter { it.kind == k }.withIndex()) lane(RowKind.TRACK, t, rowH, laneName(k) + if (i > 0) " ${i + 1}" else "")
        if (p.tracks.none { it.kind == TrackKind.AUDIO }) lane(RowKind.ADD_AUDIO, null, rowH, laneName(TrackKind.AUDIO))
        if (p.captions.isNotEmpty()) lane(RowKind.CAPTIONS, null, capH, "Captions")
        return out
    }

    /**
     * The time at the view's centre line: the playhead, plus any auto-scroll past the end. Gestures read the flow
     * itself: [playheadState] only catches up when its collector next runs, so right after a seek (an auto-scroll
     * step, then the dragged clip following the finger in the same frame) it would still give the old time.
     */
    fun viewRef(): Long = vm.playhead.value + overUs

    // ---- auto-scroll at the edges while dragging -----------------------------------------------------
    // A fixed SCREEN speed (deeper into the edge zone = faster, up to 1500 dp/s), so the speed through TIME is
    // that over the zoom: zoomed out travels through time much faster than zoomed in.
    val edgeZone = 56 * dp
    val maxEdgeSpeed = 1500 * dp

    /** Scrolls every frame while the finger pushes into an edge zone; [scrollBy] (px) says whether the view moved. */
    fun autoScroll(finger: EdgeFinger, scrollBy: (Float) -> Boolean): Job = scope.launch {
        var last = 0L
        var scrolling = false
        while (isActive) {
            val now = withFrameNanos { it }
            val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
            last = now
            val v = finger.push() * maxEdgeSpeed
            val moved = v != 0f && dt > 0f && scrollBy(v * dt)
            if (moved && !scrolling) haptics.tick()
            scrolling = moved
        }
    }

    /** How far past the end the view may scroll while dragging (so a clip can be dropped later than the end). */
    fun timeLimit(p: Project): Long = p.durationUs + max(10_000_000L, (viewWidth / 2 / pxPerUs).toLong())

    /** Scrolls the view through time by [px]: seeks the playhead, then goes past the end into [overUs]. */
    fun scrollTime(px: Float): Boolean {
        val p = vm.current ?: return false
        val cur = viewRef()
        val nr = (cur + (px / pxPerUs).toLong()).coerceIn(0L, max(timeLimit(p), cur))
        if (nr == cur) return false
        val d = p.durationUs
        if (nr <= d) { overUs = 0L; vm.seek(nr, false) } else { vm.seek(d, false); overUs = nr - d }
        return true
    }

    /** After a drag: settle the view (exact frame), keeping a spot past the old end if the project grew. */
    fun settleScroll() {
        val target = viewRef()
        overUs = 0L
        vm.seek(target, true)
    }

    fun contentHeight(p: Project): Float {
        val r = rows(p)
        return (r.last().slotBottom + vScroll) - (mainTop + mainH + 10 * dp)
    }

    /** Visual span of a main clip: transitions are shown as the midpoint junction. */
    fun mainVis(p: Project, i: Int): Pair<Long, Long> {
        val clips = p.main.clips
        val c = clips[i]
        val s = c.startUs + (c.transitionIn?.durationUs ?: 0) / 2
        val e = c.endUs - (clips.getOrNull(i + 1)?.transitionIn?.durationUs ?: 0) / 2
        return s to e
    }

    fun clipRect(p: Project, c: Clip, row: Row, ref: Long, cx: Float, offset: Float): Rect {
        val (s, e) = if (row.kind == RowKind.MAIN) mainVis(p, p.main.clips.indexOfFirst { it.id == c.id }) else c.startUs to c.endUs
        val l = cx + (s - ref) * pxPerUs + offset
        val r = cx + (e - ref) * pxPerUs + offset
        return Rect(l, row.top, r, row.bottom)
    }

    fun hitTest(pos: Offset, width: Float): Hit {
        val p = projectState.value
        val ref = viewRef()
        val cx = width / 2
        val rs = rows(p)
        val sel = (selState.value as? Selection.ClipSel)?.let { p.clipById(it.id) }
        val selRow = sel?.let { s -> rs.firstOrNull { r -> r.track?.clips?.any { it.id == s.id } == true } }
        if (sel != null && selRow != null && (selRow.kind == RowKind.MAIN || pos.y > mainTop + mainH)) {
            val rect = clipRect(p, sel, selRow, ref, cx, 0f)
            val slop = 10 * dp
            if (pos.y in rect.top - slop..rect.bottom + slop) {
                if (abs(pos.x - (rect.left - handleW / 2)) < handleW + slop) return Hit.Trim(sel.id, true)
                if (abs(pos.x - (rect.right + handleW / 2)) < handleW + slop) return Hit.Trim(sel.id, false)
            }
            if (sel.hasPicture && pos.y in rect.bottom - 18 * dp..rect.bottom + 6 * dp) {
                for (k in vm.keyTimes(sel)) {
                    val kx = cx + (sel.startUs + k - ref) * pxPerUs
                    if (abs(kx - pos.x) < 14 * dp) return Hit.KeyDiamond(sel.startUs + k)
                }
            }
        }
        for (row in rs) {
            if (row.kind != RowKind.MAIN && pos.y < mainTop + mainH + 4 * dp) continue
            // A lane takes touches across its whole slot (as its label does); the main line a little past its bar.
            val inRow = if (row.kind == RowKind.MAIN) pos.y in row.top - 3 * dp..row.bottom + 3 * dp else pos.y in row.slotTop..row.slotBottom
            if (!inRow) continue
            when (row.kind) {
                RowKind.MAIN -> {
                    val clips = p.main.clips
                    for (i in 1 until clips.size) {
                        val jx = cx + (mainVis(p, i).first - ref) * pxPerUs
                        if (abs(pos.x - jx) < 16 * dp && abs(pos.y - row.centerY) < 18 * dp) return Hit.Junction(clips[i].id)
                    }
                    val endX = cx + (p.main.clips.lastOrNull()?.endUs ?: 0L).minus(ref) * pxPerUs
                    if (pos.x in endX + 6 * dp..endX + 58 * dp) return Hit.Plus
                    for (c in clips) if (pos.x in clipRect(p, c, row, ref, cx, 0f).left..clipRect(p, c, row, ref, cx, 0f).right) return Hit.ClipHit(c.id, row)
                }
                RowKind.TRACK -> for (c in row.track!!.clips) {
                    val r = clipRect(p, c, row, ref, cx, 0f)
                    if (pos.x in r.left..r.right) return Hit.ClipHit(c.id, row)
                }
                RowKind.CAPTIONS -> for (c in p.captions) {
                    val l = cx + (c.startUs - ref) * pxPerUs
                    val r = cx + (c.endUs - ref) * pxPerUs
                    if (pos.x in l..r) return Hit.CaptionHit(c.id)
                }
                RowKind.ADD_AUDIO -> {
                    val l = cx + (0 - ref) * pxPerUs
                    if (pos.x >= l) return Hit.AddAudio
                }
            }
        }
        return Hit.Empty
    }

    // Bring a newly selected clip's row into view (e.g. a clip just added below the visible rows).
    androidx.compose.runtime.LaunchedEffect(selection, project.tracks.size) {
        val id = (selection as? Selection.ClipSel)?.id ?: return@LaunchedEffect
        if (viewHeight <= 0f) return@LaunchedEffect
        val row = rows(project).firstOrNull { r -> r.kind == RowKind.TRACK && r.track?.clips?.any { it.id == id } == true } ?: return@LaunchedEffect
        val visTop = mainTop + mainH + 10 * dp
        val maxV = max(0f, contentHeight(project) - (viewHeight - visTop))
        when {
            row.bottom > viewHeight -> vScroll = (vScroll + row.bottom - viewHeight + 8 * dp).coerceIn(0f, maxV)
            row.top < visTop -> vScroll = (vScroll - (visTop - row.top)).coerceIn(0f, maxV)
        }
    }

    val laneIdx = laneA11yIndex(rows(project), project)
    Row(
        modifier.clipToBounds().semantics {
            isTraversalGroup = true
            // Scrolling the timeline seeks (as dragging it does), so TalkBack can reach clips off screen.
            horizontalScrollAxisRange = ScrollAxisRange(
                value = { playheadState.value * pxPerUs },
                maxValue = { projectState.value.durationUs * pxPerUs },
            )
            verticalScrollAxisRange = ScrollAxisRange(
                value = { vScroll },
                maxValue = { max(0f, contentHeight(projectState.value) - (viewHeight - mainTop - mainH - 10 * dp)) },
            )
            scrollBy { x, y ->
                if (x != 0f) { vm.pause(); vm.seek(vm.playhead.value + (x / pxPerUs).toLong(), true) }
                if (y != 0f) vScroll = (vScroll + y).coerceIn(0f, max(0f, contentHeight(projectState.value) - (viewHeight - mainTop - mainH - 10 * dp)))
                true
            }
        },
    ) {
        // ---- lane labels: a fixed column, scrolling vertically with the lanes (never horizontally) ----------
        Box(
            Modifier.width(LABEL_W).fillMaxHeight().background(Palette.Bg1)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { ch, dy ->
                        ch.consume()
                        val maxV = max(0f, contentHeight(projectState.value) - (viewHeight - mainTop - mainH - 10 * dp))
                        vScroll = (vScroll - dy).coerceIn(0f, maxV)
                    }
                },
        ) {
            val rsL = rows(project)
            val areaTopPx = mainTop + mainH + 4 * dp
            val areaTop = with(density) { areaTopPx.toDp() }
            val mainRow = rsL.first()
            // Each label fills its lane's slot: at least 48 dp tall, level with the bar, touching its neighbours.
            LaneLabel(vm, project, mainRow, laneIdx[mainRow.key] ?: 0, onAddAudio,
                Modifier.offset { IntOffset(0, mainRow.slotTop.roundToInt()) }.height(with(density) { mainRow.slot.toDp() }))
            // Lanes below the main line scroll, clipped under it (as the canvas does).
            Box(Modifier.fillMaxSize().padding(top = areaTop).clipToBounds()) {
                for (row in rsL) {
                    if (row.kind == RowKind.MAIN) continue
                    key(row.key) {
                        LaneLabel(vm, project, row, laneIdx[row.key] ?: 0, onAddAudio,
                            Modifier.offset { IntOffset(0, (row.slotTop - areaTopPx).roundToInt()) }.height(with(density) { row.slot.toDp() }))
                    }
                }
            }
            Box(Modifier.align(Alignment.TopEnd).width(1.dp).fillMaxHeight().background(Palette.Border))
        }
        Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { viewHeight = it.height.toFloat(); viewWidth = it.width.toFloat() }
                // A mouse wheel (DeX, a Bluetooth mouse) zooms; a sideways wheel or trackpad swipe scrolls through time.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.type != PointerEventType.Scroll) continue
                            val d = e.changes.fold(Offset.Zero) { acc, c -> acc + c.scrollDelta }
                            if (d.y != 0f) pxPerUs = (pxPerUs * 1.25f.pow(-d.y)).coerceIn(minPxPerUs, maxPxPerUs)
                            if (d.x != 0f) { vm.pause(); vm.seek(vm.playhead.value + (d.x * 48 * dp / pxPerUs).toLong(), true) }
                            e.changes.forEach { it.consume() }
                        }
                    }
                }
                .pointerInput(Unit) {
                    val touchSlop = viewConfiguration.touchSlop
                    val longPress = viewConfiguration.longPressTimeoutMillis
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        flingJob?.cancel()
                        val w = size.width.toFloat()
                        val hit = hitTest(down.position, w)
                        val p0 = projectState.value

                        // ---- trimming --------------------------------------------------------------------
                        if (hit is Hit.Trim) {
                            down.consume()
                            val base = p0
                            val c0 = base.clipById(hit.clipId) ?: return@awaitEachGesture
                            if (base.trackOf(c0.id)?.locked == true) {
                                // A locked lane's clips can't be trimmed: say so once the finger drags (a tap stays quiet).
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    ch.consume()
                                    if (abs(ch.position.x - down.position.x) > touchSlop) { Errors.toast("This lane is locked"); break }
                                }
                                return@awaitEachGesture
                            }
                            vm.pause()
                            val isMain = base.trackOf(c0.id)?.kind == TrackKind.MAIN
                            val ref0 = viewRef()
                            // The view's time, moved by auto-scroll. A main-track start trim draws the view still (offset by
                            // what was trimmed, see TrimState), so there ref only drives the trim.
                            var ref = ref0
                            val targets = Snap.targets(base, ref0, c0.id)
                            var lastSnap: Long? = null
                            var applied = 0L
                            val finger = EdgeFinger(down.position.x, w, edgeZone, touchSlop)
                            trim = TrimState(c0.id, hit.start, ref, 0f, isMain)
                            haptics.tick()
                            fun fingerUs() = ((finger.x - down.position.x) / pxPerUs).toLong()
                            fun trimmed(d: Long) = if (hit.start) TimelineEdit.trimStart(base, c0.id, d) else TimelineEdit.trimEnd(base, c0.id, d)
                            // How far the edge really moved: the core stops it at the source's end, the minimum length, a neighbour.
                            fun movedBy(now: Clip) = if (hit.start) c0.durationUs - now.durationUs else now.durationUs - c0.durationUs
                            // The edge follows the time under the finger, auto-scroll included.
                            fun apply() {
                                var d = fingerUs() + (ref - ref0)
                                val edge = if (hit.start) c0.startUs + d else c0.endUs + d
                                val tol = (10 * dp / pxPerUs).toLong()
                                val s = Snap.snap(edge, targets, tol)
                                if (s != null) d = s - (if (hit.start) c0.startUs else c0.endUs)
                                if (s != lastSnap) {
                                    if (s != null) haptics.tick()
                                    lastSnap = s
                                }
                                snapLineUs = s
                                val dd = d
                                vm.edit("trim-${c0.id}") { trimmed(dd) }
                                val now = vm.current?.clipById(c0.id) ?: return
                                applied = movedBy(now)
                                trim = TrimState(c0.id, hit.start, ref, if (hit.start && isMain) applied * pxPerUs else 0f, isMain)
                                // Show the edge frame.
                                val previewAt = if (hit.start) now.startUs else (now.endUs - 30_000).coerceAtLeast(now.startUs)
                                vm.player.seekTo(previewAt, false)
                            }
                            val auto = autoScroll(finger) { px ->
                                val from = ref
                                var to = from + (px / pxPerUs).toLong()
                                // Where the view shows ref, it stays within the drag's limits (0 to a little past the end).
                                if (!(hit.start && isMain)) to = to.coerceIn(0L, max(timeLimit(vm.current ?: base), from))
                                if (to == from) return@autoScroll false
                                val ask = fingerUs() + (to - ref0)
                                val can = trimmed(ask).clipById(c0.id)?.let { movedBy(it) } ?: ask
                                if (can == ask) { ref = to; apply(); return@autoScroll true }
                                // The edge reaches its limit (the source runs out, the minimum length, a neighbour): go only as
                                // far as it can follow, so it stays under the finger, and stop there instead of running on
                                // without it. That isn't scrolling (no tick when a jitter lets it catch up a pixel).
                                val fit = ref0 + can - fingerUs()
                                val stop = if (to > from) fit.coerceIn(from, to) else fit.coerceIn(to, from)
                                if (stop != from) { ref = stop; apply() }
                                false
                            }
                            try {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    ch.consume()
                                    finger.moveTo(ch.position.x)
                                    apply()
                                }
                            } finally {
                                auto.cancel()
                            }
                            vm.seal()
                            snapLineUs = null
                            trim = null
                            val endRef = if (hit.start && isMain) ref - applied else ref
                            overUs = 0L
                            vm.seek(endRef, true)
                            return@awaitEachGesture
                        }

                        // ---- decide: tap, drag, pinch or long-press ---------------------------------------
                        val vt = VelocityTracker()
                        vt.addPosition(down.uptimeMillis, down.position)
                        var mode = 0 // 1 tap, 2 drag, 3 pinch
                        var lastEvent: PointerEvent? = null
                        val decided = withTimeoutOrNull(longPress) {
                            while (true) {
                                val ev = awaitPointerEvent()
                                lastEvent = ev
                                if (ev.changes.count { it.pressed } >= 2) { mode = 3; break }
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: run { mode = 1; break }
                                vt.addPosition(ch.uptimeMillis, ch.position)
                                if (!ch.pressed) { mode = 1; break }
                                if ((ch.position - down.position).getDistance() > touchSlop) { mode = 2; break }
                            }
                            true
                        }
                        val multiNow = vm.multiMode.value
                        if (decided == null) {
                            // Long press.
                            when {
                                hit is Hit.ClipHit && hit.row.kind == RowKind.MAIN && p0.main.clips.size > 1 -> {
                                    haptics.long()
                                    // A locked Video lane keeps its order (as a locked layer lane refuses a group move).
                                    if (p0.main.locked) { Errors.toast("This lane is locked"); return@awaitEachGesture }
                                    vm.pause()
                                    val from = p0.main.clips.indexOfFirst { it.id == hit.clipId }
                                    val s = mainH + 6 * dp
                                    val n = p0.main.clips.size
                                    val anchor = down.position.x - from * s - mainH / 2
                                    // The squares scroll (auto-scroll at the edges) within these limits.
                                    val lo = min(anchor, w / 2 - n * s)
                                    val hi = max(anchor, w / 2)
                                    val finger = EdgeFinger(down.position.x, w, edgeZone, touchSlop)
                                    var scrolled = false
                                    reorder = ReorderState(from, anchor, down.position.x, from)
                                    if (!multiNow) vm.selectClip(hit.clipId)
                                    fun upd() {
                                        val r = reorder ?: return
                                        val t = ((finger.x - mainH / 2 - r.anchorX) / s).roundToInt().coerceIn(0, n - 1)
                                        if (t != r.target) haptics.tick()
                                        reorder = r.copy(fingerX = finger.x, target = t)
                                    }
                                    val auto = autoScroll(finger) { px ->
                                        val r = reorder
                                        val na = r?.let { (it.anchorX - px).coerceIn(lo, hi) }
                                        if (r == null || na == r.anchorX) false else { reorder = r.copy(anchorX = na!!); scrolled = true; upd(); true }
                                    }
                                    try {
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                            if (!ch.pressed) break
                                            ch.consume()
                                            finger.moveTo(ch.position.x)
                                            upd()
                                        }
                                    } finally {
                                        auto.cancel()
                                    }
                                    val r = reorder
                                    reorder = null
                                    if (r != null && r.target != r.from) {
                                        vm.edit { TimelineEdit.reorderMain(it, r.from, r.target) }
                                        haptics.confirm()
                                        // After scrolling the strip, bring the moved clip into view.
                                        if (scrolled) vm.current?.main?.clips?.getOrNull(r.target)?.let { vm.seek(it.startUs, true) }
                                    }
                                    return@awaitEachGesture
                                }
                                hit is Hit.ClipHit && hit.row.kind == RowKind.TRACK && multiNow -> {
                                    // Group move: every selected layer clip shifts together, keeping its spacing.
                                    haptics.long()
                                    // Held on a locked lane: refuse before touching the selection.
                                    if (p0.trackOf(hit.clipId)?.locked == true) { Errors.toast("This lane is locked"); return@awaitEachGesture }
                                    vm.pause()
                                    if (hit.clipId !in vm.multi.value) vm.toggleMulti(hit.clipId)
                                    val ids = vm.multi.value
                                    val c = p0.clipById(hit.clipId) ?: return@awaitEachGesture
                                    // Clips on locked lanes stay put (the core skips them too).
                                    val layerTracks = p0.tracks.filter { it.kind != TrackKind.MAIN && !it.locked }
                                    val movers = layerTracks.flatMap { t -> t.clips.filter { it.id in ids } }
                                    if (movers.none { it.id == c.id }) return@awaitEachGesture
                                    val moverIds = movers.mapTo(HashSet()) { it.id }
                                    val minStart = movers.minOf { it.startUs }
                                    val ref0 = viewRef()
                                    // Snap to everything but the clips moving along.
                                    val still = p0.copy(tracks = p0.tracks.map { t -> if (t.kind == TrackKind.MAIN) t else t.copy(clips = t.clips.filter { it.id == c.id || it.id !in moverIds }) })
                                    val targets = Snap.targets(still, ref0, c.id)
                                    var lastSnap: Long? = null
                                    val finger = EdgeFinger(down.position.x, w, edgeZone, touchSlop)
                                    groupMove = GroupMoveState(moverIds, 0L)
                                    // The group follows the time under the finger, auto-scroll included.
                                    fun upd() {
                                        var delta = max(((finger.x - down.position.x) / pxPerUs).toLong() + (viewRef() - ref0), -minStart)
                                        val tol = (10 * dp / pxPerUs).toLong()
                                        val st = c.startUs + delta
                                        val sS = Snap.snap(st, targets, tol)
                                        val sE = Snap.snap(st + c.durationUs, targets, tol)
                                        val snapped = when {
                                            sS != null && (sE == null || abs(sS - st) <= abs(sE - st - c.durationUs)) -> { delta = sS - c.startUs; sS }
                                            sE != null -> { delta = sE - c.durationUs - c.startUs; sE }
                                            else -> null
                                        }
                                        if (snapped != lastSnap) { if (snapped != null) haptics.tick(); lastSnap = snapped }
                                        snapLineUs = snapped
                                        groupMove = GroupMoveState(moverIds, max(delta, -minStart))
                                    }
                                    val auto = autoScroll(finger) { px -> scrollTime(px).also { if (it) upd() } }
                                    try {
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                            if (!ch.pressed) break
                                            ch.consume()
                                            finger.moveTo(ch.position.x)
                                            upd()
                                        }
                                    } finally {
                                        auto.cancel()
                                    }
                                    val g = groupMove
                                    groupMove = null
                                    snapLineUs = null
                                    if (g != null && g.deltaUs != 0L) {
                                        vm.shiftMulti(g.deltaUs)
                                        haptics.confirm()
                                        if (ids.any { id -> p0.main.clips.any { it.id == id } }) Errors.toast("Main-line clips keep their order: only the layers moved")
                                    }
                                    settleScroll()
                                    return@awaitEachGesture
                                }
                                hit is Hit.ClipHit && hit.row.kind == RowKind.TRACK -> {
                                    haptics.long()
                                    // A locked lane's clips stay put (the group move refuses the same way).
                                    if (p0.trackOf(hit.clipId)?.locked == true) { Errors.toast("This lane is locked"); return@awaitEachGesture }
                                    vm.pause()
                                    val c = p0.clipById(hit.clipId) ?: return@awaitEachGesture
                                    vm.selectClip(c.id)
                                    val ref0 = viewRef()
                                    val rs = rows(p0)
                                    // Lanes it can go to: its kind's, except locked ones (never highlighted as a drop target).
                                    val trackRows = rs.withIndex().filter { (_, r) -> r.kind == RowKind.TRACK && r.track?.kind == hit.row.track?.kind && r.track?.locked == false }
                                    val targets = Snap.targets(p0, ref0, c.id)
                                    var lastSnap: Long? = null
                                    val finger = EdgeFinger(down.position.x, w, edgeZone, touchSlop)
                                    var fingerY = down.position.y
                                    move = MoveState(c.id, c.startUs, rs.indexOf(hit.row), down.position.y)
                                    // The clip's start follows the time under the finger, auto-scroll included.
                                    fun upd() {
                                        var start = (c.startUs + (finger.x - down.position.x) / pxPerUs + (viewRef() - ref0)).toLong().coerceAtLeast(0)
                                        val tol = (10 * dp / pxPerUs).toLong()
                                        val sS = Snap.snap(start, targets, tol)
                                        val sE = Snap.snap(start + c.durationUs, targets, tol)
                                        val snapped = when {
                                            sS != null && (sE == null || abs(sS - start) <= abs(sE - start - c.durationUs)) -> { start = sS; sS }
                                            sE != null -> { start = sE - c.durationUs; sE }
                                            else -> null
                                        }
                                        if (snapped != lastSnap) { if (snapped != null) haptics.tick(); lastSnap = snapped }
                                        snapLineUs = snapped
                                        val near = trackRows.minByOrNull { abs(it.value.centerY - fingerY) }
                                        val ri = near?.index ?: rs.indexOf(hit.row)
                                        if (ri != move?.rowIndex) haptics.tick()
                                        move = MoveState(c.id, start.coerceAtLeast(0), ri, fingerY)
                                    }
                                    val auto = autoScroll(finger) { px -> scrollTime(px).also { if (it) upd() } }
                                    try {
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                            if (!ch.pressed) break
                                            ch.consume()
                                            finger.moveTo(ch.position.x)
                                            fingerY = ch.position.y
                                            upd()
                                        }
                                    } finally {
                                        auto.cancel()
                                    }
                                    val m = move
                                    move = null
                                    snapLineUs = null
                                    if (m != null) {
                                        val trackId = rs.getOrNull(m.rowIndex)?.track?.id
                                        vm.edit { TimelineEdit.moveOverlay(it, m.clipId, m.startUs, trackId).first }
                                    }
                                    settleScroll()
                                    return@awaitEachGesture
                                }
                                else -> mode = 2 // treat as a drag/scroll
                            }
                        }

                        if (mode == 1) {
                            when (hit) {
                                is Hit.Junction -> { vm.selectClip(null); vm.openPanel(Panel.Transition(hit.clipId)) }
                                // A locked Video lane takes no new clips: say so before the picker opens.
                                Hit.Plus -> if (projectState.value.main.locked) Errors.toast("This lane is locked") else onAddMain()
                                Hit.AddAudio -> onAddAudio()
                                is Hit.KeyDiamond -> { vm.pause(); vm.seek(hit.timeUs, true); haptics.tick() }
                                is Hit.ClipHit -> if (multiNow) {
                                    // Multi-select: a tap adds the clip or takes it out.
                                    vm.toggleMulti(hit.clipId)
                                    haptics.tick()
                                } else {
                                    val cur = (selState.value as? Selection.ClipSel)?.id
                                    vm.selectClip(if (cur == hit.clipId) null else hit.clipId)
                                }
                                is Hit.CaptionHit -> if (multiNow) {
                                    Errors.toast("Captions are edited in Captions, not in a multi-selection")
                                } else {
                                    val cur = (selState.value as? Selection.CaptionSel)?.id
                                    vm.select(if (cur == hit.id) Selection.None else Selection.CaptionSel(hit.id))
                                    val cap = projectState.value.captions.firstOrNull { it.id == hit.id }
                                    if (cap != null && cur != hit.id) { vm.pause(); vm.seek(cap.startUs, true) }
                                }
                                else -> if (!multiNow) vm.selectClip(null)
                            }
                            return@awaitEachGesture
                        }

                        // ---- drag (scroll / vertical rows) and pinch ---------------------------------------
                        vm.pause()
                        var pinching = mode == 3
                        var lastDist = 0f
                        var axis = 0 // 1 horizontal, 2 vertical
                        var prev = lastEvent?.changes?.firstOrNull { it.id == down.id }?.position ?: down.position
                        if (!pinching) {
                            val d = prev - down.position
                            axis = if (abs(d.x) >= abs(d.y) || down.position.y < mainTop + mainH) 1 else 2
                            // Apply what moved past the slop.
                            if (axis == 1) vm.seek(vm.playhead.value - ((d.x) / pxPerUs).toLong(), false)
                            else vScroll = (vScroll - d.y).coerceIn(0f, max(0f, contentHeight(projectState.value) - (size.height - mainTop - mainH - 10 * dp)))
                        }
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                val a = pressed[0].position
                                val b = pressed[1].position
                                val dist = hypot(a.x - b.x, a.y - b.y)
                                if (!pinching || lastDist == 0f) { pinching = true; lastDist = dist; continue }
                                val z = dist / lastDist
                                lastDist = dist
                                pxPerUs = (pxPerUs * z).coerceIn(minPxPerUs, maxPxPerUs)
                                ev.changes.forEach { it.consume() }
                                continue
                            }
                            if (pinching) {
                                // One finger left after a pinch: keep it from jumping.
                                pinching = false
                                lastDist = 0f
                                prev = pressed[0].position
                                axis = 1
                                continue
                            }
                            val ch = pressed.firstOrNull { it.id == down.id } ?: pressed[0]
                            vt.addPosition(ch.uptimeMillis, ch.position)
                            val delta = ch.position - prev
                            prev = ch.position
                            ch.consume()
                            if (axis == 1) {
                                // The flow, not playheadState: two moves between frames must both count.
                                vm.seek(vm.playhead.value - (delta.x / pxPerUs).toLong(), false)
                            } else {
                                val maxV = max(0f, contentHeight(projectState.value) - (size.height - mainTop - mainH - 10 * dp))
                                vScroll = (vScroll - delta.y).coerceIn(0f, maxV)
                            }
                        }
                        if (axis == 1 && !pinching) {
                            val v = vt.calculateVelocity().x
                            if (abs(v) > 300f) {
                                flingJob = scope.launch {
                                    var last = 0f
                                    AnimationState(0f, -v).animateDecay(exponentialDecay(frictionMultiplier = 1.2f)) {
                                        val dv = value - last
                                        last = value
                                        vm.seek(vm.playhead.value + (dv / pxPerUs).toLong(), false)
                                    }
                                    vm.seek(vm.playhead.value, true)
                                }
                            } else vm.seek(vm.playhead.value, true)
                        } else vm.seek(vm.playhead.value, true)
                    }
                },
        ) {
            // Reading these redraws when frames, peaks or the playhead change.
            thumbVersion.intValue
            waveVersion.intValue
            val p = project
            val w = size.width
            val cx = w / 2
            val tr = trim
            val ref = tr?.refUs ?: (playheadState.value + overUs)
            val offset = tr?.offsetPx ?: 0f
            fun xOf(t: Long) = cx + (t - ref) * pxPerUs + offset
            // The time span on screen, with a second to spare: a main-track start trim's offset shifts it (by however
            // much has been trimmed, which auto-scroll can make tens of seconds).
            val shown = ref - (offset / pxPerUs).toLong()
            val tLeft = shown - (cx / pxPerUs).toLong() - 1_000_000
            val tRight = shown + (cx / pxPerUs).toLong() + 1_000_000
            val selId = (selection as? Selection.ClipSel)?.id
            val selCap = (selection as? Selection.CaptionSel)?.id
            val rs = rows(p)
            val gm = groupMove

            drawRuler(this, ref, pxPerUs, cx, rulerH, offset, measurer, p.durationUs)

            // ---- rows below the main track (scrolling, clipped) ----
            clipRect(top = mainTop + mainH + 4 * dp) {
                for ((ri, row) in rs.withIndex()) {
                    if (row.kind == RowKind.MAIN) continue
                    if (row.bottom < mainTop + mainH || row.top > size.height) continue
                    when (row.kind) {
                        RowKind.TRACK -> {
                            for (c in row.track!!.clips) {
                                if (move?.clipId == c.id) continue
                                // A group move draws its clips where they are going.
                                val d = if (gm != null && c.id in gm.ids) gm.deltaUs else 0L
                                if (c.endUs + d < tLeft || c.startUs + d > tRight) continue
                                val r = Rect(xOf(c.startUs + d), row.top, xOf(c.endUs + d), row.bottom)
                                drawOverlayClip(this, vm, p, c, r, measurer, c.id == selId, pxPerUs, ref, cx, alpha = if (d != 0L) 0.85f else 1f)
                                if (multiOn) drawMultiMark(this, r, c.id in multiSel, dp)
                            }
                            // A hidden or locked lane is dimmed.
                            if (row.track.hidden || row.track.locked) drawRect(Palette.Bg0.copy(alpha = 0.45f), Offset(0f, row.top), Size(w, row.height))
                        }
                        RowKind.CAPTIONS -> for (c in p.captions) {
                            if (c.endUs < tLeft || c.startUs > tRight) continue
                            val r = Rect(xOf(c.startUs) + 1 * dp, row.top, xOf(c.endUs) - 1 * dp, row.bottom)
                            if (r.width < 1f) continue
                            val sel = c.id == selCap
                            drawRoundRect(Palette.Caption.copy(alpha = if (sel) 0.45f else 0.22f), r.topLeft, r.size, CornerRadius(6 * dp))
                            if (sel) drawRoundRect(Color.White, r.topLeft, r.size, CornerRadius(6 * dp), style = Stroke(2 * dp))
                            drawLabel(this, measurer, c.text.replace('\n', ' '), r, 12.sp, Palette.Text)
                        }
                        RowKind.ADD_AUDIO -> {
                            val l = max(xOf(0), 0f)
                            val r = Rect(l, row.top, w, row.bottom)
                            drawRoundRect(Palette.Surface1, Offset(xOf(0), row.top), Size(max(w - xOf(0), 0f), row.height), CornerRadius(8 * dp))
                            drawLabel(this, measurer, "+  Add audio", Rect(xOf(0) + 8 * dp, r.top, w, r.bottom), 13.sp, Palette.Muted)
                        }
                        RowKind.MAIN -> Unit
                    }
                    // Hover highlight while moving onto this row.
                    if (move != null && move!!.rowIndex == ri) drawRect(Palette.Accent.copy(alpha = 0.08f), Offset(0f, row.top - 2 * dp), Size(w, row.height + 4 * dp))
                }
                // The clip being moved.
                move?.let { m ->
                    val c = p.clipById(m.clipId)
                    val row = rs.getOrNull(m.rowIndex)
                    if (c != null && row != null) {
                        val r = Rect(xOf(m.startUs), row.top, xOf(m.startUs + c.durationUs), row.bottom)
                        drawOverlayClip(this, vm, p, c, r, measurer, true, pxPerUs, ref, cx, alpha = 0.85f)
                    }
                }
            }

            // ---- main track ----
            val main = p.main.clips
            val mainRow = rs.first()
            val reo = reorder
            if (reo == null) {
                for ((i, c) in main.withIndex()) {
                    val (s, e) = mainVis(p, i)
                    if (e < tLeft || s > tRight) continue
                    val r = Rect(xOf(s) + 1 * dp, mainRow.top, xOf(e) - 1 * dp, mainRow.bottom)
                    drawMainClip(this, vm, p, c, r, mainH, pxPerUs, measurer)
                    if (multiOn) drawMultiMark(this, r, c.id in multiSel, dp)
                }
                if (p.main.hidden || p.main.locked) drawRect(Palette.Bg0.copy(alpha = 0.45f), Offset(0f, mainRow.top), Size(w, mainRow.height))
                // Junctions.
                for (i in 1 until main.size) {
                    val jx = xOf(mainVis(p, i).first)
                    if (jx < -40 * dp || jx > w + 40 * dp) continue
                    drawJunction(this, Offset(jx, mainRow.centerY), main[i].transitionIn != null, dp)
                }
                // "+" after the last clip.
                val endX = xOf(main.lastOrNull()?.endUs ?: 0)
                val plus = Rect(endX + 14 * dp, mainRow.centerY - 20 * dp, endX + 54 * dp, mainRow.centerY + 20 * dp)
                drawRoundRect(Color.White, plus.topLeft, plus.size, CornerRadius(8 * dp))
                drawLine(Palette.Bg0, Offset(plus.center.x - 8 * dp, plus.center.y), Offset(plus.center.x + 8 * dp, plus.center.y), 2.5f * dp, StrokeCap.Round)
                drawLine(Palette.Bg0, Offset(plus.center.x, plus.center.y - 8 * dp), Offset(plus.center.x, plus.center.y + 8 * dp), 2.5f * dp, StrokeCap.Round)
            } else {
                // Reorder mode: squares.
                val s = mainH + 6 * dp
                val others = main.indices.filter { it != reo.from }.toMutableList()
                val slots = others.toMutableList<Int?>().apply { add(reo.target, null) }
                for ((slot, idx) in slots.withIndex()) {
                    if (idx == null) continue
                    val x = reo.anchorX + slot * s
                    drawSquareThumb(this, vm, p, main[idx], Rect(x, mainRow.top, x + mainH, mainRow.bottom), dp, 1f)
                }
                val fx = reo.fingerX - mainH / 2
                val lift = Rect(fx - 4 * dp, mainRow.top - 6 * dp, fx + mainH + 4 * dp, mainRow.bottom + 2 * dp)
                drawRoundRect(Color.Black.copy(alpha = 0.4f), lift.topLeft + Offset(0f, 4 * dp), lift.size, CornerRadius(8 * dp))
                drawSquareThumb(this, vm, p, main[reo.from], lift, dp, 1f)
                drawRoundRect(Color.White, lift.topLeft, lift.size, CornerRadius(8 * dp), style = Stroke(2 * dp))
            }

            // ---- selection on the main track / rows: border, handles, keyframes ----
            if (selId != null && reo == null && move == null) {
                val c = p.clipById(selId)
                val row = rs.firstOrNull { r -> r.track?.clips?.any { it.id == selId } == true }
                if (c != null && row != null && (row.kind == RowKind.MAIN || row.bottom > mainTop + mainH)) {
                    val r = if (row.kind == RowKind.MAIN) {
                        val (s, e) = mainVis(p, main.indexOf(c))
                        Rect(xOf(s), row.top, xOf(e), row.bottom)
                    } else Rect(xOf(c.startUs), row.top, xOf(c.endUs), row.bottom)
                    val clipTop = if (row.kind == RowKind.MAIN) 0f else mainTop + mainH + 4 * dp
                    clipRect(top = clipTop) {
                        drawSelection(this, r, handleW, dp)
                        // Duration badge.
                        val badgeL = if (row.kind == RowKind.MAIN) r.left + 4 * dp else max(r.left + 4 * dp, r.right - 52 * dp)
                        drawLabel(this, measurer, formatSeconds(c.durationUs), Rect(badgeL, r.top, badgeL + 76 * dp, r.top + 16 * dp), 10.sp, Color.White, bg = Color(0x99000000))
                        if (c.hasPicture) {
                            for (k in vm.keyTimes(c)) {
                                val kx = xOf(c.startUs + k)
                                val near = abs(c.startUs + k - playheadState.value) <= vm.keyTolUs
                                drawDiamond(this, Offset(kx, r.bottom - 7 * dp), 5 * dp, if (near) Palette.Keyframe else Color.White)
                            }
                        }
                    }
                }
            }

            // ---- snap guide and playhead ----
            snapLineUs?.let { t ->
                val x = xOf(t)
                drawLine(Palette.Keyframe, Offset(x, rulerH), Offset(x, size.height), 1.5f * dp)
            }
            drawLine(Color.White, Offset(cx, rulerH - 6 * dp), Offset(cx, size.height), 2 * dp)
            val tri = Path().apply {
                moveTo(cx - 6 * dp, rulerH - 12 * dp); lineTo(cx + 6 * dp, rulerH - 12 * dp); lineTo(cx, rulerH - 4 * dp); close()
            }
            drawPath(tri, Color.White)
        }

        // ---- accessibility: invisible nodes over the canvas ----------------------------------------------
        // Each clip, caption, junction and keyframe gets a node where it is drawn, so TalkBack can find it by
        // touch and step through it in order. Items off screen have no visible node: the timeline is a
        // scrollable container (below), so TalkBack scrolls it (seeking) to reach them, as in a list.
        // Positions are read in the layout phase: playback doesn't recompose this.
        val a11yRects = remember(dp) {
            derivedStateOf {
                val p = projectState.value
                val w = viewWidth
                val h = viewHeight
                val out = HashMap<String, IntRect>()
                if (w <= 0f || h <= 0f) return@derivedStateOf out
                val ref = playheadState.value + overUs
                val cx = w / 2
                fun xOf(t: Long) = cx + (t - ref) * pxPerUs
                // Rows under the main track scroll and are clipped below it.
                val areaTop = mainTop + mainH + 4 * dp
                fun put(key: String, l: Float, t: Float, r: Float, b: Float, clipTop: Float = 0f) {
                    val l2 = max(l, 0f)
                    val r2 = min(r, w)
                    val t2 = max(t, clipTop)
                    val b2 = min(b, h)
                    if (r2 - l2 >= 1f && b2 - t2 >= 1f) out[key] = IntRect(l2.roundToInt(), t2.roundToInt(), r2.roundToInt(), b2.roundToInt())
                }
                val rs = rows(p)
                for (row in rs) {
                    when (row.kind) {
                        RowKind.MAIN -> {
                            val clips = p.main.clips
                            for (i in clips.indices) mainVis(p, i).let { (s, e) -> put(clips[i].id, xOf(s), row.top, xOf(e), row.bottom) }
                            // Junctions in the middle band, so they never hide a whole clip.
                            for (i in 1 until clips.size) {
                                val jx = xOf(mainVis(p, i).first)
                                put("j:" + clips[i].id, jx - 14 * dp, row.centerY - 12 * dp, jx + 14 * dp, row.centerY + 12 * dp)
                            }
                            val endX = xOf(clips.lastOrNull()?.endUs ?: 0)
                            put("plus", endX + 14 * dp, row.centerY - 20 * dp, endX + 54 * dp, row.centerY + 20 * dp)
                        }
                        RowKind.TRACK -> for (c in row.track!!.clips) put(c.id, xOf(c.startUs), row.top, xOf(c.endUs), row.bottom, areaTop)
                        RowKind.CAPTIONS -> for (c in p.captions) put("c:" + c.id, xOf(c.startUs), row.top, xOf(c.endUs), row.bottom, areaTop)
                        RowKind.ADD_AUDIO -> put("addAudio", xOf(0), row.top, w, row.bottom, areaTop)
                    }
                }
                // Keyframes of the selected clip, in the bottom band of its row.
                val sel = (selState.value as? Selection.ClipSel)?.let { p.clipById(it.id) }
                val selRow = sel?.let { c -> rs.firstOrNull { r -> r.track?.clips?.any { it.id == c.id } == true } }
                if (sel != null && selRow != null && sel.hasPicture) {
                    for (k in vm.keyTimes(sel)) {
                        val kx = xOf(sel.startUs + k)
                        put("k:$k", kx - 12 * dp, selRow.bottom - 16 * dp, kx + 12 * dp, selRow.bottom, if (selRow.kind == RowKind.MAIN) 0f else areaTop)
                    }
                }
                // The playhead, over the ruler.
                put("playhead", cx - 24 * dp, 0f, cx + 24 * dp, rulerH)
                out
            }
        }

        // A node with nowhere to be on screen goes far outside it (a click action would otherwise give
        // even an empty node a 48 dp touch box at the corner).
        fun Modifier.a11yAt(key: String): Modifier = this
            .offset { a11yRects.value[key]?.topLeft ?: IntOffset(-100_000, -100_000) }
            .layout { m, _ ->
                val r = a11yRects.value[key]
                val w = r?.width?.coerceAtLeast(0) ?: 0
                val h = r?.height?.coerceAtLeast(0) ?: 0
                val pl = m.measure(Constraints.fixed(w, h))
                layout(w, h) { pl.place(0, 0) }
            }

        fun act(name: String, f: () -> Boolean) = CustomAccessibilityAction(name, f)
        // Actions on a clip whose lane is locked are refused out loud (TalkBack reads the toast), as gestures are.
        fun lockedLane(id: String): Boolean {
            val locked = vm.current?.trackOf(id)?.locked == true
            if (locked) Errors.toast("This lane is locked")
            return locked
        }
        fun trimBy(id: String, start: Boolean, d: Long): Boolean {
            if (lockedLane(id)) return false
            val before = vm.current?.clipById(id) ?: return false
            vm.pause()
            vm.edit { if (start) TimelineEdit.trimStart(it, id, d) else TimelineEdit.trimEnd(it, id, d) }
            val ok = vm.current?.clipById(id) != before
            if (!ok) Errors.toast("Can't trim further")
            return ok
        }
        fun splitAt(id: String): Boolean {
            if (lockedLane(id)) return false
            vm.selectClip(id)
            vm.splitSelected()
            return true
        }
        fun delete(id: String): Boolean {
            if (lockedLane(id)) return false
            vm.selectClip(id)
            vm.deleteSelected()
            val gone = vm.current?.clipById(id) == null
            if (gone) Errors.toast("Clip deleted")
            return gone
        }
        // Main line: Move earlier / later.
        fun moveMain(from: Int, to: Int): Boolean {
            val p0 = vm.current ?: return false
            if (p0.main.locked) { Errors.toast("This lane is locked"); return false }
            vm.edit { pr -> TimelineEdit.reorderMain(pr, from, to) }
            return vm.current !== p0
        }
        // A layer clip on its own.
        fun moveTo(id: String, start: Long): Boolean {
            if (lockedLane(id)) return false
            val cur = vm.current?.clipById(id) ?: return false
            vm.edit { pr -> TimelineEdit.moveOverlay(pr, id, start.coerceAtLeast(0)).first }
            return vm.current?.clipById(id)?.startUs != cur.startUs
        }
        // The group move for TalkBack (others hold and drag one clip): the multi-selection's layer clips shift
        // together by [delta] (given their earliest start), keeping their spacing, in one undo step. Clips on locked
        // lanes stay put, and main-line clips keep their order, as in the drag.
        fun moveGroup(id: String, delta: (earliestUs: Long) -> Long): Boolean {
            if (lockedLane(id)) return false
            val p0 = vm.current ?: return false
            val ids = vm.multi.value
            val movers = p0.tracks.filter { it.kind != TrackKind.MAIN && !it.locked }.flatMap { t -> t.clips.filter { it.id in ids } }
            if (movers.isEmpty()) return false
            vm.shiftMulti(delta(movers.minOf { it.startUs }))
            if (vm.current === p0) return false
            if (ids.any { sid -> p0.main.clips.any { it.id == sid } }) Errors.toast("Main-line clips keep their order: only the layers moved")
            return true
        }

        val p = project
        val selId = (selection as? Selection.ClipSel)?.id
        val selCapId = (selection as? Selection.CaptionSel)?.id
        // Traversal: each lane's label (a heading, in the label column) then its items, lane by lane.
        var order = (laneIdx["lane:main"] ?: 0) + 1
        // Main track.
        val mainClips = p.main.clips
        for ((i, c) in mainClips.withIndex()) key(c.id) {
            val isSel = if (multiOn) c.id in multiSel else c.id == selId
            val label = "${clipKindName(c.kind)} clip ${i + 1}, ${spokenTime(c.startUs)} to ${spokenTime(c.endUs)}" + clipExtra(c)
            val idx = order++
            Box(Modifier.a11yAt(c.id).semantics {
                role = Role.Button
                contentDescription = label
                if (isSel) selected = true // announced only when true, not "not selected" on every clip
                traversalIndex = idx.toFloat()
                onClick(if (isSel) "Deselect" else "Select") { if (multiOn) vm.toggleMulti(c.id) else vm.selectClip(if (isSel) null else c.id); true }
                customActions = buildList {
                    add(act("Split at playhead") { splitAt(c.id) })
                    add(act("Delete") { delete(c.id) })
                    add(act("Trim start +0.1 seconds") { trimBy(c.id, true, 100_000) })
                    add(act("Trim start -0.1 seconds") { trimBy(c.id, true, -100_000) })
                    add(act("Trim end +0.1 seconds") { trimBy(c.id, false, 100_000) })
                    add(act("Trim end -0.1 seconds") { trimBy(c.id, false, -100_000) })
                    if (i > 0) add(act("Move earlier") { moveMain(i, i - 1) })
                    if (i < mainClips.lastIndex) add(act("Move later") { moveMain(i, i + 1) })
                    add(act("Move playhead to clip start") { vm.pause(); vm.seek(c.startUs, true); true })
                    if (i > 0) add(act("Transition before this clip") { vm.selectClip(null); vm.openPanel(Panel.Transition(c.id)); true })
                    if (isSel) keyframeActions(vm, c)?.let { addAll(it) }
                }
            })
        }
        // Transition junctions (visible ones) and the add button.
        for (i in 1 until mainClips.size) key("j:" + mainClips[i].id) {
            val c = mainClips[i]
            val name = c.transitionIn?.let { t -> com.videotbd.engine.TransitionCatalog.all.firstOrNull { it.id == t.type }?.name ?: t.type } ?: "none"
            val idx = order++
            Box(Modifier.a11yAt("j:" + c.id).semantics {
                role = Role.Button
                contentDescription = "Transition between clips $i and ${i + 1}, $name"
                traversalIndex = idx.toFloat()
                onClick("Edit transition") { vm.selectClip(null); vm.openPanel(Panel.Transition(c.id)); true }
            })
        }
        Box(Modifier.a11yAt("plus").semantics {
            role = Role.Button
            contentDescription = "Add clips"
            traversalIndex = (order++).toFloat()
            onClick {
                if (vm.current?.main?.locked == true) { Errors.toast("This lane is locked"); false } else { onAddMain(); true }
            }
        })
        // Image, overlay, text and audio lanes, in display order.
        for (row in rows(p)) {
            if (row.kind != RowKind.TRACK) continue
            val t = row.track!!
            order = (laneIdx[row.key] ?: order) + 1
            for ((i, c) in t.clips.sortedBy { it.startUs }.withIndex()) key(c.id) {
                val isSel = if (multiOn) c.id in multiSel else c.id == selId
                val inGroup = multiOn && c.id in multiSel
                val label = "${trackPrefix(t.kind, c.kind)}${clipKindName(c.kind)} clip ${i + 1}, ${spokenTime(c.startUs)} to ${spokenTime(c.endUs)}" + clipExtra(c)
                val idx = order++
                Box(Modifier.a11yAt(c.id).semantics {
                    role = Role.Button
                    contentDescription = label
                    if (isSel) selected = true // announced only when true, not "not selected" on every clip
                    traversalIndex = idx.toFloat()
                    onClick(if (isSel) "Deselect" else "Select") { if (multiOn) vm.toggleMulti(c.id) else vm.selectClip(if (isSel) null else c.id); true }
                    customActions = buildList {
                        add(act("Split at playhead") { splitAt(c.id) })
                        add(act("Delete") { delete(c.id) })
                        add(act("Trim start +0.1 seconds") { trimBy(c.id, true, 100_000) })
                        add(act("Trim start -0.1 seconds") { trimBy(c.id, true, -100_000) })
                        add(act("Trim end +0.1 seconds") { trimBy(c.id, false, 100_000) })
                        add(act("Trim end -0.1 seconds") { trimBy(c.id, false, -100_000) })
                        if (inGroup) {
                            // In a multi-selection the moves take the whole selection along, as dragging one clip does.
                            add(act("Move selection earlier 0.5 seconds") { moveGroup(c.id) { -500_000L } })
                            add(act("Move selection later 0.5 seconds") { moveGroup(c.id) { 500_000L } })
                            add(act("Move selection to playhead") { moveGroup(c.id) { earliest -> vm.playhead.value - earliest } })
                        } else {
                            add(act("Move earlier 0.5 seconds") { moveTo(c.id, (vm.current?.clipById(c.id)?.startUs ?: c.startUs) - 500_000) })
                            add(act("Move later 0.5 seconds") { moveTo(c.id, (vm.current?.clipById(c.id)?.startUs ?: c.startUs) + 500_000) })
                            add(act("Move to playhead") { moveTo(c.id, vm.playhead.value) })
                        }
                        add(act("Move playhead to clip start") { vm.pause(); vm.seek(c.startUs, true); true })
                        if (isSel) keyframeActions(vm, c)?.let { addAll(it) }
                    }
                })
            }
        }
        if (p.tracks.none { it.kind == TrackKind.AUDIO }) order = (laneIdx["lane:addAudio"] ?: order) + 1
        if (p.tracks.none { it.kind == TrackKind.AUDIO }) Box(Modifier.a11yAt("addAudio").semantics {
            role = Role.Button
            contentDescription = "Add audio"
            traversalIndex = (order++).toFloat()
            onClick { onAddAudio(); true }
        })
        // Captions.
        if (p.captions.isNotEmpty()) order = (laneIdx["lane:captions"] ?: order) + 1
        for ((i, c) in p.captions.withIndex()) key("c:" + c.id) {
            val isSel = c.id == selCapId
            val idx = order++
            Box(Modifier.a11yAt("c:" + c.id).semantics {
                role = Role.Button
                contentDescription = "Caption ${i + 1}, ${c.text.replace('\n', ' ')}, ${spokenTime(c.startUs)} to ${spokenTime(c.endUs)}"
                if (isSel) selected = true // announced only when true, not "not selected" on every clip
                traversalIndex = idx.toFloat()
                onClick(if (isSel) "Deselect" else "Select") {
                    // As with a touch: a multi-selection holds clips only, so say why the caption isn't selected.
                    if (multiOn && !isSel) Errors.toast("Captions are edited in Captions, not in a multi-selection")
                    vm.select(if (isSel) Selection.None else Selection.CaptionSel(c.id))
                    if (!isSel) { vm.pause(); vm.seek(c.startUs, true) }
                    true
                }
            })
        }
        // Keyframe diamonds of the selected clip.
        val selClip = selId?.let { p.clipById(it) }
        if (selClip != null && selClip.hasPicture) for (k in vm.keyTimes(selClip)) key("k:$k") {
            val idx = order++
            Box(Modifier.a11yAt("k:$k").semantics {
                role = Role.Button
                contentDescription = "Keyframe at ${spokenTime(selClip.startUs + k)}"
                traversalIndex = idx.toFloat()
                onClick("Move playhead here") { vm.pause(); vm.seek(selClip.startUs + k, true); true }
            })
        }
        // The playhead scrubber.
        PlayheadNode(Modifier.a11yAt("playhead"), vm, p.durationUs)
        }
    }
}

/** The playhead scrubber node: its own scope, so playback recomposes only this. */
@Composable
private fun PlayheadNode(modifier: Modifier, vm: EditorViewModel, durationUs: Long) {
    val ph by vm.playhead.collectAsState()
    Box(modifier.playheadSemantics(vm, ph, durationUs).semantics { traversalIndex = -1f })
}

private fun clipKindName(k: ClipKind) = when (k) {
    ClipKind.VIDEO -> "Video"
    ClipKind.IMAGE -> "Photo"
    ClipKind.AUDIO -> "Audio"
    ClipKind.TEXT -> "Text"
    ClipKind.STICKER -> "Sticker"
    ClipKind.COLOR -> "Colour"
    ClipKind.ADJUSTMENT -> "Adjustment"
}

/** Spoken prefix for a layer clip: "Overlay video clip" on an Overlay lane (photos and stickers say what they are). */
private fun trackPrefix(t: TrackKind, k: ClipKind) = if (t == TrackKind.OVERLAY && (k == ClipKind.VIDEO || k == ClipKind.IMAGE)) "Overlay " else ""

/** What else a clip's spoken label says: its text, a changed speed, muted. */
private fun clipExtra(c: Clip): String = buildString {
    if (c.kind == ClipKind.TEXT) c.text?.text?.takeIf { it.isNotBlank() }?.let { append(", \"${it.replace('\n', ' ').take(60)}\"") }
    if (c.speedCurve.isNotEmpty()) append(", speed curve") else if (abs(c.speed - 1f) > 0.001f) append(", speed ${com.videotbd.app.ui.spokenValue(formatSpeed(c.speed))}")
    if (c.audio.muted) append(", muted")
}

/** Previous / next keyframe of the selected clip, for its node's actions. */
private fun keyframeActions(vm: EditorViewModel, c: Clip): List<CustomAccessibilityAction>? {
    if (!c.hasPicture) return null
    val keys = vm.keyTimes(c)
    if (keys.isEmpty()) return null
    return listOf(
        CustomAccessibilityAction("Previous keyframe") {
            val t = vm.playhead.value - c.startUs
            val k = keys.lastOrNull { it < t - vm.keyTolUs } ?: return@CustomAccessibilityAction false
            vm.pause(); vm.seek(c.startUs + k, true); true
        },
        CustomAccessibilityAction("Next keyframe") {
            val t = vm.playhead.value - c.startUs
            val k = keys.firstOrNull { it > t + vm.keyTolUs } ?: return@CustomAccessibilityAction false
            vm.pause(); vm.seek(c.startUs + k, true); true
        },
    )
}

// ---- drawing helpers ------------------------------------------------------------------------------

private val labelStyleCache = HashMap<Pair<Float, Color>, TextStyle>()

private fun drawLabel(
    ds: DrawScope, measurer: androidx.compose.ui.text.TextMeasurer, text: String, r: Rect, size: androidx.compose.ui.unit.TextUnit,
    color: Color, bg: Color? = null, bold: Boolean = false,
) = with(ds) {
    val pad = 6.dp.toPx()
    val avail = (min(r.right, this.size.width) - max(r.left, 0f) - pad * 2).toInt()
    if (avail < 12.dp.toPx()) return@with
    val style = TextStyle(fontSize = size, color = color, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium)
    val layout = measurer.measure(text, style, overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = avail))
    val x = max(r.left, 0f) + pad
    val y = r.top + (r.height - layout.size.height) / 2
    if (bg != null) drawRoundRect(bg, Offset(x - 3.dp.toPx(), y), Size(layout.size.width + 6.dp.toPx(), layout.size.height.toFloat()), CornerRadius(4.dp.toPx()))
    drawText(layout, topLeft = Offset(x, y))
}

private fun drawRuler(ds: DrawScope, ref: Long, pxPerUs: Float, cx: Float, h: Float, offset: Float, measurer: androidx.compose.ui.text.TextMeasurer, durationUs: Long) = with(ds) {
    val steps = longArrayOf(100_000, 250_000, 500_000, 1_000_000, 2_000_000, 5_000_000, 10_000_000, 15_000_000, 30_000_000, 60_000_000, 120_000_000, 300_000_000, 600_000_000)
    val minPx = 72.dp.toPx()
    val step = steps.firstOrNull { it * pxPerUs >= minPx } ?: steps.last()
    val tL = ref - ((cx + offset) / pxPerUs).toLong()
    val tR = ref + ((size.width - cx - offset) / pxPerUs).toLong()
    var t = max(0L, (tL / step) * step)
    val style = TextStyle(fontSize = 10.sp, color = Palette.Muted)
    while (t <= tR + step) {
        val x = cx + (t - ref) * pxPerUs + offset
        val label = if (step < 1_000_000) "%d:%02d.%d".format(t / 60_000_000, t / 1_000_000 % 60, t / 100_000 % 10) else "%d:%02d".format(t / 60_000_000, t / 1_000_000 % 60)
        val lay = measurer.measure(label, style)
        drawText(lay, topLeft = Offset(x - lay.size.width / 2f, 2.dp.toPx()))
        // Minor dot between labels.
        val mx = x + step * pxPerUs / 2
        drawCircle(Palette.Border, 1.5.dp.toPx(), Offset(mx, h / 2 + 2.dp.toPx()))
        t += step
    }
}

private fun drawJunction(ds: DrawScope, c: Offset, has: Boolean, dp: Float) = with(ds) {
    val s = 22 * dp
    val r = Rect(c.x - s / 2, c.y - s / 2, c.x + s / 2, c.y + s / 2)
    drawRoundRect(if (has) Palette.Accent else Color.White, r.topLeft, r.size, CornerRadius(5 * dp))
    val col = if (has) Palette.OnAccent else Palette.Bg0
    if (has) {
        // A bow tie: the transition mark.
        val path = Path().apply {
            moveTo(r.left + 5 * dp, r.top + 6 * dp); lineTo(c.x, c.y); lineTo(r.left + 5 * dp, r.bottom - 6 * dp); close()
            moveTo(r.right - 5 * dp, r.top + 6 * dp); lineTo(c.x, c.y); lineTo(r.right - 5 * dp, r.bottom - 6 * dp); close()
        }
        drawPath(path, col)
    } else {
        drawLine(col, Offset(c.x, r.top + 5 * dp), Offset(c.x, r.bottom - 5 * dp), 2 * dp, StrokeCap.Round)
    }
}

private fun drawDiamond(ds: DrawScope, c: Offset, r: Float, color: Color) = with(ds) {
    val path = Path().apply { moveTo(c.x, c.y - r); lineTo(c.x + r, c.y); lineTo(c.x, c.y + r); lineTo(c.x - r, c.y); close() }
    drawPath(path, color)
    drawPath(path, Color.Black.copy(alpha = 0.6f), style = Stroke(1f))
}

private fun drawSelection(ds: DrawScope, r: Rect, handleW: Float, dp: Float) = with(ds) {
    drawRoundRect(Color.White, r.topLeft, r.size, CornerRadius(6 * dp), style = Stroke(2.5f * dp))
    // Trim handles, outside the clip.
    val lh = Rect(r.left - handleW, r.top, r.left, r.bottom)
    val rh = Rect(r.right, r.top, r.right + handleW, r.bottom)
    for ((h, left) in listOf(lh to true, rh to false)) {
        drawRoundRect(Color.White, h.topLeft, h.size, CornerRadius(5 * dp))
        // Square off the inner side.
        drawRect(Color.White, if (left) Offset(h.right - 5 * dp, h.top) else Offset(h.left, h.top), Size(5 * dp, h.height))
        drawLine(Palette.Bg0, Offset(h.center.x, h.center.y - 7 * dp), Offset(h.center.x, h.center.y + 7 * dp), 2 * dp, StrokeCap.Round)
    }
}

private fun thumbQuant(tileUs: Long): Long {
    val base = 100_000L
    val k = max(0.0, ceil(ln(max(1.0, tileUs.toDouble() / base)) / ln(2.0)))
    return base * 2.0.pow(k).toLong()
}

private fun drawTile(ds: DrawScope, img: ImageBitmap, dst: Rect) = with(ds) {
    // Centre-crop the frame into the tile.
    val iw = img.width.toFloat()
    val ih = img.height.toFloat()
    val ta = dst.width / dst.height
    val ia = iw / ih
    val (sw, sh) = if (ia > ta) (ih * ta) to ih else iw to (iw / ta)
    val sx = (iw - sw) / 2
    val sy = (ih - sh) / 2
    drawImage(
        img, srcOffset = IntOffset(sx.toInt(), sy.toInt()), srcSize = IntSize(max(1, sw.toInt()), max(1, sh.toInt())),
        dstOffset = IntOffset(dst.left.roundToInt(), dst.top.roundToInt()), dstSize = IntSize(max(1, dst.width.roundToInt()), max(1, dst.height.roundToInt())),
    )
}

/** Thumbnail tiles along a clip, one per [tile] pixels, clipped to [r]. */
private fun drawFilmstrip(ds: DrawScope, vm: EditorViewModel, p: Project, c: Clip, r: Rect, tile: Float, pxPerUs: Float) = with(ds) {
    val m = p.mediaById(c.mediaId) ?: return@with
    if (m.kind == MediaKind.AUDIO) return@with
    val tileUs = (tile / pxPerUs).toLong().coerceAtLeast(1)
    val quant = thumbQuant((tileUs * c.speed).toLong())
    val first = floor(max(0f, -r.left) / tile).toInt()
    val last = ceil((min(size.width, r.right) - r.left) / tile).toInt()
    for (i in first until last) {
        val x = r.left + i * tile
        val clipT = ((x + tile / 2 - r.left) / pxPerUs).toLong()
        val src = if (m.kind == MediaKind.IMAGE) 0 else Speed.sourceTimeUs(c, clipT + (visOffset(p, c)))
        val img = vm.thumbs.get(m, src, quant)
        if (img != null) drawTile(this, img, Rect(x, r.top, x + tile, r.bottom))
        else drawRect(Palette.Surface2, Offset(x, r.top), Size(tile, r.height))
    }
}

/** Main clips are drawn from the transition midpoint: the clip time at the drawn left edge. */
private fun visOffset(p: Project, c: Clip): Long = if (p.main.clips.any { it.id == c.id }) (c.transitionIn?.durationUs ?: 0) / 2 else 0

private fun drawMainClip(ds: DrawScope, vm: EditorViewModel, p: Project, c: Clip, r: Rect, h: Float, pxPerUs: Float, measurer: androidx.compose.ui.text.TextMeasurer) = with(ds) {
    val rr = RoundRect(r, CornerRadius(6.dp.toPx()))
    val path = Path().apply { addRoundRect(rr) }
    clipPath(path) {
        drawRect(Palette.Surface1, r.topLeft, r.size)
        when (c.kind) {
            ClipKind.VIDEO, ClipKind.IMAGE, ClipKind.STICKER -> drawFilmstrip(this, vm, p, c, r, h, pxPerUs)
            ClipKind.COLOR -> drawRect(Color(c.color), r.topLeft, r.size)
            else -> Unit
        }
        // Badges: speed, reverse, freeze, muted.
        val badges = buildList {
            if (c.freeze) add("Freeze")
            else if (c.speedCurve.isNotEmpty()) add("Curve")
            else if (abs(c.speed - 1f) > 0.001f) add(formatSpeed(c.speed))
            if (c.reversed) add("Rev")
            if (c.kind == ClipKind.VIDEO && c.audio.muted) add("Muted")
            if (c.filter != null || c.effects.isNotEmpty()) add("FX")
        }
        if (badges.isNotEmpty()) drawLabel(this, measurer, badges.joinToString(" · "), Rect(r.left + 2.dp.toPx(), r.bottom - 18.dp.toPx(), r.right, r.bottom - 2.dp.toPx()), 10.sp, Color.White, bg = Color(0x99000000))
    }
}

private fun drawSquareThumb(ds: DrawScope, vm: EditorViewModel, p: Project, c: Clip, r: Rect, dp: Float, alpha: Float) = with(ds) {
    val path = Path().apply { addRoundRect(RoundRect(r, CornerRadius(8 * dp))) }
    clipPath(path) {
        drawRect(Palette.Surface2, r.topLeft, r.size)
        val m = p.mediaById(c.mediaId)
        if (m != null) {
            val img = vm.thumbs.get(m, c.sourceInUs, 1_000_000)
            if (img != null) drawTile(this, img, r)
        }
    }
}

private fun drawOverlayClip(
    ds: DrawScope, vm: EditorViewModel, p: Project, c: Clip, r: Rect, measurer: androidx.compose.ui.text.TextMeasurer,
    selected: Boolean, pxPerUs: Float, ref: Long, cx: Float, alpha: Float = 1f,
) = with(ds) {
    val dp = 1.dp.toPx()
    val rr = Rect(r.left + 1 * dp, r.top, r.right - 1 * dp, r.bottom)
    if (rr.width <= 0) return@with
    val path = Path().apply { addRoundRect(RoundRect(rr, CornerRadius(6 * dp))) }
    clipPath(path) {
        when (c.kind) {
            ClipKind.TEXT -> {
                drawRect(Palette.ClipText.copy(alpha = 0.85f * alpha), rr.topLeft, rr.size)
                drawLabel(this, measurer, "T  " + (c.text?.text?.replace('\n', ' ')?.ifBlank { "Text" } ?: "Text"), rr, 12.sp, Color.White, bold = true)
            }
            ClipKind.AUDIO -> {
                drawRect(Palette.ClipAudioBg.copy(alpha = alpha), rr.topLeft, rr.size)
                val m = p.mediaById(c.mediaId)
                val peaks = m?.let { vm.waves.get(it) }
                val mid = rr.center.y
                val maxA = rr.height / 2 - 3 * dp
                val vol = if (c.audio.muted) 0.15f else 1f
                if (peaks != null && peaks.isNotEmpty()) {
                    val stepPx = 3 * dp
                    var x = max(rr.left, 0f)
                    val end = min(rr.right, size.width)
                    while (x < end) {
                        val t = ((x - r.left) / pxPerUs).toLong()
                        val src = Speed.sourceTimeUs(c, t)
                        val i = (src / 10_000).toInt().coerceIn(0, peaks.size - 1)
                        val a = (peaks[i] * vol).coerceIn(0.02f, 1f) * maxA
                        drawLine(Palette.ClipAudio.copy(alpha = alpha), Offset(x, mid - a), Offset(x, mid + a), 2 * dp)
                        x += stepPx
                    }
                } else {
                    drawLine(Palette.ClipAudio.copy(alpha = 0.6f * alpha), Offset(rr.left, mid), Offset(rr.right, mid), 1.5f * dp)
                }
                // Beats.
                for (b in c.beatsUs) {
                    val tl = Snap.timelineTimeOfSource(c, b) ?: continue
                    val x = r.left + (tl - c.startUs) * pxPerUs
                    if (x < -2 || x > size.width + 2) continue
                    drawCircle(Color.White, 2.2f * dp, Offset(x, rr.top + 4 * dp))
                }
                val name = m?.name?.substringBeforeLast('.') ?: "Audio"
                drawLabel(this, measurer, name, Rect(rr.left, rr.top, rr.right, rr.top + 16 * dp), 10.sp, Color.White.copy(alpha = 0.85f))
            }
            ClipKind.ADJUSTMENT -> {
                drawRect(Palette.ClipAdjust.copy(alpha = 0.8f * alpha), rr.topLeft, rr.size)
                val what = buildList {
                    c.filter?.let { add(com.videotbd.engine.Luts.find(it.lutId)?.name ?: "Filter") }
                    c.effects.forEach { e -> add(com.videotbd.engine.EffectCatalog.get(e.type)?.name ?: e.type) }
                }.joinToString(", ").ifEmpty { "Adjustment layer" }
                drawLabel(this, measurer, what, rr, 12.sp, Color.White, bold = true)
            }
            ClipKind.COLOR -> drawRect(Color(c.color).copy(alpha = alpha), rr.topLeft, rr.size)
            else -> {
                drawRect(Palette.Surface2, rr.topLeft, rr.size)
                drawFilmstrip(this, vm, p, c, rr, rr.height, pxPerUs)
                val tint = if (c.kind == ClipKind.STICKER) Palette.ClipSticker else Palette.ClipOverlay
                drawRoundRect(tint, rr.topLeft, rr.size, CornerRadius(6 * dp), style = Stroke(2 * dp))
            }
        }
    }
}

/** Accessibility order of each lane's label: the label, then the lane's items (as the timeline emits them). */
private fun laneA11yIndex(rs: List<Row>, p: Project): Map<String, Int> {
    val out = HashMap<String, Int>()
    var order = 0
    for (row in rs) {
        out[row.key] = order++
        order += when (row.kind) {
            RowKind.MAIN -> p.main.clips.size + max(0, p.main.clips.size - 1) + 1
            RowKind.TRACK -> row.track!!.clips.size
            RowKind.ADD_AUDIO -> 1
            RowKind.CAPTIONS -> p.captions.size
        }
    }
    return out
}

/**
 * A lane's label in the fixed column: icon and name ("Audio 2"), with marks for muted / hidden / locked. A
 * heading for TalkBack. Tap: the lane's menu (mute, hide, lock, select all); long-press: select all its clips.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LaneLabel(vm: EditorViewModel, p: Project, row: Row, index: Int, onAddAudio: () -> Unit, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    val t = row.track
    val states = buildList {
        if (t?.muted == true) add("muted")
        if (t?.hidden == true) add("hidden")
        if (t?.locked == true) add("locked")
        if (row.kind == RowKind.CAPTIONS && !p.captionsVisible) add("hidden")
    }
    val clickLabel = if (row.kind == RowKind.ADD_AUDIO) "Add audio" else "Lane options"
    Box(
        modifier.fillMaxWidth()
            .combinedClickable(
                role = Role.Button,
                onClickLabel = clickLabel,
                onLongClickLabel = if (t != null && t.clips.isNotEmpty()) "Select all clips in this lane" else null,
                onLongClick = if (t != null && t.clips.isNotEmpty()) ({ vm.selectAllInTrack(t.id) }) else null,
                onClick = { if (row.kind == RowKind.ADD_AUDIO) onAddAudio() else menu = true },
            )
            .semantics {
                heading()
                contentDescription = "${row.label} lane" + if (states.isEmpty()) "" else ", " + states.joinToString(", ")
                traversalIndex = index.toFloat()
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(laneIcon(row.kind, t?.kind), null, tint = if (states.isEmpty()) Palette.Muted else Palette.Border, modifier = Modifier.size(if (row.kind == RowKind.MAIN) 18.dp else 14.dp))
                if (t?.muted == true) Icon(Icons.AutoMirrored.Filled.VolumeOff, null, tint = Palette.Accent, modifier = Modifier.size(11.dp))
                if (t?.hidden == true || (row.kind == RowKind.CAPTIONS && !p.captionsVisible)) Icon(Icons.Default.VisibilityOff, null, tint = Palette.Accent, modifier = Modifier.size(11.dp))
                if (t?.locked == true) Icon(Icons.Default.Lock, null, tint = Palette.Accent, modifier = Modifier.size(11.dp))
            }
            Text(row.label, fontSize = 10.sp, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 12.sp)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            fun item(text: String, f: () -> Unit) = @Composable { DropdownMenuItem(text = { Text(text) }, onClick = { menu = false; f() }) }
            if (row.kind == RowKind.CAPTIONS) {
                item(if (p.captionsVisible) "Hide captions" else "Show captions") { vm.edit { it.copy(captionsVisible = !it.captionsVisible) } }()
            } else if (t != null) {
                // Lanes that can sound: audio, the main line and Overlay (picture-in-picture video plays its sound, and
                // hiding the lane doesn't silence it); also any lane holding a clip with sound, or already muted.
                val sound = t.kind == TrackKind.AUDIO || t.kind == TrackKind.MAIN || t.kind == TrackKind.OVERLAY ||
                    t.muted || t.clips.any { it.hasSound }
                val picture = t.kind != TrackKind.AUDIO
                if (sound) item(if (t.muted) "Unmute lane" else "Mute lane") { vm.updateTrack(t.id) { it.copy(muted = !it.muted) } }()
                if (picture) item(if (t.hidden) "Show lane" else "Hide lane") { vm.updateTrack(t.id) { it.copy(hidden = !it.hidden) } }()
                item(if (t.locked) "Unlock lane" else "Lock lane") { vm.updateTrack(t.id) { it.copy(locked = !it.locked) } }()
                if (t.clips.isNotEmpty()) item("Select all clips") { vm.selectAllInTrack(t.id) }()
            }
        }
    }
}

/** Multi-select mode: a check badge and outline on picked clips, an empty circle on the others. */
private fun drawMultiMark(ds: DrawScope, r: Rect, picked: Boolean, dp: Float) = with(ds) {
    if (r.right < 0f || r.left > size.width) return@with
    val c = Offset(max(r.left, 0f) + 12 * dp, r.top + 12 * dp)
    if (c.x > r.right - 4 * dp) return@with
    if (picked) {
        drawRoundRect(Palette.Accent, r.topLeft, r.size, CornerRadius(6 * dp), style = Stroke(3 * dp))
        drawCircle(Palette.Accent, 8 * dp, c)
        val check = Path().apply {
            moveTo(c.x - 4 * dp, c.y); lineTo(c.x - 1 * dp, c.y + 3 * dp); lineTo(c.x + 4.5f * dp, c.y - 3 * dp)
        }
        drawPath(check, Palette.OnAccent, style = Stroke(2 * dp, cap = StrokeCap.Round))
    } else {
        drawCircle(Color.Black.copy(alpha = 0.35f), 8 * dp, c)
        drawCircle(Color.White, 8 * dp, c, style = Stroke(1.5f * dp))
    }
}
