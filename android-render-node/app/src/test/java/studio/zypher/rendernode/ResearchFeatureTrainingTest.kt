package studio.zypher.rendernode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResearchFeatureTrainingTest {
    @Test
    fun existingFeatureLearnerUpdatesResearchParametersAndReloadsCheckpoint() {
        val directory = TemporaryFolder().apply { create() }.newFolder("research-model")
        val learner = OnDeviceImageTrainingEngine(
            directory,
            checkpointName = "research-feature-reconstruction-v001.bin",
            modelName = "zypher-research-feature-reconstruction-v001",
            trainingScope = "test-only existing feature learner"
        )
        val before = learner.captureParameterSnapshot()
        val initialSteps = learner.totalTrainingSteps
        val features = FloatArray(64) { index ->
            when (index % 4) {
                0 -> 0.8f
                1 -> 0.35f
                2 -> -0.2f
                else -> 0.05f
            }
        }

        val report = learner.trainFeatures(features, epochs = 4)

        assertEquals(initialSteps + 4L, learner.totalTrainingSteps)
        assertTrue("At least one real model parameter must change", learner.changedParametersSince(before) > 0)
        assertTrue("Training report must count changed parameters", report.changedParameters > 0)
        assertTrue("Gradients must remain finite", report.gradientFinite)
        assertTrue("The checkpoint must reload with identical weights", report.checkpointReloadVerified)
        assertEquals(report.checkpointSha256, report.reloadedSha256)
        assertEquals(4L, report.trainingSteps)
        assertTrue("The reconstruction loss should decrease", report.lossAfter < report.lossBefore)
    }
}
