package dev.studios.samimine.data.remote

import com.google.firebase.auth.FirebaseAuth
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.studios.samimine.domain.model.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class ManagementFailure(val status: Int, message: String) : Exception(message)

/** Privileged credentials never enter the APK. Each request carries the current Firebase ID token. */
class ManagementApi(private val auth: FirebaseAuth) {
    private val gson = Gson()
    suspend fun call(action: String, fields: Map<String, Any?> = emptyMap()): JsonObject {
        if (SparkManagement.supports(action, fields)) return SparkManagement(auth).call(action, fields)
        val user = auth.currentUser ?: throw AccessDenied()
        val token = user.getIdToken(false).await().token ?: throw AccessDenied()
        val project = checkNotNull(auth.app.options.projectId)
        val base = PilotEnvironment.managementEmulatorHost?.let { "http://$it/$project/southamerica-east1/management" }
            ?: "https://southamerica-east1-$project.cloudfunctions.net/management"
        return withContext(Dispatchers.IO) {
            val connection = URL(base).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 15000; connection.readTimeout = 120000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.doOutput = true
                connection.outputStream.use { it.write(gson.toJson(fields + ("action" to action)).toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val body = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                val data = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                if (status !in 200..299) throw ManagementFailure(status, data?.get("error")?.asString
                    ?: if (status == 404) "El servicio administrativo aún no está disponible en este entorno." else "No se pudo completar la operación. Reintenta.")
                check(auth.currentUser?.uid == user.uid) { "La sesión cambió" }
                data ?: error("Respuesta del servicio no válida")
            } finally { connection.disconnect() }
        }
    }
    fun profiles(response: JsonObject): List<UserProfile> = response.getAsJsonArray("users").map { gson.fromJson(it, UserProfile::class.java) }
    fun profile(response: JsonObject): UserProfile = gson.fromJson(response.get("user"), UserProfile::class.java)
}
