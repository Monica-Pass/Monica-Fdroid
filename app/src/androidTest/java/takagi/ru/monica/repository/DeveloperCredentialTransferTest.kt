package takagi.ru.monica.repository

import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.models.EntryValue
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.bitwarden.api.CipherApiResponse
import takagi.ru.monica.bitwarden.crypto.BitwardenCrypto
import takagi.ru.monica.bitwarden.repository.BitwardenRepository
import takagi.ru.monica.bitwarden.service.CipherSyncProcessor
import takagi.ru.monica.credentialexchange.*
import takagi.ru.monica.credentialexchange.ImportDestinationKind.*
import takagi.ru.monica.data.*
import takagi.ru.monica.data.model.*
import takagi.ru.monica.security.SecureStorageStartup
import takagi.ru.monica.security.SecureStartupResult
import takagi.ru.monica.transfer.DatabaseExportSnapshotLoader
import takagi.ru.monica.utils.KeePassKdbxService

class DeveloperCredentialTransferTest {
    private val signing = TemplateCredentialDraft(DeveloperCredential.SIGNING, mapOf("alias" to "release",
        "fileName" to "app.jks", "file" to Base64.getEncoder().encodeToString(ByteArray(8193) { it.toByte() }),
        "storePassword" to " store-test ", "keyPassword" to " key-test "))
    private val ssh = TemplateCredentialDraft(DeveloperCredential.SSH, mapOf("host" to "server.example.invalid",
        "port" to "2022", "user" to "deploy", "password" to " ssh-test ", "fingerprint" to "SHA256:test"))

    private fun scenario(block: suspend TransferFixture.(DatabaseManagerRepository) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(InstrumentationRegistry.getArguments().getString("isolatedPackage") == context.packageName)
        check(SecureStorageStartup.prepareForEntry(context) is SecureStartupResult.Ready)
        val sec = takagi.ru.monica.security.SecurityManager(context)
        val master = "Synthetic Bitwarden settings fixture 325!"
        if (!sec.isMasterPasswordSet()) check(sec.setMasterPassword(master))
        check(sec.unlockVaultWithPassword(master))
        val fixture = TransferFixture()
        val restoreTransport = Mdbx2RealWebDavInstrumentedTest().configureLoopbackHttpFixture(
            context, "http://127.0.0.1/", fixture.prefix)
        try { fixture.block(DatabaseManagerRepository(context)) } finally {
            restoreTransport()
            fixture.close()
        }
    }

    private suspend fun TransferFixture.seed(draft: TemplateCredentialDraft, title: String) {
        val id = db.passwordEntryDao().insertPasswordEntry(PasswordEntry(title = title, website = "",
            loginType = draft.type, username = draft.value(if (draft == ssh) "user" else "alias"),
            password = security.encryptData(draft.secret(""))))
        draft.fields(emptyList()).forEachIndexed { i, field ->
            db.customFieldDao().insert(CustomField(entryId = id, title = field.title, value = field.value, sortOrder = i))
        }
    }

    private suspend fun TransferFixture.verify(target: ImportDestination, title: String, draft: TemplateCredentialDraft) {
        Mdbx2NativeReadSessions.clear()
        if (target.kind == KEEPASS) {
            KeePassKdbxService.invalidateProcessCache(target.databaseId)
            val native = keepassEntries(target.databaseId).single { it.fields["Title"]?.content == title }
            assertTrue(native.fields["Password"] is EntryValue.Encrypted)
        }
        if (target.kind == BITWARDEN) {
            fun dec(value: String) = BitwardenCrypto.decryptToString(value, vaultKey)
            val wire = remote.created.single { !it.has("deletedDate") && dec(it.getString("name")) == title }
            assertEquals(1, wire.getInt("type"))
            assertEquals(0, wire.optJSONArray("attachments")?.length() ?: 0)
            val login = wire.getJSONObject("login")
            assertEquals(draft.value(if (draft == ssh) "password" else "storePassword"), dec(login.getString("password")))
            if (draft == signing) {
                val fields = wire.getJSONArray("fields")
                val parts = (0 until fields.length()).map(fields::getJSONObject).filter {
                    dec(it.getString("name")).startsWith("monica.signing.v1.part.") }
                assertTrue(parts.size > 1 && parts.all { it.getInt("type") == 1 })
                assertEquals(signing.value("file"), parts.joinToString("") { dec(it.getString("value")) })
            }
            val cipher = Json { ignoreUnknownKeys = true }.decodeFromString<CipherApiResponse>(wire.toString())
            val vault = requireNotNull(db.bitwardenVaultDao().getVaultById(target.databaseId))
            val row = importedPasswords(target).single { it.title == title }
            db.passwordEntryDao().deletePasswordEntryById(row.id)
            CipherSyncProcessor(context).syncCipherFromServer(vault, cipher, vaultKey)
        }
        val snapshot = DatabaseExportSnapshotLoader(context).forManager(target, BackupPreferences())
        val row = snapshot.passwords.single { it.title == title && !it.isDeleted }
        assertEquals(target.kind.name, draft.type, row.loginType)
        assertTrue(row.sshKeyData.isEmpty())
        val plain = security.decryptDataIfMonicaCiphertext(row.password)
        val fields = snapshot.fields[row.id].orEmpty().map { CustomFieldDraft(title = it.title, value = it.value) }
        assertFalse(fields.any { it.title.startsWith("monica.signing.") || it.value == " key-test " })
        val read = requireNotNull(TemplateCredentialDraft.load(row.copy(password = plain), fields))
        assertEquals(draft.values, read.values)
        if (draft == signing) assertArrayEquals(SigningStore.from(draft).bytes(), SigningStore.from(read).bytes())
    }

    private fun routes(first: ImportDestinationKind, second: ImportDestinationKind, third: ImportDestinationKind) = scenario { repo ->
        val dbs = listOf(ImportDestination.Local, keepass(), mdbx(), bitwarden()).associateBy { it.kind }
        remote.rejectAttachments = true
        val route = listOf(LOCAL, first, second, third, LOCAL)
        for (copy in listOf(true, false)) for (draft in if (first == BITWARDEN) listOf(signing, ssh) else listOf(ssh, signing)) {
            val title = "$prefix-$copy-" + draft.type
            seed(draft, title)
            for ((from, to) in route.zipWithNext()) {
                val source = DatabaseManagerLocation(dbs.getValue(from))
                val target = DatabaseManagerLocation(dbs.getValue(to))
                val id = repo.browse(source).nodes.single { it.name == title }.id
                val report = repo.transfer(source, target, setOf(id), copy)
                assertEquals("$from -> $to copy=$copy " + draft.type + report.failures, 1, report.completed)
                if (to == BITWARDEN || (from == BITWARDEN && !copy)) {
                    val bw = BitwardenRepository.getInstance(context)
                    val sync = bw.sync(dbs.getValue(BITWARDEN).databaseId)
                    assertTrue("$from -> $to copy=$copy " + draft.type + " " + sync.javaClass.simpleName,
                        sync is BitwardenRepository.SyncResult.Success)
                }
                verify(target.database, title, draft)
                if (copy) {
                    assertTrue(repo.browse(source).nodes.any { it.id == id })
                    if (from == LOCAL) {
                        // Remove only this test seed after verifying the copy, so the last leg
                        // cannot accidentally pass by finding the original local entry.
                        verify(ImportDestination.Local, title, draft)
                        val seed = importedPasswords(ImportDestination.Local).single { it.title == title }
                        db.passwordEntryDao().deletePasswordEntryById(seed.id)
                    }
                } else if (from == KEEPASS) assertTrue(repo.keepass.openNativeBrowser(source.database.databaseId).getOrThrow()
                    .entries.single { it.identity.entryUuid.toString() == id }.isInRecycleBin)
                else assertFalse(repo.browse(source).nodes.any { it.id == id })
            }
        }
    }

    @Test fun replaceSigningFileWithoutLeavingOldPartsOrHistory() = scenario { repo ->
        val target = bitwarden()
        val title = prefix + "-replace"
        remote.rejectAttachments = true
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                if (request.method != "PUT" || !request.path.orEmpty().matches(Regex("/ciphers/[^/]+"))) {
                    return remote.dispatch(request)
                }
                val id = request.path!!.substringAfterLast('/')
                val updated = org.json.JSONObject(request.body.readUtf8()).put("id", id)
                    .put("revisionDate", "2026-09-17T00:00:00.000Z").put("creationDate", "2026-09-16T00:00:00.000Z")
                synchronized(remote.created) {
                    check(remote.created.single().getString("id") == id)
                    remote.created[0] = updated
                }
                return okhttp3.mockwebserver.MockResponse().setBody(updated.toString())
            }
        }
        seed(signing, title)
        val local = DatabaseManagerLocation(ImportDestination.Local)
        val id = repo.browse(local).nodes.single { it.name == title }.id
        assertEquals(1, repo.transfer(local, DatabaseManagerLocation(target), setOf(id), true).completed)
        val bw = BitwardenRepository.getInstance(context)
        assertTrue(bw.sync(target.databaseId) is BitwardenRepository.SyncResult.Success)
        val row = importedPasswords(target).single()
        val replacement = signing.change("fileName", "next.p12").change("file", "AAEC").change("keyPassword", "another-test")
        db.passwordEntryDao().update(row.copy(password = security.encryptData(replacement.secret("")),
            bitwardenLocalModified = true, updatedAt = java.util.Date()))
        assertTrue(bw.sync(target.databaseId) is BitwardenRepository.SyncResult.Success)
        val wire = remote.created.single()
        assertEquals(0, wire.optJSONArray("passwordHistory")?.length() ?: 0)
        assertTrue(remote.attachmentCreates.isEmpty())
        verify(target, title, replacement)
    }

    @Test fun viaKeePass() = routes(KEEPASS, MDBX, BITWARDEN)
    @Test fun viaMdbx() = routes(MDBX, BITWARDEN, KEEPASS)
    @Test fun viaBitwarden() = routes(BITWARDEN, KEEPASS, MDBX)
    @Test fun viaKeePassThenCloud() = routes(KEEPASS, BITWARDEN, MDBX)
    @Test fun viaMdbxThenKeePass() = routes(MDBX, KEEPASS, BITWARDEN)
    @Test fun reverseOrder() = routes(BITWARDEN, MDBX, KEEPASS)
    @Test fun unavailableDestinationKeepsSource() = scenario { repo ->
        val source = DatabaseManagerLocation(ImportDestination.Local)
        val target = DatabaseManagerLocation(bitwarden(unlocked = false))
        for (draft in listOf(ssh, signing)) {
            val title = prefix + draft.type
            seed(draft, title)
            val id = repo.browse(source).nodes.single { it.name == title }.id
            val attempt = runCatching { repo.transfer(source, target, setOf(id), false) }
            assertTrue(attempt.exceptionOrNull() is IllegalStateException || attempt.getOrNull()?.completed == 0)
            verify(source.database, title, draft)
            assertTrue(remote.created.isEmpty())
        }
    }
}
