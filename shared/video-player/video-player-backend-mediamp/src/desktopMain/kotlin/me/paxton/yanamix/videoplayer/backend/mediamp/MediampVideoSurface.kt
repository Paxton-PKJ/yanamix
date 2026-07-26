package me.paxton.yanamix.videoplayer.backend.mediamp

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import org.openani.mediamp.mpv.compose.MpvMediampPlayerSurface

/**
 * MediaMP 后端的桌面视频画布 Composable（宿主注入用）。
 *
 * `video-player-ui` 不依赖任何具体后端（docs/01 边界条款），因此该 Composable 由应用入口
 * （app/desktop main.kt——backend 选择的唯一装配点）经 `videoSurface` 参数注入到播放器 UI，
 * 与 danmakuContent 同一注入模式。仅当 [player] 是本后端实例时渲染 MediaMP surface；
 * 其他后端实例（如切回 mpv --wid 时）此函数不绘制任何内容（UI 层按 capabilities 分流，
 * 正常情况下不会以非本后端实例调用到这里）。
 */
@Composable
fun MediampVideoSurface(player: MediaPlayer, modifier: Modifier) {
    val adapter = player as? DesktopMediampMediaPlayer ?: return
    MpvMediampPlayerSurface(adapter.mediamp, modifier)
}
