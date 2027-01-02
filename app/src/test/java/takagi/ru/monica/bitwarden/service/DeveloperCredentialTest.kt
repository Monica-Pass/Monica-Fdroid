package takagi.ru.monica.bitwarden.service

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.data.CustomFieldDraft
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.model.*

class DeveloperCredentialTest {
    private val entry = PasswordEntry(title = "Sample", username = "build", password = "", website = "")
    private val marker = BitwardenPlainCustomField(DeveloperCredential.MARKER, DeveloperCredential.SIGNING, 0)
    private fun store(size: Int) = SigningStore("release.jks", Base64.getEncoder().encodeToString(ByteArray(size) { it.toByte() }),
        " store pass ", " key pass ")
    private fun fields(s: SigningStore) = listOf(marker) + BitwardenDeveloperCredential.encode(s.pack()).map {
        assertEquals(1, it.type)
        BitwardenPlainCustomField(it.name, it.value, it.type)
    }

    @Test fun serverKeepsIdentityAndOptionalPassword() {
        val draft = TemplateCredentialDraft.load(entry, emptyList(), DeveloperCredential.SSH)!!
            .change("host", "2001:db8::1").change("fingerprint", "SHA256:fixture")
        assertTrue(draft.valid())
        assertEquals("22", draft.value("port"))
        for (port in listOf("0", "65536", "-1", "")) assertFalse(draft.change("port", port).valid())
        assertFalse(draft.change("host", "ssh://test").valid())
        val fields = draft.fields(listOf(CustomFieldDraft(title = "team", value = "QA")))
        assertEquals(draft.values, TemplateCredentialDraft.load(entry.copy(id = 1), fields)!!.values)
        assertEquals("QA", draft.fields(fields).single { it.title == "team" }.value)
    }

    @Test fun fileAndPasswordsAreOnlyInTheSecretColumn() {
        for (size in listOf(1, 1200, 1201, 32768)) {
            val s = store(size)
            val restored = BitwardenDeveloperCredential.restore(s.storePassword, fields(s).reversed())
            assertArrayEquals(s.bytes(), SigningStore.unpack(restored).bytes())
            val draft = TemplateCredentialDraft.load(entry.copy(id = 1, password = restored),
                listOf(CustomFieldDraft(title = marker.name!!, value = marker.value!!)))!!
            assertEquals("build", draft.value("alias"))
            assertEquals(s, SigningStore.from(draft))
            assertEquals(DeveloperCredential.SIGNING, draft.fields(emptyList()).single().value)
            assertEquals(s.copy(keyPassword = "changed"), SigningStore.unpack(draft.change("keyPassword", "changed").secret("")))
        }
    }

    @Test fun rejectIncompleteMixedOrCorruptFiles() {
        val valid = fields(store(4200))
        for (bad in listOf(valid.drop(1), valid.dropLast(1), valid + valid.last(), valid + marker,
            valid.dropLast(1) + valid.last().copy(type = 0), valid.dropLast(1) + valid.last().copy(value = "AAAA"),
            valid + marker.copy(name = "monica.signing.v1.unrecognized"))) {
            assertTrue(runCatching { BitwardenDeveloperCredential.restore("password", bad) }.isFailure)
        }
        assertTrue(runCatching { BitwardenDeveloperCredential.restore("", emptyList(), DeveloperCredential.SIGNING) }.isFailure)
        for (invalid in listOf(store(0), store(32769), store(1).copy(fileName = "../release.jks"))) {
            assertTrue(runCatching { invalid.pack() }.isFailure)
        }
    }
}
