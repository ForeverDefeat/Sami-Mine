package dev.studios.samimine.domain.evaluation

import dev.studios.samimine.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class WorkerRecommendationsTest {
    @Test fun thresholdIsStrictlyBelowNinetyAndRequiresValidData() {
        listOf(0.0, 75.0, 89.99).forEach { assertTrue(WorkerRecommendations.belowThreshold(it)) }
        listOf(null, -1.0, 90.0, 100.0, Double.NaN, Double.POSITIVE_INFINITY).forEach {
            assertFalse(WorkerRecommendations.belowThreshold(it))
        }
    }

    @Test fun incompleteResultsDoNotTriggerEvenWithStoredMetrics() {
        val session = CognitiveTestSession("id", "worker", "Demo", "Area", "Demo", Shift.DAY,
            CognitiveTestType.FLANKER, "demo-flanker-v2", "{}", 1L, 0L,
            status = CognitiveSessionStatus.COMPLETED,
            storedMetrics = listOf(MetricResult("accuracyPercent", 80.0, "%", 10)))
        assertEquals(80.0, WorkerRecommendations.accuracy(session)!!, 0.001)
        CognitiveSessionStatus.entries.filterNot { it == CognitiveSessionStatus.COMPLETED }.forEach {
            assertNull(WorkerRecommendations.accuracy(session.copy(status = it)))
        }
        assertNull(WorkerRecommendations.accuracy(session.copy(storedMetrics = emptyList())))
    }
}
