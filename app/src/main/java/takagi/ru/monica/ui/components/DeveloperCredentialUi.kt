package takagi.ru.monica.ui.components

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import java.util.Base64
import kotlinx.coroutines.*
import takagi.ru.monica.R
import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.CustomFieldDraft
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.model.DeveloperCredential
import takagi.ru.monica.data.model.SigningStore
import takagi.ru.monica.data.model.TemplateCredentialDraft
import takagi.ru.monica.security.SessionManager
import takagi.ru.monica.utils.ClipboardUtils

private data class Field(val id: String, val label: Int, val secret: Boolean = false)
private val serverFields = listOf(Field("host", R.string.bitwarden_server_base), Field("port", R.string.dev_port),
    Field("user", R.string.username), Field("password", R.string.password, true), Field("fingerprint", R.string.content_block_fingerprint))
private val signingFields = listOf(Field("alias", R.string.dev_alias), Field("storePassword", R.string.dev_store_password, true),
    Field("keyPassword", R.string.dev_key_password, true))

private fun authorized(generation: Long) = SessionManager.isUnlocked.value && SessionManager.lockGeneration.value == generation

@Composable
private fun RevealButton(visible: Boolean, toggle: () -> Unit) {
    IconButton(onClick = toggle) {
        Icon(if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
            stringResource(if (visible) R.string.hide_password else R.string.show_password))
    }
}

@Composable
internal fun DeveloperCredentialEditor(draft: TemplateCredentialDraft, onChange: (TemplateCredentialDraft) -> Unit, enabled: Boolean) {
    val signing = draft.type == DeveloperCredential.SIGNING
    val fields = if (signing) signingFields else serverFields
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (signing) SigningFile(draft, onChange, enabled)
        fields.forEachIndexed { index, field ->
            val id = field.id
            val value = draft.value(id)
            var visible by remember(id) { mutableStateOf(false) }
            if (field.secret) SecretLifecycleLockGuard(visible, id) { visible = false }
            val invalid = id == "port" && value.toIntOrNull() !in 1..65535
            OutlinedTextField(value = value, onValueChange = { onChange(draft.change(id, it)) },
                modifier = Modifier.fillMaxWidth().testTag("template_field_" + id), enabled = enabled,
                saveTextState = false, singleLine = true, shape = entryGroupShape(index, fields.size),
                label = { Text(stringResource(field.label)) }, isError = invalid,
                keyboardOptions = KeyboardOptions(keyboardType = when {
                    field.secret -> KeyboardType.Password
                    id == "port" -> KeyboardType.Number
                    id == "host" -> KeyboardType.Uri
                    else -> KeyboardType.Text
                }),
                visualTransformation = if (field.secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
                trailingIcon = if (field.secret) ({ RevealButton(visible) { visible = !visible } }) else null)
            if (invalid) Text(stringResource(R.string.dev_port_error), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun SigningFile(draft: TemplateCredentialDraft, edit: ((TemplateCredentialDraft) -> Unit)?, enabled: Boolean) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(draft)
    val change by rememberUpdatedState(edit)
    val active by rememberUpdatedState(enabled)
    var generation by remember { mutableLongStateOf(-1L) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val importing = edit != null
    val fileName = draft.value("fileName")
    val result: (android.net.Uri?) -> Unit = { uri ->
        val started = generation
        generation = -1L
        if (uri != null && authorized(started) && active) scope.launch {
            busy = true
            try {
                require(uri.scheme == "content")
                if (importing) {
                    val file = withContext(Dispatchers.IO) {
                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(0) else null
                        } ?: error("Missing filename")
                        val bytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBytesLimited(SigningStore.MAX_BYTES) }
                        SigningStore(name, Base64.getEncoder().encodeToString(bytes), "", "").also { it.bytes() }
                    }
                    if (active && authorized(started)) change?.invoke(latest.change("fileName", file.fileName).change("file", file.file))
                } else {
                    val bytes = SigningStore.from(draft).bytes()
                    try {
                        withContext(Dispatchers.IO) {
                            ensureActive()
                            check(authorized(started))
                            requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                                ensureActive()
                                check(authorized(started))
                                it.write(bytes)
                            }
                        }
                    } finally { bytes.fill(0) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), result)
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream"), result)
    if (fileName.isNotEmpty()) Text(fileName, style = MaterialTheme.typography.titleMedium)
    FilledTonalButton(modifier = Modifier.testTag(if (importing) "signing_pick" else "signing_export"),
        enabled = enabled && !busy && generation < 0, onClick = {
            failed = false
            generation = SessionManager.lockGeneration.value
            try {
                if (importing) open.launch(arrayOf("*/*")) else create.launch(fileName)
            } catch (_: android.content.ActivityNotFoundException) { generation = -1L; failed = true }
        }) {
        Icon(if (importing) Icons.Default.FolderOpen else Icons.Default.SaveAlt, null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (importing) R.string.send_select_file else R.string.export))
    }
    if (importing) Text(stringResource(R.string.dev_file_hint), style = MaterialTheme.typography.bodySmall)
    if (failed) Text(stringResource(R.string.dev_file_error), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun DeveloperCredentialDetail(entry: PasswordEntry, plain: String?, fields: List<CustomField>) {
    val context = LocalContext.current
    val draft = remember(entry, plain, fields) {
        runCatching { TemplateCredentialDraft.load(entry.copy(password = plain.orEmpty()), fields.map(CustomFieldDraft::fromCustomField)) }.getOrNull()
    }
    if (draft == null || (plain == null && entry.password.isNotEmpty())) {
        Text(stringResource(R.string.content_block_preserved))
        return
    }
    val signing = draft.type == DeveloperCredential.SIGNING
    key(entry.id, draft) {
        Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (signing) R.string.dev_signing else R.string.dev_ssh), style = MaterialTheme.typography.titleLarge)
                if (signing) SigningFile(draft, null, true)
                for (field in if (signing) signingFields else serverFields) {
                    val value = draft.value(field.id)
                    if (value.isEmpty()) continue
                    val label = stringResource(field.label)
                    var visible by remember(field.id) { mutableStateOf(false) }
                    if (field.secret) SecretLifecycleLockGuard(visible, field.id) { visible = false }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text(if (field.secret && !visible) "\u2022".repeat(8) else value)
                        }
                        if (field.secret) RevealButton(visible) { visible = !visible }
                        IconButton(onClick = { ClipboardUtils.copyToClipboard(context, value, label, sensitive = true) }) {
                            Icon(Icons.Default.ContentCopy, stringResource(R.string.copy) + " " + label)
                        }
                    }
                }
            }
        }
    }
}
