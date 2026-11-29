package dev.studios.samimine.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.studios.samimine.data.remote.*
import dev.studios.samimine.domain.model.*
import dev.studios.samimine.ui.screens.access.QuestionnaireManagement
import dev.studios.samimine.ui.screens.access.RemoteResultScreen
import dev.studios.samimine.app.RemoteRun
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import java.io.File
import dev.studios.samimine.ui.theme.SamiMineTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class QuestionnaireEditorTest {
    @get:Rule val compose = createComposeRule()
    private class Store : TrialInstrumentRepository {
        var value = TrialInstrumentRevision(0, TrialInstruments.definitions)
        var fail = false
        override suspend fun load() = value
        override suspend fun publish(expectedRevision: Int, definitions: List<InstrumentDefinition>, editorUid: String): TrialInstrumentRevision {
            if (fail) error("Otro profesional publicó cambios. Recarga antes de publicar.")
            check(expectedRevision == value.revision)
            value = TrialInstrumentRevision(expectedRevision + 1, definitions.map { it.copy(version = "trial-${it.id.name.lowercase()}-r${expectedRevision + 1}") })
            return value
        }
    }
    @Test fun healthCanEditPreviewAndPublishWithoutChangingBundledOrHistoricalForms() {
        val repository = Store()
        compose.setContent { SamiMineTheme { QuestionnaireManagement(repository, "health", true) {} } }
        compose.waitUntil { compose.onAllNodesWithTag("questionnaire-editor-title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("questionnaire-editor-title").performScrollTo().performTextReplacement("KSS del piloto")
        compose.onNodeWithText("Vista previa del formulario").performScrollTo().performClick()
        compose.onNodeWithText("KSS del piloto").assertExists()
        compose.onNodeWithText("Publicar versión de prueba").performScrollTo().performClick()
        compose.onNodeWithText("Publicar", useUnmergedTree = true).performClick()
        compose.waitUntil { repository.value.revision == 1 }
        assertEquals("KSS del piloto", repository.value.definitions.first().displayName)
        assertEquals("Somnolencia actual · KSS", TrialInstruments.definitions.first().displayName)
        assertTrue(repository.value.definitions.all { !it.authorized && it.trial })
    }
    @Test fun publicationFailureRetainsEditsAndDoesNotClaimSuccess() {
        val repository = Store().also { it.fail = true }
        compose.setContent { SamiMineTheme { QuestionnaireManagement(repository, "health", true) {} } }
        compose.waitUntil { compose.onAllNodesWithTag("questionnaire-editor-title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("questionnaire-editor-title").performScrollTo().performTextReplacement("Cambios pendientes")
        compose.onNodeWithText("Publicar versión de prueba").performScrollTo().performClick()
        compose.onNodeWithText("Publicar", useUnmergedTree = true).performClick()
        compose.waitUntil { compose.onAllNodesWithText("Otro profesional publicó cambios.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("questionnaire-editor-title").performScrollTo().assertTextContains("Cambios pendientes")
        assertEquals(0, repository.value.revision)
    }

    @Test fun healthSeesHistoricalTrialIdentityAndActualAnswerLabels() {
        val definition = TrialInstruments.definitions.first()
        val report = SelfReport("historical", "worker", Shift.DAY, null, InstrumentId.KSS, definition.version,
            definition.language, 123, mapOf("kss" to 3), false, null, null, definitionSnapshot = definition)
        val json = com.google.gson.Gson().toJson(report)
        val run = RemoteRun("REPORT_historical", "REPORT", "COMPLETED", 123, json, "KSS")
        val worker = UserProfile("worker", "Trabajador de prueba", "demo", UserRole.WORKER, true)
        compose.setContent { SamiMineTheme { RemoteResultScreen(worker, run,
            listOf("""[{"question":"¿Qué nivel de somnolencia has sentido?","answer":3,"answerLabel":"3 · Alerta"}]"""), true) {} } }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Cuestionario de prueba"))
        compose.onNodeWithText("Cuestionario de prueba").assertIsDisplayed()
        compose.onNodeWithText("trial-kss-r0").assertExists()
        compose.onNodeWithText("Los cinco minutos anteriores").assertExists()
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "questionnaire-verification").apply { mkdirs() }
        File(directory, "health-result.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Respuestas registradas (1)"))
        compose.onNodeWithText("Respuestas registradas (1)").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Registro 1"))
        compose.onNodeWithText("¿Qué nivel de somnolencia has sentido?").assertExists()
        compose.onNodeWithText("3 · Alerta").assertExists()
        File(directory, "health-answer.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
