package me.paxton.yanamix.data.playback

import kotlin.time.Duration
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * 进度条悬停预览缩略图的取图入口。
 *
 * 职责边界：把「位置 → 该位置对应的预览图 URL」这件事收敛到一处，UI 层不接触 ThumbnailSet /
 * ImageTag / MediaSourceId 等协议细节，也不需要知道帧是等距采样的。
 *
 * 返回 null 的三种情形对 UI 是同一种表现（只显示时间、不显示图），但内部语义不同：
 * 数据源不支持该能力、该媒体没有生成帧、当前无有效会话。三者都**不**抛错、不弹提示、不影响播放。
 */
interface SeekPreviewProvider {
    /**
     * 取 [position] 处应显示的预览图 URL；不可用时返回 null。
     *
     * 同一采样帧重复调用只会命中内存缓存，不会重复请求索引——索引每条媒体只拉一次。
     */
    suspend fun previewImageUrl(ref: MediaRef, position: Duration): String?

    /**
     * 释放某条媒体的预览状态（换集 / 退出播放器时调用），避免上一条媒体的帧索引泄漏到下一条。
     * 传 null 清空全部。
     */
    fun forget(ref: MediaRef? = null)
}

/**
 * 默认实现：按 [MediaRef] 缓存帧索引，并对「已确认不可用」的媒体加闩，避免鼠标移动时反复请求。
 *
 * 为什么缓存键是 [MediaRef] 而不是原始毫秒：Emby 的预览帧是离散采样点（按库设置的固定间隔离线
 * 生成），一条媒体只需要**一次**索引查询，之后所有位置都在本地就近取帧、只有图片 URL 不同。
 * 以毫秒为键会让缓存无界增长且完全不命中。
 *
 * 并发：`indexMutex` 保证同一媒体的索引只拉一次——鼠标快速移动会在极短时间内并发触发多次，
 * 若不加锁会打出多个相同的索引请求。取图本身不需要串行（只是拼 URL）。
 */
class RealSeekPreviewProvider(
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
    private val imageMaxWidth: Int = defaultImageMaxWidth,
) : SeekPreviewProvider {
    private val indexMutex = Mutex()
    private val indexes = mutableMapOf<MediaRef, DatasourceSeekPreviewIndex>()

    // 「这条媒体确认没有可用预览」的闩。命中后直接返回 null，不再发任何请求——
    // 这是本类唯一的「不再重试」规则，依据是服务端预览帧在扫描期离线生成，一次播放会话内不会
    // 凭空出现；否则鼠标每移动一次都会重新请求一个已知不存在的索引（用户明确要求避免请求风暴）。
    // 作用域仅本对象生命周期（播放会话级），不做持久化，重进播放页即重新探测。
    private val unavailable = mutableSetOf<MediaRef>()

    override suspend fun previewImageUrl(ref: MediaRef, position: Duration): String? {
        val session = readStoredSession(ref.serverId, settingsStore, tokenStore) ?: return null
        val index = indexMutex.withLock { loadIndexLocked(session, ref) } ?: return null
        val frame = index.frameAt(position) ?: return null
        return datasource.seekPreviewImageUrl(
            session = session,
            ref = ref,
            request = DatasourceSeekPreviewImageRequest(frame = frame, maxWidth = imageMaxWidth),
        )
    }

    /** 调用方必须持有 [indexMutex]。返回 null 表示该媒体无可用预览（已加闩，不会再请求）。 */
    private suspend fun loadIndexLocked(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceSeekPreviewIndex? {
        if (ref in unavailable) return null
        indexes[ref]?.let { return it }
        return when (val result = datasource.seekPreviewIndex(session, ref)) {
            is DatasourceResult.Success -> {
                val loaded = result.value
                // 空帧集 = 该媒体没生成预览（实测 Emby 返回 200 + 空列表，不是 404）。
                // 与「数据源不支持」走同一个闩：都不该继续请求。
                if (loaded.frames.isEmpty()) {
                    unavailable += ref
                    null
                } else {
                    indexes[ref] = loaded
                    loaded
                }
            }
            is DatasourceResult.Failure -> {
                // 不支持 / 该项无缩略图 / 请求失败：都不显示图、不弹错、不影响播放。
                // 统一加闩以避免请求风暴——若失败源于临时网络问题，重进播放页会重新探测。
                unavailable += ref
                null
            }
        }
    }

    override fun forget(ref: MediaRef?) {
        if (ref == null) {
            indexes.clear()
            unavailable.clear()
        } else {
            indexes.remove(ref)
            unavailable.remove(ref)
        }
    }

    private companion object {
        // 悬停卡片的取图宽度上限。与 EmbyDatasource 的索引挑档宽度同量级：卡片实际显示宽度约
        // 160dp，取 320 覆盖高 DPI 且不拉原图。
        const val defaultImageMaxWidth = 320
    }
}

/** 无预览能力的实现：供假数据装配与不需要该能力的测试沿用。 */
object NoopSeekPreviewProvider : SeekPreviewProvider {
    override suspend fun previewImageUrl(ref: MediaRef, position: Duration): String? = null

    override fun forget(ref: MediaRef?) = Unit
}
