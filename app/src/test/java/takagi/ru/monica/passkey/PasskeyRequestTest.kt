package takagi.ru.monica.passkey

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PasskeyRequestTest {
    @Test fun distinguishEmptyMissingMalformedAndUnsupportedOffers() {
        fun offered(params: String) = PasskeyAlgorithms.requested(JSONObject("""{"pubKeyCredParams":$params}"""))
        assertTrue(PasskeyAlgorithms.requested(JSONObject()).isEmpty())
        assertEquals(listOf(-7, -257), offered("[]"))
        val list = offered("""[{"type":"public-key","alg":12345},{"type":"public-key","alg":-8},
            {"type":"public-key","alg":-36},{"type":"public-key","alg":-35},{"type":"public-key","alg":-7}]""")
        assertEquals(-8, PasskeyAlgorithms.select(list, false))
        assertEquals(-35, PasskeyAlgorithms.select(list, true))
        assertEquals(-36, PasskeyAlgorithms.select(list.drop(2), false))
        assertNull(PasskeyAlgorithms.select(list.take(3), true))
        for (invalid in listOf("null", "{}", "[null]", "[{}]", """[{"alg":-7}]""",
            """[{"type":"public-key","alg":"-7"}]""", """[{"type":"public-key","alg":-7.5}]""",
            """[{"type":"public-key","alg":4294967289}]""", """[{"type":"unknown","alg":-7}]""")) {
            assertTrue(invalid, offered(invalid).isEmpty())
        }
    }
}
