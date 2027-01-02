package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot

/**
 * 桌面端截图默认保存到系统「图片」目录下的本应用文件夹，故恒有保存能力；可空类型与 expect 保持一致
 * （Android actual 返回 null 表达无能力）。
 */
@Composable
actual fun rememberPlayerScreenshotSaver(logger: AppLogger?): PlayerScreenshotSaver? =
    remember(logger) { DesktopPlayerScreenshotSaver(logger = logger) }

internal actual fun screenshotFileTimestamp(epochMillis: Long): String =
    // Locale.ROOT：文件名里的时间戳是标识符片段，不随系统区域设置变成非 ASCII 数字。
    SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(epochMillis))

/** 系统「图片」目录下本应用的子文件夹名。 */
internal const val SCREENSHOT_APP_FOLDER_NAME = "Yanamix"

/**
 * 桌面保存实现：**直接**写入 `<系统图片目录>/Yanamix/<建议文件名>`，不弹「另存为」、不询问位置、无覆盖确认。
 *
 * ## 目录解析
 *
 * 默认经 [Shell32Util.getKnownFolderPath] + [KnownFolders.FOLDERID_Pictures] 解析 Windows 的
 * 「图片」Known Folder——它尊重用户的目录重定向与 OneDrive Known Folder Move，不是 `user.home/Pictures`
 * 这类猜测路径。解析、建目录与写文件都在 [Dispatchers.IO]，且**点击时才懒解析**（组合期不触碰 native）。
 * 测试可注入 [resolvePicturesDirectory] 指向受控临时目录，从而不写用户真实图片目录。
 *
 * ## 不覆盖
 *
 * 目标文件名由调用方给出（`Yanamix-<时间戳>-<随机>.png`）。与旧「另存为」不同，本轮**不做覆盖确认**，
 * 因此保存器必须保证**绝不覆盖已有文件**（见 [writeScreenshotAtomically] 的提交语义）：目标已存在时返回
 * 局部失败，用户已有文件与正在播放的画面都不受影响。
 *
 * ## 失败与取消
 *
 * 目录解析失败（如无 Windows 图形会话 / `Win32Exception`）、建目录失败、写文件失败都返回**局部**
 * [PlayerScreenshotSaveResult.Failure]，不改变播放状态。取消（[CancellationException]）原样抛出；
 * 清单记 VM 级 `Error` 不在这里吞。
 */
internal class DesktopPlayerScreenshotSaver(
    private val resolvePicturesDirectory: () -> File = ::desktopPicturesDirectory,
    private val logger: AppLogger? = null,
) : PlayerScreenshotSaver {
    override suspend fun save(
        screenshot: PlayerScreenshot,
        suggestedFileName: String,
    ): PlayerScreenshotSaveResult {
        val target = try {
            withContext(Dispatchers.IO) {
                val appFolder = File(resolvePicturesDirectory(), SCREENSHOT_APP_FOLDER_NAME)
                // 应用文件夹可能尚不存在（首次截图）：显式建出；失败原样上报为局部失败（不静默兜底）。
                Files.createDirectories(appFolder.toPath())
                File(appFolder, suggestedFileName)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            // 目录解析（JNA Win32Exception 等）或建目录失败：局部失败，原因原样带回给用户提示，不写任何文件。
            return PlayerScreenshotSaveResult.Failure(error)
        } catch (error: LinkageError) {
            // native 查找失败（如 UnsatisfiedLinkError）：转为局部失败，不让原生绑定错误击穿播放页。
            return PlayerScreenshotSaveResult.Failure(error)
        }
        return writeScreenshotAtomically(screenshot, target, logger = logger)
    }
}

internal fun desktopPicturesDirectory(
    osName: String = System.getProperty("os.name").orEmpty(),
    windowsResolver: () -> File = ::windowsPicturesDirectory,
    linuxResolver: () -> File = ::linuxPicturesDirectory,
): File = if ("windows" in osName.lowercase()) {
    windowsResolver()
} else {
    linuxResolver()
}

/**
 * Windows「图片」Known Folder 的真实路径。取不到时 [Shell32Util.getKnownFolderPath] 抛 `Win32Exception`
 * ——由 [DesktopPlayerScreenshotSaver.save] 转为局部失败，**不**退回到 `user.home` / `Downloads` 等猜测路径。
 *
 * internal（而非 private）以便测试**只读**解析该路径做记录与断言，不写用户真实图片目录。
 */
internal fun windowsPicturesDirectory(): File =
    File(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Pictures))

/**
 * Linux「图片」目录解析顺序：
 * 1. 环境变量 `XDG_PICTURES_DIR`；
 * 2. `${XDG_CONFIG_HOME:-$HOME/.config}/user-dirs.dirs` 中的 `XDG_PICTURES_DIR=...`；
 * 3. 回退到 `<user.home>/Pictures`。
 */
internal fun linuxPicturesDirectory(
    env: Map<String, String> = System.getenv(),
    userHome: String = System.getProperty("user.home").orEmpty(),
    userDirsFile: File? = null,
): File {
    val homeDir = userHome.ifBlank { env["HOME"].orEmpty() }
    env["XDG_PICTURES_DIR"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        expandLinuxHomePrefix(raw, homeDir)?.let { return it }
    }
    val resolvedUserDirsFile = userDirsFile ?: run {
        val configHome = env["XDG_CONFIG_HOME"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (homeDir.isNotEmpty()) File(homeDir, ".config").path else null
        configHome?.let { File(it, "user-dirs.dirs") }
    }
    parseXdgPicturesDirFromUserDirs(resolvedUserDirsFile, homeDir)?.let { return it }
    check(homeDir.isNotBlank()) { "Cannot resolve Linux Pictures directory: user.home and HOME are blank." }
    return File(homeDir, "Pictures")
}

private fun parseXdgPicturesDirFromUserDirs(userDirsFile: File?, homeDir: String): File? {
    if (userDirsFile == null || !userDirsFile.isFile || !userDirsFile.canRead()) return null
    val lines = runCatching { userDirsFile.readLines() }.getOrNull() ?: return null
    for (rawLine in lines) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        if (!line.startsWith("XDG_PICTURES_DIR=")) continue
        val rawValue = line.removePrefix("XDG_PICTURES_DIR=").trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .trim()
        expandLinuxHomePrefix(rawValue, homeDir)?.let { return it }
    }
    return null
}

private fun expandLinuxHomePrefix(rawPath: String, homeDir: String): File? {
    if (rawPath.isBlank()) return null
    val expanded = when {
        rawPath == "\$HOME" || rawPath == "~" -> homeDir
        rawPath.startsWith("\$HOME/") -> homeDir.trimEnd('/') + rawPath.removePrefix("\$HOME")
        rawPath.startsWith("~/") -> homeDir.trimEnd('/') + rawPath.removePrefix("~")
        else -> rawPath
    }
    return expanded.takeIf { it.isNotBlank() }?.let(::File)
}

private const val SCREENSHOT_TEMP_PREFIX = "yanamix-screenshot-"
private const val SCREENSHOT_TEMP_SUFFIX = ".tmp"

/**
 * 先写**目标同目录**的临时文件，写完再用一次 [Files.move] **提交**到目标。
 *
 * 为什么必须同目录：跨卷 move 在不同文件系统上可能退化成「复制 + 删除」，中途失败会留下半个目标文件；
 * 临时文件与目标同目录则恒在同一卷内，本实现的提交只做一次**同卷发布**，不产生半个目标文件。
 *
 * ## 为什么不覆盖（本轮语义，取代旧的「另存为 + REPLACE_EXISTING」）
 *
 * 本轮不再有用户覆盖确认，因此提交**不得**替换已有文件。实现方式：
 * 1. 提交前**显式预检**目标是否已存在，已存在立即返回 [FileAlreadyExistsException] 的局部失败（不写临时文件）；
 * 2. 提交用 [Files.move]**不带任何选项**（`REPLACE_EXISTING` / `ATOMIC_MOVE` 均不传）。
 *
 * ## 这个「不覆盖 + 一次发布」的依据（Windows 默认 provider，非跨 provider 规格）
 *
 * **不是**在声称 [Files.move] 的跨 provider 规格保证，而是**本构建实际运行 JDK 的 Windows 默认 provider 上
 * 已核验的实现行为**：逐字节反汇编 `java.base` 的 `sun.nio.fs.WindowsFileCopy.move`（JBR 21.0.9）可见——
 * 对文件、非原子路径（即本实现用法）落到 `MoveFileEx(src, dst, 0)`，flags=0 **不含** `MOVEFILE_REPLACE_EXISTING`
 * （目标已存在即失败、不替换）也**不含** `MOVEFILE_COPY_ALLOWED`（**不启用**跨卷「复制 + 删除」回退）；该回退
 * 只在 `MoveFileEx` 返回错误 17 `ERROR_NOT_SAME_DEVICE` 时重试，而临时文件与目标同目录、**恒不触发**。此外
 * 目标已存在时 JDK 在调用 move **之前**即抛 [FileAlreadyExistsException]。故两次发布会话并发到同一目标时，
 * 只有一个成功（该胜者由本机**真实并发用例**守住），失败方得到局部失败而**不会覆盖**胜者。
 *
 * 刻意**不**加 [java.nio.file.StandardCopyOption.ATOMIC_MOVE]：在本 provider 上它反而用 flags=1 =
 * `MOVEFILE_REPLACE_EXISTING`（允许替换已存在目标），与本轮「绝不覆盖」冲突。
 *
 * 局限：以上是**该 provider / 本目录**的性质，不宣称「同一文件系统 rename 必定原子」或「Java 对所有
 * provider 保证并发」——那是过强表述。取消边界：写入临时文件之后、提交之前做一次 [ensureActive]；此刻取消
 * 只会丢弃临时文件，用户目标**完全未动**。
 */
internal suspend fun writeScreenshotAtomically(
    screenshot: PlayerScreenshot,
    target: File,
    // 临时文件工厂（默认在目标同目录建 `yanamix-screenshot-*.tmp`）。测试注入受控工厂以覆盖失败/取消
    // 路径；生产不传，行为与默认一致。
    createTempFile: (directory: File) -> File = { directory ->
        File.createTempFile(SCREENSHOT_TEMP_PREFIX, SCREENSHOT_TEMP_SUFFIX, directory)
    },
    logger: AppLogger? = null,
): PlayerScreenshotSaveResult = withContext(Dispatchers.IO) {
    val directory = target.absoluteFile.parentFile
        ?: return@withContext PlayerScreenshotSaveResult.Failure(
            IOException("The selected path ${target.path} has no parent directory."),
        )
    // 预检：目标已存在时不覆盖。并发下的不覆盖由下方「不带任何选项的 move」（Windows 默认 provider 落到
    // MoveFileEx(flags=0)）保证；预检只是让常见的「同名已存在」在创建临时文件之前就给出明确失败。
    if (Files.exists(target.toPath())) {
        return@withContext PlayerScreenshotSaveResult.Failure(
            FileAlreadyExistsException(target.path),
        )
    }
    val tempFile = try {
        createTempFile(directory)
    } catch (error: IOException) {
        return@withContext PlayerScreenshotSaveResult.Failure(error)
    } catch (error: SecurityException) {
        return@withContext PlayerScreenshotSaveResult.Failure(error)
    }
    try {
        tempFile.writeBytes(screenshot.pngBytes)
        // 提交之前的取消检查：临时文件已写好，但还没碰目标文件；此刻取消不产生任何目标变更。
        currentCoroutineContext().ensureActive()
        Files.move(
            tempFile.toPath(),
            target.toPath(),
        )
        PlayerScreenshotSaveResult.Saved
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: IOException) {
        // 含 FileAlreadyExistsException（并发发布到同一目标时失败方走这里）：不覆盖已有目标，如实局部失败。
        PlayerScreenshotSaveResult.Failure(error)
    } catch (error: SecurityException) {
        PlayerScreenshotSaveResult.Failure(error)
    } finally {
        // move 成功后临时文件已不存在，delete 是 no-op；失败/取消时清掉半成品。
        // 显式处理清理失败（与 MediampScreenshot.capture 同口径）：`delete=false` 且文件仍在时记一条可观察
        // 告警（含路径），不再静默忽略。这只在临时文件残留时触发，**不改变**已成功的提交结果——用户目标文件
        // 已在 `Files.move` 提交点写出，告警只提示有一个本应用专属前缀的临时文件没删掉。
        if (!tempFile.delete() && tempFile.exists()) {
            logger?.log(
                level = LogLevel.Warning,
                tag = "PlayerScreenshotSaver",
                message = "could not delete the temporary screenshot file ${tempFile.absolutePath}",
            )
        }
    }
}
