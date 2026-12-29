package com.videotbd.app.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import com.videotbd.app.ui.PillMode
import com.videotbd.app.ui.colorName
import com.videotbd.app.ui.spokenValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videotbd.app.editor.EditorViewModel
import com.videotbd.app.editor.KeyDiamondIcon
import com.videotbd.app.ui.AccentButton
import com.videotbd.app.ui.GhostButton
import com.videotbd.app.ui.PanelScaffold
import com.videotbd.app.ui.Pill
import com.videotbd.app.ui.PillRow
import com.videotbd.app.ui.SectionLabel
import com.videotbd.app.ui.Tile
import com.videotbd.app.ui.ToggleRow
import com.videotbd.app.ui.ValueSlider
import com.videotbd.app.ui.rememberHaptics
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.Errors
import com.videotbd.app.util.formatSeconds
import com.videotbd.app.util.formatSpeed
import com.videotbd.app.util.quiet
import com.videotbd.app.util.safe
import com.videotbd.core.AnimFloat
import com.videotbd.core.BlendMode
import com.videotbd.core.ChromaKey
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Crop
import com.videotbd.core.Denoise
import com.videotbd.core.Ease
import com.videotbd.core.Keyframes
import com.videotbd.core.Mask
import com.videotbd.core.MaskShape
import com.videotbd.core.Project
import com.videotbd.core.Speed
import com.videotbd.core.SpeedPoint
import com.videotbd.core.TimelineEdit
import com.videotbd.core.Transform
import com.videotbd.core.Transition
import com.videotbd.core.TrackKind
import com.videotbd.engine.TransitionCatalog
import com.videotbd.nativelib.VoiceFx
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

private fun cap(s: String) = s.replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
fun Scroll(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) { content() }
}

// ---- speed -----------------------------------------------------------------------------------------

@Composable
fun SpeedPanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    val batch = LocalBatchEdit.current
    var tab by remember { mutableIntStateOf(if (c.speedCurve.isNotEmpty() && !batch) 1 else 0) }
    val key = "speed-${c.id}"
    // Constant speed goes to every selected clip in a batch edit; curves, reverse and freeze are per clip.
    fun setSpeedAll(p0: Project, s: Float): Project = vm.targetsFor(c).fold(p0) { acc, id -> TimelineEdit.setSpeed(acc, id, s) }
    PanelScaffold("Speed", close) {
        if (!batch) PillRow {
            Pill("Normal", tab == 0, { tab = 0 })
            Pill("Curve", tab == 1, { tab = 1 })
        }
        if (c.freeze) {
            Text("A frozen frame has no speed.", color = Palette.Muted, modifier = Modifier.padding(16.dp))
            return@PanelScaffold
        }
        Scroll {
            if (tab == 0) {
                val v = log10(c.speed.coerceIn(0.1f, 100f))
                ValueSlider("Speed", if (c.speedCurve.isEmpty()) v else 0f, -1f..2f,
                    onChange = { nv -> vm.edit(key) { setSpeedAll(it, snapSpeed(10f.pow(nv))) } },
                    onDone = { vm.seal() }, display = { formatSpeed(10f.pow(it)) })
                PillRow {
                    for (s in listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 3f, 5f, 10f, 100f)) {
                        Pill(formatSpeed(s), c.speedCurve.isEmpty() && abs(c.speed - s) < 0.01f, { vm.edit { setSpeedAll(it, s) } })
                    }
                }
                Text("Duration ${formatSeconds(c.durationUs)} · source ${formatSeconds(Speed.sourceSpanUs(c))}", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                if (batch) ToggleRow("Keep pitch", c.audio.pitchKeep, { k -> vm.editTargets(c) { it.copy(audio = it.audio.copy(pitchKeep = k)) } })
                else if (c.kind == ClipKind.VIDEO) {
                    ToggleRow("Reverse", c.reversed, { r -> vm.edit { TimelineEdit.setReversed(it, c.id, r) } })
                    ToggleRow("Keep pitch", c.audio.pitchKeep, { k -> vm.editTargets(c) { it.copy(audio = it.audio.copy(pitchKeep = k)) } })
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        GhostButton("Freeze frame (3 s)", icon = Icons.Default.AcUnit, onClick = {
                            val t = vm.playhead.value
                            if (lockedLane(p, c.id)) return@GhostButton
                            if (t <= c.startUs || t >= c.endUs) Errors.toast("Move the playhead over the clip")
                            else {
                                var id: String? = null
                                vm.edit { pr -> TimelineEdit.freezeFrame(pr, c.id, t).also { id = it.second }.first }
                                id?.let { vm.selectClip(it) }
                            }
                        })
                    }
                } else ToggleRow("Keep pitch", c.audio.pitchKeep, { k -> vm.editTargets(c) { it.copy(audio = it.audio.copy(pitchKeep = k)) } })
            } else {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Tile("None", c.speedCurve.isEmpty(), { vm.edit { TimelineEdit.setSpeedCurve(it, c.id, emptyList()) } }) {
                        Text("1x", color = Palette.Text)
                    }
                    for ((name, curve) in Speed.presets) {
                        Tile(cap(name), c.speedCurve == curve, { vm.edit { TimelineEdit.setSpeedCurve(it, c.id, curve) } }) {
                            CurveIcon(curve)
                        }
                    }
                }
                if (c.speedCurve.isNotEmpty()) {
                    SectionLabel("Curve points")
                    CurveEditor(c.speedCurve) { pts -> vm.edit(key + "-curve") { TimelineEdit.setSpeedCurve(it, c.id, pts) } }
                    Text("Drag points up or down. Duration ${formatSeconds(c.durationUs)}", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }
}

/** Speed values near 1x snap to 1x. */
private fun snapSpeed(s: Float) = if (abs(s - 1f) < 0.04f) 1f else (s * 100).roundToInt() / 100f

@Composable
private fun CurveIcon(curve: List<SpeedPoint>) {
    Canvas(Modifier.size(44.dp, 32.dp)) {
        val path = Path()
        val maxS = 5.0
        for (i in 0..40) {
            val t = i / 40.0
            val s = Speed.curveSpeedAt(curve, t)
            val y = size.height - (log10(s.coerceIn(0.1, maxS)) + 1) / (log10(maxS) + 1) * size.height
            if (i == 0) path.moveTo(0f, y.toFloat()) else path.lineTo((t * size.width).toFloat(), y.toFloat())
        }
        drawPath(path, Palette.Accent, style = Stroke(2.dp.toPx()))
    }
}

/** Speed curve points: drag vertically (log scale, 0.1x..10x). */
@Composable
private fun CurveEditor(curve: List<SpeedPoint>, onChange: (List<SpeedPoint>) -> Unit) {
    val haptics = rememberHaptics()
    var drag by remember { mutableIntStateOf(-1) }
    val curveState = androidx.compose.runtime.rememberUpdatedState(curve)
    BoxWithConstraints(Modifier.fillMaxWidth().height(110.dp).padding(horizontal = 16.dp)) {
    Canvas(
        Modifier.fillMaxSize().background(Palette.Surface1, RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { o ->
                        val cv = curveState.value
                        drag = cv.indices.minByOrNull { abs(cv[it].t * size.width - o.x) } ?: -1
                        haptics.tick()
                    },
                    onDragEnd = { drag = -1 },
                    onDrag = { ch, _ ->
                        val i = drag
                        if (i >= 0) {
                            val y = (1 - ch.position.y / size.height).coerceIn(0f, 1f)
                            val s = 10f.pow(y * 2 - 1)
                            onChange(curveState.value.mapIndexed { j, pt -> if (j == i) pt.copy(speed = (s * 100).roundToInt() / 100f) else pt })
                        }
                    },
                )
            },
    ) {
        // 1x line.
        drawLine(Palette.Border, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
        val path = Path()
        for (i in 0..80) {
            val t = i / 80.0
            val s = Speed.curveSpeedAt(curve, t)
            val y = size.height * (1 - (log10(s.coerceIn(0.1, 10.0)) + 1) / 2).toFloat()
            if (i == 0) path.moveTo(0f, y) else path.lineTo((t * size.width).toFloat(), y)
        }
        drawPath(path, Palette.Accent, style = Stroke(2.dp.toPx()))
        for (pt in curve) {
            val y = size.height * (1 - (log10(pt.speed.toDouble().coerceIn(0.1, 10.0)) + 1) / 2).toFloat()
            drawCircle(Color.White, 6.dp.toPx(), Offset(pt.t * size.width, y))
        }
    }
    // For TalkBack: each point is an adjustable value (log scale), swipe up/down or set directly.
    for ((i, pt) in curve.withIndex()) {
        val node = 32.dp
        Box(
            Modifier.offset(x = (maxWidth * pt.t - node / 2).coerceIn(0.dp, maxWidth - node)).size(node, maxHeight).semantics {
                contentDescription = "Speed curve point ${i + 1} of ${curve.size}"
                stateDescription = spokenValue(formatSpeed(pt.speed))
                progressBarRangeInfo = ProgressBarRangeInfo(log10(pt.speed.coerceIn(0.1f, 10f)), -1f..1f)
                setProgress("Set speed") { v ->
                    val s = 10f.pow(v.coerceIn(-1f, 1f))
                    onChange(curveState.value.mapIndexed { j, q -> if (j == i) q.copy(speed = (s * 100).roundToInt() / 100f) else q })
                    true
                }
            },
        )
    }
    }
}

// ---- volume ----------------------------------------------------------------------------------------

@Composable
fun VolumePanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    val bt = LocalBatchTargets.current
    val targets = bt?.clips ?: listOf(c)
    val key = "vol-${c.id}"
    // In a batch the slider shows the first clip a change reaches (see panelAnim): keyframed clips the playhead
    // isn't over keep their keys, and the note under the slider says how many.
    val vol = bt?.reach { it.audio.volumeDb }
    val vc = vol?.shown ?: c
    val t = vm.localTime(vc)
    val maxFade = minOf(5_000_000L, c.durationUs / 2).toFloat() / 1_000_000f
    val muted = targets.count { it.audio.muted }
    PanelScaffold("Volume", close) {
        Scroll {
            ValueSlider("Volume", vc.audio.volumeDb.at(t), -60f..15f,
                onChange = { v ->
                    val sv = if (abs(v) < 0.8f) 0f else v
                    vm.editTargets(c, key) { cl -> vm.panelAnim(bt != null, cl.audio.volumeDb, cl, sv)?.let { cl.copy(audio = cl.audio.copy(volumeDb = it)) } ?: cl }
                },
                onDone = { vm.seal() }, display = { if (it <= -59.5f) "-inf" else "%+.1f dB".format(it) },
                enabled = muted < targets.size && (vol == null || vol.shown != null))
            val note = if (vol != null) vol.note("Volume") else if (c.audio.volumeDb.animated) "Volume is keyframed (e.g. ducking): changes set a key at the playhead." else null
            if (note != null) Text(note, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
            ValueSlider("Fade in", c.audio.fadeInUs / 1e6f, 0f..maxFade.coerceAtLeast(0.1f),
                onChange = { v -> vm.editTargets(c, "$key-fi") { it.copy(audio = it.audio.copy(fadeInUs = minOf((v * 1e6).toLong(), it.durationUs / 2))) } }, onDone = { vm.seal() }, display = { "%.1fs".format(it) })
            ValueSlider("Fade out", c.audio.fadeOutUs / 1e6f, 0f..maxFade.coerceAtLeast(0.1f),
                onChange = { v -> vm.editTargets(c, "$key-fo") { it.copy(audio = it.audio.copy(fadeOutUs = minOf((v * 1e6).toLong(), it.durationUs / 2))) } }, onDone = { vm.seal() }, display = { "%.1fs".format(it) })
            // In a batch: on when every clip is muted; a tap on a mixed selection mutes them all.
            ToggleRow("Mute", muted == targets.size, { m -> vm.editTargets(c) { it.copy(audio = it.audio.copy(muted = m)) } },
                sub = if (muted in 1 until targets.size) "$muted of ${targets.size} clips muted" else null)
            if (c.audio.normalizeDb != 0f) Text("Loudness normalized: %+.1f dB".format(c.audio.normalizeDb), color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
            if (!LocalBatchEdit.current) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c.kind == ClipKind.VIDEO && !c.freeze) GhostButton("Detach audio", icon = Icons.AutoMirrored.Filled.CallSplit, onClick = {
                    if (lockedLane(p, c.id)) return@GhostButton
                    var id: String? = null
                    vm.edit { pr -> TimelineEdit.detachAudio(pr, c.id).also { id = it.second }.first }
                    id?.let { vm.selectClip(it); Errors.toast("Audio detached to its own track") }
                })
                GhostButton("Normalize", icon = Icons.Default.Hearing, onClick = { if (!lockedLane(p, c.id)) normalizeClip(vm, c.id) })
            }
        }
    }
}

fun loudnessTargets(): List<Pair<String, Double>> = quiet(listOf("Streaming -14" to -14.0, "Podcast -16" to -16.0, "Broadcast EBU -23" to -23.0, "Broadcast ATSC -24" to -24.0)) { com.videotbd.ai.Loudness.targets }

fun normalizeClip(vm: EditorViewModel, clipId: String, target: Double = -14.0) {
    val p0 = vm.current ?: return
    Jobs.run(vm, "Normalize loudness", "normalize", { ctx, pr -> com.videotbd.ai.Loudness.normalizeClips(ctx, p0, listOf(clipId), target) { pr.report(it) } }) { r ->
        val out = r as? Project ?: return@run
        val n = out.clipById(clipId)?.audio?.normalizeDb ?: return@run
        vm.edit { p -> TimelineEdit.updateClip(p, clipId) { it.copy(audio = it.audio.copy(normalizeDb = n)) } }
        Errors.toast("Normalized to %.0f LUFS (%+.1f dB)".format(target, n))
    }
}

// ---- transform -------------------------------------------------------------------------------------

@Composable
fun TransformPanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    val playhead by vm.playhead.collectAsState()
    val t = (playhead - c.startUs).coerceIn(0, c.durationUs)
    val tr = c.transform
    val key = "xfp-${c.id}"
    val hasKey = vm.hasTransformKeyAtPlayhead(c)
    val keys = vm.keyTimes(c)
    fun set(f: (Transform, Long) -> Transform) = vm.editClip(key) { it.copy(transform = f(it.transform, vm.localTime(it))) }
    PanelScaffold("Transform", close, actions = {
        IconButton(onClick = { keys.lastOrNull { it < t - vm.keyTolUs }?.let { vm.seek(c.startUs + it, true) } }, enabled = keys.any { it < t - vm.keyTolUs }) {
            Icon(Icons.Default.ChevronLeft, "Previous keyframe", tint = Palette.Text)
        }
        IconButton(onClick = { vm.toggleKeyframe() }) { KeyDiamondIcon(hasKey, true, 22.dp, if (hasKey) "Remove keyframe" else "Add keyframe") }
        IconButton(onClick = { keys.firstOrNull { it > t + vm.keyTolUs }?.let { vm.seek(c.startUs + it, true) } }, enabled = keys.any { it > t + vm.keyTolUs }) {
            Icon(Icons.Default.ChevronRight, "Next keyframe", tint = Palette.Text)
        }
        IconButton(onClick = { vm.editClip { it.copy(transform = Transform(scale = com.videotbd.core.anim(defaultScale(p, it))), flipH = false, flipV = false) } }) {
            Icon(Icons.Default.RestartAlt, "Reset", tint = Palette.Text)
        }
    }) {
        Scroll {
            TransformRow("X", tr.x.at(t) * 100, -50f..150f, "%", tr.x.animated, { v -> set { x, lt -> x.copy(x = Keyframes.set(x.x, lt, v / 100)) } }) { vm.seal() }
            TransformRow("Y", tr.y.at(t) * 100, -50f..150f, "%", tr.y.animated, { v -> set { x, lt -> x.copy(y = Keyframes.set(x.y, lt, v / 100)) } }) { vm.seal() }
            TransformRow("Scale", tr.scale.at(t) * 100, 5f..400f, "%", tr.scale.animated, { v -> set { x, lt -> x.copy(scale = Keyframes.set(x.scale, lt, v / 100)) } }) { vm.seal() }
            TransformRow("Rotation", tr.rotation.at(t), -180f..180f, "°", tr.rotation.animated, { v -> set { x, lt -> x.copy(rotation = Keyframes.set(x.rotation, lt, v)) } }) { vm.seal() }
            TransformRow("Opacity", tr.opacity.at(t) * 100, 0f..100f, "%", tr.opacity.animated, { v -> set { x, lt -> x.copy(opacity = Keyframes.set(x.opacity, lt, v / 100)) } }) { vm.seal() }
            if (keys.isNotEmpty()) {
                val k = listOf(tr.x, tr.y, tr.scale, tr.rotation, tr.opacity).firstNotNullOfOrNull { Keyframes.hasKeyNear(it, t, vm.keyTolUs) }
                SectionLabel(if (k != null) "Keyframe easing" else "${keys.size} keyframes · move the playhead onto one to set its easing")
                if (k != null) PillRow {
                    for (e in listOf(Ease.LINEAR, Ease.SMOOTH, Ease.EASE_IN, Ease.EASE_OUT, Ease.EASE_IN_OUT, Ease.HOLD)) {
                        Pill(cap(e.name.lowercase()), k.ease == e, {
                            vm.editClip { cl ->
                                fun f(a: AnimFloat) = a.copy(keys = a.keys.map { kk -> if (abs(kk.timeUs - k.timeUs) <= vm.keyTolUs) kk.copy(ease = e) else kk })
                                val x = cl.transform
                                cl.copy(transform = Transform(f(x.x), f(x.y), f(x.scale), f(x.rotation), f(x.opacity)))
                            }
                        })
                    }
                }
            }
        }
    }
}

private fun defaultScale(p: Project, c: Clip): Float = when {
    p.trackOf(c.id)?.kind == TrackKind.MAIN -> 1f
    c.kind == ClipKind.STICKER -> 0.4f
    c.kind == ClipKind.TEXT -> 1f
    else -> 0.5f
}

@Composable
private fun TransformRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, unit: String, animated: Boolean, onChange: (Float) -> Unit, onDone: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Palette.Text, fontSize = 13.sp, modifier = Modifier.width(64.dp).clearAndSetSemantics {})
        if (animated) Box(Modifier.size(6.dp).background(Palette.Keyframe, CircleShape)) else Spacer(Modifier.size(6.dp))
        androidx.compose.material3.Slider(
            value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, onValueChangeFinished = onDone, valueRange = range,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics {
                contentDescription = label
                stateDescription = "%.1f".format(value) + (if (unit == "°") " degrees" else unit) + if (animated) ", keyframed" else ""
            },
            colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Palette.Text, activeTrackColor = Palette.Accent, inactiveTrackColor = Palette.Surface2),
        )
        NumberField(value, unit, label) { v ->
            // Typed values may go past the slider: down to a quarter of a positive minimum, or 4x either way.
            val lo = if (range.start > 0f) range.start / 4 else range.start * 4
            onChange(v.coerceIn(lo, range.endInclusive * 4)); onDone()
        }
    }
}

/** A compact numeric field that commits on Done. */
@Composable
fun NumberField(value: Float, unit: String, label: String? = null, onCommit: (Float) -> Unit) {
    var text by remember(value) { mutableStateOf("%.1f".format(value)) }
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // 34 dp to the eye; the whole 48 dp target around it focuses the field.
    Row(Modifier.pointerInput(Unit) { detectTapGestures { focus.requestFocus() } }.minimumInteractiveComponentSize()
        .width(76.dp).heightIn(min = 34.dp).background(Palette.Surface1, RoundedCornerShape(8.dp)).border(1.dp, if (focused) Palette.Accent else Palette.Border, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            text, { text = it }, singleLine = true,
            textStyle = TextStyle(color = Palette.Text, fontSize = 13.sp, textAlign = TextAlign.End),
            cursorBrush = SolidColor(Palette.Accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { text.replace(',', '.').toFloatOrNull()?.let(onCommit) }),
            modifier = Modifier.weight(1f).focusRequester(focus).onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = if (label != null) "$label value, ${if (unit == "°") "degrees" else unit}" else unit },
        )
        Text(unit, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 2.dp).clearAndSetSemantics {})
    }
}

// ---- crop & flip -----------------------------------------------------------------------------------

@Composable
fun CropPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    val key = "crop-${c.id}"
    val cr = c.crop
    PanelScaffold("Crop & flip", close, actions = {
        IconButton(onClick = { vm.editClip { it.copy(crop = Crop(), flipH = false, flipV = false) } }) { Icon(Icons.Default.RestartAlt, "Reset", tint = Palette.Text) }
    }) {
        Scroll {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton("Flip H", icon = Icons.Default.Flip, onClick = { vm.editClip { it.copy(flipH = !it.flipH) } })
                GhostButton("Flip V", icon = Icons.Default.Flip, onClick = { vm.editClip { it.copy(flipV = !it.flipV) } }, modifier = Modifier)
                GhostButton("Rotate", icon = Icons.Default.Rotate90DegreesCw, onClick = {
                    vm.editClip { cl ->
                        val r = cl.transform.rotation
                        val lt = vm.localTime(cl)
                        val nr = ((r.at(lt) / 90f).roundToInt() * 90f + 90f).let { if (it > 180f) it - 360f else it }
                        cl.copy(transform = cl.transform.copy(rotation = Keyframes.set(r, lt, nr)))
                    }
                })
            }
            ValueSlider("Left", cr.left * 100, 0f..45f, { v -> vm.editClip(key) { it.copy(crop = it.crop.copy(left = v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) })
            ValueSlider("Right", cr.right * 100, 0f..45f, { v -> vm.editClip(key) { it.copy(crop = it.crop.copy(right = v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) })
            ValueSlider("Top", cr.top * 100, 0f..45f, { v -> vm.editClip(key) { it.copy(crop = it.crop.copy(top = v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) })
            ValueSlider("Bottom", cr.bottom * 100, 0f..45f, { v -> vm.editClip(key) { it.copy(crop = it.crop.copy(bottom = v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) })
        }
    }
}

// ---- transitions -----------------------------------------------------------------------------------

@Composable
fun TransitionPanel(vm: EditorViewModel, p: Project, clipId: String, close: () -> Unit) {
    val c = p.clipById(clipId)
    if (c == null) {
        androidx.compose.runtime.LaunchedEffect(Unit) { close() }
        return
    }
    val tr = c.transitionIn
    val idx = p.main.clips.indexOfFirst { it.id == clipId }
    val prev = p.main.clips.getOrNull(idx - 1)
    val maxD = (minOf(prev?.durationUs ?: 0, c.durationUs) / 2).coerceAtLeast(TimelineEdit.MIN_CLIP_US)
    var duration by remember(clipId) { mutableStateOf(tr?.durationUs ?: minOf(800_000L, maxD)) }
    PanelScaffold("Transition", close, actions = {
        Text(
            "Apply to all", color = Palette.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) {
                if (lockedLane(p, clipId)) return@clickable
                vm.edit { TimelineEdit.setTransitionAll(it, tr) }
                Errors.toast(if (tr == null) "Removed all transitions" else "Applied to all cuts")
            }.minimumInteractiveComponentSize().padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }) {
        // Duration first, so it stays in view above the grid.
        ValueSlider("Duration", duration / 1e6f, 0.1f..(maxD / 1e6f).coerceAtLeast(0.11f),
            onChange = { v ->
                duration = (v * 1e6).toLong()
                if (tr != null) vm.edit("trd-$clipId") { TimelineEdit.setTransition(it, clipId, tr.copy(durationUs = duration)) }
            }, onDone = { vm.seal() }, display = { "%.1fs".format(it) }, enabled = tr != null)
        Scroll {
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Tile("None", tr == null, { if (!lockedLane(p, clipId)) vm.edit { TimelineEdit.setTransition(it, clipId, null) } }) { Text("—", color = Palette.Muted, fontSize = 20.sp) }
                for (info in TransitionCatalog.all) {
                    Tile(info.name, tr?.type == info.id, {
                        if (!lockedLane(p, clipId)) {
                            vm.edit { TimelineEdit.setTransition(it, clipId, Transition(info.id, duration.coerceAtMost(maxD))) }
                            vm.seek((c.startUs - 300_000).coerceAtLeast(0), true)
                        }
                    }) { TransitionGlyph(info.id) }
                }
            }
        }
    }
}

/** A small abstract picture of a transition: two frames, A and B, as the type mixes them. */
@Composable
fun TransitionGlyph(id: String) {
    Canvas(Modifier.size(40.dp, 30.dp).clip(RoundedCornerShape(4.dp))) {
        val a = Color(0xFF2FB5A3)
        val b = Color(0xFF8E7CF0)
        val w = size.width
        val h = size.height
        when {
            id.startsWith("wipe") || id.startsWith("slide") || id.startsWith("push") -> {
                val vertical = id.endsWith("up") || id.endsWith("down")
                drawRect(a, Offset.Zero, size)
                if (vertical) drawRect(b, Offset(0f, h / 2), Size(w, h / 2)) else drawRect(b, Offset(w / 2, 0f), Size(w / 2, h))
                if (!id.startsWith("wipe")) drawLine(Color.White, if (vertical) Offset(0f, h / 2) else Offset(w / 2, 0f), if (vertical) Offset(w, h / 2) else Offset(w / 2, h), 2f)
            }
            id.startsWith("circle") || id == "clock" -> { drawRect(a, Offset.Zero, size); drawCircle(b, h * 0.38f) }
            id.startsWith("zoom") || id == "spin" -> { drawRect(a, Offset.Zero, size); drawRect(b, Offset(w * 0.25f, h * 0.25f), Size(w / 2, h / 2)) }
            id == "dip_black" -> { drawRect(a, Offset.Zero, Size(w / 3, h)); drawRect(Color.Black, Offset(w / 3, 0f), Size(w / 3, h)); drawRect(b, Offset(2 * w / 3, 0f), Size(w / 3, h)) }
            id == "dip_white" || id == "flash" -> { drawRect(a, Offset.Zero, Size(w / 3, h)); drawRect(Color.White, Offset(w / 3, 0f), Size(w / 3, h)); drawRect(b, Offset(2 * w / 3, 0f), Size(w / 3, h)) }
            id == "blinds" || id == "blocks" || id == "pixelize" || id == "glitch" -> {
                val n = 5
                for (i in 0 until n) drawRect(if (i % 2 == 0) a else b, Offset(i * w / n, 0f), Size(w / n + 1, h))
            }
            else -> {
                drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(a, b)), Offset.Zero, size)
            }
        }
    }
}

// ---- blend -----------------------------------------------------------------------------------------

@Composable
fun BlendPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    val bt = LocalBatchTargets.current
    // Opacity is keyed by the keyframe diamond: in a batch the slider shows the first clip a change reaches (see panelAnim).
    val op = bt?.reach { it.transform.opacity }
    val oc = op?.shown ?: c
    val t = vm.localTime(oc)
    PanelScaffold("Blend", close) {
        Scroll {
            PillRow { for (m in BlendMode.entries) Pill(cap(m.name.lowercase()), c.blend == m, { vm.editTargets(c) { it.copy(blend = m) } }) }
            ValueSlider("Opacity", oc.transform.opacity.at(t) * 100, 0f..100f,
                { v -> vm.editTargets(c, "op-${c.id}") { cl -> vm.panelAnim(bt != null, cl.transform.opacity, cl, v / 100)?.let { cl.copy(transform = cl.transform.copy(opacity = it)) } ?: cl } },
                { vm.seal() }, { "%.0f%%".format(it) }, enabled = op == null || op.shown != null)
            op?.note("Opacity")?.let { Text(it, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
        }
    }
}

// ---- mask ------------------------------------------------------------------------------------------

@Composable
fun MaskPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    val m = c.mask ?: Mask()
    val t = vm.localTime(c)
    val key = "mask-${c.id}"
    fun set(f: (Mask, Clip) -> Mask) = vm.editClip(key) { it.copy(mask = f(it.mask ?: Mask(), it)) }
    PanelScaffold("Mask", close) {
        Scroll {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (s in MaskShape.entries) {
                    Tile(cap(s.name.lowercase()), m.shape == s, {
                        vm.editClip { cl ->
                            if (s == MaskShape.NONE) return@editClip cl.copy(mask = null)
                            var mk = (cl.mask ?: Mask()).copy(shape = s)
                            // Round shapes start round: height is a fraction of the layer height, so scale it by the aspect.
                            if (s == MaskShape.CIRCLE || s == MaskShape.HEART || s == MaskShape.STAR) {
                                val a = vm.current?.let { layerAspect(it, cl) } ?: 1f
                                mk = mk.copy(height = com.videotbd.core.anim((mk.width.value * a).coerceIn(0.02f, 2f)))
                            }
                            cl.copy(mask = mk)
                        }
                    }, size = 52.dp) { MaskGlyph(s) }
                }
            }
            val on = m.shape != MaskShape.NONE
            ValueSlider("X", m.x.at(t) * 100, 0f..100f, { v -> set { mk, cl -> mk.copy(x = vm.setAnim(mk.x, cl, v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) }, enabled = on)
            ValueSlider("Y", m.y.at(t) * 100, 0f..100f, { v -> set { mk, cl -> mk.copy(y = vm.setAnim(mk.y, cl, v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) }, enabled = on)
            ValueSlider("Width", m.width.at(t) * 100, 2f..200f, { v -> set { mk, cl -> mk.copy(width = vm.setAnim(mk.width, cl, v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) }, enabled = on)
            ValueSlider("Height", m.height.at(t) * 100, 2f..200f, { v -> set { mk, cl -> mk.copy(height = vm.setAnim(mk.height, cl, v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) }, enabled = on)
            ValueSlider("Rotation", m.rotation.at(t), -180f..180f, { v -> set { mk, cl -> mk.copy(rotation = vm.setAnim(mk.rotation, cl, v)) } }, { vm.seal() }, { "%.0f°".format(it) }, enabled = on)
            ValueSlider("Feather", m.feather.at(t) * 100, 0f..50f, { v -> set { mk, cl -> mk.copy(feather = vm.setAnim(mk.feather, cl, v / 100)) } }, { vm.seal() }, { "%.0f%%".format(it) }, enabled = on)
            ToggleRow("Invert", m.invert, { inv -> set { mk, _ -> mk.copy(invert = inv) } }, enabled = on)
        }
    }
}

/** The layer's displayed width / height (rotation and crop applied); 1 when unknown. */
fun layerAspect(p: Project, c: Clip): Float {
    val m = p.mediaById(c.mediaId) ?: return 1f
    val sideways = m.rotation % 180 != 0
    val w = (if (sideways) m.height else m.width) * (1 - c.crop.left - c.crop.right)
    val h = (if (sideways) m.width else m.height) * (1 - c.crop.top - c.crop.bottom)
    return if (w > 0 && h > 0) w / h else 1f
}

@Composable
private fun MaskGlyph(s: MaskShape) {
    Canvas(Modifier.size(28.dp)) {
        val col = Palette.Text
        val st = Stroke(2.dp.toPx())
        val w = size.width
        val h = size.height
        when (s) {
            MaskShape.NONE -> drawLine(col, Offset(0f, h), Offset(w, 0f), 2.dp.toPx())
            MaskShape.LINEAR -> { drawRect(col.copy(alpha = 0.4f), Offset.Zero, Size(w, h / 2)); drawLine(col, Offset(0f, h / 2), Offset(w, h / 2), 2.dp.toPx()) }
            MaskShape.MIRROR -> { drawRect(col.copy(alpha = 0.4f), Offset(0f, h / 3), Size(w, h / 3)); drawLine(col, Offset(0f, h / 3), Offset(w, h / 3), 2.dp.toPx()); drawLine(col, Offset(0f, 2 * h / 3), Offset(w, 2 * h / 3), 2.dp.toPx()) }
            MaskShape.CIRCLE -> drawCircle(col, w / 2.2f, style = st)
            MaskShape.RECTANGLE -> drawRect(col, Offset(w * 0.1f, h * 0.2f), Size(w * 0.8f, h * 0.6f), style = st)
            MaskShape.HEART -> {
                val path = Path().apply {
                    moveTo(w / 2, h * 0.9f)
                    cubicTo(-w * 0.2f, h * 0.45f, w * 0.25f, -h * 0.1f, w / 2, h * 0.28f)
                    cubicTo(w * 0.75f, -h * 0.1f, w * 1.2f, h * 0.45f, w / 2, h * 0.9f)
                }
                drawPath(path, col, style = st)
            }
            MaskShape.STAR -> {
                val path = Path()
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) w / 2 else w / 4.5f
                    val a = Math.PI / 5 * i - Math.PI / 2
                    val x = (w / 2 + r * kotlin.math.cos(a)).toFloat()
                    val y = (h / 2 + r * kotlin.math.sin(a)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                drawPath(path, col, style = st)
            }
        }
    }
}

// ---- chroma key ------------------------------------------------------------------------------------

@Composable
fun ChromaPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    val k = c.chromaKey
    val key = "chroma-${c.id}"
    fun set(f: (ChromaKey) -> ChromaKey) = vm.editClip(key) { it.copy(chromaKey = f(it.chromaKey ?: ChromaKey())) }
    PanelScaffold("Chroma key", close) {
        Scroll {
            ToggleRow("Remove a colour", k != null, { on -> vm.editClip { it.copy(chromaKey = if (on) (it.chromaKey ?: ChromaKey()) else null) } })
            if (k != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(Color(k.color)).border(2.dp, Palette.Text, CircleShape).semantics { contentDescription = "Key colour, ${colorName(k.color)}" })
                    Pill("Green", k.color == 0xFF00B140.toInt(), { set { it.copy(color = 0xFF00B140.toInt()) }; vm.seal() })
                    Pill("Blue", k.color == 0xFF0047BB.toInt(), { set { it.copy(color = 0xFF0047BB.toInt()) }; vm.seal() })
                    GhostButton("Pick", icon = Icons.Default.Colorize, onClick = {
                        vm.pause()
                        vm.player.captureFrame(vm.playhead.value) { bmp ->
                            if (bmp == null) Errors.toast("Frame capture isn't available yet")
                            // Arm only for the clip Pick was pressed for: if another clip got selected while the frame
                            // was captured, the pick would key that one instead.
                            else if ((vm.selection.value as? com.videotbd.app.editor.Selection.ClipSel)?.id == c.id) vm.eyedropper.value = bmp
                        }
                    })
                }
                ValueSlider("Tolerance", k.tolerance, 0f..1f, { v -> set { it.copy(tolerance = v) } }, { vm.seal() }, { "%.0f".format(it * 100) })
                ValueSlider("Softness", k.softness, 0f..1f, { v -> set { it.copy(softness = v) } }, { vm.seal() }, { "%.0f".format(it * 100) })
                ValueSlider("Spill", k.spill, 0f..1f, { v -> set { it.copy(spill = v) } }, { vm.seal() }, { "%.0f".format(it * 100) })
                ToggleRow("Show matte", k.showMatte, { on -> set { it.copy(showMatte = on) }; vm.seal() }, sub = "White is kept, black is removed")
            }
        }
    }
}

// ---- voice fx --------------------------------------------------------------------------------------

@Composable
fun VoiceFxPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    PanelScaffold("Voice effects", close) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Tile("None", c.audio.voiceFx.isEmpty(), { vm.editTargets(c) { it.copy(audio = it.audio.copy(voiceFx = "")) } }) { Text("—", color = Palette.Muted, fontSize = 20.sp) }
            for (t in VoiceFx.types) {
                Tile(cap(t), c.audio.voiceFx == t, { vm.editTargets(c) { it.copy(audio = it.audio.copy(voiceFx = t)) } }) {
                    Icon(voiceIcon(t), null, tint = if (c.audio.voiceFx == t) Palette.Accent else Palette.Text)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun voiceIcon(t: String) = when (t) {
    "chipmunk" -> Icons.Default.EmojiEmotions
    "deep" -> Icons.Default.GraphicEq
    "robot" -> Icons.Default.SmartToy
    "echo", "reverb" -> Icons.Default.SurroundSound
    "telephone" -> Icons.Default.Phone
    "megaphone" -> Icons.Default.Campaign
    else -> Icons.Default.RecordVoiceOver
}

// ---- clean audio -----------------------------------------------------------------------------------

@Composable
fun CleanAudioPanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    val targets = LocalBatchTargets.current?.clips ?: listOf(c)
    // Strength and Enhance voice tune noise reduction where it is on, so in a batch they change only the clips that
    // have it on and show the first of those, not the first clip: filling in Denoise() (on, 80 %) for a clip without
    // settings would switch noise reduction on for it, and only the Reduce noise switch should do that.
    val on = targets.filter { it.audio.denoise?.enabled == true }
    val d = (on.firstOrNull() ?: c).audio.denoise
    val key = "dn-${c.id}"
    var comparing by remember { mutableStateOf(false) }
    var scan by remember(c.id) { mutableStateOf<com.videotbd.ai.AudioScan.Result?>(null) }
    fun tune(f: (Denoise) -> Denoise) = vm.editTargets(c, key) { cl ->
        val dn = cl.audio.denoise
        if (dn?.enabled == true) cl.copy(audio = cl.audio.copy(denoise = f(dn))) else cl
    }
    PanelScaffold("Clean audio", close) {
        Scroll {
            // In a batch: on when every clip has it on; a tap on a mixed selection turns it on for all of them.
            ToggleRow("Reduce noise", on.size == targets.size, { v -> vm.editTargets(c) { it.copy(audio = it.audio.copy(denoise = (it.audio.denoise ?: Denoise()).copy(enabled = v))) } },
                sub = if (on.isNotEmpty() && on.size < targets.size) "On for ${on.size} of ${targets.size} clips: Strength and Enhance voice change those"
                else "Removes hiss, hum, wind and room noise")
            ValueSlider("Strength", (d?.strength ?: 0.8f) * 100, 0f..100f, { v -> tune { it.copy(strength = v / 100) } }, { vm.seal() }, { "%.0f%%".format(it) }, enabled = on.isNotEmpty())
            ToggleRow("Enhance voice", if (on.isEmpty()) d?.enhanceVoice == true else on.all { it.audio.denoise?.enhanceVoice == true },
                { v -> tune { it.copy(enhanceVoice = v) }; vm.seal() }, sub = "Presence EQ and gentle compression", enabled = on.isNotEmpty())
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                // Hold to hear the original.
                Box(
                    Modifier
                        // TalkBack can't hold: a double-tap switches between the original and the cleaned sound.
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = "Compare with the original"
                            stateDescription = if (comparing) "Playing the original" else "Playing the cleaned sound"
                            onClick(if (comparing) "Hear the cleaned sound" else "Hear the original") {
                                comparing = !comparing
                                vm.player.setCleanBypass(comparing)
                                if (comparing && !vm.playing.value) vm.togglePlay()
                                true
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onPress = {
                                comparing = true
                                vm.player.setCleanBypass(true)
                                if (!vm.playing.value) vm.togglePlay()
                                tryAwaitRelease()
                                vm.player.setCleanBypass(false)
                                comparing = false
                            })
                        }
                        .minimumInteractiveComponentSize().heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(if (comparing) Palette.Accent else Palette.Surface1)
                        .border(1.dp, Palette.Border, RoundedCornerShape(22.dp))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(if (comparing) "Original" else "Hold to compare", color = if (comparing) Palette.OnAccent else Palette.Text, fontSize = 14.sp) }
                if (!LocalBatchEdit.current) GhostButton("Scan", icon = Icons.Default.Search, onClick = {
                    val m = p.mediaById(c.mediaId) ?: return@GhostButton
                    if (lockedLane(p, c.id)) return@GhostButton
                    val clipId = c.id
                    Jobs.run(vm, "Scanning audio", "scan", { ctx, pr -> com.videotbd.ai.AudioScan.scan(ctx, m) { pr.report(it) } }) { r ->
                        val res = r as? com.videotbd.ai.AudioScan.Result ?: return@run
                        scan = res
                        // The scanned clip, whatever is selected or edited by the time the scan ends.
                        vm.edit { pr ->
                            TimelineEdit.updateClip(pr, clipId) { cl -> cl.copy(audio = cl.audio.copy(denoise = (cl.audio.denoise ?: Denoise()).copy(enabled = res.suggestedStrength > 0f, strength = res.suggestedStrength.coerceIn(0f, 1f).let { if (it == 0f) 0.5f else it }))) }
                        }
                    }
                })
            }
            scan?.let { s ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).background(Palette.Surface1, RoundedCornerShape(10.dp)).padding(12.dp)) {
                    Text(if (s.noisy) "Noisy recording: strength set to ${(s.suggestedStrength * 100).roundToInt()}%" else "This sound is already clean", color = Palette.Text, fontSize = 14.sp)
                    Text("Noise floor %.0f dBFS · loudness %.1f LUFS".format(s.noiseFloorDb, s.lufs), color = Palette.Muted, fontSize = 12.sp)
                }
            }
        }
    }
}

// ---- beats -----------------------------------------------------------------------------------------

@Composable
fun BeatsPanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    var bpm by remember(c.id) { mutableStateOf<Double?>(null) }
    PanelScaffold("Beats", close) {
        Scroll {
            Text(
                if (c.beatsUs.isEmpty()) "Find the beats of this music to snap cuts to them." else "${c.beatsUs.size} beats" + ((bpm ?: bpmOf(c.beatsUs))?.let { " · %.0f BPM".format(it) } ?: ""),
                color = Palette.Text, fontSize = 14.sp, modifier = Modifier.padding(16.dp),
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentButton("Detect beats", onClick = { if (!lockedLane(p, c.id)) detectBeats(vm, c.id) { bpm = it } }, height = 44.dp)
                if (c.beatsUs.isNotEmpty()) GhostButton("Clear", onClick = { vm.editClip { it.copy(beatsUs = emptyList()) } })
            }
            if (c.beatsUs.isNotEmpty()) {
                SectionLabel("Auto-cut the main track to the beat")
                PillRow {
                    for (n in listOf(1, 2, 4, 8)) Pill(if (n == 1) "Every beat" else "Every $n beats", false, mode = PillMode.ACTION, onClick = {
                        if (vm.current?.main?.locked == true) {
                            Errors.toast("The Video lane is locked")
                            return@Pill
                        }
                        val before = vm.current
                        vm.edit { pr -> safe("Auto-cut", pr) { com.videotbd.ai.BeatSync.autoCutToBeats(pr, c.id, n) } }
                        // The cuts move by fractions of a second: say what happened.
                        Errors.toast(if (vm.current == before) "The cuts are already on the beat" else "Cut points moved to the beat")
                    })
                }
            }
        }
    }
}

/** Tempo from the median gap between beats. */
private fun bpmOf(beats: List<Long>): Double? {
    if (beats.size < 3) return null
    val gaps = beats.sorted().zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
    val median = gaps.getOrNull(gaps.size / 2) ?: return null
    return 60_000_000.0 / median
}

fun detectBeats(vm: EditorViewModel, clipId: String, onBpm: (Double) -> Unit = {}) {
    val p0 = vm.current ?: return
    val m = p0.mediaById(p0.clipById(clipId)?.mediaId) ?: return
    Jobs.run(vm, "Finding beats", "beats", { ctx, _ -> com.videotbd.ai.BeatSync.detect(ctx, m) }) { r ->
        val beats = r as? com.videotbd.ai.BeatSync.Beats ?: return@run
        vm.edit { pr -> safe("Beats", pr) { com.videotbd.ai.BeatSync.applyBeats(pr, clipId, beats) } }
        onBpm(beats.bpm)
        Errors.toast("%d beats · %.0f BPM".format(beats.beatsUs.size, beats.bpm))
    }
}
