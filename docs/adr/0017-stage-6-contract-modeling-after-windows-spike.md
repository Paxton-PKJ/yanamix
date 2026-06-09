# ADR 0017: Stage 6 Windows Spike 后的 5.2 契约建模边界

- 状态: 已接受
- 日期: 2026-06-10
- 相关: ADR-0015、ADR-0016、`docs/spikes/stage-6.1-libmpv-native-render-validation.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

ADR-0016 原要求在 `video-player-api` 契约定型前完成 Android 真机与至少一端 desktop 的 libmpv 初始化、首帧、direct/HLS、headers、线程和 license 基础验证。

Stage 6.1 已完成 Windows Desktop spike，并验证 `SwingPanel` + AWT heavyweight `Canvas` + `--wid`、libmpv 初始化、pause/play、seek、wakeup callback 到 Flow 桥接、HDR/SDR 输出配置和 LGPL dev 包来源。但 Android 端验证在该 spike 报告中被明确暂缓，报告也要求 5.2 中 Android 相关能力不得视为已验证。

用户当前要求继续完成 Stage 6.2「契约审计与能力建模」。因此需要明确：5.2 可以落地哪些公共契约，哪些平台能力仍不能宣称已验证，以及 Stage 6 完成门禁是否变化。

## 决策

允许 Stage 6.2 先完成 datasource-neutral 的能力建模与播放协商契约，范围限于：

- 在 `video-player-api` 建立结构化播放能力模型，表达容器、视频 decode、音频 decode / passthrough、字幕、网络、控制、surface 和事件语义。
- 在 `datasource-api` 建立 `DatasourcePlaybackRequest` 与 `DatasourcePlaybackProfile`，使 PlaybackInfo 协商由当前后端能力映射而来。
- 在 `shared:data` 建立从 `MediaPlayerFactory.capabilities` 到 datasource-neutral profile 的 mapper，并让 `PlaybackUseCase.prepare` 使用新的 request。
- 以 Windows Desktop spike 结论定型 desktop surface/event 的公共语义：desktop surface carrier 表达 AWT child window / host carrier 语义，不暴露 mpv 类型；event 语义可表达明确 seek completed 与 pause checkpoint。
- Android surface 和 Android HDR / decode / headers 仍只按公共占位语义建模，不宣称已通过真实 Android libmpv 验证。

本 ADR 不移除 Stage 6 的 Android gate：

- Stage 6 进入 Stage 7 前仍必须完成 Android 真机 libmpv 初始化、首帧、direct/HLS、headers、surface 生命周期和 native packaging 验证，或另建 Stage Change Proposal 并经用户确认。
- `video-player-backend-mpv` 的 Android 实现不得把本次 5.2 profile 当成真实 Android 能力通过证明。
- 若后续 Android spike 推翻 5.2 中的 surface、capability 或 event 假设，必须按 Stage Plan 修订规则更新 ADR / Stage Plan / 相关契约。

## 后果

正面:

- 可以推进 Stage 6.2 的公共类型、datasource request/profile 和 shared:data mapper，解除 PlaybackInfo 无 DeviceProfile 的当前阻塞。
- 公共 API 不把 mpv、Emby DTO 或 native handle 泄漏到 shared/data、feature 或 datasource-api。
- Windows Desktop 已验证的 `--wid` surface 与 event bridge 结论可以进入契约，而 Android 未验证能力保持可见。

成本:

- ADR-0016 中“Android spike 在契约定型前完成”的顺序被局部调整；Android gate 从 5.2 前置门禁改为 Stage 6 完成门禁和 Android backend 实现前置门禁。
- 后续 Android spike 可能要求修订 surface carrier 或平台 profile，届时必须记录修订历史。

## 验证

Stage 6.2 本批至少验证：

- `datasource-api` contract test 覆盖 `DatasourcePlaybackRequest` / `DatasourcePlaybackProfile`。
- `shared:data` 测试证明 `PlaybackUseCase.prepare` 会把当前播放器能力映射并传入 datasource。
- `video-player-api` contract test 覆盖结构化 capability、desktop surface carrier、seek event 与 pause event 语义。
- 边界扫描确认公共类型不包含 Emby DTO、mpv command/property/event 或 native handle。
