package takagi.ru.monica.credentialexchange

import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.EntryValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.keepass.KeePassDxPasskeyCodec
import takagi.ru.monica.passkey.PasskeyAlgorithms
import takagi.ru.monica.passkey.PasskeyPrivateKeyStore
import takagi.ru.monica.passkey.PasskeyPrivateKeySupport
import takagi.ru.monica.utils.KeePassKdbxService
import java.security.Signature
import java.util.Base64

class PasskeyVaultInteropTest {
    @Test fun foreignPrfBlocksPartialExportAndStaleEditsWithoutChangingTheFile() = runBlocking {
        val f = TransferFixture()
        try { with(f) {
            val destination = keepass()
            val id = destination.databaseId
            importer.importExchange(decoded(), destination)
            val service = KeePassKdbxService(context, db.localKeePassDatabaseDao(), security)
            val row = service.readPasskeyEntries(id).getOrThrow().single()
            val file = keepassFile(id)
            val database = file.inputStream().use {
                KeePassDatabase.decode(it, Credentials.from(EncryptedValue.fromString("Synthetic transfer fixture password")))
            }
            val changed = database.modifyParentGroup {
                copy(entries = entries.map { entry ->
                    if (!entry.fields.containsKey(KeePassDxPasskeyCodec.FIELD_PRIVATE_KEY)) entry else
                        entry.copy(fields = entry.fields + (KeePassDxPasskeyCodec.FIELD_PRF to
                            EntryValue.Encrypted(EncryptedValue.fromString("foreign-extension"))))
                })
            }
            file.outputStream().use { changed.encode(it) }
            KeePassKdbxService.invalidateProcessCache(id)
            val before = file.readBytes()
            assertTrue(service.readPasskeyEntries(id).getOrThrow().isEmpty())
            assertTrue(service.readPasskeyEntries(id, requireComplete = true).isFailure)
            assertTrue(runCatching { CredentialExchangeExporter(context).prepare(destination, setOf("passkey")) }.isFailure)
            assertTrue(service.updatePasskey(id, row.copy(notes = "stale")).isFailure)
            assertTrue(service.deletePasskeys(id, listOf(row)).isFailure)
            assertArrayEquals(before, file.readBytes())
        } } finally { f.close() }
    }

    @Test fun exchangeToKeePassEditReopenAndRestoreEncryptedBackupToMdbx() = runBlocking {
        for (alg in listOf(-8, -36)) {
            val f = TransferFixture()
            try { with(f) {
                val pair = PasskeyAlgorithms.generate(alg)
                val material = requireNotNull(CxfPasskeyMaterial.decode(pair.private.encoded))
                val sample = decoded().items.single()
                val key = sample.passkeys.single().copy(algorithm = alg, publicKey = material.cosePublicKey,
                    key = CxfCredentialCodec.base64Url(pair.private.encoded))
                val wire = CxfCredentialCodec.encode(listOf(sample.copy(logins = emptyList(), passkeys = listOf(key))),
                    "fixture", setOf("passkey"))
                val exchange = CxfCredentialCodec.decode(wire)
                assertEquals(alg, exchange.items.single().passkeys.single().algorithm)
                val blocked = ImportDestination(ImportDestinationKind.BITWARDEN, 1L).eligibleExchange(exchange)
                assertTrue(blocked.items.single().passkeys.isEmpty())
                assertEquals(1, blocked.skipped.values.sum())
                val kp = keepass()
                val id = kp.databaseId
                assertEquals(1, importer.importExchange(exchange, kp).imported)
                val service = KeePassKdbxService(context, db.localKeePassDatabaseDao(), security)
                val original = service.readPasskeyEntries(id).getOrThrow().single()
                assertEquals(alg, original.publicKeyAlgorithm)
                val pem = KeePassDxPasskeyCodec.FIELD_PRIVATE_KEY
                val before = keepassEntries(id).single { it.fields.containsKey(pem) }.fields
                service.updatePasskey(id, original.copy(notes = "updated")).getOrThrow()
                KeePassKdbxService.invalidateProcessCache(id)
                val reopened = service.readPasskeyEntries(id).getOrThrow().single()
                assertEquals("updated", reopened.notes)
                assertEquals(original.credentialId, reopened.credentialId)
                assertEquals(original.userId, reopened.userId)
                assertEquals(original.signCount, reopened.signCount)
                val after = keepassEntries(id).single { it.fields.containsKey(pem) }.fields
                for ((name, value) in before) if (name.startsWith("KPEX_")) {
                    assertTrue(name, value.content == after.getValue(name).content)
                }
                fun verify(encoded: String?) {
                    val decodedKey = requireNotNull(PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(encoded))
                    val data = ByteArray(69) { it.toByte() }
                    val signer = PasskeyPrivateKeySupport.createSignature(decodedKey.privateKey, alg)
                    signer.update(data)
                    val signed = signer.sign()
                    val verifier = Signature.getInstance(if (alg == -8) "Ed25519" else "SHA512withECDSA", PasskeyAlgorithms.provider)
                    verifier.initVerify(pair.public)
                    verifier.update(data)
                    assertTrue(verifier.verify(signed))
                }
                verify(PasskeyPrivateKeyStore.resolve(context, reopened.privateKeyAlias))
                verify(after.getValue(pem).content)
                val archive = model.prepareZipBackup(backupEncryptionPassword = "Fixture backup password", source = kp).getOrThrow().first
                try {
                    val target = mdbx()
                    assertTrue(model.importZipBackup(android.net.Uri.fromFile(archive), "Fixture backup password", target).getOrThrow() > 0)
                    val exported = CredentialExchangeExporter(context).prepare(target, setOf("passkey"))
                    val restored = CxfCredentialCodec.decode(exported.json).items.flatMap { it.passkeys }.single()
                    assertEquals(alg, restored.algorithm)
                    assertEquals(credentialId, restored.credentialId)
                    verify(Base64.getEncoder().encodeToString(Base64.getUrlDecoder().decode(restored.key)))
                } finally { archive.delete() }
            } } finally { f.close() }
        }
    }
}
