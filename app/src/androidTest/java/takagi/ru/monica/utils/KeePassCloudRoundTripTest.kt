package takagi.ru.monica.utils

import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.*
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class KeePassCloudRoundTripTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun webDavKdbxRoundTripRejectsStaleWriter() = runBlocking {
        val endpoint = requireNotNull(InstrumentationRegistry.getArguments().getString("mdbxWebDavUrl"))
        val path = "kdbx-roundtrip-${UUID.randomUUID()}.kdbx"
        val restore = takagi.ru.monica.repository.Mdbx2RealWebDavInstrumentedTest()
            .configureLoopbackHttpFixture(context, endpoint, UUID.randomUUID().toString())
        val source = WebDavKeePassFileSource(endpoint, "synthetic-fixture", "synthetic-fixture", path,
            AppLocaleStringResolver(context))
        try { exercise(source, path) } finally {
            try { com.thegrizzlylabs.sardineandroid.impl.OkHttpSardine().delete("$endpoint/$path") } finally { restore() }
        }
    }

    private suspend fun exercise(source: WebDavKeePassFileSource, path: String) {
        val credentials = Credentials.from(EncryptedValue.fromString("synthetic-kdbx-password"))
        val created = KeePassDatabase.Ver3x.create("Root", Meta(name = "Cloud fixture"), credentials)
        val base = created.copy(header = created.header.copy(transformRounds = 100U))
        val entryId = UUID.randomUUID()
        fun payload(value: String): ByteArray {
            val entry = Entry(uuid = entryId, fields = EntryFields.of(
                "Title" to EntryValue.Plain("Cloud fixture"),
                "UserName" to EntryValue.Plain("synthetic-user"),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString(value)),
                "otp" to EntryValue.Encrypted(EncryptedValue.fromString("otpauth://totp/fixture?secret=JBSWY3DPEHPK3PXP")),
                "Notes" to EntryValue.Plain("Unicode 备注 · synthetic")
            ))
            val db = base.modifyParentGroup { copy(entries = listOf(entry)) }
            return ByteArrayOutputStream().also { db.encode(it) }.toByteArray()
        }
        val original = payload("original")
        source.createFileInDirectory("", path, original)
        assertArrayEquals(original, source.read())
        val before = source.stat()
        val oldVersion = requireNotNull(before.versionToken)
        val baseHash = WebDavKeePassSupport.sha256Hex(original)
        suspend fun upload(bytes: ByteArray) = source.writeWorkingCopy(
            bytes, WebDavKeePassSupport.sha256Hex(bytes), baseHash, oldVersion, before.remoteId,
            AppLocaleStringResolver(context)
        )
        val edited = payload("edited")
        val receipt = upload(edited).receipt
        val stale = payload("stale")
        val conflict = runCatching { upload(stale) }.exceptionOrNull()
        assertTrue("Stale working copy must be rejected", conflict is takagi.ru.monica.keepass.KeePassSourceChangedException)
        if (receipt.versionToken != oldVersion) {
            assertTrue("Stale version must be rejected", runCatching { source.write(stale, oldVersion) }.isFailure)
        }
        val downloaded = source.read()
        assertArrayEquals(edited, downloaded)
        val entry = KeePassDatabase.decode(downloaded.inputStream(), credentials).content.group.entries.single()
        assertEquals(entryId, entry.uuid)
        assertEquals("edited", entry.fields.getValue("Password").content)
        assertEquals("synthetic-user", entry.fields.getValue("UserName").content)
        assertEquals("Unicode 备注 · synthetic", entry.fields.getValue("Notes").content)
        assertEquals("otpauth://totp/fixture?secret=JBSWY3DPEHPK3PXP", entry.fields.getValue("otp").content)
    }
}
