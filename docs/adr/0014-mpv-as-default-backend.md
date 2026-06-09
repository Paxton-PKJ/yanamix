# ADR 0014: 默认播放器后端改为 mpv

- 状态: 已接受
- 日期: 2026-06-09
- 相关: ADR-0004、ADR-0005、ADR-0012、ADR-0013、ADR-0015、ADR-0016、`docs/architecture/02-emby-player-capabilities.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

ADR-0004 已确定 Yanamix 使用自有 `video-player-api`，上层不直接围绕任何具体播放内核组织业务。ADR-0005 曾选择 MediaMP 作为默认后端，但阶段六准备期间已确认：MediaMP 在 Android、Windows、Linux 不同后端策略上的集成和定制难度较高，尤其是要满足 Emby 播放器能力清单中的真实播放、轨道切换、字幕、headers、硬解、HLS、事件上报和 surface 生命周期时，会让阶段六同时承担 MediaMP 后端适配和平台差异补洞两类风险。

mpv 已覆盖 Emby 播放器 MVP 所需的大部分内核能力，包括主流容器、音视频解码、字幕、HTTP/HLS、自定义 headers、轨道切换、seek、播放状态事件与跨平台渲染后端。阶段六仍遵循 ADR-0004 的统一接口策略：mpv 只作为具体后端实现，不向 `feature`、`playback`、`data`、`video-player-ui` 暴露 mpv 类型。

## 决策

阶段六默认真实播放器后端改为 `shared/video-player/video-player-backend-mpv`。

- `video-player-backend-mpv` 负责把 Android、Windows、Linux 三端 mpv 集成封装成同一套 `MediaPlayer` / `MediaPlayerFactory` 实现。
- `video-player-api` 仍是唯一向上暴露的播放器契约；`feature/player`、`shared:data`、`shared/playback`、`video-player-ui` 不直接依赖 mpv、JNI、native window 或任一平台 mpv binding。
- mpv 相关 import、native 句柄、IPC、命令名、property 名、event id 和平台 surface 细节只允许出现在 `video-player-backend-mpv` 内部。
- `PlayerMediaSource.requiredHttpHeaders` 必须被 mpv 后端用于真实播放请求；headers 不得只停留在 resolver 测试中。
- Emby `DeviceProfile` 必须由当前注入后端的 `PlayerCapabilities` 或其扩展能力映射而来，不在 `datasource/emby` 内硬编码 mpv 能力。
- Stage 5 的 `PlaybackReportingPolicy` 继续作为服务端 progress 中央限频策略；mpv 后端只发布真实事件，不在 datasource reporter 中吞事件或伪造成功。
- 在公共播放器契约最终定型前，必须先按 ADR-0016 完成 libmpv 原生接入 spike，用真实渲染、headers、线程、HLS seek 与 license 结果校准 surface / capability / event 契约。
- `video-player-backend-fake` 保留为 preview、单元测试和无真实播放器环境的开发后端。
- ADR-0005 标记为已废弃 / Superseded；MediaMP 不再是默认后端。后续若重新评估 MediaMP，只能作为平行 backend，而不是阶段六默认路径。

## 否决的替代方案

1. **继续按 ADR-0005 接入 MediaMP**：当前已确认多平台后端策略和定制成本高，会放大阶段六风险。否决。
2. **Android 用 Media3、desktop 用 mpv 或 VLC**：短期能贴近平台生态，但会让默认真实播放路径从第一天就分裂，`PlayerCapabilities`、surface、事件语义和测试矩阵更难收敛。否决作为阶段六默认方案。
3. **feature/player 直接调用 mpv**：实现路径短，但违反 ADR-0004，后续更换后端会牵连业务层和 UI。否决。
4. **只接 desktop mpv，Android 继续 fake 或 MediaMP**：不能满足阶段六“三端统一调用接口”的目标。否决。

## 后果

正面:

- 默认真实播放内核与 Emby 播放能力清单更匹配，尤其是字幕、headers、HLS、轨道切换和跨平台解码能力。
- 上层继续通过 Yanamix 自有 `video-player-api` 使用播放器，后端替换不会扩散到 feature / playback / datasource。
- mpv 的事件和 property 模型可用于补齐 Stage 6 对 seek、pause、`IsPaused`、buffering、轨道变化和错误原因的真实映射。

成本:

- 需要处理 Android native library、Windows/Linux 桌面 mpv 分发或运行时依赖发现、Compose surface 嵌入、平台渲染句柄、event/render 线程模型和 license gate。
- `PlayerCapabilities` 当前字段较粗，阶段六可能需要补充容器、编码、字幕、协议、硬解、headers、HLS 等能力表达；若扩展公共契约，需同步 `video-player-api`、resolver、Emby `DeviceProfile` 映射和测试。
- 真实播放验证必须覆盖 Android、Windows、Linux 三端，不能以 fake player 或单端通过代替三端统一后端完成。

## 验证

阶段六实现时至少验证：

- `video-player-backend-mpv` 可在 Android、Windows、Linux 创建 player，并通过同一 `MediaPlayer` 接口执行 load / play / pause / seek / stop / release。
- Emby direct / transcoded source 的 URL 与 `requiredHttpHeaders` 被 mpv 使用。
- mpv 事件能驱动 Stage 5 的 `PlayerPlaybackEventBridge` 与 `PlaybackUseCase` 上报链路，且 progress 不绕过 ADR-0013 的中央限频。
- ADR-0016 的 libmpv spike 完成，并形成 native dependency、渲染路径、线程模型、HLS seek 和 license 记录。
- 除 `video-player-backend-mpv` 外，无业务模块依赖 mpv 类型或 native binding。
