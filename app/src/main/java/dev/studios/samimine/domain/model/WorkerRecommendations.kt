package dev.studios.samimine.domain.model

/** UI suggestion only; does not change the recorded result or classify fitness for work. */
object WorkerRecommendations {
    fun belowThreshold(percentage: Double?): Boolean =
        percentage != null && percentage.isFinite() && percentage >= 0.0 && percentage < 90.0

    fun accuracy(session: CognitiveTestSession): Double? {
        if (session.status != CognitiveSessionStatus.COMPLETED) return null
        if (session.type in setOf(CognitiveTestType.FLANKER, CognitiveTestType.VISUAL_SEARCH, CognitiveTestType.DSST)) {
            return session.metrics?.values?.get("accuracyPercent")
        }
        val rows = session.trials.filterNot { it.isPractice }
        if (rows.isEmpty()) return null
        val correctOutcomes = when (session.type) {
            CognitiveTestType.GO_NO_GO -> setOf("GO_HIT", "NO_GO_CORRECT_REJECTION")
            else -> setOf("NBACK_HIT", "CORRECT_REJECTION")
        }
        return 100.0 * rows.count { it.outcomeCode in correctOutcomes } / rows.size
    }
}
