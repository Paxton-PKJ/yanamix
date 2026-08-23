package me.paxton.yanamix.ui.foundation.experiment

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * # 临时性能实验开关（缺陷 ④ 单变量 A/B/C 专用），**用完必须删除**
 *
 * 存在理由：真机实测显示「大窗口进出详情页明显掉帧、小窗口流畅」，成本随像素面积增长，
 * 指向填充率 / 离屏缓冲而非组合（组合期计数已实测为 0，见
 * `docs/fix-reports/stage-8-transition-frame-work.md`）。要判定 blur 是否为主因，必须做
 * **保持 Scene / transition / alpha / clip / 页面内容完全一致、只动 blur 半径**的 A/B/C。
 *
 * 为什么不能用外观设置里的既有滑杆：其取值范围是 `8f..96f`，**取不到 0**；而 0 是本实验的关键档位。
 * 且本项目有**三处**独立 blur 半径（见 [resolve] 调用点），只调其中一处就不是单变量。
 *
 * 为什么用系统属性而不是新增设置项：本开关不是产品功能，不应进设置界面、不应持久化、不应有 UI。
 * 缺省 `null` 表示完全不覆盖，**生产取值与视觉一字不改**。
 *
 * ## 用法
 *
 * ```
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=0"
 * ```
 *
 * Gradle 属性经 `app/desktop/build.gradle.kts` 的 `jvmArgumentProviders` 转成同名系统属性
 * （与既有 `yanamix.player.backend` 同一写法）；打包后也可直接在启动参数里加 `-Dyanamix.experiment.blurDp=24`。
 * 未设置该属性时，行为与本文件不存在时完全一致。
 *
 * 档位约定：`48`=A（生产默认量级）、`24`=B、`0`=C（完全去掉离屏 blur 层）。
 */
object BlurExperiment {

    /** 系统属性名。桌面端可用；Android 端 `System.getProperty` 返回 null，即自动退化为「不覆盖」。 */
    private const val PropertyName = "yanamix.experiment.blurDp"

    /**
     * 覆盖半径（dp）。`null` = 不覆盖。只读一次：实验期间不需要热切换，且逐帧读系统属性本身就是噪声。
     */
    val overrideDp: Float? = runCatching {
        System.getProperty(PropertyName)?.trim()?.takeIf { it.isNotEmpty() }?.toFloat()
    }.getOrNull()

    /** 实验是否生效。用于日志里标注本次运行属于哪个档位。 */
    val active: Boolean get() = overrideDp != null

    /** 生产取值经本函数后再用；未设覆盖时原样返回。 */
    fun resolve(productionDp: Float): Float = overrideDp ?: productionDp

    /**
     * 施加 blur 的统一入口。
     *
     * **半径为 0 时直接不挂 `Modifier.blur`**，而不是 `blur(0.dp)`：后者仍会建立一个带 clip 的
     * `graphicsLayer`，档位 C 的目的正是把这层离屏缓冲彻底拿掉，留着它就测不出想测的东西。
     */
    fun Modifier.experimentalBlur(productionDp: Float): Modifier {
        val dp = resolve(productionDp)
        return if (dp > 0f) this.blur(dp.dp) else this
    }

    // ── 离屏 layer 像素尺寸登记（只在实验开启时工作）──

    private val layerSizes = LinkedHashMap<String, IntSize>()

    /**
     * 登记一个「过渡期会产生离屏缓冲的整页级 layer」的实测像素尺寸，供过渡结束时统一打印。
     *
     * 只在 [active] 时收集：关闭时 [Modifier.reportLayerSize] 不挂 `onSizeChanged`，零成本。
     */
    fun reportLayer(name: String, size: IntSize) {
        if (!active) return
        layerSizes[name] = size
    }

    /** 已登记的尺寸快照，形如 `frosted-backdrop-blur=2560x1440`。 */
    fun layerSizeSummary(): String =
        if (layerSizes.isEmpty()) "（未登记）" else layerSizes.entries.joinToString(" ") {
            "${it.key}=${it.value.width}x${it.value.height}"
        }

    /** 给被登记的 layer 挂尺寸上报；实验关闭时返回原 [Modifier]，不引入任何节点。 */
    fun Modifier.reportLayerSize(name: String): Modifier =
        if (active) this.onSizeChanged { reportLayer(name, it) } else this
}
