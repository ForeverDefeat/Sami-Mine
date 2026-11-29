package dev.studios.samimine.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import com.google.gson.Gson
import dev.studios.samimine.data.local.security.LocalCipher
import java.security.GeneralSecurityException
import dev.studios.samimine.domain.model.*
import dev.studios.samimine.domain.repository.*
import kotlinx.coroutines.tasks.await

class AccessDenied : Exception("Cuenta sin acceso habilitado. Contacta al administrador.")

class FirebaseAuthRepository(private val auth: FirebaseAuth) : AuthRepository {
    override val currentUid get() = auth.currentUser?.uid
    override suspend fun signIn(email: String, password: String): String =
        checkNotNull(auth.signInWithEmailAndPassword(email.trim(), password).await().user).uid
    override fun signOut() = auth.signOut()
}

class FirebaseUserRepository(private val db: FirebaseFirestore) : UserRepository {
    override suspend fun profile(uid: String): UserProfile {
        val doc = db.collection("users").document(uid).get(Source.SERVER).await()
        return doc.toProfile().also { if (!it.active) throw AccessDenied() }
    }
    private val management get() = ManagementApi(FirebaseAuth.getInstance(db.app))
    override suspend fun workers(profile: UserProfile, after: String?): List<UserProfile> =
        management.profiles(management.call("users.list", mapOf("after" to after, "workersOnly" to true)))
    override suspend fun wellbeing(profile: UserProfile): List<UserProfile> =
        management.profiles(management.call("wellbeing.list"))
    override suspend fun updateWorker(uid: String, name: String, area: String, employment: String, active: Boolean, wellbeingUid: String?) {
        val current = db.collection("users").document(uid).get(Source.SERVER).await().toProfile()
        management.call("users.update", mapOf("uid" to uid, "name" to name, "area" to area,
            "employment" to employment, "active" to active, "role" to current.role.name,
            "shift" to current.shift, "wellbeingUids" to listOfNotNull(wellbeingUid), "revision" to current.revision,
            "operationId" to java.util.UUID.randomUUID().toString()))
    }
}

fun DocumentSnapshot.toProfile(): UserProfile {
    if (!exists()) throw AccessDenied()
    return UserProfile(id, getString("name") ?: throw AccessDenied(), getString("organizationId") ?: throw AccessDenied(),
        UserRole.valueOf(getString("role") ?: throw AccessDenied()), getBoolean("active") == true,
        getString("area") ?: "", getString("employment") ?: "", getString("wellbeingUid"),
        (get("wellbeingUids") as? List<*>)?.filterIsInstance<String>(), getLong("revision") ?: 0, getString("shift") ?: "")
}

/**
 * Only a previously verified worker profile is cached. Passwords/tokens belong to Firebase Auth.
 * The profile JSON is stored encrypted with [LocalCipher] (AES-GCM, key in Android Keystore).
 */
class WorkerSessionCache(context: Context, private val cipher: LocalCipher) {
    private val preferences = context.getSharedPreferences("verified-worker", Context.MODE_PRIVATE)
    private val gson = Gson()
    fun save(profile: UserProfile) {
        if (profile.role != UserRole.WORKER) return clear()
        val sealed = cipher.encrypt(gson.toJson(profile).toByteArray(Charsets.UTF_8))
        preferences.edit().putString(PROFILE, sealed).commit()
    }
    fun restore(uid: String): UserProfile? {
        val stored = preferences.getString(PROFILE, null) ?: return null
        // Earlier versions stored plaintext JSON: read it once and re-save it encrypted.
        val legacy = stored.startsWith("{")
        val json = if (legacy) stored else try {
            String(cipher.decrypt(stored), Charsets.UTF_8)
        } catch (error: GeneralSecurityException) {
            // Unreadable or tampered cache: discard it; the worker verifies again online.
            clear()
            return null
        }
        val cached = runCatching { gson.fromJson(json, UserProfile::class.java) }.getOrNull()
        if (legacy) cached?.let(::save) ?: clear()
        return cached?.takeIf { it.uid == uid && it.role == UserRole.WORKER && it.active }
    }
    fun clear() { preferences.edit().clear().commit() }

    private companion object { const val PROFILE = "profile" }
}

fun Context.isOnline(): Boolean {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    // Connectivity is only a hint. Auth and Source.SERVER reads are the authority, including private test networks.
    return connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

object PilotEnvironment { // Set only by the instrumented test runner; never by intents or preferences.
    var managementEmulatorHost: String? = null
    var demoTests = false
    var firebaseApp: com.google.firebase.FirebaseApp? = null
}
