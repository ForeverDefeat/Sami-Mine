package dev.studios.samimine.domain.evaluation

import dev.studios.samimine.domain.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

class PreventiveThresholdsTest {
    @Test fun readsStoredMetricsWithoutTurningMissingValuesIntoZero() {
        assertEquals(mapOf("reaction" to 600.0, "missing" to null), storedNumericMetrics("""{"storedMetrics":[{"key":"reaction","value":600},{"key":"missing","value":null}]}"""))
        assertEquals(mapOf("accuracy" to 75.0), storedNumericMetrics("""{"metrics":{"values":{"accuracy":75}}}"""))
        assertEquals(mapOf("total" to 12.0), storedNumericMetrics("""{"total":12}"""))
        assertEquals(emptyMap<String, Double?>(), storedNumericMetrics("invalid"))
    }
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
