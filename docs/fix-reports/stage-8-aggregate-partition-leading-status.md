# Stage 8 Fix Report：聚合分区加载与重试状态前置

## Problem

- 聚合搜索、收藏、历史的服务器分区标题均先显示服务器名称，再显示 Loading 加载圈。
- Degraded 的重试按钮位于标题行下方的错误信息行末尾，单服务器状态与操作入口不够醒目。

## Root Cause

三个 feature 各自拥有私有 `ServerPartitionSection`，标题行布局最初按“名称 → 状态”编写；逐服务器加载与退避重试已完成，但 UI 没有同步采用“状态控件 → 服务器名称”的信息顺序。

## Decision

见 Stage 8 Plan v1.215。v1.214 新建独立固定槽组件的方案已废弃 / Superseded：

- 三页直接复用既有 `YanamixRefreshButton`，不保留平行加载/重试组件；
- Loading 使用按钮 refreshing 态；Success、Degraded 等所有请求终态显示 Refresh 重试图标；
- 按钮内部内容 fade in/out，切换不推动服务器名称；
- 标题 Row 使用 `Arrangement.Start`，不增加额外 item spacing，按钮可见边界与标题实测间距为 4.dp；
- 重试入口只显示图标，复用现有本地化“重试”作为无障碍描述；
- Degraded 错误文本继续位于标题行下方；
- 不修改请求、退避重试、generation/token、旧 items、rail、分区排序或导航。

## Added Limit

无。本任务不新增超时、动画时长、长度/条数/重试上限、截断、降级或回退逻辑。

## Implementation

- `YanamixRefreshButton` 增加可选 `contentDescription` 参数并在既有按钮内部用 Compose fade in/out 切换刷新图标与加载圈；默认参数保留其他页面的本地化“刷新”语义与既有调用兼容。
- `AggregateSearchRoute.kt`、`AggregateFavoritesRoute.kt`、`AggregateHistoryRoute.kt` 的生产 `ServerPartitionSection` 统一把 `status == Loading` 投影为 `isRefreshing`；所有非 Loading 状态均进入可重试终态。
- 重试图标复用现有本地化文案和 `onRetry`；Degraded 错误文本与错误色不变。
- 三个生产 `Aggregate*Screen` 改为 `internal`，仅作为同模块 Desktop Compose 测试入口；v1.214 新增的平行组件文件已删除。
- 三个 feature 增加 Compose Desktop UI test 依赖，并分别通过生产 Screen 构造 Loading、Degraded、Success 分区。

## Validation

- `:shared:feature:search:desktopTest :shared:feature:favorites:desktopTest :shared:feature:aggregate-history:desktopTest --rerun-tasks`：`BUILD SUCCESSFUL`；测试断言页面刷新按钮位于服务器名称左侧、Loading 按钮禁用、Success/Degraded 按钮启用且可重试、无文字重试节点、三种状态标题 x 坐标一致、按钮可见边界到标题为 4.dp、错误文本位于标题下方、回调目标 server id 正确，并完成真实页面离屏截图捕获。搜索页手动时钟测试额外断言 Loading→Success 中间帧保留退出加载圈，标题位置不变。
- `:shared:feature:search:check :shared:feature:favorites:check :shared:feature:aggregate-history:check`：通过。
- 三个 feature 的 `compileAndroidMain`：通过。
- `:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin`：与 foundation / 三个 feature 完整 `check` 同批 `BUILD SUCCESSFUL`（300 actionable tasks）。
- `git diff --check`：通过；仅有 Git 的 LF→CRLF 工作树提示。

## Risks

- 自动化覆盖真实 Desktop 页面测量链，但未替代 Android 窄屏与 TV DPAD 的运行时视觉/焦点复验；后续项已记录到 `docs/stage-follow-ups.md`。
- `YanamixRefreshButton` 是多个页面共享组件；后续修改其默认尺寸、图标或文案必须复核所有调用方。聚合页只通过兼容参数覆盖无障碍描述，不得把 `PartitionStatus` 或请求所有权下沉到 foundation。
