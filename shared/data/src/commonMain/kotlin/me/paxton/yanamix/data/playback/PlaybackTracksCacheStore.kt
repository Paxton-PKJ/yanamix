package me.paxton.yanamix.data.playback

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.serialization.DataJson
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedPlaybackTracksPayload
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.currentEpochMs
import me.paxton.yanamix.data.cache.toCachedPlaybackPayload
import me.paxton.yanamix.data.cache.toCachedPlaybackSourcePayload
import me.paxton.yanamix.data.cache.toCachedSource
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.PlaybackDelivery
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
interface PlaybackTracksCache {
    fun read(ref: MediaRef, userId: UserId): List<CachedPlaybackSource>?

    /**
     * 写入是挂起函数：它在一个事务里删旧插新，而调用方（`RealPlaybackUseCase.resolvePlayback`）
     * 跑在详情页 Holder 的协程里，即 Compose 主线程调度器上（ADR-0051 v1.2）。
     */
    suspend fun write(ref: MediaRef, userId: UserId, playback: DatasourcePlayback, media: PlayerMedia)
}

class PlaybackTracksCacheStore(
    private val cache: YanamixCache,
    private val clock: () -> Long = { currentEpochMs() },
    private val logger: AppLogger? = null,
    private val json: Json = DataJson.snapshot,
    /**
     * 写入事务所在的调度器。默认 [EmptyCoroutineContext] 与「本参数不存在」等价（既有测试零行为变化），
     * 生产值 `Dispatchers.IO` 由 `DataModule` 显式传入，并由 `DataModuleTest` 钉住。
     */
    private val storageContext: CoroutineContext = EmptyCoroutineContext,
    private val sqlCacheLifecycle: SqlCacheLifecycle? = null,
) : PlaybackTracksCache {
    /**
     * 读回文件固有部分。返回 null 表示未命中（含版本不认 / 解码失败），**不抛**——
     * 调用方是详情页首屏，缓存读不出来只该退回「照旧等真协商」，不该变成一个错误弹给用户。
     */
    override fun read(ref: MediaRef, userId: UserId): List<CachedPlaybackSource>? {
        val rows = cache.cachedPlaybackTracksQueries
            .selectByMedia(ref.serverId.value, userId.value, ref.mediaId.value)
            .executeAsList()
        if (rows.isEmpty()) return null
        val sources = rows.map { row ->
            // 任一 source 行版本不认或损坏，都不能返回一个假装完整的 source set。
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
            payload.toCachedSource()
        }
        return sources.takeIf { it.isNotEmpty() }
    }

    /**
     * 写入文件固有部分。失败记 Warning 但**不影响**本次播放解析——那已经成功了，
     * 缓存写不进去只是下次少一次首屏加速。不静默吞异常，否则「缓存从来没生效」无从排查。
     */
    override suspend fun write(ref: MediaRef, userId: UserId, playback: DatasourcePlayback, media: PlayerMedia) {
        writeFenced(ref = ref, userId = userId, playback = playback, media = media)
    }

    internal suspend fun writeFenced(
        ref: MediaRef,
        userId: UserId,
        playback: DatasourcePlayback,
        media: PlayerMedia,
        expectedWriteEpoch: SqlCacheLifecycle.WriteEpoch? = null,
        validateSession: (suspend () -> Boolean)? = null,
    ): Boolean {
        val scope = CacheScope(ref.serverId, userId)
        val writeEpoch = expectedWriteEpoch ?: sqlCacheLifecycle?.currentWriteEpoch(scope)
        val sourcePayloads = playback.sources
            .mapNotNull { source -> source.mediaSourceId?.takeIf { it.isNotBlank() }?.let { it to source } }
            .groupBy(keySelector = { it.first }, valueTransform = { it.second })
            .mapNotNull { (sourceKey, variants) ->
                // 同一文件的 direct/transcoded 是播放协商变体，不是两个文件 owner。Emby mapper 从同一
                // MediaSource DTO 生成二者；若未来变体字段出现差异，direct 最接近原文件属性，不能由
                // 服务端返回顺序决定落盘内容。仅没有 direct 时才使用首个可展示变体。
                val intrinsicVariant = variants.firstOrNull { it.delivery == PlaybackDelivery.Direct }
                    ?: variants.firstOrNull()
                    ?: return@mapNotNull null
                media.sources.firstOrNull { it.id == intrinsicVariant.id }
                    ?.toCachedPlaybackSourcePayload(sourceKey)
            }
        // 没有可证明文件身份的 source 时不覆盖旧集合；否则会把「本次协议资料不足」伪装成空集合真值。
        if (sourcePayloads.isEmpty()) return false
        // 整段「删旧 + 插新」是一次事务，一起搬进存储上下文。在写锁内复核生命周期代际与会话指纹，
        // 确保清缓存或删服务器之后在途播放解析不会把旧行写回。
        return withContext(storageContext) {
            try {
                suspend fun commitIfValid(): Boolean {
                    if (sqlCacheLifecycle != null && writeEpoch != null &&
                        !sqlCacheLifecycle.isCurrentWriteEpoch(scope, writeEpoch)
                    ) {
                        return false
                    }
                    if (validateSession != null && !validateSession()) {
                        return false
                    }
                    cache.transaction {
                        cache.cachedPlaybackTracksQueries.deleteByMedia(
                            ref.serverId.value,
                            userId.value,
                            ref.mediaId.value,
                        )
                        sourcePayloads.forEachIndexed { position, source ->
                            cache.cachedPlaybackTracksQueries.insertOrReplace(
                                server_id = ref.serverId.value,
                                user_id = userId.value,
                                media_id = ref.mediaId.value,
                                source_key = source.sourceKey,
                                position = position.toLong(),
                                // 会话字段未进入 SourcePayload；同文件 direct/transcoded 在 distinctBy 前已合并。
                                payload = json.encodeToString(source.toCachedPlaybackPayload(media.duration)),
                                payload_version = CachedPlaybackTracksPayload.VERSION,
                                cached_at_epoch_ms = clock(),
                            )
                        }
                    }
                    return true
                }
                if (sqlCacheLifecycle != null) {
                    sqlCacheLifecycle.writeMutex.withLock { commitIfValid() }
                } else {
                    commitIfValid()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logger?.log(
                    LogLevel.Warning,
                    tag = logTag,
                    message = "播放信息缓存写入失败，本次播放不受影响、下次进入无首屏加速: ${error.message}",
                    context = LogContext(domain = LogDomain.Playback, operation = writeOperation),
                )
                false
            }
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
