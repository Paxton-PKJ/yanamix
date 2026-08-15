package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * mpv 后端装配。
 *
 * **本后端与「设置 → 播放器 → 播放缓存」完全脱钩**（ADR-0048 v2.0）：缓存设置只对接 MediaMP
 * 后端，自构建 mpv 后端沿用其自身内置行为。理由是同一套设置在两个后端上会表现不一致——两者的
 * mpv 版本与内置默认值不同，同一个档位下的实际缓存量对不上，用户无从判断设置是否生效。
 * 待 MediaMP 提供全平台 mpv 内核、本后端下线后，全端统一走 MediaMP 的同一套设置。
 */
fun mpvPlayerBackendModule(): Module = module {
    single { MpvMediaPlayerFactory() } bind MediaPlayerFactory::class
}
