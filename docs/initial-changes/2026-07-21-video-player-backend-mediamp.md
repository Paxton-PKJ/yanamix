# Initial Structure Change Proposal: 新增 video-player-backend-mediamp 模块（MediaMP mpv Render API 后端）

## Problem

`docs/01-initial-project-structure.md` 的播放器聚合模块组当前只列出 `video-player-api` /
`video-player-ui` / `video-player-backend-mpv` / `video-player-backend-fake`。本任务按文档既有预留条款
（「若后续新增 MediaMP 后端，则 MediaMP import 也只能出现在对应 `video-player-backend-mediamp` 模块内」）
落地 MediaMP（`org.openani.mediamp`，mpv Render API）后端，需要把该模块正式纳入结构文档：目录树、
模块职责、依赖方向图、settings include 草案。

## Why It Matters

`docs/01-initial-project-structure.md` 是项目结构优先级最高的文档。新后端模块的依赖边界
（MediaMP import 唯一落点）、与现有 backend-mpv 的并存关系、桌面渲染路径的变化（视频从 `--wid`
child window 迁入主窗口 Compose 画布）都以它为准。不更新将导致新模块缺乏结构约束。

## Options

1. 在 `video-player-backend-mpv` 内并入 MediaMP 路径（同一模块双实现）。
2. 新增 `video-player-backend-mediamp` 模块，与 `video-player-backend-mpv` 并列，经 DI 工厂在应用
   入口切换。

## Decision

采用方案 2（即文档预留条款既定方向）。理由：
- 文档「新增播放器后端的步骤只有一条：新建 `video-player-backend-<name>/` 实现 `MediaPlayer`，
  并在 DI 中替换工厂注入」——方案 2 完全循此路径，api/ui/resolver/session/feature 全部不动。
- 两个后端的 native 依赖体系不同（Paxton-PKJ LGPL libmpv `--wid` vs MediaMP GPL runtime
  Render API），混入同一模块会让依赖与许可边界纠缠。
- 任务要求保留现有 mpv 实现可编译可切换——独立模块天然满足（backend-mpv 零改动）。

## Impact

- `docs/01-initial-project-structure.md`（v1.6）：
  - 目录树 `shared/video-player/` 下新增 `video-player-backend-mediamp/`
  - 模块职责新增条目（MediaMP import 唯一落点、Windows 桌面默认、与 backend-mpv 并存切换）
  - 依赖方向图新增：`shared:video-player:video-player-backend-mediamp -> video-player-api ->
    org.openani.mediamp (Maven Central)`
  - settings include 草案新增 `:shared:video-player:video-player-backend-mediamp`
- `settings.gradle.kts`：新增 include
- `shared/video-player/video-player-api`：新增 `PlayerSurfaceHost.DesktopComposeCanvas` /
  `PlayerRenderPath.ComposeCanvas` 枚举与 desktopMain `DesktopComposeCanvasPlayerSurface`
  （enum 追加，非破坏）
- `datasource/datasource-api` + `shared/data` mapper：镜像新增 enum 值
- `shared/video-player/video-player-ui`：desktop `PlatformPlayerSurfaceContent` 按后端
  renderPaths 分流（ComposeCanvas → 主窗口 Box 叠加；否则既有 `--wid` + Overlay 窗口路径）
- `shared/app-shell` / `shared/feature/player`：`playerVideoSurface`/`videoSurface` 注入参数透传
  （默认 null，零回归）
- `app/desktop`：后端选择装配（`-Dyanamix.player.backend`）、MediaMP runtime 依赖
- 文档：`docs/mediamp-mpv/mediamp-integration.md`（集成说明）

## Follow-up Tasks

- [x] 更新 `docs/01-initial-project-structure.md`（v1.6 + Revision History）
- [x] 更新 `settings.gradle.kts` include 列表
- [x] 创建模块目录与 build.gradle.kts
- [x] 编写 `docs/mediamp-mpv/mediamp-integration.md`
- [x] stage-follow-ups 记录真机长测与多平台接入待办
