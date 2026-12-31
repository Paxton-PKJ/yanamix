package me.paxton.yanamix.feature.logviewer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.ui.foundation.image.resolveLogPageLabel

/**
 * 保留取值的「常量 ↔ 文案」跨模块契约护栏。
 *
 * 保留取值的字符串在两处各写一份：常量定义在 platform/api 的 [LogEntry] 伴生对象，文案映射在
 * ui/foundation 的 `logPageLabel` 里写字面量（ui/foundation 不依赖 platform/api，引用不到常量）。
 * log-viewer 模块同时 implementation 了这两边，是全仓唯一能把它们钉在一起的地方。
 *
 * 因此本测试守的是：**改任一边必须同步改另一边**——常量改了而映射没改，会让日志里直接漏出内部
 * key（`Sync` / `SessionRestore`）给用户看；映射改了而常量没改，则是两边语义静默分叉。
 */
class LogPageLabelContractTest {

    @Test
    fun reservedOriginsMapToTheirDeclaredLabels() = runTest {
        assertEquals(
            "同步",
            resolveLogPageLabel(LogEntry.PAGE_SCOPE_SYNC),
            "常量与文案映射分居两个模块，改一边必须同步另一边",
        )
        assertEquals(
            "会话恢复",
            resolveLogPageLabel(LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            "常量与文案映射分居两个模块，改一边必须同步另一边",
        )
    }
}
