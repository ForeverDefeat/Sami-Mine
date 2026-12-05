package dev.studios.samimine.data.remote

import com.google.firebase.firestore.*
import com.google.gson.Gson
import dev.studios.samimine.data.local.database.SamiMineDatabase
import dev.studios.samimine.data.local.entity.BatteryConfigCache
import dev.studios.samimine.domain.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

data class BatteryDraft(val name: String, val modules: List<String>, val revision: Long)

/** Configuration contains only module identifiers, never instrument wording or participant results. */
class FirebaseBatteryConfigurationRepository(private val db: FirebaseFirestore, val organizationId: String) {
    private val root get() = db.collection("organizations").document(organizationId)
    private val draft get() = root.collection("batteryDrafts").document("default")
    private val active get() = root.collection("batterySettings").document("active")
    private val gson = Gson()
    suspend fun loadDraft(): BatteryDraft {
        val row = draft.get(Source.SERVER).await()
        return if (row.exists()) gson.fromJson(gson.toJson(row.data), BatteryDraft::class.java)
        else BatteryDraft("Batería SamiMine", BatteryDefinition.completeOrder, 0)
    }
    suspend fun saveDraft(value: BatteryDraft): BatteryDraft {
        validateShape(value)
        return db.runTransaction { tx ->
            val old = tx.get(draft)
            val revision = old.getLong("revision") ?: 0
            val name = value.name.trim()
            if (revision == value.revision + 1 && old.getString("name") == name && old.get("modules") == value.modules)
                BatteryDraft(name, value.modules, revision)
            else {
                check(revision == value.revision) { "Otro administrador modificó el borrador. Recarga antes de guardar." }
                tx.set(draft, mapOf("name" to name, "modules" to value.modules, "revision" to revision + 1, "schemaVersion" to 1))
                BatteryDraft(name, value.modules, revision + 1)
            }
        }.await()
    }
    suspend fun publish(value: BatteryDraft): BatteryDefinition {
        validateShape(value)
        return db.runTransaction { tx ->
            val old = tx.get(draft)
            val pointer = tx.get(active)
            check(old.getLong("revision") == value.revision && old.getString("name") == value.name.trim() && old.get("modules") == value.modules) {
                "Guarda o vuelve a cargar el borrador antes de publicar."
            }
            val existing = pointer.getLong("publishedDraftRevision") == value.revision
            val version = (pointer.getLong("version") ?: 0) + if (existing) 0 else 1
            val protocols = BatteryCatalog.modules().associate { it.id to it.protocolVersion }
            val definition = BatteryDefinition("default", value.name.trim(), version.toInt(), organizationId, value.modules,
                value.modules.associateWith { checkNotNull(protocols[it]) }).also { it.validate() }
            if (!existing) {
                tx.set(root.collection("batteryVersions").document(version.toString()), mapOf("id" to definition.id,
                    "name" to definition.name, "version" to definition.version, "organizationId" to organizationId,
                    "modules" to definition.modules, "protocols" to definition.protocols, "schemaVersion" to 1))
                tx.set(active, mapOf("version" to version, "publishedDraftRevision" to value.revision))
            }
            definition
        }.await()
    }
    suspend fun download(): BatteryDefinition? {
        val version = active.get(Source.SERVER).await().getLong("version") ?: return null
        val row = root.collection("batteryVersions").document(version.toString()).get(Source.SERVER).await()
        check(row.exists()) { "No se encuentra la versión publicada" }
        val result = gson.fromJson(gson.toJson(row.data), BatteryDefinition::class.java)
        check(result.organizationId == organizationId && result.version.toLong() == version)
        result.validate()
        return result
    }
    suspend fun workerDefinition(local: SamiMineDatabase, offline: Boolean): Pair<BatteryDefinition?, String?> {
        if (!offline) {
            try {
                val definition = download()
                if (definition == null) {
                    // Replace a previously cached active configuration with an explicit empty marker.
                    local.guided().cache(BatteryConfigCache(organizationId, "null"))
                    return null to "El administrador todavía no ha publicado una batería."
                }
                local.guided().cache(BatteryConfigCache(organizationId, gson.toJson(definition)))
                return definition to null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: IllegalArgumentException) { return null to "La batería requiere módulos o protocolos de otra versión. Actualiza la aplicación." }
            catch (_: Exception) { /* On network failure use only an already validated, organization-specific cache. */ }
        }
        val cached = local.guided().cached(organizationId)?.snapshot
        val definition = cached?.let { gson.fromJson(it, BatteryDefinition::class.java) }
        definition?.validate()
        return definition to if (definition == null) "Conéctate para descargar una batería publicada por administración."
            else "Usando la última batería descargada. Los nuevos cambios se obtendrán al actualizar con conexión."
    }
    private fun validateShape(value: BatteryDraft) {
        require(value.name.trim().length in 1..100 && value.revision >= 0)
        require(value.modules.size in 1..8 && value.modules.distinct().size == value.modules.size)
        require(value.modules.all { id -> BatteryCatalog.modules().any { it.id == id } })
    }
}
