package dev.studios.samimine.domain.evaluation

import dev.studios.samimine.domain.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

class PreventiveThresholdsTest {
    @Test fun evaluatesOnlyPresentFiniteMetricsAndHonorsOperator() {
        val rules = listOf(
            ThresholdRule("reaction", ThresholdOperator.AT_OR_ABOVE, 500.0),
            ThresholdRule("accuracy", ThresholdOperator.BELOW, 80.0),
            ThresholdRule("missing", ThresholdOperator.ABOVE, 1.0),
            ThresholdRule("invalid", ThresholdOperator.ABOVE, 0.0),
        )
        val found = PreventiveThresholds.evaluate(mapOf("reaction" to 500.0, "accuracy" to 85.0, "invalid" to Double.NaN), rules)
        assertEquals(listOf("reaction"), found.map { it.first.metricKey })
        assertEquals(500.0, found.single().second, 0.0)
    }
}
