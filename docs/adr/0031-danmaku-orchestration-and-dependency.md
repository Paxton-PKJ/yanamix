# ADR-0031：弹幕编排归属与依赖方向

- 状态：Accepted
- 日期：2026-06-29
- 关联：ADR-0030、`docs/01-initial-project-structure.md`、`docs/stages/stage-danmaku-plan.md`

## Context

弹幕系统作为新增子系统，需要确定：
1. 模块如何划分和命名
2. 编排逻辑（UseCase）放在哪一层
3. `feature/player` 如何接入弹幕渲染
4. 依赖方向是否符合现有架构约束

现有架构中，`shared:data` 负责跨 datasource 的编排（如 `PlaybackUseCase`），feature 层只依赖 `shared:data` 和 UI 模块。弹幕系统应遵循相同模式。

## Decision

### 模块划分

新增 `shared/danmaku/` 聚合模块组（与 `shared/video-player`、`shared/playback` 同风格），包含：

| 模块 | 职责 | 禁止依赖 |
|---|---|---|
| `danmaku-api` | 领域模型 + 抽象接口（Danmaku, DanmakuProvider, DanmakuSession, DanmakuMatcher, DanmakuConfig, DanmakuRichText） | HTTP, Compose, 具体弹幕源 |
| `danmaku-ui` | 纯 Compose 渲染引擎（DanmakuHost, DanmakuHostState, 轨道系统） | data 层, 具体弹幕源, HTTP |
| `danmaku-source-dandanplay` | 弹弹play v2 provider 实现（Ktor client, 签名, DTO） | Compose, 其他弹幕源 |
| `danmaku-testing` | Fake provider, fixtures, 测试辅助 | Compose, HTTP, 具体弹幕源 |

### 编排归属

- `DanmakuUseCase`（取详情 → 扇出 provider → 合并 → 过滤）→ **`shared:data`**
  - 与 `PlaybackUseCase` 同位，遵循现有编排模式
  - 通过 DI 注入具体 provider 实现
- `DanmakuSettingsRepository`（源列表 + 配置 + 黑名单 + 绑定）→ **`shared:data`**
  - 仿 `RealTrackSelectionRepository` 列表型 JSON 持久化

### 依赖方向

```text
shared:data
  -> shared:danmaku:danmaku-api            # 用抽象编排
  -> (DI 注入) shared:danmaku:danmaku-source-dandanplay

shared:feature:player
  -> shared:data                           # 取 DanmakuUseCase（已有依赖）
  -> shared:danmaku:danmaku-ui             # 渲染 DanmakuHost（新增）
  -> shared:danmaku:danmaku-api            # 读取 DanmakuConfig 类型（新增）

shared:danmaku:danmaku-ui
  -> shared:danmaku:danmaku-api
  -> shared:ui:foundation
  -> shared:ui:adaptive

shared:danmaku:danmaku-source-dandanplay
  -> shared:danmaku:danmaku-api
  -> shared:platform:api                   # HTTP/安全存储抽象

shared:danmaku:danmaku-testing
  -> shared:danmaku:danmaku-api
```

### 新增允许项

- `shared:feature:player` 新增对 `shared:danmaku:danmaku-ui` 和 `shared:danmaku:danmaku-api` 的依赖
  - 目的：在播放页挂载 `DanmakuHost` composable 并读取配置类型
  - 这不违反现有禁止条款（feature 不依赖具体 datasource/backend，弹幕 UI 是独立渲染层）
- `shared:data` 新增对 `shared:danmaku:danmaku-api` 的依赖
  - 目的：编排弹幕 UseCase
  - 遵循 data 层已有模式（data -> playback-resolver, data -> video-player-api）

### 禁止条款（新增）

- `shared:danmaku:danmaku-api` 禁止依赖 Ktor、Compose、具体弹幕源、shared:data
- `shared:danmaku:danmaku-ui` 禁止依赖 shared:data、具体弹幕源、HTTP
- `shared:danmaku:danmaku-source-dandanplay` 禁止依赖 Compose、其他弹幕源模块
- 除 `shared:danmaku:danmaku-source-dandanplay` 外，任何模块禁止包含弹弹play 协议 DTO 或签名逻辑

### 子模块命名

遵循项目约定：子模块名保留父前缀（`danmaku-api`、`danmaku-ui`），因为裸名（`api`、`ui`）脱离上下文会丢含义。

## Consequences

正面：
- 弹幕系统遵循现有分层架构，feature 层只通过 data 获取弹幕数据，通过 danmaku-ui 渲染
- 新增弹幕源只需在 `shared/danmaku/` 下新建 `danmaku-source-<name>/`，不改 feature 或 data
- danmaku-api 纯抽象，可独立测试匹配算法和时序逻辑
- danmaku-ui 不依赖数据层，可独立 Preview 和性能调优

负面：
- `feature/player` 新增两个直接依赖（danmaku-ui + danmaku-api），增加了该模块的依赖数量
- 需要在 DI 中注册弹幕相关 module

## 否决的替代方案

1. **弹幕渲染放入 `video-player-ui`**：video-player-ui 的职责是播放控件，弹幕是独立功能层；混入会违反 video-player-ui 的「禁止依赖 datasource 或 playback」约束。否决。
2. **DanmakuUseCase 放入 danmaku-api**：编排需要注入具体 provider 和访问设置存储，放入 api 层会引入不必要依赖。否决。
3. **feature/player 通过 shared:data 间接获取 DanmakuHostState**：data 层不应承载 Compose 状态对象，会破坏 data 层的平台无关性。否决。
