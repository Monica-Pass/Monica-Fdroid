package takagi.ru.monica.repository

import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.rules.ExternalResource

/** MockWebServer uses HTTP. Keep its opt-in out of the application's real preferences. */
class LoopbackTransportRule : ExternalResource() {
    private var restore: (() -> Unit)? = null

    override fun before() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(InstrumentationRegistry.getArguments().getString("isolatedPackage") == context.packageName)
        check(context.packageName != "takagi.ru.monica" && context.packageName != "takagi.ru.monica.fdroid")
        restore = Mdbx2RealWebDavInstrumentedTest().configureLoopbackHttpFixture(
            context, "http://127.0.0.1/", UUID.randomUUID().toString()
        )
    }

    override fun after() {
        restore?.invoke()
    }
}
