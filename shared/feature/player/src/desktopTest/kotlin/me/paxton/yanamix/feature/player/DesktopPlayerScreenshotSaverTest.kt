package me.paxton.yanamix.feature.player

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.nio.file.FileAlreadyExistsException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot

/**
 * 桌面截图保存的**文件级**语义。
 *
 * 本轮不再有「另存为」对话框：截图**直接**写入系统「图片」目录下的 `Yanamix/` 子文件夹，且**绝不覆盖**
 * 已有同名文件。因此这里测两类事实：
 * 1. [DesktopPlayerScreenshotSaver] 用**注入的**受控根目录（不写用户真实图片目录）验证「写到
 *    `<root>/Yanamix/<名字>`、自动建目录、目录解析/建目录失败转局部失败、不覆盖」；
 * 2. [writeScreenshotAtomically] 的底层提交语义：写入、不加扩展名、**不覆盖**（含并发发布）、取消清理、
 *    失败不损坏现场。
 *
 * 真实 Windows Known Folder 只做**只读解析**记录（[windowsPicturesDirectoryIsAnAbsolutePath]），不写用户
 * 图片用于测试。
 */
class DesktopPlayerScreenshotSaverTest {

    private val workDir: File = File(
        System.getProperty("java.io.tmpdir"),
        "yanamix-screenshot-saver-${UUID.randomUUID()}",
    ).apply { mkdirs() }

    @AfterTest
    fun cleanUp() {
        workDir.deleteRecursively()
    }

    // ------------------------------------------------------- saver (injected root)

    @Test
    fun savesIntoTheAppSubfolderOfTheResolvedPicturesDirectory() = runTest {
        val root = File(workDir, "pictures")
        val saver = DesktopPlayerScreenshotSaver(resolvePicturesDirectory = { root })
        val bytes = pngLikeBytes(1)

        val result = saver.save(PlayerScreenshot(bytes, 2, 2), "Yanamix-20260101-120000-deadbeef.png")

        assertEquals(PlayerScreenshotSaveResult.Saved, result)
        val target = File(File(root, SCREENSHOT_APP_FOLDER_NAME), "Yanamix-20260101-120000-deadbeef.png")
        assertTrue(target.isFile, "the screenshot must land in <pictures>/Yanamix/<suggested name>")
        assertContentEquals(bytes, target.readBytes(), "the saved bytes must be exactly the captured PNG")
        assertEquals(
            listOf(target.name),
            target.parentFile!!.listFiles()!!.map { it.name },
            "the save must not create any sibling file next to the screenshot",
        )
        assertTrue(leftoverTempFiles(root).isEmpty(), "no temporary file may survive a successful save")
    }

    @Test
    fun createsTheAppSubfolderWhenItDoesNotExistYet() = runTest {
        val root = File(workDir, "fresh-pictures")
        assertFalse(File(root, SCREENSHOT_APP_FOLDER_NAME).exists(), "precondition: the app folder is absent")

        val result = DesktopPlayerScreenshotSaver(resolvePicturesDirectory = { root })
            .save(PlayerScreenshot(pngLikeBytes(2), 2, 2), "shot.png")

        assertEquals(PlayerScreenshotSaveResult.Saved, result)
        assertTrue(File(File(root, SCREENSHOT_APP_FOLDER_NAME), "shot.png").isFile)
    }

    @Test
    fun refusesToOverwriteAnExistingScreenshotInThePicturesFolder() = runTest {
        val root = File(workDir, "pictures")
        val appFolder = File(root, SCREENSHOT_APP_FOLDER_NAME).apply { mkdirs() }
        val original = ByteArray(32) { (it * 5).toByte() }
        val target = File(appFolder, "shot.png").apply { writeBytes(original) }

        val result = DesktopPlayerScreenshotSaver(resolvePicturesDirectory = { root })
            .save(PlayerScreenshot(pngLikeBytes(3), 2, 2), "shot.png")

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertContentEquals(original, target.readBytes(), "an existing screenshot must never be overwritten")
        assertTrue(leftoverTempFiles(root).isEmpty(), "a refused save must not leave a temporary file behind")
    }

    @Test
    fun picturesDirectoryResolutionFailureIsALocalFailure() = runTest {
        val saver = DesktopPlayerScreenshotSaver(
            resolvePicturesDirectory = { throw IllegalStateException("no pictures known folder") },
        )

        val result = saver.save(PlayerScreenshot(pngLikeBytes(4), 2, 2), "shot.png")

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
    }

    @Test
    fun anAppFolderPathThatIsAnOrdinaryFileIsALocalFailure() = runTest {
        val root = File(workDir, "pictures").apply { mkdirs() }
        // 目标父路径上有一个同名普通文件：createDirectories 必然失败，必须如实局部失败而不是静默改写它。
        File(root, SCREENSHOT_APP_FOLDER_NAME).writeText("i am not a directory")

        val result = DesktopPlayerScreenshotSaver(resolvePicturesDirectory = { root })
            .save(PlayerScreenshot(pngLikeBytes(5), 2, 2), "shot.png")

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertEquals(
            "i am not a directory",
            File(root, SCREENSHOT_APP_FOLDER_NAME).readText(),
            "the blocking file must be left untouched",
        )
    }

    // ------------------------------------------------------- writeScreenshotAtomically

    @Test
    fun writesThePngUnderExactlyTheGivenName() = runTest {
        val target = File(workDir, "chosen.png")
        val bytes = pngLikeBytes(1)

        val result = writeScreenshotAtomically(PlayerScreenshot(bytes, 2, 2), target)

        assertEquals(PlayerScreenshotSaveResult.Saved, result)
        assertContentEquals(bytes, target.readBytes())
        assertTrue(leftoverTempFiles(workDir).isEmpty(), "no temporary file may survive a successful write")
    }

    @Test
    fun neverAppendsAnExtensionToTheChosenName() = runTest {
        val target = File(workDir, "no-extension")

        assertEquals(
            PlayerScreenshotSaveResult.Saved,
            writeScreenshotAtomically(PlayerScreenshot(pngLikeBytes(2), 2, 2), target),
        )

        assertTrue(target.isFile, "the file must be written under exactly the name it was given")
        assertFalse(
            File(workDir, "no-extension.png").exists(),
            "silently appending .png would write a different file than the one that was requested",
        )
    }

    @Test
    fun refusesToOverwriteAnExistingTarget() = runTest {
        val original = ByteArray(64) { (it * 7).toByte() }
        val target = File(workDir, "existing.png").apply { writeBytes(original) }

        val result = writeScreenshotAtomically(PlayerScreenshot(pngLikeBytes(3), 2, 2), target)

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertContentEquals(original, target.readBytes(), "an existing target file must never be replaced")
        assertTrue(leftoverTempFiles(workDir).isEmpty(), "a refused write must not leave a temporary file behind")
    }

    @Test
    fun concurrentPublishesToTheSameTargetNeverOverwriteTheWinner() = runBlocking {
        // 两次保存（不同字节）目标同名：不带 REPLACE_EXISTING 的提交保证只有一个能成功，失败方绝不覆盖胜者。
        val target = File(workDir, "raced.png")
        val firstBytes = pngLikeBytes(11)
        val secondBytes = pngLikeBytes(22)

        val results = listOf(firstBytes, secondBytes).map { bytes ->
            async(Dispatchers.IO) {
                writeScreenshotAtomically(PlayerScreenshot(bytes, 2, 2), target)
            }
        }.awaitAll()

        assertEquals(
            1,
            results.count { it == PlayerScreenshotSaveResult.Saved },
            "exactly one concurrent publish may succeed, results were $results",
        )
        assertIs<PlayerScreenshotSaveResult.Failure>(results.single { it != PlayerScreenshotSaveResult.Saved })
        val written = target.readBytes()
        assertTrue(
            written.contentEquals(firstBytes) || written.contentEquals(secondBytes),
            "the surviving file must be exactly one of the two published payloads (never a mix/partial)",
        )
        assertTrue(leftoverTempFiles(workDir).isEmpty(), "the losing publish must clean up its temporary file")
    }

    @Test
    fun anExistingDirectoryTargetIsReportedAsAFailureAndLeftIntact() = runTest {
        val target = File(workDir, "a-directory").apply { mkdirs() }
        val original = File(target, "keep.txt").apply { writeText("do not touch me") }

        val result = writeScreenshotAtomically(PlayerScreenshot(pngLikeBytes(4), 2, 2), target)

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertTrue(target.isDirectory, "the failed write must not remove or replace the existing target")
        assertEquals("do not touch me", original.readText(), "the pre-existing content must be preserved")
        assertTrue(leftoverTempFiles(workDir).isEmpty(), "a failed write must still clean up its temporary file")
    }

    @Test
    fun aFailureWhileCreatingTheTempFileLeavesNoTargetBehind() = runTest {
        val target = File(workDir, "never-written.png")

        val result = writeScreenshotAtomically(
            PlayerScreenshot(pngLikeBytes(6), 2, 2),
            target,
            createTempFile = { throw IOException("cannot create a temp file next to the target") },
        )

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertFalse(target.exists(), "a write that failed before the commit must not create the target")
    }

    @Test
    fun cancellationBeforeTheCommitCreatesNoTargetAndCleansTheTempFile() = runBlocking {
        // 取消发生在临时文件已建出、但提交之前：此刻对目标零改动，临时文件必须被清掉。
        val target = File(workDir, "cancelled.png")
        val tempCreated = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)

        val job = launch(Dispatchers.IO) {
            writeScreenshotAtomically(
                PlayerScreenshot(pngLikeBytes(8), 2, 2),
                target,
                createTempFile = { directory ->
                    val created = File.createTempFile("yanamix-screenshot-", ".tmp", directory)
                    tempCreated.countDown()
                    // 阻塞 IO 线程直到测试已取消本 job：保证取消发生在写临时文件之后、ensureActive 之前。
                    releaseCommit.await(10, TimeUnit.SECONDS)
                    created
                },
            )
        }

        assertTrue(tempCreated.await(10, TimeUnit.SECONDS), "the temporary file must be created before the cancel")
        job.cancel()
        releaseCommit.countDown()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(target.exists(), "a cancelled save must not create the target file")
        assertTrue(leftoverTempFiles(workDir).isEmpty(), "a cancelled save must still clean up its temporary file")
    }

    @Test
    fun missingParentDirectoryIsReportedExplicitly() = runTest {
        val target = File(File(workDir, "does-not-exist"), "shot.png")

        val result = writeScreenshotAtomically(PlayerScreenshot(pngLikeBytes(5), 2, 2), target)

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertFalse(target.exists())
    }

    @Test
    fun timestampSegmentIsAsciiYyyyMmddHhmmss() {
        val label = screenshotFileTimestamp(1_760_000_000_000L)

        assertTrue(
            Regex("""^\d{8}-\d{6}$""").matches(label),
            "the file-name timestamp must stay ASCII digits regardless of the system locale, was: $label",
        )
    }

    @Test
    fun cleanupFailureIsObservableAndKeepsTheSavedResult() = runTest {
        // 提交成功后临时文件本应被 move 消费掉；注入一个「删除恒失败、exists 恒真」的受控文件模拟残留，
        // 验证清理失败通过 AppLogger 显式、可观察地告警（与 MediampScreenshot.capture 同口径），且**不改变**
        // 已成功保存的结果。真实路径仍在目标同目录（同卷），故 Files.move 成功；只有末尾 delete/exists 被改写。
        val target = File(workDir, "saved-despite-leftover.png")
        val bytes = pngLikeBytes(9)
        val logged = mutableListOf<Triple<LogLevel, String, String>>()
        val logger = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                logged += Triple(level, tag, message)
            }
        }
        val result = writeScreenshotAtomically(
            PlayerScreenshot(bytes, 2, 2),
            target,
            createTempFile = { directory ->
                UndeletableTempFile(File.createTempFile("yanamix-screenshot-", ".tmp", directory).path)
            },
            logger = logger,
        )

        assertEquals(PlayerScreenshotSaveResult.Saved, result)
        assertContentEquals(bytes, target.readBytes(), "the commit must still have written the target")
        assertTrue(
            logged.any { (level, _, message) ->
                level == LogLevel.Warning &&
                    message.contains("could not delete the temporary screenshot file")
            },
            "a failed cleanup must be reported observably via AppLogger, captured was: $logged",
        )
        assertTrue(
            leftoverTempFiles(workDir).isEmpty(),
            "the temporary file was consumed by the move, so no leftover may remain",
        )
    }

    @Test
    fun aRefusedOverwriteCarriesFileAlreadyExists() = runTest {
        val target = File(workDir, "already-there.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val result = writeScreenshotAtomically(PlayerScreenshot(pngLikeBytes(7), 2, 2), target)

        assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertIs<FileAlreadyExistsException>(
            result.cause,
            "a refused overwrite must be reported as FileAlreadyExistsException, not a generic failure",
        )
    }

    /**
     * 真实 Windows「图片」Known Folder 的**只读**解析：只断言它是可用的绝对路径，并把解析值写到 **build**
     * 目录（不进仓库）供人工核对——不写用户真实图片目录用于测试，也不把私人路径提交进仓库。
     */
    @Test
    fun windowsPicturesDirectoryIsAnAbsolutePath() {
        org.junit.Assume.assumeTrue(
            "Windows Known Folder API is required",
            "windows" in System.getProperty("os.name").orEmpty().lowercase(),
        )

        val resolved = windowsPicturesDirectory()

        assertTrue(resolved.isAbsolute, "the Known Folder path must be absolute")
        assertTrue(resolved.path.isNotBlank(), "the Known Folder path must not be blank")
        val report = File("build/reports/windows-pictures-known-folder.txt")
        report.parentFile.mkdirs()
        report.writeText(resolved.path)
    }

    @Test
    fun linuxPicturesDirectoryResolvesEnvThenUserDirsThenHomePicturesFallback() {
        val fakeHome = File(workDir, "home/alice").apply { mkdirs() }
        val userDirs = File(workDir, "user-dirs.dirs").apply {
            writeText(
                """
                # Freedesktop user dirs
                XDG_PICTURES_DIR="${'$'}HOME/MyShots"
                """.trimIndent(),
            )
        }

        val fromEnv = linuxPicturesDirectory(
            env = mapOf("XDG_PICTURES_DIR" to "/tmp/custom-pics"),
            userHome = fakeHome.path,
            userDirsFile = userDirs,
        )
        assertEquals(File("/tmp/custom-pics"), fromEnv)

        val fromUserDirs = linuxPicturesDirectory(
            env = emptyMap(),
            userHome = fakeHome.path,
            userDirsFile = userDirs,
        )
        assertEquals(File(fakeHome, "MyShots"), fromUserDirs)

        val fallback = linuxPicturesDirectory(
            env = emptyMap(),
            userHome = fakeHome.path,
            userDirsFile = File(workDir, "missing-user-dirs.dirs"),
        )
        assertEquals(File(fakeHome, "Pictures"), fallback)
    }

    @Test
    fun desktopPicturesDirectoryRoutesNonWindowsToLinuxResolver() {
        val expected = File(workDir, "linux-pics")
        val resolved = desktopPicturesDirectory(
            osName = "Linux",
            windowsResolver = { error("Shell32Util must not be invoked on Linux") },
            linuxResolver = { expected },
        )
        assertEquals(expected, resolved)
    }

    @Test
    fun linkageErrorDuringPicturesDirectoryLookupIsReportedAsLocalFailure() = runTest {
        val saver = DesktopPlayerScreenshotSaver(
            resolvePicturesDirectory = { throw UnsatisfiedLinkError("shell32 not available") },
        )

        val result = saver.save(PlayerScreenshot(pngLikeBytes(12), 2, 2), "shot.png")

        val failure = assertIs<PlayerScreenshotSaveResult.Failure>(result)
        assertIs<UnsatisfiedLinkError>(failure.cause)
    }

    private fun leftoverTempFiles(directory: File): List<File> =
        directory.walkTopDown()
            .filter { it.isFile && it.name.startsWith("yanamix-screenshot-") && it.name.endsWith(".tmp") }
            .toList()

    /** 内容无关紧要（保存器不做图片校验，校验发生在捕获阶段）；只要求字节可精确比对。 */
    private fun pngLikeBytes(seed: Int): ByteArray = ByteArray(16) { index -> (seed * 16 + index).toByte() }
}

/** 模拟「删除失败」的受控临时文件：`delete()` 恒为 false、`exists()` 恒为 true；写入与移动仍走真实路径。 */
private class UndeletableTempFile(path: String) : File(path) {
    override fun delete(): Boolean = false

    override fun exists(): Boolean = true
}
