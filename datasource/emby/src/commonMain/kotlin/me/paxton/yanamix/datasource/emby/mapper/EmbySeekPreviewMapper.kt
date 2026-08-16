package me.paxton.yanamix.datasource.emby.mapper

import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.api.SeekPreviewFrame
import me.paxton.yanamix.datasource.emby.dto.EmbyThumbnailSetDto
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.get

/**
 * ThumbnailSet 响应 → 中立预览索引。
 *
 * 帧序号取**数组下标**：官方 `ThumbnailInfo` 只有 `PositionTicks` 与 `ImageTag`，不含序号
 * （对比 `ChapterInfo` 明确带 `ChapterIndex`），而取图端点 `/Images/Thumbnail/{index}` 需要序号——
 * 因此下标是唯一可用的寻址来源。为此**必须在丢弃非法项之前取下标**，否则会整体错位。
 *
 * `PositionTicks` 缺失的项直接丢弃：没有位置就无法参与「就近取帧」，保留只会映射到错误画面。
 * 输出按位置升序，供 [DatasourceSeekPreviewIndex.frameAt] 线性就近查找。
 */
internal fun EmbyThumbnailSetDto.toDatasourceSeekPreviewIndex(): DatasourceSeekPreviewIndex =
    DatasourceSeekPreviewIndex(
        frames = thumbnails
            .mapIndexedNotNull { index, thumbnail ->
                val position = thumbnail.positionTicks.toDuration() ?: return@mapIndexedNotNull null
                SeekPreviewFrame(
                    index = index,
                    position = position,
                    cacheTag = thumbnail.imageTag?.takeIf { it.isNotBlank() },
                )
            }
            .sortedBy { it.position },
        // 非正数宽高比无法用于布局（会算出 0 或负的高度），按「服务端没给」处理。
        aspectRatio = aspectRatio?.takeIf { it > 0.0 },
    )

/**
 * 单帧取图 URL：`GET /Items/{Id}/Images/Thumbnail/{index}?MaxWidth=...&Tag=...`
 *
 * `Tag` 只是强缓存标识、不是选择器（官方 Images 文档），缺失时省略即可正常取图。
 * 与既有 [imageUrl] / [chapterImageUrl] 同一口径：只拼 URL、不带 token——token 由图片加载层
 * 以 header 注入，避免进入 Coil 缓存 key（ADR-0030）。
 */
internal fun EmbyHttpClient.seekPreviewImageUrl(
    itemId: String,
    request: DatasourceSeekPreviewImageRequest,
): String = buildUrl(
    EmbyRequest.get(
        endpoint = EmbyEndpoint.itemThumbnailImage(itemId, request.frame.index),
        queryParameters = listOfNotNull(
            EmbyQueryParameter("MaxWidth", request.maxWidth.toString()),
            request.frame.cacheTag?.let { EmbyQueryParameter("Tag", it) },
        ),
    ),
).toString()
