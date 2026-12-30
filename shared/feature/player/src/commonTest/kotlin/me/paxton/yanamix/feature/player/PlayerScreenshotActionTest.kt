package me.paxton.yanamix.feature.player

import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot
import me.paxton.yanamix.videoplayer.api.PlayerScreenshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer

/**
 * 「捕获 → 保存」事务的行为验证：顺序、失败分流、取消，以及入口能力门控与建议文件名。
 *
 * 这里不碰任何平台能力（没有对话框、没有文件），因此每条断言只关于**事务语义本身**；
 * 平台保存器的原子写入与原件保全在 desktopTest 的 `DesktopPlayerScreenshotSaverTest` 单独验证。
 */
class PlayerScreenshotActionTest {

    @Test
    fun captureRunsBeforeSave() = runTest {
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) { PlayerResult.Success(shot()) }
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Saved }

        val outcome = captureAndSavePlayerScreenshot(player, saver, "Yanamix-20261009-120000-abcdef01.png")

        assertEquals(PlayerScreenshotOutcome.Saved, outcome)
        assertEquals(listOf("capture", "save"), calls)
    }

    @Test
    fun captureFailureNeverOpensTheSaveDialog() = runTest {
        val calls = mutableListOf<String>()
        val error = PlayerError.InvalidState("The current media has no video track to capture.")
        val player = screenshotPlayer(calls) { PlayerResult.Failure(error) }
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Saved }

        val outcome = captureAndSavePlayerScreenshot(player, saver, "Yanamix-x.png")

        assertEquals(PlayerScreenshotOutcome.CaptureFailed(error), outcome)
        assertEquals(listOf("capture"), calls)
        assertEquals(0, saver.calls, "a failed capture must not reach the platform saver at all")
    }

    @Test
    fun backendWithoutScreenshotSupportFailsWithoutCallingTheSaver() = runTest {
        val calls = mutableListOf<String>()
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Saved }

        val outcome = captureAndSavePlayerScreenshot(FakeMediaPlayer(), saver, "Yanamix-x.png")

        val failure = assertIs<PlayerScreenshotOutcome.CaptureFailed>(outcome)
        assertEquals(PlayerError.UnsupportedOperation::class, failure.error::class)
        assertEquals(0, saver.calls)
    }

    @Test
    fun userCancellationIsNotAFailure() = runTest {
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) { PlayerResult.Success(shot()) }
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Cancelled }

        assertEquals(
            PlayerScreenshotOutcome.Cancelled,
            captureAndSavePlayerScreenshot(player, saver, "Yanamix-x.png"),
        )
    }

    @Test
    fun saveFailureKeepsItsCause() = runTest {
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) { PlayerResult.Success(shot()) }
        val cause = IllegalStateException("target is locked")
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Failure(cause) }

        val outcome = captureAndSavePlayerScreenshot(player, saver, "Yanamix-x.png")

        val saveFailed = assertIs<PlayerScreenshotOutcome.SaveFailed>(outcome)
        assertEquals(cause, saveFailed.cause)
    }

    @Test
    fun cancellingDuringSaveReportsNoOutcomeAndPropagates() = runTest {
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) { PlayerResult.Success(shot()) }
        val saveEntered = CompletableDeferred<Unit>()
        val saver = RecordingSaver(calls) { _, _ ->
            saveEntered.complete(Unit)
            awaitCancellation()
        }

        var outcome: PlayerScreenshotOutcome? = null
        val job = launch { outcome = captureAndSavePlayerScreenshot(player, saver, "Yanamix-x.png") }
        saveEntered.await()
        job.cancel()
        job.join()

        assertNull(outcome, "a cancelled action must not report Saved/Cancelled/Failed")
        assertTrue(job.isCancelled)
    }

    @Test
    fun screenshotFilesAreOnlyOfferedForVideoMediaWithSupportAndAPlatformSaver() {
        val videoMedia = videoMedia()
        val audioOnlyMedia = videoMedia().copy(tracks = PlayerTracks())
        val saver = RecordingSaver(mutableListOf()) { _, _ -> PlayerScreenshotSaveResult.Saved }

        assertTrue(canOfferPlayerScreenshot(screenshotPlayer(mutableListOf()) { PlayerResult.Success(shot()) }, saver, videoMedia))
        assertFalse(
            canOfferPlayerScreenshot(FakeMediaPlayer(), saver, videoMedia),
            "a backend without PlayerScreenshotSupport must not offer the entry",
        )
        assertFalse(
            canOfferPlayerScreenshot(screenshotPlayer(mutableListOf()) { PlayerResult.Success(shot()) }, null, videoMedia),
            "a platform without a saver must not offer the entry",
        )
        assertFalse(
            canOfferPlayerScreenshot(
                screenshotPlayer(mutableListOf()) { PlayerResult.Success(shot()) },
                saver,
                audioOnlyMedia,
            ),
            "audio-only media has no frame to capture",
        )
        assertFalse(canOfferPlayerScreenshot(null, saver, videoMedia))
        assertFalse(canOfferPlayerScreenshot(screenshotPlayer(mutableListOf()) { PlayerResult.Success(shot()) }, saver, null))
    }

    @Test
    fun suggestedFileNameCarriesOnlyPrefixTimestampAndToken() {
        val name = defaultPlayerScreenshotFileName(epochMillis = 1_760_000_000_000L, uniqueToken = "0a1b2c3d")

        assertTrue(name.startsWith("Yanamix-"), "unexpected prefix: $name")
        assertTrue(name.endsWith(".png"), "unexpected suffix: $name")
        assertTrue(name.endsWith("-0a1b2c3d.png"), "unexpected token placement: $name")
        assertTrue(
            Regex("""^Yanamix-\d{8}-\d{6}-0a1b2c3d\.png$""").matches(name),
            "the timestamp segment must be the platform's yyyyMMdd-HHmmss form, was: $name",
        )
    }

    @Test
    fun productionFileNameUsesASeededRandomTokenAndStaysFreeOfMediaIdentity() {
        val first = playerScreenshotFileName(epochMillis = 1_760_000_000_000L, random = Random(42))
        val second = playerScreenshotFileName(epochMillis = 1_760_000_000_000L, random = Random(42))

        assertEquals(first, second, "the same seed must produce the same name (no hidden state)")
        assertTrue(Regex("""^Yanamix-\d{8}-\d{6}-[0-9a-f]{8}\.png$""").matches(first), "unexpected name: $first")
        assertFalse(first.contains("http"), "no URL may leak into the file name")
        assertFalse(first.contains("/"), "no path separator may leak into the file name")
    }

    // ------------------------------------------------------------------ fixtures

    private fun shot(): PlayerScreenshot = PlayerScreenshot(pngBytes = byteArrayOf(1, 2, 3, 4), width = 2, height = 2)

    private fun videoMedia(): PlayerMedia = PlayerMedia(
        id = "media",
        title = "A title that must never reach the file name",
        sources = listOf(PlayerMediaSource(id = "source", uri = "https://example.invalid/video")),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1"))),
    )
}

/** 在委托的 [MediaPlayer] 之上补上可选截图能力；`captureScreenshot` 的调用会记进 [calls]。 */
private class ScreenshotCapablePlayer(
    private val delegate: MediaPlayer,
    private val calls: MutableList<String>,
    private val capture: suspend () -> PlayerResult<PlayerScreenshot>,
) : MediaPlayer by delegate, PlayerScreenshotSupport {
    override suspend fun captureScreenshot(): PlayerResult<PlayerScreenshot> {
        calls.add("capture")
        return capture()
    }
}

private class RecordingSaver(
    private val callLog: MutableList<String>,
    private val behavior: suspend (PlayerScreenshot, String) -> PlayerScreenshotSaveResult,
) : PlayerScreenshotSaver {
    /** 保存被调用的次数。捕获失败时它必须保持 0（用户连保存对话框都不该看到）。 */
    var calls: Int = 0
        private set

    override suspend fun save(
        screenshot: PlayerScreenshot,
        suggestedFileName: String,
    ): PlayerScreenshotSaveResult {
        callLog.add("save")
        calls += 1
        return behavior(screenshot, suggestedFileName)
    }
}

/**
 * [PlayerScreenshotActionController] 的生命周期规则：忙态、在途取消、迟到结果隔离——这些都不是纯事务
 * 测试能覆盖的。
 */
class PlayerScreenshotActionControllerTest {

    @Test
    fun startWhileBusyIsIgnoredAndOnlyOneActionRuns() = runTest {
        val calls = mutableListOf<String>()
        val hold = CompletableDeferred<Unit>()
        val player = screenshotPlayer(calls) { hold.await(); PlayerResult.Success(sampleShot()) }
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Saved }
        val controller = PlayerScreenshotActionController(scope = this)

        controller.start(player, saver, "one.png")
        runCurrent()
        assertTrue(controller.busy.value)

        controller.start(player, saver, "two.png") // 忙时忽略，不排队
        runCurrent()

        hold.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("capture", "save"), calls, "a second click while busy must not start a second action")
        assertFalse(controller.busy.value)
        assertEquals(
            localizedAppText(
                simplifiedChinese = "截图已保存",
                english = "Screenshot saved",
                language = AppLanguageSettings.currentDisplayLanguage,
            ),
            controller.notice.value,
        )
    }

    @Test
    fun cancellingAnInFlightRoundDropsItsResultAndClearsBusy() = runTest {
        val calls = mutableListOf<String>()
        val hold = CompletableDeferred<Unit>()
        val player = screenshotPlayer(calls) { hold.await(); PlayerResult.Success(sampleShot()) }
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Saved }
        val controller = PlayerScreenshotActionController(scope = this)

        controller.start(player, saver, "one.png")
        runCurrent()
        controller.cancelActive() // 换集 / 退出 / 卸载走这条
        hold.complete(Unit)
        advanceUntilIdle()

        assertNull(controller.notice.value, "a cancelled round must not surface any notice")
        assertFalse(controller.busy.value)
        assertEquals(listOf("capture"), calls, "the cancelled round must not reach the saver")
    }

    @Test
    fun aStaleRoundsFinallyMustNotClearTheNewRoundsBusyState() = runTest {
        val calls = mutableListOf<String>()
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        var index = 0
        val player = screenshotPlayer(calls) { gates[index].await(); PlayerResult.Success(sampleShot()) }
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Saved }
        val controller = PlayerScreenshotActionController(scope = this)

        controller.start(player, saver, "one.png")
        runCurrent()

        index = 1
        controller.cancelActive()
        controller.start(player, saver, "two.png") // 新一轮立刻置 busy=true
        runCurrent() // 旧轮次的取消 continuation 在这里跑它的 finally

        assertTrue(
            controller.busy.value,
            "the cancelled round's finally must not clear the busy state of the round that replaced it",
        )

        gates[1].complete(Unit)
        advanceUntilIdle()
        assertFalse(controller.busy.value)
    }

    @Test
    fun captureFailureShowsALocalizedNoticeAndLogsTheTechnicalCause() = runTest {
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) {
            PlayerResult.Failure(PlayerError.InvalidState("the current media has no video track to capture"))
        }
        val saver = RecordingSaver(calls) { _, _ -> PlayerScreenshotSaveResult.Saved }
        val logger = RecordingLogger()
        val controller = PlayerScreenshotActionController(scope = this, logger = logger)

        controller.start(player, saver, "one.png")
        advanceUntilIdle()

        val notice = controller.notice.value
        assertEquals(
            localizedAppText(
                simplifiedChinese = "当前无法截图",
                english = "Screenshot is unavailable right now",
                language = AppLanguageSettings.currentDisplayLanguage,
            ),
            notice,
        )
        assertFalse(
            notice.orEmpty().contains("no video track"),
            "the raw backend message must not be spliced into the localized user notice",
        )
        assertEquals(0, saver.calls)
        assertTrue(
            logger.entries.any { it.contains("截图捕获失败") },
            "an ordinary capture failure must be logged, not only a thrown Throwable, entries: ${logger.entries}",
        )
    }

    @Test
    fun saveFailureShowsALocalizedNoticeAndLogsTheCause() = runTest {
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) { PlayerResult.Success(sampleShot()) }
        val saver = RecordingSaver(calls) { _, _ ->
            PlayerScreenshotSaveResult.Failure(java.io.IOException("the disk is full at C:/secret-target.png"))
        }
        val logger = RecordingLogger()
        val controller = PlayerScreenshotActionController(scope = this, logger = logger)

        controller.start(player, saver, "one.png")
        advanceUntilIdle()

        val notice = controller.notice.value
        assertEquals(
            localizedAppText(
                simplifiedChinese = "截图保存失败",
                english = "Saving the screenshot failed",
                language = AppLanguageSettings.currentDisplayLanguage,
            ),
            notice,
        )
        assertFalse(notice.orEmpty().contains("secret-target"), "technical detail belongs in the log, not the notice")
        assertTrue(logger.entries.any { it.contains("截图保存失败") })
    }

    @Test
    fun vmLevelErrorFromTheActionEscapesInsteadOfBecomingAnOrdinaryFailureNotice() = runTest {
        // 后端契约（MediampScreenshot.capture / writeScreenshotAtomically）已把 VM 级 Error 定为「继续上抛」；
        // 控制器是最后一个消费层，必须同样不把它吞成普通「截图失败」提示——否则 OOM 会被伪装成「可重试的
        // 用户可见失败」，调用链两端语义就不一致了。这里用一个独立的 scope（SupervisorJob + 异常处理器）
        // 承接逃逸出来的 Error，模拟生产里 launch 到宿主 scope 的真实路径。
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) { PlayerResult.Success(sampleShot()) }
        val saver = RecordingSaver(calls) { _, _ -> throw OutOfMemoryError("boom") }
        val escaped = CompletableDeferred<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() +
                StandardTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, error -> escaped.complete(error) },
        )
        val controller = PlayerScreenshotActionController(scope = scope)

        controller.start(player, saver, "one.png")
        advanceUntilIdle()

        assertTrue(escaped.isCompleted, "a VM-level Error must escape the action boundary, not be swallowed")
        assertIs<OutOfMemoryError>(escaped.getCompleted())
        assertNull(
            controller.notice.value,
            "a VM Error must not surface as an ordinary screenshot-failure notice, was: ${controller.notice.value}",
        )
        assertFalse(controller.busy.value, "the action must not stay busy after the failure")
    }

    @Test
    fun thrownOrdinaryErrorIsCaughtAsALocalizedNoticeAndLogged() = runTest {
        // 与上一个用例相反：普通异常（非取消、非 Error）仍必须在动作边界被接住，记 Warning 并给出本地化
        // 提示，不逃逸出去打断播放页。走的正是 run() 里 catch(Exception) 那条分支（区别于 toNotice 的
        // 结果分流），因此捕获/保存两阶段**抛出**异常时都要回到「截图失败」这一个用户可见结果。
        val calls = mutableListOf<String>()
        val player = screenshotPlayer(calls) { PlayerResult.Success(sampleShot()) }
        val saver = RecordingSaver(calls) { _, _ -> throw IllegalStateException("the platform saver blew up") }
        val logger = RecordingLogger()
        val controller = PlayerScreenshotActionController(scope = this, logger = logger)

        controller.start(player, saver, "one.png")
        advanceUntilIdle()

        assertEquals(
            localizedAppText(
                simplifiedChinese = "截图失败",
                english = "Screenshot failed",
                language = AppLanguageSettings.currentDisplayLanguage,
            ),
            controller.notice.value,
        )
        assertFalse(
            controller.notice.value.orEmpty().contains("blew up"),
            "the raw exception message must not be spliced into the localized notice",
        )
        assertTrue(
            logger.entries.any { it.contains("截图动作失败") },
            "an unexpected ordinary exception must be logged, entries: ${logger.entries}",
        )
        assertFalse(controller.busy.value)
    }
}

/** 记录日志行为的替身；本测试只关心「是否记了、记了什么」，不关心格式。 */
private class RecordingLogger : AppLogger {
    val entries: MutableList<String> = mutableListOf()

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        entries += "$level $tag $message"
    }
}

private fun sampleShot(): PlayerScreenshot =
    PlayerScreenshot(pngBytes = byteArrayOf(9, 8, 7, 6), width = 2, height = 2)

/** 无状态截图玩家：捕获调用被记进 [calls]，具体行为由 [capture] 决定。两个测试类共用。 */
private fun screenshotPlayer(
    calls: MutableList<String>,
    capture: suspend () -> PlayerResult<PlayerScreenshot>,
): MediaPlayer = ScreenshotCapablePlayer(FakeMediaPlayer(), calls, capture)
