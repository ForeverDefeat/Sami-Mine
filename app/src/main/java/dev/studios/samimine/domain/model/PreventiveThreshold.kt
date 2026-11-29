package dev.studios.samimine.domain.model

enum class ThresholdOperator(val label: String) { ABOVE("Mayor que"), AT_OR_ABOVE("Mayor o igual que"), BELOW("Menor que"), AT_OR_BELOW("Menor o igual que") }

data class ThresholdRule(val metricKey: String, val operator: ThresholdOperator, val value: Double) {
    fun matches(observed: Double): Boolean = when (operator) {
        ThresholdOperator.ABOVE -> observed > value
        ThresholdOperator.AT_OR_ABOVE -> observed >= value
        ThresholdOperator.BELOW -> observed < value
        ThresholdOperator.AT_OR_BELOW -> observed <= value
    }
}

data class ThresholdConfiguration(val version: Int, val organizationId: String, val editorUid: String,
    val updatedAtMillis: Long, val rules: List<ThresholdRule>)

data class PreventiveAlert(val workerUid: String, val runId: String, val organizationId: String,
    val metricKey: String, val observedValue: Double, val operator: ThresholdOperator,
    val thresholdValue: Double, val thresholdVersion: Int, val createdBy: String, val createdAtMillis: Long)

object PreventiveThresholds {
    /** Only completed results with a finite, present metric can trigger an alert. */
    fun evaluate(metrics: Map<String, Double?>, rules: List<ThresholdRule>): List<Pair<ThresholdRule, Double>> =
        rules.mapNotNull { rule -> metrics[rule.metricKey]?.takeIf { it.isFinite() && rule.matches(it) }?.let { rule to it } }
}
