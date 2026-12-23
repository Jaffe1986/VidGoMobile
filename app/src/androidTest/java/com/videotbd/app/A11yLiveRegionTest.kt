package com.videotbd.app

import android.app.NotificationManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.videotbd.app.util.Errors
import com.videotbd.app.work.JobService
import kotlinx.coroutines.delay
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Polite announcements: the snackbar and background job progress. */
@RunWith(AndroidJUnit4::class)
class A11yLiveRegionTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun SemanticsNode.politeSelfOrAncestor(): Boolean {
        var n: SemanticsNode? = this
        while (n != null) {
            if (n.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite) return true
            n = n.parent
        }
        return false
    }

    @Test
    fun snackbarIsAPoliteLiveRegion() {
        rule.runOnUiThread { Errors.toast("A11y snackbar test") }
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("A11y snackbar test"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val n = rule.onAllNodes(hasText("A11y snackbar test"), useUnmergedTree = true).fetchSemanticsNodes().first()
        assertTrue("snackbar text is not inside a polite live region", n.politeSelfOrAncestor())
    }

    @Test
    fun jobProgressIsAnnouncedPolitely() {
        val ctx = rule.activity.applicationContext
        val id = JobService.start(ctx, "A11y test job", "a11ytest") { pr ->
            pr.report(0.42f)
            delay(2_000)
            null
        }
        assertNotNull("couldn't start the test job (another job running?)", id)
        try {
            val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
            rule.waitUntil(5_000) { rule.onAllNodes(hasContentDescription("A11y test job, 40 percent") and polite, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            rule.waitUntil(10_000) { rule.onAllNodes(hasContentDescription("A11y test job finished") and polite, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            id?.let { JobService.consume(it) }
            // Leave no test notifications on the phone.
            ctx.getSystemService(NotificationManager::class.java).cancelAll()
        }
    }
}
