package dev.studios.samimine.ui.screens.access

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.studios.samimine.data.remote.*
import dev.studios.samimine.domain.model.*
import dev.studios.samimine.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun QuestionnaireManagement(repository: TrialInstrumentRepository, uid: String, enabled: Boolean, dirtyChanged: (Boolean) -> Unit) {
    var saved by remember { mutableStateOf<TrialInstrumentRevision?>(null) }
    var drafts by remember { mutableStateOf(TrialInstruments.definitions) }
    var selected by remember { mutableIntStateOf(0) }
    var questionIndex by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf(false) }
    var confirmReload by remember { mutableStateOf(false) }
    var confirmPublish by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dirty = saved?.let { it.definitions != drafts } == true
    LaunchedEffect(dirty, busy) { dirtyChanged(dirty || busy) }
    fun load() {
        if (busy) return
        scope.launch {
            busy = true; error = null
            try { val value = repository.load(); saved = value; drafts = value.definitions; questionIndex = 0; notice = null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "No se pudieron cargar los cuestionarios. Comprueba la conexión y vuelve a cargar." }
            finally { busy = false }
        }
    }
    LaunchedEffect(repository) { load() }
    val definition = drafts[selected]
    val editable = enabled && !busy && saved != null
    fun change(value: InstrumentDefinition) { drafts = drafts.toMutableList().also { it[selected] = value }; notice = null }
    val valid = runCatching { TrialInstruments.validate(drafts) }.isSuccess
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Cuestionarios de prueba", style = MaterialTheme.typography.titleLarge)
        Text(TrialInstruments.NOTICE)
        Text("Cada publicación crea una versión para tu organización. Los formularios y recorridos ya iniciados conservan su contenido anterior.")
        saved?.let { Text("Publicación ${it.revision} · ${if (dirty) "Cambios sin publicar" else "Sin cambios pendientes"}") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        notice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        OutlinedButton({ if (dirty) confirmReload = true else load() }, enabled = enabled && !busy) { Text("Recargar cuestionarios") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            drafts.forEachIndexed { index, value -> FilterChip(selected == index, { selected = index; questionIndex = 0 },
                label = { Text(value.id.name) }, enabled = !busy) }
        }
        TextButton({ preview = !preview }, enabled = !busy) { Text(if (preview) "Volver a editar" else "Vista previa del formulario") }
        if (preview) {
            Text(definition.displayName, style = MaterialTheme.typography.titleLarge)
            Text(definition.instructions); Text(definition.recallPeriod)
            definition.questions.forEachIndexed { index, question -> ReferenceCard {
                Text("${index + 1}. ${question.text}")
                question.options.forEach { Text("○ ${it.label}") }
            } }
        } else {
            OutlinedTextField(definition.displayName, { change(definition.copy(displayName = it)) }, enabled = editable,
                label = { Text("Título") }, modifier = Modifier.fillMaxWidth().testTag("questionnaire-editor-title"))
            OutlinedTextField(definition.instructions, { change(definition.copy(instructions = it)) }, enabled = editable,
                label = { Text("Instrucciones") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(definition.recallPeriod, { change(definition.copy(recallPeriod = it)) }, enabled = editable,
                label = { Text("Período de referencia") }, modifier = Modifier.fillMaxWidth())
            Text("Idioma de la plantilla: ${definition.language}. Toda edición sigue identificada como adaptación de prueba.")
            if (definition.id == InstrumentId.CHALDER) {
                Row {
                    Checkbox(definition.scoringMethod == "TRIAL_ORDINAL_SUM", { checked -> change(definition.copy(
                        scoringMethod = if (checked) "TRIAL_ORDINAL_SUM" else "ORDINAL_ONLY")) }, enabled = editable)
                    Text("Mostrar suma descriptiva de prueba (sin puntos de corte)", Modifier.weight(1f))
                }
                Text("La suma usa los valores asignados abajo. No equivale automáticamente a la puntuación de una versión publicada.")
            }
            Text("Pregunta ${questionIndex + 1} de ${definition.questions.size}", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ questionIndex-- }, enabled = editable && questionIndex > 0) { Text("Anterior") }
                OutlinedButton({ questionIndex++ }, enabled = editable && questionIndex < definition.questions.lastIndex) { Text("Siguiente") }
            }
            val question = definition.questions[questionIndex]
            fun editQuestion(value: InstrumentQuestion) { change(definition.copy(questions = definition.questions.toMutableList().also { it[questionIndex] = value })) }
            OutlinedTextField(question.text, { editQuestion(question.copy(text = it)) }, enabled = editable,
                label = { Text("Texto de la pregunta") }, modifier = Modifier.fillMaxWidth().testTag("questionnaire-editor-question"))
            question.options.forEachIndexed { optionIndex, option ->
                ReferenceCard {
                    OutlinedTextField(option.label, { text -> editQuestion(question.copy(options = question.options.toMutableList().also {
                        it[optionIndex] = option.copy(label = text) })) }, enabled = editable,
                        label = { Text("Opción ${optionIndex + 1}") }, modifier = Modifier.fillMaxWidth())
                    if (definition.id == InstrumentId.CHALDER) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Valor: ${option.ordinal}")
                            TextButton({ editQuestion(question.copy(options = question.options.toMutableList().also { it[optionIndex] = option.copy(ordinal = option.ordinal - 1) })) },
                                enabled = editable && option.ordinal > 0) { Text("−") }
                            TextButton({ editQuestion(question.copy(options = question.options.toMutableList().also { it[optionIndex] = option.copy(ordinal = option.ordinal + 1) })) },
                                enabled = editable && option.ordinal < 9) { Text("+") }
                        }
                        TextButton({ editQuestion(question.copy(options = question.options.filterIndexed { index, _ -> index != optionIndex })) },
                            enabled = editable && question.options.size > 2) { Text("Quitar opción") }
                    } else Text("Valor ordinal: ${option.ordinal}")
                }
            }
            if (definition.id == InstrumentId.CHALDER) {
                OutlinedButton({
                    val ordinal = (0..9).first { number -> question.options.none { it.ordinal == number } }
                    editQuestion(question.copy(options = question.options + AnswerOption("o_${java.util.UUID.randomUUID().toString().take(8)}", "Nueva opción", ordinal)))
                }, enabled = editable && question.options.size < 9) { Text("Agregar opción") }
                OutlinedButton({
                    change(definition.copy(questions = definition.questions + InstrumentQuestion("q_${java.util.UUID.randomUUID().toString().replace("-", "")}", "Nueva pregunta", question.options)))
                    questionIndex = definition.questions.size
                }, enabled = editable && definition.questions.size < 30) { Text("Agregar pregunta") }
                TextButton({
                    change(definition.copy(questions = definition.questions.filterIndexed { index, _ -> index != questionIndex }))
                    questionIndex = (questionIndex - 1).coerceAtLeast(0)
                }, enabled = editable && definition.questions.size > 1) { Text("Quitar esta pregunta") }
            }
        }
        Text("Fuente y atribución", style = MaterialTheme.typography.titleMedium)
        Text(definition.sourceReference, style = MaterialTheme.typography.bodySmall)
        if (!valid) Text("Revisa campos vacíos, tamaños y valores repetidos entre opciones. KSS debe conservar nueve valores de 1 a 9.", color = MaterialTheme.colorScheme.error)
        PrimaryAction("Publicar versión de prueba", enabled = editable && dirty && valid,
            onClick = { confirmPublish = true })
    }
    if (confirmReload) AlertDialog(onDismissRequest = { confirmReload = false }, title = { Text("¿Descartar cambios y recargar?") },
        confirmButton = { TextButton({ confirmReload = false; load() }) { Text("Descartar y recargar") } },
        dismissButton = { TextButton({ confirmReload = false }) { Text("Seguir editando") } })
    if (confirmPublish) AlertDialog(onDismissRequest = { confirmPublish = false }, title = { Text("Publicar para la organización") },
        text = { Text("Los nuevos formularios usarán estos cambios al actualizar el catálogo. Las respuestas anteriores se conservarán. Esta publicación es de prueba y no certifica validación clínica.") },
        confirmButton = { TextButton({
            confirmPublish = false
            scope.launch {
                busy = true; error = null
                try { val value = repository.publish(checkNotNull(saved).revision, drafts, uid); saved = value; drafts = value.definitions; notice = "Versión ${value.revision} publicada" }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: IllegalStateException) { error = failure.message }
                catch (_: Exception) { error = "No se pudo publicar. Conservamos tus cambios; recarga para comprobar si otro profesional publicó una versión." }
                finally { busy = false }
            }
        }, enabled = editable && valid) { Text("Publicar") } },
        dismissButton = { TextButton({ confirmPublish = false }) { Text("Cancelar") } })
}
