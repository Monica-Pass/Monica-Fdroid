package takagi.ru.monica.keepass

import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.passkey.PasskeyAlgorithms
import takagi.ru.monica.passkey.PasskeyPrivateKeySupport
import takagi.ru.monica.credentialexchange.CxfPasskeyMaterial
import java.util.Base64

class KeePassPasskeyMaterialTest {
    @Test fun legacyNamesAndIndependentNativeKeyMustAgreeWithProjectedCredential() {
        with(KeePassDxPasskeyCodec) {
            for (alg in listOf(-7, -35, -36, -257, -8)) {
                val pair = PasskeyAlgorithms.generate(alg)
                val pem = requireNotNull(PasskeyPrivateKeySupport.exportPem(Base64.getEncoder().encodeToString(pair.private.encoded)))
                val fields = mutableMapOf(LEGACY_USERNAME to "User", LEGACY_ID to "AQIDBA", FIELD_PRIVATE_KEY to pem,
                    FIELD_RELYING_PARTY to "example.test", FIELD_USER_HANDLE to "dXNlcg", FIELD_FLAG_BE to "1", FIELD_FLAG_BS to "0")
                fun read() = decode({ fields[it].orEmpty() }, "Example", "", 1L, null, null)
                val row = requireNotNull(read())
                assertEquals(alg, row.publicKeyAlgorithm)
                assertEquals(false, row.backupState)
                assertEquals(true, row.backupEligible)
                assertTrue(matchesNative(row) { fields[it].orEmpty() })
                val other = requireNotNull(CxfPasskeyMaterial.decode(PasskeyAlgorithms.generate(alg).private.encoded))
                assertNull(verifiedMaterial(row.copy(publicKey = other.cosePublicKey)))
                assertFalse(matchesNative(row.copy(backupEligible = false)) { fields[it].orEmpty() })
                assertFalse(matchesNative(row.copy(backupState = true)) { fields[it].orEmpty() })
                fields[FIELD_PRF] = "foreign"
                assertNull(read())
                fields.remove(FIELD_PRF)
                fields[FIELD_FLAG_BE] = "unknown"
                assertNull(read())
                fields[FIELD_FLAG_BE] = "1"
                fields[FIELD_USER_HANDLE] = "BAUG"
                assertFalse(matchesNative(row) { fields[it].orEmpty() })
                fields[FIELD_PRIVATE_KEY] = "unsupported"
                assertNull(read())
            }
        }
    }
}
