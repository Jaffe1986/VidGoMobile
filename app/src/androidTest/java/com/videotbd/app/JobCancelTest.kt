package com.videotbd.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.app.work.JobService
import com.videotbd.app.work.JobState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression (user report): Cancel on a running job left it "running" forever, so no other job could start in
 * any project until the app's data was cleared.
 */
@RunWith(AndroidJUnit4::class)
class JobCancelTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun waitUntil(ms: Long, cond: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) { if (cond()) return true; Thread.sleep(50) }
        return cond()
    }

    @Test
    fun cancelFreesTheJobSlot() {
        // A long job that stops when progress says so, as VidGO's AI jobs do (silence detection).
        val id = JobService.start(ctx, "Test job", "speech") { pr ->
            var i = 0
            while (pr.report((i++ % 100) / 100f)) Thread.sleep(20)
            null
        }
        assertNotNull("the job should start", id)
        assertTrue(waitUntil(5_000) { (JobService.state.value as? JobState.Running)?.progress ?: 0f > 0f })
        JobService.cancel(ctx)
        assertTrue("cancel must end the job", waitUntil(5_000) { JobService.state.value is JobState.Cancelled })
        assertFalse("no longer busy", JobService.busy)
        JobService.consume(id!!)
        // And the next job can run to completion.
        val next = JobService.start(ctx, "Next job", "speech") { _ -> 42 }
        assertNotNull("a new job must be able to start after a cancel", next)
        assertTrue(waitUntil(5_000) { (JobService.state.value as? JobState.Done)?.id == next })
        JobService.consume(next!!)
    }

    @Test
    fun cancelWorksWhenTheJobIgnoresProgress() {
        // A job that suspends (cancellable): coroutine cancellation alone must still end it.
        val id = JobService.start(ctx, "Stubborn job", "speech") { pr ->
            while (true) { kotlinx.coroutines.delay(20); pr.report(0.5f) }
        }
        assertNotNull(id)
        assertTrue(waitUntil(5_000) { JobService.state.value is JobState.Running })
        Thread.sleep(200)
        JobService.cancel(ctx)
        assertTrue("cancel must end the job", waitUntil(5_000) { JobService.state.value is JobState.Cancelled })
        assertFalse(JobService.busy)
        JobService.consume(id!!)
    }
}
