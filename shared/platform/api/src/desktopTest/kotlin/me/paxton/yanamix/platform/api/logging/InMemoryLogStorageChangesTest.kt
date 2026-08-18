package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [LogStorage.changes] 变更信号契约（ADR-0049）。
 *
 * 该信号是日志查看器「实时追加」的基础：查看器订阅它并在收到后重读全量重建树，取代原先每 2 秒的轮询。
 * 因此这里锁定三件事：追加会发信号、清空会发信号、以及**写日志路径永不因无人消费而阻塞**——后者是关键，
 * 日志写入不能被 UI 是否在看着而拖慢或挂住。
 */
class InMemoryLogStorageChangesTest {

    private fun entry(message: String) = LogEntry(
        timestamp = 1L,
        level = LogLevel.Info,
        tag = "Test",
        message = message,
    )

    /**
     * 「订阅即得一次」是 [LogStorage.changes] 的**契约**而非实现细节——查看器据此不再自己做补发全量读取
     * （那会引入「读完与订阅上之间丢信号」的窗口）。若哪天有人删掉 `replay = 1` 或新增一个不遵守该约定的
     * 实现，进入查看器时订阅上却收不到任何信号，画面会停在 init 那一次性加载的内容上直到有无关日志到来——
     * 空闲应用上就是永久冻结。故此处显式锁定：全新的、从未变更过的存储，订阅也必须立刻拿到一条。
     */
    @Test
    fun subscribingAloneYieldsOneSignalOnFreshStorage() = runTest {
        val storage = InMemoryLogStorage(maxCapacity = 10)

        // 不做任何 append / clear，直接订阅。
        val firstSignal = launch { storage.changes.first() }

        firstSignal.join() // 收不到则测试超时失败。
        assertEquals(0, storage.getLogCount())
    }

    /**
     * 追加会发出**新**信号。
     *
     * 必须先把订阅时那条 replay 信号消掉再计数：否则 `changes.first()` 直接从 replay 缓存返回、
     * 在 append 发生之前就完成，断言遂与「append 到底发不发信号」无关。（此坑已实证：把两处
     * `notifyChanged()` 全删掉，早期版本的本文件 5 个用例仍全绿。）
     */
    @Test
    fun appendEmitsChangeSignal() = runTest {
        val storage = InMemoryLogStorage(maxCapacity = 10)
        val signals = mutableListOf<Unit>()
        val collector = launch { storage.changes.collect { signals += it } }
        yield()
        // 订阅即得一次：先确认这条 replay 信号已到手，之后的增量才归因于 append。
        assertEquals(1, signals.size, "订阅应先收到一条 replay 信号")

        storage.append(entry("hello"))
        yield()
        collector.cancel()

        assertEquals(2, signals.size, "append 应额外发出一条信号，实际共 ${signals.size} 条")
        assertEquals(1, storage.getLogCount())
    }

    /** 清空会发出**新**信号。计数方式同上，避免被 replay 那条蒙过。 */
    @Test
    fun clearEmitsChangeSignal() = runTest {
        val storage = InMemoryLogStorage(maxCapacity = 10)
        storage.append(entry("hello"))
        val signals = mutableListOf<Unit>()
        val collector = launch { storage.changes.collect { signals += it } }
        yield()
        val baseline = signals.size

        storage.clearAllLogs()
        yield()
        collector.cancel()

        assertEquals(baseline + 1, signals.size, "clearAllLogs 应额外发出一条信号")
        assertEquals(0, storage.getLogCount())
    }

    /**
     * 无订阅者时写日志不挂起、不丢日志。
     *
     * 为什么必须锁定：`StorageBackedLogger` 在每条日志上调用 append，而绝大多数时间没人在看日志查看器。
     * 若信号发射会因缓冲满而挂起，整个应用的日志写入都会被拖住。
     */
    @Test
    fun appendNeverBlocksWithoutSubscribers() = runTest {
        val storage = InMemoryLogStorage(maxCapacity = 100)

        repeat(50) { index ->
            storage.append(entry("entry-$index"))
        }

        assertEquals(50, storage.getLogCount())
    }

    /**
     * 密集写入期间信号被合并而非无限堆积（查看器每次刷新都是「重读全量 + 重建整棵树」，逐条重建纯属浪费），
     * 但**一条日志都不能丢**——合并掉的只是重复的刷新提示。
     *
     * 断言收到的信号数**严格少于**写入条数：这既证明合并生效，也保证计数不是被 replay 那条糊过去的。
     */
    @Test
    fun burstAppendsKeepAllEntriesWhileSignalsCoalesce() = runTest {
        val storage = InMemoryLogStorage(maxCapacity = 500)
        var signals = 0
        val collector = launch {
            // 慢消费者：每条信号处理后让出，模拟查看器的合并窗口，使密集写入期间的信号被折叠。
            storage.changes.collect {
                signals += 1
                delay(1)
            }
        }
        yield()

        repeat(200) { index ->
            storage.append(entry("burst-$index"))
        }
        advanceUntilIdle()
        collector.cancel()

        assertEquals(200, storage.getLogCount(), "日志条目一条都不能丢")
        assertTrue(signals > 0, "订阅者应至少收到一次刷新信号，实际 $signals")
        assertTrue(signals < 200, "密集写入的信号应被合并，实际收到 $signals 条（未合并）")
    }
}
