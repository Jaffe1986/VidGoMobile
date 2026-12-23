package com.videotbd.app.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videotbd.app.editor.EditorViewModel
import com.videotbd.app.ui.GhostButton
import com.videotbd.app.ui.rememberHaptics
import com.videotbd.app.ui.theme.Palette
import com.videotbd.core.Caption
import com.videotbd.core.Captions
import com.videotbd.core.Project
import com.videotbd.core.Word
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** A nudge of a word's start or end, in µs. */
private const val NUDGE_US = 50_000L

/** The word timings the highlight uses (what the editor shows): spread over the text when the caption has none. */
internal fun displayWords(c: Caption): List<Word> {
    val raw = c.words.ifEmpty { Captions.spreadWords(c.text.split(Regex("\\s+")).filter { it.isNotBlank() }, c.startUs, c.endUs) }
    return Captions.normalizeWords(raw, c.startUs, c.endUs)
}

/**
 * Sets word [index] of caption [id] by hand in [p]. A caption without word timings (typed by hand) gets them
 * first, spread over its text, in the same edit.
 */
internal fun withWordTiming(p: Project, id: String, index: Int, startUs: Long, endUs: Long): Project {
    val c = p.captions.firstOrNull { it.id == id } ?: return p
    val base = if (c.words.isEmpty()) Captions.setText(p.captions, id, c.text) else p.captions
    return p.copy(captions = Captions.setWordTiming(base, id, index, startUs, endUs))
}

private fun secs(us: Long) = "%.2f".format(us / 1_000_000.0)

/**
 * The word timing editor for one caption: word chips, a strip of the caption's span with draggable start and
 * end handles for the selected word, nudges, playhead buttons and a word preview. Every change goes through
 * [Captions.setWordTiming] (the word becomes manual), so the preview re-renders as it changes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordTimingEditor(vm: EditorViewModel, p: Project, c: Caption, index: Int, onBack: () -> Unit) {
    val playhead by vm.playhead.collectAsState()
    val words = remember(c) { displayWords(c) }
    val leadUs = p.captionStyle.highlightLeadMs * 1000L
    var sel by remember(c.id) { mutableIntStateOf(-1) }
    if (sel >= words.size) sel = words.lastIndex
    val scope = rememberCoroutineScope()
    var playJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) { onDispose { playJob?.cancel() } }

    fun select(i: Int) {
        sel = i
        playJob?.cancel()
        vm.pause()
        // Just before the word lights up, so the highlight is seen coming on.
        vm.seek((words[i].startUs - leadUs).coerceAtLeast(0), true)
    }
    fun set(i: Int, s: Long, e: Long, merge: String? = null) = vm.edit(merge) { pr -> withWordTiming(pr, c.id, i, s, e) }
    fun nudgeStart(i: Int, d: Long) = set(i, words[i].startUs + d, words[i].endUs)
    fun nudgeEnd(i: Int, d: Long) = set(i, words[i].startUs, words[i].endUs + d)
    fun startAtPlayhead(i: Int) = set(i, vm.playhead.value, maxOf(words[i].endUs, vm.playhead.value + 40_000))
    fun endAtPlayhead(i: Int) = set(i, minOf(words[i].startUs, vm.playhead.value - 40_000), vm.playhead.value)
    fun playWord(i: Int) {
        val w = words[i]
        val from = (w.startUs - 500_000).coerceAtLeast(0)
        val to = w.endUs + 300_000
        playJob?.cancel()
        vm.pause()
        vm.seek(from, true)
        vm.player.play()
        playJob = scope.launch {
            // Stops at the end, or when playback stops some other way; a time limit in case the clock stalls.
            val deadline = System.nanoTime() + (to - from + 3_000_000L) * 1000
            var started = false
            while (isActive && System.nanoTime() < deadline) {
                if (vm.player.playing.value) started = true else if (started) break
                if (vm.player.positionUs.value >= to) break
                delay(15)
            }
            vm.pause()
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to captions", tint = Palette.Text) }
            Text(
                "Word timing · caption ${index + 1}", color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f).semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val anyManual = c.words.any { it.manual }
            TextButton(onClick = { vm.edit { pr -> pr.copy(captions = Captions.resetWordTiming(pr.captions, c.id)) } }, enabled = anyManual) {
                Icon(Icons.Default.Restore, null, tint = if (anyManual) Palette.Accent else Palette.Border)
                Spacer(Modifier.width(4.dp))
                Text("Reset timing", color = if (anyManual) Palette.Accent else Palette.Muted, fontSize = 13.sp)
            }
        }
        if (words.isEmpty()) {
            Text("This caption has no words yet. Type its text first.", color = Palette.Muted, modifier = Modifier.padding(16.dp))
            return@Column
        }
        Text(
            if (p.captionStyle.wordHighlight) "Tap a word to fine-tune when it highlights"
            else "Tap a word to fine-tune when it highlights. Word highlight is off: turn it on in Style to see it.",
            color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp),
        )
        // Word chips.
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            words.forEachIndexed { i, w -> WordChip(w, i, i == sel) { select(i) } }
        }
        WordStrip(
            c, words, sel, playhead, leadUs,
            onSelect = { select(it) },
            onSet = { i, s, e, merge -> set(i, s, e, merge) },
            onDragEnd = { vm.seal() },
            nudgeStart = { i, d -> nudgeStart(i, d) },
            nudgeEnd = { i, d -> nudgeEnd(i, d) },
            startAtPlayhead = { startAtPlayhead(it) },
            endAtPlayhead = { endAtPlayhead(it) },
        )
        if (sel < 0) {
            Text("Select a word to change its timing.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            return@Column
        }
        val w = words[sel]
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Readout("Start", w.startUs)
                NudgeButton("−0.05", "Start earlier by 0.05 seconds") { nudgeStart(sel, -NUDGE_US) }
                NudgeButton("+0.05", "Start later by 0.05 seconds") { nudgeStart(sel, NUDGE_US) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Readout("End", w.endUs)
                NudgeButton("−0.05", "End earlier by 0.05 seconds") { nudgeEnd(sel, -NUDGE_US) }
                NudgeButton("+0.05", "End later by 0.05 seconds") { nudgeEnd(sel, NUDGE_US) }
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            GhostButton("Start at playhead", onClick = { startAtPlayhead(sel) })
            GhostButton("End at playhead", onClick = { endAtPlayhead(sel) })
            GhostButton("Play word", icon = Icons.Default.PlayArrow, onClick = { playWord(sel) })
        }
        if (p.captionStyle.wordHighlight && leadUs > 0) Text(
            "Lights up at ${secs((w.startUs - leadUs).coerceAtLeast(0))} s (lead ${p.captionStyle.highlightLeadMs} ms, set in Style)",
            color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun Readout(label: String, us: Long) {
    Text(
        "$label ${secs(us)} s", color = Palette.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
        modifier = Modifier.padding(end = 4.dp).semantics { contentDescription = "$label ${secs(us)} seconds" },
    )
}

/** One word: selectable, 48 dp tall, with a dot when it was timed by hand. */
@Composable
private fun WordChip(w: Word, i: Int, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 3.dp)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .minimumInteractiveComponentSize()
            .semantics(mergeDescendants = true) { contentDescription = "Word ${i + 1}, ${w.text.trim()}" + if (w.manual) ", set by hand" else "" },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(16.dp)).background(if (selected) Palette.Accent else Palette.Surface1)
                .border(1.dp, if (selected) Palette.Accent else Palette.Border, RoundedCornerShape(16.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp).clearAndSetSemantics {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(w.text.trim(), color = if (selected) Palette.OnAccent else Palette.Text, fontSize = 14.sp, maxLines = 1)
            if (w.manual) Text(" •", color = if (selected) Palette.OnAccent else Palette.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * The caption's span with a block per word. The selected word has start and end handles to drag (snapping to the
 * playhead, with a haptic tick); a tap selects the word under it. For screen readers each block is a node with
 * the nudges and the playhead settings as actions.
 */
@Composable
private fun WordStrip(
    c: Caption,
    words: List<Word>,
    sel: Int,
    playhead: Long,
    leadUs: Long,
    onSelect: (Int) -> Unit,
    onSet: (Int, Long, Long, String?) -> Unit,
    onDragEnd: () -> Unit,
    nudgeStart: (Int, Long) -> Unit,
    nudgeEnd: (Int, Long) -> Unit,
    startAtPlayhead: (Int) -> Unit,
    endAtPlayhead: (Int) -> Unit,
) {
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    val wordsNow by rememberUpdatedState(words)
    val selNow by rememberUpdatedState(sel)
    val playheadNow by rememberUpdatedState(playhead)
    val span = (c.endUs - c.startUs).coerceAtLeast(1)
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(64.dp)
            .clip(RoundedCornerShape(8.dp)).background(Palette.Bg0).border(1.dp, Palette.Border, RoundedCornerShape(8.dp)),
    ) {
        val wPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        fun x(t: Long) = (t - c.startUs).toFloat() / span * wPx
        fun toDp(px: Float) = with(density) { px.toDp() }
        val handleOut = with(density) { 36.dp.toPx() }
        val handleIn = with(density) { 12.dp.toPx() }
        val snapPx = with(density) { 10.dp.toPx() }

        // Taps: the word under the finger (not over the selected word's handles, which are for dragging).
        Box(
            Modifier.fillMaxWidth().fillMaxHeight().pointerInput(c.id, wPx) {
                detectTapGestures { o ->
                    val ws = wordsNow
                    val s = selNow
                    if (s in ws.indices) {
                        val xs = x(ws[s].startUs)
                        val xe = x(ws[s].endUs)
                        if (o.x in (xs - handleOut)..(xs + handleIn) || o.x in (xe - handleIn)..(xe + handleOut)) return@detectTapGestures
                    }
                    val t = c.startUs + (o.x / wPx * span).toLong()
                    val i = ws.indexOfLast { it.startUs <= t }.coerceAtLeast(0)
                    if (i in ws.indices) onSelect(i)
                }
            },
        )

        // When the selected word lights up (its times less the lead): a faint band along the top.
        if (sel in words.indices && leadUs > 0) {
            val a = x((words[sel].startUs - leadUs).coerceAtLeast(c.startUs))
            val b = x((words[sel].endUs - leadUs).coerceAtLeast(c.startUs))
            Box(
                Modifier.offset { IntOffset(a.roundToInt(), 0) }.width(toDp((b - a).coerceAtLeast(1f))).height(4.dp)
                    .background(Palette.Accent.copy(alpha = 0.5f)).clearAndSetSemantics {},
            )
        }

        words.forEachIndexed { i, w ->
            val a = x(w.startUs)
            val b = x(w.endUs)
            val selected = i == sel
            Box(
                Modifier.offset { IntOffset(a.roundToInt(), 0) }.width(toDp((b - a).coerceAtLeast(2f))).fillMaxHeight()
                    .padding(vertical = 12.dp, horizontal = 1.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (selected) Palette.Accent else if (w.manual) Palette.Caption.copy(alpha = 0.45f) else Palette.Surface2)
                    .semantics {
                        contentDescription = "Word ${i + 1} timing, ${w.text.trim()}, ${secs(w.startUs)} to ${secs(w.endUs)} seconds" + if (w.manual) ", set by hand" else ""
                        role = Role.Button
                        this.selected = selected
                        onClick("Select") { onSelect(i); true }
                        customActions = listOf(
                            CustomAccessibilityAction("Start earlier 0.05 seconds") { nudgeStart(i, -NUDGE_US); true },
                            CustomAccessibilityAction("Start later 0.05 seconds") { nudgeStart(i, NUDGE_US); true },
                            CustomAccessibilityAction("End earlier 0.05 seconds") { nudgeEnd(i, -NUDGE_US); true },
                            CustomAccessibilityAction("End later 0.05 seconds") { nudgeEnd(i, NUDGE_US); true },
                            CustomAccessibilityAction("Start at playhead") { startAtPlayhead(i); true },
                            CustomAccessibilityAction("End at playhead") { endAtPlayhead(i); true },
                        )
                    }
                    .padding(horizontal = 3.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    w.text.trim(), color = if (selected) Palette.OnAccent else Palette.Text, fontSize = 11.sp, maxLines = 1,
                    overflow = TextOverflow.Clip, softWrap = false, modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }

        // The playhead.
        if (playhead in c.startUs..c.endUs) Box(
            Modifier.offset { IntOffset((x(playhead) - with(density) { 1.dp.toPx() }).roundToInt(), 0) }.width(2.dp).fillMaxHeight()
                .background(Palette.Text).clearAndSetSemantics {},
        )

        // Drag handles of the selected word: 48 dp wide, reaching outwards so short words keep both grabbable.
        if (sel in words.indices) {
            for (isStart in listOf(true, false)) {
                val hx = if (isStart) x(words[sel].startUs) - handleOut else x(words[sel].endUs) - handleIn
                Box(
                    Modifier.offset { IntOffset(hx.roundToInt(), 0) }.width(48.dp).fillMaxHeight()
                        .clearAndSetSemantics {}
                        .pointerInput(c.id, sel, isStart, wPx) {
                            var orig = 0L
                            var acc = 0f
                            var snapped = false
                            var clamped = false
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    val w = wordsNow[sel]
                                    orig = if (isStart) w.startUs else w.endUs
                                    acc = 0f; snapped = false; clamped = false
                                    haptics.tick()
                                },
                                onDragEnd = onDragEnd,
                                onDragCancel = onDragEnd,
                            ) { change, dx ->
                                change.consume()
                                acc += dx
                                val raw = orig + (acc / wPx * span).toLong()
                                var t = raw.coerceIn(c.startUs, c.endUs)
                                val ph = playheadNow
                                val snap = ph in c.startUs..c.endUs && abs(x(t) - x(ph)) < snapPx
                                if (snap) t = ph
                                // A tick on catching the playhead, and on reaching the caption's edge.
                                if (snap && !snapped) haptics.tick()
                                snapped = snap
                                val atEdge = raw != t && !snap
                                if (atEdge && !clamped) haptics.tick()
                                clamped = atEdge
                                val w = wordsNow.getOrNull(sel) ?: return@detectHorizontalDragGestures
                                val key = "wt-${c.id}-$sel-${if (isStart) "s" else "e"}"
                                if (isStart) onSet(sel, t, w.endUs, key) else onSet(sel, w.startUs, t, key)
                            }
                        },
                ) {
                    Box(
                        Modifier.align(Alignment.CenterStart).offset(x = if (isStart) 34.dp else 10.dp).width(4.dp).height(48.dp)
                            .clip(RoundedCornerShape(2.dp)).background(Palette.Text),
                    )
                }
            }
        }
    }
}
