package com.videotbd.app.editor.panels

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.videotbd.app.editor.EditorViewModel
import com.videotbd.app.editor.Panel
import com.videotbd.app.media.VoiceRecorder
import com.videotbd.app.ui.AccentButton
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
import com.videotbd.app.util.safe
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Cutout
import com.videotbd.core.Denoise
import com.videotbd.core.Ducking
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import com.videotbd.core.TrackKind
import com.videotbd.core.Transcript
import com.videotbd.engine.MediaProbe
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

// ---- voice-over ------------------------------------------------------------------------------------

@Composable
fun VoiceOverPanel(vm: EditorViewModel, p: Project, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = remember { VoiceRecorder(ctx) }
    var countdown by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var startUs by remember { mutableStateOf(0L) }
    var playAlong by remember { mutableStateOf(true) }
    val playhead by vm.playhead.collectAsState()
    val shown by animateFloatAsState(level, label = "level")

    fun stop() {
        if (!recording) return
        recording = false
        vm.pause()
        val r = recorder.stop() ?: return
        val (file, dur) = r
        if (dur < 200_000) { file.delete(); Errors.toast("Too short"); return }
        val n = (p.media.count { it.name.startsWith("Voice-over") } + 1)
        val m = MediaItem(uri = Uri.fromFile(file).toString(), name = "Voice-over $n", kind = MediaKind.AUDIO, durationUs = dur, hasAudio = true)
        vm.addRecording(m, startUs)
        vm.openPanel(null)
    }

    fun begin() {
        scope.launch {
            vm.pause()
            for (i in 3 downTo 1) { countdown = i; delay(800) }
            countdown = 0
            startUs = vm.playhead.value
            try {
                recorder.start { l -> level = l }
                recording = true
                if (playAlong) vm.togglePlay()
            } catch (e: Exception) {
                Errors.toast(e.message ?: "Couldn't start recording")
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) begin() else Errors.toast("Microphone permission is needed for voice-over")
    }

    DisposableEffect(Unit) { onDispose { if (recording) recorder.stop() } }

    PanelScaffold("Voice-over", close) {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when {
                    countdown > 0 -> "$countdown"
                    recording -> formatTime(playhead - startUs + 0)
                    else -> "Records from ${formatTime(playhead)}"
                },
                color = if (countdown > 0) Palette.Accent else Palette.Text, fontSize = if (countdown > 0) 40.sp else 16.sp, fontWeight = FontWeight.SemiBold,
                // The countdown and the start are announced; the running time is not (it changes every frame).
                modifier = Modifier.semantics {
                    when {
                        countdown > 0 -> { contentDescription = "Recording in $countdown"; liveRegion = LiveRegionMode.Polite }
                        recording -> { contentDescription = "Recording"; liveRegion = LiveRegionMode.Polite }
                    }
                },
            )
            Spacer(Modifier.height(12.dp))
            // Level meter.
            Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(Palette.Surface2)) {
                Box(Modifier.fillMaxWidth(if (recording) shown else 0f).fillMaxHeight().background(if (shown > 0.9f) Palette.DangerFill else Palette.Accent))
            }
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.size(76.dp).clip(CircleShape).background(if (recording) Palette.DangerFill else Palette.Surface1).border(3.dp, Palette.Text, CircleShape)
                    .clickable(enabled = countdown == 0, role = Role.Button) {
                        if (recording) stop()
                        else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (recording) Icons.Default.Stop else Icons.Default.Mic, if (recording) "Stop recording" else "Start recording", tint = if (recording) Color.White else Palette.Danger, modifier = Modifier.size(36.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(if (recording) "Tap to stop" else "Tap to record", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.clearAndSetSemantics {})
        }
        ToggleRow("Play the video while recording", playAlong, { playAlong = it }, sub = "Use headphones to keep the sound out of the mic", enabled = !recording)
    }
}

// ---- AI tools menu ---------------------------------------------------------------------------------

private data class AiItem(val icon: ImageVector, val title: String, val sub: String, val enabled: Boolean = true, val onClick: () -> Unit)

@Composable
fun AiToolsPanel(vm: EditorViewModel, p: Project, close: () -> Unit) {
    var silence by remember { mutableStateOf(false) }
    var fillers by remember { mutableStateOf<List<LongRange>?>(null) }
    var speechBlocks by remember { mutableStateOf<List<com.videotbd.core.Word>?>(null) }
    var normalize by remember { mutableStateOf(false) }
    val sel = vm.selectedClip
    val visualSel = sel?.takeIf { it.kind == ClipKind.VIDEO || it.kind == ClipKind.IMAGE }
    val words = remember(p.captions) { Transcript.words(p) }
    val music = p.tracks.filter { it.kind == TrackKind.AUDIO }.flatMap { it.clips }

    val items = listOf(
        AiItem(Icons.Default.ClosedCaption, "Auto captions", "Speech to captions, on the phone") { vm.openPanel(Panel.Captions) },
        AiItem(Icons.Default.SpaceBar, "Remove silences", "Finds pauses in the speech") { findSpeech(vm) { speechBlocks = it } },
        AiItem(Icons.Default.ContentCut, "Remove fillers", "Um, uh, like… (listens again, word for word)") { findFillers(vm) { fillers = it } },
        AiItem(Icons.Default.CleaningServices, "Clean all audio", "Noise reduction on every clip with sound") {
            vm.edit { pr ->
                pr.copy(tracks = pr.tracks.map { t -> t.copy(clips = t.clips.map { c -> if (c.hasSound) c.copy(audio = c.audio.copy(denoise = (c.audio.denoise ?: Denoise()).copy(enabled = true))) else c }) })
            }
            Errors.toast("Clean audio is on for every clip")
        },
        AiItem(Icons.Default.VolumeDown, "Auto-duck music", "Lowers music under speech", enabled = music.isNotEmpty()) { autoDuck(vm) },
        AiItem(Icons.Default.Hearing, "Normalize loudness", "Even levels for streaming or broadcast") { normalize = true },
        AiItem(Icons.Default.GraphicEq, "Beat sync", "Find beats, cut to the music", enabled = music.isNotEmpty()) {
            val m = music.first()
            vm.selectClip(m.id)
            vm.openPanel(Panel.Beats)
            if (m.beatsUs.isEmpty()) detectBeats(vm, m.id)
        },
        AiItem(Icons.Default.PersonRemove, "Background removal", "Cut out people", enabled = visualSel != null) { vm.openPanel(Panel.Cutout) },
        AiItem(Icons.Default.CenterFocusStrong, "Auto-reframe", "Keep the subject in frame", enabled = visualSel != null) { Jobs.autoReframe(vm, visualSel!!.id) },
        AiItem(Icons.Default.Vibration, "Stabilize", "Smooth shaky video", enabled = sel?.kind == ClipKind.VIDEO) { vm.openPanel(Panel.Stabilize) },
        AiItem(Icons.Default.RecordVoiceOver, "Text to speech", "A voice from text") { vm.openPanel(Panel.Tts("")) },
    )
    PanelScaffold("AI tools", close) {
        Scroll {
            for (it in items) AiRow(it)
            if (visualSel == null) Text("Select a clip for background removal, reframe and stabilize.", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(16.dp))
        }
    }
    if (silence) SilenceDialog(vm, p, words) { silence = false }
    speechBlocks?.let { blocks -> SilenceDialog(vm, p, blocks) { speechBlocks = null } }
    fillers?.let { ranges ->
        FillersDialog(vm, ranges) { fillers = null }
    }
    if (normalize) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { normalize = false },
            title = { Text("Normalize loudness") },
            text = {
                Column {
                    Text("Sets the whole mix to a loudness target.", color = Palette.Muted, fontSize = 13.sp)
                    for ((label, lufs) in loudnessTargets()) {
                        Text(label, color = Palette.Text, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { normalize = false; normalizeMix(vm, lufs) }.padding(vertical = 12.dp))
                    }
                }
            },
            confirmButton = {},
            dismissButton = { androidx.compose.material3.TextButton(onClick = { normalize = false }) { Text("Cancel") } },
            containerColor = Palette.Surface1,
        )
    }
}

@Composable
private fun AiRow(it: AiItem) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(enabled = it.enabled, role = Role.Button, onClick = it.onClick).padding(horizontal = 16.dp, vertical = 4.dp).alpha(if (it.enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Surface1), contentAlignment = Alignment.Center) {
            Icon(it.icon, null, tint = Palette.Accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(it.title, color = Palette.Text, fontSize = 15.sp)
            Text(it.sub, color = Palette.Muted, fontSize = 12.sp)
        }
    }
}

private fun normalizeMix(vm: EditorViewModel, lufs: Double) {
    val p0 = vm.current ?: return
    Jobs.run(vm, "Normalize loudness", "normalize", { ctx, pr -> com.videotbd.ai.Loudness.normalizeMix(ctx, p0, lufs) { pr.report(it) } }) { r ->
        val out = r as? Project ?: return@run
        val gains = out.tracks.flatMap { it.clips }.associate { it.id to it.audio.normalizeDb }
        vm.edit { p -> p.copy(tracks = p.tracks.map { t -> t.copy(clips = t.clips.map { c -> gains[c.id]?.let { g -> c.copy(audio = c.audio.copy(normalizeDb = g)) } ?: c }) }) }
        Errors.toast("Mix normalized to %.0f LUFS".format(lufs))
    }
}

/** Ducks music under speech: from the captions when there are some, otherwise from voice activity. */
private fun autoDuck(vm: EditorViewModel) {
    val p0 = vm.current ?: return
    if (p0.captions.isNotEmpty()) {
        vm.edit { Ducking.duckMusic(it, Ducking.speechFromCaptions(it)) }
        Errors.toast("Music ducked under speech")
        return
    }
    Jobs.run(vm, "Finding speech", "speech", { ctx, pr -> com.videotbd.ai.SpeechDetect.speechRanges(ctx, p0) { pr.report(it) } }) { r ->
        @Suppress("UNCHECKED_CAST")
        val speech = r as? List<LongRange> ?: return@run
        if (speech.isEmpty()) { Errors.toast("No speech found"); return@run }
        vm.edit { Ducking.duckMusic(it, speech) }
        Errors.toast("Music ducked under speech")
    }
}

/**
 * The clips a pause or filler cut is limited to: the multi-selection when one is active (the user picked what the
 * option should affect), else empty, meaning every clip that carries speech (see Transcript.speechSpans).
 */
internal fun cutScope(vm: EditorViewModel): Set<String> = if (vm.multiMode.value) vm.multi.value else emptySet()

/**
 * Ripple-cuts [ranges] out of every lane (one undo step). Returns false, with a message, when the Video lane is
 * locked: core refuses that cut, since cutting only the other lanes would pull them out of step with the video.
 */
internal fun cutRanges(vm: EditorViewModel, ranges: List<LongRange>): Boolean {
    if (vm.current?.main?.locked == true) { Errors.toast("The Video lane is locked. Unlock it to cut."); return false }
    vm.cutRanges(ranges)
    return true
}

/** Language for the filler pass: the phone's, if VidGO knows its fillers, else English. */
private fun fillerLanguage(): String = java.util.Locale.getDefault().language.takeIf { it in Transcript.fillers } ?: "en"

/**
 * Finds filler words with a verbatim speech pass (whisper leaves fillers out of normal captions), downloading
 * the speech model first if needed, and hands the ranges to [onFound].
 */
internal fun findFillers(vm: EditorViewModel, onFound: (List<LongRange>) -> Unit) {
    val p0 = vm.current ?: return
    val lang = fillerLanguage()
    Jobs.run(vm, "Finding filler words", "fillers", { ctx, pr ->
        val model = com.videotbd.ai.SpeechModels.forLanguage(com.videotbd.ai.SpeechModels.defaultSize(ctx), lang)
        if (!com.videotbd.ai.SpeechModels.isDownloaded(ctx, model)) com.videotbd.ai.SpeechModels.download(ctx, model) { pr.report(it * 0.3f) }
        com.videotbd.ai.Transcriber(ctx).findFillers(p0, lang, model) { pr.report(0.3f + it * 0.7f) }
    }) { r ->
        @Suppress("UNCHECKED_CAST")
        val ranges = r as? List<LongRange> ?: return@run
        val p = vm.current ?: p0
        onFound(Transcript.restrict(ranges, Transcript.speechSpans(p, cutScope(vm))))
    }
}

/** Finds speech (voice activity plus the transcribed words) for silence removal, as blocks for SilenceDialog. */
internal fun findSpeech(vm: EditorViewModel, onFound: (List<com.videotbd.core.Word>) -> Unit) {
    val p0 = vm.current ?: return
    val words = Transcript.words(p0)
    Jobs.run(vm, "Finding pauses", "speech", { ctx, pr -> com.videotbd.ai.SpeechDetect.speechRanges(ctx, p0) { pr.report(it) } }) { r ->
        @Suppress("UNCHECKED_CAST")
        val speech = r as? List<LongRange> ?: return@run
        if (speech.isEmpty() && words.isEmpty()) { Errors.toast("No speech found"); return@run }
        onFound(Transcript.speechBlocks(speech, words))
    }
}

/** Silence removal without captions: the gaps between detected speech. */
@Suppress("unused")
private fun silencesFromSpeech(vm: EditorViewModel) {
    val p0 = vm.current ?: return
    Jobs.run(vm, "Finding speech", "speech", { ctx, pr -> com.videotbd.ai.SpeechDetect.speechRanges(ctx, p0) { pr.report(it) } }) { r ->
        @Suppress("UNCHECKED_CAST")
        val speech = r as? List<LongRange> ?: return@run
        if (speech.isEmpty()) { Errors.toast("No speech found"); return@run }
        // Treat each speech range as a "word" so Transcript.silenceRanges applies the same gaps and padding.
        val words = speech.map { com.videotbd.core.Word("", it.first, it.last) }
        val ranges = Transcript.silenceRanges(words, p0.durationUs)
        if (ranges.isEmpty()) { Errors.toast("No long pauses"); return@run }
        if (cutRanges(vm, ranges)) Errors.toast("Removed ${ranges.size} pauses · ${formatSeconds(ranges.sumOf { it.last - it.first })}")
    }
}

// ---- background removal and stabilize (vision) ------------------------------------------------------

@Composable
fun CutoutPanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    val ctx = LocalContext.current
    val cut = c.cutout
    val ready = cut != null && cut.maskCacheKey.isNotEmpty()
    // The better segmentation model downloads on first use; until then the bundled one is used.
    val modelFlow = remember { com.videotbd.app.util.quiet(null) { com.videotbd.vision.Cutout.betterModelState(ctx) } }
    val model = modelFlow?.collectAsState()?.value
    // A file check: masks made with the bundled model, redone by "Redo" once the better one is there.
    val lowQuality = ready && com.videotbd.app.util.quiet(false) { com.videotbd.vision.Cutout.isLowQuality(ctx, cut!!.maskCacheKey) }
    PanelScaffold("Background removal", close) {
        ToggleRow("Remove background", cut?.enabled == true && ready, { on ->
            if (!on) vm.editClip { it.copy(cutout = it.cutout?.copy(enabled = false)) }
            else if (ready) vm.editClip { it.copy(cutout = it.cutout!!.copy(enabled = true)) }
            else analyzeCutout(vm, p, c)
        }, sub = if (ready) "Layers below, or the canvas background, show through" else "Finds people in the clip (takes a while for long videos)")
        if (model is com.videotbd.vision.VisionModels.State.Downloading) {
            Text("Better quality model: downloading… ${(model.progress * 100).toInt()} %", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        } else if (lowQuality && model is com.videotbd.vision.VisionModels.State.Ready) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { GhostButton("Redo with the better model", { analyzeCutout(vm, p, c) }) }
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun analyzeCutout(vm: EditorViewModel, p: Project, c: Clip) {
    val m = p.mediaById(c.mediaId) ?: return
    Jobs.run(vm, "Removing background", "cutout", { ctx, pr -> com.videotbd.vision.Cutout.analyze(ctx, m) { pr.report(it) } }) { r ->
        val key = r as? String ?: return@run
        vm.edit { pr -> TimelineEdit.updateClip(pr, c.id) { it.copy(cutout = Cutout(enabled = true, maskCacheKey = key)) } }
    }
}

@Composable
fun StabilizePanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    val ready = c.stabilizeKey.isNotEmpty()
    PanelScaffold("Stabilize", close) {
        ToggleRow("Stabilize", ready && c.stabilizeStrength > 0f, { on ->
            if (!on) vm.editClip { it.copy(stabilizeStrength = 0f) }
            else if (ready) vm.editClip { it.copy(stabilizeStrength = 0.6f) }
            else {
                val m = p.mediaById(c.mediaId) ?: return@ToggleRow
                Jobs.run(vm, "Stabilizing", "stabilize", { ctx, pr -> com.videotbd.vision.Stabilizer.analyze(ctx, m) { pr.report(it) } }) { r ->
                    val key = r as? String ?: return@run
                    vm.edit { pr -> TimelineEdit.updateClip(pr, c.id) { it.copy(stabilizeKey = key, stabilizeStrength = 0.6f) } }
                }
            }
        }, sub = if (ready) "Higher strength is smoother but zooms in more" else "Analyses the camera motion first")
        ValueSlider("Strength", c.stabilizeStrength * 100, 0f..100f, { v -> vm.editClip("stab-${c.id}") { it.copy(stabilizeStrength = v / 100) } }, { vm.seal() }, { "%.0f%%".format(it) }, enabled = ready)
        Spacer(Modifier.height(12.dp))
    }
}

// ---- text to speech --------------------------------------------------------------------------------

@Composable
fun TtsPanel(vm: EditorViewModel, initial: String, close: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember(initial) { mutableStateOf(initial) }
    var voices by remember { mutableStateOf<List<com.videotbd.vision.Tts.Voice>?>(null) }
    var voiceId by remember { mutableStateOf<String?>(null) }
    var speed by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(Unit) {
        voices = safe("Text to speech", emptyList()) { com.videotbd.vision.Tts.voices(ctx) }
        voiceId = voices?.firstOrNull { it.installed }?.id ?: voices?.firstOrNull()?.id
    }
    val canAdd = text.isNotBlank() && voiceId != null
    val add = { voices?.firstOrNull { it.id == voiceId }?.let { speak(vm, text.trim(), it, speed) }; Unit }
    PanelScaffold("Text to speech", close, actions = {
        // Always in view, even with the keyboard up.
        Text(
            "Add", color = if (canAdd) Palette.Accent else Palette.Border, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = canAdd, role = Role.Button, onClickLabel = "Add speech to the timeline") { add() }.minimumInteractiveComponentSize().padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }) {
        Scroll {
            OutlinedTextField(
                text, { text = it }, placeholder = { Text("Type what to say", color = Palette.Muted) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), minLines = 2, maxLines = 5,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Palette.Accent, unfocusedBorderColor = Palette.Border, cursorColor = Palette.Accent),
            )
            SectionLabel("Voice")
            val vs = voices
            when {
                vs == null -> Text("Loading voices…", color = Palette.Muted, modifier = Modifier.padding(horizontal = 16.dp))
                vs.isEmpty() -> Text("No voices available yet.", color = Palette.Muted, modifier = Modifier.padding(horizontal = 16.dp))
                else -> {
                    // Neural voices first (the best quality), then installed system voices, then the rest; filtered to the device language.
                    val myLang = remember { java.util.Locale.getDefault().language }
                    var onlyMine by remember { mutableStateOf(true) }
                    val sorted = remember(vs, onlyMine) {
                        vs.filter { !onlyMine || it.language.startsWith(myLang, ignoreCase = true) }
                            .sortedWith(compareByDescending<com.videotbd.vision.Tts.Voice> { it.neural }.thenByDescending { it.installed }.thenBy { it.name })
                    }
                    PillRow {
                        Pill("My language (${myLang.uppercase()})", onlyMine, { onlyMine = true })
                        Pill("All languages", !onlyMine, { onlyMine = false })
                    }
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(200.dp).padding(horizontal = 12.dp)) {
                        items(sorted.size) { i ->
                            val v = sorted[i]
                            val sel = v.id == voiceId
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp))
                                    .background(if (sel) Palette.Accent.copy(alpha = 0.18f) else Palette.Surface1)
                                    .selectable(sel, role = Role.RadioButton) { voiceId = v.id }.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(v.name, color = if (sel) Palette.Accent else Palette.Text, fontSize = 14.sp)
                                    Text(v.language + if (v.neural) " · neural" else " · system", color = Palette.Muted, fontSize = 12.sp)
                                }
                                Text(
                                    when { v.installed -> "Ready"; v.neural -> formatBytes(v.sizeBytes); else -> "Not installed" },
                                    color = Palette.Muted, fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
            ValueSlider("Speed", speed, 0.5f..2f, { speed = it }, display = { "%.2fx".format(it) })
            Row(Modifier.padding(16.dp)) {
                AccentButton("Add to timeline", enabled = canAdd, onClick = add)
            }
        }
    }
}

private fun speak(vm: EditorViewModel, text: String, voice: com.videotbd.vision.Tts.Voice, speed: Float) {
    val at = vm.playhead.value
    fun synth() {
        Jobs.run(vm, "Text to speech", "tts", { ctx, pr ->
            pr.report(0.1f)
            val f: File = com.videotbd.vision.Tts.synthesize(ctx, text, voice, speed)
            pr.report(0.9f)
            MediaProbe.probe(ctx, Uri.fromFile(f))?.copy(kind = MediaKind.AUDIO, name = "Speech: " + text.take(24))
        }) { r ->
            val m = r as? MediaItem
            if (m == null) Errors.toast("Couldn't read the speech audio") else {
                vm.addRecording(m, at)
                vm.openPanel(null) // show the new clip
            }
        }
    }
    if (voice.installed) synth()
    else Jobs.run(vm, "Downloading voice", "voice", { ctx, pr -> com.videotbd.vision.Tts.download(ctx, voice) { pr.report(it) } }) { synth() }
}

/** Confirms a filler cut found by [findFillers]. */
@Composable
internal fun FillersDialog(vm: EditorViewModel, ranges: List<LongRange>, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove fillers?") },
        text = { Text(if (ranges.isEmpty()) "No filler words found." else "${ranges.size} found · saves ${formatSeconds(ranges.sumOf { it.last - it.first })}") },
        confirmButton = { androidx.compose.material3.TextButton(enabled = ranges.isNotEmpty(), onClick = { onDismiss(); if (cutRanges(vm, ranges)) Errors.toast("Removed ${ranges.size} fillers") }) { Text("Remove") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Palette.Surface1,
    )
}

/**
 * "Silences" and "Fillers" in the multi-select batch bar: what was found, waiting for the user to confirm.
 * The search and the cut keep to the selected clips (see [cutScope]); the cut itself ripples every lane.
 */
class SpeechCuts {
    var blocks by mutableStateOf<List<com.videotbd.core.Word>?>(null)
    var fillers by mutableStateOf<List<LongRange>?>(null)
    fun findSilences(vm: EditorViewModel) = findSpeech(vm) { blocks = it }
    fun findFillerWords(vm: EditorViewModel) = findFillers(vm) { fillers = it }
}

@Composable
fun rememberSpeechCuts(): SpeechCuts = remember { SpeechCuts() }

@Composable
fun SpeechCutDialogs(vm: EditorViewModel, p: Project, cuts: SpeechCuts) {
    cuts.blocks?.let { SilenceDialog(vm, p, it) { cuts.blocks = null } }
    cuts.fillers?.let { FillersDialog(vm, it) { cuts.fillers = null } }
}
