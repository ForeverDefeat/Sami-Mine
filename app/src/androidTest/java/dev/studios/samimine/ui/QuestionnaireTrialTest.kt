package dev.studios.samimine.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.studios.samimine.MainActivity
import org.junit.Rule
import org.junit.Test

class QuestionnaireTrialTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun completeChalderRequiresEveryItemAndHistoryKeepsRecordedLabels() {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Usar Alex").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Usar Alex").performScrollTo().performClick()
        compose.onNodeWithText("Turno Día").performScrollTo().performClick()
        compose.onNodeWithTag("tab-QUESTIONNAIRES").performClick()
        compose.onNodeWithText("Fatiga retrospectiva · Chalder").performScrollTo().performClick()
        compose.onNodeWithText("Guardar respuestas").assertIsNotEnabled()
        repeat(13) { compose.onNodeWithTag("answer-c${it + 1}-2").performScrollTo().performClick() }
        compose.onNodeWithText("Guardar respuestas").assertIsNotEnabled()
        compose.onNodeWithTag("answer-c14-2").performScrollTo().performClick()
        compose.onNodeWithText("Guardar respuestas").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Respuestas guardadas").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Suma descriptiva de prueba").assertDoesNotExist()
        compose.onNodeWithText("¿Tiene problemas de cansancio?").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("2 · No estoy mejor").onFirst().assertExists()
        compose.onNodeWithText("Volver a cuestionarios").performClick()
        compose.onNodeWithTag("tab-HISTORY").performClick()
        compose.onNodeWithText("Mi historial").assertExists()
    }
}
