package dev.studios.samimine.data.remote

import com.google.firebase.firestore.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dev.studios.samimine.data.local.database.SamiMineDatabase
import dev.studios.samimine.data.local.entity.BatteryConfigCache
import dev.studios.samimine.domain.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

data class TrialInstrumentRevision(val revision: Int, val definitions: List<InstrumentDefinition>)

interface TrialInstrumentRepository {
    suspend fun load(): TrialInstrumentRevision
    suspend fun publish(expectedRevision: Int, definitions: List<InstrumentDefinition>, editorUid: String): TrialInstrumentRevision
}

/** Only WELLBEING may publish. Revisions are immutable; the active pointer changes atomically. */
class FirebaseInstrumentRepository(private val db: FirebaseFirestore, private val organizationId: String) : TrialInstrumentRepository {
    private val root get() = db.collection("organizations").document(organizationId)
    private val settings get() = root.collection("questionnaireSettings").document("active")
    private val gson = Gson()
    private fun parse(json: String): List<InstrumentDefinition> = gson.fromJson<List<InstrumentDefinition>>(json,
        object : TypeToken<List<InstrumentDefinition>>() {}.type).also(TrialInstruments::validate)

    override suspend fun load(): TrialInstrumentRevision {
        val revision = settings.get(Source.SERVER).await().getLong("revision")?.toInt() ?: 0
        if (revision == 0) return TrialInstrumentRevision(0, TrialInstruments.definitions)
        val row = root.collection("questionnaireVersions").document(revision.toString()).get(Source.SERVER).await()
        check(row.getLong("revision")?.toInt() == revision && row.getString("organizationId") == organizationId)
        val definitions = parse(checkNotNull(row.getString("definitionJson")))
        check(definitions.all { it.version == "trial-${it.id.name.lowercase()}-r$revision" })
        return TrialInstrumentRevision(revision, definitions)
    }

    override suspend fun publish(expectedRevision: Int, definitions: List<InstrumentDefinition>, editorUid: String): TrialInstrumentRevision {
        require(expectedRevision >= 0)
        val next = expectedRevision + 1
        val revised = definitions.map { it.copy(version = "trial-${it.id.name.lowercase()}-r$next", authorized = false,
            trial = true, permissionReference = null, approvalReference = null) }
        TrialInstruments.validate(revised)
        val json = gson.toJson(revised)
        require(json.length <= 100000)
        db.runTransaction { tx ->
            val current = tx.get(settings).getLong("revision")?.toInt() ?: 0
            check(current == expectedRevision) { "Otro profesional publicó cambios. Recarga antes de publicar." }
            tx.set(root.collection("questionnaireVersions").document(next.toString()), mapOf(
                "revision" to next, "organizationId" to organizationId, "editorUid" to editorUid,
                "publishedAt" to FieldValue.serverTimestamp(), "trial" to true, "definitionJson" to json))
            tx.set(settings, mapOf("revision" to next))
        }.await()
        return TrialInstrumentRevision(next, revised)
    }

    suspend fun workerDefinitions(local: SamiMineDatabase, offline: Boolean): List<InstrumentDefinition> {
        val cacheKey = "questionnaires:$organizationId"
        if (!offline) {
            try {
                val value = load().definitions
                local.guided().cache(BatteryConfigCache(cacheKey, gson.toJson(value)))
                return value
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: FirebaseFirestoreException) {
                if (failure.code != FirebaseFirestoreException.Code.UNAVAILABLE) throw failure
            }
        }
        val cached = local.guided().cached(cacheKey)?.snapshot
        return if (cached != null) parse(cached) else TrialInstruments.definitions
    }
}
