package me.paxton.yanamix.ui.foundation.experiment

/**
 * # 临时性能实验开关（缺陷 ④ 第 3 步），**用完必须删除**
 *
 * 把**指定路由**的页面内容换成等尺寸纯色，保持 Scene、transition、alpha、clip 与布局尺寸完全一致，
 * 只把该页「自身的绘制成本」清零。于是两种成因可以被分开：
 *
 * - 换纯色后流畅 ⇒ 成本在**该页自身的绘制**（图片纹理采样、文本、以及该页内部的离屏层）。
 * - 换纯色后仍卡 ⇒ 成本在**整页 layer / compositor 本身**（大尺寸离屏缓冲的分配与合成、
 *   两棵整页 layer 同时参与合成），与页面画什么无关。
 *
 * ## 为什么必须按路由指定，不能一把全换
 *
 * 首版把**所有**路由的内容都换成纯色，结果整个应用只剩纯色块：看不到媒体库条目，也就**点不进任何页面**，
 * 这一档根本没法操作（实测确认）。导航本身需要来源页是可交互的。
 * 故改为只换**目标页**：来源页保持真实可点，目标页为纯色。
 *
 * ## 用法
 *
 * 值为逗号分隔的路由名（`AppRoute` 子类的 `simpleName`），或 `all`（等价首版行为，通常不可操作）：
 *
 * ```
 * # 只把分区浏览换成纯色：媒体库仍可点进去，返回路径的成本即可单独归因
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.solidContent=LibraryBrowse"
 *
 * # 只把详情页换成纯色
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.solidContent=Details"
 * ```
 *
 * 可与 [BlurExperiment] 叠加。缺省关闭，行为与本文件不存在时完全一致。
 *
 * **PowerShell 必须给 `-P` 参数加引号**，否则会被在第一个 `.` 处拆成两个参数。
 */
object ContentExperiment {

    private const val PropertyName = "yanamix.experiment.solidContent"

    /** 需要换成纯色的路由名集合；含 `all` 时对所有路由生效。 */
    private val solidRoutes: Set<String> = runCatching {
        System.getProperty(PropertyName)
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
    }.getOrDefault(emptySet())

    /** 本实验是否开启。探针据此决定要不要采样。 */
    val enabled: Boolean get() = solidRoutes.isNotEmpty()

    /** 打进实验日志的配置摘要。 */
    fun describe(): String = if (enabled) solidRoutes.joinToString(",") else "关"

    /** [routeName] 取 `AppRoute` 子类的 `simpleName`（与图片日志的 pageScope 同源）。 */
    fun isSolid(routeName: String): Boolean =
        enabled && (solidRoutes.contains("all") || solidRoutes.contains(routeName))
}
