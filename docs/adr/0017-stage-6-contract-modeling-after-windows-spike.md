# ADR 0017: Stage 6.1 native validation boundary

- 状态: 已接受
- 日期: 2026-06-10
- 相关: ADR-0015、ADR-0016、ADR-0018、`docs/spikes/stage-6.1-libmpv-native-render-validation.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

ADR-0016 要求在 `video-player-api` 契约定型前验证 libmpv 原生库、渲染 surface、headers、direct/HLS、线程模型、native packaging 与 license 影响。Stage 6.1 当前验证结论：

- Windows 使用 `zhongfly/mpv-winbuild`，通过 `--wid` child window 渲染。
- Android 使用 `jarnedemeulemeester/libmpv-android v1.0.0`，通过 Java `Surface` `--wid` 渲染，并验证 `vo=gpu-next`。
- Linux 当前 Stage 6 不提供、不测试。

Android media-kit `default-*` 变体缺失 PGS decoder；media-kit `full-*` 变体可渲染 PGS 字幕，但不提供 `vo=gpu-next`。当前 Android `gpu-next` 验证以 `jarnedemeulemeester/libmpv-android v1.0.0` 为准。

## 决策

允许 Stage 6.2 及后续契约/实现按以下边界推进：

- Windows mpv surface 以 `--wid` child window 建模，不采用 libmpv render API 作为 Stage 6 Windows 生产路径。
- Android mpv runtime 以 `jarnedemeulemeester/libmpv-android v1.0.0` 或等价自建产物建模；该产物必须包含 mpv 0.41+、libplacebo 和 `vo=gpu-next`。
- Android 使用 `vo=gpu-next`、`gpu-api=opengl`、`gpu-context=android`、Java `Surface` `--wid`、`mediacodec-copy`。
- Android `android-surface-size` 必须跟随真实 surface 尺寸更新，否则横屏后会出现画面比例错误。
- Emby DeviceProfile 由当前 mpv playback profile 生成；libmpv 支持的字幕矩阵必须声明为原生渲染，不要求服务器字幕转码或烧录。
- `video-player-api` 不暴露 mpv command/property/event/native handle；surface 只表达 Yanamix 自有 host/render path 语义。

## 后果

正面:

- Windows 与 Android 的 Stage 6.1 原生验证均有证据，公共能力建模可以引用真实平台结论。
- Android `gpu-next` 与 PGS 字幕已在同一产物上验证，不再需要在“字幕完整”和“gpu-next”之间二选一。
- Windows `--wid` 路径已被人工 HDR/SDR gate 验证，可作为 Stage 6 当前实现方向。

成本:

- `jarnedemeulemeester/libmpv-android v1.0.0` 的 FFmpeg 构建脚本启用 `--enable-gpl --enable-version3`，不能按 LGPL-only native stack 记录。
- 若产品发布必须保持 LGPL-only，需要自建等价 Android libmpv 产物并重新验证 `gpu-next`、PGS 字幕、HDR/SDR。
- Android minSdk 需满足该 AAR 的 `minSdk=26`，或者生产侧另行构建兼容产物。
- Linux 后续恢复时需要单独补 native runtime sourcing、surface binding 与真实播放验证。

## 验证

Stage 6.1 当前验证已覆盖：

- Windows HDR 与 SDR：`--wid` child window、`vo=gpu-next`、D3D11、HEVC HDR 源、PGS 字幕轨选择，人工确认渲染正常。
- Android HDR 与 SDR：`jarnedemeulemeester/libmpv-android v1.0.0`、Java `Surface` `--wid`、`vo=gpu-next`、OpenGL ES、`mediacodec-copy`、PGS 字幕轨选择，人工确认 HDR / SDR 正常。
