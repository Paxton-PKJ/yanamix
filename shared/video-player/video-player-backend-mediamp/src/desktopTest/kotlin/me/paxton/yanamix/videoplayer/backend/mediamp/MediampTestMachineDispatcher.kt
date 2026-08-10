package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * 测试用的 MediaMP 状态机确认线程。
 *
 * MediaMP 0.3.0（state-v2）把状态机固定在构造时给定的 mainDispatcher 上，并在首次执行时捕获该
 * 线程身份，之后所有播放命令都要求同一线程（不符即抛 IllegalStateException）。
 *
 * 生产环境用默认的 [kotlinx.coroutines.Dispatchers.Main]（Swing EDT），因为应用存活期间 Compose
 * 窗口常驻、EDT 身份稳定。但**无窗口的测试进程不能用 EDT**：AWT 在没有可显示窗口且事件队列空闲时
 * 会终止 EventDispatchThread，下次派发再新建一个，线程身份因此改变，MediaMP 的线程校验必然失败。
 * 这里改用独占的单线程调度器（身份恒定），属 MediaMP 明确支持的构造参数覆盖
 * （spec §4「Constructor-overridable（headless/tests）」），不改变任何被测的产品逻辑。
 *
 * 守护线程：测试进程退出时无需显式关闭。
 */
internal fun mediampTestMachineDispatcher(): CoroutineDispatcher =
    Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mediamp-test-machine").apply { isDaemon = true }
    }.asCoroutineDispatcher()

/** 以稳定的状态机线程构造 Windows 工厂（见 [mediampTestMachineDispatcher]）。 */
internal fun windowsMediampTestFactory(): WindowsMediampMediaPlayerFactory =
    WindowsMediampMediaPlayerFactory(mainDispatcher = mediampTestMachineDispatcher())
