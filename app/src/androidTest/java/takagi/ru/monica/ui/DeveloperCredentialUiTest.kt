package takagi.ru.monica.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import takagi.ru.monica.R
import takagi.ru.monica.data.*
import takagi.ru.monica.data.model.*
import takagi.ru.monica.navigation.Screen
import takagi.ru.monica.repository.*
import takagi.ru.monica.ui.components.LocalTemplateNavigation
import takagi.ru.monica.ui.components.LocalTemplateTargets
import takagi.ru.monica.ui.components.TEMPLATE_TARGETS_KEY
import takagi.ru.monica.ui.components.decodeTemplateTargets
import takagi.ru.monica.ui.components.navigateEntryTemplate
import takagi.ru.monica.security.SecurityManager
import takagi.ru.monica.ui.screens.AddEditPasswordScreen
import takagi.ru.monica.ui.screens.AddEditPasswordInitialDraft
import takagi.ru.monica.utils.AppLocaleStringResolver
import takagi.ru.monica.viewmodel.PasswordViewModel

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import java.io.File
import takagi.ru.monica.security.SessionManager
import takagi.ru.monica.ui.screens.PasswordDetailScreen

class DeveloperCredentialUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: PasswordDatabase
    private lateinit var model: PasswordViewModel
    private lateinit var security: SecurityManager
    private var editId by mutableStateOf<Long?>(null)
    private var savedId: Long? = null

    @Before fun setup() {
        runBlocking {
            check(takagi.ru.monica.security.SecureStorageStartup.prepareForEntry(context) is
                takagi.ru.monica.security.SecureStartupResult.Ready)
        }
        SessionManager.markUnlocked()
        db = Room.inMemoryDatabaseBuilder(context, PasswordDatabase::class.java).build()
        security = SecurityManager(context)
        model = PasswordViewModel(PasswordRepository(db.passwordEntryDao(), categoryDao = db.categoryDao()), security,
            customFieldRepository = CustomFieldRepository(db.customFieldDao()), strings = AppLocaleStringResolver(context))
    }
    @After fun cleanup() { model.viewModelScope.cancel(); db.close() }

    private fun awaitTag(tag: String) {
        compose.waitUntil(20000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun type(key: String, text: String) = compose.onNodeWithTag("template_field_" + key)
        .performScrollTo().performTextReplacement(text)
    private fun save(): Long {
        compose.onNodeWithTag("password_editor_save").assertIsEnabled().performClick()
        compose.waitUntil(20000) { savedId != null }
        return requireNotNull(savedId)
    }

    @Test fun serverMenuAndEditPreservePortAndWhitespace() {
        compose.setContent {
            val nav = rememberNavController()
            CompositionLocalProvider(LocalUiSecurityManager provides security,
                LocalTemplateNavigation provides nav::navigateEntryTemplate) {
                MaterialTheme {
                    NavHost(nav, startDestination = "create") {
                        composable("create") {
                            AddEditPasswordScreen(model, passwordId = null, initialStorageExplicit = true,
                                onSwitchToWifi = {}, onNavigateBack = {})
                        }
                        composable(Screen.AddEditPassword.route) { entry ->
                            key(editId) {
                                AddEditPasswordScreen(model, passwordId = editId, initialStorageExplicit = true,
                                    initialLoginType = entry.arguments?.getString("initialType"),
                                    onSaveCompleted = { savedId = it }, onNavigateBack = {})
                            }
                        }
                    }
                }
            }
        }
        val menu = context.getString(R.string.entry_type_chip_content_description)
        compose.waitUntil(15000) { compose.onAllNodesWithContentDescription(menu).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(menu).performClick()
        compose.onNodeWithTag("password_template_SSH_SERVER").performScrollTo().performClick()
        awaitTag("template_field_host")
        compose.onNodeWithTag("password_editor_title").performTextReplacement("Server fixture")
        type("host", "server.example.invalid")
        type("user", "deploy")
        type("password", " secret ")
        type("port", "65536")
        compose.onNodeWithTag("password_editor_save").assertIsNotEnabled()
        type("port", "2222")
        val id = save()
        val saved = runBlocking { model.getPasswordEntryById(id)!! }
        assertEquals("SSH_SERVER", saved.loginType)
        assertEquals("deploy", saved.username)
        assertEquals(" secret ", saved.password)
        compose.runOnIdle { editId = id }
        awaitTag("template_field_port")
        compose.onNodeWithTag("template_field_port").assertTextContains("2222")
        compose.onNodeWithTag("template_field_host").assertTextContains("server.example.invalid")
    }

    @Test fun signingImportEditExportKeepsOriginalBytes() {
        val folder = File(context.cacheDir, "temp_share").apply { mkdirs() }
        val source = File.createTempFile("fixture", ".jks", folder)
        val target = File.createTempFile("export", ".jks", folder)
        val bytes = ByteArray(4097) { it.toByte() }
        source.writeBytes(bytes)
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                val file = if (contract is ActivityResultContracts.OpenDocument) source else target
                dispatchResult(code, FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file))
            }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        var detail by mutableStateOf(false)
        try {
            compose.setContent { key(editId, detail) {
                CompositionLocalProvider(LocalUiSecurityManager provides security, LocalActivityResultRegistryOwner provides owner) {
                    MaterialTheme {
                        if (detail) PasswordDetailScreen(model, passwordId = requireNotNull(editId), biometricEnabled = false,
                            onNavigateBack = {}, onEditPassword = {})
                        else AddEditPasswordScreen(model, passwordId = editId, initialLoginType = "SIGNING_KEYSTORE",
                            initialStorageExplicit = true, onSaveCompleted = { savedId = it }, onNavigateBack = {})
                    }
                }
            } }
            awaitTag("signing_pick")
            compose.onNodeWithTag("password_editor_title").performTextReplacement("Signing fixture")
            compose.onNodeWithTag("signing_pick").performScrollTo().performClick()
            compose.waitUntil(10000) { compose.onAllNodesWithText(source.name).fetchSemanticsNodes().isNotEmpty() }
            type("alias", "release")
            type("storePassword", " store-test ")
            type("keyPassword", " key-test ")
            val id = save()
            val stored = runBlocking { db.passwordEntryDao().getPasswordEntryById(id)!! }
            assertFalse(stored.password.contains("store-test"))
            assertNull(runBlocking { db.passwordEntryDao().getImePasswordRowById(id) })
            assertEquals("release", stored.username)
            assertEquals("SIGNING_KEYSTORE", stored.loginType)
            val fields = runBlocking { db.customFieldDao().getFieldsByEntryIdSync(id) }
            assertFalse(fields.any { it.value.contains("key-test") || it.value.contains("store-test") || it.value.length > 4096 })
            compose.runOnIdle { editId = id; savedId = null }
            awaitTag("signing_pick")
            compose.onNodeWithTag("template_field_alias").assertTextContains("release")
            type("keyPassword", "changed")
            assertEquals(id, save())
            val saved = SigningStore.unpack(runBlocking { model.getPasswordEntryById(id)!! }.password)
            assertEquals("changed", saved.keyPassword)
            assertEquals(" store-test ", saved.storePassword)
            compose.runOnIdle { detail = true }
            awaitTag("signing_export")
            compose.onNodeWithText("changed").assertDoesNotExist()
            compose.onNodeWithTag("signing_export").performScrollTo().performClick()
            compose.waitUntil(10000) { target.length() == bytes.size.toLong() }
            assertArrayEquals(bytes, target.readBytes())
        } finally { source.delete(); target.delete() }
    }
}
