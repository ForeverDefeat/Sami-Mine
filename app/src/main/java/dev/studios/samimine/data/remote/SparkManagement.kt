package dev.studios.samimine.data.remote

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.tasks.await

/** Spark operations are authorized by Firestore rules, including each paged read. */
class SparkManagement(private val auth: FirebaseAuth) {
    private val db = FirebaseFirestore.getInstance(auth.app)
    private val gson = Gson()
    companion object {
        fun supports(action: String, fields: Map<String, Any?>) = action in setOf("runs.list", "runs.detail", "followups.list", "followups.add", "wellbeing.list") ||
            (action == "users.list" && fields["workersOnly"] == true)
    }
    suspend fun call(action: String, fields: Map<String, Any?>): JsonObject {
        val uid = checkNotNull(auth.currentUser?.uid)
        val actor = db.collection("users").document(uid).get(Source.SERVER).await().toProfile()
        check(actor.active)
        fun json(value: Any): JsonObject = gson.toJsonTree(value).asJsonObject
        if (action == "wellbeing.list") {
            val rows = db.collection("users").whereEqualTo("organizationId", actor.organizationId)
                .whereEqualTo("role", "WELLBEING").whereEqualTo("active", true).limit(50).get(Source.SERVER).await()
            return json(mapOf("users" to rows.documents.map { it.toProfile() }))
        }
        if (action == "users.list") {
            var query: Query = db.collection("users").whereEqualTo("organizationId", actor.organizationId)
                .whereEqualTo("role", "WORKER").whereEqualTo("active", true)
            if (actor.role.name == "WELLBEING") query = query.whereArrayContains("wellbeingUids", uid)
            query = query.orderBy(FieldPath.documentId()).limit(25)
            fields["after"]?.let { query = query.startAfter(it) }
            val rows = query.get(Source.SERVER).await().documents
            return json(mapOf("users" to rows.map { it.toProfile() }, "more" to (rows.size == 25)))
        }
        val workerUid = fields["workerUid"] as String
        require(workerUid.isNotBlank() && '/' !in workerUid)
        val worker = db.collection("users").document(workerUid)
        // Force a current assignment check even for an empty collection.
        worker.get(Source.SERVER).await().toProfile().also { check(it.active && it.organizationId == actor.organizationId) }
        val after = fields["after"] as? Map<*, *>
        if (action.startsWith("runs.")) {
            val admin = actor.role.name == "ADMIN"
            val col = worker.collection(if (admin) "tracking" else "results")
            if (action == "runs.detail") {
                check(!admin)
                val id = fields["runId"] as String
                require(id.isNotBlank() && '/' !in id)
                val row = col.document(id).get(Source.SERVER).await()
                check(row.getBoolean("complete") == true)
                val chunks = mutableListOf<String>()
                var cursor: DocumentSnapshot? = null
                do {
                    var q: Query = row.reference.collection("chunks").orderBy("index").limit(100)
                    cursor?.let { q = q.startAfter(it) }
                    val page = q.get(Source.SERVER).await().documents
                    chunks += page.map { checkNotNull(it.getString("json")) }
                    cursor = page.lastOrNull()
                } while (page.size == 100)
                check(chunks.size.toLong() == row.getLong("chunkCount"))
                return json(mapOf("run" to (row.data.orEmpty() + ("id" to row.id)), "chunks" to chunks))
            }
            var q: Query = if (admin) col else col.whereEqualTo("complete", true)
            q = q.orderBy("startedAtMillis", Query.Direction.DESCENDING).orderBy(FieldPath.documentId()).limit(25)
            after?.let { q = q.startAfter(it["startedAtMillis"], it["id"]) }
            val page = q.get(Source.SERVER).await().documents
            return json(mapOf("runs" to page.map { it.data.orEmpty() + ("id" to it.id) }, "more" to (page.size == 25)))
        }
        val col = worker.collection("followups")
        if (action == "followups.add") {
            val text = (fields["text"] as String).trim()
            val operation = fields["operationId"] as String
            require(text.length in 1..4000 && operation.matches(Regex("[A-Za-z0-9-]{1,128}")))
            val ref = col.document(uid + "_" + operation)
            db.runTransaction { tx ->
                val old = tx.get(ref)
                if (old.exists()) check(old.getString("text") == text) { "La solicitud ya fue utilizada." }
                else tx.set(ref, mapOf("authorUid" to uid, "authorName" to actor.name, "workerUid" to workerUid,
                    "text" to text, "createdAtMillis" to System.currentTimeMillis(), "createdAt" to FieldValue.serverTimestamp()))
            }.await()
            return json(mapOf("saved" to true))
        }
        var q: Query = col.orderBy("createdAtMillis", Query.Direction.DESCENDING).orderBy(FieldPath.documentId()).limit(25)
        after?.let { q = q.startAfter(it["createdAtMillis"], it["id"]) }
        val page = q.get(Source.SERVER).await().documents
        return json(mapOf("followups" to page.map { it.data.orEmpty().filterKeys { key -> key != "createdAt" } + ("id" to it.id) }, "more" to (page.size == 25)))
    }
}
