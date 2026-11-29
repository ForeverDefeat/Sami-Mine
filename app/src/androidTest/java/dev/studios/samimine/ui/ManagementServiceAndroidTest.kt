package dev.studios.samimine.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import dev.studios.samimine.data.remote.*
import dev.studios.samimine.domain.model.UserProfile
import dev.studios.samimine.ui.screens.access.AdministrationPanel
import dev.studios.samimine.ui.theme.SamiMineTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.*
import org.junit.Assert.*

/** Runs with the isolated demo Auth/Firestore/Functions emulators, never production accounts. */
class ManagementServiceAndroidTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var auth: FirebaseAuth
    private lateinit var api: ManagementApi
    @Before fun setup() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("managementService") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = FirebaseApp.getApps(context).firstOrNull { it.name == "management-service-test" }
            ?: FirebaseApp.initializeApp(context, FirebaseOptions.Builder(FirebaseApp.getInstance().options).setProjectId("demo-samimine").build(), "management-service-test")
        auth = FirebaseAuth.getInstance(app)
        auth.useEmulator("127.0.0.1", 19099)
        PilotEnvironment.managementEmulatorHost = "127.0.0.1:15001"
        auth.signInWithEmailAndPassword("admin@demo.test", "Demo123456789!").await()
        api = ManagementApi(auth)
    }
    @After fun cleanup() { if (::auth.isInitialized) auth.signOut(); PilotEnvironment.managementEmulatorHost = null }
    private fun waitText(label: String) = compose.waitUntil(30000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    private fun waitEnabled(label: String) = compose.waitUntil(30000) { runCatching { compose.onNodeWithText(label).assertIsEnabled() }.isSuccess }
    private fun scrollTo(label: String) = compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
    private fun screenshot(name: String) {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), name)
        file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun androidCreatesAnAccountAndLoadsOperationalDashboardAndAudit() = runBlocking<Unit> {
        val actor: UserProfile = api.profiles(api.call("users.list")).first { it.uid == "admin" }
        compose.setContent { SamiMineTheme { AdministrationPanel(api, actor, true) } }
        waitText("Crear cuenta")
        compose.waitUntil(30000) { runCatching { compose.onNodeWithText("Crear cuenta").assertIsEnabled() }.isSuccess }
        compose.onNodeWithText("Crear cuenta").performClick()
        compose.onNodeWithText("Nombre").performTextInput("Cuenta desde Android")
        compose.onNodeWithText("Correo").performTextInput("android.created@demo.test")
        compose.onNodeWithText("Contraseña inicial (12 caracteres mínimo)").performTextInput("AndroidInitial123!")
        compose.onNodeWithText("Guardar").performScrollTo().performClick()
        compose.waitUntil(30000) { compose.onAllNodesWithText("Guardar").fetchSemanticsNodes().isEmpty() }
        waitEnabled("Crear cuenta")
        scrollTo("Cuenta desde Android")
        compose.onNodeWithText("Cuenta desde Android").assertExists()
        assertEquals(1, api.profiles(api.call("users.list")).count { it.name == "Cuenta desde Android" })
        compose.onNodeWithText("Indicadores").performClick()
        waitEnabled("Aplicar filtros")
        scrollTo("Trabajadores: 2 / 2")
        compose.onNodeWithText("Trabajadores: 2 / 2").assertExists()
        screenshot("management-dashboard.png")
        compose.onNodeWithText("Auditoría", substring = false).performClick()
        waitEnabled("Actualizar")
        scrollTo("Crear cuenta · Completado")
        compose.onNodeWithText("Crear cuenta · Completado").assertExists()
        screenshot("management-audit.png")
        compose.onNodeWithText("Consultar y añadir seguimientos").assertDoesNotExist()
    }
}
