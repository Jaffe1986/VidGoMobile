package com.videotbd.app.editor.panels

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.videotbd.core.Clip
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun PanelHost(vm: EditorViewModel, p: Project, panel: Panel) {
    val close = { vm.openPanel(null) }
    val selection by vm.selection.collectAsState()
    val clip = (selection as? com.videotbd.app.editor.Selection.ClipSel)?.let { p.clipById(it.id) }

    @Composable
    fun needClip(title: String, content: @Composable (Clip) -> Unit) {
        if (clip == null) PanelScaffold(title, close) {
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Text("Select a clip first", color = Palette.Muted) }
        } else content(clip)
    }

    when (panel) {
        Panel.Speed -> needClip("Speed") { SpeedPanel(vm, p, it, close) }
        Panel.Volume -> needClip("Volume") { VolumePanel(vm, p, it, close) }
        Panel.Transform -> needClip("Transform") { TransformPanel(vm, p, it, close) }
        Panel.Crop -> needClip("Crop & flip") { CropPanel(vm, it, close) }
        is Panel.Transition -> TransitionPanel(vm, p, panel.clipId, close)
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
