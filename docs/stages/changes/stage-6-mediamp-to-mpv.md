# Stage 6 Change Proposal: MediaMP -> mpv

## Stage Change Proposal

### Problem

`docs/02-development-order.md` 与 ADR-0005 原计划在阶段六接入 MediaMP 作为默认真实播放器后端。但阶段六准备时已确认，MediaMP 面对 Android、Windows、Linux 不同平台后端策略时集成和定制难度较高；继续按原计划推进，会让阶段六同时承担播放内核能力补齐、平台差异封装和 Emby 播放协同验证，风险超出当前阶段目标。

### Why It Matters

阶段六是 Yanamix 从 fake player 进入真实播放的关键阶段。若默认后端无法稳定暴露 Emby 播放器能力清单中的 P0 能力，例如 HTTP headers、HLS、seek、音轨/字幕切换、surface 生命周期、真实事件与进度回传，后续播放业务层、DeviceProfile 协商、resume/watched 同步都会建立在不可靠的后端语义上。

### Options

1. 继续接入 MediaMP，并在各平台分别补齐后端策略。
2. 改用 mpv 作为阶段六默认后端，在 `video-player-backend-mpv` 内统一封装 Android、Windows、Linux 的 mpv 调用。
3. Android 与 desktop 分别选用不同播放器后端，再用 Yanamix API 抹平差异。

### Decision

采用方案 2。用户已明确决定阶段六不使用 MediaMP，转而使用 mpv 构建，并要求 `video-player-backend-mpv` 统一 Android、Windows、Linux 三端 mpv 调用接口。

本变更已由 ADR-0014 接受。播放器能力与 Emby DeviceProfile 边界已由 ADR-0015 接受。libmpv spike、渲染线程与 license gate 已由 ADR-0016 接受。ADR-0005 标记为已废弃 / Superseded，阶段六计划以 `docs/stages/stage-6-mpv-player-backend-plan.md` 为当前有效依据。

### Impact

受影响文档:

- `docs/01-initial-project-structure.md`
- `docs/02-development-order.md`
- `docs/adr/0005-mediamp-as-default-backend.md`
- `docs/adr/0014-mpv-as-default-backend.md`
- `docs/adr/0015-stage-6-player-profile-and-device-profile-boundary.md`
- `docs/adr/0016-stage-6-libmpv-spike-render-thread-license-gates.md`
- `docs/stages/stage-6-mpv-player-backend-plan.md`
- `docs/stage-follow-ups.md`
- `docs/protocols/01-emby.md`
- `docs/current-status.md`：当前仓库不存在该文件，本次已检查但无文件可更新。

受影响模块与边界:

- 新增默认真实后端模块：`shared/video-player/video-player-backend-mpv`。
- `video-player-api` 仍为唯一公共播放器接口。
- `shared:data`、`shared/playback`、`shared/feature/player`、`video-player-ui` 不允许直接依赖 mpv。
- Emby `DeviceProfile` 生成需要改为读取当前后端能力，不在 datasource 内硬编码默认能力。

不直接影响:

- Stage 5 已完成的 playback resolver、session、reporter 与 fake player 链路。
- datasource DTO 边界。
- 下载、离线、TV 专属体验等后续阶段。

### Follow-up Tasks

- [x] 更新 Stage 6 plan
- [x] 检查 Current Status：`docs/current-status.md` 不存在，无文件可更新
- [x] 更新开发顺序
- [x] 新增 ADR-0014
- [x] 新增 ADR-0015
- [x] 新增 ADR-0016
- [x] 标记 ADR-0005 为已废弃 / Superseded
- [x] 更新初始结构规划中的默认后端
- [x] 更新 Stage 6 follow-ups 与 Emby 协议待办说明
- [ ] Stage 6 实现时补充真实平台验证记录
- [ ] Stage 6 实现时如新增能力字段或平台限制，同步 ADR / protocol / fix report
- [ ] Stage 6 实现时补充 libmpv spike report、go/no-go 结论、spike 代码处置结论与 license / native packaging 记录
