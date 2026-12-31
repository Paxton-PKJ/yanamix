package me.paxton.yanamix.platform.android

import android.content.ContextWrapper
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

class AndroidBackupRulesTest {
    private data class ExclusionRule(
        val domain: String,
        val path: String,
    )

    private val expectedExclusions = setOf(
        ExclusionRule(domain = "sharedpref", path = "yanamix_tokens_encrypted.xml"),
        ExclusionRule(domain = "sharedpref", path = "yanamix_secure_storage_encrypted.xml"),
        ExclusionRule(domain = "sharedpref", path = "yanamix_settings.xml"),
        ExclusionRule(domain = "file", path = "logs"),
        ExclusionRule(domain = "file", path = "database"),
    )

    private val androidApps = listOf("android-mobile", "android-tv")

    @Test
    fun backupRulesExcludeCredentialsSettingsLogsAndDatabaseForMobileAndTv() {
        val repoRoot = locateRepoRoot()
        for (appName in androidApps) {
            val rulesFile = File(repoRoot, "app/$appName/src/main/res/xml/backup_rules.xml")
            assertTrue(rulesFile.isFile, "Missing backup_rules.xml for $appName at ${rulesFile.absolutePath}")

            val root = parseXml(rulesFile)
            assertEquals("full-backup-content", root.tagName, "$appName backup_rules.xml root element")

            val actualExclusions = directExcludeRules(root)
            for (expected in expectedExclusions) {
                assertTrue(
                    expected in actualExclusions,
                    "$appName backup_rules.xml must exclude $expected; actual=$actualExclusions",
                )
            }
        }
    }

    @Test
    fun dataExtractionRulesExcludeCredentialsSettingsLogsAndDatabaseInCloudBackupAndDeviceTransfer() {
        val repoRoot = locateRepoRoot()
        for (appName in androidApps) {
            val rulesFile = File(repoRoot, "app/$appName/src/main/res/xml/data_extraction_rules.xml")
            assertTrue(rulesFile.isFile, "Missing data_extraction_rules.xml for $appName at ${rulesFile.absolutePath}")

            val root = parseXml(rulesFile)
            assertEquals("data-extraction-rules", root.tagName, "$appName data_extraction_rules.xml root element")

            for (sectionName in listOf("cloud-backup", "device-transfer")) {
                val section = directChildElements(root).firstOrNull { it.tagName == sectionName }
                assertNotNull(section, "$appName data_extraction_rules.xml must declare <$sectionName>")

                val actualExclusions = directExcludeRules(section)
                for (expected in expectedExclusions) {
                    assertTrue(
                        expected in actualExclusions,
                        "$appName data_extraction_rules.xml <$sectionName> must exclude $expected; actual=$actualExclusions",
                    )
                }
            }
        }
    }

    @Test
    fun manifestsWireBackupAndDataExtractionRulesForMobileAndTv() {
        val repoRoot = locateRepoRoot()
        for (appName in androidApps) {
            val manifestFile = File(repoRoot, "app/$appName/src/main/AndroidManifest.xml")
            assertTrue(manifestFile.isFile, "Missing AndroidManifest.xml for $appName")

            val root = parseXml(manifestFile)
            val application = directChildElements(root).firstOrNull { it.tagName == "application" }
            assertNotNull(application, "$appName AndroidManifest.xml must declare <application>")
            assertEquals("@xml/backup_rules", application.getAttribute("android:fullBackupContent"))
            assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
        }
    }

    @Test
    fun androidAppFileSystemLogsAndDatabasePathsMatchExcludedFilePaths() {
        val root = createTempDirectory("yanamix-android-backup-paths").toFile()
        val filesDir = root.resolve("files")
        val cacheDir = root.resolve("cache")
        val directories = AndroidAppFileSystem(TestContext(filesDir, cacheDir)).directories

        assertEquals(filesDir.resolve("logs").absolutePath, directories.logs.value)
        assertEquals(filesDir.resolve("database").absolutePath, directories.database.value)
    }

    private fun locateRepoRoot(): File {
        val userDir = requireNotNull(System.getProperty("user.dir")) {
            "System property 'user.dir' must be defined"
        }
        var current: File? = File(userDir).canonicalFile
        while (current != null) {
            if (File(current, "settings.gradle.kts").isFile && File(current, "app/android-mobile").isDirectory) {
                return current
            }
            current = current.parentFile
        }
        error("Could not locate repository root from user.dir=$userDir")
    }

    private fun parseXml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun directChildElements(parent: Element): List<Element> {
        val children = parent.childNodes
        val result = ArrayList<Element>()
        for (index in 0 until children.length) {
            val node = children.item(index)
            if (node is Element) {
                result.add(node)
            }
        }
        return result
    }

    private fun directExcludeRules(parent: Element): Set<ExclusionRule> =
        directChildElements(parent)
            .filter { it.tagName == "exclude" }
            .map { ExclusionRule(domain = it.getAttribute("domain"), path = it.getAttribute("path")) }
            .toSet()

    private class TestContext(
        private val files: File,
        private val cache: File,
    ) : ContextWrapper(null) {
        override fun getApplicationContext() = this

        override fun getFilesDir(): File = files

        override fun getCacheDir(): File = cache
    }
}
