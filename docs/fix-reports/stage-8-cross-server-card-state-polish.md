# Stage 8 Fix Report：跨服务器卡片状态排序与过渡优化

## Problem

- 详情 rail 只把明确未找到卡后置，Loading 与 Degraded 仍可能夹在成功匹配卡之间，状态更新后卡片位置缺少类型层级。
- 单服务器从 Loading 进入匹配、未找到或失败时直接替换整张卡片；重试返回 Loading 也会硬切。
- Loading 状态把服务器名、加载圈和提示作为整组居中，检测提示层级不清晰。
- 自动优选仍使用星星图标，不符合最新视觉要求。

## Root Cause

`stableMoveNotFoundToEnd()` 只识别 `Success + empty`，没有把 UI 的四种实际卡片相位建模为稳定分组。`CrossServerPartitionCard` 直接在匹配卡与状态卡两个分支间切换，LazyRow item 根节点也没有 placement animation。

## Decision

见 ADR-0042 v1.22 与 Stage 8 Plan v1.211：

- 排序固定为 Match → Loading → Degraded → NotFound，同组内保持服务器原始顺序；
- 卡片以 server id 为稳定 key，跨组使用既有 `Modifier.animateItem()`；
- 同一服务器卡片保持固定尺寸，Loading 往返终态使用详情页既有 fade in/out；
- 状态卡统一为顶部服务器名 + 下方状态主体，Loading 圈和提示位于中下部；
- 自动优选 marker 使用大拇指，推荐算法与纯展示边界不变。

## Added Limit

无。本任务不新增超时、动画时长常量、条数/重试上限、截断、降级或回退逻辑；placement 与 crossfade 使用 Compose/详情页既有默认规格。

## Implementation

- `DetailsUiState` 增加唯一 `CrossServerCardState` 投影和 `stableOrderByCrossServerCardState()`；按 enum 顺序稳定筛选，Degraded 保留旧 items 时仍归失败组。
- `CrossServerPartitionCard` 以固定海报尺寸 Box 承载 `AnimatedContent`，只按四相位 content key 触发详情页既有 fade in/out。
- LazyRow 继续使用 server id key，并在 item 根节点复用 `Modifier.animateItem()` 处理跨组换位。
- 状态卡统一为顶部服务器名 + 下方剩余区域中的状态主体；Loading 直接显示 28dp 加载圈和既有本地化提示。
- 推荐 marker 改用 details 已有 Material Icons Extended 中的 `ThumbUp`，未新增依赖或用户可见文本。
- details 增加 desktop Compose UI test 依赖，使用真实 `DetailsScreen` 生产入口验证加载提示位于服务器名下方并完成离屏截图捕获。

## Validation

- 红灯：新增排序测试在实现前因 `stableOrderByCrossServerCardState` 缺失而编译失败，确认测试约束新行为。
- `:shared:feature:details:desktopTest --rerun-tasks`：通过，含排序回归与生产 DetailsScreen 离屏布局/截图测试（67 tasks）。
- `:shared:feature:details:check`：通过（68 tasks）。
- `:app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：通过（280 tasks）。
- 静态核对：`DetailsStateHolder`、data、retry helper 无 diff；`PendingWhenVisible`、onMatchClick、播放目标与选轨代码未改变。
- `git diff --check`：通过，仅有 Git LF→CRLF 工作树提示。

## Risks

- 内容过渡与位置过渡同时发生时必须保持固定卡片尺寸和稳定 server key，避免 rail 重测量抖动。
- Degraded 可能在刷新失败时保留旧 items；UI 仍必须按状态归入 Degraded，不能因 items 非空伪装为 Match。
- 本任务不改变重试所有权与 generation/token 竞态门禁。
- 自动化已覆盖生产页面离屏布局；真实 Android/TV 的窄屏触控、DPAD 焦点与动画观感仍沿用 `docs/stage-follow-ups.md` 既有跨服海报卡设备复验事项。
