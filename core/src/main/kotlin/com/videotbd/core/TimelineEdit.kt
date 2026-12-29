package com.videotbd.core

import kotlin.math.max
import kotlin.math.min

/**
 * Edit operations, as pure functions from one [Project] to the next (the desktop TimelineEdit.cpp idea).
 *
 * Rules every operation keeps:
 * - Clips on a track are sorted and never overlap. The one exception is the main track, where a
 *   transition into a clip makes it start [Transition.durationUs] before the previous clip ends.
 * - The main track is magnetic: clips are laid out back to back from 0 ([layoutMain]), so deleting,
 *   trimming or changing speed ripples the clips after it.
 * - Overlay tracks keep their clips where they are. A clip that would overlap another goes onto a new
 *   track of the same kind, as phone editors do.
 * - A trim never extends past the source media. Images, text, stickers and colour clips have no limit.
 * - Locked tracks are not changed.
 */
object TimelineEdit {
    const val MIN_CLIP_US = 100_000L
    const val IMAGE_DEFAULT_US = 3_000_000L
    const val TEXT_DEFAULT_US = 3_000_000L

    // ---- helpers -------------------------------------------------------------------------------

    fun updateClip(p: Project, clipId: String, f: (Clip) -> Clip): Project {
        val track = p.trackOf(clipId) ?: return p
        if (track.locked) return p
        val out = p.copy(tracks = p.tracks.map { t ->
            if (t.id != track.id) t else t.copy(clips = t.clips.map { if (it.id == clipId) f(it) else it })
        })
        return if (track.kind == TrackKind.MAIN) layoutMain(out) else out
    }

    private fun replaceTrack(p: Project, track: Track): Project =
        p.copy(tracks = p.tracks.map { if (it.id == track.id) track else it })

    /** Applies [f] to every animatable value of a clip. */
    fun mapAnims(c: Clip, f: (AnimFloat) -> AnimFloat): Clip = c.copy(
        transform = c.transform.let { t -> Transform(f(t.x), f(t.y), f(t.scale), f(t.rotation), f(t.opacity)) },
        audio = c.audio.copy(volumeDb = f(c.audio.volumeDb)),
        effects = c.effects.map { e -> e.copy(params = e.params.mapValues { f(it.value) }) },
        mask = c.mask?.let { m -> m.copy(x = f(m.x), y = f(m.y), width = f(m.width), height = f(m.height), rotation = f(m.rotation), feather = f(m.feather)) },
    )

    /** How much source is left after the clip's end (null = unlimited). */
    private fun sourceRoomAfter(p: Project, c: Clip): Long? {
        val m = p.mediaById(c.mediaId) ?: return null
        if (m.kind == MediaKind.IMAGE || c.freeze) return null
        return if (c.reversed) c.sourceInUs else m.durationUs - (c.sourceInUs + Speed.sourceSpanUs(c))
    }

    private fun sourceRoomBefore(p: Project, c: Clip): Long? {
        val m = p.mediaById(c.mediaId) ?: return null
        if (m.kind == MediaKind.IMAGE || c.freeze) return null
        return if (c.reversed) m.durationUs - (c.sourceInUs + Speed.sourceSpanUs(c)) else c.sourceInUs
    }

    // ---- main track layout ---------------------------------------------------------------------

    /** Clamps transitions and lays the main track out back to back from 0. */
    fun layoutMain(p: Project): Project {
        val main = p.main
        var t = 0L
        var prev: Clip? = null
        val clips = main.clips.map { c0 ->
            var c = c0
            val tr = c.transitionIn
            if (tr != null) {
                c = if (prev == null) c.copy(transitionIn = null) else {
                    val maxD = min(prev!!.durationUs, c.durationUs) / 2
                    if (maxD < MIN_CLIP_US) c.copy(transitionIn = null) else c.copy(transitionIn = tr.copy(durationUs = tr.durationUs.coerceIn(MIN_CLIP_US, maxD)))
                }
            }
            val start = t - (c.transitionIn?.durationUs ?: 0)
            c = c.copy(startUs = max(0, start))
            t = c.endUs
            prev = c
            c
        }
        return replaceTrack(p, main.copy(clips = clips))
    }

    // ---- adding ----------------------------------------------------------------------------------

    fun clipForMedia(m: MediaItem, startUs: Long = 0): Clip = when (m.kind) {
        MediaKind.VIDEO -> Clip(kind = ClipKind.VIDEO, mediaId = m.id, startUs = startUs, durationUs = max(MIN_CLIP_US, m.durationUs))
        MediaKind.IMAGE -> Clip(kind = ClipKind.IMAGE, mediaId = m.id, startUs = startUs, durationUs = IMAGE_DEFAULT_US)
        MediaKind.AUDIO -> Clip(kind = ClipKind.AUDIO, mediaId = m.id, startUs = startUs, durationUs = max(MIN_CLIP_US, m.durationUs))
    }

    /** Adds media to the project and its clips to the main track at [index] (default: the end). */
    fun addToMain(p: Project, items: List<MediaItem>, index: Int = -1): Project {
        if (p.main.locked) return p
        val clips = items.map { clipForMedia(it) }
        val list = p.main.clips.toMutableList()
        val at = if (index < 0 || index > list.size) list.size else index
        list.addAll(at, clips)
        val withMedia = p.copy(media = p.media + items.filter { m -> p.media.none { it.id == m.id } })
        return layoutMain(replaceTrack(withMedia, withMedia.main.copy(clips = list)))
    }

    /** Index in the main track to insert at for a time: before the clip under it if in its first half. */
    fun mainInsertIndex(p: Project, timeUs: Long): Int {
        val clips = p.main.clips
        val i = clips.indexOfFirst { timeUs < it.endUs }
        if (i < 0) return clips.size
        return if (timeUs < clips[i].startUs + clips[i].durationUs / 2) i else i + 1
    }

    /**
     * Places a clip on the first track of [kind] where it fits (a new track on top otherwise) and returns
     * the project and the clip's track id.
     */
    fun placeOverlay(p: Project, clip: Clip, kind: TrackKind, media: MediaItem? = null): Pair<Project, String> {
        require(kind != TrackKind.MAIN)
        val base = if (media != null && p.media.none { it.id == media.id }) p.copy(media = p.media + media) else p
        val fit = base.tracks.firstOrNull { t -> t.kind == kind && !t.locked && isFree(t, clip.startUs, clip.endUs, null) }
        if (fit != null) {
            val track = fit.copy(clips = (fit.clips + clip).sortedBy { it.startUs })
            return replaceTrack(base, track) to fit.id
        }
        val track = Track(kind = kind, clips = listOf(clip))
        return base.copy(tracks = base.tracks + track) to track.id
    }

    fun isFree(t: Track, start: Long, end: Long, ignoreId: String?): Boolean =
        t.clips.none { it.id != ignoreId && it.startUs < end && start < it.endUs }

    fun addText(p: Project, atUs: Long, style: TextStyle = TextStyle()): Pair<Project, String> {
        val clip = Clip(kind = ClipKind.TEXT, startUs = atUs, durationUs = TEXT_DEFAULT_US, text = style)
        return placeOverlay(p, clip, TrackKind.TEXT).first to clip.id
    }

    fun addOverlayMedia(p: Project, m: MediaItem, atUs: Long): Pair<Project, String> {
        val clip = clipForMedia(m, atUs).let {
            if (m.kind == MediaKind.AUDIO) it else it.copy(transform = Transform(scale = anim(0.5f)))
        }
        return placeOverlay(p, clip, laneKindFor(clip), m).first to clip.id
    }

    /** The lane a layer clip belongs on: photos and stickers on IMAGE, video and effect layers on OVERLAY. */
    fun laneKindFor(c: Clip): TrackKind = when (c.kind) {
        ClipKind.AUDIO -> TrackKind.AUDIO
        ClipKind.TEXT -> TrackKind.TEXT
        ClipKind.IMAGE, ClipKind.STICKER -> TrackKind.IMAGE
        else -> TrackKind.OVERLAY
    }

    /**
     * Brings an older project up to date: photo and sticker layers that shared OVERLAY lanes with video move to
     * IMAGE lanes, placed right above the lane they came from so the stacking order stays the same.
     */
    fun migrate(p: Project): Project {
        if (p.tracks.none { t -> t.kind == TrackKind.OVERLAY && t.clips.any { laneKindFor(it) == TrackKind.IMAGE } }) return p
        val out = ArrayList<Track>()
        for (t in p.tracks) {
            if (t.kind != TrackKind.OVERLAY) { out += t; continue }
            val (images, rest) = t.clips.partition { laneKindFor(it) == TrackKind.IMAGE }
            if (images.isEmpty()) { out += t; continue }
            if (rest.isNotEmpty()) out += t.copy(clips = rest)
            out += Track(kind = TrackKind.IMAGE, clips = images, muted = t.muted, hidden = t.hidden, locked = t.locked)
        }
        return p.copy(tracks = out)
    }

    // ---- several clips at once ---------------------------------------------------------------------

    /** Applies [f] to every unlocked clip in [ids] (edits from a multi-selection: volume, filters, ...). */
    fun updateClips(p: Project, ids: Set<String>, f: (Clip) -> Clip): Project {
        var out = p
        for (id in ids) out = updateClip(out, id, f)
        return out
    }

    /**
     * Moves the layer clips in [ids] by [deltaUs] together, keeping their spacing (main-track clips are skipped:
     * the main track is magnetic, reorder those instead). The whole group stops at 0. A clip that would overlap
     * another goes onto a new lane of its kind, as single moves do.
     */
    fun shiftClips(p: Project, ids: Set<String>, deltaUs: Long): Project {
        val movers = p.tracks.filter { it.kind != TrackKind.MAIN && !it.locked }.flatMap { t -> t.clips.filter { it.id in ids } }
        if (movers.isEmpty() || deltaUs == 0L) return p
        val d = max(deltaUs, -movers.minOf { it.startUs })
        // Move the clips nearest the direction of travel first, so the group doesn't collide with itself.
        val order = if (d > 0) movers.sortedByDescending { it.startUs } else movers.sortedBy { it.startUs }
        var out = p
        for (c in order) out = moveOverlay(out, c.id, c.startUs + d, out.trackOf(c.id)?.id).first
        return out
    }

    /** Splits every clip in [ids] that the time falls inside. */
    fun splitClips(p: Project, ids: Set<String>, timeUs: Long): Project {
        var out = p
        for (id in ids) {
            val c = out.clipById(id) ?: continue
            if (timeUs > c.startUs && timeUs < c.endUs) out = split(out, id, timeUs).first
        }
        return out
    }

    /** Duplicates every clip in [ids]; returns the project and the copies' ids. */
    fun duplicateClips(p: Project, ids: Set<String>): Pair<Project, Set<String>> {
        var out = p
        val copies = LinkedHashSet<String>()
        for (id in ids) {
            val (np, cid) = duplicate(out, id)
            out = np
            cid?.let { copies += it }
        }
        return out to copies
    }

    // ---- removing --------------------------------------------------------------------------------

    fun delete(p: Project, clipIds: Set<String>): Project {
        val out = p.copy(tracks = p.tracks.map { t ->
            if (t.locked) t else t.copy(clips = t.clips.filter { it.id !in clipIds })
        }.filter { it.kind == TrackKind.MAIN || it.clips.isNotEmpty() })
        return layoutMain(out)
    }

    // ---- splitting -------------------------------------------------------------------------------

    /** Splits a speed curve at [c] (0..1) into the two halves, each rescaled to 0..1. */
    private fun splitCurve(curve: List<SpeedPoint>, c: Float): Pair<List<SpeedPoint>, List<SpeedPoint>> {
        if (curve.isEmpty()) return curve to curve
        val mid = Speed.curveSpeedAt(curve, c.toDouble()).toFloat()
        val a = curve.filter { it.t < c }.map { it.copy(t = it.t / c) } + SpeedPoint(1f, mid)
        val b = listOf(SpeedPoint(0f, mid)) + curve.filter { it.t > c }.map { it.copy(t = (it.t - c) / (1 - c)) }
        return a to b
    }

    /** Splits [clip] at local time [cut] into two clips (the second gets a new id). */
    fun splitClip(clip: Clip, cut: Long): Pair<Clip, Clip>? {
        if (cut < MIN_CLIP_US / 2 || cut > clip.durationUs - MIN_CLIP_US / 2) return null
        val srcCut = Speed.sourceTimeUs(clip, cut)
        val (curveA, curveB) = splitCurve(clip.speedCurve, cut.toFloat() / clip.durationUs)
        var a = clip.copy(durationUs = cut, speedCurve = curveA)
        var b = clip.copy(id = newId(), startUs = clip.startUs + cut, durationUs = clip.durationUs - cut, speedCurve = curveB, transitionIn = null)
        when {
            clip.freeze -> Unit
            clip.reversed -> a = a.copy(sourceInUs = srcCut)
            else -> b = b.copy(sourceInUs = srcCut)
        }
        // Fades belong to the outer edges.
        a = a.copy(audio = a.audio.copy(fadeOutUs = 0))
        b = b.copy(audio = b.audio.copy(fadeInUs = 0))
        if (clip.kind == ClipKind.TEXT && clip.text != null) {
            a = a.copy(text = clip.text.copy(animOut = ""))
            b = b.copy(text = clip.text.copy(animIn = ""))
        }
        a = mapAnims(a) { Keyframes.retime(it, 0, cut) }
        b = mapAnims(b) { Keyframes.retime(it, cut, clip.durationUs - cut) }
        return a to b
    }

    /** Splits the given clip at a timeline time. Returns the project and the id of the second part. */
    fun split(p: Project, clipId: String, timeUs: Long): Pair<Project, String?> {
        val track = p.trackOf(clipId) ?: return p to null
        if (track.locked) return p to null
        val clip = track.clips.first { it.id == clipId }
        val (a, b) = splitClip(clip, timeUs - clip.startUs) ?: return p to null
        val clips = track.clips.flatMap { if (it.id == clipId) listOf(a, b) else listOf(it) }
        val out = replaceTrack(p, track.copy(clips = clips))
        return (if (track.kind == TrackKind.MAIN) layoutMain(out) else out) to b.id
    }

    /** Splits every unlocked clip under the time (the "split all" action). */
    fun splitAll(p: Project, timeUs: Long): Project {
        var out = p
        for (t in p.tracks) for (c in t.clips) if (timeUs > c.startUs && timeUs < c.endUs) out = split(out, c.id, timeUs).first
        return out
    }

    // ---- trimming --------------------------------------------------------------------------------

    /**
     * Moves the clip's start edge by [deltaUs] (timeline time; positive shortens). On the main track the
     * clip keeps its place and the track ripples; overlays move their start.
     */
    fun trimStart(p: Project, clipId: String, deltaUs: Long): Project {
        val track = p.trackOf(clipId) ?: return p
        val c = track.clips.first { it.id == clipId }
        var d = deltaUs.coerceAtMost(c.durationUs - MIN_CLIP_US)
        // Lengthening needs source before the clip (in source time, scaled by speed).
        val room = sourceRoomBefore(p, c)
        if (d < 0 && room != null) d = max(d, -Speed.timelineLengthUs(c, room))
        if (track.kind != TrackKind.MAIN) {
            d = max(d, -c.startUs)
            val prevEnd = track.clips.filter { it.endUs <= c.startUs && it.id != c.id }.maxOfOrNull { it.endUs } ?: 0
            d = max(d, prevEnd - c.startUs)
        }
        if (d == 0L) return p
        val srcDelta = if (c.freeze) 0 else Speed.sourceSpanUs(c.copy(durationUs = kotlin.math.abs(d), speedCurve = emptyList())) * (if (d < 0) -1 else 1)
        val next = mapAnims(c.copy(
            startUs = if (track.kind == TrackKind.MAIN) c.startUs else c.startUs + d,
            durationUs = c.durationUs - d,
            sourceInUs = if (c.reversed || c.freeze) c.sourceInUs else (c.sourceInUs + srcDelta).coerceAtLeast(0),
        )) { Keyframes.retime(it, d, c.durationUs - d) }
        return updateClip(p, clipId) { next }
    }

    /** Moves the clip's end edge by [deltaUs] (positive lengthens). */
    fun trimEnd(p: Project, clipId: String, deltaUs: Long): Project {
        val track = p.trackOf(clipId) ?: return p
        val c = track.clips.first { it.id == clipId }
        var d = max(deltaUs, MIN_CLIP_US - c.durationUs)
        val room = sourceRoomAfter(p, c)
        if (d > 0 && room != null) d = min(d, Speed.timelineLengthUs(c, room))
        if (track.kind != TrackKind.MAIN) {
            val nextStart = track.clips.filter { it.startUs >= c.endUs && it.id != c.id }.minOfOrNull { it.startUs }
            if (nextStart != null) d = min(d, nextStart - c.endUs)
        }
        if (d == 0L) return p
        val srcShift = if (c.reversed && !c.freeze) -Speed.sourceSpanUs(c.copy(durationUs = kotlin.math.abs(d), speedCurve = emptyList())) * (if (d < 0) -1 else 1) else 0
        return updateClip(p, clipId) {
            mapAnims(it.copy(durationUs = it.durationUs + d, sourceInUs = (it.sourceInUs + srcShift).coerceAtLeast(0))) { a -> Keyframes.retime(a, 0, it.durationUs + d) }
        }
    }

    // ---- moving ----------------------------------------------------------------------------------

    fun reorderMain(p: Project, from: Int, to: Int): Project {
        if (p.main.locked) return p
        val list = p.main.clips.toMutableList()
        if (from !in list.indices) return p
        val c = list.removeAt(from).copy(transitionIn = null)
        list.add(to.coerceIn(0, list.size), c)
        // A clip that is now first can't have a transition in.
        return layoutMain(replaceTrack(p, p.main.copy(clips = list)))
    }

    /**
     * Moves an overlay clip to [startUs] on [trackId] (or keeps its track). If it would overlap, it goes
     * onto a new track of the same kind. Returns the project and the clip's track id.
     */
    fun moveOverlay(p: Project, clipId: String, startUs: Long, trackId: String? = null): Pair<Project, String> {
        val from = p.trackOf(clipId) ?: return p to ""
        require(from.kind != TrackKind.MAIN)
        // A locked lane keeps its clips (and nothing is moved into a locked lane, see target below).
        if (from.locked) return p to from.id
        val clip = from.clips.first { it.id == clipId }.copy(startUs = max(0, startUs))
        val target = p.tracks.firstOrNull { it.id == (trackId ?: from.id) }?.takeIf { it.kind == from.kind && !it.locked } ?: from
        val removed = p.copy(tracks = p.tracks.map { t -> if (t.id == from.id) t.copy(clips = t.clips.filter { it.id != clipId }) else t })
        val tgt = removed.tracks.first { it.id == target.id }
        if (isFree(tgt, clip.startUs, clip.endUs, clipId)) {
            val out = replaceTrack(removed, tgt.copy(clips = (tgt.clips + clip).sortedBy { it.startUs }))
            return out.copy(tracks = out.tracks.filter { it.kind == TrackKind.MAIN || it.clips.isNotEmpty() || it.id == tgt.id }) to tgt.id
        }
        val track = Track(kind = from.kind, clips = listOf(clip))
        val idx = removed.tracks.indexOfFirst { it.id == tgt.id } + 1
        val tracks = removed.tracks.toMutableList().apply { add(idx, track) }.filter { it.kind == TrackKind.MAIN || it.clips.isNotEmpty() }
        return removed.copy(tracks = tracks) to track.id
    }

    fun duplicate(p: Project, clipId: String): Pair<Project, String?> {
        val track = p.trackOf(clipId) ?: return p to null
        if (track.locked) return p to null
        val c = track.clips.first { it.id == clipId }
        val copy = c.copy(id = newId(), startUs = c.endUs, transitionIn = null)
        if (track.kind == TrackKind.MAIN) {
            val list = track.clips.toMutableList()
            list.add(list.indexOfFirst { it.id == clipId } + 1, copy)
            return layoutMain(replaceTrack(p, track.copy(clips = list))) to copy.id
        }
        return placeOverlay(p, copy, track.kind).first to copy.id
    }

    // ---- speed, freeze, reverse ------------------------------------------------------------------

    /** Sets a constant speed, keeping the source span (so the clip gets shorter or longer). */
    fun setSpeed(p: Project, clipId: String, speed: Float): Project = updateClip(p, clipId) { c ->
        if (c.freeze) return@updateClip c
        val s = speed.coerceIn(0.1f, 100f)
        val span = Speed.sourceSpanUs(c)
        val k = c.durationUs.toDouble()
        val next = c.copy(speed = s, speedCurve = emptyList(), durationUs = max(MIN_CLIP_US, (span / s.toDouble()).toLong()))
        mapAnims(next) { a -> a.copy(keys = a.keys.map { it.copy(timeUs = (it.timeUs * next.durationUs / k).toLong()) }) }
    }

    /** Sets a speed curve, keeping the source span. */
    fun setSpeedCurve(p: Project, clipId: String, curve: List<SpeedPoint>): Project = updateClip(p, clipId) { c ->
        if (c.freeze) return@updateClip c
        val span = Speed.sourceSpanUs(c)
        if (curve.isEmpty()) return@updateClip c.copy(speedCurve = emptyList(), speed = 1f, durationUs = max(MIN_CLIP_US, span))
        val mean = Speed.curveMean(curve)
        c.copy(speedCurve = curve, durationUs = max(MIN_CLIP_US, (span / mean).toLong()))
    }

    fun setReversed(p: Project, clipId: String, reversed: Boolean): Project = updateClip(p, clipId) { it.copy(reversed = reversed) }

    /**
     * Inserts a frame hold of [holdUs] at a timeline time inside a video clip: the clip is split there and
     * a frozen copy goes between the halves. Returns the project and the freeze clip's id.
     */
    fun freezeFrame(p: Project, clipId: String, timeUs: Long, holdUs: Long = 3_000_000): Pair<Project, String?> {
        val track = p.trackOf(clipId) ?: return p to null
        if (track.locked) return p to null
        val c = track.clips.first { it.id == clipId }
        if (c.kind != ClipKind.VIDEO) return p to null
        val src = Speed.sourceTimeUs(c, timeUs - c.startUs)
        val hold = c.copy(id = newId(), startUs = timeUs, durationUs = holdUs, sourceInUs = src, freeze = true,
            speed = 1f, speedCurve = emptyList(), transitionIn = null, audio = c.audio.copy(muted = true, fadeInUs = 0, fadeOutUs = 0))
            .let { mapAnims(it) { a -> AnimFloat(Keyframes.valueAt(a, timeUs - c.startUs)) } }
        val (afterSplit, secondId) = split(p, clipId, timeUs)
        val t = afterSplit.tracks.first { it.id == track.id }
        if (track.kind == TrackKind.MAIN) {
            val list = t.clips.toMutableList()
            val at = if (secondId != null) list.indexOfFirst { it.id == secondId } else list.indexOfFirst { it.id == clipId } + 1
            list.add(at, hold)
            return layoutMain(replaceTrack(afterSplit, t.copy(clips = list))) to hold.id
        }
        // Overlays: push the rest of the track to make room.
        val shifted = t.clips.map { if (it.startUs >= timeUs) it.copy(startUs = it.startUs + holdUs) else it }
        return replaceTrack(afterSplit, t.copy(clips = (shifted + hold).sortedBy { it.startUs })) to hold.id
    }

    // ---- transitions -----------------------------------------------------------------------------

    fun setTransition(p: Project, clipId: String, transition: Transition?): Project = updateClip(p, clipId) { it.copy(transitionIn = transition) }

    fun setTransitionAll(p: Project, transition: Transition?): Project {
        if (p.main.locked) return p
        val main = p.main
        val clips = main.clips.mapIndexed { i, c -> if (i == 0) c else c.copy(transitionIn = transition) }
        return layoutMain(replaceTrack(p, main.copy(clips = clips)))
    }

    // ---- audio -----------------------------------------------------------------------------------

    /** Mutes a video clip and places its sound as an audio clip on an audio track. Returns the new clip id. */
    fun detachAudio(p: Project, clipId: String): Pair<Project, String?> {
        // From a locked lane the video can't be muted, so its sound would play twice: refuse.
        if (p.trackOf(clipId)?.locked == true) return p to null
        val c = p.clipById(clipId) ?: return p to null
        if (c.kind != ClipKind.VIDEO || c.freeze) return p to null
        val audio = Clip(kind = ClipKind.AUDIO, mediaId = c.mediaId, startUs = c.startUs, durationUs = c.durationUs,
            sourceInUs = c.sourceInUs, speed = c.speed, speedCurve = c.speedCurve, reversed = c.reversed, audio = c.audio)
        val muted = updateClip(p, clipId) { it.copy(audio = it.audio.copy(muted = true)) }
        return placeOverlay(muted, audio, TrackKind.AUDIO).first to audio.id
    }

    fun replaceMedia(p: Project, clipId: String, m: MediaItem): Project {
        val out = replaceMediaInPlace(p, clipId, m)
        // A layer that became a photo (or a video) belongs on its own kind of lane.
        val track = out.trackOf(clipId) ?: return out
        val c = out.clipById(clipId) ?: return out
        if (track.kind == TrackKind.MAIN || track.locked || laneKindFor(c) == track.kind) return out
        val removed = out.copy(tracks = out.tracks.map { t -> if (t.id == track.id) t.copy(clips = t.clips.filter { it.id != clipId }) else t }
            .filter { it.kind == TrackKind.MAIN || it.clips.isNotEmpty() })
        return placeOverlay(removed, c, laneKindFor(c)).first
    }

    private fun replaceMediaInPlace(p: Project, clipId: String, m: MediaItem): Project {
        val withMedia = if (p.media.none { it.id == m.id }) p.copy(media = p.media + m) else p
        return updateClip(withMedia, clipId) { c ->
            val maxLen = if (m.kind == MediaKind.IMAGE) c.durationUs else min(c.durationUs, Speed.timelineLengthUs(c, m.durationUs))
            c.copy(mediaId = m.id, kind = if (m.kind == MediaKind.IMAGE) ClipKind.IMAGE else c.kind, sourceInUs = 0, durationUs = max(MIN_CLIP_US, maxLen))
        }
    }

    // ---- ripple delete of time ranges (text-based editing) -----------------------------------------

    /** Merges overlapping or touching ranges and drops empty ones. */
    fun mergeRanges(ranges: List<LongRange>): List<LongRange> {
        val sorted = ranges.filter { it.last > it.first }.sortedBy { it.first }
        val out = mutableListOf<LongRange>()
        for (r in sorted) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last) out[out.size - 1] = last.first..max(last.last, r.last) else out.add(r)
        }
        return out
    }

    /**
     * Removes the given timeline ranges (start..end, end exclusive) from every track and the captions,
     * closing the gaps: what follows moves earlier. Used by text-based editing and silence removal.
     */
    fun rippleDeleteRanges(p: Project, ranges: List<LongRange>): Project = rippleDeleteRanges(p, ranges, emptySet()).first

    /**
     * The same cut, also returning what became of the clips in [follow]: every piece they were cut into that is
     * still there (a multi-selection stays on all of its pieces, so a second cut searches all of them again).
     */
    fun rippleDeleteRanges(p: Project, ranges: List<LongRange>, follow: Set<String>): Pair<Project, Set<String>> {
        // A locked Video lane can't be cut, and cutting only the other lanes would pull captions, layers and
        // markers out of step with it, so nothing changes. (Locked layer lanes are simply left out, below.)
        if (p.main.locked) return p to follow
        var out = p
        var ids = follow
        // Latest first, so earlier ranges keep their times.
        for (r in wholeCuts(p, ranges).asReversed()) {
            val next = rippleDeleteRange(out, r.first, r.last)
            ids = piecesOf(ids, out, next)
            out = next
        }
        return out to ids
    }

    /**
     * [ranges] merged, and widened over slivers too short to be a clip: under half of [MIN_CLIP_US] left at the edge
     * of a main clip or between two cuts. The main track drops those, so every other lane must lose them too, or it
     * would fall out of step with the picture.
     */
    private fun wholeCuts(p: Project, ranges: List<LongRange>): List<LongRange> {
        val sliver = MIN_CLIP_US / 2
        val out = mutableListOf<LongRange>()
        for (r in mergeRanges(ranges)) {
            val s = p.main.clips.firstOrNull { r.first - it.startUs in 1 until sliver }?.startUs ?: r.first
            val e = p.main.clips.firstOrNull { it.endUs - r.last in 1 until sliver }?.endUs ?: r.last
            val last = out.lastOrNull()
            if (last != null && s - last.last < sliver) out[out.size - 1] = last.first..max(last.last, e) else out.add(s..e)
        }
        return out
    }

    /**
     * [ids] after one range was cut ([before] to [after]). A clip cut in two keeps its id on the first piece and the
     * new one comes right after it, so a new id belongs with the clip before it on the lane.
     */
    private fun piecesOf(ids: Set<String>, before: Project, after: Project): Set<String> {
        if (ids.isEmpty()) return ids
        val known = before.tracks.flatMapTo(HashSet()) { t -> t.clips.map { it.id } }
        val out = LinkedHashSet<String>()
        for (t in after.tracks) {
            var mine = false
            for (c in t.clips) {
                if (c.id in known) mine = c.id in ids
                if (mine) out += c.id
            }
        }
        return out
    }

    private fun rippleDeleteRange(p: Project, start: Long, end: Long): Project {
        val len = end - start
        if (len <= 0) return p
        var out = p
        // Main track: cut the range out of every clip it touches; layout closes the gap.
        for (c in p.main.clips) {
            if (c.endUs <= start || c.startUs >= end) continue
            out = cutOut(out, c.id, start, end)
        }
        out = layoutMain(out)
        // Overlay tracks: trim or remove what is in the range, shift what is after.
        out = out.copy(tracks = out.tracks.map { t ->
            if (t.kind == TrackKind.MAIN || t.locked) t else t.copy(clips = t.clips.flatMap { c -> cutOverlay(c, start, end, len) })
        }.filter { it.kind == TrackKind.MAIN || it.clips.isNotEmpty() })
        out = out.copy(captions = out.captions.mapNotNull { c ->
            when {
                c.endUs <= start -> c
                c.startUs >= end -> c.copy(startUs = c.startUs - len, endUs = c.endUs - len, words = c.words.map { it.shift(-len) })
                else -> {
                    val s = if (c.startUs < start) c.startUs else start
                    val e = if (c.endUs > end) c.endUs - len else start
                    val words = c.words.filter { it.endUs <= start || it.startUs >= end }.map { if (it.startUs >= end) it.shift(-len) else it }
                    val text = if (c.words.isNotEmpty()) words.joinToString(" ") { it.text.trim() } else c.text
                    if (e - s < MIN_CLIP_US || text.isBlank()) null else c.copy(startUs = s, endUs = e, words = words, text = text)
                }
            }
        }, markers = out.markers.mapNotNull { m -> when { m.timeUs < start -> m; m.timeUs >= end -> m.copy(timeUs = m.timeUs - len); else -> null } })
        return out
    }

    private fun Word.shift(d: Long) = copy(startUs = startUs + d, endUs = endUs + d)

    /** Removes [start, end) from a main-track clip: splits at the edges and drops the middle. */
    private fun cutOut(p: Project, clipId: String, start: Long, end: Long): Project {
        val c = p.clipById(clipId) ?: return p
        val s = max(start, c.startUs)
        val e = min(end, c.endUs)
        if (e - s >= c.durationUs - MIN_CLIP_US / 2) return delete(p, setOf(clipId))
        val main = p.main
        val list = main.clips.toMutableList()
        val i = list.indexOfFirst { it.id == clipId }
        val parts = mutableListOf<Clip>()
        if (s - c.startUs >= MIN_CLIP_US / 2) {
            val (a, rest) = splitClip(c, s - c.startUs) ?: (c to null)
            parts.add(a)
            if (rest != null && e < c.endUs) {
                splitClip(rest, e - rest.startUs)?.second?.let { parts.add(it.copy(transitionIn = null)) }
            }
        } else if (e < c.endUs) {
            // The clip lost its head: what is left is still that clip.
            splitClip(c, e - c.startUs)?.second?.let { parts.add(it.copy(id = c.id, transitionIn = c.transitionIn)) }
        }
        list.removeAt(i)
        list.addAll(i, parts)
        return replaceTrack(p, main.copy(clips = list))
    }

    /**
     * Removes [start, end) from a layer clip and closes the gap (what follows moves [len] earlier). A clip the
     * range falls inside is cut in two with the middle taken out of its SOURCE too, exactly like the main track,
     * so sound and picture on every lane stay in step (an extracted audio clip loses the same words).
     */
    private fun cutOverlay(c: Clip, start: Long, end: Long, len: Long): List<Clip> = when {
        c.endUs <= start -> listOf(c)
        c.startUs >= end -> listOf(c.copy(startUs = c.startUs - len))
        c.startUs >= start && c.endUs <= end -> emptyList()
        c.startUs < start && c.endUs > end -> {
            // Too little before the range to be a clip: the clip loses its head (and with it that much of its source).
            val (a, rest) = splitClip(c, start - c.startUs)
                ?: return listOfNotNull(splitClip(c, end - c.startUs)?.second?.copy(id = c.id, startUs = start))
            val b = splitClip(rest, end - rest.startUs)?.second
            if (b == null) listOf(a) else listOf(a, b.copy(startUs = start))
        }
        c.startUs < start -> {
            val d = c.endUs - start
            listOf(mapAnims(c.copy(durationUs = c.durationUs - d)) { Keyframes.retime(it, 0, c.durationUs - d) })
        }
        else -> {
            val d = end - c.startUs
            val split = splitClip(c, d)?.second
            listOf(split?.copy(id = c.id, startUs = start) ?: c.copy(startUs = start, durationUs = max(MIN_CLIP_US, c.durationUs - d)))
        }
    }
}
