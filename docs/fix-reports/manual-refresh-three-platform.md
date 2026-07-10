# Manual Refresh Three-Platform Fix Report

## Problem

ADR-0041 §5 只声明了「手动刷新（触控下拉 / 指针刷新键 / TV 菜单键）走 `ForceRefresh`」，但未落地：各内容页面没有任何手动刷新入口。三平台（桌面 / 移动 / TV）用户在页面陈旧、或想主动拉取服务器最新数据时，只能依赖 ADR-0041 的「可见性重读」被动机制，缺一个显式的、跨输入模式一致的刷新动作。

涉及页面：媒体库（Library）、媒体库浏览（LibraryBrowser）、媒体列表（MediaList）、搜索（Search）、聚合搜索（AggregateSearch）、详情（Details）、人物详情（PersonDetails）、收藏（Favorites）、聚合收藏（AggregateFavorites）、聚合历史（AggregateHistory）。

## Root Cause

`retry()` 只服务错误态恢复，不能在 Content 态下重读；ADR-0041 的 `onVisible()` 绑定可见性边界、且实时端点仅在「已置脏」时才重读，无法覆盖「用户主动要求刷新当前页」的语义。三者是正交的三条触发路径，手动刷新此前是缺失的那一条。

## Fix

新增 ADR-0043，定义三平台手动刷新交互与 holder `forceRefresh()` 契约：

- **交互层（`YanamixRefreshablePage`，`shared/ui/foundation`）**：按 `LocalInputMode` 分派——`Touch` → `PullToRefreshBox` 下拉刷新；`Pointer` → F5 键；`Remote` → 菜单键；`Pointer` / `Remote` 另在右上角提供 `RefreshOverlayButton`。仅包裹 Content 态可滚动主体，不包裹 Loading / Error / Empty，不包裹页眉 / 输入框 / Tab。
- **holder 层 `forceRefresh()`**：与 `retry()` 区分。Content 态下置 `isRefreshing = true` 并以 `preserveOnError = current` 重读——重读期间保留现有内容不闪 Loading；非 Content 态（Loading / Error）退化为整页 `load()` / `retry()`。
- **失败语义（沿用 ADR-0041 §4.5）**：重读失败时以 `preserveOnError.copy(isRefreshing = false)` 保留旧内容、仅清刷新标记，**不覆盖为 Error 态、不伪造成功、不注入 logger**。
- **端点策略**：缓存端点（Library / LibraryBrowse / MediaList）刷新走 `ForceRefresh` CachePolicy；实时端点（Favorites / AggregateHistory / Details / PersonDetails / Search / AggregateSearch）无条件 `load()`。
- **页面级 vs Content 级 `isRefreshing`**：Favorites / AggregateFavorites 的刷新标记在页面级 UiState（跨 tab 生效）；Search / AggregateSearch / Details / PersonDetails / AggregateHistory 的在 Content 态内。

各 Route 将 `holder::forceRefresh` 接线到对应 Screen 的 `onRefresh`。

## Added Constraint

无新增无依据的超时 / 长度上限 / 条数上限 / 重试上限 / 截断 / 静默降级 / 兜底回退。失败路径显式保留旧数据（ADR-0041 §4.5），不吞异常、不伪造成功。新增用户可见文本（刷新按钮无障碍标签等）经 `localizedAppText` / `AppDisplayLanguage` 分支提供，为多语言解锁预留唯一入口。

## Verification

- 桌面编译：`:shared:feature:{search,details,person-details,favorites,aggregate-history,library,library-browser}:compileKotlinDesktop` — BUILD SUCCESSFUL。
- Android 编译：同上 7 个模块 `:compileAndroidMain` — BUILD SUCCESSFUL。
- holder 单元测试覆盖 `forceRefresh` 生命周期：重读期间置 `isRefreshing`、保留 Content 不闪 Loading、成功后清标记；失败保留旧内容仅清 `isRefreshing`（ADR-0041 §4.5）；非 Content 态退化整页 load 可从 Error 恢复。

## v1.1 修订（2026-07-09）：刷新按钮按页放置 + 搜索页移除刷新

### 背景

用户追加要求：「媒体库页面的刷新按钮移动到 logo 胶囊内部右侧，做成分区胶囊；收藏、聚合历史页面刷新按钮和页面标题同行；搜索页面不需要刷新按钮。」原 v1.0 契约（ADR-0043 §1）对指针 / 遥控态一律在**右上角**叠加统一 `RefreshOverlayButton`，与上述按页放置诉求冲突（中变更，见 ADR-0043 v1.1 Revision History）。

### 改动

- **`YanamixRefreshablePage`（`shared/ui/foundation`）**：新增 `showOverlayButton: Boolean = true` 开关——页面自定义放置时传 `false` 抑制默认右上角叠加；触控下拉与三平台按键触发（F5 / Menu）不变。原私有 `RefreshOverlayButton` 提升为公开可复用 `YanamixRefreshButton(isRefreshing, onRefresh, modifier)`（进度指示 / 刷新中禁用 / i18n「刷新 / Refresh」标签），供各页在自选位置渲染同一按钮。
- **媒体库（Library）**：刷新按钮并入 logo 胶囊右侧，做成分区胶囊——左段（logo + 服务器名，点击开分类管理）与右段（刷新按钮）以竖分隔线分区。`YanamixRefreshablePage` 传 `showOverlayButton = false`。
- **收藏 / 聚合收藏（Favorites / AggregateFavorites）**：共享的 `FavoritesHeader` 标题行改为 `Row`，标题 `weight(1f)` 占位、右侧 `YanamixRefreshButton`。两页共用一处编辑。
- **聚合历史（AggregateHistory）**：标题由独立 `Text` 改为标题 + 刷新按钮同行 `Row`。
- **搜索 / 聚合搜索（Search / AggregateSearch）**：按需求移除刷新入口——拆掉 `YanamixRefreshablePage` 包裹与 `onRefresh` 线路（Route → Screen）。holder 的 `forceRefresh()` 及其单元测试**保留**（独立测试的领域逻辑，非 UI 耦合，不删），仅解除 UI 接线。

### 验证

- 桌面编译：`:shared:ui:foundation:compileKotlinDesktop`、`:shared:feature:{library,favorites,aggregate-history,search}:compileKotlinDesktop` — BUILD SUCCESSFUL（46s）。
- 单元测试：`:shared:feature:search:desktopTest` — BUILD SUCCESSFUL（搜索 / 聚合搜索 `forceRefresh` 用例全绿，holder 逻辑未变）。

### 约束守恒

未新增无依据的超时 / 上限 / 重试 / 截断 / 静默回退；未删除任何独立测试的领域逻辑；新增 `YanamixRefreshButton` 无障碍文案经 `localizedAppText` / `AppDisplayLanguage` 分支提供。
