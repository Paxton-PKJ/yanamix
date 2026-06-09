# Initial Structure Change Proposal: 默认播放器后端从 MediaMP 改为 mpv

## Problem

`docs/01-initial-project-structure.md` 原始结构规划写明默认播放器后端为 `video-player-backend-mediamp`，并把 MediaMP 作为阶段六真实后端接入方向。该结论已与阶段六最新决策冲突：阶段六将不再使用 MediaMP，而是创建 `video-player-backend-mpv` 作为 Android、Windows、Linux 三端统一真实播放后端。

## Why It Matters

`docs/01-initial-project-structure.md` 是项目结构优先级最高的文档。若不更新，阶段六计划和实现会与最高优先级结构文档冲突，后续模块 include、依赖扫描、CI 禁止 import 规则和开发顺序都会产生歧义。

## Options

1. 保留 MediaMP 为默认后端，把 mpv 作为后续候选后端。
2. 将默认真实后端改为 mpv，并保留 `video-player-api` 抽象边界。
3. 同时保留 MediaMP 与 mpv 两个真实后端，让 DI 在阶段六动态选择。

## Decision

采用方案 2。默认真实后端改为 `shared/video-player/video-player-backend-mpv`。MediaMP 的历史默认决策保留在 ADR-0005 中，并由 ADR-0014 标记替代；播放器能力与 Emby DeviceProfile 边界由 ADR-0015 约束；libmpv 原生接入 spike、渲染线程与 license gate 由 ADR-0016 约束；`video-player-api`、`video-player-ui`、`shared/playback`、`shared:data` 和 feature 层仍不依赖任何具体后端。

## Impact

- `docs/01-initial-project-structure.md` 的默认后端、推荐目录树、依赖图、禁止依赖规则、settings include 草案与播放器后端说明需要更新为 mpv。
- `docs/02-development-order.md` 的阶段六与阶段九依赖扫描说明需要更新为 mpv。
- 阶段六计划需要以 `video-player-backend-mpv` 为当前有效实现路径。
- 阶段六如扩展播放器能力或播放协商入参，需要遵循 ADR-0015，不得让 `datasource/emby` 硬编码 mpv 能力。
- 阶段六在公共播放器契约定型前，需要遵循 ADR-0016 完成 libmpv 原生接入 spike、线程模型和 license gate。
- 旧 MediaMP 决策不得静默删除，保留为 ADR-0005 的已废弃历史决策。

## Follow-up Tasks

- [x] 更新 `docs/01-initial-project-structure.md`
- [x] 更新 `docs/02-development-order.md`
- [x] 新增 ADR-0014
- [x] 新增 ADR-0015
- [x] 新增 ADR-0016
- [x] 更新 ADR-0005 状态
- [x] 新增阶段六 mpv 开发计划
- [ ] Stage 9 实现依赖扫描时按 mpv import / native binding 边界落地
