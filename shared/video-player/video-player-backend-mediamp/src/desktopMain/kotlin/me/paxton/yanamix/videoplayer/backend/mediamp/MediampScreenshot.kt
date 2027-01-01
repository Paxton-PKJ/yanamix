package me.paxton.yanamix.videoplayer.backend.mediamp

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import me.paxton.yanamix.videoplayer.api.diagnostics.warn

/**
 * 用**本次唯一**的临时 PNG 承接 MediaMP 上游 `Screenshots.takeScreenshot` 的文件输出，读回并校验为
 * 真实可解码的 PNG。
 *
 * ## 为什么不直接把上游返回当成结果
 *
 * 上游公开 API 是 `Screenshots.takeScreenshot(fileName: String)`，返回 `Unit`：内部实现
 * （`MpvMediampPlayer.takeScreenshotImpl`）拿到一个 `Boolean`（`renderFramePixels` 或
 * `writeFramePng` 是否成功），但 `MpvScreenshots.takeScreenshot` 把它**丢弃**了。因此「调用返回」不
 * 代表「文件真的写出来了」，更不代表写出来的是能解码的图。
 *
 * 本类的做法：给一个**每次都新建**的临时路径，调用后**读回字节并真的解码一次**，只有解出正尺寸图像才
 * 返回成功。这样三种静默失败都会被如实暴露为局部失败——
 * 1. 上游其实什么都没写（文件不存在）；
 * 2. 写了个 0 字节或半截文件；
 * 3. 内容不是 PNG / 已损坏。
 *
 * 每次用新临时文件（而不是固定路径 + 复用）是必需的：固定路径下「上一次的旧图」会让失败伪装成成功。
 *
 * ## 清理与取消
 *
 * 临时文件的**创建、使用与删除被收进同一个 `withContext(Dispatchers.IO)` 作用域**：若把「创建」单独放在
 * 一个会挂起并可能被取消的 `withContext` 里，文件可能已经建出来、但引用还没交回调用者时协程就被取消，
 * 外层 `finally` 永远看不到这个引用，只能留下一个孤儿临时文件。同一作用域内 `tempFile` 在进入 `try`
 * 之前就被持有，成功、局部失败、协程取消三条出口都在 `finally` 里用同一个引用清理。
 *
 * 取消（`CancellationException`）原样抛回调用方，**不**被下面的通用 `Exception` 分支吞成本地失败；VM 级
 * `Error`（OOM 等）同样继续向上抛，不伪装成「截图失败」。上游 native 调用抛出的其它运行时异常统一转为
 * **局部**失败。清理失败（`File.delete()` 返回 false 且文件仍在）显式记一条可观测告警，不再静默忽略。
 */
internal object MediampScreenshot {
    const val TEMP_FILE_PREFIX = "yanamix-screenshot-"
    const val TEMP_FILE_SUFFIX = ".png"

    /** PNG 文件签名（8 字节）。先用它做一次廉价初筛，避免把明显不是 PNG 的字节交给解码器。 */
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    /**
     * @param createTempFile 临时文件工厂。默认走系统临时目录；测试注入受控目录以验证清理。
     * @param writePng 把当前帧写成 PNG 的入口（生产传 `Screenshots::takeScreenshot`）。它**可能什么都不写**
     *   而正常返回（上游丢弃了底层 `Boolean`），故本方法不把它当作成功信号。
     */
    suspend fun capture(
        createTempFile: () -> File = { File.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX) },
        diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
        writePng: suspend (path: String) -> Unit,
    ): PlayerResult<PlayerScreenshot> {
        // 创建与清理放在**同一个** IO 作用域内：tempFile 在 try 之前被持有，无论成功、局部失败还是
        // 取消，finally 都用同一个引用清理本次临时文件（见类注释「清理与取消」）。
        // 上游 takeScreenshot 对外是 suspend；主路径（renderFramePixels）内部已切 IO，兜底路径
        // （mpv `screenshot-to-file` 命令）与后续的文件读取则没有。整段切到 IO 还保证截图不占用
        // Compose/状态机线程，也不阻塞 native 事件回调所在的线程。
        return withContext(Dispatchers.IO) {
            val tempFile = try {
                createTempFile()
            } catch (error: IOException) {
                return@withContext failure("could not create the temporary screenshot file: ${error.describe()}")
            } catch (error: SecurityException) {
                return@withContext failure("could not create the temporary screenshot file: ${error.describe()}")
            }
            try {
                writePng(tempFile.absolutePath)
                when (val decode = decodePngBytes(tempFile.readBytes())) {
                    is PngDecode.Ok -> PlayerResult.Success(decode.screenshot)
                    is PngDecode.Invalid ->
                        failure("MediaMP did not produce a decodable PNG screenshot: ${decode.reason}")
                }
            } catch (cancellation: CancellationException) {
                // 调用方取消：原样抛回，不吞成本地失败（finally 仍会清理本次临时文件）。
                throw cancellation
            } catch (error: FileNotFoundException) {
                // 读文件失败的最常见原因是「上游其实没写」——文件不存在，如实报，不伪造成功。
                failure("the temporary screenshot file was not readable: ${error.describe()}")
            } catch (error: Exception) {
                // 上游 native 调用可能抛任意运行时异常；统一转为**局部**失败，不影响播放状态。
                // 刻意不 catch Throwable：CancellationException 已在上方分支处理，VM 级 Error（OOM 等）
                // 必须继续向上抛，不能被伪装成「截图失败」。
                failure("the screenshot could not be produced: ${error.describe()}")
            } finally {
                // 显式处理清理失败：不再忽略 delete=false。删除失败会留下一个本应用专属前缀的临时 PNG，
                // 记一条可观测告警（含路径），不静默放过。
                if (!tempFile.delete() && tempFile.exists()) {
                    diagnosticLogger.warn(
                        tag = "MediampScreenshot",
                        message = "could not delete the temporary screenshot file ${tempFile.absolutePath}",
                    )
                }
            }
        }
    }

    private sealed interface PngDecode {
        data class Ok(val screenshot: PlayerScreenshot) : PngDecode
        data class Invalid(val reason: String) : PngDecode
    }

    /**
     * 校验字节确实是可解码的 PNG 且尺寸为正。**不**使用任何外部（媒体元数据）尺寸——尺寸取实际解码结果。
     */
    private fun decodePngBytes(bytes: ByteArray): PngDecode {
        if (bytes.size < PNG_SIGNATURE.size) {
            return PngDecode.Invalid("the produced file is ${bytes.size} bytes, too short to be a PNG")
        }
        for (index in PNG_SIGNATURE.indices) {
            if (bytes[index] != PNG_SIGNATURE[index]) {
                return PngDecode.Invalid("the produced file does not start with the PNG signature")
            }
        }
        val image = try {
            ImageIO.read(ByteArrayInputStream(bytes))
        } catch (error: IOException) {
            return PngDecode.Invalid("the PNG could not be decoded (${error.describe()})")
        } catch (error: RuntimeException) {
            // ImageIO 的解码器对半截/畸形数据既可能抛 IOException，也可能抛运行时异常。
            return PngDecode.Invalid("the PNG could not be decoded (${error.describe()})")
        } ?: return PngDecode.Invalid("no image reader accepted the produced bytes")
        if (image.width <= 0 || image.height <= 0) {
            return PngDecode.Invalid("the decoded image has a non-positive size ${image.width}x${image.height}")
        }
        return PngDecode.Ok(PlayerScreenshot(bytes, image.width, image.height))
    }

    private fun failure(message: String): PlayerResult.Failure =
        PlayerResult.Failure(PlayerError.BackendFailure(message))
}

private fun Throwable.describe(): String = message?.takeIf { it.isNotBlank() } ?: this::class.simpleName.orEmpty()
