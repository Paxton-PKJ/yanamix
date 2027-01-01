package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot
import me.paxton.yanamix.videoplayer.api.PlayerScreenshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerStatsOverlayVisibilitySupport
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState

/**
 * 全页锁定的**生命周期**验证：锁定前置（取消截图 + 抑制统计，成功后置锁）、解锁恢复、失败不困住用户、
 * 重入、前置进行中的截图门控、退出/异常/VM Error 的任务生命周期，以及「不写到新 player / 旧恢复不覆盖新锁」。
 *
 * 这些规则既不是纯状态翻转（[PlayerPageLockState] 的测试覆盖那部分），也不适合拖起整个 PlayerRoute，
 * 故直接在**生产所有者** [PlayerPageLockController] 上验证——它就是 route 实际使用的那个类。
 */
class PlayerPageLockControllerTest {

    @Test
    fun lockSuppressesStatsBeforePresentingTheLockedState() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val player = RecordingStatsPlayer()

        controller.requestLock(player)
        assertFalse(lock.isLocked, "锁态必须在抑制成功之后才呈现")
        assertTrue(controller.transitioning.value, "锁定前置进行中必须可观察")

        advanceUntilIdle()

        assertTrue(lock.isLocked)
        assertFalse(controller.transitioning.value, "锁定完成后前置态必须归位")
        assertEquals(listOf(true), player.suppressedCalls)
    }

    @Test
    fun suppressionFailureKeepsThePageUnlockedAndShowsALocalNotice() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val player = RecordingStatsPlayer(results = listOf(PlayerResult.Failure(PlayerError.BackendFailure("rejected"))))

        controller.requestLock(player)
        advanceUntilIdle()

        assertFalse(lock.isLocked, "抑制失败不得把用户锁进仍显示统计的页面")
        assertEquals(
            PlayerFeedbackNotice(lockSuppressFailedText(), AppSnackbarSeverity.Error),
            controller.notice.value,
            "抑制失败必须给出 Error 语义的局部提示",
        )
        assertFalse(controller.transitioning.value)
    }

    @Test
    fun lockWithoutStatsSupportLocksImmediately() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))

        // 经典 mpv / Android / 假装配等不实现可选统计抑制接口的后端：直接进入锁态。
        controller.requestLock(FakeMediaPlayer())

        assertTrue(lock.isLocked)
    }

    @Test
    fun repeatedLockRequestsWhilePendingAreIgnored() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val gate = CompletableDeferred<Unit>()
        val player = RecordingStatsPlayer(beforeCall = { gate.await() })

        controller.requestLock(player)
        controller.requestLock(player)
        controller.requestLock(player)
        advanceUntilIdle()

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(true), player.suppressedCalls, "锁定前置进行中必须忽略重入请求")
        assertTrue(lock.isLocked)
    }

    @Test
    fun lockCancelsAnInFlightScreenshotAndClearsItsNotice() = runTest {
        val lock = PlayerPageLockState()
        val screenshots = PlayerScreenshotActionController(this)
        val controller = PlayerPageLockController(lock, this, screenshots)
        val saver = PlayerScreenshotSaver { _, _ -> PlayerScreenshotSaveResult.Saved }

        screenshots.start(HangingCapturePlayer(), saver, "x.png")
        assertTrue(screenshots.busy.value, "precondition: a screenshot action is in flight")

        controller.requestLock(RecordingStatsPlayer())
        advanceUntilIdle()

        assertFalse(screenshots.busy.value, "锁定必须取消在途截图，避免锁定后晚弹保存对话框")
        assertNull(screenshots.notice.value)
    }

    /**
     * 第 4 项：native 抑制挂起时页面尚未锁，截图入口**未及禁用**的窗口里可能又起一轮截图。锁定发布前
     * 必须再取消一次在途截图——否则保存对话框会在锁定之后才弹出，穿透锁态。
     */
    @Test
    fun screenshotAttemptedWhileTheLockPrerequisiteIsInFlightIsCancelledBeforeLockPublishes() = runTest {
        val lock = PlayerPageLockState()
        val screenshots = PlayerScreenshotActionController(this)
        val controller = PlayerPageLockController(lock, this, screenshots)
        val suppressGate = CompletableDeferred<Unit>()
        val statsPlayer = RecordingStatsPlayer(beforeCall = { suppressed -> if (suppressed) suppressGate.await() })
        var saves = 0
        val saver = PlayerScreenshotSaver { _, _ -> saves++; PlayerScreenshotSaveResult.Saved }

        controller.requestLock(statsPlayer)
        assertTrue(controller.transitioning.value, "precondition: 锁定前置进行中")

        // 模拟前置在途窗口里“漏网”的一次截图点击：capture 挂起，尚未走到保存。
        screenshots.start(HangingCapturePlayer(), saver, "x.png")
        assertTrue(screenshots.busy.value, "precondition: 截图已起且 capture 在途")
        runCurrent()
        assertFalse(lock.isLocked, "precondition: 抑制未返回前页面尚未锁")

        suppressGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(lock.isLocked, "抑制成功后应进入锁态")
        assertFalse(screenshots.busy.value, "锁定发布前必须取消在途截图")
        assertEquals(0, saves, "锁定后不得写文件 / 弹保存对话框")
        assertNull(screenshots.notice.value, "被取消的截图不得留下提示")
    }

    @Test
    fun unlockPutsTheUiFirstThenRestoresStats() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val player = RecordingStatsPlayer()

        controller.requestLock(player)
        advanceUntilIdle()

        controller.requestUnlock()
        assertFalse(lock.isLocked, "解除必须先让 UI 可操作，不能被 native 恢复拖住")

        advanceUntilIdle()
        assertEquals(listOf(true, false), player.suppressedCalls)
    }

    @Test
    fun restoreFailureStillUnlocksAndShowsALocalNotice() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val player = RecordingStatsPlayer(
            results = listOf(
                PlayerResult.Success(Unit),
                PlayerResult.Failure(PlayerError.BackendFailure("rejected")),
            ),
        )

        controller.requestLock(player)
        advanceUntilIdle()
        controller.requestUnlock()
        advanceUntilIdle()

        assertFalse(lock.isLocked, "恢复 native 统计失败不得把用户困在锁定态")
        assertEquals(
            PlayerFeedbackNotice(unlockRestoreFailedText(), AppSnackbarSeverity.Warning),
            controller.notice.value,
            "恢复统计失败必须给出 Warning 语义的局部提示",
        )
    }

    @Test
    fun unlockWithoutAPriorSuppressionDoesNotTouchTheBackend() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val player = RecordingStatsPlayer()

        controller.requestUnlock()
        advanceUntilIdle()

        assertFalse(lock.isLocked)
        assertTrue(player.suppressedCalls.isEmpty())
    }

    /**
     * 第 5 项：解除的 native 恢复**在途**时又发生一次新的锁定，且新锁发生在**另一台** player 上（真实参与）。
     * 串行化保证旧恢复先落地、新抑制后落地（旧恢复不得覆盖新锁）；旧恢复的迟到结果不得写新锁的提示。
     */
    @Test
    fun aNewLockOnANewerPlayerIsNotClobberedByTheInFlightOldRestore() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val order = mutableListOf<String>()
        val restoreGate = CompletableDeferred<Unit>()
        val playerA = RecordingStatsPlayer(
            label = "A",
            order = order,
            beforeCall = { suppressed -> if (!suppressed) restoreGate.await() },
        )
        val playerB = RecordingStatsPlayer(label = "B", order = order)

        controller.requestLock(playerA)
        advanceUntilIdle()
        assertTrue(lock.isLocked, "precondition: A 已锁")

        // 解除 A：恢复在途（受 gate 拦住）。
        controller.requestUnlock()
        runCurrent()
        assertFalse(lock.isLocked)

        // 恢复还没回来就又锁定，并且这次是**新的** player B 参与（不是创建后从不传入的桩）。
        controller.requestLock(playerB)
        advanceUntilIdle()
        assertFalse(lock.isLocked, "B 的抑制尚未返回、旧恢复还占着串行边界，锁态不得先行")

        restoreGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(lock.isLocked, "新锁最终必须成立")
        assertEquals(listOf(true, false), playerA.suppressedCalls, "A 必须先被抑制、再被恢复")
        assertEquals(listOf(true), playerB.suppressedCalls, "B 必须被抑制（它真实参与）")
        assertEquals(
            listOf("A:true", "A:false", "B:true"),
            order,
            "native 操作必须串行且旧恢复先于新抑制落地，旧恢复不得覆盖新锁",
        )

        // 解除最终的锁：只写回实际被抑制的 B。
        controller.requestUnlock()
        advanceUntilIdle()
        assertEquals(listOf(true, false), playerB.suppressedCalls)
        assertEquals(listOf("A:true", "A:false", "B:true", "B:false"), order)
    }

    /** 第 5 项：退出播放页要取消在途锁定任务——退出动画期间 route 仍被保留，晚返回的抑制不得再置锁。 */
    @Test
    fun exitCancelsThePendingLockAndRejectsItsLateResult() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val gate = CompletableDeferred<Unit>()
        val player = RecordingStatsPlayer(beforeCall = { suppressed -> if (suppressed) gate.await() })

        controller.requestLock(player)
        runCurrent()
        assertTrue(controller.transitioning.value)

        controller.onExit()
        assertFalse(controller.transitioning.value, "退出必须立刻结束前置态")

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(lock.isLocked, "退出后晚返回的 native 抑制不得再置锁")
        assertTrue(player.suppressedCalls.isEmpty(), "被取消的抑制不得记成一次成功")
        assertNull(controller.notice.value)
    }

    /** 第 5 项：普通 Exception 不得逃逸，转为局部提示（不锁定）。 */
    @Test
    fun ordinaryExceptionFromTheNativeSuppressionBecomesALocalNotice() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))

        controller.requestLock(ThrowingStatsPlayer(RuntimeException("boom")))
        advanceUntilIdle()

        assertFalse(lock.isLocked)
        assertNotNull(controller.notice.value, "普通异常必须转成局部提示")
        assertFalse(controller.transitioning.value)
    }

    /** 第 5 项：CancellationException 是取消、不是失败——不得转成锁定失败提示。 */
    @Test
    fun cancellationFromTheNativeSuppressionDoesNotBecomeANotice() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))

        controller.requestLock(ThrowingStatsPlayer(CancellationException("cancelled")))
        advanceUntilIdle()

        assertFalse(lock.isLocked)
        assertNull(controller.notice.value, "取消不得被报成锁定失败")
    }

    /** 第 5 项：VM 级 Error（OOM 等）必须透传，不得被伪装成锁定失败。 */
    @Test
    fun vmLevelErrorFromTheNativeSuppressionPropagates() {
        val lock = PlayerPageLockState()
        var caught: Throwable? = null
        val handler = CoroutineExceptionHandler { _, throwable -> caught = throwable }
        // Unconfined + 无竞争的 Mutex：抑制体同步跑到抛出点，异常直接进入 handler。
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        try {
            val controller = PlayerPageLockController(lock, scope, PlayerScreenshotActionController(scope))
            controller.requestLock(ThrowingStatsPlayer(OutOfMemoryError("oom")))

            assertIs<OutOfMemoryError>(caught, "VM 级 Error 必须透传，不得被吞成锁定失败")
            assertFalse(lock.isLocked)
        } finally {
            scope.cancel()
        }
    }

    /**
     * 第 4 项：退出动画被重入中止时，同一 route 槽位会从 `isExiting=true` 回到 `false`。若 [onExit] 置的
     * `exiting` 永不复位，该 controller 会永久拒绝再次锁定。onActive 显式恢复活跃并做 epoch 隔离，且旧退出
     * job 的迟到结果不得写新活跃状态。
     */
    @Test
    fun exitThenReactivateOnTheSameControllerLetsThePageLockAgain() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val gate = CompletableDeferred<Unit>()
        val exitingPlayer = RecordingStatsPlayer(beforeCall = { suppressed -> if (suppressed) gate.await() })

        controller.requestLock(exitingPlayer)
        runCurrent()
        assertTrue(controller.transitioning.value, "precondition: 退出前锁定前置在途")

        // 开始退出（取消在途锁定），随后退出动画被中止、route 重新活跃。
        controller.onExit()
        controller.onActive()

        // 旧退出 job 的迟到结果不得写新活跃状态。
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(lock.isLocked, "被取消的旧任务迟到结果不得置锁新活跃状态")
        assertNull(controller.notice.value)

        // 恢复活跃后，同一 controller 必须能再次锁定，且新的 player 真实参与。
        val freshPlayer = RecordingStatsPlayer()
        controller.requestLock(freshPlayer)
        advanceUntilIdle()
        assertTrue(lock.isLocked, "恢复活跃后同一 controller 必须能再次锁定")
        assertEquals(listOf(true), freshPlayer.suppressedCalls)
    }

    /**
     * 第 3 项：截图点击的**执行期门控**（生产 Route 的截图回调直接调用的 [PlayerPageLockController.canStartScreenshot]）
     * 读**实时值**而非重组快照。requestLock 在挂起前已同步把 transitioning 置真（此时 UI 尚未重组），门控必须
     * 当场拒绝；锁定成立后同样拒绝。若改读 collectAsState 快照，这个「发射与重组之间」的窗口就会误放行截图，
     * 导致锁定后才弹保存对话框穿透锁态。
     */
    @Test
    fun theScreenshotExecutionGateReadsLiveStateNotARecomposedSnapshot() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val gate = CompletableDeferred<Unit>()
        val player = RecordingStatsPlayer(beforeCall = { suppressed -> if (suppressed) gate.await() })

        assertTrue(controller.canStartScreenshot(), "precondition: 未锁定且无前置，允许开始截图")

        controller.requestLock(player)
        // 同步断言：transitioning 已置真、锁态尚未成立——执行期门控必须读到这个实时中间态。
        assertTrue(controller.transitioning.value)
        assertFalse(controller.canStartScreenshot(), "锁定前置在途时执行期门控必须拒绝（读实时值，不是快照）")

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(lock.isLocked)
        assertFalse(controller.canStartScreenshot(), "已锁定时执行期门控必须拒绝")
    }

    /**
     * L-R3 第 1 项：旧锁定 job 的**迟到 finally** 不得清掉新请求的 transition。
     *
     * 交错必须是**确定性**的、不能靠「立即取消」碰运气：旧 job 在 native 抑制里用 [NonCancellable] 门控挂起，
     * 所以 [PlayerPageLockController.onExit] 的取消**不会立即**打断它（其 finally 被推迟到 [oldGate] 释放之后）；
     * 随后 [PlayerPageLockController.onActive] → 新 requestLock 把 `_transitioning` 重新置真，而新 job 因
     * [PlayerPageLockController] 的 nativeOps 串行边界仍被旧 job 占着，只能等待抑制。
     *
     * 此时释放旧门：旧 job 走完取消路径、执行迟到 finally，**而新请求的抑制仍挂在 [newGate] 上**——这正是
     * 旧实现「finally 无条件 `_transitioning=false`」会误清新门控的窗口。修正后 finally 仅在 `request == epoch`
     * 时清，故此处 transition 必须仍为真、截图执行期门控必须拒绝。
     */
    @Test
    fun aSupersededLocksLateFinallyDoesNotClearTheNewRequestsTransition() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))
        val oldGate = CompletableDeferred<Unit>()
        val newGate = CompletableDeferred<Unit>()
        // 旧 job：抑制时用 NonCancellable 挂住——取消不立即打断，finally 推迟到 oldGate 释放。
        val oldPlayer = RecordingStatsPlayer(
            label = "old",
            beforeCall = { suppressed -> if (suppressed) withContext(NonCancellable) { oldGate.await() } },
        )
        // 新 job：抑制用普通 await 挂住——旧 finally 之后它仍应处于「抑制在途」。
        val newPlayer = RecordingStatsPlayer(
            label = "new",
            beforeCall = { suppressed -> if (suppressed) newGate.await() },
        )

        controller.requestLock(oldPlayer)
        runCurrent()
        assertTrue(controller.transitioning.value, "precondition: 旧锁定前置在途")

        // 退出（取消旧 job，但它在 NonCancellable 里未被打断）→ 退出动画中止、恢复活跃。
        controller.onExit()
        controller.onActive()

        // 新请求：同步把 transition 重新置真；因旧 job 仍占着 nativeOps，其抑制只能排队等待。
        controller.requestLock(newPlayer)
        runCurrent()
        assertTrue(controller.transitioning.value, "precondition: 新请求已置真且抑制尚未返回")

        // 释放旧门：旧 job 走完取消路径、执行迟到 finally；新请求抑制仍挂在 newGate 上。
        oldGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(
            controller.transitioning.value,
            "旧 job 的迟到 finally 不得清掉仍在新请求手里的 transition",
        )
        assertFalse(
            controller.canStartScreenshot(),
            "新请求抑制在途时截图执行期门控必须拒绝（不得被旧 finally 误放行）",
        )
        assertFalse(lock.isLocked, "新请求抑制尚未成功，锁态不得先行")

        // 放行新请求：锁定成立且 transition 归位，证明它确实是被新请求持有、只是尚未完成。
        newGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(lock.isLocked, "新请求抑制成功后必须置锁")
        assertFalse(controller.transitioning.value, "新请求完成后前置态必须归位")
    }

    /**
     * L-R3 第 2 项：退出（动画保留 route）期间截图执行期门控必须拒绝重新起一轮截图，恢复活跃后自动允许。
     *
     * [PlayerPageLockController.onExit] 取消了在途截图，但退出动画期间 route 仍被保留、点击回调仍可能被触发；
     * 若门控不读 [exiting]，就会在页面滑走前又起一轮截图并晚弹保存对话框。
     */
    @Test
    fun screenshotIsRefusedWhileExitingAndAllowedAgainOnceReactivated() = runTest {
        val lock = PlayerPageLockState()
        val controller = PlayerPageLockController(lock, this, PlayerScreenshotActionController(this))

        assertTrue(controller.canStartScreenshot(), "precondition: 活跃且未锁定，允许开始截图")

        controller.onExit()
        assertFalse(controller.canStartScreenshot(), "退出（动画保留 route）期间必须拒绝重新起一轮截图")

        controller.onActive()
        assertTrue(controller.canStartScreenshot(), "恢复活跃后必须重新允许截图")
    }

    /**
     * 记录抑制调用、可失败 / 门控 / 抛错的 fake：继承 fake 后端，只覆写可选统计抑制能力。
     *
     * [beforeCall] 在记录前按 `suppressed` 值挂起（用于受控交错）；[order] + [label] 用于断言跨 player 的
     * native 操作顺序。
     */
    private class RecordingStatsPlayer(
        private val label: String = "p",
        private val order: MutableList<String>? = null,
        private val results: List<PlayerResult<Unit>> = listOf(PlayerResult.Success(Unit)),
        private val beforeCall: (suspend (Boolean) -> Unit)? = null,
    ) : MediaPlayer by FakeMediaPlayer(), PlayerStatsOverlayVisibilitySupport {
        val suppressedCalls = mutableListOf<Boolean>()

        override suspend fun setStatsOverlaySuppressed(suppressed: Boolean): PlayerResult<Unit> {
            beforeCall?.invoke(suppressed)
            order?.add("$label:$suppressed")
            val index = suppressedCalls.size
            suppressedCalls += suppressed
            return results.getOrElse(index) { results.last() }
        }
    }

    /** 抑制调用直接抛异常 / Error 的 fake，用于验证调用链的异常语义。 */
    private class ThrowingStatsPlayer(private val throwable: Throwable) :
        MediaPlayer by FakeMediaPlayer(), PlayerStatsOverlayVisibilitySupport {
        override suspend fun setStatsOverlaySuppressed(suppressed: Boolean): PlayerResult<Unit> = throw throwable
    }

    /** 支持截图但捕获永不返回：用于制造「在途截图」。 */
    private class HangingCapturePlayer : MediaPlayer by FakeMediaPlayer(), PlayerScreenshotSupport {
        override suspend fun captureScreenshot(): PlayerResult<PlayerScreenshot> = awaitCancellation()
    }
}
