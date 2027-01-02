package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot
import me.paxton.yanamix.videoplayer.api.PlayerScreenshotSupport
import me.paxton.yanamix.ui.strings.AppStrings

/**
 * 保存一张已捕获截图的平台结果。
 *
 * 三态而非 Boolean：**用户取消**与**保存失败**是不同的用户事实（前者不需要任何提示，后者需要显式反馈），
 * 用一个布尔会把取消误报成错误。
 */
sealed interface PlayerScreenshotSaveResult {
    data object Saved : PlayerScreenshotSaveResult

    /**
     * 保存流程被用户取消。不写入任何文件。
     *
     * 桌面实现本轮不再有用户可见的保存步骤（截图直接写入系统图片目录），故它不会主动返回该值；保留它是
     * 因为「用户取消」与「保存失败」是不同的用户事实（前者不该报失败提示），平台保存器一旦引入用户确认
     * 步骤（如 Android 相册选择）即可直接复用，公共契约不必改动。
     */
    data object Cancelled : PlayerScreenshotSaveResult

    /** 写入失败。[cause] 只用于本地化提示的补充细节与日志，不改变播放状态。 */
    data class Failure(val cause: Throwable) : PlayerScreenshotSaveResult
}

/**
 * 平台保存能力：把一张截图写到用户选定的位置。
 *
 * `suspend`：desktop 实现要解析系统目录 + 文件 IO，不能阻塞组合线程。
 * 取消按 `CancellationException` 原样传播（不是 [PlayerScreenshotSaveResult.Cancelled]）。
 */
fun interface PlayerScreenshotSaver {
    suspend fun save(screenshot: PlayerScreenshot, suggestedFileName: String): PlayerScreenshotSaveResult
}

/**
 * 当前平台是否提供截图保存能力。
 *
 * 桌面返回真实实现（**直接**写入系统「图片」目录下的本应用文件夹，不弹对话框）；Android 当前返回 null——
 * 截图保存需要平台相册/SAF 装配，本轮未接入，用 `null` 表达「无此能力」而不是给一个必然失败的桩（与
 * `MediaPlayerCapabilities` 的「能力缺席即隐藏」同一口径）。调用方必须**同时**看后端能力
 * （[PlayerScreenshotSupport]）与本结果，二者缺一不显示入口。
 */
@Composable
expect fun rememberPlayerScreenshotSaver(logger: AppLogger? = null): PlayerScreenshotSaver?

/**
 * 截图动作的整体结果。与 [PlayerScreenshotSaveResult] 分开：这里还包含 **capture 阶段**的失败，
 * 那是「根本没走到保存」的另一类事实。
 */
internal sealed interface PlayerScreenshotOutcome {
    data object Saved : PlayerScreenshotOutcome

    data object Cancelled : PlayerScreenshotOutcome

    /** 捕获阶段失败：[PlayerScreenshotSaver] 不会被调用，不产生任何文件。 */
    data class CaptureFailed(val error: PlayerError) : PlayerScreenshotOutcome

    /** 保存阶段失败：写入未完成；目标位置原有的文件未被破坏（本实现不覆盖已有文件）。 */
    data class SaveFailed(val cause: Throwable) : PlayerScreenshotOutcome
}

/**
 * 「捕获当前帧 → 保存」事务（纯逻辑，可脱离组合与平台直接测试）。
 *
 * 顺序是契约的一部分：**先捕获、成功后才保存**。这样捕获失败时不会为了必然失败的结果去解析目录或写文件；
 * 也让「保存被取消」与「捕获失败」两条路径互不污染。
 *
 * 取消（`CancellationException`）从这里原样向上抛，不转换成任何 [PlayerScreenshotOutcome]。
 */
internal suspend fun captureAndSavePlayerScreenshot(
    player: MediaPlayer,
    saver: PlayerScreenshotSaver,
    suggestedFileName: String,
): PlayerScreenshotOutcome {
    val support = player as? PlayerScreenshotSupport
        ?: return PlayerScreenshotOutcome.CaptureFailed(
            PlayerError.UnsupportedOperation("The active player backend does not support screenshots."),
        )
    return when (val capture = support.captureScreenshot()) {
        is PlayerResult.Failure -> PlayerScreenshotOutcome.CaptureFailed(capture.error)
        is PlayerResult.Success -> when (val save = saver.save(capture.value, suggestedFileName)) {
            PlayerScreenshotSaveResult.Saved -> PlayerScreenshotOutcome.Saved
            PlayerScreenshotSaveResult.Cancelled -> PlayerScreenshotOutcome.Cancelled
            is PlayerScreenshotSaveResult.Failure -> PlayerScreenshotOutcome.SaveFailed(save.cause)
        }
    }
}

/**
 * 是否应当向工具栏**显示**截图入口。
 *
 * 三个条件缺一不可：
 * - 后端真的实现了 [PlayerScreenshotSupport]（经典 mpv、Android 当前后端都没有 → 入口整条不出现）；
 * - 平台有保存能力（[rememberPlayerScreenshotSaver] 非空）；
 * - 当前媒体**有视频轨**（纯音频没有可截的画面）。
 *
 * 「忙 / 正在换集 / 已释放」是**可用性**而不是存在性：这些时刻按钮应当可见但禁用（否则用户会以为应用
 * 没有这个功能），由 `screenshotEnabled` 叠加到工具栏按钮的 `enabled` 上，不在这里把入口藏掉。
 */
internal fun canOfferPlayerScreenshot(
    player: MediaPlayer?,
    saver: PlayerScreenshotSaver?,
    media: PlayerMedia?,
): Boolean = player is PlayerScreenshotSupport &&
    saver != null &&
    media != null &&
    media.tracks.video.isNotEmpty()

/**
 * 建议文件名：`Yanamix-<yyyyMMdd-HHmmss>-<8 位十六进制>.png`。
 *
 * 刻意只用固定前缀 + 时间 + 随机后缀：标题 / URL / 服务器名 / token 都不进文件名（它们可能含路径分隔符、
 * 非法字符或敏感信息，且会随集数变化让人无法辨认同一份文件）。随机后缀保证同一秒内多次截图不重名。
 */
internal fun defaultPlayerScreenshotFileName(
    epochMillis: Long,
    uniqueToken: String,
): String = "Yanamix-${screenshotFileTimestamp(epochMillis)}-$uniqueToken.png"

/** 生产用入口：时间取当前墙钟，后缀取随机。 */
internal fun playerScreenshotFileName(
    epochMillis: Long = Clock.System.now().toEpochMilliseconds(),
    random: Random = Random.Default,
): String = defaultPlayerScreenshotFileName(epochMillis, randomHexToken(random))

private const val SCREENSHOT_TOKEN_LENGTH = 8
private const val SCREENSHOT_TOKEN_ALPHABET = "0123456789abcdef"

private fun randomHexToken(random: Random): String = buildString(SCREENSHOT_TOKEN_LENGTH) {
    repeat(SCREENSHOT_TOKEN_LENGTH) {
        append(SCREENSHOT_TOKEN_ALPHABET[random.nextInt(SCREENSHOT_TOKEN_ALPHABET.length)])
    }
}

/**
 * 时间戳片段（`yyyyMMdd-HHmmss`，本地时区）。文件名不是用户可见文案，故不走本地化资源；
 * 但各平台实现必须固定为 ASCII 数字口径（不随系统区域设置变成非 ASCII 数字字形）。
 */
internal expect fun screenshotFileTimestamp(epochMillis: Long): String

internal const val PlayerScreenshotLogTag = "PlayerRoute"

/**
 * 播放器局部反馈提示：携带本地化文案与显式 [AppSnackbarSeverity] 语义，供统一播放器反馈横幅渲染。
 */
internal data class PlayerFeedbackNotice(
    val text: UiText,
    val severity: AppSnackbarSeverity,
)

/**
 * 截图动作的**生产**所有者：忙态、局部提示与在途 job 都归它管，PlayerRoute 只做透明转发。
 *
 * 抽成独立类是为了让「重复点击只跑一次 / 换集与卸载取消在途 / 旧轮次的迟到结果不污染新轮次」这些
 * 生命周期规则能被**确定性测试**——它们既不是纯事务（[captureAndSavePlayerScreenshot]）能覆盖的，也
 * 不适合直接拖起整个 PlayerRoute。
 *
 * 隔离机制是 requestId：每开始一轮或每次取消都自增；旧 job 回来时若 requestId 已变，则**既不写提示、
 * 也不改忙态**（尤其不能把新一轮已经置上的 busy 清掉）。
 */
internal class PlayerScreenshotActionController(
    private val scope: CoroutineScope,
    private val logger: AppLogger? = null,
) {
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _notice = MutableStateFlow<PlayerFeedbackNotice?>(null)
    val notice: StateFlow<PlayerFeedbackNotice?> = _notice.asStateFlow()

    private var nextRequestId: Int = 0
    private var activeJob: Job? = null

    /** 开始一轮截图。忙时**直接忽略**（不排队）——入口本身也已禁用，这是同一规则的第二道保证。 */
    fun start(player: MediaPlayer, saver: PlayerScreenshotSaver, suggestedFileName: String) {
        if (_busy.value) return
        val requestId = ++nextRequestId
        _busy.value = true
        _notice.value = null
        activeJob = scope.launch { run(requestId, player, saver, suggestedFileName) }
    }

    /**
     * 取消在途动作并清除提示：换集（mediaRef 变）、开始退出（isExiting）与 route 卸载都走这里。
     * requestId 自增使旧 job 的迟到结果无法写回新一轮。
     */
    fun cancelActive() {
        nextRequestId += 1
        activeJob?.cancel()
        activeJob = null
        _busy.value = false
        _notice.value = null
    }

    fun dismissNotice() {
        _notice.value = null
    }

    private suspend fun run(
        requestId: Int,
        player: MediaPlayer,
        saver: PlayerScreenshotSaver,
        suggestedFileName: String,
    ) {
        try {
            val notice = try {
                captureAndSavePlayerScreenshot(player, saver, suggestedFileName).toNotice(logger)
            } catch (cancellation: CancellationException) {
                // 取消不是失败：原样抛出，不产生任何提示。
                throw cancellation
            } catch (error: Exception) {
                // 动作边界的意外**普通**异常不得崩掉播放页；不静默——记 Warning 并给出本地化失败提示。
                // 刻意不 catch Throwable：VM 级 Error（OOM 等）必须继续向上抛，不能被伪装成「截图失败」，
                // 与 MediampScreenshot.capture / writeScreenshotAtomically 同一口径（贯穿调用链的语义一致）。
                logger?.log(
                    LogLevel.Warning,
                    PlayerScreenshotLogTag,
                    "截图动作失败: ${error.logDescription()}",
                )
                PlayerFeedbackNotice(screenshotFailureText(), AppSnackbarSeverity.Error)
            }
            if (nextRequestId == requestId) {
                _notice.value = notice
            }
        } finally {
            // 已被取消/替换的旧轮次不得改忙态——新一轮可能已经把它置回 true。
            if (nextRequestId == requestId) {
                _busy.value = false
            }
        }
    }
}

/**
 * 动作结果 → 页面局部提示。取消返回 null（用户自己取消了，报「失败」是误报）。
 *
 * 失败提示**只**用 [Res.string] 给出的应用文案，不把后端/平台可能为英文的原始 message 拼进来；
 * 原始原因按类别记进日志便于排查。
 */
private fun PlayerScreenshotOutcome.toNotice(logger: AppLogger?): PlayerFeedbackNotice? = when (this) {
    PlayerScreenshotOutcome.Saved -> PlayerFeedbackNotice(
        text = UiText.Resource(AppStrings.player_screenshot_saved),
        severity = AppSnackbarSeverity.Success,
    )
    PlayerScreenshotOutcome.Cancelled -> null
    is PlayerScreenshotOutcome.CaptureFailed -> {
        logger?.log(
            LogLevel.Warning,
            PlayerScreenshotLogTag,
            "截图捕获失败 (${error.code}): ${error.logDescription()}",
        )
        PlayerFeedbackNotice(
            text = captureFailureText(error),
            severity = AppSnackbarSeverity.Error,
        )
    }
    is PlayerScreenshotOutcome.SaveFailed -> {
        logger?.log(
            LogLevel.Warning,
            PlayerScreenshotLogTag,
            "截图保存失败: ${cause.logDescription()}",
        )
        PlayerFeedbackNotice(
            text = UiText.Resource(AppStrings.player_screenshot_save_failed),
            severity = AppSnackbarSeverity.Error,
        )
    }
}

/** 捕获失败按错误类别映射到应用自定义的本地化文案；技术原因留在日志里。 */
internal fun captureFailureText(error: PlayerError): UiText = when (error) {
    is PlayerError.InvalidState -> UiText.Resource(AppStrings.player_screenshot_unavailable)
    is PlayerError.UnsupportedOperation ->
        UiText.Resource(AppStrings.player_screenshot_unsupported)
    else -> screenshotFailureText()
}

private fun screenshotFailureText(): UiText = UiText.Resource(AppStrings.player_screenshot_failed)

/** 供日志使用的技术描述。只含错误类型与 message，不刻意带媒体 URI/token（这些字段本就不在其 message 中）。 */
private fun Throwable.logDescription(): String =
    "${this::class.simpleName}: ${message?.takeIf { it.isNotBlank() } ?: "(no message)"}"

private fun PlayerError.logDescription(): String =
    message.takeIf { it.isNotBlank() } ?: "(no message)"
