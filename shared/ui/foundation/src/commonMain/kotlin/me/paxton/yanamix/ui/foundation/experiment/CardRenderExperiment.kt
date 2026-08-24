package me.paxton.yanamix.ui.foundation.experiment

import androidx.compose.ui.graphics.FilterQuality

/**
 * # 临时性能实验开关（缺陷 C2 归因），**用完必须删除**
 *
 * 目标：把「目标页首次绘制」那 78ms 拆开。已知（台账 §一之三）：
 * 进入分区浏览时动画第 1 帧 ≈ 86ms，其中目标页自身贡献约 78ms；换成等尺寸纯色后只剩 7.8ms。
 * 但「纯色」同时抹掉了卡片、离屏层和图片像素三样东西，无法分辨是哪一样。
 *
 * 本文件提供三个互相独立的变量，各自只改一样：
 *
 * | 变量 | 属性 | 改什么 | 保留什么 |
 * |---|---|---|---|
 * | A | `posterOffscreen=0` | 卡片级 `CompositingStrategy.Offscreen`（改为纯 clip） | 布局、图片像素 |
 * | B | `noImages=<路由名>` | 该路由内所有图片像素 | 布局、卡片、离屏层 |
 * | C | `imageFilter=low\|medium\|high\|none` | `AsyncMediaImage` 的采样质量 | 解码、缓存键、内存占用 |
 *
 * 判定：
 * - A 让 C2 塌 ⇒ 成本在**每卡一个离屏缓冲**的分配与合成（数量随同屏卡片数、窗口面积增长，
 *   与「小窗口流畅」吻合）。**已证成立并已转正**（ADR-0030 v1.13/v1.14）。
 * - B 让 C2 塌 ⇒ 成本在**纹理上传/采样**。已证部分成立（约 38ms）。
 * - C（`low`）让 C2 塌 ⇒ B 的那部分成本主要是 **mipmap 生成**而非纹理上传本身，
 *   修法可只改采样质量，无需偏离 `Size.ORIGINAL` 解码决策。
 * - 都不塌 ⇒ 成本在别处，需回到台账 §三 重新看机制。
 *
 * 为什么 A 用 `CompositingStrategy.Auto` 而不是删掉整个 `graphicsLayer`：`Auto` 下仅
 * alpha<1 / RenderEffect / colorFilter 才走离屏（台账 §三 7），纯 clip **不**离屏。
 * 于是图层、缩放、圆角裁剪全部保留，只有离屏缓冲那一项被去掉——这才是单变量。
 * 代价是缩放态圆角边缘会丢抗锯齿（正是当初引入 `Offscreen` 要解决的问题），故仅供实验，
 * 不可当作产品改法直接采用。
 *
 * 全部缺省时行为与本文件不存在时完全一致。
 *
 * **PowerShell 必须给 `-P` 参数加引号**，否则会被在第一个 `.` 处拆成两个参数。
 */
object CardRenderExperiment {

    private const val OffscreenProperty = "yanamix.experiment.posterOffscreen"
    private const val NoImagesProperty = "yanamix.experiment.noImages"
    private const val ImageFilterProperty = "yanamix.experiment.imageFilter"

    private fun property(name: String): String? = runCatching {
        System.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /**
     * 卡片级离屏合成是否保留。仅当显式传 `0` 时关闭。
     *
     * 只读一次：实验期不需要热切换，且逐帧读系统属性本身就是噪声。
     */
    val posterOffscreen: Boolean = property(OffscreenProperty) != "0"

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
        get() = !posterOffscreen || noImageRoutes.isNotEmpty() || imageFilterOverride != null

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
        append("卡片离屏=").append(if (posterOffscreen) "生产值" else "关")
        append(" 停图路由=").append(if (noImageRoutes.isEmpty()) "无" else noImageRoutes.joinToString(","))
        append(" 采样=").append(imageFilterOverride?.toString() ?: "生产值")
    }
}
