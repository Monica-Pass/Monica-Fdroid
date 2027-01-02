package takagi.ru.monica.keepass

import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import takagi.ru.monica.credentialexchange.CxfPasskeyMaterial
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.EntryValue
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.passkey.PasskeyCredentialIdCodec
import takagi.ru.monica.passkey.PasskeyPrivateKeySupport
import takagi.ru.monica.passkey.PasskeyRpIdNormalizer

object KeePassDxPasskeyCodec {
    private val unavailable = MutableStateFlow(emptySet<Long>())
    internal val unavailableDatabases = unavailable.asStateFlow()
    internal fun reportAvailability(databaseId: Long, limited: Boolean) {
        unavailable.update { if (limited) it + databaseId else it - databaseId }
    }

    const val LEGACY_USERNAME = "KPXC_PASSKEY_USERNAME"
    const val LEGACY_ID = "KPEX_PASSKEY_GENERATED_USER_ID"
    const val FIELD_PRF = "KPEX_PASSKEY_PRF"
    const val FIELD_USERNAME = "KPEX_PASSKEY_USERNAME"
    const val FIELD_PRIVATE_KEY = "KPEX_PASSKEY_PRIVATE_KEY_PEM"
    const val FIELD_CREDENTIAL_ID = "KPEX_PASSKEY_CREDENTIAL_ID"
    const val FIELD_USER_HANDLE = "KPEX_PASSKEY_USER_HANDLE"
    const val FIELD_RELYING_PARTY = "KPEX_PASSKEY_RELYING_PARTY"
    const val FIELD_FLAG_BE = "KPEX_PASSKEY_FLAG_BE"
    const val FIELD_FLAG_BS = "KPEX_PASSKEY_FLAG_BS"
    const val FIELD_PASSKEY = "Passkey"

    fun isPasskey(getField: (String) -> String): Boolean {
        return listOf(
            LEGACY_USERNAME, LEGACY_ID, FIELD_PRF,
            FIELD_USERNAME,
            FIELD_PRIVATE_KEY,
            FIELD_CREDENTIAL_ID,
            FIELD_USER_HANDLE,
            FIELD_RELYING_PARTY
        ).any { getField(it).isNotBlank() }
    }

    fun decode(
        getField: (String) -> String,
        title: String,
        notes: String,
        databaseId: Long,
        groupPath: String?,
        groupUuid: String?,
        createdAt: Long = System.currentTimeMillis(),
        lastUsedAt: Long = createdAt,
        useCount: Int = 0
    ): PasskeyEntry? {
        if (getField(FIELD_PRF).isNotBlank() || !validFlags(getField)) return null
        val username = getField(FIELD_USERNAME).trim().ifEmpty { getField(LEGACY_USERNAME).trim() }
        val privateKeyPem = getField(FIELD_PRIVATE_KEY)
        val rawCredentialId = getField(FIELD_CREDENTIAL_ID).trim().ifEmpty { getField(LEGACY_ID).trim() }
        val userHandle = getField(FIELD_USER_HANDLE).trim()
        val relyingParty = getField(FIELD_RELYING_PARTY).trim()
        if (username.isBlank() || privateKeyPem.isBlank() || rawCredentialId.isBlank() || userHandle.isBlank() || relyingParty.isBlank()) {
            return null
        }

        val decodedPrivateKey = PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(privateKeyPem)
            ?: return null
        if (!PasskeyCredentialIdCodec.isValid(rawCredentialId)) return null
        val material = CxfPasskeyMaterial.decode(decodedPrivateKey.pkcs8Bytes) ?: return null
        val normalizedCredentialId = PasskeyCredentialIdCodec.normalize(rawCredentialId) ?: return null
        val normalizedRpId = PasskeyRpIdNormalizer.normalize(relyingParty) ?: return null
        val rpName = KeePassPasskeyNaming.siteName(title).ifBlank { normalizedRpId }

        return PasskeyEntry(
            credentialId = normalizedCredentialId,
            rpId = normalizedRpId,
            rpName = rpName,
            userId = userHandle,
            userName = username,
            userDisplayName = username,
            publicKeyAlgorithm = material.algorithm,
            publicKey = material.cosePublicKey,
            privateKeyAlias = Base64.getEncoder().encodeToString(decodedPrivateKey.pkcs8Bytes),
            createdAt = createdAt,
            lastUsedAt = lastUsedAt,
            useCount = useCount,
            iconUrl = null,
            isDiscoverable = true,
            isUserVerificationRequired = true,
            transports = PasskeyEntry.TRANSPORT_INTERNAL,
            aaguid = "",
            signCount = 0L,
            isBackedUp = parseBooleanCompat(getField(FIELD_FLAG_BS)) == true,
            backupEligible = parseBooleanCompat(getField(FIELD_FLAG_BE)),
            backupState = parseBooleanCompat(getField(FIELD_FLAG_BS)),
            notes = notes,
            keepassDatabaseId = databaseId,
            keepassGroupPath = groupPath,
            bitwardenVaultId = null,
            bitwardenFolderId = null,
            bitwardenCipherId = null,
            syncStatus = "NONE",
            passkeyMode = PasskeyEntry.MODE_KEEPASS_COMPAT
        )
    }

    internal fun verifiedMaterial(row: PasskeyEntry): CxfPasskeyMaterial.Material? {
        val signing = takagi.ru.monica.passkey.PasskeyBlobMaterial.signingKey(row.privateKeyAlias) ?: return null
        val key = PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(signing) ?: return null
        val material = CxfPasskeyMaterial.decode(key.pkcs8Bytes, row.publicKeyAlgorithm) ?: return null
        if (row.publicKey.isNotBlank() && !CxfPasskeyMaterial.matchesPublicKeys(
                material.cosePublicKey, row.publicKey, row.publicKeyAlgorithm)) return null
        return material
    }

    internal fun matchesNative(row: PasskeyEntry, getField: (String) -> String): Boolean {
        if (getField(FIELD_PRF).isNotBlank() || !validFlags(getField)) return false
        val be = parseBooleanCompat(getField(FIELD_FLAG_BE))
        val bs = parseBooleanCompat(getField(FIELD_FLAG_BS))
        if (be != null && be != (row.backupEligible ?: true) ||
            bs != null && bs != (row.backupState ?: row.backupEligible ?: true)) return false
        val id = getField(FIELD_CREDENTIAL_ID).ifBlank { getField(LEGACY_ID) }
        if (PasskeyCredentialIdCodec.normalize(id) != PasskeyCredentialIdCodec.normalize(row.credentialId) ||
            getField(FIELD_USER_HANDLE).trim() != row.userId ||
            PasskeyRpIdNormalizer.normalize(getField(FIELD_RELYING_PARTY)) != PasskeyRpIdNormalizer.normalize(row.rpId)) return false
        val key = PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(getField(FIELD_PRIVATE_KEY)) ?: return false
        val native = CxfPasskeyMaterial.decode(key.pkcs8Bytes, row.publicKeyAlgorithm) ?: return false
        return native == verifiedMaterial(row)
    }

    fun buildCustomFieldPairs(
        passkey: PasskeyEntry,
        existingFieldValue: (String) -> String = { "" },
        exportPrivateKeyPem: (String?) -> String? = PasskeyPrivateKeySupport::exportPem
    ): List<Pair<String, EntryValue>> {
        val normalizedCredentialId = PasskeyCredentialIdCodec.toWebAuthnId(passkey.credentialId)
            ?: passkey.credentialId
        val privateKeyPem = exportPrivateKeyPem(passkey.privateKeyAlias)
            ?: existingFieldValue(FIELD_PRIVATE_KEY)
        val flags = takagi.ru.monica.passkey.PasskeyBackupFlags.authenticatorFlags(passkey.backupEligible, passkey.backupState)
        val backupEligibility = ((flags and 0x08) != 0).toString()
        val backupState = ((flags and 0x10) != 0).toString()

        return listOf(
            FIELD_PASSKEY to EntryValue.Plain(""),
            FIELD_USERNAME to EntryValue.Plain(passkey.userName.ifBlank { passkey.userDisplayName }),
            FIELD_PRIVATE_KEY to EntryValue.Encrypted(EncryptedValue.fromString(privateKeyPem)),
            FIELD_CREDENTIAL_ID to EntryValue.Encrypted(EncryptedValue.fromString(normalizedCredentialId)),
            FIELD_USER_HANDLE to EntryValue.Encrypted(
                EncryptedValue.fromString(passkey.userId.ifBlank { existingFieldValue(FIELD_USER_HANDLE) })
            ),
            FIELD_RELYING_PARTY to EntryValue.Plain(
                (PasskeyRpIdNormalizer.normalize(passkey.rpId) ?: passkey.rpId)
                    .ifBlank { existingFieldValue(FIELD_RELYING_PARTY) }
            ),
            FIELD_FLAG_BE to EntryValue.Plain(backupEligibility),
            FIELD_FLAG_BS to EntryValue.Plain(backupState)
        )
    }

    private fun validFlags(getField: (String) -> String): Boolean {
        val be = getField(FIELD_FLAG_BE)
        val bs = getField(FIELD_FLAG_BS)
        val eligible = parseBooleanCompat(be)
        val backedUp = parseBooleanCompat(bs)
        return (be.isBlank() || eligible != null) && (bs.isBlank() || backedUp != null) &&
            !(eligible == false && backedUp == true)
    }

    private fun parseBooleanCompat(raw: String): Boolean? {
        return when (raw.trim().lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
    }
}
