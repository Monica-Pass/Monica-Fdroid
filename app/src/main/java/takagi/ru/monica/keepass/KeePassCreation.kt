package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import takagi.ru.monica.data.KeePassDatabaseCreationOptions
import takagi.ru.monica.data.KeePassFormatVersion
import takagi.ru.monica.data.KeePassKdfAlgorithm
import takagi.ru.monica.utils.KeePassCodecSupport

internal fun createConfiguredDatabase(
    credentials: Credentials,
    meta: Meta,
    options: KeePassDatabaseCreationOptions
): KeePassDatabase {
    val normalized = options.normalized()
    return when (normalized.formatVersion) {
        KeePassFormatVersion.KDBX3 -> {
            val base = KeePassDatabase.Ver3x.create(
                rootName = "Root",
                meta = meta,
                credentials = credentials
            )
            base.copy(
                header = base.header.copy(
                    cipherId = KeePassCodecSupport.resolveCipherUuid(normalized.cipherAlgorithm),
                    transformRounds = normalized.transformRounds.toULong()
                )
            )
        }
        KeePassFormatVersion.KDBX4 -> {
            val base = KeePassDatabase.Ver4x.create(
                rootName = "Root",
                meta = meta,
                credentials = credentials
            )
            val saltOrSeed = when (val existing = base.header.kdfParameters) {
                is KdfParameters.Aes -> existing.seed
                is KdfParameters.Argon2 -> existing.salt
            }
            val kdfParameters = when (normalized.kdfAlgorithm) {
                KeePassKdfAlgorithm.AES_KDF -> KdfParameters.Aes(
                    rounds = normalized.transformRounds.toULong(),
                    seed = saltOrSeed
                )
                KeePassKdfAlgorithm.ARGON2D -> KdfParameters.Argon2(
                    variant = KdfParameters.Argon2.Variant.Argon2d,
                    salt = saltOrSeed,
                    parallelism = normalized.parallelism.toUInt(),
                    memory = normalized.memoryBytes.toULong(),
                    iterations = normalized.transformRounds.toULong(),
                    version = 0x13U,
                    secretKey = null,
                    associatedData = null
                )
                KeePassKdfAlgorithm.ARGON2ID -> KdfParameters.Argon2(
                    variant = KdfParameters.Argon2.Variant.Argon2id,
                    salt = saltOrSeed,
                    parallelism = normalized.parallelism.toUInt(),
                    memory = normalized.memoryBytes.toULong(),
                    iterations = normalized.transformRounds.toULong(),
                    version = 0x13U,
                    secretKey = null,
                    associatedData = null
                )
            }
            base.copy(
                header = base.header.copy(
                    cipherId = KeePassCodecSupport.resolveCipherUuid(normalized.cipherAlgorithm),
                    kdfParameters = kdfParameters
                )
            )
        }
    }
}

private val probeLock = Mutex()

// A discarded empty database, never a user password or an open vault.
internal suspend fun measureKeePassOpenMillis(options: KeePassDatabaseCreationOptions): Long =
    withContext(Dispatchers.Default) {
        probeLock.withLock {
            val credentials = Credentials.from(EncryptedValue.fromString(java.util.UUID.randomUUID().toString()))
            val database = createConfiguredDatabase(credentials, Meta(), options)
            val bytes = ByteArrayOutputStream().use { output ->
                KeePassCodecSupport.encode(database, output)
                output.toByteArray()
            }
            currentCoroutineContext().ensureActive()
            val start = System.nanoTime()
            val reopened = KeePassCodecSupport.decode(bytes.inputStream(), credentials)
            val elapsed = System.nanoTime() - start
            check(reopened.content.group.uuid == database.content.group.uuid)
            (elapsed / 1_000_000L).coerceAtLeast(1L)
        }
    }
