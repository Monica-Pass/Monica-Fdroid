package takagi.ru.monica.passkey

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.credentialexchange.CxfPasskeyMaterial
import takagi.ru.monica.credentialexchange.TransferFixture
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.repository.Mdbx2NativeReadSessions
import java.security.Signature
import java.util.Base64

class PasskeyAlgorithmsDeviceTest {
    @Test fun registrationMaterialSurvivesProtectedStorageAndNativeReopen() = runBlocking {
        val f = TransferFixture()
        try {
            val db = f.mdbx()
            val algorithms = listOf(-8, -36, -7, -257, -48, -49, -50, -35, -51)
            for (algorithm in algorithms) {
                val pair = PasskeyAlgorithms.generate(algorithm)
                val b64 = Base64.getEncoder()
                val id = Base64.getUrlEncoder().withoutPadding().encodeToString((f.credentialId + algorithm).toByteArray())
                val alias = PasskeyPrivateKeyStore.protectForStorage(f.context, id, f.rpId, f.userHandle,
                    b64.encodeToString(pair.private.encoded))
                val entry = PasskeyEntry(credentialId = id, rpId = f.rpId, rpName = f.prefix,
                    userId = f.userHandle, userName = "Alice", userDisplayName = "Alice",
                    publicKeyAlgorithm = algorithm, publicKey = b64.encodeToString(pair.public.encoded),
                    privateKeyAlias = alias, backupEligible = true, backupState = false, mdbxDatabaseId = db.databaseId)
                f.passkeys.saveCredentialRequest(entry) { true }
                Mdbx2NativeReadSessions.clear()
                val row = f.db.passkeyDao().getAllPasskeysSync().single { it.credentialId == id }
                val stored = f.passkeys.loadCredentialRequest(row) { true }
                assertEquals(algorithm, stored.publicKeyAlgorithm)
                assertEquals(0L, stored.signCount)
                assertEquals(false, stored.backupState)
                val material = PasskeyPrivateKeyStore.resolve(f.context, stored.privateKeyAlias)
                val decoded = requireNotNull(PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(material))
                val derived = requireNotNull(CxfPasskeyMaterial.decode(decoded.pkcs8Bytes, algorithm))
                assertTrue(CxfPasskeyMaterial.matchesPublicKey(derived, pair.public.encoded))
                val wire = takagi.ru.monica.lansync.DevicePasskeyShape.export(f.context, stored)
                val received = takagi.ru.monica.lansync.DevicePasskeyShape.import(f.context, wire, 0L)
                assertEquals(algorithm, received.publicKeyAlgorithm)
                assertEquals(stored.publicKey, received.publicKey)
                wire.getJSONObject("payload").put("public_key_algorithm", if (algorithm == -8) -36 else -8)
                assertTrue(runCatching { takagi.ru.monica.lansync.DevicePasskeyShape.verify(wire) }.isFailure)
                val assertion = ByteArray(69) { it.toByte() }
                val signature = PasskeyPrivateKeySupport.createSignature(decoded.privateKey, algorithm).run {
                    update(assertion)
                    sign()
                }
                val name = PasskeyAlgorithms.mlDsaNames[algorithm] ?: when (algorithm) {
                    -8 -> "Ed25519"
                    -36 -> "SHA512withECDSA"
                    -257 -> "SHA256withRSA"
                    -7 -> "SHA256withECDSA"
                    else -> "SHA384withECDSA"
                }
                assertTrue(Signature.getInstance(name, PasskeyAlgorithms.provider).run {
                    initVerify(pair.public)
                    update(assertion)
                    verify(signature)
                })
                f.passkeys.saveCredentialUsage(stored, PasskeyAlgorithms.nextCounter(stored.signCount)) { true }
                Mdbx2NativeReadSessions.clear()
                val updated = f.db.passkeyDao().getAllPasskeysSync().single { it.credentialId == id }
                val reopened = f.passkeys.loadCredentialRequest(updated) { true }
                assertEquals(0L, reopened.signCount)
                assertEquals(1, reopened.useCount)
                assertTrue(runCatching { f.passkeys.loadCredentialRequest(updated) { false } }.isFailure)
            }
            Mdbx2NativeReadSessions.clear()
            val snapshots = f.mdbx.deviceSyncPasswords(db.databaseId).map { it.data }
                .filter { it.optString("entry_type") == "passkey" }
            assertEquals(algorithms.sorted(), snapshots.map {
                takagi.ru.monica.lansync.DevicePasskeyShape.verify(it)
                it.getJSONObject("payload").getInt("public_key_algorithm")
            }.sorted())
        } finally { f.close() }
    }
}
