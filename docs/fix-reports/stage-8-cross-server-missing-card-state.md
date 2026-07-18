# Stage 8 Fix Report：跨服务器缺集状态与统一终态卡片

## Problem

- series 已判同但目标服务器缺少当前集时仍留在 Match 组，并显示“暂无对应剧集”。
- 明确未找到整部剧的文案未表达“服务器未收录”。
- 匹配卡已有真实 frameRate 数据但未展示。
- Missing、Degraded、NotFound 的图标、提示与重试入口不统一；仅 Degraded 可手动重试。

## Root Cause

`CrossServerCardState` 只读取 `PartitionStatus`，无法感知 episode evaluation 的 Checking / MissingEpisode / 其他 Unavailable / Failed。`CrossServerStatusCard` 也按 partition 三分支分别渲染文本按钮，未形成统一终态骨架。帧率已在 `EpisodeQualitySummary` 中存在，但 presentation 只投影 Resolution / Video / Audio。

## Decision

见 ADR-0042 v1.23 与 Stage 8 Plan v1.212：

- 展示状态同时读取 partition 与 episode evaluation，排序为 Match → Loading → Missing → Degraded → NotFound；
- 当前服务器 partition 成功命中时保持 Match；其他服务器 Checking 为 Loading、MissingEpisode 为 Missing、其他不可用/评估失败为 Degraded；
- Missing/Degraded/NotFound 统一使用状态图标、同位置提示文本与底部重试图标按钮；Loading 无手动重试；
- Missing 与 NotFound 复用既有单服务器显式重试，不获得自动重试资格；
- 匹配卡增加真实帧率行，缺失时整行省略。

## Added Limit

无。本任务不新增超时、自动重试次数/预算、条数/并发上限、截断、静默降级或回退逻辑。帧率格式只复用既有“整数去 `.0`、非整数保留原值”的展示规则，不四舍五入。

## Implementation

- `DetailsUiState` 的单一卡片状态投影增加 Missing，并按 evaluation candidate availability 归类；`orderedPartitions` 消费同一投影。
- `CrossServerPartitionCard` 的 `AnimatedContent` 直接以展示状态为 target，使同一 partition 的 evaluation Checking/Missing/Degraded/Match 变化也触发既有 fade。
- 状态卡保留固定海报尺寸和服务器身份；终态用两个等权内容区域固定图标与提示区域，重试图标按钮位于底部操作行。
- `CrossServerCardPresentation` 新增 FrameRate 行和中英文标签；复用 details 已有 `formatNumber`。
- 手动重试生产逻辑未改：目标先置 Loading 会暂时退出 successMatches，成功返回后重新加入，从而按既有规则重跑当前集 evaluation；新增 Missing/NotFound 回归测试锁定该行为。

## Validation

- `:shared:feature:details:allTests --rerun-tasks`：BUILD SUCCESSFUL，50 tests 全绿。
- common tests：覆盖五类稳定排序、Checking/Missing/Degraded evaluation 投影、Missing/NotFound 手动重试后重新 evaluation、帧率整数/非整数与缺失省略、新文案。
- desktop production-page tests：真实 `DetailsScreen` 验证 Loading 无重试、三终态各一个底部重试按钮、统一底部操作行、提示位于操作行上方、evaluation Failed 显式渲染 Degraded 而不崩溃，并完成离屏截图捕获。

## Risks

- 固定海报尺寸内新增第四媒体信息行会提高信息密度；自动化已覆盖 production DetailsScreen 离屏渲染，真实 Android/TV 视觉与焦点继续纳入现有 Stage 8 设备复验事项。
- Degraded 刷新态可能保留旧 match items；partition Degraded 仍优先归 Degraded，不会被 evaluation 伪装为 Match。
- Missing/NotFound 的手动重试会重新执行该服务器判同和当前集 evaluation，但不会改变自动 RetrySpec、其他服务器分区、播放目标或推荐算法。
