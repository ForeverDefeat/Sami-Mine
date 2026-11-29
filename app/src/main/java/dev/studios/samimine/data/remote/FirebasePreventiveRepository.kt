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

    private val api get() = ManagementApi(com.google.firebase.auth.FirebaseAuth.getInstance(db.app))
    suspend fun saveAlert(alert: PreventiveAlert) {
        // The server recomputes alerts from stored results; clients cannot forge measured values.
        api.call("alerts.ensure", mapOf("workerUid" to alert.workerUid, "runId" to alert.runId))
    }
    suspend fun alertExists(workerUid: String, runId: String): Boolean = alerts(workerUid, runId).isNotEmpty()
    suspend fun alerts(workerUid: String, runId: String): List<PreventiveAlert> =
        api.call("alerts.list", mapOf("workerUid" to workerUid, "runId" to runId)).getAsJsonArray("alerts").map {
            com.google.gson.Gson().fromJson(it, PreventiveAlert::class.java)
        }
}
