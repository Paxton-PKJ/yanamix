# ADR 0017: Stage 6.1 native validation boundary

- 状态: 已接受
- 日期: 2026-06-10
- 相关: ADR-0015、ADR-0016、ADR-0018、`docs/spikes/stage-6.1-libmpv-native-render-validation.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

ADR-0016 要求在 `video-player-api` 契约定型前验证 libmpv 原生库、渲染 surface、headers、direct/HLS、线程模型、native packaging 与 license 影响。Stage 6.1 已重新验证 Windows 与 Android：

- Windows 使用 `zhongfly/mpv-winbuild`，通过 `--wid` child window 渲染。
- Android 使用 `media-kit/libmpv-android-video-build` 的 `full-*` 变体，通过 Java `Surface` `--wid` 渲染。
- Linux 当前 Stage 6 不提供、不测试。

Android default 变体会缺失 PGS decoder，导致 Emby 内封 `hdmv_pgs_subtitle` 不渲染；full 变体已验证 HDR/SDR 下 PGS 字幕可见。

## 决策

允许 Stage 6.2 及后续契约/实现按以下边界推进：

- Windows mpv surface 以 `--wid` child window 建模，不采用 libmpv render API 作为 Stage 6 Windows 生产路径。
- Android mpv runtime 以 media-kit `full-*` 变体建模，不能使用 `default-*` 变体满足 Yanamix Emby 字幕矩阵。
- Emby DeviceProfile 由当前 mpv playback profile 生成；libmpv 支持的字幕矩阵必须声明为原生渲染，不要求服务器字幕转码或烧录。
- `video-player-api` 不暴露 mpv command/property/event/native handle；surface 只表达 Yanamix 自有 host/render path 语义。
- Android 使用 `vo=gpu`、`gpu-context=android`、Java `Surface` `--wid`、`mediacodec-copy`；Windows HDR/SDR 的 `gpu-next` / D3D11 配置不套用到 Android。

## 后果

正面:

- Windows 与 Android 的 Stage 6.1 原生验证均有证据，公共能力建模可以引用真实平台结论。
- Android 字幕问题定位为 native artifact 能力不足，修复方式是切换 media-kit full 变体，不要求服务端转码。
- Windows `--wid` 路径已被人工 HDR/SDR gate 验证，可作为 Stage 6 当前实现方向。

成本:

- Android full 变体需要在 native packaging 批次覆盖所有目标 ABI，并记录对应 license 文件。
- Android HDR subtitle peak 相关选项在当前 media-kit 构建中返回 unsupported，不能宣称这些选项在 Android 生效。
- Linux 后续恢复时需要单独补 native runtime sourcing、surface binding 与真实播放验证。

## 验证

Stage 6.1 重新验证已覆盖：

- Windows HDR 与 SDR：`--wid` child window、`vo=gpu-next`、D3D11、HEVC HDR 源、PGS 字幕轨选择，人工确认渲染正常。
- Android HDR 与 SDR：media-kit full 变体、Java `Surface` `--wid`、`vo=gpu`、`gpu-context=android`、`mediacodec-copy`、PGS 字幕轨选择，人工确认字幕可见 / SDR 正常