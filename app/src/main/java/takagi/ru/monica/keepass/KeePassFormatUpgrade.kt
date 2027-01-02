package takagi.ru.monica.keepass

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.header.DatabaseInnerHeader
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.FormatVersion
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.TimeData
import app.keemobile.kotpass.models.CustomDataValue
import java.time.Instant

/** Explicit format conversion only. No change to the user's cipher, credentials or KDF cost. */
internal object KeePassFormatUpgrade {
    // KDBX 3 XML can carry fractional seconds. KDBX 4 stores whole seconds since AD 1.
    private fun Instant.secondsOnly() = Instant.ofEpochSecond(epochSecond)
    private fun TimeData.secondsOnly() = copy(
        creationTime = creationTime?.secondsOnly(), lastAccessTime = lastAccessTime?.secondsOnly(),
        lastModificationTime = lastModificationTime?.secondsOnly(), locationChanged = locationChanged?.secondsOnly(),
        expiryTime = expiryTime?.secondsOnly()
    )
    private fun Map<String, CustomDataValue>.secondsOnly() = mapValues { (_, item) ->
        item.copy(lastModified = item.lastModified?.secondsOnly())
    }

    fun prepare(source: KeePassDatabase, sourceBytes: Long = 0L): KeePassDatabase.Ver4x = when (source) {
        is KeePassDatabase.Ver4x -> {
            require(source.header.version == FormatVersion(4, 0))
            source.copy(header = source.header.copy(version = FormatVersion(4, 1)))
        }
        is KeePassDatabase.Ver3x -> {
            require(source.header.version == FormatVersion(3, 1))
            // V3 references hash the stored (possibly gzip-compressed) bytes. V4's
            // inner header stores the uncompressed payload, so remap history too.
            val payloads = source.binaries.mapValues { (_, binary) ->
                when (binary) {
                    is BinaryData.Compressed -> {
                        // A small gzip stream can expand far beyond the encrypted file size.
                        val output = java.io.ByteArrayOutputStream()
                        binary.inputStream().use { input ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                check(KeePassWritePreflight.evaluateRuntime(sourceBytes, output.size().toLong() + count).allowed)
                                output.write(buffer, 0, count)
                            }
                        }
                        BinaryData.Uncompressed(binary.memoryProtection, output.toByteArray())
                    }
                    is BinaryData.Uncompressed -> binary
                }
            }
            val byHash = payloads.values.associateBy { it.hash }
            require(byHash.size == payloads.size)
            fun convertEntry(entry: Entry): Entry = entry.copy(
                times = entry.times?.secondsOnly(), customData = entry.customData.secondsOnly(),
                binaries = entry.binaries.map { ref -> ref.copy(hash = payloads.getValue(ref.hash).hash) },
                history = entry.history.map(::convertEntry)
            )
            fun convertGroup(group: Group): Group = group.copy(
                times = group.times?.secondsOnly(), customData = group.customData.secondsOnly(),
                entries = group.entries.map(::convertEntry), groups = group.groups.map(::convertGroup)
            )
            val content = source.modifyBinaries { emptyMap() }.content
            val header = DatabaseHeader.Ver4x.create().copy(
                cipherId = source.header.cipherId,
                compression = source.header.compression,
                kdfParameters = KdfParameters.Aes(rounds = source.header.transformRounds, seed = source.header.transformSeed)
            )
            KeePassDatabase.Ver4x(source.credentials, header,
                content.copy(
                    meta = with(content.meta) {
                        copy(headerHash = null, settingsChanged = settingsChanged?.secondsOnly(),
                            nameChanged = nameChanged?.secondsOnly(), descriptionChanged = descriptionChanged?.secondsOnly(),
                            defaultUserChanged = defaultUserChanged?.secondsOnly(), masterKeyChanged = masterKeyChanged?.secondsOnly(),
                            recycleBinChanged = recycleBinChanged?.secondsOnly(),
                            entryTemplatesGroupChanged = entryTemplatesGroupChanged?.secondsOnly(),
                            customIcons = customIcons.mapValues { (_, icon) -> icon.copy(lastModified = icon.lastModified?.secondsOnly()) },
                            customData = customData.secondsOnly())
                    },
                    group = convertGroup(content.group),
                    deletedObjects = content.deletedObjects.map { it.copy(deletionTime = it.deletionTime.secondsOnly()) }
                ),
                DatabaseInnerHeader.create().copy(binaries = byHash))
        }
    }

    fun verify(expected: KeePassDatabase.Ver4x, actual: KeePassDatabase) {
        check(actual is KeePassDatabase.Ver4x && actual.header.version == FormatVersion(4, 1))
        val kdf = when (val params = actual.header.kdfParameters) {
            is KdfParameters.Aes -> params.copy(seed = (expected.header.kdfParameters as KdfParameters.Aes).seed)
            is KdfParameters.Argon2 -> params.copy(salt = (expected.header.kdfParameters as KdfParameters.Argon2).salt)
        }
        // Signature is not a data class: compare both magic values by content.
        val before = expected.header
        val after = actual.header
        check(before.signature.base == after.signature.base && before.signature.secondary == after.signature.secondary)
        check(before.cipherId == after.cipherId && before.compression == after.compression)
        check(before.kdfParameters == kdf && before.publicCustomData == after.publicCustomData)
        val first = expected.content
        val second = actual.content
        check(first.deletedObjects == second.deletedObjects)
        check(first.meta == second.meta)
        check(expected.binaries.keys == actual.binaries.keys)
        expected.binaries.forEach { (hash, data) ->
            val other = actual.binaries.getValue(hash)
            check(data.memoryProtection == other.memoryProtection && data.rawContent.contentEquals(other.rawContent))
        }
        fun verifyGroup(a: Group, b: Group) {
            check(a == b.copy(groups = a.groups, entries = a.entries))
            check(a.entries.size == b.entries.size && a.groups.size == b.groups.size)
            a.entries.forEachIndexed { i, entry -> check(KeePassLosslessTransfer.entriesEquivalent(entry, b.entries[i])) }
            a.groups.forEachIndexed { i, group -> verifyGroup(group, b.groups[i]) }
        }
        verifyGroup(first.group, second.group)
    }
}
