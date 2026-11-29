package dev.studios.samimine.data

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import dev.studios.samimine.data.local.database.SamiMineDatabase
import dev.studios.samimine.data.remote.*
import dev.studios.samimine.data.repository.RoomEvaluationRepository
import dev.studios.samimine.domain.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Local emulators only; seed q-health/q-worker before running with questionnaireFirebase=true. */
class QuestionnaireFirebaseTest {
    @Test fun healthPublishesWorkerCachesAndHistoricalFormIsDeliveredUnchanged() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("questionnaireFirebase") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder(FirebaseApp.getInstance().options)
            .setProjectId("demo-samimine").build(), "questionnaire-test-${System.nanoTime()}")
        val auth = FirebaseAuth.getInstance(app).apply { useEmulator("127.0.0.1", 9198) }
        val remote = FirebaseFirestore.getInstance(app).apply {
            firestoreSettings = FirebaseFirestoreSettings.Builder().setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
            useEmulator("127.0.0.1", 8180)
        }
        val local = Room.inMemoryDatabaseBuilder(context, SamiMineDatabase::class.java).build()
        try {
            val forms = FirebaseInstrumentRepository(remote, "questionnaire-test")
            auth.signInWithEmailAndPassword("q-health@samimine.example", "Emulator-Only-2026!").await()
            val initial = forms.load()
            val edited = initial.definitions.map { if (it.id == InstrumentId.KSS) it.copy(displayName = "KSS editado por salud") else it }
            val first = forms.publish(initial.revision, edited, "q-health")
            assertTrue(runCatching { forms.publish(initial.revision, edited, "q-health") }.isFailure)
            auth.signOut(); auth.signInWithEmailAndPassword("q-worker@samimine.example", "Emulator-Only-2026!").await()
            val downloaded = forms.workerDefinitions(local, false)
            assertEquals(first.definitions, downloaded)
            assertEquals(downloaded, forms.workerDefinitions(local, true))
            assertTrue(runCatching { forms.publish(first.revision, downloaded, "q-worker") }.isFailure)
            val definition = downloaded.first { it.id == InstrumentId.KSS }
            val report = SelfReport("trial-delivery", "q-worker", Shift.DAY, null, InstrumentId.KSS,
                definition.version, definition.language, 123, mapOf("kss" to 3), false, null, null, definitionSnapshot = definition)
            val repository = RoomEvaluationRepository(local)
            repository.saveSelfReport(report)
            auth.signOut(); auth.signInWithEmailAndPassword("q-health@samimine.example", "Emulator-Only-2026!").await()
            val second = forms.publish(first.revision, downloaded.map { it.copy(instructions = "Instrucciones de la siguiente versión") }, "q-health")
            auth.signOut(); auth.signInWithEmailAndPassword("q-worker@samimine.example", "Emulator-Only-2026!").await()
            assertEquals(second.definitions, forms.workerDefinitions(local, false))
            assertEquals(report, repository.getSelfReport(report.id, "q-worker"))
            assertTrue(FirebaseSyncRepository(context, local, auth, remote).sendPending("q-worker"))
            val delivered = remote.document("users/q-worker/results/REPORT_trial-delivery").get(Source.SERVER).await()
            assertEquals(true, delivered.getBoolean("complete"))
            val json = org.json.JSONObject(delivered.getString("summaryJson")!!)
            assertEquals(definition.version, json.getString("instrumentVersion"))
            assertEquals("KSS editado por salud", json.getJSONObject("definitionSnapshot").getString("displayName"))
            assertEquals(definition.instructions, json.getJSONObject("definitionSnapshot").getString("instructions"))
        } finally {
            auth.signOut(); local.close(); remote.terminate().await(); app.delete()
        }
    }
}
