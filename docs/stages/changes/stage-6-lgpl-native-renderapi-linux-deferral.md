# Stage 6 Change Proposal: LGPL native artifacts, desktop render API and Linux deferral

## Stage Change Proposal

### Problem

Stage 6 旧计划要求 Android、Windows、Linux 三端都在本阶段提供并测试 mpv 后端，同时 Windows Desktop spike 曾验证 `SwingPanel` + AWT `Canvas` + `--wid`。用户现已明确要求：

- libmpv 必须采用 LGPL 许可产物。
- Windows 使用 `zhongfly/mpv-winbuild` 项目提供的产物。
- Android 使用 `media-kit/libmpv-android-video-build` 项目提供的产物。
- Linux 暂不提供也不做测试。
- Windows 和 Linux 的桌面渲染路径都使用 libmpv render API。

这与 Stage 6 旧的 Linux 完成门禁和 `--wid` 可作为生产路径的假设不一致。

### Why It Matters

native 产物来源、license、桌面渲染路径和平台验证范围会直接影响 `video-player-backend-mpv` 模块结构、构建依赖、发布门禁和阶段验收。如果不先记录变更，后续实现可能把 spike 中的 `--wid` 结论误用为生产路径，或继续把 Linux 未提供误判为 Stage 6 必须修复的阻塞。

### Options

1. 维持旧计划：继续要求 Android、Windows、Linux 三端在 Stage 6 全部提供和测试，并保留 `--wid` 作为 Windows 生产候选路径。
2. 采用用户新要求：Stage 6 native 产物限定 LGPL；Android / Windows 使用指定来源；Linux 暂不提供不测试；Windows / Linux 桌面生产路径统一按 libmpv render API 设计。
3. 拆成两个后端：Windows 保留 `--wid`，Linux 后续 render API，Android 单独 JNI。

### Decision

采用方案 2。用户已在 2026-06-10 明确给出该要求，本 proposal 记录为已确认决策。

Stage 6.4 先落地 mpv 后端模块骨架、产物来源记录和显式 native runtime gate。Stage 6.5 之后再实现 Android native binding 与 Windows render API 绑定。Linux 只保留 render API 方向和后续事项，不作为当前 Stage 6 的提供或测试范围。

### Impact

受影响文档：

- `docs/02-development-order.md`
- `docs/stages/stage-6-mpv-player-backend-plan.md`
- `docs/adr/0018-stage-6-lgpl-native-artifacts-and-renderapi.md`
- `docs/stage-follow-ups.md`

受影响模块：

- 新增 `shared/video-player/video-player-backend-mpv`
- `shared/playback/playback-testing` 的 mpv desktop 测试能力档改为 render API surface
- `shared:data` 中依赖 mpv desktop 测试能力档的断言同步为 render API surface

不改变的边界：

- `video-player-api` 不暴露 mpv native handle、mpv command、property 或 event id。
- `feature/player`、`video-player-ui`、`shared:data` 不依赖 backend-mpv。
- Linux 仍是长期目标平台，但当前 Stage 6 不提供 libmpv runtime，也不做真实播放验证。

### Follow-up Tasks

- [x] 更新 Stage Plan
- [x] 更新开发顺序
- [x] 新增 ADR-0018
- [x] 更新 Stage Follow-ups
- [x] 新建 `video-player-backend-mpv` 5.4 模块骨架
- [ ] Stage 6.5+ 实现 Android native binding
- [ ] Stage 6.5+ 实现 Windows libmpv render API binding
- [ ] 后续阶段恢复 Linux render API native runtime packaging 与真实播放验证
