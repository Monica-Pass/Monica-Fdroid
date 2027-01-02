package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.models.*
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.data.*
import takagi.ru.monica.utils.KeePassCodecSupport

class KeePassFormatUpgradeTest {
    private val credentials = Credentials.from(EncryptedValue.fromString("synthetic fixture"))
    private fun reopen(database: KeePassDatabase): KeePassDatabase {
        val bytes = ByteArrayOutputStream().apply { KeePassCodecSupport.encode(database, this) }
        return KeePassCodecSupport.decode(bytes.toByteArray().inputStream(), credentials)
    }

    @Test fun creationDefaultsAndSwitchesUseIndependentCosts() {
        val form = KeePassCreationForm()
        val options = requireNotNull(form.options())
        assertEquals(KeePassDatabaseCreationOptions(), options)
        val header = (createConfiguredDatabase(credentials, Meta(), options) as KeePassDatabase.Ver4x).header
        assertEquals(FormatVersion(4, 1), header.version)
        assertEquals(KeePassCodecSupport.resolveCipherUuid(KeePassCipherAlgorithm.AES), header.cipherId)
        val kdf = header.kdfParameters as KdfParameters.Argon2
        assertEquals(KdfParameters.Argon2.Variant.Argon2id, kdf.variant)
        assertEquals(8L, kdf.iterations.toLong())
        assertEquals(32L * 1024 * 1024, kdf.memory.toLong())
        assertEquals(2, kdf.parallelism.toInt())
        val legacy = form.copy(cipher = KeePassCipherAlgorithm.CHACHA20, argonIterations = "9",
            format = KeePassFormatVersion.KDBX3)
        assertEquals(KeePassDatabaseCreationOptions(formatVersion = KeePassFormatVersion.KDBX3), legacy.options())
        assertEquals(600_000L, legacy.options()!!.transformRounds)
        val back = legacy.withRounds("720000").copy(format = KeePassFormatVersion.KDBX4)
        assertEquals(9L, back.options()!!.transformRounds)
        assertEquals(KeePassCipherAlgorithm.CHACHA20, back.selectedCipher)
        assertEquals(720000L, back.copy(modernKdf = KeePassKdfAlgorithm.AES_KDF).options()!!.transformRounds)
        assertNull(form.withRounds("0").options())
        assertNull(form.copy(memoryMb = "1025").options())
        assertNull(form.copy(parallelism = "33").options())
    }

    @Test fun legacyUpgradeRemapsCompressedAttachmentsAndChecksHistory() {
        val iconId = UUID.randomUUID()
        val meta = Meta(name = "Source", customIcons = mapOf(iconId to CustomIcon(byteArrayOf(2, 3), null, null)))
        val base = createConfiguredDatabase(credentials, meta, KeePassDatabaseCreationOptions(
            formatVersion = KeePassFormatVersion.KDBX3, transformRounds = 123)) as KeePassDatabase.Ver3x
        val payload = byteArrayOf(0, 3, 5, 8)
        val binary = BinaryData.Uncompressed(false, payload).toCompressed()
        val entry = Entry(UUID.randomUUID(), customIconUuid = iconId, fields = EntryFields(mapOf(
            "Title" to EntryValue.Plain("example"), "custom" to EntryValue.Plain("field"),
            "Password" to EntryValue.Encrypted(EncryptedValue.fromString("fixture")))),
            binaries = listOf(BinaryReference(binary.hash, "example.bin")))
        val group = Group(UUID.randomUUID(), "nested", entries = listOf(entry.copy(history = listOf(entry))))
        val original = base.copy(content = base.content.copy(
            group = base.content.group.copy(groups = listOf(group)),
            deletedObjects = listOf(DeletedObject(UUID.randomUUID(), Instant.ofEpochSecond(123456)))))
            .modifyBinaries { mapOf(binary.hash to binary) }
        val source = reopen(reopen(original))
        assertEquals(FormatVersion(3, 1), source.header.version)
        val target = KeePassFormatUpgrade.prepare(source)
        val actual = reopen(target) as KeePassDatabase.Ver4x
        KeePassFormatUpgrade.verify(target, actual)
        assertEquals(123L, (actual.header.kdfParameters as KdfParameters.Aes).rounds.toLong())
        assertEquals(source.content.deletedObjects, actual.content.deletedObjects)
        assertEquals(source.content.meta.customIcons, actual.content.meta.customIcons)
        val nested = actual.content.group.groups.single()
        assertEquals(group.uuid, nested.uuid)
        val saved = nested.entries.single()
        for (item in listOf(saved, saved.history.single())) {
            assertEquals(entry.uuid, item.uuid)
            assertTrue(item.fields.password is EntryValue.Encrypted)
            assertEquals("fixture", item.fields.password!!.content)
            assertEquals("field", item.fields["custom"]!!.content)
            assertArrayEquals(payload, actual.binaries.getValue(item.binaries.single().hash).getContent())
        }
        val altered = nested.copy(entries = listOf(saved.copy(history = emptyList())))
        assertThrows(IllegalStateException::class.java) {
            KeePassFormatUpgrade.verify(target, actual.copy(content = actual.content.copy(
                group = actual.content.group.copy(groups = listOf(altered)))))
        }
    }

    @Test fun ordinarySavesRetainMinorVersionAndExplicitUpgradeKeepsArgon2d() {
        val db = createConfiguredDatabase(credentials, Meta(name = "Existing"), KeePassDatabaseCreationOptions(
            kdfAlgorithm = KeePassKdfAlgorithm.ARGON2D, transformRounds = 2, memoryBytes = 1024L * 1024 + 4096
        )) as KeePassDatabase.Ver4x
        val source = reopen(db.copy(header = db.header.copy(version = FormatVersion(4, 0))))
        val saved = reopen(source) as KeePassDatabase.Ver4x
        assertEquals(FormatVersion(4, 0), saved.header.version)
        val target = KeePassFormatUpgrade.prepare(saved)
        assertEquals(saved.header.kdfParameters, target.header.kdfParameters)
        val actual = reopen(target)
        KeePassFormatUpgrade.verify(target, actual)
        assertEquals(FormatVersion(4, 1), reopen(actual).header.version)
        assertThrows(IllegalArgumentException::class.java) { KeePassFormatUpgrade.prepare(actual) }
    }
}
