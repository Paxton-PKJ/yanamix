package me.paxton.yanamix.platform.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopPortableProfileTest {
    private val fixtures = Files.createTempDirectory("yanamix-portable-fixtures-").toRealPath()

    @AfterTest fun removeFixtures() {
        fun remove(path: Path) {
            check(path.startsWith(fixtures) && path.normalize() == path)
            // The junction test may have failed before cleanup. Delete links themselves only.
            if (!Files.isSymbolicLink(path) && Files.isDirectory(path) && path.toRealPath() == path) {
                Files.list(path).use { entries -> entries.forEach(::remove) }
            }
            Files.delete(path)
        }
        remove(fixtures)
    }

    private fun packageDirectory(channel: String = "stable"): Path =
        Files.createTempDirectory(fixtures, "package-").also {
            Files.writeString(it.resolve("Yanamix.exe"), "fixture")
            Files.writeString(it.resolve("portable.json"), """{"schema_version":1,"channel":"$channel"}""")
        }

    @Test fun installedLaunchDoesNotUseWorkingDirectoryMarker() {
        assertNull(DesktopPortableProfile.open(false, packageDirectory().resolve("Yanamix.exe").toString()))
        assertNull(DesktopPortableProfile.open(true, null))
        val root = packageDirectory()
        Files.delete(root.resolve("portable.json"))
        assertNull(DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString()))
    }

    @Test fun firstLaunchUpdateAndMoveKeepIdentityAndAllDirectoriesLocal() {
        val root = packageDirectory("nightly")
        val first = DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!
        val identity = first.identity
        val paths = DesktopAppPaths(first)
        assertEquals(root.resolve("data").toFile(), paths.configDirectory)
        assertEquals(root.resolve("data/cache").toFile(), paths.cacheDirectory)
        assertEquals(root.resolve("data/downloads").toFile(), paths.downloadsDirectory)
        listOf(paths.databaseDirectory, paths.fontsDirectory, paths.logsDirectory).forEach {
            assertTrue(it.toPath().startsWith(root.resolve("data")))
        }
        assertEquals("Yanamix/portable/nightly/${identity.uuid}/", first.credentialPrefix)
        first.close()
        val moved = root.resolveSibling(root.fileName.toString() + "-moved")
        Files.move(root, moved)
        DesktopPortableProfile.open(true, moved.resolve("Yanamix.exe").toString())!!.use {
            assertEquals(identity, it.identity)
        }
    }

    @Test fun sameDirectoryIsExclusiveAndReleasedOnClose() {
        val root = packageDirectory()
        DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!.use {
            assertFailsWith<PortableProfileException> {
                DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())
            }
        }
        DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!.close()
    }

    @Test fun missingMarkerCannotSilentlyOpenInstalledDataForAnExistingPortableProfile() {
        val root = packageDirectory()
        val exe = root.resolve("Yanamix.exe").toString()
        DesktopPortableProfile.open(true, exe)!!.close()
        Files.delete(root.resolve("portable.json"))
        assertFailsWith<PortableProfileException> { DesktopPortableProfile.open(true, exe) }
    }

    @Test fun installedPathsAndCredentialPrefixRemainCompatible() {
        val paths = DesktopAppPaths(null)
        val windows = System.getProperty("os.name").startsWith("Windows")
        val configRoot = if (windows) System.getenv("APPDATA") ?: Path.of(System.getProperty("user.home"), "AppData", "Roaming").toString()
            else System.getenv("XDG_CONFIG_HOME") ?: Path.of(System.getProperty("user.home"), ".config").toString()
        assertEquals(Path.of(configRoot, "Yanamix").toFile(), paths.configDirectory)
        assertEquals(Path.of(System.getProperty("user.home"), "Downloads", "Yanamix").toFile(), paths.downloadsDirectory)
        assertEquals("Yanamix/", paths.credentialPrefix)
    }

    @Test fun anotherJvmCannotLockTheSamePortableDirectory() {
        val root = packageDirectory()
        val probe = root.resolve("LockProbe.java")
        Files.writeString(probe, """
            import java.nio.channels.*;
            import java.nio.file.*;
            class LockProbe {
                public static void main(String[] args) throws Exception {
                    try (var channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE)) {
                        var lock = channel.tryLock();
                        if (lock != null) { lock.close(); throw new AssertionError("Lock was not exclusive"); }
                        System.out.println("LOCKED");
                    }
                }
            }
        """.trimIndent())
        DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!.use {
            val process = ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java").toString(),
                probe.toString(), root.resolve(".yanamix-portable.lock").toString(),
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, process.waitFor(), output)
            assertTrue(output.contains("LOCKED"), output)
        }
    }

    @Test fun directoryJunctionCannotRedirectStartupOrCleanupOutsideThisInstance() {
        val root = packageDirectory()
        val outside = Files.createTempDirectory(fixtures, "outside-")
        val sentinel = outside.resolve("preserve.txt")
        Files.writeString(sentinel, "preserve")
        fun junction(path: Path) {
            if (!System.getProperty("os.name").startsWith("Windows")) {
                Files.createSymbolicLink(path, outside)
                return
            }
            val process = ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", path.toString(), outside.toString())
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, process.waitFor(), output)
        }
        val linkedData = root.resolve("data")
        junction(linkedData)
        try {
            assertFailsWith<PortableProfileException> { DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString()) }
            assertEquals("preserve", Files.readString(sentinel))
        } finally { Files.delete(linkedData) }
        DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!.use {
            val confirmation = it.cleanupConfirmation().copy(confirmedExclusiveCredentialIdentity = true)
            val nested = root.resolve("data/escape")
            junction(nested)
            val credentials = FakeCredentials()
            try {
                assertFailsWith<IllegalArgumentException> { it.clearCurrentInstance(confirmation, credentials) }
                assertTrue(credentials.removed.isEmpty())
                assertEquals("preserve", Files.readString(sentinel))
            } finally { Files.delete(nested) }
        }
    }

    @Test fun malformedMarkerProfileAndChannelMismatchNeverFallBack() {
        for (marker in listOf("{}", "{\"schema_version\":2,\"channel\":\"stable\"}",
            "{\"schema_version\":1,\"channel\":\"other\"}",
            "{\"schema_version\":1,\"schema_version\":1,\"channel\":\"stable\"}")) {
            val root = packageDirectory()
            Files.writeString(root.resolve("portable.json"), marker)
            assertFailsWith<PortableProfileException> { DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString()) }
        }
        val root = packageDirectory()
        DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!.close()
        Files.writeString(root.resolve("portable.json"), """{"schema_version":1,"channel":"preview"}""")
        assertFailsWith<PortableProfileException> { DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString()) }
        Files.writeString(root.resolve("data/profile.json"), "broken")
        assertFailsWith<PortableProfileException> { DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString()) }
        assertEquals("broken", Files.readString(root.resolve("data/profile.json")))
    }

    @Test fun existingUnidentifiedDataIsNotAdoptedAndFilesBlockDirectoryCreation() {
        val root = packageDirectory()
        Files.createDirectory(root.resolve("data"))
        Files.writeString(root.resolve("data/settings.properties"), "existing")
        assertFailsWith<PortableProfileException> { DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString()) }
        val blocked = packageDirectory()
        Files.writeString(blocked.resolve("data"), "not a directory")
        assertFailsWith<PortableProfileException> { DesktopPortableProfile.open(true, blocked.resolve("Yanamix.exe").toString()) }
    }

    @Test fun independentCopyNeverDeletesOldSharedCredentialsAndRejectsStaleConfirmation() {
        val root = packageDirectory()
        DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!.use {
            val oldIdentity = it.identity
            val oldConfirmation = it.cleanupConfirmation()
            val fresh = it.createIndependentIdentity(oldIdentity)
            assertNotEquals(oldIdentity.uuid, fresh.uuid)
            assertEquals(oldIdentity.channel, fresh.channel)
            assertFailsWith<IllegalArgumentException> { it.clearCurrentInstance(oldConfirmation, FakeCredentials()) }
        }
    }

    @Test fun copyingProfileSharesIdentityUntilExplicitlyDetached() {
        val original = packageDirectory("preview")
        val copy = packageDirectory("preview")
        DesktopPortableProfile.open(true, original.resolve("Yanamix.exe").toString())!!.use { source ->
            Files.createDirectory(copy.resolve("data"))
            Files.copy(original.resolve("data/profile.json"), copy.resolve("data/profile.json"))
            DesktopPortableProfile.open(true, copy.resolve("Yanamix.exe").toString())!!.use { duplicate ->
                assertEquals(source.identity, duplicate.identity)
                assertEquals(source.credentialPrefix, duplicate.credentialPrefix)
                duplicate.createIndependentIdentity(duplicate.identity)
                assertNotEquals(source.credentialPrefix, duplicate.credentialPrefix)
                assertEquals(source.identity.uuid.toString(), source.credentialPrefix.trimEnd('/').substringAfterLast('/'))
            }
        }
    }

    @Test fun cleanupRequiresSharedIdentityAcknowledgementAndKeepsRetryIdentityOnFailure() {
        val root = packageDirectory()
        DesktopPortableProfile.open(true, root.resolve("Yanamix.exe").toString())!!.use {
            Files.writeString(root.resolve("data/settings.properties"), "fixture")
            val confirmation = it.cleanupConfirmation()
            val credentials = FakeCredentials(fail = true)
            assertFailsWith<IllegalArgumentException> { confirmation.confirmExclusiveIdentity("wrong") }
            assertFailsWith<IllegalArgumentException> { it.clearCurrentInstance(confirmation, credentials) }
            assertFailsWith<IllegalStateException> {
                it.clearCurrentInstance(confirmation.copy(confirmedExclusiveCredentialIdentity = true), credentials)
            }
            assertTrue(Files.exists(root.resolve("data/profile.json")))
            assertTrue(Files.exists(root.resolve("data/settings.properties")))
            credentials.fail = false
            it.clearCurrentInstance(confirmation.confirmExclusiveIdentity(it.identity.uuid.toString()), credentials)
            assertEquals(listOf(it.credentialPrefix, it.credentialPrefix), credentials.removed)
            assertTrue(Files.exists(root.resolve("data/profile.json")))
            Files.list(root.resolve("data")).use { remaining -> assertEquals(listOf(root.resolve("data/profile.json")), remaining.toList()) }
            assertTrue(Files.exists(root.resolve("Yanamix.exe")))
            assertTrue(Files.exists(root.resolve("portable.json")))
        }
    }

    private class FakeCredentials(var fail: Boolean = false) : PortableCredentialCleaner {
        val removed = mutableListOf<String>()
        override fun removeNamespace(prefix: String) {
            removed += prefix
            if (fail) error("fixture credential deletion failure")
        }
    }
}
