package me.paxton.yanamix.data.playback

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.cache.CachedPlaybackTracksPayload
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.currentEpochMs
import me.paxton.yanamix.data.cache.toCachedPlaybackPayload
import me.paxton.yanamix.data.cache.toCachedSources
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.PlayerMedia

/**
 * 播放信息「文件固有部分」的 SQL 缓存读写（ADR-0057）。
 *
 * 单独成类而不是塞进 [RealPlaybackUseCase]：那个类的职责是**会话编排**（协商 → resolver → session
 * manager → 进度回传），而这里只有一件事——把一次协商结果里不随会话变化的部分存下来、下次取出来。
 * 混在一起会让「哪些字段可缓存」这个本轮最关键的判断散落在编排逻辑中间。
 *
 * 三种「本地没有可信内容」一律返回空列表（调用方据此当作未命中）：行不存在、payload 版本不认、解不出来。
 */
class PlaybackTracksCacheStore(
    private val cache: YanamixCache,
    private val clock: () -> Long = { currentEpochMs() },
    private val logger: AppLogger? = null,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false },
) {
    /**
     * 读回文件固有部分。返回 null 表示未命中（含版本不认 / 解码失败），**不抛**——
     * 调用方是详情页首屏，缓存读不出来只该退回「照旧等真协商」，不该变成一个错误弹给用户。
     */
    fun read(ref: MediaRef, userId: UserId): List<CachedPlaybackSource>? {
        val row = cache.cachedPlaybackTracksQueries
            .selectById(ref.serverId.value, userId.value, ref.mediaId.value)
            .executeAsOneOrNull()
            ?: return null
        // 版本不等 = 旧版本写下的行本身没错，只是结构已经不认了 ⇒ 未命中（不是损坏），回源重建。
        if (row.payload_version != CachedPlaybackTracksPayload.VERSION) return null
        val payload = try {
            json.decodeFromString<CachedPlaybackTracksPayload>(row.payload)
        } catch (error: SerializationException) {
            logMiss(ref, "payload 解码失败: ${error.message}")
            return null
        } catch (error: IllegalArgumentException) {
            logMiss(ref, "payload 非法: ${error.message}")
            return null
        }
        val sources = payload.toCachedSources()
        // 空来源列表还原不出任何可显示内容，与未命中等价。不返回空列表冒充「这个文件没有轨道」。
        return sources.takeIf { it.isNotEmpty() }
    }

    /**
     * 写入文件固有部分。失败记 Warning 但**不影响**本次播放解析——那已经成功了，
     * 缓存写不进去只是下次少一次首屏加速。不静默吞异常，否则「缓存从来没生效」无从排查。
     */
    fun write(ref: MediaRef, userId: UserId, media: PlayerMedia) {
        // 没有来源的协商结果存下来也还原不出任何可显示内容，直接不写。
        if (media.sources.isEmpty()) return
        try {
            cache.cachedPlaybackTracksQueries.insertOrReplace(
                server_id = ref.serverId.value,
                user_id = userId.value,
                media_id = ref.mediaId.value,
                // 丢弃会话字段发生在这一步（见 toCachedPlaybackPayload 的说明）：磁盘上从一开始
                // 就没有 uri / headers / delivery，而不是「存了但读的时候记得别用」。
                payload = json.encodeToString(media.toCachedPlaybackPayload()),
                payload_version = CachedPlaybackTracksPayload.VERSION,
                cached_at_epoch_ms = clock(),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logger?.log(
                LogLevel.Warning,
                tag = logTag,
                message = "播放信息缓存写入失败，本次播放不受影响、下次进入无首屏加速: ${error.message}",
                context = LogContext(domain = LogDomain.Playback, operation = writeOperation),
            )
        }
    }

    private fun logMiss(ref: MediaRef, reason: String) {
        logger?.log(
            LogLevel.Debug,
            tag = logTag,
            message = "播放信息缓存未命中（$reason），照旧等真协商: mediaId=${ref.mediaId.value}",
            context = LogContext(
                domain = LogDomain.Playback,
                operation = readOperation,
                extras = mapOf(LogContext.EXTRA_CACHE_RESULT to LogContext.CACHE_RESULT_MISS),
            ),
        )
    }

    private companion object {
        const val logTag = "PlaybackTracksCacheStore"
        const val readOperation = "读取播放信息缓存"
        const val writeOperation = "写入播放信息缓存"
    }
}
