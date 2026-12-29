package com.videotbd.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.videotbd.app.editor.EditorScreen
import com.videotbd.app.ui.theme.VideoTbdTheme
import com.videotbd.core.Caption
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Project
import com.videotbd.core.TextStyle
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lane labels and multi-select on the timeline: picking several clips, deleting them in one undo step (the
 * selection comes back with undo), and a batch edit that changes every selected clip. A synthetic project of
 * colour, photo and text clips (no media files), deleted afterwards. Driven through semantics.
 */
@RunWith(AndroidJUnit4::class)
class MultiSelectTest {
    @get:Rule
    val rule = createComposeRule()

    private lateinit var project: Project
    private var showEditor by mutableStateOf(true)
    private val store get() = VideoTbdApp.instance.store
    private val overlayA = Clip(kind = ClipKind.COLOR, startUs = 500_000, durationUs = 2_000_000, color = 0xFF2F6FE5.toInt())
    private val overlayB = Clip(kind = ClipKind.COLOR, startUs = 3_000_000, durationUs = 2_000_000, color = 0xFFE5534B.toInt())

    @Before
    fun setUp() {
        val main = Track(kind = TrackKind.MAIN, clips = listOf(
            Clip(kind = ClipKind.COLOR, startUs = 0, durationUs = 2_000_000, color = 0xFFE5534B.toInt()),
            Clip(kind = ClipKind.COLOR, startUs = 2_000_000, durationUs = 2_000_000, color = 0xFF2FB5A3.toInt()),
            Clip(kind = ClipKind.COLOR, startUs = 4_000_000, durationUs = 2_000_000, color = 0xFF2F6FE5.toInt()),
        ))
        val overlay = Track(kind = TrackKind.OVERLAY, clips = listOf(overlayA, overlayB))
        val image = Track(kind = TrackKind.IMAGE, clips = listOf(Clip(kind = ClipKind.IMAGE, startUs = 2_000_000, durationUs = 1_000_000)))
        val text = Track(kind = TrackKind.TEXT, clips = listOf(Clip(kind = ClipKind.TEXT, startUs = 1_000_000, durationUs = 2_000_000, text = TextStyle(text = "Hello"))))
        val text2 = Track(kind = TrackKind.TEXT, clips = listOf(Clip(kind = ClipKind.TEXT, startUs = 2_000_000, durationUs = 2_000_000, text = TextStyle(text = "Over"))))
        project = Project(name = "Multi test", tracks = listOf(main, overlay, image, text, text2), captions = listOf(Caption(startUs = 0, endUs = 1_000_000, text = "Cap")))
        runBlocking { store.save(project) }
        rule.setContent { VideoTbdTheme { if (showEditor) EditorScreen(projectId = project.id, onBack = {}) } }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Play").fetchSemanticsNodes().isNotEmpty() }
    }

    @After
    fun tearDown() {
        showEditor = false
        rule.waitForIdle()
        Thread.sleep(1_000)
        runBlocking { store.delete(project.id) }
    }

    private fun node(desc: String) = rule.onNodeWithContentDescription(desc)
    private fun SemanticsNodeInteraction.click() = performSemanticsAction(SemanticsActions.OnClick).also { rule.waitForIdle() }
    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    // Unselected clips carry no selected state at all (TalkBack doesn't say "not selected" on every clip).
    private fun SemanticsNodeInteraction.assertNotSelected() = assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
    private fun top(desc: String) = node(desc).fetchSemanticsNode().boundsInRoot.top

    private val clip1 = "Colour clip 1, 0 seconds to 2 seconds"
    private val clip2 = "Colour clip 2, 2 seconds to 4 seconds"
    private val text1 = "Text clip 1, 1 second to 3 seconds, \"Hello\""

    @Test
    fun lanesHaveLabelsByTypeInOrder() {
        for (l in listOf("Video lane", "Image lane", "Overlay lane", "Text lane", "Text 2 lane", "Captions lane")) {
            node(l).assert(isHeading).assertHasClickAction()
        }
        // Top to bottom: Video, Image, Overlay, Text (then Text 2 and Captions, scrolled below).
        val tops = listOf("Video lane", "Image lane", "Overlay lane", "Text lane").map { top(it) }
        assertTrue("lane labels out of order: $tops", tops.zipWithNext().all { (a, b) -> a < b })
        // The photo layer is on its own Image lane (not announced as an overlay).
        node("Photo clip 1, 2 seconds to 3 seconds")
    }

    @Test
    fun multiSelectTogglesDeletesAndUndoes() {
        val select = node("Select several clips")
        select.assertIsOff()
        select.click()
        node("Select several clips").assertIsOn()
        rule.onNodeWithText("Tap clips").assertExists()

        node(clip1).click()
        node(text1).click()
        node(clip1).assertIsSelected()
        node(text1).assertIsSelected()
        node(clip2).assertNotSelected()
        rule.onNodeWithText("2 selected").assertExists()

        // Toggle: a second tap takes a clip out.
        node(clip2).click()
        rule.onNodeWithText("3 selected").assertExists()
        node(clip2).click()
        node(clip2).assertNotSelected()
        rule.onNodeWithText("2 selected").assertExists()

        // Delete both at once: one undo step.
        rule.onNode(hasText("Delete")).click()
        rule.onAllNodes(hasContentDescription("Text clip", substring = true) and hasContentDescription("Hello", substring = true)).assertCountEquals(0)
        // The main line closed up: the old clip 2 is now first.
        node("Colour clip 1, 0 seconds to 2 seconds")
        rule.onAllNodes(hasContentDescription("Colour clip 3", substring = true)).assertCountEquals(0)
        rule.onNodeWithText("Tap clips").assertExists()

        node("Undo").click()
        node(text1).assertIsSelected()
        node(clip1).assertIsSelected()
        node("Colour clip 3, 4 seconds to 6 seconds")
        rule.onNodeWithText("2 selected").assertExists()

        rule.onNodeWithText("Done").click()
        node("Select several clips").assertIsOff()
        node(clip1).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
    }

    @Test
    fun batchEditChangesEverySelectedClipInOneUndoStep() {
        node("Select several clips").click()
        // A main clip and an overlay clip: Blend suits only layers.
        node("Colour clip 2, 2 seconds to 4 seconds").click()
        node("Colour clip 2, 3 seconds to 5 seconds").click()
        rule.onNodeWithText("2 selected").assertExists()
        rule.onNodeWithText("Edit").click()
        rule.onNodeWithText("Blend").click()
        rule.onNodeWithText("Editing 1 of 2 selected clips").assertExists()
        node("Done").click() // the panel's
        rule.onNodeWithText("Done").click() // multi-select mode's

        // Two overlay clips: one drag of the slider changes both, and one undo puts both back.
        node("Select several clips").click()
        node("Colour clip 1, 0.5 seconds to 2.5 seconds").click()
        node("Colour clip 2, 3 seconds to 5 seconds").click()
        rule.onNodeWithText("Edit").click()
        rule.onNodeWithText("Blend").click()
        rule.onNodeWithText("Editing 2 clips").assertExists()
        node("Opacity").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        rule.waitForIdle()
        assertEquals(listOf(0.4f, 0.4f), opacities())
        node("Done").click()
        node("Undo").click()
        assertEquals(listOf(1f, 1f), opacities())
    }

    /** Opacity of the two overlay clips, from the saved project (autosave runs 2 s after an edit). */
    private fun opacities(): List<Float> {
        Thread.sleep(2_600)
        val p = runBlocking { store.load(project.id) }!!
        return listOf(overlayA.id, overlayB.id).map { id -> p.clipById(id)!!.transform.opacity.value }
    }
}
