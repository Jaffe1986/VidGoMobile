package com.videotbd.app.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.videotbd.app.ui.PillMode
import com.videotbd.app.ui.touchTarget
import com.videotbd.app.util.spokenTime
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videotbd.app.editor.EditorViewModel
import com.videotbd.app.editor.LocalPickers
import com.videotbd.app.editor.Panel
import com.videotbd.app.editor.Selection
import com.videotbd.app.ui.AccentButton
import com.videotbd.app.ui.ColorSwatches
import com.videotbd.app.ui.GhostButton
import com.videotbd.app.ui.PanelScaffold
import com.videotbd.app.ui.Pill
import com.videotbd.app.ui.PillRow
import com.videotbd.app.ui.SectionLabel
import com.videotbd.app.ui.ToggleRow
import com.videotbd.app.ui.ValueSlider
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.Errors
import com.videotbd.app.util.formatBytes
import com.videotbd.app.util.formatSeconds
import com.videotbd.app.util.formatTime
import com.videotbd.app.util.quiet
import com.videotbd.app.util.safe
import com.videotbd.ai.SpeechModels
import com.videotbd.ai.Transcriber
import com.videotbd.core.Caption
import com.videotbd.core.CaptionPosition
import com.videotbd.core.Captions
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import com.videotbd.core.Transcript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val fallbackLanguages = listOf("auto" to "Auto-detect", "en" to "English")

@Composable
fun CaptionsPanel(vm: EditorViewModel, p: Project, close: () -> Unit) {
    var tab by remember { mutableIntStateOf(if (p.captions.isEmpty()) 0 else 1) }
    val ctx = LocalContext.current
    val pickers = LocalPickers.current
    val scope = rememberCoroutineScope()
    PanelScaffold("Captions", close, actions = {
        IconButton(onClick = {
            pickers.openDocument(arrayOf("application/x-subrip", "text/plain", "*/*")) { uri ->
                scope.launch {
                    val text = withContext(Dispatchers.IO) { safe("Read SRT", null) { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } } } ?: return@launch
                    val caps = try { Captions.fromSrt(text) } catch (e: Exception) { Errors.toast(e.message ?: "Not an SRT file"); return@launch }
                    vm.edit { pr -> pr.copy(captions = caps) }
                    Errors.toast("Imported ${caps.size} captions")
                    tab = 1
                }
            }
        }) { Icon(Icons.Default.FileDownload, "Import SRT", tint = Palette.Text) }
        IconButton(onClick = {
            if (p.captions.isEmpty()) { Errors.toast("No captions to export"); return@IconButton }
            pickers.createDocument("${p.name}.srt", "application/x-subrip") { uri ->
                scope.launch {
                    val srt = Captions.toSrt(vm.current?.captions.orEmpty())
                    withContext(Dispatchers.IO) { safe("Write SRT", Unit) { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(srt.toByteArray()) } } }
                    Errors.toast("Captions saved")
                }
            }
        }) { Icon(Icons.Default.FileUpload, "Export SRT", tint = Palette.Text) }
    }) {
        PillRow {
            Pill("Auto", tab == 0, { tab = 0 })
            Pill("Edit${if (p.captions.isNotEmpty()) " (${p.captions.size})" else ""}", tab == 1, { tab = 1 })
            Pill("Style", tab == 2, { tab = 2 })
            Spacer(Modifier.width(8.dp))
            ToggleChip("Show", p.captionsVisible) { on -> vm.edit { it.copy(captionsVisible = on) } }
        }
        when (tab) {
            0 -> AutoCaptions(vm, p) { tab = 1 }
            1 -> CueList(vm, p)
            else -> CaptionStylePanel(vm, p)
        }
    }
}

@Composable
private fun ToggleChip(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Pill(if (on) "$label ✓" else label, on, { onChange(!on) }, mode = PillMode.TOGGLE, semanticLabel = "$label captions")
}

@Composable
private fun AutoCaptions(vm: EditorViewModel, p: Project, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val languages = remember { quiet(fallbackLanguages) { captionLanguages() } }
    var lang by remember { mutableStateOf(languages.firstOrNull()?.first ?: "auto") }
    var size by remember { mutableStateOf(com.videotbd.ai.SpeechModels.defaultSize(ctx)) }
    var menuOpen by remember { mutableStateOf(false) }
    var onlySelected by remember { mutableStateOf(false) }
    val sel = vm.selectedClip
    Scroll {
        SectionLabel("Language")
        Box(Modifier.padding(horizontal = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Surface1).border(1.dp, Palette.Border, RoundedCornerShape(10.dp))
                    .clickable(onClickLabel = "Choose the language", role = Role.DropdownList) { menuOpen = true }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(languages.firstOrNull { it.first == lang }?.second ?: lang, color = Palette.Text, modifier = Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, null, tint = Palette.Muted)
            }
            DropdownMenu(menuOpen, { menuOpen = false }, Modifier.height(320.dp)) {
                for ((code, name) in languages) DropdownMenuItem(text = { Text(name) }, onClick = { lang = code; menuOpen = false })
            }
        }
        SectionLabel("Accuracy")
        PillRow {
            for ((s, label) in listOf("tiny" to "Fast", "base" to "Balanced", "small" to "Accurate")) {
                val m = remember(s, lang) { quiet(null) { SpeechModels.forLanguage(s, lang) } }
                val have = m != null && quiet(false) { SpeechModels.isDownloaded(ctx, m) }
                Pill("$label · ${m?.let { formatBytes(it.sizeBytes) } ?: s}${if (have) " ✓" else ""}", size == s, { size = s },
                    semanticLabel = "$label, ${m?.let { formatBytes(it.sizeBytes) } ?: s}${if (have) ", downloaded" else ""}")
            }
        }
        if (sel != null && sel.hasSound) ToggleRow("Only the selected clip", onlySelected, { onlySelected = it })
        Text(
            "Speech is recognised on this phone. Captions in the range are replaced. The model downloads once.",
            color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        Row(Modifier.padding(16.dp)) {
            AccentButton("Generate captions", onClick = {
                val range = if (onlySelected && sel != null) sel.startUs to sel.endUs else 0L to p.durationUs
                autoCaptions(vm, lang, size, range.first, range.second, onDone)
            })
        }
    }
}

private fun captionLanguages(): List<Pair<String, String>> = com.videotbd.ai.captionLanguages

/** Downloads the model if needed, transcribes in the JobService, then replaces captions in range (one undo step). */
fun autoCaptions(vm: EditorViewModel, lang: String, size: String, from: Long, to: Long, onDone: () -> Unit = {}) {
    val ctx = vm.getApplication<android.app.Application>()
    val model = safe("Speech models", null) { SpeechModels.forLanguage(size, lang) } ?: return
    fun transcribe() {
        val p0 = vm.current ?: return
        Jobs.run(vm, "Auto captions", "captions", { c, pr -> Transcriber(c).transcribe(p0, from, to, lang, model) { pr.report(it) } }) { r ->
            @Suppress("UNCHECKED_CAST")
            val caps = r as? List<Caption> ?: return@run
            vm.edit { pr ->
                var list = Captions.clearRange(pr.captions, from, to)
                for (c in caps) list = Captions.insert(list, c)
                pr.copy(captions = list)
            }
            Errors.toast(if (caps.isEmpty()) "No speech found" else "${caps.size} captions added")
            onDone()
        }
    }
    if (safe("Speech models", false) { SpeechModels.isDownloaded(ctx, model) }) transcribe()
    else Jobs.run(vm, "Downloading ${model.label}", "model", { c, pr -> SpeechModels.download(c, model) { pr.report(it) } }) { transcribe() }
}

@Composable
private fun CueList(vm: EditorViewModel, p: Project) {
    val playhead by vm.playhead.collectAsState()
    val playing by vm.playing.collectAsState()
    val selection by vm.selection.collectAsState()
    val caps = p.captions
    val current = caps.indexOfFirst { playhead >= it.startUs && playhead < it.endUs }
    val selId = (selection as? Selection.CaptionSel)?.id
    val list = rememberLazyListState()
    LaunchedEffect(current, playing) { if (playing && current >= 0) list.animateScrollToItem(maxOf(0, current - 1)) }
    // The word timing editor of one caption, in place of the list.
    var timingFor by remember { mutableStateOf<String?>(null) }
    val timingIndex = caps.indexOfFirst { it.id == timingFor }
    if (timingIndex >= 0) {
        WordTimingEditor(vm, p, caps[timingIndex], timingIndex, onBack = { timingFor = null })
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            GhostButton("Add at playhead", icon = Icons.Default.Add, onClick = {
                val start = playhead
                val next = caps.firstOrNull { it.startUs > start }?.startUs ?: Long.MAX_VALUE
                val end = minOf(start + 2_000_000, next, maxOf(p.durationUs, start + 500_000))
                if (end - start < 200_000 || Captions.at(caps, start) != null) { Errors.toast("There's already a caption here"); return@GhostButton }
                val c = Caption(startUs = start, endUs = end, text = "New caption")
                vm.edit { pr -> pr.copy(captions = Captions.insert(pr.captions, c)) }
                vm.select(Selection.CaptionSel(c.id))
            })
        }
        if (caps.isEmpty()) {
            Text("No captions yet. Use Auto, import an SRT, or add one.", color = Palette.Muted, modifier = Modifier.padding(16.dp))
            return@Column
        }
        if (caps.any { it.words.isNotEmpty() }) Text(
            "Select a caption, then Word timing: tap a word to fine-tune when it highlights",
            color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth().height(300.dp)) {
            itemsIndexed(caps, key = { _, c -> c.id }) { i, c ->
                val active = c.id == selId || (selId == null && i == current)
                CueRow(vm, c, i, active, i == current, isLast = i == caps.lastIndex, onWordTiming = {
                    vm.pause()
                    vm.select(Selection.CaptionSel(c.id))
                    timingFor = c.id
                })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CueRow(vm: EditorViewModel, c: Caption, index: Int, active: Boolean, playing: Boolean, isLast: Boolean, onWordTiming: () -> Unit) {
    var text by remember(c.id) { mutableStateOf(c.text) }
    LaunchedEffect(c.text) { if (c.text != text) text = c.text }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp).clip(RoundedCornerShape(10.dp))
            .background(if (active) Palette.Surface2 else Palette.Surface1)
            .border(1.dp, if (playing) Palette.Accent else Color.Transparent, RoundedCornerShape(10.dp))
            // The whole card (not just its small time line) selects the caption and moves the playhead to it.
            .clickable(onClickLabel = "Go to this caption", role = Role.Button) { vm.pause(); vm.seek(c.startUs, true); vm.select(Selection.CaptionSel(c.id)) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            "${formatTime(c.startUs)} – ${formatTime(c.endUs)}", color = if (playing) Palette.Accent else Palette.Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
            modifier = Modifier.semantics { contentDescription = "Caption ${index + 1}, ${spokenTime(c.startUs)} to ${spokenTime(c.endUs)}" + if (playing) ", playing" else "" },
        )
        BasicTextField(
            text,
            { t -> text = t; vm.edit("cap-${c.id}") { pr -> pr.copy(captions = Captions.setText(pr.captions, c.id, t)) } },
            textStyle = TextStyle(color = Palette.Text, fontSize = 15.sp),
            cursorBrush = SolidColor(Palette.Accent),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { contentDescription = "Caption ${index + 1} text" },
        )
        if (active) {
            // Wraps to two lines when the nudges and the buttons don't fit (narrow screens, large fonts).
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Nudge("Start", { vm.edit { pr -> pr.copy(captions = Captions.retime(pr.captions, c.id, c.startUs - 100_000, c.endUs)) } }, { vm.edit { pr -> pr.copy(captions = Captions.retime(pr.captions, c.id, c.startUs + 100_000, c.endUs)) } })
                Nudge("End", { vm.edit { pr -> pr.copy(captions = Captions.retime(pr.captions, c.id, c.startUs, c.endUs - 100_000)) } }, { vm.edit { pr -> pr.copy(captions = Captions.retime(pr.captions, c.id, c.startUs, c.endUs + 100_000)) } })
              }
              Row(verticalAlignment = Alignment.CenterVertically) {
                NudgeButton("Word timing", "Word timing for caption ${index + 1}", onWordTiming)
                IconButton(onClick = {
                    val t = vm.playhead.value
                    if (t <= c.startUs || t >= c.endUs) Errors.toast("Move the playhead inside this caption") else vm.edit { pr -> pr.copy(captions = Captions.split(pr.captions, c.id, t)) }
                }) { Icon(Icons.Default.ContentCut, "Split at playhead", tint = Palette.Text) }
                IconButton(onClick = { vm.edit { pr -> pr.copy(captions = Captions.mergeNext(pr.captions, c.id)) } }, enabled = !isLast) {
                    Icon(Icons.Default.MergeType, "Merge with next", tint = if (isLast) Palette.Border else Palette.Text)
                }
                IconButton(onClick = { vm.edit { pr -> pr.copy(captions = Captions.delete(pr.captions, c.id)) } }) { Icon(Icons.Default.Delete, "Delete caption", tint = Palette.Text) }
              }
            }
        }
    }
}

@Composable
private fun Nudge(label: String, minus: () -> Unit, plus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 4.dp)) {
        Text(label, color = Palette.Muted, fontSize = 11.sp, modifier = Modifier.clearAndSetSemantics {})
        NudgeButton("−0.1", "$label earlier by 0.1 seconds", minus)
        NudgeButton("+0.1", "$label later by 0.1 seconds", plus)
    }
}

/** A small chip with a 48 dp touch target. */
@Composable
internal fun NudgeButton(text: String, description: String, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    Box(
        Modifier.touchTarget(src, onClick = onClick).semantics { contentDescription = description }
            .clip(RoundedCornerShape(6.dp)).background(Palette.Bg1).indication(src, ripple()).padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Palette.Text, fontSize = 12.sp, modifier = Modifier.clearAndSetSemantics {}) }
}

@Composable
private fun CaptionStylePanel(vm: EditorViewModel, p: Project) {
    val s = p.captionStyle
    fun set(merge: String? = "capstyle", f: (com.videotbd.core.CaptionStyle) -> com.videotbd.core.CaptionStyle) = vm.edit(merge) { it.copy(captionStyle = f(it.captionStyle)) }
    Scroll {
        PillRow { for (pos in CaptionPosition.entries) Pill(pos.name.lowercase().replaceFirstChar { it.uppercase() }, s.position == pos, { set(null) { it.copy(position = pos) } }) }
        ValueSlider("Size", s.size * 100, 2f..12f, { v -> set { it.copy(size = v / 100) } }, { vm.seal() }, { "%.1f".format(it) })
        ValueSlider("Box", s.boxOpacity * 100, 0f..100f, { v -> set { it.copy(boxOpacity = v / 100) } }, { vm.seal() }, { "%.0f%%".format(it) })
        SectionLabel("Text colour")
        ColorSwatches(s.textColor, { c -> set(null) { it.copy(textColor = c) } })
        ToggleRow("Word highlight", s.wordHighlight, { on -> set(null) { it.copy(wordHighlight = on) } }, sub = "Karaoke-style, from word timings")
        if (s.wordHighlight) ColorSwatches(s.highlightColor, { c -> set(null) { it.copy(highlightColor = c) } })
        // How early a word lights up before it is spoken (only used with the word highlight).
        ValueSlider(
            "Highlight lead", s.highlightLeadMs.toFloat(), 0f..600f,
            { v -> set { it.copy(highlightLeadMs = ((v / 10f).roundToInt() * 10).coerceIn(0, 600)) } }, { vm.seal() },
            { "%.0f ms".format(it) }, enabled = s.wordHighlight, steps = 59,
        )
        ToggleRow("Outline", s.outline, { on -> set(null) { it.copy(outline = on) } })
        ToggleRow("Uppercase", s.uppercase, { on -> set(null) { it.copy(uppercase = on) } })
        SectionLabel("Font")
        PillRow { for ((fam, label) in systemFonts.take(7)) Pill(label, s.fontFamily == fam, { set(null) { it.copy(fontFamily = fam) } }) }
        SectionLabel("Animation")
        PillRow { for ((id, label) in listOf("" to "None") + com.videotbd.engine.CaptionAnimations.all) Pill(label, s.animation == id, { set(null) { it.copy(animation = id) } }) }
    }
}

// ---- transcript (text-based editing) ---------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TranscriptPanel(vm: EditorViewModel, p: Project, close: () -> Unit) {
    val words = remember(p.captions) { Transcript.words(p) }
    var selected by remember(p.captions) { mutableStateOf(setOf<Int>()) }
    val playhead by vm.playhead.collectAsState()
    val bounds = remember(p.captions) { HashMap<Int, Rect>() }
    var rootOffset by remember { mutableStateOf(Offset.Zero) }
    var anchor by remember { mutableIntStateOf(-1) }
    var lastTapped by remember(p.captions) { mutableIntStateOf(-1) }
    var confirm by remember { mutableStateOf<Pair<String, List<LongRange>>?>(null) }
    var silenceBlocks by remember { mutableStateOf<List<com.videotbd.core.Word>?>(null) }

    fun wordAt(root: Offset): Int? = bounds.entries.firstOrNull { it.value.inflate(4f).contains(root) }?.key

    PanelScaffold("Transcript", close) {
        if (words.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Edit the video by editing its words. First, make captions of the speech.", color = Palette.Text)
                Spacer(Modifier.height(12.dp))
                AccentButton("Auto captions", onClick = { vm.openPanel(Panel.Captions) })
            }
            return@PanelScaffold
        }
        Text("Tap words to select · long-press and drag for a range", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
        LazyColumn(
            Modifier.fillMaxWidth().height(260.dp)
                .onGloballyPositioned { rootOffset = it.positionInRoot() }
                .pointerInput(words) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { o -> anchor = wordAt(o + rootOffset) ?: -1; if (anchor >= 0) selected = setOf(anchor) },
                        onDrag = { ch, _ ->
                            val w = wordAt(ch.position + rootOffset)
                            if (anchor >= 0 && w != null) selected = (minOf(anchor, w)..maxOf(anchor, w)).toSet()
                        },
                        onDragEnd = { anchor = -1 },
                    )
                },
        ) {
            // One paragraph per caption.
            val groups = p.captions.map { c -> words.indices.filter { words[it].startUs >= c.startUs && words[it].startUs < c.endUs } }.filter { it.isNotEmpty() }
            itemsIndexed(groups) { _, idxs ->
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    for (i in idxs) {
                        val w = words[i]
                        val sel = i in selected
                        val now = playhead >= w.startUs && playhead < w.endUs
                        Text(
                            w.text.trim(),
                            color = when { sel -> Palette.OnAccent; now -> Palette.Accent; else -> Palette.Text },
                            fontSize = 16.sp,
                            fontWeight = if (now) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier
                                .padding(horizontal = 1.dp, vertical = 2.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (sel) Palette.Accent else Color.Transparent)
                                .onGloballyPositioned { bounds[i] = it.boundsInRoot() }
                                .selectable(sel) {
                                    selected = if (sel) selected - i else selected + i
                                    lastTapped = i
                                    vm.pause(); vm.seek(w.startUs, true)
                                }
                                // Long-press dragging a range has no TalkBack gesture: an action selects from the last word tapped.
                                .semantics {
                                    if (lastTapped >= 0 && lastTapped != i) customActions = listOf(CustomAccessibilityAction("Select from the last word to here") {
                                        selected = (minOf(lastTapped, i)..maxOf(lastTapped, i)).toSet()
                                        true
                                    })
                                }
                                .padding(horizontal = 3.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("Delete ${selected.size}", enabled = selected.isNotEmpty(), height = 44.dp, icon = Icons.Default.Delete, onClick = {
                val ranges = Transcript.wordRanges(words, selected)
                if (cutRanges(vm, ranges)) selected = emptySet()
            })
            GhostButton("Fillers", onClick = { findFillers(vm) { confirm = "fillers" to it } })
            GhostButton("Silences", onClick = { findSpeech(vm) { silenceBlocks = it } })
        }
    }

    confirm?.let { (what, ranges) ->
        val saved = ranges.sumOf { it.last - it.first }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Remove $what?") },
            text = {
                Column {
                    Text(if (ranges.isEmpty()) "None found." else "${ranges.size} found · saves ${formatSeconds(saved)}")
                }
            },
            confirmButton = {
                TextButton(enabled = ranges.isNotEmpty(), onClick = { confirm = null; if (cutRanges(vm, ranges)) Errors.toast("Removed ${ranges.size} $what") }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
            containerColor = Palette.Surface1,
        )
    }
    silenceBlocks?.let { blocks -> SilenceDialog(vm, p, blocks) { silenceBlocks = null } }
}

@Composable
fun SilenceDialog(vm: EditorViewModel, p: Project, words: List<com.videotbd.core.Word>, onDismiss: () -> Unit) {
    var gap by remember { mutableStateOf(0.7f) }
    // Only where there is speech-bearing sound (never a silent photo), or inside the multi-selection.
    val scope = cutScope(vm)
    val ranges = remember(gap, words, scope, p) {
        Transcript.restrict(Transcript.silenceRanges(words, p.durationUs, (gap * 1e6).toLong()), Transcript.speechSpans(p, scope))
    }
    val saved = ranges.sumOf { it.last - it.first }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove silences") },
        text = {
            Column {
                Text(
                    if (scope.isEmpty()) "Pauses longer than the minimum are cut from clips with speech, keeping a little air. Photos and music are left alone."
                    else "Pauses longer than the minimum are cut inside the ${scope.size} selected clips, keeping a little air. Every lane is cut the same, so they stay in sync.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                Text("Minimum pause: %.1f s".format(gap), color = Palette.Text, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
                androidx.compose.material3.Slider(
                    value = gap, onValueChange = { gap = it }, valueRange = 0.3f..3f,
                    modifier = Modifier.semantics { contentDescription = "Minimum pause"; stateDescription = "%.1f seconds".format(gap) },
                    colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Palette.Text, activeTrackColor = Palette.Accent, inactiveTrackColor = Palette.Surface2),
                )
                Text(if (ranges.isEmpty()) "No pauses that long." else "${ranges.size} pauses · saves ${formatSeconds(saved)}", color = Palette.Text)
            }
        },
        confirmButton = {
            TextButton(enabled = ranges.isNotEmpty(), onClick = { onDismiss(); if (cutRanges(vm, ranges)) Errors.toast("Removed ${ranges.size} silences") }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Palette.Surface1,
    )
}
