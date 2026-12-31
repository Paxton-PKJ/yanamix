package me.paxton.yanamix.videoplayer.backend.mediamp

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import org.openani.mediamp.mpv.MpvMediampPlayer
import org.openani.mediamp.mpv.compose.MpvMediampPlayerSurface

/**
 * MediaMP 后端的桌面视频画布 Composable（宿主注入用）。
 *
 * `video-player-ui` 不依赖任何具体后端（docs/01 边界条款），因此该 Composable 由应用入口
 * （app/desktop main.kt——backend 选择的唯一装配点）经 `videoSurface` 参数注入到播放器 UI，
 * 与 danmakuContent 同一注入模式。仅当 [player] 是本后端实例时渲染 MediaMP surface；
 * 测试使用的 Fake 不持有上游播放器。
 */
@Composable
fun MediampVideoSurface(player: MediaPlayer, modifier: Modifier) {
    val adapter = player as? DesktopMediampMediaPlayer ?: return
    val mpvPlayer = adapter.mediamp as? MpvMediampPlayer ?: return
    MpvMediampPlayerSurface(mpvPlayer, modifier)
}
