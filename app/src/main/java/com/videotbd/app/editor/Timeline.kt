package com.videotbd.app.editor

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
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

private data class Row(val kind: RowKind, val track: Track?, val top: Float, val height: Float) {
    val bottom get() = top + height
    val centerY get() = top + height / 2
}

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
    val thumbVersion = vm.thumbs.version
    val waveVersion = vm.waves.version

    val dp = density.density
    val rulerH = 24 * dp
    val mainTop = rulerH + 10 * dp
    val mainH = 56 * dp
    val rowH = 38 * dp
    val rowGap = 6 * dp
    val capH = 28 * dp
    val handleW = 14 * dp

    // Zoom: pixels per microsecond. 1 s = 64 dp by default.
    var pxPerUs by remember { mutableFloatStateOf(64 * dp / 1_000_000f) }
    val minPxPerUs = 3 * dp / 1_000_000f
    val maxPxPerUs = 1600 * dp / 1_000_000f
    var vScroll by remember { mutableFloatStateOf(0f) }
    var trim by remember { mutableStateOf<TrimState?>(null) }
    var reorder by remember { mutableStateOf<ReorderState?>(null) }
    var move by remember { mutableStateOf<MoveState?>(null) }
    var snapLineUs by remember { mutableStateOf<Long?>(null) }
    var flingJob by remember { mutableStateOf<Job?>(null) }

    val projectState = rememberUpdatedState(project)
    val selState = rememberUpdatedState(selection)

    fun rows(p: Project): List<Row> {
        val out = mutableListOf(Row(RowKind.MAIN, p.main, mainTop, mainH))
        var y = mainTop + mainH + 10 * dp - vScroll
        val order = listOf(TrackKind.OVERLAY, TrackKind.TEXT, TrackKind.AUDIO)
        for (k in order) for (t in p.tracks.filter { it.kind == k }) {
            out.add(Row(RowKind.TRACK, t, y, rowH)); y += rowH + rowGap
        }
        if (p.tracks.none { it.kind == TrackKind.AUDIO }) {
            out.add(Row(RowKind.ADD_AUDIO, null, y, rowH)); y += rowH + rowGap
        }
        if (p.captions.isNotEmpty()) {
            out.add(Row(RowKind.CAPTIONS, null, y, capH)); y += capH + rowGap
        }
        return out
    }

    fun contentHeight(p: Project): Float {
        val r = rows(p)
        return (r.last().bottom + vScroll) - (mainTop + mainH + 10 * dp)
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
        val ref = playheadState.value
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
            if (pos.y !in row.top - 3 * dp..row.bottom + 3 * dp) continue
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
    var viewHeight by remember { mutableFloatStateOf(0f) }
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

    var viewWidth by remember { mutableFloatStateOf(0f) }
    Box(modifier.semantics { isTraversalGroup = true }) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { viewHeight = it.height.toFloat(); viewWidth = it.width.toFloat() }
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
                            vm.pause()
                            val base = p0
                            val c0 = base.clipById(hit.clipId) ?: return@awaitEachGesture
                            val isMain = base.trackOf(c0.id)?.kind == TrackKind.MAIN
                            val ref = playheadState.value
                            val targets = Snap.targets(base, ref, c0.id)
                            var lastSnap: Long? = null
                            var applied = 0L
                            trim = TrimState(c0.id, hit.start, ref, 0f, isMain)
                            haptics.tick()
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) break
                                ch.consume()
                                var d = ((ch.position.x - down.position.x) / pxPerUs).toLong()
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
                                vm.edit("trim-${c0.id}") { if (hit.start) TimelineEdit.trimStart(base, c0.id, dd) else TimelineEdit.trimEnd(base, c0.id, dd) }
                                val now = vm.current?.clipById(c0.id) ?: break
                                applied = if (hit.start) c0.durationUs - now.durationUs else now.durationUs - c0.durationUs
                                trim = TrimState(c0.id, hit.start, ref, if (hit.start && isMain) applied * pxPerUs else 0f, isMain)
                                // Show the edge frame.
                                val previewAt = if (hit.start) now.startUs else (now.endUs - 30_000).coerceAtLeast(now.startUs)
                                vm.player.seekTo(previewAt, false)
                            }
                            vm.seal()
                            snapLineUs = null
                            trim = null
                            val endRef = if (hit.start && isMain) ref - applied else ref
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
                        if (decided == null) {
                            // Long press.
                            when {
                                hit is Hit.ClipHit && hit.row.kind == RowKind.MAIN && p0.main.clips.size > 1 -> {
                                    haptics.long()
                                    vm.pause()
                                    val from = p0.main.clips.indexOfFirst { it.id == hit.clipId }
                                    val s = mainH + 6 * dp
                                    val anchor = down.position.x - from * s - mainH / 2
                                    reorder = ReorderState(from, anchor, down.position.x, from)
                                    vm.selectClip(hit.clipId)
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) break
                                        ch.consume()
                                        val r = reorder ?: break
                                        val n = p0.main.clips.size
                                        val t = ((ch.position.x - mainH / 2 - r.anchorX) / s).roundToInt().coerceIn(0, n - 1)
                                        if (t != r.target) haptics.tick()
                                        reorder = r.copy(fingerX = ch.position.x, target = t)
                                    }
                                    val r = reorder
                                    reorder = null
                                    if (r != null && r.target != r.from) {
                                        vm.edit { TimelineEdit.reorderMain(it, r.from, r.target) }
                                        haptics.confirm()
                                    }
                                    return@awaitEachGesture
                                }
                                hit is Hit.ClipHit && hit.row.kind == RowKind.TRACK -> {
                                    haptics.long()
                                    vm.pause()
                                    val c = p0.clipById(hit.clipId) ?: return@awaitEachGesture
                                    vm.selectClip(c.id)
                                    val ref = playheadState.value
                                    val rs = rows(p0)
                                    val trackRows = rs.withIndex().filter { it.value.kind == RowKind.TRACK && it.value.track!!.kind == hit.row.track!!.kind }
                                    val targets = Snap.targets(p0, ref, c.id)
                                    var lastSnap: Long? = null
                                    move = MoveState(c.id, c.startUs, rs.indexOf(hit.row), down.position.y)
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) break
                                        ch.consume()
                                        var start = (c.startUs + (ch.position.x - down.position.x) / pxPerUs).toLong().coerceAtLeast(0)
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
                                        val near = trackRows.minByOrNull { abs(it.value.centerY - ch.position.y) }
                                        val ri = near?.index ?: rs.indexOf(hit.row)
                                        if (ri != move?.rowIndex) haptics.tick()
                                        move = MoveState(c.id, start.coerceAtLeast(0), ri, ch.position.y)
                                    }
                                    val m = move
                                    move = null
                                    snapLineUs = null
                                    if (m != null) {
                                        val trackId = rs.getOrNull(m.rowIndex)?.track?.id
                                        vm.edit { TimelineEdit.moveOverlay(it, m.clipId, m.startUs, trackId).first }
                                    }
                                    return@awaitEachGesture
                                }
                                else -> mode = 2 // treat as a drag/scroll
                            }
                        }

                        if (mode == 1) {
                            when (hit) {
                                is Hit.Junction -> { vm.selectClip(null); vm.openPanel(Panel.Transition(hit.clipId)) }
                                Hit.Plus -> onAddMain()
                                Hit.AddAudio -> onAddAudio()
                                is Hit.KeyDiamond -> { vm.pause(); vm.seek(hit.timeUs, true); haptics.tick() }
                                is Hit.ClipHit -> {
                                    val cur = (selState.value as? Selection.ClipSel)?.id
                                    vm.selectClip(if (cur == hit.clipId) null else hit.clipId)
                                }
                                is Hit.CaptionHit -> {
                                    val cur = (selState.value as? Selection.CaptionSel)?.id
                                    vm.select(if (cur == hit.id) Selection.None else Selection.CaptionSel(hit.id))
                                    val cap = projectState.value.captions.firstOrNull { it.id == hit.id }
                                    if (cap != null && cur != hit.id) { vm.pause(); vm.seek(cap.startUs, true) }
                                }
                                else -> vm.selectClip(null)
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
                            if (axis == 1) vm.seek(playheadState.value - ((d.x) / pxPerUs).toLong(), false)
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
                                vm.seek(playheadState.value - (delta.x / pxPerUs).toLong(), false)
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
                                        vm.seek(playheadState.value + (dv / pxPerUs).toLong(), false)
                                    }
                                    vm.seek(playheadState.value, true)
                                }
                            } else vm.seek(playheadState.value, true)
                        } else vm.seek(playheadState.value, true)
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
            val ref = tr?.refUs ?: playheadState.value
            val offset = tr?.offsetPx ?: 0f
            fun xOf(t: Long) = cx + (t - ref) * pxPerUs + offset
            val tLeft = ref - (cx / pxPerUs).toLong() - 1_000_000
            val tRight = ref + (cx / pxPerUs).toLong() + 1_000_000
            val selId = (selection as? Selection.ClipSel)?.id
            val selCap = (selection as? Selection.CaptionSel)?.id
            val rs = rows(p)

            drawRuler(this, ref, pxPerUs, cx, rulerH, offset, measurer, p.durationUs)

            // ---- rows below the main track (scrolling, clipped) ----
            clipRect(top = mainTop + mainH + 4 * dp) {
                for ((ri, row) in rs.withIndex()) {
                    if (row.kind == RowKind.MAIN) continue
                    if (row.bottom < mainTop + mainH || row.top > size.height) continue
                    when (row.kind) {
                        RowKind.TRACK -> for (c in row.track!!.clips) {
                            if (c.endUs < tLeft || c.startUs > tRight) continue
                            if (move?.clipId == c.id) continue
                            val r = Rect(xOf(c.startUs), row.top, xOf(c.endUs), row.bottom)
                            drawOverlayClip(this, vm, p, c, r, measurer, c.id == selId, pxPerUs, ref, cx)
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
                }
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
        // touch and step through it in order. Off-screen items are squeezed into a 16 dp gutter at each edge
        // (and rows scrolled out of view into the top or bottom of the row area), never overlapping, so every
        // item stays reachable. Positions are read in the layout phase: playback doesn't recompose this.
        val a11yRects = remember(dp) {
            derivedStateOf {
                val p = projectState.value
                val w = viewWidth
                val h = viewHeight
                val out = HashMap<String, IntRect>()
                if (w <= 0f || h <= 0f) return@derivedStateOf out
                val ref = playheadState.value
                val cx = w / 2
                val g = 16 * dp
                val wi = w.roundToInt()
                fun fx(x: Float) = when {
                    x < g -> g * w / (w + (g - x))
                    x > w - g -> w - g * w / (w + (x - (w - g)))
                    else -> x
                }
                val areaTop = mainTop + mainH + 4 * dp
                val gv = 6 * dp
                fun fy(y: Float) = when {
                    y < areaTop + gv -> areaTop + gv * h / (h + (areaTop + gv - y))
                    y > h - gv -> h - gv * h / (h + (y - (h - gv)))
                    else -> y
                }
                fun xOf(t: Long) = cx + (t - ref) * pxPerUs
                fun placeRow(keys: List<String>, spans: List<Pair<Float, Float>>, top: Int, bottom: Int) {
                    var prevR = 0
                    for (i in keys.indices) {
                        val l = max(fx(spans[i].first).roundToInt(), prevR)
                        val r = max(fx(spans[i].second).roundToInt(), l + 1)
                        prevR = r
                        if (l < wi) out[keys[i]] = IntRect(l, top, min(r, wi), max(bottom, top + 1))
                    }
                }
                val rs = rows(p)
                for (row in rs) {
                    when (row.kind) {
                        RowKind.MAIN -> {
                            val clips = p.main.clips
                            val top = row.top.roundToInt()
                            val bottom = row.bottom.roundToInt()
                            placeRow(clips.map { it.id }, clips.indices.map { i -> mainVis(p, i).let { (s, e) -> xOf(s) to xOf(e) } }, top, bottom)
                            // Junctions in the middle band, so they never hide a whole clip.
                            for (i in 1 until clips.size) {
                                val jx = xOf(mainVis(p, i).first)
                                if (jx < g || jx > w - g) continue
                                out["j:" + clips[i].id] = IntRect((jx - 14 * dp).roundToInt(), (row.centerY - 12 * dp).roundToInt(), (jx + 14 * dp).roundToInt(), (row.centerY + 12 * dp).roundToInt())
                            }
                            val endX = xOf(clips.lastOrNull()?.endUs ?: 0)
                            out["plus"] = if (endX + 54 * dp <= w) IntRect((endX + 14 * dp).roundToInt(), (row.centerY - 20 * dp).roundToInt(), (endX + 54 * dp).roundToInt(), (row.centerY + 20 * dp).roundToInt())
                            else IntRect((w - g).roundToInt(), top, wi, top + (10 * dp).roundToInt())
                        }
                        RowKind.TRACK -> {
                            val clips = row.track!!.clips.sortedBy { it.startUs }
                            placeRow(clips.map { it.id }, clips.map { xOf(it.startUs) to xOf(it.endUs) }, fy(row.top).roundToInt(), fy(row.bottom).roundToInt())
                        }
                        RowKind.CAPTIONS -> placeRow(p.captions.map { "c:" + it.id }, p.captions.map { xOf(it.startUs) to xOf(it.endUs) }, fy(row.top).roundToInt(), fy(row.bottom).roundToInt())
                        RowKind.ADD_AUDIO -> out["addAudio"] = IntRect(fx(xOf(0)).roundToInt().coerceIn(0, wi - 1), fy(row.top).roundToInt(), wi, max(fy(row.bottom).roundToInt(), fy(row.top).roundToInt() + 1))
                    }
                }
                // Keyframes of the selected clip (visible ones), in the bottom band of its row.
                val sel = (selState.value as? Selection.ClipSel)?.let { p.clipById(it.id) }
                val selRow = sel?.let { c -> rs.firstOrNull { r -> r.track?.clips?.any { it.id == c.id } == true } }
                if (sel != null && selRow != null && sel.hasPicture) {
                    val b = if (selRow.kind == RowKind.MAIN) selRow.bottom else fy(selRow.bottom)
                    for (k in vm.keyTimes(sel)) {
                        val kx = xOf(sel.startUs + k)
                        if (kx < g || kx > w - g) continue
                        out["k:$k"] = IntRect((kx - 12 * dp).roundToInt(), (b - 16 * dp).roundToInt(), (kx + 12 * dp).roundToInt(), b.roundToInt())
                    }
                }
                // The playhead, over the ruler.
                out["playhead"] = IntRect((cx - 24 * dp).roundToInt(), 0, (cx + 24 * dp).roundToInt(), rulerH.roundToInt())
                out
            }
        }

        fun Modifier.a11yAt(key: String): Modifier = this
            .offset { a11yRects.value[key]?.topLeft ?: IntOffset.Zero }
            .layout { m, _ ->
                val r = a11yRects.value[key]
                val w = r?.width?.coerceAtLeast(0) ?: 0
                val h = r?.height?.coerceAtLeast(0) ?: 0
                val pl = m.measure(Constraints.fixed(w, h))
                layout(w, h) { pl.place(0, 0) }
            }

        fun act(name: String, f: () -> Boolean) = CustomAccessibilityAction(name, f)
        fun trimBy(id: String, start: Boolean, d: Long): Boolean {
            val before = vm.current?.clipById(id) ?: return false
            vm.pause()
            vm.edit { if (start) TimelineEdit.trimStart(it, id, d) else TimelineEdit.trimEnd(it, id, d) }
            val ok = vm.current?.clipById(id) != before
            if (!ok) Errors.toast("Can't trim further")
            return ok
        }

        val p = project
        val selId = (selection as? Selection.ClipSel)?.id
        val selCapId = (selection as? Selection.CaptionSel)?.id
        var order = 0
        // Main track.
        val mainClips = p.main.clips
        for ((i, c) in mainClips.withIndex()) key(c.id) {
            val isSel = c.id == selId
            val label = "${clipKindName(c.kind)} clip ${i + 1}, ${spokenTime(c.startUs)} to ${spokenTime(c.endUs)}" + clipExtra(c)
            val idx = order++
            Box(Modifier.a11yAt(c.id).semantics {
                role = Role.Button
                contentDescription = label
                selected = isSel
                traversalIndex = idx.toFloat()
                onClick(if (isSel) "Deselect" else "Select") { vm.selectClip(if (isSel) null else c.id); true }
                customActions = buildList {
                    add(act("Split at playhead") { vm.selectClip(c.id); vm.splitSelected(); true })
                    add(act("Delete") { vm.selectClip(c.id); vm.deleteSelected(); Errors.toast("Clip deleted"); true })
                    add(act("Trim start +0.1 seconds") { trimBy(c.id, true, 100_000) })
                    add(act("Trim start -0.1 seconds") { trimBy(c.id, true, -100_000) })
                    add(act("Trim end +0.1 seconds") { trimBy(c.id, false, 100_000) })
                    add(act("Trim end -0.1 seconds") { trimBy(c.id, false, -100_000) })
                    if (i > 0) add(act("Move earlier") { vm.edit { pr -> TimelineEdit.reorderMain(pr, i, i - 1) }; true })
                    if (i < mainClips.lastIndex) add(act("Move later") { vm.edit { pr -> TimelineEdit.reorderMain(pr, i, i + 1) }; true })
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
            onClick { onAddMain(); true }
        })
        // Overlay, text and audio rows.
        val trackOrder = listOf(TrackKind.OVERLAY, TrackKind.TEXT, TrackKind.AUDIO)
        for (k in trackOrder) for (t in p.tracks.filter { it.kind == k }) {
            for ((i, c) in t.clips.sortedBy { it.startUs }.withIndex()) key(c.id) {
                val isSel = c.id == selId
                val label = "${trackPrefix(t.kind, c.kind)}${clipKindName(c.kind)} clip ${i + 1}, ${spokenTime(c.startUs)} to ${spokenTime(c.endUs)}" + clipExtra(c)
                val idx = order++
                Box(Modifier.a11yAt(c.id).semantics {
                    role = Role.Button
                    contentDescription = label
                    selected = isSel
                    traversalIndex = idx.toFloat()
                    onClick(if (isSel) "Deselect" else "Select") { vm.selectClip(if (isSel) null else c.id); true }
                    customActions = buildList {
                        add(act("Split at playhead") { vm.selectClip(c.id); vm.splitSelected(); true })
                        add(act("Delete") { vm.selectClip(c.id); vm.deleteSelected(); Errors.toast("Clip deleted"); true })
                        add(act("Trim start +0.1 seconds") { trimBy(c.id, true, 100_000) })
                        add(act("Trim start -0.1 seconds") { trimBy(c.id, true, -100_000) })
                        add(act("Trim end +0.1 seconds") { trimBy(c.id, false, 100_000) })
                        add(act("Trim end -0.1 seconds") { trimBy(c.id, false, -100_000) })
                        fun moveTo(start: Long): Boolean {
                            val cur = vm.current?.clipById(c.id) ?: return false
                            vm.edit { pr -> TimelineEdit.moveOverlay(pr, c.id, start.coerceAtLeast(0)).first }
                            return vm.current?.clipById(c.id)?.startUs != cur.startUs
                        }
                        add(act("Move earlier 0.5 seconds") { moveTo((vm.current?.clipById(c.id)?.startUs ?: c.startUs) - 500_000) })
                        add(act("Move later 0.5 seconds") { moveTo((vm.current?.clipById(c.id)?.startUs ?: c.startUs) + 500_000) })
                        add(act("Move to playhead") { moveTo(vm.playhead.value) })
                        add(act("Move playhead to clip start") { vm.pause(); vm.seek(c.startUs, true); true })
                        if (isSel) keyframeActions(vm, c)?.let { addAll(it) }
                    }
                })
            }
        }
        if (p.tracks.none { it.kind == TrackKind.AUDIO }) Box(Modifier.a11yAt("addAudio").semantics {
            role = Role.Button
            contentDescription = "Add audio"
            traversalIndex = (order++).toFloat()
            onClick { onAddAudio(); true }
        })
        // Captions.
        for ((i, c) in p.captions.withIndex()) key("c:" + c.id) {
            val isSel = c.id == selCapId
            val idx = order++
            Box(Modifier.a11yAt("c:" + c.id).semantics {
                role = Role.Button
                contentDescription = "Caption ${i + 1}, ${c.text.replace('\n', ' ')}, ${spokenTime(c.startUs)} to ${spokenTime(c.endUs)}"
                selected = isSel
                traversalIndex = idx.toFloat()
                onClick(if (isSel) "Deselect" else "Select") {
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
