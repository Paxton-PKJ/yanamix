package me.paxton.yanamix.feature.details

import me.paxton.yanamix.videoplayer.api.MediaSourceInfo

/**
 * 详情页「页面已完全进入」判定：切页动画结束后才加载媒体信息栏。
 *
 * 与 [me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry] 同口径：
 * 登记经 DisposableEffect 晚一帧生效，路由刚变时 `running == false` 只表示「还不知道」，
 * 不能当成 idle。必须先观察到 [registrationEpoch] 相对本条目首次读取发生过变化，
 * 再看 `running == false`。不用 delay / 超时 / 轮询。
 */
internal class PageContentSettleGate {
    private var epochAtFirstRead: Int? = null
    private var registerObserved: Boolean = false

    fun isSettled(registrationEpoch: Int, running: Boolean): Boolean {
        val first = epochAtFirstRead
        if (first == null) {
            epochAtFirstRead = registrationEpoch
        } else if (!registerObserved && registrationEpoch != first) {
            registerObserved = true
        }
        return registerObserved && !running
    }
}

/**
 * 媒体信息栏的版本顺序：当前选中源置顶，其余保持 [sources] 原有相对顺序。
 * 选中 id 对不上时不重排，避免把未知选择伪装成「第一个就是当前」。
 */
internal fun orderedMediaInfoSources(
    sources: List<MediaSourceInfo>,
    selectedSourceId: String?,
): List<MediaSourceInfo> {
    if (sources.isEmpty()) return emptyList()
    val selected = selectedSourceId?.let { id -> sources.firstOrNull { it.id == id } }
        ?: return sources
    if (sources.first().id == selected.id) return sources
    return buildList(sources.size) {
        add(selected)
        sources.forEach { source ->
            if (source.id != selected.id) add(source)
        }
    }
}

/** 卡片内字段名列宽：取本卡最长标签，且不超过卡片可用宽度。 */
internal fun trackFieldLabelColumnWidth(labelIntrinsicWidths: List<Int>, maxWidth: Int): Int {
    if (maxWidth <= 0) return 0
    return (labelIntrinsicWidths.maxOrNull() ?: 0).coerceIn(0, maxWidth)
}

/** 内容列起点：字段名列宽 + 列间距，同一张卡的每一行共用这个 x。 */
internal fun trackFieldValueColumnX(labelColumnWidth: Int, spacingPx: Int): Int =
    (labelColumnWidth + spacingPx).coerceAtLeast(0)

/**
 * 版本副行：容器格式、文件大小、添加时间。只拼接有值的项，缺失不占位。
 */
internal fun mediaInfoMetaLine(
    container: String?,
    formattedSize: String?,
    formattedDateAdded: String?,
): String? {
    val parts = buildList {
        container?.takeIf { it.isNotBlank() }?.let(::add)
        formattedSize?.takeIf { it.isNotBlank() }?.let(::add)
        formattedDateAdded?.takeIf { it.isNotBlank() }?.let(::add)
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
