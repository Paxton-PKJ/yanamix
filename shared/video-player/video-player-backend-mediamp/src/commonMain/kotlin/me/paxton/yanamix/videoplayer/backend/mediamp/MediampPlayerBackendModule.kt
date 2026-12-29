package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * MediaMP 后端 Koin 装配入口（与 `mpvPlayerBackendModule` 平行的后端选择项）。
 *
 * 此无 Context 入口经 expect/actual 装配桌面工厂。Android 宿主使用 androidMain 的
 * `androidMediampPlayerBackendModule()`，从 Koin 解析 Application Context，装配 ExoPlayer。
 */
fun mediampPlayerBackendModule(): Module = module {
    single {
        platformMediampMediaPlayerFactory(cacheSettings = null, engineSettings = PlayerEngineSettings(), engineSettingsFlow = emptyFlow(), logSink = MpvLogSink.Noop)
    } bind MediaPlayerFactory::class
}

/**
 * 供宿主自行装配（如运行期后端切换的委托工厂）时获取 MediaMP 平台工厂的公开入口；
 * 与 [mediampPlayerBackendModule] 返回同一平台解析结果。Android 使用需要 Context 的
 * `androidMediampMediaPlayerFactory(context)`。
 *
 * @param cacheSettings 播放缓存配置（来自「设置 → 播放器」）。null＝用平台默认值。
 * 由宿主在**创建播放器前**读取并传入：这些值在 mpv 实例创建时写入，运行时热改会让
 * 「当前实例用的是哪个值」变得不可预期，故与后端切换同为「下次进入播放页生效」。
 * @param logSink mpv 日志采集入口。默认 [MpvLogSink.Noop]＝宿主未接入日志查看（测试、无日志窗口的端），
 * 后端仍照常运行、只是不上报。这是平台无关的接口：新增平台后端时只需把该平台的 mpv 日志回调接到它，
 * 查看器与数据模型无需改动。
 */
fun mediampMediaPlayerFactory(
    cacheSettings: PlayerCacheSettings? = null,
    engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
    engineSettingsFlow: Flow<PlayerEngineSettings> = kotlinx.coroutines.flow.emptyFlow(),
    logSink: MpvLogSink = MpvLogSink.Noop,
): MediaPlayerFactory = platformMediampMediaPlayerFactory(cacheSettings, engineSettings, engineSettingsFlow, logSink)

internal expect fun platformMediampMediaPlayerFactory(
    cacheSettings: PlayerCacheSettings?,
    engineSettings: PlayerEngineSettings,
    engineSettingsFlow: Flow<PlayerEngineSettings>,
    logSink: MpvLogSink,
): MediaPlayerFactory
