package me.paxton.yanamix.videoplayer.backend.mediamp

import androidx.compose.ui.awt.ComposeWindow
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

/**
 * [withMediampTestSurface] 夹具自身的清理验证：窗口在「正常返回 / block 抛错 / 协程取消」三种退出下
 * 都必须被 dispose。用 `isDisplayable`（dispose 后为 false）判定，而不是 `Window.getWindows()` 计数
 * ——后者在 dispose 后仍计着该窗口，无法区分释放（见夹具 KDoc）。
 *
 * 不加载媒体，故用占位播放器（`UnavailableMediampMediaPlayerFactory` 产出的实例）即可：本类只验证
 * 窗口生命周期，不验证渲染。仍需要图形环境。
 *
 * 整例终止保障：每个用例带 `@Test(timeout = 60_000)`（沿用本模块 native 测试既有 60s 预算）在 JUnit
 * 层兜底。窗口创建/销毁走 Swing EDT（[kotlinx.coroutines.Dispatchers.Swing]），一旦外部调度或
 * 协作清理卡住，`entered.await()`/`cancelAndJoin()` 这类挂起点不受协程内 `withTimeout` 覆盖
 * （超时只作用于被它包裹的那段），只有 JUnit 整例超时能保证用例被判失败而不是无限挂起。
 * 这是测试失败检测，不是产品路径的等待限制。
 */
class MediampTestSurfaceTest {

    @Test(timeout = 60_000)
    fun disposesWindowOnNormalCompletion() = runBlocking {
        assumeGraphicsEnvironment()
        val player = UnavailableMediampMediaPlayerFactory("fixture cleanup test").createPlayer()
        var window: ComposeWindow? = null
        withMediampTestSurfaceWindow(player) { created ->
            window = created
            assertTrue(created.isDisplayable, "the window must be displayable while the block runs")
        }
        assertFalse(window!!.isDisplayable, "the window must be disposed after a normal block")
    }

    @Test(timeout = 60_000)
    fun disposesWindowWhenBlockThrows() = runBlocking {
        assumeGraphicsEnvironment()
        val player = UnavailableMediampMediaPlayerFactory("fixture cleanup test").createPlayer()
        var window: ComposeWindow? = null
        val thrown = assertFailsWith<IllegalStateException> {
            withMediampTestSurfaceWindow(player) { created ->
                window = created
                throw IllegalStateException("block failure")
            }
        }
        assertEquals("block failure", thrown.message)
        assertFalse(window!!.isDisplayable, "the window must be disposed when the block throws")
    }

    @Test(timeout = 60_000)
    fun disposesWindowWhenCancelled() = runBlocking {
        assumeGraphicsEnvironment()
        val player = UnavailableMediampMediaPlayerFactory("fixture cleanup test").createPlayer()
        var window: ComposeWindow? = null
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            withMediampTestSurfaceWindow(player) { created ->
                window = created
                entered.complete(Unit)
                // 挂起直到被取消：验证 NonCancellable + Swing dispose 在取消路径也会执行。
                awaitCancellation()
            }
        }
        // 进入信号与 join 都在窗口创建/清理可能的挂起点上：用同预算 withTimeout 让「窗口一直建不出来」
        // 或「取消后 join 卡住」在此显式失败（JUnit 整例超时另有兜底，见类 KDoc；此处不替代它）。
        withTimeout(60_000) { entered.await() }
        withTimeout(60_000) { job.cancelAndJoin() }
        assertFalse(window!!.isDisplayable, "the window must be disposed on cancellation")
    }
}
