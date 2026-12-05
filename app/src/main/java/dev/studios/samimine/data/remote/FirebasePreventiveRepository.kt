package dev.studios.samimine.data.remote

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import dev.studios.samimine.domain.model.*
import kotlinx.coroutines.tasks.await

class FirebasePreventiveRepository(private val db: FirebaseFirestore, private val organizationId: String) {
    private val org get() = db.collection("organizations").document(organizationId)

    suspend fun load(): ThresholdConfiguration {
        val active = org.collection("thresholdSettings").document("active").get(Source.SERVER).await()
        val version = active.getLong("version")?.toInt() ?: 0
        if (version == 0) return ThresholdConfiguration(0, organizationId, "", 0, emptyList())
        val doc = org.collection("thresholdVersions").document(version.toString()).get(Source.SERVER).await()
        val rules = doc.get("rules") as? List<Map<String, Any>> ?: emptyList()
        return ThresholdConfiguration(version, organizationId, doc.getString("editorUid") ?: "",
            doc.getLong("updatedAtMillis") ?: 0, rules.mapNotNull { row ->
                runCatching { ThresholdRule(row.getValue("metricKey") as String,
                    ThresholdOperator.valueOf(row.getValue("operator") as String), (row.getValue("value") as Number).toDouble()) }.getOrNull()
            })
    }

    suspend fun publish(editorUid: String, rules: List<ThresholdRule>): Int {
        require(rules.size <= 30 && rules.map { it.metricKey }.distinct().size == rules.size)
        rules.forEach { require(it.metricKey.matches(Regex("[A-Za-z][A-Za-z0-9]{0,63}")) && it.value.isFinite()) }
        val settings = org.collection("thresholdSettings").document("active")
        return db.runTransaction { tx ->
            val current = tx.get(settings).getLong("version")?.toInt() ?: 0
            val next = current + 1
            val version = org.collection("thresholdVersions").document(next.toString())
            tx.set(version, mapOf("organizationId" to organizationId, "version" to next, "editorUid" to editorUid,
                "updatedAtMillis" to System.currentTimeMillis(), "rules" to rules.map { mapOf("metricKey" to it.metricKey,
                    "operator" to it.operator.name, "value" to it.value) }))
            tx.set(settings, mapOf("version" to next))
            next
        }.await()
    }

    /** Derived from stored results and current thresholds; never persisted by clients. */
    suspend fun alerts(workerUid: String, runId: String): List<PreventiveAlert> {
        val row = db.collection("users").document(workerUid).collection("results").document(runId).get(Source.SERVER).await()
        if (row.getBoolean("complete") != true || row.getString("status") != "COMPLETED") return emptyList()
        check(row.getString("organizationId") == organizationId)
        val configuration = load()
        val uid = checkNotNull(com.google.firebase.auth.FirebaseAuth.getInstance(db.app).currentUser?.uid)
        return PreventiveThresholds.evaluate(storedNumericMetrics(row.getString("summaryJson")), configuration.rules).map { (rule, value) ->
            PreventiveAlert(workerUid, runId, organizationId, rule.metricKey, value, rule.operator,
                rule.value, configuration.version, uid, System.currentTimeMillis())
        }
    }
}
