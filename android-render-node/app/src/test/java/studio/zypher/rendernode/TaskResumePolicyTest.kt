package studio.zypher.rendernode

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskResumePolicyTest {
    @Test
    fun freshTaskLaunchPlaysIntro() {
        assertTrue(TaskResumePolicy.shouldPlayIntro(
            hasSavedInstanceState = false,
            returningToBackgroundTask = false
        ))
    }

    @Test
    fun activityRecreationDoesNotReplayIntro() {
        assertFalse(TaskResumePolicy.shouldPlayIntro(
            hasSavedInstanceState = true,
            returningToBackgroundTask = false
        ))
    }

    @Test
    fun returningToSameBackgroundTaskDoesNotReplayIntroWithoutSavedBundle() {
        assertFalse(TaskResumePolicy.shouldPlayIntro(
            hasSavedInstanceState = false,
            returningToBackgroundTask = true
        ))
    }
}
