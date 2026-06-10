# ADR 0018: Stage 6 LGPL native artifacts and desktop render API path

- 状态: 已接受
- 日期: 2026-06-10
- 相关: ADR-0014、ADR-0015、ADR-0016、ADR-0017、`docs/stages/changes/stage-6-lgpl-native-renderapi-linux-deferral.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

Stage 6 默认后端已改为 mpv。进入 5.4 模块骨架时，需要先定 native 产物来源、license 和桌面渲染路径，否则后续 Gradle 模块、source set、打包与验证门禁会继续漂移。

用户已明确要求 libmpv 必须使用 LGPL 许可产物：Windows 端使用 `zhongfly/mpv-winbuild`，Android 端使用 `media-kit/libmpv-android-video-build`，Linux 暂不提供也不测试。用户同时要求 Windows 和 Linux 桌面路径都使用 libmpv render API。

Stage 6.1 Windows spike 中 `--wid` harness 可作为原生接入探路证据，但用户已补充说明：spike 结论文档中仅“已验证的配置档”可用。生产后端不能把 `--wid` harness 直接当作当前桌面实现路径。

## 决策

- Stage 6 使用 LGPL libmpv 产物，不接入 GPL libmpv 构建作为默认发布路径。
- Windows native 来源为 `zhongfly/mpv-winbuild` 的 LGPL 产物；5.4 记录来源，实际打包版本和校验值在 native packaging 批次补齐。
- Android native 来源为 `media-kit/libmpv-android-video-build` 的 LGPL 产物；5.4 记录来源，实际 ABI 覆盖和打包方式在 Android native binding 批次补齐。
- Linux 当前 Stage 6 不提供 libmpv runtime，也不做真实播放测试；只保留后续 render API 方向。
- Windows 和 Linux 的桌面生产渲染路径统一按 libmpv render API 建模，不使用 AWT `--wid` 作为生产路径。
- Stage 6.1 spike report 中已验证的 Windows HDR passthrough / SDR tone-map 配置档仍可作为后续 Windows 色彩配置输入；`--wid` harness 只保留为 spike 证据。
- `video-player-backend-mpv` 在 5.4 允许先提供 skeleton factory 和内部边界。native binding 未接入时，默认 engine 必须返回显式 `PlayerError.BackendFailure` 或对应显式错误，不得伪造 fake player 成功。

## 否决的替代方案

1. **继续把 Linux 作为 Stage 6 必测平台**：与用户“Linux 暂不提供也不测试”的当前要求冲突。否决。
2. **Windows 生产路径沿用 `--wid`**：与用户“Windows / Linux 都使用 render API”的要求冲突，且 spike harness 不能直接提升为生产实现。否决。
3. **允许 GPL libmpv 作为默认发布路径**：与 LGPL 许可要求冲突。否决。

## 后果

正面:

- native 产物来源、license 和平台范围在模块骨架阶段就可追溯。
- Stage 6 后续实现不会把 `--wid` spike 代码误提升为生产路径。
- Linux 不再作为当前 Stage 6 的隐性阻塞，但后续恢复 Linux 支持仍有 follow-up 记录。

成本:

- Windows render API 路径尚未完成 5.5 绑定验证，不能用 `--wid` spike 结果替代。
- Android 的 `media-kit/libmpv-android-video-build` ABI 覆盖和 license 文件仍需在 native packaging 批次验证。
- Linux 后续恢复时需要补 native runtime sourcing、打包和真实播放验证。

## 验证

Stage 6.4 至少验证：

- `video-player-backend-mpv` 已 include 且可构建。
- `MpvMediaPlayerFactory` 暴露为 `MediaPlayerFactory` 实现。
- Windows profile 记录 `zhongfly/mpv-winbuild` LGPL 来源与 desktop render API surface。
- Android profile 记录 `media-kit/libmpv-android-video-build` LGPL 来源与 Android surface。
- Linux profile 记录为当前不提供 runtime，默认不宣称可用播放能力。
- native binding 未接入时，mpv player 命令返回显式错误，不伪造成功。
