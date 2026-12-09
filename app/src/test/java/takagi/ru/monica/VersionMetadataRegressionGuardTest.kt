package takagi.ru.monica

import takagi.ru.monica.testing.readSourceText

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionMetadataRegressionGuardTest {

    @Test
    fun `fdroid version metadata remains static and reproducible`() {
        val buildScript = projectFile("app/build.gradle").readSourceText()

        val version = BuildConfig.VERSION_NAME
        assertTrue(version.matches(Regex("""\d+\.\d+\.\d+""")))
        assertTrue(buildScript.lineSequence().count { it.trim() == "versionCode ${BuildConfig.VERSION_CODE}" } == 1)
        assertTrue(buildScript.lineSequence().count { it.trim() == "versionName \"$version\"" } == 1)
        org.junit.Assert.assertEquals(version, BuildConfig.BASE_VERSION_NAME)
        org.junit.Assert.assertEquals(version, BuildConfig.FULL_VERSION_NAME)
        org.junit.Assert.assertEquals("", BuildConfig.BUILD_TIME)
        assertTrue(buildScript.contains("'BUILD_TIME', '\"\"'"))
    }

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!
        }
        return File(directory, relativePath)
    }
}
