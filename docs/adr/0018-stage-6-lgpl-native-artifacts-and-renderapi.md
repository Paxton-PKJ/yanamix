# ADR 0018: Stage 6 native artifacts, Windows window-id path and Linux deferral

- 状态: 已接受
- 日期: 2026-06-10
- 相关: ADR-0014、ADR-0015、ADR-0016、ADR-0017、`docs/stages/changes/stage-6-lgpl-native-renderapi-linux-deferral.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

Stage 6 默认后端已改为 mpv。进入 native backend 时，必须先固定 native 产物来源、license、surface 绑定方式和平台验证范围，否则 Emby PlaybackInfo 能力声明、Gradle 模块、source set、打包与验收门禁会继续漂移。

当前 Stage 6.1 验证结论：

- Windows 使用 `zhongfly/mpv-winbuild`，并使用 `--wid` child window 渲染。
- Android 使用 `jarnedemeulemeester/libmpv-android v1.0.0`，并使用 Java `Surface` `--wid` 渲染。
- Android 已验证 `vo=gpu-next`、libplacebo、PGS 字幕原生渲染、HDR/SDR。
- Linux 暂不提供也不测试。
- Emby 能力矩阵中的字幕必须由 libmpv 原生渲染，不要求服务器转码或烧录字幕。

## 决策

- Windows native 来源为 `zhongfly/mpv-winbuild` 的 LGPL 产物；Stage 6 Windows surface 绑定为 `--wid` child window。
- Android 当前验证来源为 `jarnedemeulemeester/libmpv-android v1.0.0`；Stage 6 Android surface 绑定为 Java `Surface` `--wid`。
- Android `gpu-next` profile 使用 `vo=gpu-next`、`gpu-api=opengl`、`gpu-context=android`、`hwdec=mediacodec-copy`。
- Android `android-surface-size` 必须跟随真实 surface size 更新。
- Linux 当前 Stage 6 不提供 libmpv runtime，也不做真实播放测试；不把 Linux render API 作为当前 Stage 6 gate。
- `video-player-backend-mpv` 的当前 profile 必须声明：
  - Windows: `MpvDesktopRenderBinding.WindowId`
  - Android: `MpvNativeArtifact.JarnedemeulemeesterLibmpvAndroidGpuNext`
  - Linux: `nativeRuntimeProvided=false`
- mpv playback profile 必须把 SRT、WebVTT、ASS、SSA、PGS、VobSub、DVD Sub、DVB Sub 声明为 libmpv 可原生渲染的字幕能力；不得为这些格式生成 `BurnInRequired` / `Encode` 作为默认要求。
- native binding 未接入时，默认 engine 必须返回显式 `PlayerError.BackendFailure` 或对应显式错误，不得伪造 fake player 成功。

## License Gate

- `jarnedemeulemeester/libmpv-android v1.0.0` 的 AAR wrapper 项目声明 MIT license。
- 该仓库构建脚本中的 FFmpeg 配置启用 `--enable-gpl --enable-version3`。
- 因此 Android 当前验证产物不能被记录为 LGPL-only native stack。
- 若发布策略要求 LGPL-only，必须自建等价 Android libmpv 产物，并重新通过 `gpu-next`、PGS 字幕、HDR/SDR 验证。
- 若继续采用该 AAR 发布，必须接受并处理 GPL/version3 发布义务。

## 否决的替代方案

1. **继续把 Linux 作为 Stage 6 必测平台**：与用户“Linux 暂不提供也不测试”的当前要求冲突。否决。
2. **Windows 生产路径改用 libmpv render API**：与 Stage 6.1 验证和用户“Windows 使用 `--wid`”的要求冲突。否决。
3. **Android 使用 media-kit default 变体**：已验证缺失 `hdmv_pgs_subtitle` decoder，PGS 字幕不渲染。否决。
4. **Android 使用 media-kit full 变体作为当前 gpu-next 路径**：PGS 字幕可用，但 mpv 0.36 构建缺失 libplacebo / `vo=gpu-next`。否决。
5. **要求 Emby 服务器为字幕转码或烧录**：与用户要求冲突，且会掩盖 libmpv native subtitle 能力问题。否决。

## 后果

正面:

- native 产物来源、surface 绑定和平台范围在模块骨架阶段就可追溯。
- Android `gpu-next` 和 Emby PGS 字幕在同一产物上验证通过。
- Windows 生产路径与已通过人工 HDR/SDR gate 的 `--wid` 验证一致。

成本:

- Android 发布许可 gate 需要重新评估，不能沿用 LGPL-only 结论。
- Android minSdk 受当前 AAR 的 `minSdk=26` 约束，或需自建兼容产物。
- Windows `--wid` 绑定需要 desktop UI 提供重量级 child window surface。
- Linux 后续恢复时需要单独补 native runtime sourcing、surface binding、打包和真实播放验证。

## 验证

Stage 6.4+ 至少验证：

- `video-player-backend-mpv` 已 include 且可构建。
- `MpvMediaPlayerFactory` 暴露为 `MediaPlayerFactory` 实现。
- Windows profile 记录 `zhongfly/mpv-winbuild` LGPL 来源与 `--wid` child-window surface。
- Android profile 记录 `jarnedemeulemeester/libmpv-android v1.0.0`、Java `Surface` `--wid`、`gpu-next`、license gate。
- Linux profile 记录为当前不提供 runtime，默认不宣称可用播放能力。
- Emby DeviceProfile mapper 对 mpv profile 生成字幕 `Embed` / `External` / `Hls` 能力，不为 mpv 字幕矩阵生成 `Encode`。
- native binding 未接入时，mpv player 命令返回显式错误，不伪造成功。
