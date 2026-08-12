package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * MediaMP 后端 Koin 装配入口（与 `mpvPlayerBackendModule` 平行的后端选择项）。
 *
 * 平台工厂经 expect/actual 解析：当前仅 Windows 桌面提供真实实现（MediaMP mpv Render API），
 * 其余平台返回不可用工厂（capabilities 全关、操作显式报错），保证跨平台装配不崩溃、
 * 未来平台接入只需替换对应 actual。
 */
fun mediampPlayerBackendModule(): Module = module {
    single { platformMediampMediaPlayerFactory(cacheSettings = null) } bind MediaPlayerFactory::class
}

/**
 * 供宿主自行装配（如运行期后端切换的委托工厂）时获取 MediaMP 平台工厂的公开入口；
 * 与 [mediampPlayerBackendModule] 返回同一平台解析结果。
 *
 * @param cacheSettings 播放缓存配置（来自「设置 → 播放器」）。null＝用平台默认值。
 * 由宿主在**创建播放器前**读取并传入：这些值在 mpv 实例创建时写入，运行时热改会让
 * 「当前实例用的是哪个值」变得不可预期，故与后端切换同为「下次进入播放页生效」。
 */
fun mediampMediaPlayerFactory(cacheSettings: PlayerCacheSettings? = null): MediaPlayerFactory =
    platformMediampMediaPlayerFactory(cacheSettings)

internal expect fun platformMediampMediaPlayerFactory(
    cacheSettings: PlayerCacheSettings?,
): MediaPlayerFactory
