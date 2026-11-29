package dev.studios.samimine.domain.model

enum class UserRole(val label: String) { WORKER("Trabajador"), WELLBEING("Personal de bienestar"), ADMIN("Administrador") }

data class UserProfile(
    val uid: String, val name: String, val organizationId: String, val role: UserRole,
    val active: Boolean, val area: String = "", val employment: String = "",
    val wellbeingUid: String? = null,
    val wellbeingUids: List<String>? = null,
    val revision: Long = 0,
    val shift: String = "",
) {
    // An explicit empty list revokes access, even if a legacy field remains.
    val responsibleUids: List<String> get() = wellbeingUids ?: listOfNotNull(wellbeingUid)
    fun worker() = Worker(uid, name, area, employment)
}

data class UserSession(val profile: UserProfile, val offline: Boolean = false)
