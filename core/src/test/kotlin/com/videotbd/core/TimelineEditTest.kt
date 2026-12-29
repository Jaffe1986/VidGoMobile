package com.videotbd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineEditTest {
    private val sec = 1_000_000L
    private val v1 = MediaItem(id = "v1", uri = "file:///a.mp4", kind = MediaKind.VIDEO, durationUs = 10 * sec, hasAudio = true)
    private val v2 = MediaItem(id = "v2", uri = "file:///b.mp4", kind = MediaKind.VIDEO, durationUs = 6 * sec, hasAudio = true)
    private val img = MediaItem(id = "i1", uri = "file:///c.jpg", kind = MediaKind.IMAGE)

    private fun project() = TimelineEdit.addToMain(Project(), listOf(v1, v2, img))

    private fun assertMainContiguous(p: Project) {
        var t = 0L
        for (c in p.main.clips) {
            assertEquals(t - (c.transitionIn?.durationUs ?: 0), c.startUs)
            t = c.endUs
        }
    }

    @Test
    fun addLaysOutBackToBack() {
        val p = project()
        assertEquals(listOf(0L, 10 * sec, 16 * sec), p.main.clips.map { it.startUs })
        assertEquals(19 * sec, p.durationUs)
        assertEquals(3, p.media.size)
    }

    @Test
    fun splitKeepsSourceContinuous() {
        val p0 = project()
        val id = p0.main.clips[0].id
        val (p, second) = TimelineEdit.split(p0, id, 4 * sec)
        assertNotNull(second)
        val (a, b) = p.main.clips.take(2)
        assertEquals(4 * sec, a.durationUs)
        assertEquals(0L, a.sourceInUs)
        assertEquals(4 * sec, b.sourceInUs)
        assertEquals(6 * sec, b.durationUs)
        assertEquals(19 * sec, p.durationUs)
        assertMainContiguous(p)
    }

    @Test
    fun splitAtDoubleSpeedAndReversed() {
        var p = project()
        val id = p.main.clips[0].id
        p = TimelineEdit.setSpeed(p, id, 2f)
        assertEquals(5 * sec, p.main.clips[0].durationUs)
        p = TimelineEdit.split(p, id, 1 * sec).first
        assertEquals(2 * sec, p.main.clips[1].sourceInUs)
        // Reversed: the first part shows the end of the source.
        val r0 = project()
        val rid = r0.main.clips[0].id
        var r = TimelineEdit.setReversed(r0, rid, true)
        r = TimelineEdit.split(r, rid, 4 * sec).first
        assertEquals(6 * sec, r.main.clips[0].sourceInUs)
        assertEquals(0L, r.main.clips[1].sourceInUs)
        assertEquals(6 * sec, Speed.sourceTimeUs(r.main.clips[1], 0))
    }

    @Test
    fun deleteRipplesMainTrack() {
        val p0 = project()
        val p = TimelineEdit.delete(p0, setOf(p0.main.clips[1].id))
        assertEquals(listOf(0L, 10 * sec), p.main.clips.map { it.startUs })
        assertMainContiguous(p)
    }

    @Test
    fun trimsAreLimitedBySource() {
        val p0 = project()
        val id = p0.main.clips[1].id
        // Can't lengthen past the 6 s source.
        val longer = TimelineEdit.trimEnd(p0, id, 5 * sec)
        assertEquals(6 * sec, longer.clipById(id)!!.durationUs)
        val shorter = TimelineEdit.trimStart(p0, id, 2 * sec)
        val c = shorter.clipById(id)!!
        assertEquals(4 * sec, c.durationUs)
        assertEquals(2 * sec, c.sourceInUs)
        assertEquals(10 * sec, c.startUs) // main track: stays in place, the rest ripples
        assertEquals(17 * sec, shorter.durationUs)
        // And back out again, but not before the source start.
        val back = TimelineEdit.trimStart(shorter, id, -5 * sec)
        assertEquals(0L, back.clipById(id)!!.sourceInUs)
        assertEquals(6 * sec, back.clipById(id)!!.durationUs)
        // Images have no limit.
        val imgId = p0.main.clips[2].id
        assertEquals(13 * sec, TimelineEdit.trimEnd(p0, imgId, 10 * sec).clipById(imgId)!!.durationUs)
    }

    @Test
    fun transitionsOverlapAndClamp() {
        val p0 = project()
        val id = p0.main.clips[1].id
        val p = TimelineEdit.setTransition(p0, id, Transition("dissolve", 10 * sec))
        val c = p.clipById(id)!!
        assertEquals(3 * sec, c.transitionIn!!.durationUs) // half the shorter clip
        assertEquals(7 * sec, c.startUs)
        assertMainContiguous(p)
        // The first clip can't have one.
        val first = TimelineEdit.setTransition(p0, p0.main.clips[0].id, Transition())
        assertEquals(null, first.main.clips[0].transitionIn)
    }

    @Test
    fun reorderDropsTransitionAndRelayouts() {
        var p = TimelineEdit.setTransitionAll(project(), Transition(durationUs = sec / 2))
        p = TimelineEdit.reorderMain(p, 2, 0)
        assertEquals("i1", p.main.clips[0].mediaId)
        assertEquals(null, p.main.clips[0].transitionIn)
        assertMainContiguous(p)
    }

    @Test
    fun overlaysGoToNewTrackWhenBusy() {
        var p = project()
        val (p1, _) = TimelineEdit.addText(p, 1 * sec)
        val (p2, _) = TimelineEdit.addText(p1, 2 * sec) // overlaps the first
        assertEquals(2, p2.tracks.count { it.kind == TrackKind.TEXT })
        val (p3, _) = TimelineEdit.addText(p2, 10 * sec) // fits on the first text track
        assertEquals(2, p3.tracks.count { it.kind == TrackKind.TEXT })
        // Moving the second onto the first track's free time.
        val second = p3.tracks.filter { it.kind == TrackKind.TEXT }[1].clips[0]
        val firstTrack = p3.tracks.first { it.kind == TrackKind.TEXT }
        val (p4, tid) = TimelineEdit.moveOverlay(p3, second.id, 5 * sec, firstTrack.id)
        assertEquals(firstTrack.id, tid)
        assertEquals(1, p4.tracks.count { it.kind == TrackKind.TEXT }) // the emptied track goes
        p = p4
        assertTrue(p.tracks.first { it.kind == TrackKind.TEXT }.clips.zipWithNext().all { (a, b) -> a.endUs <= b.startUs })
    }

    @Test
    fun freezeFrameInsertsHold() {
        val p0 = project()
        val (p, holdId) = TimelineEdit.freezeFrame(p0, p0.main.clips[0].id, 4 * sec, 2 * sec)
        val hold = p.clipById(holdId!!)!!
        assertTrue(hold.freeze)
        assertEquals(4 * sec, hold.sourceInUs)
        assertEquals(4 * sec, hold.startUs)
        assertEquals(21 * sec, p.durationUs)
        assertEquals(5, p.main.clips.size)
        assertMainContiguous(p)
    }

    @Test
    fun detachAudioMutesAndPlaces() {
        val p0 = project()
        val id = p0.main.clips[0].id
        val (p, aid) = TimelineEdit.detachAudio(p0, id)
        assertTrue(p.clipById(id)!!.audio.muted)
        val a = p.clipById(aid!!)!!
        assertEquals(ClipKind.AUDIO, a.kind)
        assertEquals(TrackKind.AUDIO, p.trackOf(aid)!!.kind)
        assertFalse(a.audio.muted)
    }

    @Test
    fun rippleDeleteRangesAcrossTracks() {
        var p = project()
        p = TimelineEdit.addText(p, 12 * sec).first
        p = p.copy(captions = listOf(
            Caption(startUs = 1 * sec, endUs = 2 * sec, text = "keep"),
            Caption(startUs = 3 * sec, endUs = 4 * sec, text = "gone"),
            Caption(startUs = 12 * sec, endUs = 13 * sec, text = "moved"),
        ))
        // Remove 2.5..4.5 s and 8..9 s from the first clip.
        val out = TimelineEdit.rippleDeleteRanges(p, listOf(8 * sec..9 * sec, 2_500_000L..4_500_000L))
        assertEquals(16 * sec, out.durationUs)
        val clips = out.main.clips
        assertEquals(listOf(2_500_000L, 3_500_000L, 1 * sec, 6 * sec, 3 * sec), clips.map { it.durationUs })
        assertEquals(listOf(0L, 4_500_000L, 9 * sec), clips.take(3).map { it.sourceInUs })
        assertMainContiguous(out)
        assertEquals(listOf("keep", "moved"), out.captions.map { it.text })
        assertEquals(9 * sec, out.captions[1].startUs)
        assertEquals(9 * sec, out.tracks.first { it.kind == TrackKind.TEXT }.clips[0].startUs)
    }

    @Test
    fun keyframesFollowSplit() {
        var p = project()
        val id = p.main.clips[0].id
        p = TimelineEdit.updateClip(p, id) { c ->
            c.copy(transform = c.transform.copy(opacity = AnimFloat(1f, listOf(Key(0, 0f), Key(10 * sec, 1f)))))
        }
        p = TimelineEdit.split(p, id, 5 * sec).first
        val b = p.main.clips[1]
        assertEquals(0.5f, b.transform.opacity.at(0), 1e-4f)
        assertEquals(1f, b.transform.opacity.at(5 * sec), 1e-4f)
    }

    @Test
    fun rippleCutsAnExtractedAudioClipInStepWithTheVideo() {
        // The user's case: video on the main track, its sound extracted to an audio lane, then silences removed.
        var p = TimelineEdit.addToMain(Project(), listOf(v1))
        val vid = p.main.clips[0].id
        val (p2, aid) = TimelineEdit.detachAudio(p, vid)
        p = TimelineEdit.rippleDeleteRanges(p2, listOf(2 * sec..3 * sec, 6 * sec..7 * sec))
        val audio = p.tracks.first { it.kind == TrackKind.AUDIO }.clips
        val video = p.main.clips
        // Same pieces, same source positions, same timeline positions.
        assertEquals(video.map { it.startUs }, audio.map { it.startUs })
        assertEquals(video.map { it.sourceInUs }, audio.map { it.sourceInUs })
        assertEquals(video.map { it.durationUs }, audio.map { it.durationUs })
        assertEquals(listOf(0L, 3 * sec, 7 * sec), audio.map { it.sourceInUs })
        assertEquals(8 * sec, p.durationUs)
        assertTrue(aid != null)
    }

    @Test
    fun photosAndStickersGetTheirOwnLane() {
        var p = TimelineEdit.addToMain(Project(), listOf(v1))
        p = TimelineEdit.addOverlayMedia(p, img, 0).first
        p = TimelineEdit.addOverlayMedia(p, v2, 0).first
        assertEquals(1, p.tracks.count { it.kind == TrackKind.IMAGE })
        assertEquals(1, p.tracks.count { it.kind == TrackKind.OVERLAY })
        assertEquals(ClipKind.IMAGE, p.tracks.first { it.kind == TrackKind.IMAGE }.clips[0].kind)
        // An old project with a photo on an overlay lane is migrated on load, keeping the stacking order.
        val old = p.copy(tracks = listOf(p.main, Track(kind = TrackKind.OVERLAY, clips = listOf(
            Clip(kind = ClipKind.VIDEO, mediaId = "v2", startUs = 0, durationUs = sec),
            Clip(kind = ClipKind.IMAGE, mediaId = "i1", startUs = 2 * sec, durationUs = sec)))))
        val loaded = ProjectJson.decode(ProjectJson.encode(old))
        assertEquals(listOf(TrackKind.MAIN, TrackKind.OVERLAY, TrackKind.IMAGE), loaded.tracks.map { it.kind })
    }

    @Test
    fun severalClipsMoveSplitDuplicateAndEditTogether() {
        var p = TimelineEdit.addToMain(Project(), listOf(v1))
        val (p1, t1) = TimelineEdit.addText(p, 1 * sec)
        val (p2, a1) = TimelineEdit.addOverlayMedia(p1, MediaItem(id = "a", uri = "x", kind = MediaKind.AUDIO, durationUs = 5 * sec), 2 * sec)
        p = p2
        // Move both 3 s later, keeping their 1 s spacing.
        p = TimelineEdit.shiftClips(p, setOf(t1, a1), 3 * sec)
        assertEquals(4 * sec, p.clipById(t1)!!.startUs)
        assertEquals(5 * sec, p.clipById(a1)!!.startUs)
        // Moving earlier stops the whole group at 0 (the earliest clip lands on 0).
        p = TimelineEdit.shiftClips(p, setOf(t1, a1), -10 * sec)
        assertEquals(0L, p.clipById(t1)!!.startUs)
        assertEquals(1 * sec, p.clipById(a1)!!.startUs)
        // Edit both at once.
        p = TimelineEdit.updateClips(p, setOf(t1, a1)) { it.copy(audio = it.audio.copy(muted = true)) }
        assertTrue(p.clipById(t1)!!.audio.muted && p.clipById(a1)!!.audio.muted)
        // Split everything selected under 2 s, then duplicate.
        val before = p.tracks.sumOf { it.clips.size }
        p = TimelineEdit.splitClips(p, setOf(t1, a1, p.main.clips[0].id), 2 * sec)
        assertEquals(before + 3, p.tracks.sumOf { it.clips.size })
        val (p3, copies) = TimelineEdit.duplicateClips(p, setOf(t1))
        assertEquals(1, copies.size)
        assertTrue(p3.clipById(copies.first()) != null)
    }

    @Test
    fun lockedLanesAreLeftAlone() {
        var p = TimelineEdit.addToMain(Project(), listOf(v1, v2))
        val (p1, pip) = TimelineEdit.addOverlayMedia(p, v2, 0)
        p = p1.copy(tracks = p1.tracks.map { it.copy(locked = true) })
        val mainIds = p.main.clips.map { it.id }
        assertEquals(mainIds, TimelineEdit.reorderMain(p, 1, 0).main.clips.map { it.id })
        assertEquals(p, TimelineEdit.addToMain(p, listOf(img)))
        assertEquals(null, TimelineEdit.duplicate(p, mainIds[0]).second)
        assertEquals(null, TimelineEdit.freezeFrame(p, mainIds[0], 2 * sec).second)
        assertEquals(p, TimelineEdit.setTransitionAll(p, Transition()))
        assertEquals(null, TimelineEdit.detachAudio(p, mainIds[0]).second)
        val (moved, tid) = TimelineEdit.moveOverlay(p, pip, 5 * sec)
        assertEquals(0L, moved.clipById(pip)!!.startUs)
        assertEquals(p.trackOf(pip)!!.id, tid)
        // A locked Video lane refuses ripple cuts outright (captions and layers would drift from it)...
        assertEquals(p, TimelineEdit.rippleDeleteRanges(p, listOf(1 * sec..2 * sec)))
        // ...while a locked layer lane is just left out of them.
        val mainOpen = p.copy(tracks = p.tracks.map { if (it.kind == TrackKind.MAIN) it.copy(locked = false) else it })
        val cut = TimelineEdit.rippleDeleteRanges(mainOpen, listOf(1 * sec..2 * sec))
        assertEquals(mainOpen.durationUs - sec, cut.durationUs)
        assertEquals(mainOpen.clipById(pip), cut.clipById(pip))
    }

    @Test
    fun replacingAnOverlayVideoWithAPhotoMovesItToAnImageLane() {
        var p = TimelineEdit.addToMain(Project(), listOf(v1))
        val (p1, pip) = TimelineEdit.addOverlayMedia(p, v2, 0)
        p = TimelineEdit.replaceMedia(p1, pip, img)
        assertEquals(TrackKind.IMAGE, p.trackOf(pip)!!.kind)
        assertEquals(ClipKind.IMAGE, p.clipById(pip)!!.kind)
        assertEquals(0, p.tracks.count { it.kind == TrackKind.OVERLAY })
    }

    @Test
    fun cutsNearAClipEdgeKeepTheExtractedAudioInStep() {
        // Slivers under 50 ms at a clip's edge or between two cuts are dropped from the video; the sound must lose them too.
        val p0 = TimelineEdit.addToMain(Project(), listOf(v1))
        val (p, aid) = TimelineEdit.detachAudio(p0, p0.main.clips[0].id)
        assertTrue(aid != null)
        val end = p.durationUs
        for (ranges in listOf(
            listOf(20_000L..2 * sec),
            listOf(5 * sec..end - 20_000L),
            listOf(2 * sec..3 * sec, 3_030_000L..4 * sec),
            listOf(20_000L..1 * sec, 4 * sec..5 * sec),
        )) {
            val out = TimelineEdit.rippleDeleteRanges(p, ranges)
            val audio = out.tracks.first { it.kind == TrackKind.AUDIO }.clips
            val key = { c: Clip -> Triple(c.startUs, c.durationUs, c.sourceInUs) }
            assertEquals("$ranges", out.main.clips.map(key), audio.map(key))
        }
    }

    @Test
    fun aSelectionFollowsEveryPieceOfTheClipsItCuts() {
        val p0 = TimelineEdit.addToMain(Project(), listOf(v1, v2))
        val (vid, other) = p0.main.clips.map { it.id }
        val (p, aid) = TimelineEdit.detachAudio(p0, vid)
        // Cuts at the head, twice in the middle, and one that then removes the whole first piece.
        val cuts = listOf(0L..1 * sec, 2 * sec..3 * sec, 5 * sec..6 * sec)
        val (out, ids) = TimelineEdit.rippleDeleteRanges(p, cuts, setOf(vid, aid!!))
        assertEquals(TimelineEdit.rippleDeleteRanges(p, cuts).durationUs, out.durationUs)
        val audio = out.tracks.first { it.kind == TrackKind.AUDIO }.clips.map { it.id }
        val video = out.main.clips.filter { it.mediaId == v1.id }.map { it.id }
        assertEquals(3, video.size)
        assertEquals((video + audio).toSet(), ids)
        assertFalse(other in ids)
        // A clip cut away completely is no longer in the selection; one that only lost its head keeps its id.
        val v2Start = p.clipById(other)!!.startUs
        assertEquals(emptySet<String>(), TimelineEdit.rippleDeleteRanges(p, listOf(v2Start..p.durationUs), setOf(other)).second)
        assertEquals(setOf(other), TimelineEdit.rippleDeleteRanges(p, listOf(v2Start..v2Start + sec), setOf(other)).second)
    }
}
