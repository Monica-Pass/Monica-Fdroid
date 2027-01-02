package takagi.ru.monica.credentialexchange

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import takagi.ru.monica.passkey.PasskeyAlgorithms
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.RSAPrivateCrtKeyParameters
import org.bouncycastle.crypto.params.RSAKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.crypto.util.PublicKeyFactory
import takagi.ru.monica.bitwarden.crypto.BitwardenCbor
import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64

/** Validates PKCS#8 and derives the original public key; never generates a replacement key. */
object CxfPasskeyMaterial {
    data class Material(val algorithm: Int, val cosePublicKey: String)

    fun decode(pkcs8: ByteArray, requestedAlgorithm: Int? = null): Material? = runCatching {
        val info = PrivateKeyInfo.getInstance(pkcs8)
        val key = PrivateKeyFactory.createKey(info)
        val fields: Map<Int, Any>
        val algorithm: Int
        when (key) {
            is ECPrivateKeyParameters -> {
                algorithm = ecAlgorithm(key.parameters, requestedAlgorithm)
                require(key.d > BigInteger.ZERO && key.d < key.parameters.n)
                val point = key.parameters.g.multiply(key.d).normalize()
                fields = linkedMapOf(1 to 2, 3 to algorithm, -1 to curveId(algorithm),
                    -2 to point.affineXCoord.encoded, -3 to point.affineYCoord.encoded)
            }
            is MLDSAPrivateKeyParameters -> {
                algorithm = PasskeyAlgorithms.mlDsaOids.getValue(info.privateKeyAlgorithm.algorithm)
                require(info.privateKeyAlgorithm.parameters == null)
                fields = linkedMapOf(1 to 7, 3 to algorithm, -1 to key.publicKey)
            }
            is RSAPrivateCrtKeyParameters -> {
                // A generic RSA key does not identify PSS parameters. Do not guess them.
                require(info.privateKeyAlgorithm.algorithm.id == "1.2.840.113549.1.1.1")
                require(key.modulus.bitLength() in 2048..8192 && key.publicExponent > BigInteger.ONE)
                require(key.p > BigInteger.ONE && key.q > BigInteger.ONE && key.p != key.q && key.p * key.q == key.modulus)
                val pMinusOne = key.p - BigInteger.ONE
                val qMinusOne = key.q - BigInteger.ONE
                require(key.dp == key.exponent.mod(pMinusOne) && key.dq == key.exponent.mod(qMinusOne))
                require(key.qInv.multiply(key.q).mod(key.p) == BigInteger.ONE)
                val lambda = pMinusOne.divide(pMinusOne.gcd(qMinusOne)).multiply(qMinusOne)
                require(key.exponent.multiply(key.publicExponent).mod(lambda) == BigInteger.ONE)
                require(requestedAlgorithm == null || requestedAlgorithm in listOf(-257, -37))
                algorithm = requestedAlgorithm ?: -257
                fields = linkedMapOf(1 to 3, 3 to algorithm,
                    -1 to unsigned(key.modulus), -2 to unsigned(key.publicExponent))
            }
            is Ed25519PrivateKeyParameters -> {
                require(info.privateKeyAlgorithm.parameters == null)
                algorithm = -8
                fields = linkedMapOf(1 to 1, 3 to algorithm, -1 to 6, -2 to key.generatePublicKey().encoded)
            }
            else -> return null
        }
        require(requestedAlgorithm == null || algorithm == requestedAlgorithm)
        Material(algorithm, Base64.getEncoder().encodeToString(encodeCose(fields)))
    }.getOrNull()

    /** Local registration stores SPKI; credential exchange stores COSE for the same public key. */
    fun matchesPublicKey(material: Material, encoded: ByteArray): Boolean = runCatching {
        val expected = Base64.getDecoder().decode(material.cosePublicKey)
        if (MessageDigest.isEqual(expected, encoded)) return true

        MessageDigest.isEqual(expected, canonicalPublicKey(encoded, material.algorithm))
    }.getOrDefault(false)

    fun matchesPublicKeys(first: String, second: String, algorithm: Int): Boolean = runCatching {
        MessageDigest.isEqual(canonicalPublicKey(Base64.getDecoder().decode(first), algorithm),
            canonicalPublicKey(Base64.getDecoder().decode(second), algorithm))
    }.getOrDefault(false)

    private fun curveId(algorithm: Int) = when (algorithm) {
        -7 -> 1
        -35, -51 -> 2
        -36 -> 3
        else -> error("Unsupported EC algorithm")
    }

    private fun ecAlgorithm(params: ECDomainParameters, requested: Int?): Int {
        val curve = when (params.curve.fieldSize) {
            256 -> SECNamedCurves.getByName("secp256r1")
            384 -> SECNamedCurves.getByName("secp384r1")
            521 -> SECNamedCurves.getByName("secp521r1")
            else -> error("Unsupported Passkey curve")
        }
        require(params.n == curve.n && params.curve == curve.curve && params.g == curve.g)
        val algorithm = when (params.curve.fieldSize) {
            256 -> -7
            521 -> -36
            else -> if (requested == -51) -51 else -35
        }
        require(requested == null || requested == algorithm)
        return algorithm
    }

    private fun canonicalPublicKey(encoded: ByteArray, algorithm: Int): ByteArray {
        require(algorithm in PasskeyAlgorithms.portable || algorithm in listOf(-257, -37, -8))
        if (encoded.isEmpty() || (encoded[0].toInt() and 0xe0) != 0xa0) return cosePublicKey(encoded, algorithm)
        val key = BitwardenCbor.decode(encoded) as Map<*, *>
        require(key[3L] == algorithm.toLong())
        fun bytes(label: Long) = key[label] as ByteArray
        val labels = when (algorithm) {
            -8 -> {
                require(key[1L] == 1L && key[-1L] == 6L && bytes(-2).size == 32)
                listOf(1L, 3L, -1L, -2L)
            }
            -257, -37 -> {
                require(key[1L] == 3L && bytes(-1).size in 256..1024 && bytes(-2).isNotEmpty())
                listOf(1L, 3L, -1L, -2L)
            }
            in PasskeyAlgorithms.mlDsaNames -> {
                require(key[1L] == 7L && bytes(-1).size == listOf(1312, 1952, 2592)[-48 - algorithm])
                listOf(1L, 3L, -1L)
            }
            else -> {
                val curve = curveId(algorithm)
                val size = listOf(32, 48, 66)[curve - 1]
                require(key[1L] == 2L && key[-1L] == curve.toLong() && bytes(-2).size == size && bytes(-3).size == size)
                listOf(1L, 3L, -1L, -2L, -3L)
            }
        }
        require(key.size == labels.size)
        return BitwardenCbor.encode(labels.associateWith { key[it] })
    }

    internal fun cosePublicKey(encoded: ByteArray, algorithm: Int): ByteArray {
        // Parsing the entire DER object also rejects trailing bytes.
        val info = SubjectPublicKeyInfo.getInstance(encoded)
        val fields: Map<Int, Any> = when (val key = PublicKeyFactory.createKey(info)) {
            is ECPublicKeyParameters -> {
                ecAlgorithm(key.parameters, algorithm)
                val point = key.q.normalize()
                linkedMapOf(1 to 2, 3 to algorithm, -1 to curveId(algorithm),
                    -2 to point.affineXCoord.encoded, -3 to point.affineYCoord.encoded)
            }
            is MLDSAPublicKeyParameters -> {
                require(info.algorithm.parameters == null && PasskeyAlgorithms.mlDsaOids[info.algorithm.algorithm] == algorithm)
                // RFC 9964 AKP: the raw public key, without its SPKI wrapper.
                linkedMapOf(1 to 7, 3 to algorithm, -1 to key.encoded)
            }
            is RSAKeyParameters -> {
                require(algorithm in listOf(-257, -37) && !key.isPrivate &&
                    info.algorithm.algorithm.id == "1.2.840.113549.1.1.1")
                linkedMapOf(1 to 3, 3 to algorithm,
                    -1 to unsigned(key.modulus), -2 to unsigned(key.exponent))
            }
            is Ed25519PublicKeyParameters -> {
                require(algorithm == -8 && info.algorithm.parameters == null)
                linkedMapOf(1 to 1, 3 to algorithm, -1 to 6, -2 to key.encoded)
            }
            else -> throw IllegalArgumentException("Unsupported passkey public key")
        }
        return encodeCose(fields)
    }

    private fun unsigned(value: BigInteger): ByteArray = value.toByteArray().let {
        if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
    }

    private fun encodeCose(fields: Map<Int, Any>): ByteArray =
        BitwardenCbor.encode(fields.mapKeys { it.key.toLong() })
}
