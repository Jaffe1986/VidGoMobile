package com.videotbd.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.videotbd.app.editor.EditorScreen
import com.videotbd.app.ui.theme.VideoTbdTheme
import com.videotbd.core.Caption
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Project
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import com.videotbd.core.Word
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The karaoke highlight controls: the Style tab's highlight lead slider, and the word timing editor (chips, strip
 * blocks with actions, nudges, reset) going through Captions.setWordTiming. A synthetic colour-clip project with
 * one timed caption, deleted afterwards. Actions go through semantics, never touch input.
 */
@RunWith(AndroidJUnit4::class)
class WordTimingTest {
    @get:Rule
    val rule = createComposeRule()

    private lateinit var project: Project
    private var showEditor by mutableStateOf(true)
    private val store get() = VideoTbdApp.instance.store

    @Before
    fun setUp() {
        val main = Track(kind = TrackKind.MAIN, clips = listOf(
            Clip(kind = ClipKind.COLOR, startUs = 0, durationUs = 4_000_000, color = 0xFF2F6FE5.toInt()),
        ))
        val caption = Caption(
            startUs = 500_000, endUs = 1_500_000, text = "Test caption",
            words = listOf(Word("Test", 500_000, 900_000), Word("caption", 900_000, 1_500_000)),
        )
        project = Project(name = "Word timing test", tracks = listOf(main), captions = listOf(caption))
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

    private fun SemanticsNodeInteraction.customAction(label: String) {
        val actions = fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val a = actions.firstOrNull { it.label == label } ?: throw AssertionError("No action \"$label\" in ${actions.map { it.label }}")
        rule.runOnIdle { a.action() }
        rule.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertTouchAtLeast48(): SemanticsNodeInteraction {
        val r = fetchSemanticsNode().touchBoundsInRoot
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        assertTrue("touch target ${r.width} x ${r.height} px is under 48 dp ($min px)", r.width >= min && r.height >= min)
        return this
    }

    private fun hasState(s: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, s)

    /** The stored caption, as the editor saves it. */
    private fun storedCaption(): Caption {
        rule.waitForIdle()
        Thread.sleep(2_600) // autosave debounce
        return runBlocking { store.load(project.id) }!!.captions.single()
    }

    @Test
    fun highlightLeadSliderFollowsTheWordHighlight() {
        rule.onNodeWithText("Captions").click()
        rule.onNodeWithText("Style").click()
        // Off until the word highlight is on.
        node("Highlight lead").performScrollTo().assertIsNotEnabled().assert(hasState("200 milliseconds"))
        rule.onNode(hasText("Word highlight") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).click()
        node("Highlight lead").assertIsEnabled()
        node("Highlight lead").performSemanticsAction(SemanticsActions.SetProgress) { it(350f) }
        rule.waitForIdle()
        node("Highlight lead").assert(hasState("350 milliseconds"))
        // In 10 ms steps.
        node("Highlight lead").performSemanticsAction(SemanticsActions.SetProgress) { it(123f) }
        rule.waitForIdle()
        node("Highlight lead").assert(hasState("120 milliseconds"))
        node("Undo").assertIsEnabled()
    }

    @Test
    fun wordTimingEditorSetsAndResetsWordTimes() {
        rule.onNodeWithText("Captions").click()
        rule.onNode(hasClickAction() and hasContentDescription("Caption 1, 0.5 seconds to 1.5 seconds", substring = true)).click()
        node("Word timing for caption 1").assertTouchAtLeast48().click()
        rule.onNodeWithText("Tap a word to fine-tune when it highlights", substring = true).assertExists()

        // Chips: one per word, selectable, 48 dp.
        node("Word 1, Test").assertTouchAtLeast48().click()
        node("Word 1, Test").assertIsSelected()
        node("Word 1 timing, Test, 0.50 to 0.90 seconds").assertIsSelected()
        node("Start 0.50 seconds").assertExists()
        node("End 0.90 seconds").assertExists()

        // A strip action: the end 0.05 s earlier. The word becomes "set by hand".
        node("Word 1 timing, Test, 0.50 to 0.90 seconds").customAction("End earlier 0.05 seconds")
        node("Word 1 timing, Test, 0.50 to 0.85 seconds, set by hand").assertExists()
        node("Word 1, Test, set by hand").assertExists()
        node("Undo").assertIsEnabled()

        // The nudge buttons.
        node("Start later by 0.05 seconds").assertTouchAtLeast48().click()
        node("Word 1 timing, Test, 0.55 to 0.85 seconds, set by hand").assertExists()
        node("End later by 0.05 seconds").click()
        node("Word 1 timing, Test, 0.55 to 0.90 seconds, set by hand").assertExists()

        // The second word, set from its block.
        node("Word 2 timing, caption, 0.90 to 1.50 seconds").customAction("Start later 0.05 seconds")
        node("Word 2 timing, caption, 0.95 to 1.50 seconds, set by hand").assertExists()

        val saved = storedCaption()
        assertEquals(550_000L, saved.words[0].startUs)
        assertEquals(900_000L, saved.words[0].endUs)
        assertTrue(saved.words[0].manual)
        assertEquals(950_000L, saved.words[1].startUs)
        assertTrue(saved.words[1].manual)

        // Reset: back to the automatic timing from before the first hand edit (core keeps it), not where the
        // hand edits left the words.
        rule.onNodeWithText("Reset timing").click()
        node("Word 1 timing, Test, 0.50 to 0.90 seconds").assertExists()
        node("Word 2 timing, caption, 0.90 to 1.50 seconds").assertExists()
        node("Word 1, Test").assertExists()
        assertTrue(storedCaption().words.none { it.manual })

        node("Back to captions").assertTouchAtLeast48().click()
        node("Word timing for caption 1").assertExists()
    }

    @Test
    fun playheadButtonsUseThePlayhead() {
        rule.onNodeWithText("Captions").click()
        rule.onNode(hasClickAction() and hasContentDescription("Caption 1, 0.5 seconds to 1.5 seconds", substring = true)).click()
        node("Word timing for caption 1").click()
        // Selecting word 2 seeks to its start less the 200 ms lead: 0.70 s.
        node("Word 2, caption").click()
        rule.onNodeWithText("End at playhead").click()
        // Its end can't come before its start: the start moves back to keep a minimum length.
        node("Word 1 timing, Test, 0.50 to 0.66 seconds").assertExists()
        node("Word 2 timing, caption, 0.66 to 0.70 seconds, set by hand").assertExists()
        rule.onNodeWithText("Start at playhead").click()
        node("Word 2 timing, caption, 0.70 to 0.74 seconds, set by hand").assertExists()
    }
}
