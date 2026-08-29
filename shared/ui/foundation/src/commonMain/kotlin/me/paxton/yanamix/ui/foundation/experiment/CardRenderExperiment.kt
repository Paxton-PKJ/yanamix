package me.paxton.yanamix.ui.foundation.experiment

import androidx.compose.ui.graphics.FilterQuality

/**
 * # 临时性能实验开关（缺陷 C2 归因），**用完必须删除**
 *
 * 目标：把「目标页首次绘制」那 78ms 拆开。已知（台账 §一之三）：
 * 进入分区浏览时动画第 1 帧 ≈ 86ms，其中目标页自身贡献约 78ms；换成等尺寸纯色后只剩 7.8ms。
 * 但「纯色」同时抹掉了卡片、离屏层和图片像素三样东西，无法分辨是哪一样。
 *
 * 本文件曾提供三个互相独立的变量。变量 A 已**结论成立并转正**（ADR-0030 v1.13/v1.14：卡片级离屏
 * 合成改为仅缩放态），其开关已从产品代码摘除——否则将来删本装置时还要再动那 9 个调用点。
 * 现存两个：
 *
 * | 变量 | 属性 | 改什么 | 保留什么 |
 * |---|---|---|---|
 * | ~~A~~ | ~~`posterOffscreen=0`~~ | **已转正，开关已移除**（实测常态离屏开销约 28ms） | — |
 * | B | `noImages=<路由名>` | 该路由内所有图片像素 | 布局、卡片、离屏层 |
 * | C | `imageFilter=low\|medium\|high\|none` | `AsyncMediaImage` 的采样质量 | 解码、缓存键、内存占用 |
 *
 * 已得结论（详见台账 §一之四 / §一之五）：
 * - A：常态每卡一个离屏缓冲约 **28ms** ⇒ 已转正，C2 86.1 → 53.3ms。
 * - B（`noImages`）：约 **38ms**，但**不全是像素**——该实现在 `AsyncMediaImage` 顶部早返回，
 *   一并抹掉了每张图的 Compose / painter 开销。像素本身经档位对照测得只约 9–16ms。
 * - C（`low`）：mipmap 生成只占约 **8ms**，且有反向代价（其后每帧双线性采样全分辨率纹理，
 *   稳态 p50 从贴地板变成多段超预算）⇒ **不建议单独采用**。
 * - ⇒ C2 已无大杠杆，剩余各项均在 8–10ms 量级。用户 2026-08-24 决定收在此处。
 *
 * 变量 A 当初为什么用 `CompositingStrategy.Auto` 而不是删掉整个 `graphicsLayer`：`Auto` 下仅
 * alpha<1 / RenderEffect / colorFilter 才走离屏（台账 §三 7），纯 clip **不**离屏。
 * 于是图层、缩放、圆角裁剪全部保留，只有离屏缓冲那一项被去掉——这才是单变量。
 * 该实验档会连缩放态也丢圆角抗锯齿，故不能原样当产品改法；转正时改成了**按 `imageScale` 门控**，
 * 只在静止态用 `Auto`，缩放态仍走 `Offscreen`。
 *
 * 全部缺省时行为与本文件不存在时完全一致。
 *
 * **PowerShell 必须给 `-P` 参数加引号**，否则会被在第一个 `.` 处拆成两个参数。
 */
object CardRenderExperiment {

    private const val NoImagesProperty = "yanamix.experiment.noImages"
    private const val ImageFilterProperty = "yanamix.experiment.imageFilter"

    private fun property(name: String): String? = runCatching {
        System.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** 需要停掉图片像素的路由名集合（`AppRoute` 子类 `simpleName`，与 `LocalImagePageScope` 同源）。 */
    private val noImageRoutes: Set<String> =
        property(NoImagesProperty)
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()

    /** 任一变量开启。探针据此决定要不要采样，注记据此决定要不要记录。 */
    val enabled: Boolean
        get() = noImageRoutes.isNotEmpty() || imageFilterOverride != null

    // ── 变量 C：图片采样质量 ──

    /**
     * 覆盖 `AsyncMediaImage` 的 [FilterQuality]。`null` = 用生产值（`Medium`）。
     *
     * 为什么值得单独测：按 Compose → Skia 的映射，`Low` = linear 无 mipmap、`Medium` = linear + **mipmap**。
     * 即每张图**首次绘制时要建一条 mipmap 链**。整窗网格约 24 张、每张纹理约为显示框的 2×
     * （ADR-0030 v1.10 的服务端缩略图口径），这笔一次性成本的特征与 C2 完全吻合；且按台账 §三 3
     * pop 会销毁目标页组合，故每次进入都要重建 painter、重新生成 mipmap——正好解释了
     * 「反复进入每次都照付、无下降趋势」。
     *
     * 若该假设成立，修法代价将远低于「改按显示尺寸解码」：不动解码、不动缓存键、不动内存占用，
     * 只影响缩小时的采样质量。
     */
    val imageFilterOverride: FilterQuality? = when (property(ImageFilterProperty)?.lowercase()) {
        "none" -> FilterQuality.None
        "low" -> FilterQuality.Low
        "medium" -> FilterQuality.Medium
        "high" -> FilterQuality.High
        else -> null
    }

    /** 生产取值经本函数后再用；无覆盖时原样返回。 */
    fun filterQuality(production: FilterQuality): FilterQuality = imageFilterOverride ?: production

    /**
     * [pageScope] 对应路由是否停图。取 `LocalImagePageScope.current`——它由路由条目就地注入，
     * 随组合树位置固定、不随导航变化（见 `LocalImagePageScope` 的说明与其两次历史坑）。
     * 该 local 可为 null（不在任何路由条目内的调用点，如设置页预览），此时只有 `all` 生效。
     */
    fun imagesDisabled(pageScope: String?): Boolean =
        noImageRoutes.contains("all") || (pageScope != null && noImageRoutes.contains(pageScope))

    /** 打进实验日志的配置摘要，使每条样本自带单变量标注。 */
    fun describe(): String = buildString {
        append("停图路由=").append(if (noImageRoutes.isEmpty()) "无" else noImageRoutes.joinToString(","))
        append(" 采样=").append(imageFilterOverride?.toString() ?: "生产值")
    }
}
