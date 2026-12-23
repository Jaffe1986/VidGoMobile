package com.videotbd.app

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The editor's accessibility semantics, checked without TalkBack: labels, roles, states, touch targets and the
 * custom actions of the timeline, the playhead and the preview's selection box. Uses a synthetic project of
 * colour and text clips (no media files), deleted afterwards. Actions go through semantics, never touch input.
 */
@RunWith(AndroidJUnit4::class)
class A11yEditorTest {
    @get:Rule
    val rule = createComposeRule()

    private lateinit var project: Project
    private var showEditor by mutableStateOf(true)
    private val store get() = VideoTbdApp.instance.store

    @Before
    fun setUp() {
        val main = Track(kind = TrackKind.MAIN, clips = listOf(
            Clip(kind = ClipKind.COLOR, startUs = 0, durationUs = 1_000_000, color = 0xFFE5534B.toInt()),
            Clip(kind = ClipKind.COLOR, startUs = 1_000_000, durationUs = 2_000_000, color = 0xFF2FB5A3.toInt()),
            Clip(kind = ClipKind.COLOR, startUs = 3_000_000, durationUs = 3_000_000, color = 0xFF2F6FE5.toInt()),
        ))
        val text = Track(kind = TrackKind.TEXT, clips = listOf(
            Clip(kind = ClipKind.TEXT, startUs = 1_000_000, durationUs = 2_000_000, text = TextStyle(text = "Hello")),
        ))
        project = Project(name = "A11y test", tracks = listOf(main, text), captions = listOf(Caption(startUs = 500_000, endUs = 1_500_000, text = "Test caption")))
        runBlocking { store.save(project) }
        rule.setContent { VideoTbdTheme { if (showEditor) EditorScreen(projectId = project.id, onBack = {}) } }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Play").fetchSemanticsNodes().isNotEmpty() }
    }

    @After
    fun tearDown() {
        // Leave the editor first: it saves when it goes (asynchronously), which would bring the file back.
        showEditor = false
        rule.waitForIdle()
        Thread.sleep(1_000)
        runBlocking { store.delete(project.id) }
    }

    private fun node(desc: String) = rule.onNodeWithContentDescription(desc)

    private fun SemanticsNodeInteraction.customAction(label: String) {
        val actions = fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val a = actions.firstOrNull { it.label == label } ?: throw AssertionError("No action \"$label\" in ${actions.map { it.label }}")
        rule.runOnIdle { a.action() }
        rule.waitForIdle()
    }

    private fun SemanticsNodeInteraction.click() = performSemanticsAction(SemanticsActions.OnClick).also { rule.waitForIdle() }

    private fun SemanticsNodeInteraction.assertTouchAtLeast48(): SemanticsNodeInteraction {
        val r = fetchSemanticsNode().touchBoundsInRoot
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        assertTrue("touch target ${r.width} x ${r.height} px is under 48 dp ($min px)", r.width >= min && r.height >= min)
        return this
    }

    private fun hasState(s: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, s)
    private val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @Test
    fun transportAndTopBarAreLabelledAndLargeEnough() {
        node("Play").assertHasClickAction().assert(isButton).assertTouchAtLeast48()
        node("Back").assertHasClickAction().assertTouchAtLeast48()
        node("Undo").assertIsNotEnabled().assertTouchAtLeast48()
        node("Redo").assertIsNotEnabled()
        node("Full screen").assertHasClickAction().assertTouchAtLeast48()
        node("Add keyframe").assertIsNotEnabled() // no clip selected
        rule.onNodeWithText("Export").assertHasClickAction().assertTouchAtLeast48()
        rule.onNode(hasText("A11y test") and hasClickAction()).assertTouchAtLeast48()
    }

    @Test
    fun toolbarLabelsAreReadOnce() {
        // The icon is decorative: the label is the only text, on one clickable node.
        for (label in listOf("Edit", "Audio", "Text", "Captions", "Canvas")) {
            rule.onAllNodesWithText(label).assertCountEquals(1)
            rule.onNodeWithText(label).assertHasClickAction().assert(isButton)
        }
        // The first items are on screen (the rest scroll): 68 x 64 dp targets.
        for (label in listOf("Edit", "Audio", "Text")) rule.onNodeWithText(label).assertTouchAtLeast48()
        rule.onAllNodesWithContentDescription("AI tools").assertCountEquals(0)
    }

    @Test
    fun timelineClipsAreSemanticNodesWithActions() {
        val clip2 = node("Colour clip 2, 1 second to 3 seconds")
        // Unselected clips carry no state (no "not selected" on every clip); the selected one says so.
        clip2.assert(isButton).assertHasClickAction().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        val labels = clip2.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        for (l in listOf("Split at playhead", "Delete", "Trim start +0.1 seconds", "Trim start -0.1 seconds", "Trim end +0.1 seconds", "Trim end -0.1 seconds", "Move earlier", "Move later")) {
            assertTrue("missing $l in $labels", l in labels)
        }
        clip2.click()
        clip2.assertIsSelected()
        node("Undo").assertIsNotEnabled()

        node("Colour clip 2, 1 second to 3 seconds").customAction("Trim end -0.1 seconds")
        node("Colour clip 2, 1 second to 2.9 seconds").assertIsSelected()
        node("Undo").assertIsEnabled()
        node("Colour clip 2, 1 second to 2.9 seconds").customAction("Trim end +0.1 seconds")
        node("Colour clip 2, 1 second to 3 seconds")

        // Main-track reorder: clip 1 (1 s) moves after clip 2 (2 s).
        node("Colour clip 1, 0 seconds to 1 second").customAction("Move later")
        node("Colour clip 1, 0 seconds to 2 seconds")
        node("Colour clip 2, 2 seconds to 3 seconds")

        // Split at the playhead, then delete one half.
        rule.onAllNodesWithContentDescription("Playhead").onFirst().performSemanticsAction(SemanticsActions.SetProgress) { it(4.5f) }
        rule.waitForIdle()
        node("Colour clip 3, 3 seconds to 6 seconds").customAction("Split at playhead")
        node("Colour clip 4, 4.5 seconds to 6 seconds").customAction("Delete")
        rule.onAllNodes(hasContentDescription("Colour clip 4", substring = true)).assertCountEquals(0)
        node("Colour clip 3, 3 seconds to 4.5 seconds")
    }

    @Test
    fun overlayTextClipMovesAndCaptionIsANode() {
        val text = node("Text clip 1, 1 second to 3 seconds, \"Hello\"")
        text.assert(isButton)
        text.customAction("Move later 0.5 seconds")
        node("Text clip 1, 1.5 seconds to 3.5 seconds, \"Hello\"").customAction("Trim start +0.1 seconds")
        node("Text clip 1, 1.6 seconds to 3.5 seconds, \"Hello\"")
        node("Caption 1, Test caption, 0.5 seconds to 1.5 seconds").assert(isButton).click()
        node("Caption 1, Test caption, 0.5 seconds to 1.5 seconds").assertIsSelected()
        node("Add clips").assertHasClickAction()
        node("Add audio").assertHasClickAction()
        // A junction per cut.
        node("Transition between clips 1 and 2, none").assertHasClickAction()
    }

    @Test
    fun playheadIsAnAdjustableScrubber() {
        val ph = rule.onAllNodesWithContentDescription("Playhead").onFirst()
        ph.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        ph.assert(SemanticsMatcher("has a range") { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let { r: ProgressBarRangeInfo -> r.range.endInclusive == 6f } == true })
        ph.assert(hasState("0 seconds of 6 seconds"))
        ph.performSemanticsAction(SemanticsActions.SetProgress) { it(2.5f) }
        rule.waitForIdle()
        rule.onAllNodesWithContentDescription("Playhead").onFirst().assert(hasState("2.5 seconds of 6 seconds"))
        rule.onAllNodesWithContentDescription("Playhead").onFirst().customAction("Forward 1 second")
        rule.onAllNodesWithContentDescription("Playhead").onFirst().assert(hasState("3.5 seconds of 6 seconds"))
        rule.onAllNodesWithContentDescription("Playhead").onFirst().customAction("Back 5 seconds")
        rule.onAllNodesWithContentDescription("Playhead").onFirst().assert(hasState("0 seconds of 6 seconds"))
    }

    @Test
    fun previewSelectionBoxHasTransformActions() {
        rule.onAllNodesWithContentDescription("Playhead").onFirst().performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        node("Text clip 1, 1 second to 3 seconds, \"Hello\"").click()
        val box = node("Selected text layer")
        box.assert(hasState("position 50%, 50%, scale 100%, rotation 0 degrees"))
        box.customAction("Scale up 10 percent")
        node("Selected text layer").assert(hasState("position 50%, 50%, scale 110%, rotation 0 degrees"))
        node("Selected text layer").customAction("Rotate 15 degrees clockwise")
        node("Selected text layer").customAction("Nudge right")
        node("Selected text layer").assert(hasState("position 52%, 50%, scale 110%, rotation 15 degrees"))
        // The keyframe diamond now has a label for its state.
        node("Add keyframe").assertIsEnabled().assertTouchAtLeast48()
    }

    @Test
    fun panelsExposeStatesAndValues() {
        // Canvas panel: selected pill, switch row, 48 dp pills.
        rule.onNodeWithText("Canvas").click()
        rule.onNodeWithText("9:16").assertIsSelected().assertTouchAtLeast48()
        rule.onNodeWithText("16:9").assertIsNotSelected()
        val show = rule.onNode(hasText("Show captions") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState))
        show.assertIsOn().click()
        rule.onNode(hasText("Show captions") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).assertIsOff().click()
        node("Done").assertHasClickAction().assertTouchAtLeast48().click()

        // Text clip: transform sliders read "label, value unit"; bold is a toggle.
        rule.onAllNodesWithContentDescription("Playhead").onFirst().performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        node("Text clip 1, 1 second to 3 seconds, \"Hello\"").click()
        rule.onNodeWithText("Transform").click()
        node("Scale").assert(hasState("100.0%")).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        node("Rotation").assert(hasState("0.0 degrees"))
        // The panel's diamond and the transport's, both labelled.
        rule.onAllNodesWithContentDescription("Add keyframe").assertCountEquals(2)
        node("Previous keyframe").assertIsNotEnabled()
        node("Done").click()
        rule.onNodeWithText("Font").click()
        // Text starts bold: the toggle reports it, and flips.
        node("Bold").assertIsOn().click()
        node("Bold").assertIsOff()
        node("Italic").assertIsOff()
        node("Done").click()
        rule.onNodeWithText("Style").click()
        rule.onNode(hasText("Stroke") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).click()
        // Colour swatches: named, selectable, 48 dp.
        node("Red").assertHasClickAction().assertTouchAtLeast48()
    }
}
