package dev.studios.samimine.ui.screens.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.studios.samimine.domain.model.*
import dev.studios.samimine.ui.components.ReferenceCard

@Composable
fun WorkerResultRecommendations(percentage: Double?) {
    if (!WorkerRecommendations.belowThreshold(percentage)) return
    val locale = LocalConfiguration.current.locales[0]
    var open by remember { mutableStateOf(false) }
    ReferenceCard {
        Text("Una pausa para ti", style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.testTag("result-recommendations"))
        Text(String.format(locale,
            "Obtuviste %.1f %% de respuestas correctas, menos del 90 %%. Puedes realizar una de estas guías a tu ritmo.", percentage))
        Row(Modifier.fillMaxWidth()) {
            listOf(ExerciseVisual.BREATHING, ExerciseVisual.SHOULDERS_TENSE, ExerciseVisual.LISTENING).forEach { visual ->
                Box(Modifier.weight(1f)) { ExerciseCharacter(visual, compact = true, playing = !open) }
            }
        }
        Text("Respiración suave · Relajación muscular · Pausa consciente", style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Ver recomendaciones")
        }
    }
    if (open) Dialog(onDismissRequest = { open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TextButton(onClick = { open = false }) { Text("Volver al resultado") }
                Box(Modifier.weight(1f)) { RecommendationsScreen() }
            }
        }
    }
}
