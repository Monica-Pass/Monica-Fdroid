package takagi.ru.monica.passkey

import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.credentialexchange.CxfPasskeyMaterial
import java.security.Signature
import java.util.Base64

class PasskeyAlgorithmsTest {
    @Test fun negotiateInSiteOrderWithinDestinationCapabilities() {
        val offered = listOf(-999, -49, -51, -35, -7)
        assertEquals(-49, PasskeyAlgorithms.select(offered, bitwarden = false))
        assertEquals(-35, PasskeyAlgorithms.select(offered, bitwarden = true))
        assertEquals(-7, PasskeyAlgorithms.select(listOf(-7, -48), false))
        assertNull(PasskeyAlgorithms.select(listOf(-48, -49, -50, -51, -257), true))
        assertNull(PasskeyAlgorithms.select(listOf(-999), false))
    }

    @Test fun ed25519MatchesRfc8032Section71Test1() {
        fun hex(s: String) = org.bouncycastle.util.encoders.Hex.decode(s)
        val seed = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"
        val encoded = hex("302e020100300506032b657004220420" + seed)
        val material = requireNotNull(CxfPasskeyMaterial.decode(encoded, -8))
        assertTrue(CxfPasskeyMaterial.matchesPublicKey(material, hex("302a300506032b6570032100" +
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")))
        val key = requireNotNull(PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(Base64.getEncoder().encodeToString(encoded)))
        val signed = PasskeyPrivateKeySupport.createSignature(key.privateKey, -8).sign()
        assertArrayEquals(hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
            "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"), signed)
    }

    @Test fun historicalPssRemainsDistinctFromRs256() {
        val pair = PasskeyAlgorithms.generate(-257)
        val message = ByteArray(69) { it.toByte() }
        val signature = PasskeyPrivateKeySupport.createSignature(pair.private, -37).run { update(message); sign() }
        val verifier = Signature.getInstance("SHA256withRSA/PSS", PasskeyAlgorithms.provider)
        verifier.initVerify(pair.public)
        verifier.update(message)
        assertTrue(verifier.verify(signature))
        assertNull(PasskeyAlgorithms.select(listOf(-37), false))
    }

    @Test fun countersNeverResetOrWrap() {
        assertEquals(0L, PasskeyAlgorithms.nextCounter(0))
        assertEquals(2L, PasskeyAlgorithms.nextCounter(1))
        assertEquals(0xffffffffL, PasskeyAlgorithms.nextCounter(0xfffffffeL))
        for (n in listOf(-1L, 0xffffffffL, 0x100000000L)) {
            assertTrue(runCatching { PasskeyAlgorithms.nextCounter(n) }.isFailure)
        }
    }

    @Test fun registrationAndReloadSignTheExactAssertionBytes() {
        val provider = BouncyCastleProvider()
        val message = ByteArray(69) { it.toByte() }
        for ((alg, name) in mapOf(-8 to "Ed25519", -36 to "SHA512withECDSA", -48 to "ML-DSA-44", -49 to "ML-DSA-65", -50 to "ML-DSA-87",
            -35 to "SHA384withECDSA", -51 to "SHA384withECDSA", -7 to "SHA256withECDSA", -257 to "SHA256withRSA")) {
            val pair = PasskeyAlgorithms.generate(alg)
            if (alg == -8) {
                assertEquals(48, pair.private.encoded.size)
                assertFalse(org.bouncycastle.asn1.pkcs.PrivateKeyInfo.getInstance(pair.private.encoded).hasPublicKey())
            }
            val cose = CxfPasskeyMaterial.cosePublicKey(pair.public.encoded, alg)
            val material = requireNotNull(CxfPasskeyMaterial.decode(pair.private.encoded, alg))
            assertEquals(alg, material.algorithm)
            assertArrayEquals(cose, Base64.getDecoder().decode(material.cosePublicKey))
            assertTrue(CxfPasskeyMaterial.matchesPublicKey(material, pair.public.encoded))
            val encoded = Base64.getEncoder().encodeToString(pair.private.encoded)
            val decoded = requireNotNull(PasskeyPrivateKeySupport.decodeFlexiblePrivateKey(encoded))
            assertEquals(if (alg == -51) -35 else alg, decoded.publicKeyAlgorithm)
            val signer = PasskeyPrivateKeySupport.createSignature(decoded.privateKey, alg)
            signer.update(message)
            val signature = signer.sign()
            val verifier = Signature.getInstance(name, provider)
            verifier.initVerify(pair.public)
            verifier.update(message)
            assertTrue(name, verifier.verify(signature))
            verifier.update(message + 0)
            assertFalse(verifier.verify(signature))
            if (alg in -50..-48) {
                val i = -48 - alg
                assertEquals(listOf(2420, 3309, 4627)[i], signature.size)
                val size = listOf(1312, 1952, 2592)[i]
                assertEquals(10 + size, cose.size)
                assertArrayEquals(byteArrayOf(0xa3.toByte(), 1, 7, 3, 0x38, (-1 - alg).toByte(),
                    0x20, 0x59, (size shr 8).toByte(), size.toByte()), cose.copyOf(10))
            }
            if (alg == -35 || alg == -51) {
                assertEquals(110, cose.size)
                assertArrayEquals(byteArrayOf(0xa5.toByte(), 1, 2, 3, 0x38, (-1 - alg).toByte(), 0x20, 2,
                    0x21, 0x58, 48), cose.copyOf(11))
            }
            if (alg == -8 || alg == -36) {
                val cbor = takagi.ru.monica.bitwarden.crypto.BitwardenCbor
                val fields = cbor.decode(cose) as Map<*, *>
                assertEquals(if (alg == -8) 6L else 3L, fields[-1L])
                assertEquals(if (alg == -8) 32 else 66, (fields[-2L] as ByteArray).size)
                if (alg == -36) assertEquals(66, (fields[-3L] as ByteArray).size)
                assertTrue(CxfPasskeyMaterial.matchesPublicKey(material, cbor.encode(fields.toList().reversed().toMap())))
                assertFalse(CxfPasskeyMaterial.matchesPublicKey(material, cose + 0))
                assertFalse(CxfPasskeyMaterial.matchesPublicKey(material, PasskeyAlgorithms.generate(alg).public.encoded))
                assertFalse(CxfPasskeyMaterial.matchesPublicKeys(material.cosePublicKey, material.cosePublicKey, -7))
            }
            val wrong = if (alg == -48) -49 else -48
            assertNull(CxfPasskeyMaterial.decode(pair.private.encoded, wrong))
            assertTrue(runCatching { PasskeyPrivateKeySupport.createSignature(decoded.privateKey, wrong) }.isFailure)
        }
    }
}
