package me.paxton.yanamix.ui.foundation.experiment

/**
 * # 临时性能实验开关（缺陷 ④ 第 3 步），**用完必须删除**
 *
 * 只有在 blur 档位 C（0dp）实测仍卡时才需要它：把页面内容换成**等尺寸纯色**，
 * 保持 Scene、transition、alpha、clip 与布局尺寸完全一致，只把「页面自身的 raster 成本」清零。
 *
 * 于是两种成因可以被分开：
 * - 换纯色后流畅 ⇒ 成本在**页面 raster**（图片解码后的纹理采样、文本、卡片离屏层等）。
 * - 换纯色后仍卡 ⇒ 成本在**整页 layer / compositor 本身**（大尺寸离屏缓冲的分配与合成、
 *   两棵整页 layer 同时参与合成），与页面画什么无关。
 *
 * ## 用法
 *
 * ```
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.solidContent=true"
 * ```
 *
 * 可与 [BlurExperiment] 叠加使用（例如 `"-Pyanamix.experiment.blurDp=0"
 * "-Pyanamix.experiment.solidContent=true"`）。缺省关闭，行为与本文件不存在时完全一致。
 */
object ContentExperiment {

    private const val PropertyName = "yanamix.experiment.solidContent"

    /** 是否用等尺寸纯色替换页面内容。只读一次，实验期间不需要热切换。 */
    val solidContent: Boolean = runCatching {
        System.getProperty(PropertyName)?.trim()?.equals("true", ignoreCase = true) == true
    }.getOrDefault(false)
}
