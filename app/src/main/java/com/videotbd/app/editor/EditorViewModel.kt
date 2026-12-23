package com.videotbd.app.editor

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.videotbd.app.VideoTbdApp
import com.videotbd.app.media.PreviewPlayer
import com.videotbd.app.util.Errors
import com.videotbd.app.util.safe
import com.videotbd.core.AnimFloat
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.History
import com.videotbd.core.Keyframes
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.TextStyle
import com.videotbd.core.TimelineEdit
import com.videotbd.core.TrackKind
import com.videotbd.core.Transform
import com.videotbd.engine.MediaProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is selected: kept outside the undo history. */
sealed interface Selection {
    data object None : Selection
    data class ClipSel(val id: String) : Selection
    data class CaptionSel(val id: String) : Selection
}

/** The bottom panel (sheet) shown over the timeline; the preview stays live above it. */
sealed interface Panel {
    data object Speed : Panel
    data object Volume : Panel
    data object Transform : Panel
    data object Crop : Panel
    data class Transition(val clipId: String) : Panel
    data class Text(val tab: Int = 0) : Panel
    data object CleanAudio : Panel
    data object Captions : Panel
    data object Transcript : Panel
    data object Filters : Panel
    data object Adjust : Panel
    data object Effects : Panel
    data object Canvas : Panel
    data object Blend : Panel
    data object Mask : Panel
    data object Chroma : Panel
    data object VoiceFx : Panel
    data object Beats : Panel
    data object AiTools : Panel
    data object VoiceOver : Panel
    data object Animation : Panel
    data object Cutout : Panel
    data object Stabilize : Panel
    data class Tts(val text: String = "") : Panel

    /** Panels that take most of the screen (the preview shrinks). */
    val tall: Boolean get() = this is Captions || this is Transcript || this is Text || this is Tts
}

/** Root toolbar sub-menus. */
enum class Menu { ROOT, AUDIO, TEXT, OVERLAY }

class EditorViewModel(app: Application, val projectId: String) : AndroidViewModel(app) {
    private val vtApp = app as VideoTbdApp
    private val store = vtApp.store
    val thumbs = vtApp.thumbs
    val waves = vtApp.waves
    val player = PreviewPlayer(app, viewModelScope)

    private var history: History<Project>? = null
    private val _project = MutableStateFlow<Project?>(null)
    val project: StateFlow<Project?> = _project
    val canUndo = MutableStateFlow(false)
    val canRedo = MutableStateFlow(false)

    val selection = MutableStateFlow<Selection>(Selection.None)
    val panel = MutableStateFlow<Panel?>(null)
    val menu = MutableStateFlow(Menu.ROOT)
    val fullscreen = MutableStateFlow(false)
    val exportOpen = MutableStateFlow(false)
    /** Text clip whose keyboard editor is open (tap text on the preview). */
    val loadFailed = MutableStateFlow(false)

    /** The playhead (timeline µs); follows the player while it plays. */
    val playhead = MutableStateFlow(0L)
    val playing: StateFlow<Boolean> = player.playing

    /** Eyedropper for the chroma key: the captured frame, waiting for a tap on the preview. */
    val eyedropper = MutableStateFlow<android.graphics.Bitmap?>(null)

    init {
        viewModelScope.launch {
            val p = store.load(projectId)
            if (p == null) {
                loadFailed.value = true
                return@launch
            }
            history = History(p)
            _project.value = p
            player.setProject(p)
            player.seekTo(0, true)
        }
        viewModelScope.launch {
            player.positionUs.collect { if (player.playing.value) playhead.value = it }
        }
        autosave()
    }

    @OptIn(FlowPreview::class)
    private fun autosave() {
        viewModelScope.launch {
            _project.filterNotNull().drop(1).debounce(2000).collectLatest { store.save(it) }
        }
    }

    /** Saves now (going to the background, leaving the editor). Survives the view model. */
    fun saveNow() {
        val p = _project.value ?: return
        vtApp.appScope.launch { store.save(p) }
    }

    // ---- editing ---------------------------------------------------------------------------------

    val current: Project? get() = _project.value

    /**
     * Every edit goes through here. Edits in a row with the same [mergeKey] are one undo step (slider drags,
     * typing). The player gets the new project.
     */
    fun edit(mergeKey: String? = null, f: (Project) -> Project) {
        val h = history ?: return
        val before = h.present
        val next = try {
            f(before)
        } catch (t: Throwable) {
            Errors.report("Edit", t)
            return
        }
        if (next == before) return
        h.push(next, mergeKey)
        publish(next)
        // Drop a selection whose clip is gone.
        val sel = selection.value
        if (sel is Selection.ClipSel && next.clipById(sel.id) == null) dropClipSelection()
        if (sel is Selection.CaptionSel && next.captions.none { it.id == sel.id }) selection.value = Selection.None
    }

    /** Ends a merged gesture, so the next drag is its own undo step. */
    fun seal() {
        history?.seal()
    }

    private fun publish(p: Project) {
        _project.value = p
        canUndo.value = history?.canUndo == true
        canRedo.value = history?.canRedo == true
        player.setProject(p)
        if (playhead.value > p.durationUs) seek(p.durationUs, true)
    }

    fun undo() {
        val p = history?.undo() ?: return
        publish(p)
        validateSelection(p)
    }

    fun redo() {
        val p = history?.redo() ?: return
        publish(p)
        validateSelection(p)
    }

    /** Panels that work without a selected clip. */
    private fun Panel.global() = this is Panel.Captions || this is Panel.Transcript || this is Panel.AiTools || this is Panel.Canvas ||
        this is Panel.VoiceOver || this is Panel.Transition || this is Panel.Tts

    private fun dropClipSelection() {
        selection.value = Selection.None
        if (panel.value?.global() == false) panel.value = null
    }

    private fun validateSelection(p: Project) {
        when (val s = selection.value) {
            is Selection.ClipSel -> if (p.clipById(s.id) == null) dropClipSelection()
            is Selection.CaptionSel -> if (p.captions.none { it.id == s.id }) selection.value = Selection.None
            Selection.None -> Unit
        }
    }

    // ---- transport -------------------------------------------------------------------------------

    fun seek(us: Long, exact: Boolean) {
        val d = _project.value?.durationUs ?: 0
        val t = us.coerceIn(0, d)
        playhead.value = t
        player.seekTo(t, exact)
    }

    fun togglePlay() {
        if (playing.value) pause() else {
            val p = _project.value ?: return
            if (playhead.value >= p.durationUs - 30_000) seek(0, true)
            player.play()
        }
    }

    fun pause() {
        if (!playing.value) return
        player.pause()
        playhead.value = player.positionUs.value
    }

    // ---- selection -------------------------------------------------------------------------------

    fun select(s: Selection) {
        if (selection.value != s) {
            selection.value = s
            history?.seal()
            // A clip panel doesn't carry over to another selection.
            if (panel.value?.global() == false) panel.value = null
        }
    }

    fun selectClip(id: String?) = select(if (id == null) Selection.None else Selection.ClipSel(id))

    val selectedClip: Clip?
        get() = (selection.value as? Selection.ClipSel)?.let { _project.value?.clipById(it.id) }

    /** Time inside the clip at the playhead, clamped to the clip. */
    fun localTime(c: Clip): Long = (playhead.value - c.startUs).coerceIn(0, c.durationUs)

    fun openPanel(p: Panel?) {
        history?.seal()
        panel.value = p
    }

    // ---- clip operations -------------------------------------------------------------------------

    fun splitSelected() {
        val c = selectedClip ?: return
        val t = playhead.value
        if (t <= c.startUs || t >= c.endUs) {
            Errors.toast("Move the playhead over the clip to split")
            return
        }
        var second: String? = null
        edit { p -> TimelineEdit.split(p, c.id, t).also { second = it.second }.first }
        if (second == null) Errors.toast("Too close to the clip's edge")
    }

    fun deleteSelected() {
        when (val s = selection.value) {
            is Selection.ClipSel -> {
                edit { TimelineEdit.delete(it, setOf(s.id)) }
                selection.value = Selection.None
                panel.value = null
            }
            is Selection.CaptionSel -> {
                edit { p -> p.copy(captions = com.videotbd.core.Captions.delete(p.captions, s.id)) }
                selection.value = Selection.None
            }
            Selection.None -> Unit
        }
    }

    fun duplicateSelected() {
        val c = selectedClip ?: return
        var id: String? = null
        edit { p -> TimelineEdit.duplicate(p, c.id).also { id = it.second }.first }
        id?.let { selectClip(it) }
    }

    /** Edits the selected clip (no-op without one). */
    fun editClip(mergeKey: String? = null, f: (Clip) -> Clip) {
        val id = (selection.value as? Selection.ClipSel)?.id ?: return
        edit(mergeKey) { p -> TimelineEdit.updateClip(p, id, f) }
    }

    /** Sets an animatable value at the playhead: keyframed when animated, the constant otherwise. */
    fun setAnim(v: AnimFloat, c: Clip, value: Float): AnimFloat = Keyframes.set(v, localTime(c), value)

    // ---- keyframes -------------------------------------------------------------------------------

    private fun Transform.all() = listOf(x, y, scale, rotation, opacity)

    /** Keyframe tolerance: about a frame. */
    val keyTolUs = 40_000L

    fun hasTransformKeyAtPlayhead(c: Clip): Boolean {
        val t = localTime(c)
        return c.transform.all().any { Keyframes.hasKeyNear(it, t, keyTolUs) != null }
    }

    /** The diamond: adds keys for the whole transform at the playhead, or removes the ones there. */
    fun toggleKeyframe() {
        val c = selectedClip ?: return
        if (!c.hasPicture) return
        if (playhead.value < c.startUs || playhead.value > c.endUs) {
            Errors.toast("Move the playhead over the clip to add a keyframe")
            return
        }
        val t = localTime(c)
        val has = hasTransformKeyAtPlayhead(c)
        editClip { cl ->
            val tr = cl.transform
            fun f(v: AnimFloat): AnimFloat = if (has) {
                Keyframes.hasKeyNear(v, t, keyTolUs)?.let { k -> Keyframes.removeKey(v, k.timeUs) } ?: v
            } else Keyframes.setKey(v, t, v.at(t))
            cl.copy(transform = Transform(f(tr.x), f(tr.y), f(tr.scale), f(tr.rotation), f(tr.opacity)))
        }
    }

    /** All keyframe times of a clip's transform (clip-relative), for the timeline diamonds. */
    fun keyTimes(c: Clip): List<Long> = c.transform.all().flatMap { a -> a.keys.map { it.timeUs } }.distinct().sorted()

    // ---- adding media ----------------------------------------------------------------------------

    private fun persist(uris: List<Uri>) {
        val cr = getApplication<Application>().contentResolver
        for (u in uris) try {
            cr.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    val busy = MutableStateFlow(false)

    suspend fun probe(uris: List<Uri>): List<MediaItem> {
        persist(uris)
        val ctx = getApplication<Application>()
        return withContext(Dispatchers.IO) {
            uris.mapNotNull { u -> safe("Import", null) { com.videotbd.app.media.Probe.probe(ctx, u) } }
        }.also { if (it.size < uris.size) Errors.toast("${uris.size - it.size} item(s) couldn't be read") }
    }

    private fun withProbe(uris: List<Uri>, then: (List<MediaItem>) -> Unit) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            busy.value = true
            try {
                val items = probe(uris)
                if (items.isNotEmpty()) then(items)
            } finally {
                busy.value = false
            }
        }
    }

    /** Adds to the main track: at the end ("+" button) or at the playhead. */
    fun addToMain(uris: List<Uri>, atEnd: Boolean = true) = withProbe(uris) { items ->
        edit { p ->
            val idx = if (atEnd) -1 else TimelineEdit.mainInsertIndex(p, playhead.value)
            TimelineEdit.addToMain(p, items, idx)
        }
    }

    fun addOverlay(uri: Uri) = withProbe(listOf(uri)) { items ->
        var id: String? = null
        edit { p -> TimelineEdit.addOverlayMedia(p, items.first(), playhead.value).also { id = it.second }.first }
        selectClip(id)
    }

    fun addSticker(uri: Uri) = withProbe(listOf(uri)) { items ->
        val m = items.first()
        if (m.kind != MediaKind.IMAGE) {
            Errors.toast("Stickers are PNG, WebP or GIF images")
            return@withProbe
        }
        val clip = Clip(kind = ClipKind.STICKER, mediaId = m.id, startUs = playhead.value, durationUs = TimelineEdit.IMAGE_DEFAULT_US,
            transform = Transform(scale = com.videotbd.core.anim(0.4f)))
        edit { p -> TimelineEdit.placeOverlay(p, clip, TrackKind.OVERLAY, m).first }
        selectClip(clip.id)
    }

    fun addAudio(uri: Uri) = withProbe(listOf(uri)) { items ->
        val m = items.first()
        if (m.kind == MediaKind.IMAGE) {
            Errors.toast("That file has no sound")
            return@withProbe
        }
        val audio = if (m.kind == MediaKind.VIDEO) m.copy(kind = MediaKind.AUDIO, width = 0, height = 0) else m
        var id: String? = null
        edit { p -> TimelineEdit.addOverlayMedia(p, audio, playhead.value).also { id = it.second }.first }
        selectClip(id)
    }

    /** Adds a recorded file (already probed) as an audio clip at [startUs]. */
    fun addRecording(m: MediaItem, startUs: Long) {
        var id: String? = null
        edit { p -> TimelineEdit.addOverlayMedia(p, m, startUs).also { id = it.second }.first }
        selectClip(id)
    }

    fun replaceSelected(uri: Uri) {
        val c = selectedClip ?: return
        withProbe(listOf(uri)) { items -> edit { p -> TimelineEdit.replaceMedia(p, c.id, items.first()) } }
    }

    fun addText(style: TextStyle = TextStyle(text = "")) {
        var id: String? = null
        edit { p -> TimelineEdit.addText(p, playhead.value, style).also { id = it.second }.first }
        selectClip(id)
        panel.value = Panel.Text(0)
    }

    /** An adjustment layer at the playhead (root Filters / Adjust / Effects). */
    fun addAdjustmentLayer(then: Panel) {
        val p0 = current ?: return
        val start = playhead.value.coerceAtMost((p0.durationUs - TimelineEdit.MIN_CLIP_US).coerceAtLeast(0))
        val len = minOf(3_000_000L, (p0.durationUs - start).coerceAtLeast(TimelineEdit.MIN_CLIP_US))
        val clip = Clip(kind = ClipKind.ADJUSTMENT, startUs = start, durationUs = len)
        edit { p -> TimelineEdit.placeOverlay(p, clip, TrackKind.OVERLAY).first }
        selectClip(clip.id)
        panel.value = then
    }

    fun rename(name: String) {
        if (name.isBlank()) return
        edit { it.copy(name = name.trim()) }
    }

    // ---- lifecycle -------------------------------------------------------------------------------

    fun onBackground() {
        pause()
        saveNow()
    }

    override fun onCleared() {
        saveNow()
        player.release()
        super.onCleared()
    }

    class Factory(private val app: Application, private val id: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = EditorViewModel(app, id) as T
    }
}
