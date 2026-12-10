package dev.studios.samimine.ui.screens.access

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.studios.samimine.data.remote.ManagementApi
import dev.studios.samimine.data.remote.ManagementFailure
import dev.studios.samimine.domain.model.*
import dev.studios.samimine.ui.components.ReferenceCard
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private fun failureMessage(e: Exception) = if (e is ManagementFailure) e.message.orEmpty() else "No se pudo conectar. Reintenta la operación."
private fun auditAction(value: String) = when (value) {
    "users.create" -> "Crear cuenta"; "users.update" -> "Actualizar cuenta"; "users.list" -> "Consultar cuentas"
    "users.resume" -> "Recuperar operación"; "operations.list" -> "Consultar operaciones pendientes"
    "wellbeing.list" -> "Consultar responsables"; "runs.list" -> "Consultar historial"; "runs.detail" -> "Consultar evaluación"
    "followups.add" -> "Añadir seguimiento"; "followups.list" -> "Consultar seguimientos"
    "dashboard" -> "Consultar indicadores"; "audit.list" -> "Consultar auditoría"; "sync.telemetry" -> "Consultar sincronización"
    "accessRequests.list" -> "Consultar solicitudes de acceso"; "accessRequests.resolve" -> "Atender solicitud de acceso"
    "battery.get" -> "Consultar batería"; "battery.save" -> "Guardar borrador de batería"; "battery.publish" -> "Publicar batería"
    "alerts.list", "alerts.ensure" -> "Consultar alertas"; "assignments.migrate" -> "Migrar asignaciones"
    else -> "Operación administrativa"
}
private fun auditResult(value: String) = when (value) { "OK" -> "Completado"; "PENDING" -> "Inicio registrado"; "DENIED" -> "Denegado"; else -> "Registrado" }

@Composable
internal fun AdministrationPanel(api: ManagementApi, actor: UserProfile, enabled: Boolean) {
    var section by remember { mutableStateOf("Cuentas") }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Cuentas", "Solicitudes", "Indicadores", "Sincronización", "Auditoría").forEach { label ->
                FilterChip(section == label, { section = label }, label = { Text(label) }, enabled = enabled)
            }
        }
        key(section) { when (section) {
            "Cuentas" -> AccountAdministration(api, actor, enabled)
            "Solicitudes" -> AccessRequestsPanel(api, enabled)
            "Indicadores" -> DashboardPanel(api, enabled)
            "Sincronización" -> SyncTelemetryPanel(api, enabled)
            else -> AuditPanel(api, enabled)
        } }
    }
}

@Composable
private fun AccountAdministration(api: ManagementApi, actor: UserProfile, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var people by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var responsible by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var pendingOperations by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var more by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<UserProfile?>(null) }
    var creating by remember { mutableStateOf(false) }
    fun load(append: Boolean = false) { scope.launch {
        busy = true; error = null
        try {
            val result = api.call("users.list", mapOf("after" to if (append) people.lastOrNull()?.uid else null))
            val page = api.profiles(result)
            responsible = api.profiles(api.call("wellbeing.list"))
            pendingOperations = api.call("operations.list").getAsJsonArray("operations").map { it.asJsonObject }
            people = if (append) people + page else page; more = result.get("more").asBoolean
        } catch (e: CancellationException) { throw e } catch (e: Exception) { error = failureMessage(e) }
        finally { busy = false }
    } }
    LaunchedEffect(Unit) { load() }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ creating = true }, enabled = enabled && !busy) { Text("Crear cuenta") }
            OutlinedButton({ load() }, enabled = enabled && !busy) { Text("Actualizar") }
        } }
        item { Text("Cuentas de tu organización. Desactivar conserva el historial.") }
        items(pendingOperations, key = { "pending-" + it.get("operationId").asString }) { operation -> ReferenceCard {
            Text("Operación pendiente: ${operation.get("name").asString}")
            Button({ scope.launch {
                busy = true; error = null
                try { api.call("users.resume", mapOf("operationId" to operation.get("operationId").asString)); load() }
                catch (e: CancellationException) { throw e } catch (e: Exception) { error = failureMessage(e) }
                finally { busy = false }
            } }, enabled = enabled && !busy) { Text("Recuperar operación") }
        } }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { ManagementMessage(it, true) { load() } } }
        if (!busy && error == null && people.isEmpty()) item { Text("No hay cuentas registradas.") }
        items(people, key = { it.uid }) { person -> ReferenceCard {
            Text(person.name, style = MaterialTheme.typography.titleMedium)
            Text("${person.role.label} · ${if (person.active) "Activo" else "Desactivado"}")
            Text(person.area.ifBlank { "Área sin registrar" })
            if (person.uid != actor.uid) OutlinedButton({ editing = person }, enabled = enabled && !busy) { Text("Editar cuenta, rol y asignaciones") }
            else Text("Tu cuenta: los cambios debe realizarlos otro administrador.")
        } }
        if (more) item { OutlinedButton({ load(true) }, enabled = enabled && !busy) { Text("Cargar más cuentas") } }
    }
    if (creating || editing != null) AccountEditor(api, editing, responsible, enabled,
        dismiss = { creating = false; editing = null }, saved = { creating = false; editing = null; load() })
}

@Composable
private fun AccountEditor(api: ManagementApi, current: UserProfile?, responsible: List<UserProfile>, enabled: Boolean,
    dismiss: () -> Unit, saved: () -> Unit, prefill: AccountPrefill? = null) {
    val scope = rememberCoroutineScope()
    var name by remember(current?.uid) { mutableStateOf(current?.name ?: prefill?.name.orEmpty()) }
    var area by remember(current?.uid) { mutableStateOf(current?.area ?: prefill?.area.orEmpty()) }
    var employment by remember(current?.uid) { mutableStateOf(current?.employment ?: prefill?.employment.orEmpty()) }
    var shift by remember(current?.uid) { mutableStateOf(current?.shift.orEmpty()) }
    var role by remember(current?.uid) { mutableStateOf(current?.role ?: prefill?.role ?: UserRole.WORKER) }
    var active by remember(current?.uid) { mutableStateOf(current?.active ?: true) }
    var ids by remember(current?.uid) { mutableStateOf(current?.responsibleUids.orEmpty()) }
    var email by remember { mutableStateOf(prefill?.email.orEmpty()) }
    // Passwords are intentionally never saved to SavedStateHandle, preferences, or logs.
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Map<String, Any?>?>(null) }
    val edit = enabled && !busy && pending == null
    fun save() { scope.launch {
        val payload = pending ?: mapOf("uid" to current?.uid, "name" to name.trim(), "area" to area.trim(),
            "employment" to employment.trim(), "shift" to shift, "role" to role.name, "active" to active,
            "wellbeingUids" to if (role == UserRole.WORKER) ids else emptyList(), "revision" to (current?.revision ?: 0),
            "email" to email.trim(), "password" to password, "operationId" to UUID.randomUUID().toString())
        pending = payload; busy = true; error = null
        try { api.call(if (current == null) "users.create" else "users.update", payload); password = ""; pending = null; saved() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            error = failureMessage(e)
            // Validation/conflict errors precede changes. Unknown outcomes retain the identical request for retry.
            if (e is ManagementFailure && e.status in listOf(400, 403, 409)) pending = null
        } finally { busy = false }
    } }
    Dialog(onDismissRequest = { if (!busy && pending == null) dismiss() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.heightIn(max = 680.dp).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (current == null) "Crear cuenta" else "Editar cuenta", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(name, { if (it.length <= 100) name = it }, label = { Text("Nombre") }, enabled = edit)
                if (current == null) {
                    OutlinedTextField(email, { if (it.length <= 254) email = it }, label = { Text("Correo") }, singleLine = true, enabled = edit)
                    OutlinedTextField(password, { if (it.length <= 128) password = it }, label = { Text("Contraseña inicial (12 caracteres mínimo)") }, visualTransformation = PasswordVisualTransformation(), enabled = edit)
                }
                Text("Rol")
                UserRole.entries.forEach { r -> Row {
                    RadioButton(role == r, { role = r }, enabled = edit); Text(r.label, Modifier.padding(top = 12.dp))
                } }
                OutlinedTextField(area, { if (it.length <= 100) area = it }, label = { Text("Área") }, enabled = edit)
                OutlinedTextField(employment, { if (it.length <= 100) employment = it }, label = { Text("Vínculo laboral") }, enabled = edit)
                Text("Turno asignado")
                Row { listOf("" to "Sin turno", "DAY" to "Día", "NIGHT" to "Noche").forEach { (value, label) ->
                    FilterChip(shift == value, { shift = value }, label = { Text(label) }, enabled = edit)
                } }
                Row { Checkbox(active, { active = it }, enabled = edit); Text("Acceso activo", Modifier.padding(top = 12.dp)) }
                if (current != null && (role != current.role || !active)) Text("Cambiar el rol o desactivar revoca la sesión. El historial se conserva; el acceso dependerá del nuevo rol.")
                if (role == UserRole.WORKER) {
                    Text("Responsables de Bienestar (${ids.size})")
                    responsible.forEach { p -> Row {
                        Checkbox(p.uid in ids, { checked -> ids = if (checked) (ids + p.uid).distinct() else ids - p.uid }, enabled = edit)
                        Text(p.name, Modifier.padding(top = 12.dp))
                    } }
                    ids.filter { uid -> responsible.none { it.uid == uid } }.forEach { uid ->
                        TextButton({ ids = ids - uid }, enabled = edit) { Text("Retirar responsable no disponible: $uid") }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ save() }, enabled = enabled && !busy && name.isNotBlank() && (current != null || email.isNotBlank() && password.length >= 12)) { Text(if (pending != null) "Reintentar" else "Guardar") }
                    TextButton(dismiss, enabled = !busy && pending == null) { Text("Cancelar") }
                }
                if (pending != null) Text("Hay una operación pendiente de confirmación. Reintenta para comprobar su resultado.")
            }
        }
    }
}

@Composable
private fun DashboardPanel(api: ManagementApi, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf("") }; var to by remember { mutableStateOf("") }
    var area by remember { mutableStateOf("") }; var shift by remember { mutableStateOf("") }; var status by remember { mutableStateOf("") }
    var data by remember { mutableStateOf<JsonObject?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    fun load() { scope.launch {
        busy = true; error = null; data = null
        try {
            val zone = ZoneId.of("America/Lima")
            val start = from.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it).atStartOfDay(zone).toInstant().toEpochMilli() } ?: 0L
            val end = to.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1 } ?: 8640000000000000L
            require(end >= start)
            data = api.call("dashboard", mapOf("filters" to mapOf("fromMillis" to start, "toMillis" to end, "area" to area.trim(), "shift" to shift, "status" to status)))
        } catch (e: CancellationException) { throw e } catch (e: java.time.format.DateTimeParseException) { error = "Usa fechas válidas con formato AAAA-MM-DD." }
        catch (e: IllegalArgumentException) { error = "La fecha final debe ser igual o posterior a la inicial." }
        catch (e: Exception) { error = failureMessage(e) } finally { busy = false }
    } }
    LaunchedEffect(Unit) { load() }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Indicadores de toda la organización", style = MaterialTheme.typography.titleLarge) }
        item { Text("Fechas en hora de Lima. El turno y área corresponden a la asignación actual. Solo incluye actividades sincronizadas; sin alerta no significa aptitud clínica.") }
        item { OutlinedTextField(from, { from = it }, label = { Text("Desde (AAAA-MM-DD)") }, enabled = enabled && !busy) }
        item { OutlinedTextField(to, { to = it }, label = { Text("Hasta (AAAA-MM-DD)") }, enabled = enabled && !busy) }
        item { OutlinedTextField(area, { if (it.length <= 100) area = it }, label = { Text("Área (vacío: todas)") }, enabled = enabled && !busy) }
        item { Row { listOf("" to "Todos", "DAY" to "Día", "NIGHT" to "Noche").forEach { (value,label) -> FilterChip(shift == value, { shift = value }, label = { Text(label) }, enabled = enabled && !busy) } } }
        item { Column { listOf("" to "Todos los estados", "PENDING" to "Pendiente", "ALERT" to "Con alerta", "NO_ALERT" to "Evaluado sin alerta registrada").forEach { (value,label) ->
            FilterChip(status == value, { status = value }, label = { Text(label) }, enabled = enabled && !busy)
        } } }
        item { Button({ load() }, enabled = enabled && !busy) { Text("Aplicar filtros") } }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        data?.let { result ->
            item { ReferenceCard {
                Text("Trabajadores: ${result.get("workers").asInt} / ${result.get("eligibleWorkers").asInt}")
                Text("Con evaluación completada: ${result.get("evaluated").asInt}")
                Text("Actividades recibidas: ${result.get("evaluations").asInt}")
                Text("Alertas registradas: ${result.get("alerts").asInt}")
            } }
            val rows = result.getAsJsonArray("rows").map { it.asJsonObject }
            if (rows.isEmpty()) item { Text("No hay registros para estos filtros.") }
            items(rows, key = { it.get("uid").asString }) { row -> ReferenceCard {
                Text(row.get("name").asString, style = MaterialTheme.typography.titleMedium)
                Text("${row.get("area").asString} · ${when(row.get("state").asString) { "ALERT" -> "Con alerta"; "NO_ALERT" -> "Evaluado sin alerta registrada"; else -> "Pendiente" }}")
                Text("Completadas: ${row.get("completed").asInt} · Alertas: ${row.get("alerts").asInt}")
            } }
        }
    }
}

internal fun durationLabel(millis: Long): String = when {
    millis < 60_000 -> "menos de 1 min"
    millis < 3_600_000 -> "${millis / 60_000} min"
    millis < 172_800_000 -> "${millis / 3_600_000} h ${(millis % 3_600_000) / 60_000} min"
    else -> "${millis / 86_400_000} días"
}
internal fun syncHealthLabel(state: String) = when (state) {
    "REJECTED" -> "Envíos rechazados por inconsistencia"; "ATTENTION" -> "Errores de envío, reintentando"
    "STALE" -> "Pendientes sin reportar hace más de 24 h"; "PENDING" -> "Envíos pendientes"
    "NO_REPORT" -> "Sin reporte (app antigua o sin sincronizar)"; else -> "Al día"
}
private fun JsonObject.long(key: String) = get(key)?.takeUnless { it.isJsonNull }?.asLong
private fun JsonObject.number(key: String) = get(key)?.takeUnless { it.isJsonNull }?.asDouble

/**
 * Monitor de seguimiento operativo (doc_dashboards.md §3): technical sync health reported by each phone.
 * No results or metrics: Administration must not see cognitive data.
 */
@Composable
private fun SyncTelemetryPanel(api: ManagementApi, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JsonObject?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    fun load() { scope.launch {
        busy = true; error = null
        try { data = api.call("sync.telemetry") }
        catch (e: CancellationException) { throw e } catch (e: Exception) { error = failureMessage(e) } finally { busy = false }
    } }
    LaunchedEffect(Unit) { load() }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Seguimiento de sincronización", style = MaterialTheme.typography.titleLarge) }
        item { Text("Cada teléfono informa su cola de envío al sincronizar. Un teléfono sin internet no puede informar: revisa la hora del último reporte. Solo datos técnicos, sin resultados.") }
        item { OutlinedButton({ load() }, enabled = enabled && !busy) { Text("Actualizar") } }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        data?.let { result ->
            val summary = result.getAsJsonObject("summary")
            val days = result.get("windowDays").asInt
            item { ReferenceCard {
                Text("Últimos $days días", style = MaterialTheme.typography.titleMedium)
                Text("Tasa de sincronización exitosa: ${summary.number("successRate")?.let { "%.1f %%".format(it * 100) } ?: "sin envíos"}")
                Text("Envíos confirmados: ${summary.get("delivered").asInt} de ${summary.get("attempts").asInt} intentos")
                Text("Latencia de entrega: media ${summary.long("latencyAvgMs")?.let(::durationLabel) ?: "—"} · máxima ${summary.long("latencyMaxMs")?.let(::durationLabel) ?: "—"}")
            } }
            item { ReferenceCard {
                Text("Estado actual", style = MaterialTheme.typography.titleMedium)
                Text("Registros pendientes en cola: ${summary.get("pending").asInt}" +
                    (summary.long("oldestPendingAgeMs")?.takeIf { it > 0 }?.let { " · el más antiguo hace ${durationLabel(it)}" } ?: ""))
                Text("Errores de envío en reintento: ${summary.get("attention").asInt}")
                Text("Rechazados por inconsistencia: ${summary.get("rejected").asInt}")
                Text("Teléfonos que informan: ${summary.get("reporting").asInt} de ${summary.get("workers").asInt} trabajadores activos")
                if (summary.get("stale").asInt > 0) Text("Con pendientes y sin reportar hace más de 24 h: ${summary.get("stale").asInt}", color = MaterialTheme.colorScheme.error)
            } }
            val rows = result.getAsJsonArray("rows").map { it.asJsonObject }
            if (rows.isEmpty()) item { Text("No hay trabajadores activos.") }
            items(rows, key = { it.get("uid").asString }) { row -> ReferenceCard {
                val state = row.get("state").asString
                Text(row.get("name").asString, style = MaterialTheme.typography.titleMedium)
                Text(listOf(row.get("area").asString, syncHealthLabel(state)).filter { it.isNotBlank() }.joinToString(" · "),
                    color = if (state in setOf("REJECTED", "ATTENTION", "STALE")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (row.get("reported").asBoolean) {
                    Text("Pendientes: ${row.get("pending").asInt} · En reintento: ${row.get("attention").asInt} · Rechazados: ${row.get("rejected").asInt}")
                    row.long("oldestPendingAgeMs")?.takeIf { it > 0 }?.let { Text("Pendiente más antiguo: hace ${durationLabel(it)}") }
                    Text("Confirmados ($days días): ${row.get("windowDelivered").asInt} de ${row.get("windowAttempts").asInt} intentos · latencia media ${durationLabel(row.get("latencyAvgMs").asLong)}")
                    Text("Último reporte: ${managementDate(row.get("lastReportMillis").asLong)} · versión de la app ${row.get("appVersionCode").asInt}", style = MaterialTheme.typography.bodySmall)
                }
            } }
        }
    }
}

/** Data from a credential request on the download site, used to pre-fill a new account. */
internal data class AccountPrefill(val name: String, val email: String, val area: String, val employment: String, val role: UserRole)

private fun requestReason(value: String) = when (value) {
    "NEW_ACCOUNT" -> "Cuenta nueva"; "FORGOT_PASSWORD" -> "Olvidó su contraseña"; "ACCOUNT_LOCKED" -> "Cuenta bloqueada"; else -> "Otro motivo"
}
private fun JsonObject.text(key: String) = get(key)?.takeUnless { it.isJsonNull }?.asString.orEmpty()

@Composable
private fun AccessRequestsPanel(api: ManagementApi, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("PENDING") }
    var entries by remember { mutableStateOf<List<JsonObject>>(emptyList()) }; var more by remember { mutableStateOf(false) }
    var responsible by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    var creatingFrom by remember { mutableStateOf<JsonObject?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    fun run(action: suspend () -> Unit) { scope.launch {
        busy = true; error = null
        try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = failureMessage(e) } finally { busy = false }
    } }
    suspend fun refresh(append: Boolean = false) {
        val result = api.call("accessRequests.list", mapOf("status" to status, "after" to if (append) entries.lastOrNull()?.text("id") else null))
        val page = result.getAsJsonArray("requests").map { it.asJsonObject }
        entries = if (append) entries + page else page; more = result.get("more").asBoolean
    }
    suspend fun resolve(row: JsonObject, outcome: String, note: String) {
        api.call("accessRequests.resolve", mapOf("requestId" to row.text("id"), "status" to outcome, "note" to note))
        notice = if (outcome == "ATTENDED") "Solicitud ${row.text("reference")} marcada como atendida." else "Solicitud ${row.text("reference")} rechazada."
        refresh()
    }
    LaunchedEffect(status) { run { refresh() } }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Solicitudes de acceso", style = MaterialTheme.typography.titleLarge)
            Text("Pedidos enviados desde el sitio de descargas. Verifica la identidad de la persona antes de entregar credenciales: el código de la solicitud no es una prueba de identidad.") }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("PENDING" to "Pendientes", "ATTENDED" to "Atendidas", "REJECTED" to "Rechazadas").forEach { (value, label) ->
                FilterChip(status == value, { status = value; notice = null }, label = { Text(label) }, enabled = enabled && !busy)
            }
        } }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        notice?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (!busy && error == null && entries.isEmpty()) item { Text(if (status == "PENDING") "No hay solicitudes pendientes." else "No hay solicitudes en esta lista.") }
        items(entries, key = { it.text("id") }) { row -> ReferenceCard {
            val role = if (row.text("role") == "WELLBEING") UserRole.WELLBEING else UserRole.WORKER
            Text(row.text("name"), style = MaterialTheme.typography.titleMedium)
            Text("${requestReason(row.text("reason"))} · Código ${row.text("reference")}")
            row.getAsJsonArray("otherReferences")?.map { it.asString }?.takeIf { it.isNotEmpty() }?.let {
                Text("Reenviada con los códigos ${it.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
            }
            Text(row.text("email"))
            Text(listOf(role.label, row.text("position"), row.text("area")).filter { it.isNotBlank() }.joinToString(" · "))
            row.text("documentId").takeIf { it.isNotBlank() }?.let { Text("Documento: $it") }
            row.text("message").takeIf { it.isNotBlank() }?.let { Text("Mensaje: $it", style = MaterialTheme.typography.bodySmall) }
            Text(managementDate(row.get("createdAtMillis").asLong), style = MaterialTheme.typography.bodySmall)
            if (status == "PENDING") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (row.text("reason") == "NEW_ACCOUNT") Button({ run {
                    if (responsible.isEmpty()) responsible = api.profiles(api.call("wellbeing.list"))
                    creatingFrom = row
                } }, enabled = enabled && !busy) { Text("Crear cuenta") }
                else Button({ run { resolve(row, "ATTENDED", "Atendida desde Administración") } }, enabled = enabled && !busy) { Text("Marcar atendida") }
                OutlinedButton({ run { resolve(row, "REJECTED", "Rechazada desde Administración") } }, enabled = enabled && !busy) { Text("Rechazar") }
            }
        } }
        if (more) item { OutlinedButton({ run { refresh(true) } }, enabled = enabled && !busy) { Text("Cargar más solicitudes") } }
    }
    creatingFrom?.let { row ->
        val role = if (row.text("role") == "WELLBEING") UserRole.WELLBEING else UserRole.WORKER
        AccountEditor(api, null, responsible, enabled, dismiss = { creatingFrom = null },
            saved = { creatingFrom = null; run { resolve(row, "ATTENDED", "Cuenta creada desde la solicitud") } },
            prefill = AccountPrefill(row.text("name"), row.text("email"), row.text("area"), row.text("position"), role))
    }
}

@Composable
private fun AuditPanel(api: ManagementApi, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<JsonObject>>(emptyList()) }; var more by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    fun load(append: Boolean = false) { scope.launch {
        busy = true; error = null
        try {
            val result = api.call("audit.list", mapOf("after" to if (append) entries.lastOrNull()?.get("id")?.asString else null))
            val page = result.getAsJsonArray("entries").map { it.asJsonObject }
            entries = if (append) entries + page else page; more = result.get("more").asBoolean
        } catch (e: CancellationException) { throw e } catch (e: Exception) { error = failureMessage(e) } finally { busy = false }
    } }
    LaunchedEffect(Unit) { load() }
    LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Auditoría", style = MaterialTheme.typography.titleLarge); Text("Consultas y cambios registrados por el servicio.") }
        item { OutlinedButton({ load() }, enabled = enabled && !busy) { Text("Actualizar") } }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (!busy && error == null && entries.isEmpty()) item { Text("No hay eventos registrados.") }
        items(entries, key = { it.get("id").asString }) { row -> ReferenceCard {
            Text("${auditAction(row.get("action").asString)} · ${auditResult(row.get("result").asString)}")
            Text("Actor: ${row.get("actorUid").asString}"); Text("Objetivo: ${row.get("target").asString}")
            Text(managementDate(row.get("atMillis").asLong))
        } }
        if (more) item { OutlinedButton({ load(true) }, enabled = enabled && !busy) { Text("Cargar más eventos") } }
    }
}

@Composable
internal fun FollowupPanel(api: ManagementApi, workerUid: String, enabled: Boolean) {
    var show by remember(workerUid) { mutableStateOf(false) }
    TextButton({ show = true }, enabled = enabled, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Consultar y añadir seguimientos") }
    if (show) FollowupDialog(api, workerUid, enabled) { show = false }
}

@Composable
private fun FollowupDialog(api: ManagementApi, workerUid: String, enabled: Boolean, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<JsonObject>>(emptyList()) }; var more by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    var operationId by remember { mutableStateOf(UUID.randomUUID().toString()) }; var pendingText by remember { mutableStateOf<String?>(null) }
    suspend fun refresh(append: Boolean = false) {
        val last = entries.lastOrNull()
        val result = api.call("followups.list", mapOf("workerUid" to workerUid, "after" to if (append && last != null) mapOf("id" to last.get("id").asString, "createdAtMillis" to last.get("createdAtMillis").asLong) else null))
        val page = result.getAsJsonArray("followups").map { it.asJsonObject }
        entries = if (append) entries + page else page; more = result.get("more").asBoolean
    }
    fun run(action: suspend () -> Unit) { scope.launch {
        busy = true; error = null
        try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = failureMessage(e) } finally { busy = false }
    } }
    LaunchedEffect(workerUid) { run { refresh() } }
    Dialog(onDismissRequest = { if (!busy) dismiss() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            LazyColumn(Modifier.heightIn(max = 680.dp).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("Seguimientos de Bienestar", style = MaterialTheme.typography.titleLarge) }
                item { OutlinedTextField(text, { if (it.length <= 4000 && pendingText == null) text = it }, label = { Text("Añadir seguimiento propio") }, enabled = enabled && !busy && pendingText == null, minLines = 3) }
                item { Button({ run {
                    val content = pendingText ?: text.trim().also { pendingText = it }
                    api.call("followups.add", mapOf("workerUid" to workerUid, "text" to content, "operationId" to operationId))
                    text = ""; pendingText = null; operationId = UUID.randomUUID().toString(); refresh()
                } }, enabled = enabled && !busy && text.isNotBlank()) { Text(if (pendingText == null) "Añadir seguimiento" else "Reintentar guardado") } }
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                items(entries, key = { it.get("id").asString }) { row -> ReferenceCard {
                    Text(row.get("authorName").asString, style = MaterialTheme.typography.titleMedium)
                    Text(managementDate(row.get("createdAtMillis").asLong)); Text(row.get("text").asString)
                } }
                if (more) item { OutlinedButton({ run { refresh(true) } }, enabled = enabled && !busy) { Text("Cargar seguimientos anteriores") } }
                item { TextButton(dismiss, enabled = !busy) { Text("Cerrar") } }
            }
        }
    }
}
