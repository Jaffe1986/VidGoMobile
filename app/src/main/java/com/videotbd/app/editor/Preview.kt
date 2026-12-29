package com.videotbd.app.editor

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign as UiTextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.videotbd.app.ui.rememberHaptics
import com.videotbd.app.ui.theme.Palette
import com.videotbd.core.Captions
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Keyframes
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Speed
import com.videotbd.core.TextAlign
import com.videotbd.core.TimelineEdit
import com.videotbd.core.TrackKind
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A layer's box on the preview, in preview pixels: centre, size and rotation (degrees). */
data class LayerBox(val cx: Float, val cy: Float, val w: Float, val h: Float, val rot: Float) {
    fun contains(p: Offset, slop: Float = 0f): Boolean {
        val r = Math.toRadians(-rot.toDouble())
        val dx = p.x - cx
        val dy = p.y - cy
        val lx = dx * cos(r) - dy * sin(r)
        val ly = dx * sin(r) + dy * cos(r)
        return abs(lx) <= w / 2 + slop && abs(ly) <= h / 2 + slop
    }

    fun corner(sx: Float, sy: Float): Offset {
        val r = Math.toRadians(rot.toDouble())
        val lx = sx * w / 2
        val ly = sy * h / 2
        return Offset((cx + lx * cos(r) - ly * sin(r)).toFloat(), (cy + lx * sin(r) + ly * cos(r)).toFloat())
    }
}

fun textStyleFor(c: Clip, viewH: Float, density: Density): TextStyle {
    val s = c.text ?: com.videotbd.core.TextStyle()
    val px = max(4f, s.size * viewH)
    return TextStyle(
        fontSize = with(density) { px.toSp() },
        fontWeight = if (s.bold) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (s.italic) FontStyle.Italic else FontStyle.Normal,
        color = Color(s.fill),
        letterSpacing = (s.letterSpacing).em(),
        lineHeight = with(density) { (px * 1.17f * s.lineSpacing).toSp() },
        textAlign = when (s.align) { TextAlign.LEFT -> UiTextAlign.Left; TextAlign.CENTER -> UiTextAlign.Center; TextAlign.RIGHT -> UiTextAlign.Right },
    )
}

private fun Float.em() = androidx.compose.ui.unit.TextUnit(this, androidx.compose.ui.unit.TextUnitType.Em)

/** Where a clip's layer is at clip time [t], in a preview of [vw] x [vh] pixels. */
fun layerBox(p: Project, c: Clip, t: Long, vw: Float, vh: Float, measurer: TextMeasurer, density: Density): LayerBox? {
    if (!c.hasPicture) return null
    val tr = c.transform
    val scale = tr.scale.at(t)
    val (bw, bh) = when (c.kind) {
        ClipKind.TEXT -> {
            val s = c.text ?: return null
            val lay = measurer.measure(s.text.ifEmpty { " " }, textStyleFor(c, vh, density), constraints = Constraints(maxWidth = max(1, (vw * 0.9f).toInt())))
            val pad = if (s.background) s.backgroundPadding * s.size * vh * 2 else 0f
            (lay.size.width + pad) to (lay.size.height + pad)
        }
        ClipKind.ADJUSTMENT, ClipKind.COLOR -> vw to vh
        else -> {
            val m = p.mediaById(c.mediaId) ?: return null
            val sideways = m.rotation % 180 != 0
            var w0 = (if (sideways) m.height else m.width).toFloat()
            var h0 = (if (sideways) m.width else m.height).toFloat()
            if (w0 <= 0 || h0 <= 0) { w0 = vw; h0 = vh }
            w0 *= (1 - c.crop.left - c.crop.right).coerceAtLeast(0.05f)
            h0 *= (1 - c.crop.top - c.crop.bottom).coerceAtLeast(0.05f)
            val fit = min(vw / w0, vh / h0)
            (w0 * fit) to (h0 * fit)
        }
    }
    return LayerBox(tr.x.at(t) * vw, tr.y.at(t) * vh, bw * scale, bh * scale, tr.rotation.at(t))
}

/**
 * Picture layers showing at [time], bottom first. Hidden lanes show nothing (the Video lane included), so their
 * clips can't be tapped, dragged or drawn on the preview.
 */
fun visibleLayers(p: Project, time: Long): List<Clip> {
    val out = mutableListOf<Clip>()
    if (!p.main.hidden) p.main.clips.firstOrNull { time >= it.startUs && time < it.endUs }?.let { out.add(it) }
    for (t in p.tracks) {
        if (t.kind == TrackKind.MAIN || t.kind == TrackKind.AUDIO || t.hidden) continue
        t.clips.firstOrNull { time >= it.startUs && time < it.endUs && it.hasPicture }?.let { out.add(it) }
    }
    return out
}

/** Whether a clip is on a hidden lane (it shows nothing on the preview). */
private fun onHiddenLane(p: Project, id: String) = p.trackOf(id)?.hidden == true

/**
 * The preview: the engine renders into a SurfaceView letterboxed to the canvas aspect. Over it, the selected
 * layer's box with handles; drag moves, pinch scales, two fingers rotate, the corner handle scales and rotates,
 * with guides snapping to the centre (haptic tick). Tapping selects a layer; tapping the selected text edits it.
 * In multi-select mode a tap adds the layer to the selection or takes it out (outlined), and nothing is dragged.
 */
@Composable
fun PreviewArea(vm: EditorViewModel, project: Project, modifier: Modifier = Modifier, interactive: Boolean = true, onEditText: () -> Unit) {
    val playhead by vm.playhead.collectAsState()
    val selection by vm.selection.collectAsState()
    val multiMode by vm.multiMode.collectAsState()
    val multiSel by vm.multi.collectAsState()
    val eyedropper by vm.eyedropper.collectAsState()
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val haptics = rememberHaptics()
    val projectState = rememberUpdatedState(project)
    val selState = rememberUpdatedState(selection)
    val eyeState = rememberUpdatedState(eyedropper)
    val onEditState = rememberUpdatedState(onEditText)
    var guideX by remember { mutableStateOf(false) }
    var guideY by remember { mutableStateOf(false) }
    var guideR by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier.background(Palette.Bg0), contentAlignment = Alignment.Center) {
        val aspect = project.canvas.aspect
        val bw = constraints.maxWidth.toFloat()
        val bh = constraints.maxHeight.toFloat()
        val (vw, vh) = if (bw / bh > aspect) (bh * aspect) to bh else bw to (bw / aspect)
        val wDp = with(density) { vw.toDp() }
        val hDp = with(density) { vh.toDp() }
        val left = (bw - vw) / 2
        val top = (bh - vh) / 2

        Box(Modifier.size(wDp, hDp).background(Color.Black)) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {}
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                vm.player.attachSurface(holder.surface, width, height)
                            }
                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                vm.player.detachSurface()
                            }
                        })
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Overlay: fallback picture (while the engine can't render), selection box, guides.
        Canvas(
            Modifier.fillMaxSize().clipToBounds()
                .semantics {
                    contentDescription = "Video preview"
                    if (!interactive) onClick(if (vm.playing.value) "Pause" else "Play") { vm.togglePlay(); true }
                    if (eyedropper != null) customActions = listOf(CustomAccessibilityAction("Pick the colour at the centre") {
                        val bmp = vm.eyedropper.value ?: return@CustomAccessibilityAction false
                        vm.pickKeyColor(bmp.getPixel(bmp.width / 2, bmp.height / 2) or 0xFF000000.toInt())
                        true
                    })
                }
                .pointerInput(interactive) {
                if (!interactive) {
                    awaitEachGesture {
                        val d = awaitFirstDown()
                        val up = waitUpOrSlop(d.id, viewConfiguration.touchSlop)
                        if (up) vm.togglePlay()
                    }
                    return@pointerInput
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pos0 = down.position - Offset(left, top)
                    val p = projectState.value
                    val t = vm.playhead.value

                    // Eyedropper: sample the captured frame (for the clip it was opened for, by id).
                    eyeState.value?.let { bmp ->
                        val bx = (pos0.x / vw * bmp.width).toInt().coerceIn(0, bmp.width - 1)
                        val by = (pos0.y / vh * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                        vm.pickKeyColor(bmp.getPixel(bx, by) or 0xFF000000.toInt())
                        haptics.confirm()
                        return@awaitEachGesture
                    }

                    // Only layers that show: none from a hidden lane.
                    val layers = visibleLayers(p, t)
                    fun boxOf(c: Clip) = layerBox(p, c, (t - c.startUs).coerceIn(0, c.durationUs), vw, vh, measurer, density)
                    fun hitAt(pos: Offset) = layers.asReversed().firstOrNull { c -> c.kind != ClipKind.ADJUSTMENT && boxOf(c)?.contains(pos, 6.dp.toPx()) == true }

                    // Multi-select: a tap picks the layer under it or takes it out (never a single selection); no drags.
                    if (vm.multiMode.value) {
                        if (waitUpOrSlop(down.id, viewConfiguration.touchSlop)) hitAt(pos0)?.let { vm.toggleMulti(it.id); haptics.tick() }
                        else while (awaitPointerEvent().changes.any { it.pressed }) { /* a drag: nothing moves */ }
                        return@awaitEachGesture
                    }

                    val selId = (selState.value as? Selection.ClipSel)?.id
                    var target = layers.firstOrNull { it.id == selId }
                    val selBox = target?.let { boxOf(it) }
                    val handle = selBox?.corner(1f, 1f)?.let { insetHandle(it, vw, vh, 18.dp.toPx()) }
                    val onHandle = handle != null && (pos0 - handle).getDistance() < 28.dp.toPx()

                    val tap = waitUpOrSlop(down.id, viewConfiguration.touchSlop)
                    if (tap) {
                        val hit = hitAt(pos0)
                        when {
                            hit != null && hit.id == selId && hit.kind == ClipKind.TEXT -> onEditState.value()
                            hit != null -> vm.selectClip(hit.id)
                            vm.panel.value == null -> vm.selectClip(null)
                        }
                        return@awaitEachGesture
                    }
                    // Dragging an unselected layer selects it.
                    if (target == null || (!onHandle && selBox?.contains(pos0, 24.dp.toPx()) != true)) {
                        val hit = hitAt(pos0)
                        if (hit != null) {
                            vm.selectClip(hit.id)
                            target = hit
                        } else if (target == null) {
                            // Nothing to move: consume the gesture.
                            while (awaitPointerEvent().changes.any { it.pressed }) Unit
                            return@awaitEachGesture
                        }
                    }
                    val c = target!!
                    vm.pause()
                    val lt = (t - c.startUs).coerceIn(0, c.durationUs)
                    val x0 = c.transform.x.at(lt)
                    val y0 = c.transform.y.at(lt)
                    val s0 = c.transform.scale.at(lt)
                    val r0 = c.transform.rotation.at(lt)
                    val box0 = boxOf(c) ?: return@awaitEachGesture
                    val center = Offset(box0.cx, box0.cy)
                    var panStart = pos0
                    var twoStart: Pair<Offset, Offset>? = null
                    var base = floatArrayOf(x0, y0, s0, r0)
                    var snapX = false
                    var snapY = false
                    var snapR = false

                    fun apply(nx: Float, ny: Float, ns: Float, nr: Float, changedPos: Boolean, changedSR: Boolean) {
                        vm.edit("xf-${c.id}") { pr ->
                            TimelineEdit.updateClip(pr, c.id) { cl ->
                                val tr = cl.transform
                                cl.copy(transform = tr.copy(
                                    x = if (changedPos) Keyframes.set(tr.x, lt, nx) else tr.x,
                                    y = if (changedPos) Keyframes.set(tr.y, lt, ny) else tr.y,
                                    scale = if (changedSR) Keyframes.set(tr.scale, lt, ns) else tr.scale,
                                    rotation = if (changedSR) Keyframes.set(tr.rotation, lt, nr) else tr.rotation,
                                ))
                            }
                        }
                    }

                    fun snapPos(x: Float, y: Float): Pair<Float, Float> {
                        val tolX = 8.dp.toPx() / vw
                        val tolY = 8.dp.toPx() / vh
                        val sx = abs(x - 0.5f) < tolX
                        val sy = abs(y - 0.5f) < tolY
                        if ((sx && !snapX) || (sy && !snapY)) haptics.tick()
                        snapX = sx; snapY = sy
                        guideX = sx; guideY = sy
                        return (if (sx) 0.5f else x) to (if (sy) 0.5f else y)
                    }

                    fun snapRot(r: Float): Float {
                        val nearest = (r / 90f).roundToInt() * 90f
                        val s = abs(r - nearest) < 3f
                        if (s && !snapR) haptics.tick()
                        snapR = s
                        guideR = s
                        return if (s) nearest else r
                    }

                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        ev.changes.forEach { it.consume() }
                        if (onHandle && pressed.size == 1) {
                            val q = pressed[0].position - Offset(left, top)
                            val d0 = (pos0 - center).getDistance().coerceAtLeast(1f)
                            val d1 = (q - center).getDistance()
                            val a0 = atan2(pos0.y - center.y, pos0.x - center.x)
                            val a1 = atan2(q.y - center.y, q.x - center.x)
                            val ns = (s0 * d1 / d0).coerceIn(0.05f, 20f)
                            val nr = snapRot(r0 + Math.toDegrees((a1 - a0).toDouble()).toFloat())
                            apply(x0, y0, ns, nr, false, true)
                            continue
                        }
                        if (pressed.size >= 2) {
                            val a = pressed[0].position - Offset(left, top)
                            val b = pressed[1].position - Offset(left, top)
                            val st = twoStart
                            if (st == null) {
                                twoStart = a to b
                                val cur = vm.current?.clipById(c.id)
                                if (cur != null) base = floatArrayOf(cur.transform.x.at(lt), cur.transform.y.at(lt), cur.transform.scale.at(lt), cur.transform.rotation.at(lt))
                                continue
                            }
                            val (sa, sb) = st
                            val cs = (sa + sb) / 2f
                            val cn = (a + b) / 2f
                            val ds = (sa - sb).getDistance().coerceAtLeast(1f)
                            val dn = (a - b).getDistance()
                            val angS = atan2(sb.y - sa.y, sb.x - sa.x)
                            val angN = atan2(b.y - a.y, b.x - a.x)
                            val (nx, ny) = snapPos(base[0] + (cn.x - cs.x) / vw, base[1] + (cn.y - cs.y) / vh)
                            val ns = (base[2] * dn / ds).coerceIn(0.05f, 20f)
                            val nr = snapRot(base[3] + Math.toDegrees((angN - angS).toDouble()).toFloat())
                            apply(nx, ny, ns, nr, true, true)
                        } else {
                            if (twoStart != null) {
                                // Back to one finger: continue panning from here.
                                twoStart = null
                                panStart = pressed[0].position - Offset(left, top)
                                val cur = vm.current?.clipById(c.id)
                                if (cur != null) base = floatArrayOf(cur.transform.x.at(lt), cur.transform.y.at(lt), cur.transform.scale.at(lt), cur.transform.rotation.at(lt))
                                continue
                            }
                            val q = pressed[0].position - Offset(left, top)
                            val (nx, ny) = snapPos(base[0] + (q.x - panStart.x) / vw, base[1] + (q.y - panStart.y) / vh)
                            apply(nx, ny, base[2], base[3], true, false)
                        }
                    }
                    vm.seal()
                    guideX = false; guideY = false; guideR = false
                }
            },
        ) {
            translate(left, top) {
                if (!vm.player.engineWorks) drawFallbackFrame(this, vm, project, playhead, vw, vh, measurer, density)
                if (eyedropper != null) {
                    drawRect(Color.Black.copy(alpha = 0.25f), Offset.Zero, Size(vw, vh))
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
                if (guideX) drawLine(Palette.Accent, Offset(vw / 2, 0f), Offset(vw / 2, vh), 1.dp.toPx(), pathEffect = dash)
                if (guideY) drawLine(Palette.Accent, Offset(0f, vh / 2), Offset(vw, vh / 2), 1.dp.toPx(), pathEffect = dash)
                if (!interactive) return@translate
                if (multiMode) {
                    // The picked layers showing now: an outline each (a tap adds or removes one).
                    for (c in visibleLayers(project, playhead)) {
                        if (c.id !in multiSel || c.kind == ClipKind.ADJUSTMENT) continue
                        val b = layerBox(project, c, (playhead - c.startUs).coerceIn(0, c.durationUs), vw, vh, measurer, density) ?: continue
                        rotate(b.rot, Offset(b.cx, b.cy)) {
                            drawRect(Palette.Accent, Offset(b.cx - b.w / 2, b.cy - b.h / 2), Size(b.w, b.h), style = Stroke(2.dp.toPx()))
                        }
                    }
                    return@translate
                }
                val sel = (selection as? Selection.ClipSel)?.let { project.clipById(it.id) } ?: return@translate
                if (playhead < sel.startUs || playhead >= sel.endUs || !sel.hasPicture || sel.kind == ClipKind.ADJUSTMENT) return@translate
                // A hidden lane's clip shows nothing, so it gets no box to drag either.
                if (onHiddenLane(project, sel.id)) return@translate
                val box = layerBox(project, sel, (playhead - sel.startUs).coerceIn(0, sel.durationUs), vw, vh, measurer, density) ?: return@translate
                drawSelectionBox(this, box, guideR, vw, vh)
            }
        }

        if (interactive) SelectionNode(vm, project, left, top, vw, vh, measurer, density, Modifier.align(Alignment.TopStart))

        if (eyedropper != null) {
            Text(
                "Tap the colour to remove", color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).background(Color(0xCC000000), RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * For TalkBack: the selected layer's box as a node, with actions that nudge it (2 % of the frame), scale it
 * (10 points) and rotate it (15 degrees), each one undo step, keyframed when the property is animated.
 */
@Composable
private fun SelectionNode(vm: EditorViewModel, project: Project, left: Float, top: Float, vw: Float, vh: Float, measurer: TextMeasurer, density: Density, modifier: Modifier) {
    val playhead by vm.playhead.collectAsState()
    val selection by vm.selection.collectAsState()
    val sel = (selection as? Selection.ClipSel)?.let { project.clipById(it.id) } ?: return
    if (playhead < sel.startUs || playhead >= sel.endUs || !sel.hasPicture || sel.kind == ClipKind.ADJUSTMENT) return
    // Nothing to nudge where nothing shows: a clip on a hidden lane.
    if (onHiddenLane(project, sel.id)) return
    val lt = (playhead - sel.startUs).coerceIn(0, sel.durationUs)
    val box = layerBox(project, sel, lt, vw, vh, measurer, density) ?: return
    val pts = listOf(box.corner(-1f, -1f), box.corner(1f, -1f), box.corner(1f, 1f), box.corner(-1f, 1f))
    val l = pts.minOf { it.x }.coerceIn(0f, vw)
    val r = pts.maxOf { it.x }.coerceIn(0f, vw)
    val t = pts.minOf { it.y }.coerceIn(0f, vh)
    val b = pts.maxOf { it.y }.coerceIn(0f, vh)
    if (r - l < 1f || b - t < 1f) return
    val tr = sel.transform
    val id = sel.id

    fun change(dx: Float = 0f, dy: Float = 0f, ds: Float = 0f, dr: Float = 0f): Boolean {
        val c = vm.current?.clipById(id) ?: return false
        val at = vm.localTime(c)
        vm.pause()
        vm.edit { pr ->
            TimelineEdit.updateClip(pr, id) { cl ->
                val x = cl.transform
                cl.copy(transform = x.copy(
                    x = if (dx != 0f) Keyframes.set(x.x, at, x.x.at(at) + dx) else x.x,
                    y = if (dy != 0f) Keyframes.set(x.y, at, x.y.at(at) + dy) else x.y,
                    scale = if (ds != 0f) Keyframes.set(x.scale, at, (x.scale.at(at) + ds).coerceIn(0.05f, 20f)) else x.scale,
                    rotation = if (dr != 0f) Keyframes.set(x.rotation, at, (x.rotation.at(at) + dr).let { v -> ((v + 180f) % 360f + 360f) % 360f - 180f }) else x.rotation,
                ))
            }
        }
        return true
    }

    val kind = when (sel.kind) { ClipKind.TEXT -> "text"; ClipKind.STICKER -> "sticker"; ClipKind.IMAGE -> "photo"; ClipKind.COLOR -> "colour"; else -> "video" }
    val wDp = with(density) { (r - l).toDp() }
    val hDp = with(density) { (b - t).toDp() }
    androidx.compose.foundation.layout.Box(
        modifier.offset { IntOffset((left + l).roundToInt(), (top + t).roundToInt()) }.size(wDp, hDp).semantics {
            role = Role.Button
            contentDescription = "Selected $kind layer"
            stateDescription = "position %.0f%%, %.0f%%, scale %.0f%%, rotation %.0f degrees".format(tr.x.at(lt) * 100, tr.y.at(lt) * 100, tr.scale.at(lt) * 100, tr.rotation.at(lt))
            if (sel.kind == ClipKind.TEXT) onClick("Edit text") { vm.openPanel(Panel.Text(0)); true }
            customActions = listOf(
                CustomAccessibilityAction("Nudge left") { change(dx = -0.02f) },
                CustomAccessibilityAction("Nudge right") { change(dx = 0.02f) },
                CustomAccessibilityAction("Nudge up") { change(dy = -0.02f) },
                CustomAccessibilityAction("Nudge down") { change(dy = 0.02f) },
                CustomAccessibilityAction("Scale up 10 percent") { change(ds = 0.1f) },
                CustomAccessibilityAction("Scale down 10 percent") { change(ds = -0.1f) },
                CustomAccessibilityAction("Rotate 15 degrees clockwise") { change(dr = 15f) },
                CustomAccessibilityAction("Rotate 15 degrees counterclockwise") { change(dr = -15f) },
            )
        },
    )
}

/** Waits for the pointer to go up (true: a tap) or move past the slop (false: a drag). */
private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.waitUpOrSlop(id: androidx.compose.ui.input.pointer.PointerId, slop: Float): Boolean {
    var start: Offset? = null
    while (true) {
        val ev = awaitPointerEvent()
        if (ev.changes.count { it.pressed } >= 2) return false
        val ch = ev.changes.firstOrNull { it.id == id } ?: return true
        if (start == null) start = ch.previousPosition
        if (!ch.pressed) return true
        if ((ch.position - start).getDistance() > slop) return false
    }
}

/** Keeps the scale/rotate handle reachable when the layer fills the frame. */
private fun insetHandle(h: Offset, vw: Float, vh: Float, m: Float): Offset {
    // The preview can be tiny (keyboard up): never build an empty range.
    fun clamp(v: Float, size: Float) = if (size <= 2 * m) size / 2 else v.coerceIn(m, size - m)
    return Offset(clamp(h.x, vw), clamp(h.y, vh))
}

private fun drawSelectionBox(ds: DrawScope, box: LayerBox, rotSnapped: Boolean, vw: Float, vh: Float) = with(ds) {
    val sw = 1.5.dp.toPx()
    rotate(box.rot, Offset(box.cx, box.cy)) {
        drawRect(Color.White, Offset(box.cx - box.w / 2, box.cy - box.h / 2), Size(box.w, box.h), style = Stroke(sw))
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
            if (sx == 1f && sy == 1f) continue
            val c = Offset(box.cx + sx * box.w / 2, box.cy + sy * box.h / 2)
            drawCircle(Color.White, 5.dp.toPx(), c)
            drawCircle(Palette.Bg0, 5.dp.toPx(), c, style = Stroke(1.dp.toPx()))
        }
    }
    // Scale/rotate handle.
    val h = insetHandle(box.corner(1f, 1f), vw, vh, 18.dp.toPx())
    drawCircle(if (rotSnapped) Palette.Accent else Color.White, 13.dp.toPx(), h)
    val r = 6.dp.toPx()
    drawArc(Palette.Bg0, 200f, 250f, false, Offset(h.x - r, h.y - r), Size(r * 2, r * 2), style = Stroke(1.8f.dp.toPx()))
    drawCircle(Palette.Bg0, 1.8f.dp.toPx(), Offset(h.x + r * cos(Math.toRadians(200.0)).toFloat(), h.y + r * sin(Math.toRadians(200.0)).toFloat()))
}

/**
 * While the engine can't render, a rough stand-in: thumbnails of the visible layers placed by their transforms,
 * text, and the caption. Keeps the editor usable for layout work.
 */
private fun drawFallbackFrame(ds: DrawScope, vm: EditorViewModel, p: Project, t: Long, vw: Float, vh: Float, measurer: TextMeasurer, density: Density) = with(ds) {
    vm.thumbs.version.intValue
    for (c in visibleLayers(p, t)) {
        val lt = (t - c.startUs).coerceIn(0, c.durationUs)
        val box = layerBox(p, c, lt, vw, vh, measurer, density) ?: continue
        val alpha = c.transform.opacity.at(lt).coerceIn(0f, 1f)
        rotate(box.rot, Offset(box.cx, box.cy)) {
            val tl = Offset(box.cx - box.w / 2, box.cy - box.h / 2)
            when (c.kind) {
                ClipKind.TEXT -> {
                    val s = c.text ?: return@rotate
                    val lay = measurer.measure(s.text.ifEmpty { " " }, textStyleFor(c, vh, density), constraints = Constraints(maxWidth = max(1, (vw * 0.9f).toInt())))
                    if (s.background) drawRoundRect(Color(s.backgroundColor), tl, Size(box.w, box.h), androidx.compose.ui.geometry.CornerRadius(8f))
                    val o = Offset(box.cx - lay.size.width * c.transform.scale.at(lt) / 2, box.cy - lay.size.height * c.transform.scale.at(lt) / 2)
                    withTransform({ translate(o.x, o.y); scale(c.transform.scale.at(lt), c.transform.scale.at(lt), Offset.Zero) }) {
                        if (s.shadow) drawText(lay, color = Color(s.shadowColor), topLeft = Offset(3f, 3f), alpha = alpha)
                        drawText(lay, topLeft = Offset.Zero, alpha = alpha)
                    }
                }
                ClipKind.COLOR -> drawRect(Color(c.color), tl, Size(box.w, box.h), alpha = alpha)
                ClipKind.ADJUSTMENT -> Unit
                else -> {
                    val m = p.mediaById(c.mediaId) ?: return@rotate
                    if (m.kind == MediaKind.AUDIO) return@rotate
                    val src = if (m.kind == MediaKind.IMAGE) 0 else Speed.sourceTimeUs(c, lt)
                    val img = vm.thumbs.get(m, src, 250_000) ?: return@rotate
                    drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset(tl.x.roundToInt(), tl.y.roundToInt()), IntSize(max(1, box.w.roundToInt()), max(1, box.h.roundToInt())), alpha = alpha)
                }
            }
        }
    }
    // Caption.
    if (p.captionsVisible) {
        val cap = Captions.at(p.captions, t)
        if (cap != null) {
            val st = p.captionStyle
            val px = st.size * vh
            val text = if (st.uppercase) cap.text.uppercase() else cap.text
            val lay = measurer.measure(text, TextStyle(fontSize = with(density) { px.toSp() }, color = Color(st.textColor), fontWeight = FontWeight.SemiBold, textAlign = UiTextAlign.Center),
                constraints = Constraints(maxWidth = max(1, (vw * 0.85f).toInt())))
            val y = when (st.position) {
                com.videotbd.core.CaptionPosition.TOP -> vh * 0.08f
                com.videotbd.core.CaptionPosition.MIDDLE -> vh / 2 - lay.size.height / 2
                com.videotbd.core.CaptionPosition.BOTTOM -> vh * 0.9f - lay.size.height
            }
            val x = vw / 2 - lay.size.width / 2
            if (st.boxOpacity > 0) drawRoundRect(Color.Black.copy(alpha = st.boxOpacity), Offset(x - px * 0.3f, y - px * 0.15f), Size(lay.size.width + px * 0.6f, lay.size.height + px * 0.3f), androidx.compose.ui.geometry.CornerRadius(px * 0.2f))
            drawText(lay, topLeft = Offset(x, y))
        }
    }
}
