package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyFrostedBackdropBlurDp
import me.paxton.yanamix.feature.settings.appearance.AppearanceRoute
import me.paxton.yanamix.feature.settings.appearance.AppearanceStateHolder
import me.paxton.yanamix.platform.api.storage.SettingsStore
import org.junit.Rule
import org.junit.Test

/**
 * 毛玻璃滑块拖动中只预览、松手写一次（YanamixSliderRow KDoc：onValueChangeFinished 时持久化）。
 *
 * 修复前三个滑块在 onValueChange 里直接调 repository setter，桌面端每次都整文件重写
 * settings.properties；`halvePropagationRate` 只减半，一次拖动仍写几十次。本用例拖动模糊度滑块，
 * 修复前写入次数等于传播次数（远大于 1）。
 */
class FrostedSliderPersistenceDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class CountingSettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        val stringWrites: MutableList<Pair<String, String?>> = Collections.synchronizedList(mutableListOf())

        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            stringWrites += key to value
            if (value == null) strings.remove(key) else strings[key] = value
        }

        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }

    @Test
    fun draggingTheBlurSliderPersistsOnceOnRelease() {
        val store = CountingSettingsStore()
        lateinit var repository: SettingsRepository
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            repository = remember { SettingsRepository(store, scope) }
            val holder = remember { AppearanceStateHolder(repository, scope) }
            MaterialTheme {
                // 铺满测试窗口，由页面自身的 verticalScroll 把滑块滚进可见区（触摸注入只作用于可见部分）。
                Box(Modifier.fillMaxSize()) {
                    AppearanceRoute(holder = holder, systemAccentAvailable = false)
                }
            }
        }
        composeRule.waitForIdle()

        // 三个毛玻璃滑块按页面顺序排列，模糊度在最前；跳过零宽的进度语义节点（只取真正铺开的滑块）。
        val sliders = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        val blur = sliders[0]
        blur.performScrollTo()
        composeRule.waitForIdle()
        val bounds = blur.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.width > 100f, "模糊度滑块应已滚入可见区：$bounds")
        // 鼠标拖动：桌面 Slider 只响应鼠标指针，触摸注入的 swipe 不会改变取值（实测零次 onValueChange）。
        blur.performMouseInput {
            moveTo(Offset(width * 0.5f, centerY))
            press()
            repeat(20) { moveBy(Offset(width * 0.02f, 0f)) }
            release()
        }
        composeRule.waitForIdle()

        val blurWrites = store.stringWrites.filter { it.first == KeyFrostedBackdropBlurDp }
        assertEquals(
            1,
            blurWrites.size,
            "一次拖动只应在松手时写一次：$blurWrites（全部写入=${store.stringWrites}）",
        )
        val persisted = blurWrites.single().second?.toFloat()
        assertTrue(persisted != null && persisted > SettingsRepository.DefaultFrostedBackdropBlurDp, "写入的应是拖动后的值：$persisted")
        assertEquals(persisted, repository.frostedBackdropBlurDp.value, "预览值与持久化值应一致")
    }
}
