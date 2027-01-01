package me.paxton.yanamix.platform.desktop

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

/** Machine-readable failure details; presentation belongs to the desktop entry point. */
class PortableProfileException(val location: Path?, cause: Throwable) : IllegalStateException(
    "Portable profile unavailable at $location: ${cause.message}", cause,
)

data class PortableProfileIdentity(val channel: String, val uuid: UUID)

/**
 * A confirmation is tied to both this directory and the original credential identity. A copied
 * profile shares credentials: the caller must explain that fact and obtain explicit confirmation
 * that other copies have been detached with createIndependentIdentity before deleting credentials.
 */
@ConsistentCopyVisibility
data class PortableCleanupConfirmation internal constructor(
    val directory: Path,
    val identity: PortableProfileIdentity,
    val confirmedExclusiveCredentialIdentity: Boolean = false,
) {
    fun confirmExclusiveIdentity(typedId: String): PortableCleanupConfirmation {
        require(typedId == identity.uuid.toString()) { "Confirmation does not match the portable identity" }
        return copy(confirmedExclusiveCredentialIdentity = true)
    }
}

internal fun interface PortableCredentialCleaner {
    fun removeNamespace(prefix: String)
}

/**
 * Offline maintenance handle. Opening it fails while this directory is in use by the application.
 * It never imports installed data, follows data links, or removes another credential namespace.
 * See docs/adr/429a9415-cd95-4031-8493-b58cb5da51f0-windows-portable-data-and-player-cache.md.
 */
class DesktopPortableProfile private constructor(
    val executableDirectory: Path,
    private val channel: FileChannel,
    private val lock: FileLock,
    identity: PortableProfileIdentity,
) : Closeable {
    val dataDirectory: Path = executableDirectory.resolve("data")
    var identity: PortableProfileIdentity = identity
        private set
    val credentialPrefix: String get() = "Yanamix/portable/${identity.channel}/${identity.uuid}/"
    private var closed = false
    private var cleared = false

    @Synchronized
    fun cleanupConfirmation(): PortableCleanupConfirmation {
        verifyIdentity()
        return PortableCleanupConfirmation(executableDirectory, identity)
    }

    /** Detaches only this copy. Old shared credentials remain available to the other copies. */
    @Synchronized
    fun createIndependentIdentity(expectedIdentity: PortableProfileIdentity): PortableProfileIdentity {
        verifyIdentity()
        require(expectedIdentity == identity) { "Portable identity changed; confirmation must be renewed" }
        val fresh = identity.copy(uuid = UUID.randomUUID())
        writeIdentity(dataDirectory, fresh, replace = true)
        identity = fresh
        return fresh
    }

    /** Call from an offline maintenance flow, after confirming the directory and shared-copy warning. */
    fun clearCurrentInstance(confirmation: PortableCleanupConfirmation) =
        clearCurrentInstance(confirmation, PortableCredentialCleaner { removeWindowsPortableCredentials(it) })

    @Synchronized
    internal fun clearCurrentInstance(
        confirmation: PortableCleanupConfirmation,
        credentials: PortableCredentialCleaner,
    ) {
        verifyIdentity()
        require(confirmation.directory == executableDirectory && confirmation.identity == identity) {
            "Portable identity or directory changed; confirmation must be renewed"
        }
        require(confirmation.confirmedExclusiveCredentialIdentity) {
            "Other copies with the same UUID must be detached before deleting shared credentials"
        }
        // Validate the entire tree before touching credentials or data. Do not follow junctions or
        // symlinks. Keep the identity metadata even after success: credential or filesystem failures
        // can then be retried against exactly this namespace, without adopting unidentified data.
        val entries = validatedTree(dataDirectory)
        credentials.removeNamespace(credentialPrefix)
        val profile = dataDirectory.resolve("profile.json")
        entries.filter { it != profile && it != dataDirectory }.sortedByDescending { it.nameCount }.forEach {
            validateLocalPath(it, dataDirectory)
            Files.delete(it)
        }
        cleared = true
    }

    private fun verifyIdentity() {
        check(!closed && !cleared && lock.isValid) { "Portable maintenance handle is closed or cleared" }
        validateLocalPath(dataDirectory, executableDirectory)
        validateLocalPath(dataDirectory.resolve("profile.json"), dataDirectory)
        check(readIdentity(dataDirectory.resolve("profile.json")) == identity) { "Portable profile changed on disk" }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try { lock.release() } finally { channel.close() }
    }

    companion object {
        /** Only the actual jpackage launcher path is accepted; cwd and java.class.path are irrelevant. */
        fun open(
            windows: Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true),
            appPath: String? = System.getProperty("jpackage.app-path"),
        ): DesktopPortableProfile? {
            if (!windows || appPath == null) return null
            var location: Path? = null
            try {
                val executable = Path.of(appPath)
                require(executable.isAbsolute) { "jpackage.app-path must be absolute" }
                require(Files.isRegularFile(executable)) { "jpackage launcher does not exist" }
                val root = executable.toRealPath().parent
                location = root.resolve("portable.json")
                if (Files.notExists(location, NOFOLLOW_LINKS)) {
                    require(Files.notExists(root.resolve("data/profile.json"), NOFOLLOW_LINKS)) {
                        "Portable marker missing for an existing profile"
                    }
                    return null
                }
                validateLocalPath(location, root)
                val marker = readFixedObject(location, setOf("schema_version", "channel"))
                val releaseChannel = marker.getValue("channel")
                require(releaseChannel in setOf("stable", "preview", "nightly")) { "Unknown portable channel" }
                val lockPath = root.resolve(".yanamix-portable.lock")
                if (Files.exists(lockPath, NOFOLLOW_LINKS)) validateLocalPath(lockPath, root)
                val file = FileChannel.open(lockPath, CREATE, WRITE, NOFOLLOW_LINKS)
                try {
                    val fileLock = try { file.tryLock() } catch (_: OverlappingFileLockException) { null }
                    check(fileLock != null) { "Portable directory is already in use" }
                    try {
                        val data = root.resolve("data")
                        location = data
                        if (!Files.exists(data, NOFOLLOW_LINKS)) Files.createDirectory(data)
                        validateLocalPath(data, root)
                        require(Files.isDirectory(data, NOFOLLOW_LINKS)) { "Portable data path is not a directory" }
                        val profile = data.resolve("profile.json")
                        location = profile
                        val identity = if (Files.exists(profile, NOFOLLOW_LINKS)) {
                            validateLocalPath(profile, data)
                            readIdentity(profile)
                        } else {
                            Files.list(data).use { require(!it.findAny().isPresent) { "Existing data has no profile identity; explicit import required" } }
                            PortableProfileIdentity(releaseChannel, UUID.randomUUID()).also { writeIdentity(data, it, replace = false) }
                        }
                        require(identity.channel == releaseChannel) { "Portable package and profile channels differ" }
                        // Real writes test both a read-only directory and failures not represented by isWritable.
                        Files.createTempFile(data, ".write-check-", ".tmp").also { Files.delete(it) }
                        validatedTree(data)
                        return DesktopPortableProfile(root, file, fileLock, identity)
                    } catch (failure: Throwable) {
                        fileLock.release()
                        throw failure
                    }
                } catch (failure: Throwable) {
                    file.close()
                    throw failure
                }
            } catch (failure: Exception) {
                throw PortableProfileException(location, failure)
            }
        }
    }
}

/** Process owner: lazy paths and credential services all resolve exactly the same identity. */
internal object DesktopPortableRuntime {
    val profile: DesktopPortableProfile? by lazy {
        DesktopPortableProfile.open()?.also { profile ->
            Runtime.getRuntime().addShutdownHook(Thread({ profile.close() }, "yanamix-portable-profile-close"))
        }
    }
}

private fun validateLocalPath(path: Path, root: Path) {
    require(path.normalize() == path && path.startsWith(root) && path != root) { "Path escapes portable root: $path" }
    require(!Files.isSymbolicLink(path) && path.toRealPath() == path.toAbsolutePath().normalize()) {
        "Portable data contains a redirected path: $path"
    }
}

private fun validatedTree(root: Path): List<Path> = buildList {
    // Validate a directory before descending, including Windows junctions whose attributes can
    // differ from a symbolic link. Never enumerate a redirected directory and reject it afterwards.
    Files.walkFileTree(root, object : java.nio.file.SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(path: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
            if (path != root) validateLocalPath(path, root)
            add(path)
            return java.nio.file.FileVisitResult.CONTINUE
        }
        override fun visitFile(path: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
            validateLocalPath(path, root)
            add(path)
            return java.nio.file.FileVisitResult.CONTINUE
        }
    })
}

private fun readIdentity(path: Path): PortableProfileIdentity {
    val fields = readFixedObject(path, setOf("schema_version", "channel", "uuid"))
    require(fields.getValue("channel") in setOf("stable", "preview", "nightly")) { "Unknown profile channel" }
    val uuid = UUID.fromString(fields.getValue("uuid"))
    require(uuid.toString() == fields.getValue("uuid")) { "Non-canonical profile UUID" }
    return PortableProfileIdentity(fields.getValue("channel"), uuid)
}

/** Fixed, ASCII-valued JSON schema; reject unknown/duplicate fields and invalid UTF-8 explicitly. */
private fun readFixedObject(path: Path, expected: Set<String>): Map<String, String> {
    val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val source = decoder.decode(ByteBuffer.wrap(Files.readAllBytes(path))).toString()
    val field = "\\\"([a-z_]+)\\\"[ \\t\\r\\n]*:[ \\t\\r\\n]*(?:\\\"([a-z0-9-]+)\\\"|(1))"
    val whitespace = "[ \\t\\r\\n]*"
    require(Regex("$whitespace\\{$whitespace$field(?:$whitespace,$whitespace$field)*$whitespace\\}$whitespace").matches(source)) {
        "Invalid portable JSON schema: $path"
    }
    val matches = Regex(field).findAll(source).toList()
    val result = matches.associate { it.groupValues[1] to (it.groupValues[2].ifEmpty { it.groupValues[3] }) }
    require(matches.size == expected.size && result.keys == expected && result["schema_version"] == "1") { "Unknown portable JSON fields or schema version" }
    require(matches.single { it.groupValues[1] == "schema_version" }.groupValues[3] == "1") { "Schema version must be the integer 1" }
    require(matches.filter { it.groupValues[1] != "schema_version" }.all { it.groupValues[2].isNotEmpty() }) { "Profile fields must be strings" }
    return result
}

private fun writeIdentity(directory: Path, identity: PortableProfileIdentity, replace: Boolean) {
    val target = directory.resolve("profile.json")
    val content = "{\"schema_version\":1,\"channel\":\"${identity.channel}\",\"uuid\":\"${identity.uuid}\"}\n"
    val temporary = Files.createTempFile(directory, ".profile-", ".tmp")
    try {
        FileChannel.open(temporary, WRITE).use {
            val bytes = ByteBuffer.wrap(content.toByteArray(Charsets.UTF_8))
            while (bytes.hasRemaining()) it.write(bytes)
            it.force(true)
        }
        if (replace) Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
        else Files.move(temporary, target, ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
