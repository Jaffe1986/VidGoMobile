package com.videotbd.app.editor.panels

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.videotbd.app.ui.LocalPanelSubtitle
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.videotbd.app.editor.EditorViewModel
import com.videotbd.app.editor.Panel
import com.videotbd.app.ui.PanelScaffold
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.Errors
import com.videotbd.app.util.safe
import com.videotbd.app.work.JobService
import com.videotbd.app.work.JobState
import com.videotbd.app.work.Progress
import com.videotbd.core.AnimFloat
import com.videotbd.core.Clip
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** True inside a panel that edits several clips at once: single-clip extras (curves, scans, detach) hide. */
val LocalBatchEdit = staticCompositionLocalOf { false }

/** Inside a panel that edits several clips at once ([LocalBatchEdit]): those clips; null while it edits one. */
val LocalBatchTargets = compositionLocalOf<BatchTargets?> { null }

/**
 * The clips a batch panel changes: the selected clips it suits ([EditorViewModel.batchClips], never on a locked
 * lane), in picking order (the first one's values show), and the ids of those the playhead is over.
 */
@Immutable
data class BatchTargets(val clips: List<Clip>, val underPlayhead: Set<String>) {
    /** Where a change of one animatable value lands (see [panelAnim]); [value] reads it, null where a clip lacks it. */
    fun reach(value: (Clip) -> AnimFloat?): AnimReach {
        var shown: Clip? = null
        var kept = 0
        var keyed = 0
        for (c in clips) {
            val v = value(c)
            if (v != null && v.animated) {
                keyed++
                if (c.id !in underPlayhead) { kept++; continue }
            }
            if (shown == null) shown = c
        }
        return AnimReach(shown, kept, keyed)
    }
}

/**
 * How a batch change of one animatable value lands. [shown]: the first clip it changes, whose value the control
 * shows (null: it changes none). [kept]: clips that keep their keys, the playhead not being over them. [keyed]:
 * clips with the value keyframed.
 */
class AnimReach(val shown: Clip?, val kept: Int, val keyed: Int) {
    /** The line under the control of [what] ("Volume"); null when no clip has it keyframed. */
    fun note(what: String): String? = when {
        kept > 0 -> "$what is keyframed on ${clipCount(kept)} the playhead isn't over: ${if (kept == 1) "it keeps its" else "they keep their"} keys. " +
            "Move the playhead over a clip to set a key there."
        keyed > 0 -> "$what is keyframed on ${clipCount(keyed)}: changes set a key at the playhead."
        else -> null
    }
}

private fun clipCount(n: Int) = if (n == 1) "1 clip" else "$n clips"

private fun Clip.spans(timeUs: Long) = timeUs in startUs..endUs

/**
 * Sets an animatable value (volume, opacity, Adjust and effect settings) on one clip of a panel edit, or returns
 * null to leave that clip as it is.
 *
 * Editing one clip ([batch] false) is [EditorViewModel.setAnim]: a key at the playhead when the value is keyframed,
 * the constant otherwise. In a batch edit, a clip the playhead is over works the same way, and a clip whose value
 * isn't keyframed takes the constant wherever the playhead is. A keyframed clip the playhead isn't over keeps its
 * keys. Keying it would put the key at its clamped edge, so it would only ramp from the new value back into its own
 * keys (ducking, a fade) and barely change; shifting its whole curve instead would reshape keys the user set without
 * showing it. Leaving it alone is the least surprising: each clip either changes as it would on its own or not at
 * all, and the panels say which ([AnimReach.note]) and show the first clip a change reaches ([BatchTargets.reach]).
 */
fun EditorViewModel.panelAnim(batch: Boolean, v: AnimFloat, c: Clip, value: Float): AnimFloat? =
    if (batch && v.animated && !c.spans(playhead.value)) null else setAnim(v, c, value)

/** True, after saying so, when the lane of [clipId] is locked: the action would do nothing. */
fun lockedLane(p: Project, clipId: String): Boolean =
    (p.trackOf(clipId)?.locked == true).also { if (it) Errors.toast("This lane is locked") }

/**
 * The panels that edit every suitable clip of a multi-selection at once: the ones [EditorViewModel.suits] takes and
 * the multi-select bar offers. Any other panel edits the single selection, even while a multi-selection is edited.
 */
private val batchPanels: Set<Panel> =
    setOf(Panel.Volume, Panel.Speed, Panel.CleanAudio, Panel.VoiceFx, Panel.Filters, Panel.Adjust, Panel.Effects, Panel.Blend)

@Composable
fun PanelHost(vm: EditorViewModel, p: Project, panel: Panel) {
    val close = { vm.openPanel(null) }
    val selection by vm.selection.collectAsState()
    val multiMode by vm.multiMode.collectAsState()
    val batchEdit by vm.batchEdit.collectAsState()
    val multi by vm.multi.collectAsState()
    // Only a panel that can edit several clips takes the batch path. Another one (Text opened by a tap on a text
    // layer in the preview, say) edits the single selection: no selected clip would suit it.
    val batch = multiMode && batchEdit && multi.isNotEmpty() && panel in batchPanels
    // Batch editing: the panel shows the first suitable selected clip's values and edits all suitable ones (clips on
    // locked lanes never suit: they wouldn't change).
    val batchClips = if (batch) vm.batchClips(panel, p) else emptyList()
    val clip = if (batch) batchClips.firstOrNull() else (selection as? com.videotbd.app.editor.Selection.ClipSel)?.let { p.clipById(it.id) }
    // Which batch clips the playhead is over: recomposes when that changes, not on every frame of playback.
    val playhead = vm.playhead.collectAsState()
    val under by remember(batchClips) { derivedStateOf { batchClips.filter { it.spans(playhead.value) }.mapTo(HashSet()) { it.id } } }

    @Composable
    fun needClip(title: String, content: @Composable (Clip) -> Unit) {
        if (clip == null) PanelScaffold(title, close) {
            val msg = when {
                !batch -> "Select a clip first"
                multi.any { p.trackOf(it)?.locked == true } -> "None of the selected clips on unlocked lanes use $title"
                else -> "None of the selected clips use $title"
            }
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Text(msg, color = Palette.Muted) }
        } else if (batch) {
            val n = batchClips.size
            CompositionLocalProvider(
                LocalPanelSubtitle provides (if (n == 1) "Editing 1 of ${multi.size} selected clips" else "Editing $n clips"),
                LocalBatchEdit provides (n > 1),
                LocalBatchTargets provides (if (n > 1) BatchTargets(batchClips, under) else null),
            ) { content(clip) }
        } else if (p.trackOf(clip.id)?.locked == true) {
            // Edits to a locked lane do nothing: say why under the title.
            CompositionLocalProvider(LocalPanelSubtitle provides "This lane is locked: unlock it to edit") { content(clip) }
        } else content(clip)
    }

    when (panel) {
        Panel.Speed -> needClip("Speed") { SpeedPanel(vm, p, it, close) }
        Panel.Volume -> needClip("Volume") { VolumePanel(vm, p, it, close) }
        Panel.Transform -> needClip("Transform") { TransformPanel(vm, p, it, close) }
        Panel.Crop -> needClip("Crop & flip") { CropPanel(vm, it, close) }
        is Panel.Transition -> CompositionLocalProvider(LocalPanelSubtitle provides (if (p.main.locked) "The Video lane is locked: unlock it to edit" else null)) {
            TransitionPanel(vm, p, panel.clipId, close)
        }
        is Panel.Text -> needClip("Text") { TextPanel(vm, p, it, panel.tab, close) }
        Panel.CleanAudio -> needClip("Clean audio") { CleanAudioPanel(vm, p, it, close) }
        Panel.Captions -> CaptionsPanel(vm, p, close)
        Panel.Transcript -> TranscriptPanel(vm, p, close)
        Panel.Filters -> needClip("Filters") { FiltersPanel(vm, p, it, close) }
        Panel.Adjust -> needClip("Adjust") { AdjustPanel(vm, it, close) }
        Panel.Effects -> needClip("Effects") { EffectsPanel(vm, it, close) }
        Panel.Canvas -> CanvasPanel(vm, p, close)
        Panel.Blend -> needClip("Blend") { BlendPanel(vm, it, close) }
        Panel.Mask -> needClip("Mask") { MaskPanel(vm, it, close) }
        Panel.Chroma -> needClip("Chroma key") { ChromaPanel(vm, it, close) }
        Panel.VoiceFx -> needClip("Voice effects") { VoiceFxPanel(vm, it, close) }
        Panel.Beats -> needClip("Beats") { BeatsPanel(vm, p, it, close) }
        Panel.AiTools -> AiToolsPanel(vm, p, close)
        Panel.VoiceOver -> VoiceOverPanel(vm, p, close)
        Panel.Animation -> needClip("Animation") { TextPanel(vm, p, it, 4, close) }
        Panel.Cutout -> needClip("Background removal") { CutoutPanel(vm, p, it, close) }
        Panel.Stabilize -> needClip("Stabilize") { StabilizePanel(vm, p, it, close) }
        is Panel.Tts -> TtsPanel(vm, panel.text, close)
    }
}

/** Long engine/AI work through the foreground [JobService], with the result applied back on the editor. */
object Jobs {
    fun run(vm: EditorViewModel, title: String, kind: String, block: suspend (Context, Progress) -> Any?, onDone: (Any?) -> Unit) {
        val ctx = vm.getApplication<android.app.Application>()
        val id = JobService.start(ctx, title, kind) { pr -> block(ctx, pr) }
        if (id == null) {
            Errors.toast("Another job is running")
            return
        }
        vm.viewModelScope.launch {
            val s = JobService.state.first { it == null || (it.id == id && it !is JobState.Running) }
            when (s) {
                is JobState.Done -> safe(title, Unit) { onDone(s.result) }
                is JobState.Failed -> Errors.toast(s.error)
                is JobState.Cancelled -> Errors.toast("$title cancelled")
                else -> Unit
            }
            if (s != null) JobService.consume(id)
        }
    }

    /** Auto-reframe: keyframes the clip's position and scale to follow the subject (one undo step). */
    fun autoReframe(vm: EditorViewModel, clipId: String) {
        val p0 = vm.current ?: return
        val c = p0.clipById(clipId) ?: return
        val m = p0.mediaById(c.mediaId)
        if (m != null && m.width > 0) {
            val sideways = m.rotation % 180 != 0
            val ma = (if (sideways) m.height else m.width).toFloat() / (if (sideways) m.width else m.height)
            if (kotlin.math.abs(ma - p0.canvas.aspect) < 0.03f) {
                Errors.toast("This clip already matches the canvas shape")
                return
            }
        }
        run(vm, "Auto-reframe", "reframe", { ctx, pr -> com.videotbd.vision.AutoReframe.reframe(ctx, p0, clipId) { pr.report(it) } }) { r ->
            val out = r as? Project ?: return@run
            val t = out.clipById(clipId)?.transform ?: return@run
            vm.edit { p -> TimelineEdit.updateClip(p, clipId) { it.copy(transform = t) } }
            Errors.toast("Reframed")
        }
    }
}
