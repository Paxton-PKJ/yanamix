package me.paxton.yanamix.ui.foundation.experiment

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * # 临时性能实验开关（缺陷 ④ 单变量实验专用），**用完必须删除**
 *
 * 存在理由：真机实测显示「大窗口进出详情页明显掉帧、小窗口流畅」，成本随像素面积增长，
 * 指向填充率 / 离屏缓冲而非组合（组合期计数已实测为 0，见
 * `docs/fix-reports/stage-8-transition-frame-work.md`）。
 *
 * 首轮 A/B/C（48 / 24 / 0dp 全局）已得出结论：**成本不在卷积半径，而在「整窗离屏 + RenderEffect pass」
 * 本身的存在**——48→24 全在噪声里，0 才塌下来（见
 * `docs/fix-reports/stage-8-transition-fillrate-investigation.md` §六）。
 * 于是需要**按站点**继续定位：成本落在整窗那层，还是内容面板那层。
 *
 * 为什么不能用外观设置里的既有滑杆：其取值范围是 `8f..96f`，**取不到 0**；而 0 是本实验的关键档位。
 * 且本项目有三处独立 blur 半径（见 [BlurSite]），只调其中一处不构成单变量。
 *
 * 为什么用系统属性而不是新增设置项：本开关不是产品功能，不应进设置界面、不应持久化、不应有 UI。
 * 全部缺省时**生产取值与视觉一字不改**。
 *
 * ## 用法
 *
 * ```
 * # 全局（首轮 A/B/C 用过）
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=0"
 *
 * # 按站点：只关整窗那层，面板那层保持生产值
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp.shell=0"
 *
 * # 只关面板那层，整窗那层保持生产值
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp.libraryHero=0"
 * ```
 *
 * Gradle 属性经 `app/desktop/build.gradle.kts` 的 `jvmArgumentProviders` 转成同名系统属性
 * （与既有 `yanamix.player.backend` 同一写法）。
 *
 * **PowerShell 必须给 `-P` 参数加引号**，否则会被在第一个 `.` 处拆成两个参数。
 *
 * 优先级：按站点覆盖 > 全局覆盖 > 生产取值。
 */
object BlurExperiment {

    /**
     * 三处独立的 blur 站点。[propertySuffix] 拼在 `yanamix.experiment.blurDp.` 之后。
     *
     * @property label 打进实验日志的可读名。
     */
    enum class BlurSite(val propertySuffix: String, val label: String) {
        /** 导航壳整窗毛玻璃背景。半径来自用户设置 `frostedBackdropBlurDp`（8–96，默认 48）。 */
        Shell("shell", "整窗"),

        /** 媒体库推荐 hero 背景。半径原为调用点内联 32dp。 */
        LibraryHero("libraryHero", "媒体库面板"),

        /** 人物页头区背景。半径原为调用点内联 48dp。不在 Library↔Details 路径上，仅为保持三处统一可控。 */
        PersonPhoto("personPhoto", "人物页"),
    }

    /** 系统属性名前缀。桌面端可用；Android 端 `System.getProperty` 返回 null，即自动退化为「不覆盖」。 */
    private const val GlobalProperty = "yanamix.experiment.blurDp"

    private fun readFloat(name: String): Float? = runCatching {
        System.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }?.toFloat()
    }.getOrNull()

    /**
     * 全局覆盖半径（dp）。`null` = 不覆盖。只读一次：实验期间不需要热切换，且逐帧读系统属性本身就是噪声。
     */
    val overrideDp: Float? = readFloat(GlobalProperty)

    private val siteOverrides: Map<BlurSite, Float> = BlurSite.entries.mapNotNull { site ->
        readFloat("$GlobalProperty.${site.propertySuffix}")?.let { site to it }
    }.toMap()

    /** 任一覆盖生效即为真。用于让探针只在实验期工作，并在日志里标注本次运行的配置。 */
    val active: Boolean get() = overrideDp != null || siteOverrides.isNotEmpty()

    /**
     * **任一**实验开启即记录注记与 layer 尺寸，而不是只看 [active]。
     *
     * 为什么：注记（开关状态、数据分支）对每一档实验都必需，但它此前只挂在 blur 的 [active] 上。
     * 于是只传 `-Pyanamix.experiment.solidContent=...` 那一档虽然探针会启动，注记与 layer 尺寸却
     * 全部为空——2026-08-24 那轮只好额外传一个「等于生产值」的假 blur 覆盖来把注记打开。
     * 改为看全部实验开关后不再需要这种绕法。
     */
    private val recordingActive: Boolean
        get() = active || ContentExperiment.enabled || CardRenderExperiment.enabled

    /** 本次运行的 blur 配置摘要，打进实验日志使每条样本自带单变量标注。 */
    fun describe(): String = BlurSite.entries.joinToString(" ") { site ->
        val value = siteOverrides[site]?.let { "${it}dp" }
            ?: overrideDp?.let { "${it}dp(全局)" }
            ?: "生产值"
        "${site.label}=$value"
    }

    /** 生产取值经本函数后再用；无覆盖时原样返回。 */
    fun resolve(site: BlurSite, productionDp: Float): Float =
        siteOverrides[site] ?: overrideDp ?: productionDp

    /**
     * 施加 blur 的统一入口。
     *
     * **半径为 0 时直接不挂 `Modifier.blur`**，而不是 `blur(0.dp)`：后者仍会建立一个带 clip 的
     * `graphicsLayer`，而本实验的目的正是把那层离屏缓冲彻底拿掉，留着它就测不出想测的东西。
     */
    fun Modifier.experimentalBlur(site: BlurSite, productionDp: Float): Modifier {
        val dp = resolve(site, productionDp)
        return if (dp > 0f) this.blur(dp.dp) else this
    }

    // ── 离屏 layer 像素尺寸登记（只在实验开启时工作）──

    private val layerSizes = LinkedHashMap<String, IntSize>()

    /**
     * 登记一个「过渡期会产生离屏缓冲的整页级 layer」的实测像素尺寸，供过渡结束时统一打印。
     *
     * 只在 [active] 时收集；关闭时 [Modifier.reportLayerSize] 不挂 `onSizeChanged`，零成本。
     */
    fun reportLayer(name: String, size: IntSize) {
        if (!recordingActive) return
        layerSizes[name] = size
    }

    /** 已登记的尺寸快照，形如 `shell-backdrop-blur=2560x1392`。 */
    fun layerSizeSummary(): String =
        if (layerSizes.isEmpty()) "（未登记）" else layerSizes.entries.joinToString(" ") {
            "${it.key}=${it.value.width}x${it.value.height}"
        }

    // ── 通用状态注记（只在实验开启时工作）──

    private val notes = LinkedHashMap<String, String>()

    /**
     * 登记一条「当时走的是哪条分支」的事实，供过渡结束时一并打印。
     *
     * 为何必需：有些优化只在特定数据形态下才生效（如海报兜底分支只在条目缺
     * Backdrop 且缺 Thumbnail 时出现）。若不把分支事实记进样本，就无法判断一轮真机数据
     * 到底是「优化无效」还是「优化根本没被触发」——本轮 P1 验证就卡在这里。
     */
    fun reportNote(key: String, value: String) {
        if (!recordingActive) return
        notes[key] = value
    }

    /** 已登记注记的快照。 */
    fun noteSummary(): String =
        if (notes.isEmpty()) "（无）" else notes.entries.joinToString(" ") { "${it.key}=${it.value}" }

    /** 给被登记的 layer 挂尺寸上报；实验关闭时返回原 [Modifier]，不引入任何节点。 */
    fun Modifier.reportLayerSize(name: String): Modifier =
        if (recordingActive) this.onSizeChanged { reportLayer(name, it) } else this
}
