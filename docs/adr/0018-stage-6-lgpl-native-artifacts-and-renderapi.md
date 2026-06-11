# ADR 0018: Stage 6 LGPL native artifacts, Windows window-id path and Linux deferral

- 状态: 已接受
- 日期: 2026-06-10
- 相关: ADR-0014、ADR-0015、ADR-0016、ADR-0017、`docs/stages/changes/stage-6-lgpl-native-renderapi-linux-deferral.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

Stage 6 默认后端已改为 mpv。进入 native backend 时，必须先固定 native 产物来源、license、surface 绑定方式和平台验证范围，否则 Emby PlaybackInfo 能力声明、Gradle 模块、source set、打包与验收门禁会继续漂移。

当前 Stage 6.1 重新验证结论：

- Windows 使用 `zhongfly/mpv-winbuild`，并使用 `--wid` child window 渲染。
- Android 使用 `media-kit/libmpv-android-video-build`，且必须使用 `full-*` 变体；`default-*` 变体缺失 PGS decoder，不能满足 Emby 字幕矩阵。
- Linux 暂不提供也不测试。
- Emby 能力矩阵中的字幕必须由 libmpv 原生渲染，不要求服务器转码或烧录字幕。

## 决策

- Stage 6 使用 LGPL libmpv 产物，不接入 GPL libmpv 构建作为默认发布路径。
- Windows native 来源为 `zhongfly/mpv-winbuild` 的 LGPL 产物；Stage 6 Windows surface 绑定为 `--wid` child window。
- Android native 来源为 `media-kit/libmpv-android-video-build` 的 LGPL `full-*` 产物；Stage 6 Android surface 绑定为 Java `Surface` `--wid`。
- Linux 当前 Stage 6 不提供 libmpv runtime，也不做真实播放测试；不把 Linux render API 作为当前 Stage 6 gate。
- `video-player-backend-mpv` 的当前 profile 必须声明：
  - Windows: `MpvDesktopRenderBinding.WindowId`
  - Android: `MpvNativeArtifact.MediaKitLibmpvAndroidVideoBuildLgplFull`
  - Linux: `nativeRuntimeProvided=false`
- mpv playback profile 必须把 SRT、WebVTT、ASS、SSA、PGS、VobSub、DVD Sub、DVB Sub 声明为 libmpv 可原生渲染的字幕能力；不得为这些格式生成 `BurnInRequired` / `Encode` 作为默认要求。
- native binding 未接入时，默认 engine 必须返回显式 `PlayerError.BackendFailure` 或对应显式错误，不得伪造 fake player 成功。

## 否决的替代方案

1. **继续把 Linux 作为 Stage 6 必测平台**：与用户“Linux 暂不提供也不测试”的当前要求冲突。否决。
2. **Windows 生产路径改用 libmpv render API**：与本次 Stage 6.1 重新验证和用户“Windows 使用 `--wid`”的要求冲突。否决。
3. **Android 使用 media-kit default 变体**：已验证缺失 `hdmv_pgs_subtitle` decoder，PGS 字幕不渲染。否决。
4. **要求 Emby 服务器为字幕转码或烧录**：与用户要求冲突，且会掩盖 libmpv native subtitle 能力问题。否决。
5. **允许 GPL libmpv 作为默认发布路径**：与 LGPL 许可要求冲突。否决。

## 后果

正面:

- native 产物来源、surface 绑定和平台范围在模块骨架阶段就可追溯。
- Android 字幕问题通过 native artifact 能力修复，不改变服务端转码要求。
- Windows 生产路径与已通过人工 HDR/SDR gate 的 `--wid` 验证一致。

成本:

- Android full 变体需要在 native packaging 批次覆盖所有目标 ABI，并记录对应 license 文件。
- Windows `--wid` 绑定需要 desktop UI 提供重量级 child window surface。
- Linux 后续恢复时需要单独补 native runtime sourcing、surface binding、打包和真实播放验证。

## 验证

Stage 6.4+ 至少验证：

- `video-player-backend-mpv` 已 include 且可构建。
- `MpvMediaPlayerFactory` 暴露为 `MediaPlayerFactory` 实现。
- Windows profile 记录 `zhongfly/mpv-winbuild` LGPL 来源与 `--wid` child-window surface。
- Android profile 记录 `media-kit/libmpv-android-video-build` LGPL full 来源与 Android surface。
- Linux profile 记录为当前不提供 runtime，默认不宣称可用播放能力。
- Emby DeviceProfile mapper 对 mpv profile 生成字幕 `Embed` / `External` / `Hls` 能力，不为 mpv 字幕矩阵生成 `Encode`。
- native binding 未接入时，mpv player 命令返回显式错误，不伪造成功。
