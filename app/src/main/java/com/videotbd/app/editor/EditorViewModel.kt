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
import com.videotbd.core.ChromaKey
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
        heldInMulti = null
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
        pruneMulti(next)
    }

    /**
     * Runs [f] as its own undo step (never merged) and returns the project before and after it, or null when
     * nothing changed. An undo from the second one returns exactly the first.
     */
    private fun editStep(f: (Project) -> Project): Pair<Project, Project>? {
        val h = history ?: return null
        val before = h.present
        edit(null, f)
        val after = h.present
        return if (after === before) null else before to after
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
        val h = history ?: return
        val from = h.present
        val p = h.undo() ?: return
        heldInMulti = null
        publish(p)
        validateSelection(p)
        syncMulti(from, p, undo = true)
    }

    fun redo() {
        val h = history ?: return
        val from = h.present
        val p = h.redo() ?: return
        heldInMulti = null
        publish(p)
        validateSelection(p)
        syncMulti(from, p, undo = false)
    }

    /** Panels that work without a selected clip. */
    private fun Panel.global() = this is Panel.Captions || this is Panel.Transcript || this is Panel.AiTools || this is Panel.Canvas ||
        this is Panel.VoiceOver || this is Panel.Transition || this is Panel.Tts

    private fun closeClipPanel() {
        if (panel.value?.global() == false) panel.value = null
    }

    private fun dropClipSelection() {
        selection.value = Selection.None
        eyedropper.value = null
        closeClipPanel()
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

    /**
     * Sets the single selection. Multi-select mode has none (its bar and panels act on [multi]), so there only
     * [Selection.None] is taken; a clip asked for there is held for the single-clip action that follows (see
     * [heldInMulti]).
     */
    fun select(s: Selection) {
        heldInMulti = null
        if (multiMode.value && s != Selection.None) {
            heldInMulti = (s as? Selection.ClipSel)?.id
            return
        }
        if (selection.value != s) {
            selection.value = s
            history?.seal()
            // The eyedropper picks for the selected clip, and a clip panel doesn't carry over to another selection.
            eyedropper.value = null
            closeClipPanel()
        }
    }

    fun selectClip(id: String?) = select(if (id == null) Selection.None else Selection.ClipSel(id))

    val selectedClip: Clip?
        get() = (selection.value as? Selection.ClipSel)?.let { _project.value?.clipById(it.id) }

    /**
     * In multi-select mode, the clip last asked for with [selectClip]: TalkBack's Split and Delete actions on a clip
     * select it and then split or delete "the selected clip". Only that next action uses it ([actionClip]); any other
     * selection change, edit, undo or mode change drops it, so it never shows as a selection.
     */
    private var heldInMulti: String? = null

    /** The clip a single-clip action (split, delete) applies to: the selected one, or the one held in multi-select. */
    private fun actionClip(): Clip? {
        val id = (selection.value as? Selection.ClipSel)?.id ?: heldInMulti.takeIf { multiMode.value }
        heldInMulti = null
        return id?.let { current?.clipById(it) }
    }

    private fun lockedLane(p: Project, id: String) = p.trackOf(id)?.locked == true

    /** "1 clip" / "3 clips". */
    private fun clips(n: Int) = if (n == 1) "1 clip" else "$n clips"

    /** Time inside the clip at the playhead, clamped to the clip. */
    fun localTime(c: Clip): Long = (playhead.value - c.startUs).coerceIn(0, c.durationUs)

    fun openPanel(p: Panel?) {
        history?.seal()
        panel.value = p
    }

    // ---- clip operations -------------------------------------------------------------------------

    fun splitSelected() {
        val c = actionClip() ?: return
        val p0 = current ?: return
        // Locked lanes don't change (the core refuses too): say why nothing happens.
        if (lockedLane(p0, c.id)) {
            Errors.toast(LANE_LOCKED)
            return
        }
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
        val s = selection.value
        if (s is Selection.CaptionSel) {
            edit { p -> p.copy(captions = com.videotbd.core.Captions.delete(p.captions, s.id)) }
            selection.value = Selection.None
            return
        }
        val c = actionClip() ?: return
        val p0 = current ?: return
        if (lockedLane(p0, c.id)) {
            Errors.toast(LANE_LOCKED)
            return
        }
        val sel0 = multi.value
        val step = editStep { TimelineEdit.delete(it, setOf(c.id)) }
        if (multiMode.value) {
            // TalkBack's Delete on a picked clip: undo brings it back picked.
            if (step != null && c.id in sel0) rememberStep(step, sel0, multi.value)
        } else {
            selection.value = Selection.None
            eyedropper.value = null
            panel.value = null
        }
    }

    fun duplicateSelected() {
        val c = selectedClip ?: return
        val p0 = current ?: return
        if (lockedLane(p0, c.id)) {
            Errors.toast(LANE_LOCKED)
            return
        }
        var id: String? = null
        edit { p -> TimelineEdit.duplicate(p, c.id).also { id = it.second }.first }
        id?.let { selectClip(it) }
    }

    /**
     * Edits the selected clip (no-op without one). Only ever that one clip: a panel that can edit a multi-selection
     * calls [editTargets] instead.
     */
    fun editClip(mergeKey: String? = null, f: (Clip) -> Clip) {
        val id = (selection.value as? Selection.ClipSel)?.id ?: return
        edit(mergeKey) { p -> TimelineEdit.updateClip(p, id, f) }
    }

    /**
     * A panel's change to the clip it shows, [c]. While a multi-selection is being edited ([batchActive]) it goes to
     * every selected clip the open panel suits, in one undo step; otherwise to [c] alone. This is the only way an
     * edit reaches several clips, so the keyframe button, the eyedropper or a job's result (which edit one clip by
     * id) never spill onto the batch. For the batch-capable panels: Volume, Speed, Clean audio, Voice FX, Filters,
     * Adjust, Effects and Blend.
     */
    fun editTargets(c: Clip, mergeKey: String? = null, f: (Clip) -> Clip) {
        val ids = targetsFor(c)
        edit(mergeKey) { p -> TimelineEdit.updateClips(p, ids, f) }
    }

    /** The clips a panel's change to [c] applies to: the compatible selected clips while batch editing, else [c]. */
    fun targetsFor(c: Clip): Set<String> = if (batchActive) batchTargets(panel.value).ifEmpty { setOf(c.id) } else setOf(c.id)

    // ---- multi-selection -------------------------------------------------------------------------

    /** Multi-select mode: a tap on a clip adds it to [multi] or takes it out; the bar acts on all of them. */
    val multiMode = MutableStateFlow(false)
    /** The selected clips, in the order they were picked (the first one's values show in panels). */
    val multi = MutableStateFlow<Set<String>>(emptySet())
    /** The clip toolbar for the multi-selection is showing: its panels edit every compatible selected clip. */
    val batchEdit = MutableStateFlow(false)

    val batchActive: Boolean get() = multiMode.value && batchEdit.value && multi.value.isNotEmpty()

    /** Starts multi-select mode, from the selected clip if there is one. Single selection and eyedropper end here. */
    fun enterMulti() {
        val first = (selection.value as? Selection.ClipSel)?.id
        history?.seal()
        selection.value = Selection.None
        eyedropper.value = null
        heldInMulti = null
        multiSteps.clear()
        panel.value = null
        menu.value = Menu.ROOT
        multi.value = listOfNotNull(first).toCollection(LinkedHashSet())
        batchEdit.value = false
        multiMode.value = true
    }

    /** Leaves multi-select mode with nothing selected (no single clip either) and the root toolbar. */
    fun exitMulti() {
        history?.seal()
        multiSteps.clear()
        heldInMulti = null
        selection.value = Selection.None
        eyedropper.value = null
        menu.value = Menu.ROOT
        closeClipPanel()
        multiMode.value = false
        batchEdit.value = false
        multi.value = emptySet()
    }

    fun toggleMulti(id: String) {
        val cur = multi.value
        history?.seal()
        heldInMulti = null
        // Picked by hand: an undo no longer brings back an earlier selection.
        multiSteps.clear()
        setMulti(if (id in cur) LinkedHashSet(cur - id) else LinkedHashSet(cur + id))
    }

    /**
     * Selects every clip of a lane (long-press on its label). Starting multi-select mode here starts from that lane
     * alone, not from a clip that happened to be selected on another lane; already in it, the lane is added.
     */
    fun selectAllInTrack(trackId: String) {
        val t = current?.tracks?.firstOrNull { it.id == trackId } ?: return
        val was = multiMode.value
        if (!was) enterMulti()
        val base = if (was) multi.value else emptySet()
        history?.seal()
        multiSteps.clear()
        setMulti(LinkedHashSet(base + t.clips.sortedBy { it.startUs }.map { it.id }))
        Errors.toast("${multi.value.size} selected")
    }

    /** Sets the multi-selection; an empty one ends batch editing (and its panel). */
    private fun setMulti(ids: Set<String>) {
        multi.value = ids
        if (ids.isEmpty()) {
            batchEdit.value = false
            closeClipPanel()
        }
    }

    /**
     * A multi-select step (delete, duplicate) between two exact project snapshots, with the selection on each side.
     * Undo from [after] to [before] brings back [selBefore], redo the other way [selAfter]; no other undo touches the
     * selection (an unrelated undo can land on [before] too, but not from [after]).
     */
    private class MultiStep(val before: Project, val after: Project, val selBefore: Set<String>, val selAfter: Set<String>)

    private val multiSteps = ArrayDeque<MultiStep>()

    private fun rememberStep(step: Pair<Project, Project>, selBefore: Set<String>, selAfter: Set<String>) {
        multiSteps.addLast(MultiStep(step.first, step.second, selBefore, selAfter))
        while (multiSteps.size > 20) multiSteps.removeFirst()
    }

    /** After an undo or redo from [from] to [to]: the selection of a multi-select step it crossed, else what's left. */
    private fun syncMulti(from: Project, to: Project, undo: Boolean) {
        val step = if (!multiMode.value) null else multiSteps.lastOrNull { s ->
            if (undo) s.after === from && s.before === to else s.before === from && s.after === to
        }
        if (step == null) {
            pruneMulti(to)
            return
        }
        setMulti((if (undo) step.selBefore else step.selAfter).filterTo(LinkedHashSet()) { to.clipById(it) != null })
    }

    /** Drops selected clips that are gone. */
    private fun pruneMulti(p: Project) {
        val cur = multi.value
        val kept = cur.filterTo(LinkedHashSet()) { p.clipById(it) != null }
        if (kept.size != cur.size) setMulti(kept)
    }

    /** The selected clips on locked lanes (kept as they are by every edit) and the others. */
    private fun splitLocked(ids: Set<String>, p: Project): Pair<Set<String>, Set<String>> {
        val locked = ids.filterTo(LinkedHashSet()) { lockedLane(p, it) }
        return locked to ids.filterTo(LinkedHashSet()) { it !in locked }
    }

    private fun onLockedLanes(n: Int) = if (n == 1) "That clip is on a locked lane" else "Those clips are on locked lanes"

    /**
     * Deletes the selected clips in one undo step (undo brings them back selected). Clips on locked lanes stay, and
     * stay selected; the message counts what was really deleted.
     */
    fun deleteMulti() {
        val ids = multi.value
        val p0 = current ?: return
        if (ids.isEmpty()) return
        val (locked, free) = splitLocked(ids, p0)
        if (free.isEmpty()) {
            Errors.toast(onLockedLanes(locked.size))
            return
        }
        val step = editStep { TimelineEdit.delete(it, free) }
        val now = current ?: return
        val gone = free.count { now.clipById(it) == null }
        if (step == null || gone == 0) return
        val kept = locked.filterTo(LinkedHashSet()) { now.clipById(it) != null }
        rememberStep(step, ids, kept)
        setMulti(kept)
        batchEdit.value = false
        panel.value = null
        Errors.toast("${clips(gone)} deleted" + if (kept.isEmpty()) "" else ", ${kept.size} on locked lanes kept")
    }

    /** Splits every selected clip the playhead is over; the left parts stay selected. Locked lanes are left alone. */
    fun splitMulti() {
        val p = current ?: return
        val t = playhead.value
        val over = multi.value.filterTo(LinkedHashSet()) { id -> p.clipById(id)?.let { t > it.startUs && t < it.endUs } == true }
        if (over.isEmpty()) {
            Errors.toast("Move the playhead over a selected clip to split")
            return
        }
        val (locked, free) = splitLocked(over, p)
        if (free.isEmpty()) {
            Errors.toast(onLockedLanes(locked.size))
            return
        }
        edit { TimelineEdit.splitClips(it, free, t) }
        if (locked.isNotEmpty()) Errors.toast("${clips(locked.size)} on locked lanes not split")
    }

    /** Duplicates the selected clips in one undo step; the copies become the selection. Locked lanes get no copies. */
    fun duplicateMulti() {
        val ids = multi.value
        val p0 = current ?: return
        if (ids.isEmpty()) return
        val (locked, free) = splitLocked(ids, p0)
        if (free.isEmpty()) {
            Errors.toast(onLockedLanes(locked.size))
            return
        }
        var copies: Set<String> = emptySet()
        val step = editStep { p -> TimelineEdit.duplicateClips(p, free).also { copies = it.second }.first } ?: return
        if (copies.isEmpty()) return
        rememberStep(step, ids, copies)
        setMulti(LinkedHashSet(copies))
        if (locked.isNotEmpty()) Errors.toast("${clips(locked.size)} on locked lanes not duplicated")
    }

    /**
     * Ripple-cuts [ranges] out of every lane in one undo step. A multi-selection stays on every piece its clips are
     * cut into, so Fillers after Silences searches all of them, and undo brings the old selection back.
     */
    fun cutRanges(ranges: List<LongRange>) {
        val ids = multi.value
        if (!multiMode.value || ids.isEmpty()) {
            edit { TimelineEdit.rippleDeleteRanges(it, ranges) }
            return
        }
        val editing = batchEdit.value
        var pieces = ids
        val step = editStep { p -> TimelineEdit.rippleDeleteRanges(p, ranges, ids).also { pieces = it.second }.first } ?: return
        rememberStep(step, ids, pieces)
        setMulti(LinkedHashSet(pieces))
        batchEdit.value = editing && pieces.isNotEmpty()
    }

    /** Moves the selected layer clips together by [deltaUs] (main-line clips keep their order). */
    fun shiftMulti(deltaUs: Long) {
        val ids = multi.value
        if (ids.isEmpty() || deltaUs == 0L) return
        edit { TimelineEdit.shiftClips(it, ids, deltaUs) }
    }

    fun openBatchEdit() {
        val ids = multi.value
        if (ids.isEmpty()) {
            Errors.toast("Tap clips to select them first")
            return
        }
        val p = current
        if (p != null && ids.all { lockedLane(p, it) }) {
            Errors.toast(onLockedLanes(ids.size) + ": unlock to edit")
            return
        }
        history?.seal()
        batchEdit.value = true
    }

    fun closeBatchEdit() {
        history?.seal()
        panel.value = null
        batchEdit.value = false
    }

    /** The selected clips (in picking order) that a panel's settings suit. */
    fun batchClips(panel: Panel?, p: Project? = current): List<Clip> {
        val pr = p ?: return emptyList()
        return multi.value.mapNotNull { pr.clipById(it) }.filter { suits(panel, it, pr) }
    }

    private fun batchTargets(panel: Panel?): Set<String> = batchClips(panel).mapTo(LinkedHashSet()) { it.id }

    /**
     * Whether a panel's settings make sense for a clip in a batch edit. Never for a clip on a locked lane: it doesn't
     * change, so it isn't counted in "Editing N clips" either.
     */
    fun suits(panel: Panel?, c: Clip, p: Project): Boolean {
        val track = p.trackOf(c.id) ?: return false
        if (track.locked) return false
        val onMain = track.kind == TrackKind.MAIN
        val picture = c.kind == ClipKind.VIDEO || c.kind == ClipKind.IMAGE || c.kind == ClipKind.STICKER || c.kind == ClipKind.COLOR
        return when (panel) {
            Panel.Volume, Panel.CleanAudio, Panel.VoiceFx -> c.hasSound
            Panel.Speed -> (c.kind == ClipKind.VIDEO || c.kind == ClipKind.AUDIO) && !c.freeze
            Panel.Filters, Panel.Adjust, Panel.Effects -> picture || c.kind == ClipKind.ADJUSTMENT
            Panel.Blend -> picture && !onMain
            else -> false
        }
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

    /**
     * The diamond: adds keys for the whole transform at the playhead, or removes the ones there. One clip, the
     * selected one, by its id: never a multi-selection (multi-select mode has no keyframe button).
     */
    fun toggleKeyframe() {
        if (multiMode.value) return
        val c = selectedClip ?: return
        if (!c.hasPicture) return
        if (current?.let { lockedLane(it, c.id) } == true) {
            Errors.toast(LANE_LOCKED)
            return
        }
        if (playhead.value < c.startUs || playhead.value > c.endUs) {
            Errors.toast("Move the playhead over the clip to add a keyframe")
            return
        }
        val t = localTime(c)
        val has = hasTransformKeyAtPlayhead(c)
        edit { p ->
            TimelineEdit.updateClip(p, c.id) { cl ->
                val tr = cl.transform
                fun f(v: AnimFloat): AnimFloat = if (has) {
                    Keyframes.hasKeyNear(v, t, keyTolUs)?.let { k -> Keyframes.removeKey(v, k.timeUs) } ?: v
                } else Keyframes.setKey(v, t, v.at(t))
                cl.copy(transform = Transform(f(tr.x), f(tr.y), f(tr.scale), f(tr.rotation), f(tr.opacity)))
            }
        }
    }

    /**
     * The eyedropper's pick: [color] becomes the key colour of the clip it was opened for, by id. That is the selected
     * clip: any change of selection (or multi-select mode) puts the eyedropper away. Never a multi-selection.
     */
    fun pickKeyColor(color: Int) {
        eyedropper.value = null
        val id = (selection.value as? Selection.ClipSel)?.id ?: return
        edit { p -> TimelineEdit.updateClip(p, id) { c -> c.copy(chromaKey = (c.chromaKey ?: ChromaKey()).copy(color = color)) } }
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

    /**
     * Adds to the main track: at the end ("+" button) or at the playhead. Not into a locked Video lane (the core
     * refuses it): that is said rather than nothing happening, also if it got locked while the files were read.
     */
    fun addToMain(uris: List<Uri>, atEnd: Boolean = true) {
        if (uris.isNotEmpty() && current?.main?.locked == true) {
            Errors.toast(LANE_LOCKED)
            return
        }
        addToMainProbed(uris, atEnd)
    }

    private fun addToMainProbed(uris: List<Uri>, atEnd: Boolean) = withProbe(uris) { items ->
        if (current?.main?.locked == true) {
            Errors.toast(LANE_LOCKED)
            return@withProbe
        }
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
        edit { p -> TimelineEdit.placeOverlay(p, clip, TimelineEdit.laneKindFor(clip), m).first }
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
        edit { p -> TimelineEdit.placeOverlay(p, clip, TimelineEdit.laneKindFor(clip)).first }
        selectClip(clip.id)
        panel.value = then
    }

    /** Changes a lane's mute / hide / lock (from its label). */
    fun updateTrack(trackId: String, f: (com.videotbd.core.Track) -> com.videotbd.core.Track) =
        edit { p -> p.copy(tracks = p.tracks.map { if (it.id == trackId) f(it) else it }) }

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

    companion object {
        /** Said when an action is refused on a locked lane (the timeline's gestures say the same). */
        const val LANE_LOCKED = "This lane is locked"
    }
}
