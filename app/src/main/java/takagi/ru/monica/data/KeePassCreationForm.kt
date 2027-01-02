package takagi.ru.monica.data

private const val MIB = 1024L * 1024L
private val defaults = KeePassDatabaseCreationOptions()

/** AES rounds and Argon2 iterations are different units. Keep both while switching formats. */
internal data class KeePassCreationForm(
    val format: KeePassFormatVersion = defaults.formatVersion,
    val cipher: KeePassCipherAlgorithm = defaults.cipherAlgorithm,
    val modernKdf: KeePassKdfAlgorithm = defaults.kdfAlgorithm,
    val aesRounds: String = KeePassDatabaseCreationOptions.DEFAULT_AES_KDF_ROUNDS.toString(),
    val argonIterations: String = defaults.transformRounds.toString(),
    val memoryMb: String = (defaults.memoryBytes / MIB).toString(),
    val parallelism: String = defaults.parallelism.toString()
) {
    val legacy get() = format == KeePassFormatVersion.KDBX3
    val kdf get() = if (legacy) KeePassKdfAlgorithm.AES_KDF else modernKdf
    val aes get() = kdf == KeePassKdfAlgorithm.AES_KDF
    val rounds get() = if (aes) aesRounds else argonIterations
    val ciphers get() = KeePassCipherAlgorithm.entries.filterNot { legacy && it == KeePassCipherAlgorithm.CHACHA20 }
    val selectedCipher get() = if (cipher in ciphers) cipher else KeePassCipherAlgorithm.AES
    fun withRounds(value: String) = if (aes) copy(aesRounds = value) else copy(argonIterations = value)

    fun options(): KeePassDatabaseCreationOptions? {
        val cost = rounds.toLongOrNull()?.takeIf { it > 0 } ?: return null
        if (aes) return KeePassDatabaseCreationOptions(format, selectedCipher, kdf, cost)
        val mb = memoryMb.toLongOrNull()?.takeIf { it in 1L..KeePassDatabaseCreationOptions.MAX_MEMORY_BYTES / MIB } ?: return null
        val lanes = parallelism.toIntOrNull()?.takeIf { it in 1..32 } ?: return null
        if (cost > Int.MAX_VALUE) return null
        return KeePassDatabaseCreationOptions(format, selectedCipher, kdf, cost, mb * MIB, lanes)
    }
}
