package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettingsProvider
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * mpv 后端装配。缓存设置经 Koin 中注册的 [PlayerCacheSettingsProvider] 取得（可缺席）：
 * 后端模块不依赖 data 层（本模块还带 JNI 原生构建），只依赖 api 层的这个契约。
 */
fun mpvPlayerBackendModule(): Module = module {
    single {
        CacheAwareMpvMediaPlayerFactory(getOrNull<PlayerCacheSettingsProvider>())
    } bind MediaPlayerFactory::class
}

/**
 * 按当前缓存设置构造 mpv 工厂的委托工厂，与桌面 SettingsDrivenMediaPlayerFactory 同一
 * 「下次进入播放页生效」语义：每次 [createPlayer] 读一次设置，而不是装配时取一次——
 * 缓存容量在引擎初始化时写入 mpv，取一次会让用户改了设置也永远停留在启动时的值。
 *
 * [capabilities] 与缓存配置无关（前者由 runtime profile 决定），故用默认设置解析一次即可。
 */
private class CacheAwareMpvMediaPlayerFactory(
    private val cacheSettingsProvider: PlayerCacheSettingsProvider?,
) : MediaPlayerFactory {
    override val capabilities: PlayerCapabilities = MpvMediaPlayerFactory().capabilities

    override suspend fun createPlayer(): MediaPlayer =
        MpvMediaPlayerFactory(cacheSettings = cacheSettingsProvider?.current()).createPlayer()
}
