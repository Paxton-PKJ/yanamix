# Initial Structure Change Proposal: 新增 shared/danmaku/ 聚合模块组

## Problem

`docs/01-initial-project-structure.md` 当前不包含弹幕系统相关的模块定义。弹幕系统作为新增子系统需要在初始结构文档中注册模块组，以确保后续开发遵循统一的依赖方向和模块边界。

## Why It Matters

`docs/01-initial-project-structure.md` 是项目结构优先级最高的文档。弹幕模块的依赖方向、禁止条款和 settings.gradle.kts include 列表都以它为准。不更新将导致弹幕开发缺乏结构约束。

## Options

1. 将弹幕逻辑散落在现有模块中（data、feature/player、video-player-ui）。
2. 新增 `shared/danmaku/` 聚合模块组，与 `shared/video-player`、`shared/playback` 同风格。
3. 将弹幕作为 `shared/feature/danmaku` feature 模块。

## Decision

采用方案 2。新增 `shared/danmaku/` 聚合模块组，包含 `danmaku-api`、`danmaku-ui`、`danmaku-source-dandanplay`、`danmaku-testing` 四个子模块。编排归 `shared:data`，渲染归 `shared:feature:player` 挂载。

理由：
- 弹幕是跨 feature 的基础能力（未来可能不只 player 使用），不适合作为 feature
- 散落在现有模块会模糊边界、违反现有禁止条款
- 聚合模块组风格已有成功先例（video-player、playback）

## Impact

- `docs/01-initial-project-structure.md`：推荐目录树新增 `shared/danmaku/` 及四个子模块；依赖方向图新增弹幕相关边；禁止条款新增弹幕模块约束；settings include 草案新增四个模块
- `settings.gradle.kts`：新增四个 danmaku 模块 include
- `shared:data`：后续新增对 `danmaku-api` 的依赖（D2 阶段）
- `shared:feature:player`：后续新增对 `danmaku-ui` 和 `danmaku-api` 的依赖（D4 阶段）

## Follow-up Tasks

- [x] 新增 ADR-0030（许可证边界）
- [x] 新增 ADR-0031（编排归属与依赖方向）
- [x] 更新 `docs/01-initial-project-structure.md`
- [x] 更新 `settings.gradle.kts` include 列表
- [x] 创建空模块目录与 build.gradle.kts
