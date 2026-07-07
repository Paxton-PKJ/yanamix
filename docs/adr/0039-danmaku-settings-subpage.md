# ADR-0039：弹幕设置从主设置页剥离为独立子页

- 状态：Accepted
- 日期：2026-07-07
- 关联：[[0031-danmaku-orchestration-and-dependency]] · [[0035-danmaku-font-switching-and-bold]] · [[0038-player-interaction-and-overlay-options]]
- 变更类型：中变更（影响设置页页面职责、模块状态边界、导航流程；不推翻既有架构、不跨多个 Stage）

## Context

弹幕相关设置（弹幕源管理、关键词黑名单、字体导入/选择/粗体、dandanplay 凭证）此前**内联**在主设置页 `SettingsScreen` 底部，经 `DanmakuSettingsSection` 渲染，状态与逻辑全部塞在 `SettingsStateHolder` / `SettingsUiState.Content` 里。这带来两个问题：

1. **主设置页职责臃肿**：外观、语言、缓存、诊断、交互、弹幕全挤在一页，`SettingsStateHolder` 同时依赖 `DanmakuSettingsRepository` / `DanmakuFontStore` / `TokenStore`，与外观/语言/缓存职责耦合。
2. **与既有子页模式不一致**：外观（ADR-0031）、交互与界面选项（ADR-0038）都已抽为独立路由子页（各有自己的 StateHolder，经摘要入口行 push 进入），唯独弹幕仍内联。

本次将弹幕设置**统合进独立子页**并优化其布局，与外观/交互子页对齐。

## Decision

### 1. 新增独立路由 `AppRoute.DanmakuSettings`

`data object DanmakuSettings : AppRoute`，从主设置页「弹幕」摘要入口行 push 进入，返回回到设置页。返回标签复用 `strings.backToSettings`（与交互子页一致）。子页在 `App.kt` 以 `entry<AppRoute.DanmakuSettings>` 登记，Holder 经 `nav.entryHolder` 按需创建、退栈销毁（与外观/交互子页同生命周期）。

### 2. 状态职责剥离到 `DanmakuSettingsStateHolder`

新增 `DanmakuSettingsStateHolder` + `DanmakuSettingsUiState`，从 `SettingsStateHolder` / `SettingsUiState.Content` 迁出弹幕域全部字段与方法：

- 弹幕源：`toggleSource` / `deleteSource` / `addSource`
- 关键词黑名单：`addBlocklistEntry` / `removeBlocklistEntry` / `toggleBlocklistEntry`
- 字体（ADR-0035）：`importFont` / `deleteFont` / `selectFont` / `toggleBold` / `clearFontError`
- dandanplay 凭证：`saveDandanplayCredentials` 及 `DANDANPLAY_TOKEN_KEY_*` 常量、`preferredFontLanguageId` 映射

`SettingsStateHolder` 随之移除 `DanmakuSettingsRepository` / `DanmakuFontStore` / `TokenStore` 三项依赖，只保留外观/语言/缓存/诊断。新 Holder 沿用一次性 `get` + 乐观更新 + 写盘回滚 + read-merge-write 的既有约定，**行为与拆分前完全等价**（未改持久化时序语义，未改 `DanmakuConfig` 合并口径）。

### 3. 布局优化：三小节 + 共享 `SectionHeader`

弹幕子页 `DanmakuSettingsScreen` 整页 `verticalScroll`，三个小节（弹幕源 / 屏蔽关键词 / 字体）以 `ui.foundation` 的共享 `SectionHeader` 分隔；字体小节内部理顺为「字体选择器 → 已导入列表 → 导入按钮 → 粗体开关」。交互子页 `PlayerInteractionSettingsScreen` 的私有 `InteractionSectionHeader` 保持不动（不扩大本次改动范围），视觉上两者已足够接近。

## Consequences

- 主设置页与 `SettingsStateHolder` 聚焦为外观/语言/缓存/诊断，弹幕域自成一页、依赖直达 repository。
- 「弹幕」入口行摘要为静态文案「弹幕源、屏蔽关键词与字体」（不订阅弹幕数据，与剥离目标一致）。
- 原 `DanmakuSettingsSection.kt` 删除，其行/对话框组件迁入 `DanmakuSettingsScreen.kt`。
- 字体/粗体仍与播放器内面板共用同一 `DanmakuConfig`，双向经 `DanmakuSettingsRepository.setConfig` 持久化，互为一致（不受本次剥离影响）。

## Alternatives Considered

- **仅搬 UI、状态留在 `SettingsStateHolder`（改动最小）**：否决。无法达成职责剥离目标，`SettingsStateHolder` 仍背负弹幕依赖，与外观/交互子页架构不一致。
- **新 Holder 改用 `observeX()` 响应式流**：否决。现有弹幕逻辑（乐观更新 / 写盘回滚 / read-merge-write）围绕一次性 `get` 写成，改 observe 会改变时序语义，属无谓风险；本次边界是「行为不变 + 布局优化」。
