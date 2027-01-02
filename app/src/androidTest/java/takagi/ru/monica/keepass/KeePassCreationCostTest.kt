package takagi.ru.monica.keepass

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import takagi.ru.monica.utils.KeePassCodecSupport

class KeePassCreationCostTest {
    @Test fun measureCreateAndReopen() {
        val credentials = Credentials.from(EncryptedValue.fromString("synthetic test only"))
        val base = KeePassDatabase.Ver4x.create("Probe", Meta(), credentials)
        val argon = base.header.kdfParameters as KdfParameters.Argon2
        val cases = listOf("d32" to 32, "id32" to 32, "id64" to 64)
        repeat(6) { round ->
            for ((name, memory) in if (round % 2 == 0) cases else cases.reversed()) {
                val variant = if (name == "d32") KdfParameters.Argon2.Variant.Argon2d else KdfParameters.Argon2.Variant.Argon2id
                val params = argon.copy(variant = variant, memory = memory.toULong() * 1048576UL,
                    iterations = 8UL, parallelism = 2U, version = 0x13U)
                val db = base.copy(header = base.header.copy(kdfParameters = params))
                val start = SystemClock.elapsedRealtime()
                val bytes = ByteArrayOutputStream().use { KeePassCodecSupport.encode(db, it); it.toByteArray() }
                val saved = SystemClock.elapsedRealtime()
                val reopened = KeePassCodecSupport.decode(bytes.inputStream(), credentials) as KeePassDatabase.Ver4x
                val elapsed = SystemClock.elapsedRealtime() - saved
                assertEquals(base.content.group.uuid, reopened.content.group.uuid)
                val read = reopened.header.kdfParameters as KdfParameters.Argon2
                assertEquals(params, read.copy(salt = params.salt))
                InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                    putString("stream", "KDBX_COST $name $round " + (saved - start) + " $elapsed\n")
                })
            }
        }
    }
}
