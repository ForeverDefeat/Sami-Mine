package dev.studios.samimine.ui.screens.access

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestoreException
import dev.studios.samimine.data.remote.FirebasePreventiveRepository
import dev.studios.samimine.domain.model.*
import dev.studios.samimine.ui.components.ReferenceCard
import kotlinx.coroutines.launch

@Composable
internal fun ThresholdManagement(repository: FirebasePreventiveRepository, editorUid: String, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var rules by remember { mutableStateOf(emptyList<ThresholdRule>()) }
    var version by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(repository) {
        runCatching { repository.load() }.onSuccess { config -> rules = config.rules; version = config.version; loaded = true }
            .onFailure { message = "No se pudo cargar la configuración. Comprueba la conexión y vuelve a intentarlo."; loaded = true }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Umbrales preventivos", style = MaterialTheme.typography.titleLarge)
        Text("Configura solo criterios aprobados por Salud Ocupacional. Las reglas se aplican a resultados futuros y cada versión conserva su autoría.", style = MaterialTheme.typography.bodyLarge)
        Text("Versión activa: $version", style = MaterialTheme.typography.labelLarge)
        if (rules.isEmpty()) ReferenceCard { Text("Sin umbrales activos", style = MaterialTheme.typography.titleMedium); Text("No se generarán alertas hasta guardar criterios aprobados.") }
        rules.forEachIndexed { index, rule ->
            var expanded by remember(index) { mutableStateOf(false) }
            ReferenceCard {
                OutlinedTextField(rule.metricKey, { value -> rules = rules.mapIndexed { i, old -> if (i == index) old.copy(metricKey = value.filter { it.isLetterOrDigit() }.take(64)) else old } }, label = { Text("Clave de métrica") }, singleLine = true, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth())
                Box {
                    OutlinedButton({ expanded = true }, enabled = enabled && !busy) { Text(rule.operator.label) }
                    DropdownMenu(expanded, { expanded = false }) { ThresholdOperator.entries.forEach { op -> DropdownMenuItem(text = { Text(op.label) }, onClick = { rules = rules.mapIndexed { i, old -> if (i == index) old.copy(operator = op) else old }; expanded = false }) } }
                }
                OutlinedTextField(rule.value.toString(), { text -> text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { value -> rules = rules.mapIndexed { i, old -> if (i == index) old.copy(value = value) else old } } }, label = { Text("Valor límite") }, singleLine = true, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth())
                TextButton({ rules = rules.filterIndexed { i, _ -> i != index } }, enabled = enabled && !busy) { Text("Quitar regla") }
            }
        }
        OutlinedButton({ if (rules.size < 30) rules = rules + ThresholdRule("", ThresholdOperator.AT_OR_ABOVE, 0.0) }, enabled = enabled && !busy && rules.size < 30, modifier = Modifier.fillMaxWidth()) { Text("Agregar regla") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = {
            busy = true; message = null
            scope.launch {
                runCatching { repository.publish(editorUid, rules) }.onSuccess { version = it; message = "Versión $it guardada." }
                    .onFailure { message = if (it is FirebaseFirestoreException) "No se pudo guardar. Verifica tus permisos y conexión." else "Revisa que cada regla tenga una métrica y un valor válido." }
                busy = false
            }
        }, enabled = enabled && loaded && !busy && rules.all { it.metricKey.isNotBlank() } && rules.map { it.metricKey }.distinct().size == rules.size,
            modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Guardando…" else "Publicar versión de umbrales") }
    }
}
