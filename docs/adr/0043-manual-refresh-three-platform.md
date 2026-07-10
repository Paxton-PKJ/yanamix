# ADR-0043: Stage 8 三平台手动刷新交互（下拉 / 刷新键 / 菜单键 + holder forceRefresh 契约）

## Status

Accepted（v1.1，2026-07-09 修订刷新按钮放置契约，见 Revision History）

Builds on ADR-0041（数据变更总线 + 可见性重读，§5 指定但未落地的手动刷新）、ADR-0032 / ADR-0033（Nav3 分标签 holder 生命周期）、ADR-0038（播放器交互与 overlay 输入模式）。

## Context

ADR-0041 §5 规定「手动刷新（触控下拉、指针刷新键、TV 菜单键）→ `ForceRefresh`，绕过脏标记，无条件重读」，但只给出方向、未落地。当前各内容页面仅有：

- 首次加载（`init{}` / route 懒创建）
- 错误态重试 `retry()`
- 可见性重读 `onVisible()`（ADR-0041，按脏标记）

缺口：用户在 **内容已展示（Content 态）** 时没有主动触发一次重读的入口。三种输入形态（触控 / 指针 / 遥控）交互习惯不同，需要各自的触发方式，但底层刷新语义应统一。

约束依据：

- 触控端（移动）习惯 **下拉刷新**（Material `PullToRefreshBox`）。
- 指针端（桌面）习惯 **F5 刷新键** + 可见的刷新按钮。
- 遥控端（TV）无指针无下拉，习惯 **菜单键（Menu）** + 可聚焦的刷新按钮。
- 输入形态已有既成建模 `LocalInputMode`（`InputMode { Touch, Pointer, Remote }`，见 ADR-0038 输入模式）。
- 刷新失败处理沿用 ADR-0041 §4.5：**保留旧内容 + 仅清 isRefreshing**，不覆盖为 Error、不伪造成功、不注入 logger（经 AskUserQuestion 确认）。

## Decision

### 1. 统一刷新包装组件 `YanamixRefreshablePage`

在 `shared/ui/foundation` 新增 `YanamixRefreshablePage`，按 `LocalInputMode` 分派三平台交互到同一 `onRefresh` 回调：

```kotlin
@Composable
fun YanamixRefreshablePage(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    showOverlayButton: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
)
```

- `InputMode.Touch` → `PullToRefreshBox`（Material3 下拉刷新，`isRefreshing` 驱动指示器）。
- `InputMode.Pointer` → 监听 **F5** 键触发 `onRefresh`；`showOverlayButton` 为真时叠加右上角刷新按钮。
- `InputMode.Remote` → 监听 **Menu** 键触发 `onRefresh`；`showOverlayButton` 为真时叠加右上角可聚焦刷新按钮。
- 三态共用同一 `onRefresh`，语义一致；差异只在触发方式与可见控件。

**刷新按钮放置（v1.1 修订，见 Revision History）**：原 v1.0 契约要求指针 / 遥控态一律叠加**右上角**刷新按钮（私有 `RefreshOverlayButton`）。v1.1 改为**按页放置**——
- 复用组件不再强制右上角叠加：新增 `showOverlayButton: Boolean = true` 开关；页面自定义放置时传 `false` 抑制默认叠加。
- 原私有 `RefreshOverlayButton` 提升为**公开可复用** `YanamixRefreshButton(isRefreshing, onRefresh, modifier)`（进度指示、刷新中禁用、i18n「刷新 / Refresh」标签），供各页在自选位置渲染同一按钮。
- 触控端下拉刷新与三平台按键触发（F5 / Menu）**不变**，仅可见按钮的位置改为按页决定。

### 2. holder `forceRefresh()` 契约（区别于 retry）

各内容 holder 新增 `forceRefresh()`，与 `retry()` 语义分离：

1. 当前为 **Content 态**：置 `isRefreshing = true`，以 `preserveOnError = current` 重读；重读期间保留旧内容不闪 Loading。
2. 当前为 **非 Content 态**（Loading / Error）：退化为整页 `load()`（或既有 `retry()`），可从错误恢复。
3. **成功**：用新数据替换 Content，`isRefreshing` 回落 false。
4. **失败**（ADR-0041 §4.5）：`preserveOnError.copy(isRefreshing = false)`，保留旧内容、仅清刷新标记，不覆盖为 Error、不伪造成功。

缓存端点（Library / LibraryBrowse / MediaList）刷新走 `ForceRefresh` CachePolicy；实时端点（Favorites / AggregateHistory / Details / PersonDetails / Search / AggregateSearch）刷新为无条件 `load()`。

### 3. 接线约定

- 仅包裹 **Content 态的可滚动主体**；不包裹 Loading / Error / Empty，不包裹页头 / 输入框 / 标签栏。
- 每个 Route 将 `holder::forceRefresh` 透传给对应 Screen 的 `onRefresh`。
- 页级 `isRefreshing`（Favorites / AggregateFavorites，多标签共享）与 Content 级 `isRefreshing`（其余单态页面）按各 UiState 既有结构区分。

### 4. 各页刷新按钮放置矩阵（v1.1 修订，见 Revision History）

| 页面 | 触控下拉 | F5 / Menu 触发 | 可见按钮放置 |
|---|---|---|---|
| 媒体库 Library | ✅ | ✅ | Logo 胶囊内右侧「分区胶囊」段（`YanamixRefreshButton`，与 Logo+服务器名段以分隔线分段） |
| 收藏 Favorites | ✅ | ✅ | 页面标题同行右侧（复用 `FavoritesHeader`） |
| 聚合收藏 AggregateFavorites | ✅ | ✅ | 页面标题同行右侧（复用同一 `FavoritesHeader`） |
| 聚合历史 AggregateHistory | ✅ | ✅ | 页面标题同行右侧 |
| 搜索 Search | ❌ | ❌ | 无（搜索为实时输入页，用户提交关键词即重跑，无需独立刷新入口） |
| 聚合搜索 AggregateSearch | ❌ | ❌ | 无（同上） |

- 采用自定义放置的页面（媒体库 / 收藏 / 聚合收藏 / 聚合历史）：`YanamixRefreshablePage(showOverlayButton = false)` 抑制默认右上角叠加，改由页面在上表位置渲染公开的 `YanamixRefreshButton`。
- 搜索 / 聚合搜索：**不再包裹** `YanamixRefreshablePage`，`onRefresh` 不再从 Route 透传到 Screen；holder 侧 `forceRefresh()` 及其单测保留（独立于 UI 的领域逻辑，不随 UI 移除而删除），仅解除 UI 接线。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-09 | v1.1 | 刷新按钮放置由「统一右上角叠加」改为「按页放置」：媒体库放入 Logo 分区胶囊、收藏 / 聚合收藏 / 聚合历史置于标题同行、搜索 / 聚合搜索移除刷新入口；`YanamixRefreshablePage` 新增 `showOverlayButton` 开关，`RefreshOverlayButton` 提升为公开 `YanamixRefreshButton`。触控下拉与 F5 / Menu 按键触发不变。 | 用户要求各页刷新入口贴合各自布局，搜索页无需独立刷新按钮 |

## Consequences

- 三平台用户在内容已展示时都有一致语义的主动刷新入口，交互方式各自贴合形态。
- 刷新与错误重试、可见性重读三条路径职责清晰、互不干扰。
- 刷新失败不破坏已展示内容，符合 ADR-0041 §4.5 与 AGENTS.md「禁止伪造成功 / 静默兜底」。
- feature 层只依赖 foundation 的 `YanamixRefreshablePage` 与自身 holder，不新增跨层耦合。
- 新增 `isRefreshing` 字段对既有成功 / 失败 / 加载分支语义无侵入。

## Alternatives Considered

1. **仅移动端下拉刷新，桌面 / TV 不提供手动刷新**：违反 ADR-0041 §5「三平台手动刷新」的既定范围，桌面 / TV 用户无主动重读入口；放弃。
2. **复用 `retry()` 承载手动刷新**：`retry()` 语义是「错误态重新加载」，会在 Content 态先闪 Loading、失败落 Error，破坏已展示内容与乐观状态；与「保留旧内容」诉求冲突；放弃，单列 `forceRefresh()`。
3. **各页面各自实现下拉 / 按键监听**：交互分派逻辑重复且易漂移；放弃，收敛到 `YanamixRefreshablePage` 单一入口。
4. **刷新失败覆盖为 Error 态**：会丢弃用户正在看的内容，且 AskUserQuestion 已确认「保留旧内容 + 静默」；放弃。
