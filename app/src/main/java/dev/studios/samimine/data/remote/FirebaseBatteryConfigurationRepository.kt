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
    private val management get() = ManagementApi(com.google.firebase.auth.FirebaseAuth.getInstance(db.app))
    suspend fun loadDraft(): BatteryDraft = gson.fromJson(management.call("battery.get").get("draft"), BatteryDraft::class.java)
    suspend fun saveDraft(value: BatteryDraft): BatteryDraft {
        validateShape(value)
        return gson.fromJson(management.call("battery.save", mapOf("name" to value.name, "modules" to value.modules, "revision" to value.revision)).get("draft"), BatteryDraft::class.java)
    }
    suspend fun publish(value: BatteryDraft): BatteryDefinition {
        validateShape(value)
        return gson.fromJson(management.call("battery.publish", mapOf("name" to value.name, "modules" to value.modules, "revision" to value.revision)).get("definition"), BatteryDefinition::class.java).also { it.validate() }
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
