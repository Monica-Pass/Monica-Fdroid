package takagi.ru.monica.versioning

import takagi.ru.monica.testing.readSourceText

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class FrozenVersionCodeGuardTest {

    @Test
    fun `fdroid version code matches synchronized release`() {
        val appBuild = projectFile("app/build.gradle").readSourceText()

        val code = takagi.ru.monica.BuildConfig.VERSION_CODE
        val name = takagi.ru.monica.BuildConfig.VERSION_NAME
        assertTrue(appBuild.lineSequence().count { it.trim() == "versionCode $code" } == 1)
        assertTrue(appBuild.lineSequence().count { it.trim() == "versionName \"$name\"" } == 1)
        for (locale in listOf("en-US", "zh-CN")) {
            val changes = projectFile("fastlane/metadata/android/$locale/changelogs")
            val newest = changes.listFiles().orEmpty().mapNotNull { it.nameWithoutExtension.toIntOrNull() }.maxOrNull()
            org.junit.Assert.assertEquals("The current release must have a matching changelog in $locale", code, newest)
            assertTrue(File(changes, "$code.txt").readText().isNotBlank())
        }
    }

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!.canonicalFile
        }
        return File(directory, relativePath)
    }
}
