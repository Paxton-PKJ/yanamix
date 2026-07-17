# Stage 8 Fix Report：聚合媒体分服务器渐进加载与重试

## Problem

- 聚合搜索、收藏、历史虽然使用 `ServerPartitioned<T>`，但 data 层 `awaitAll()` 导致页面必须等待最后一台服务器才退出整页 Loading。
- 详情判同在全部服务器完成前显示整行 Loading，且单服务器请求失败与成功未匹配都被压成“没有卡片”。
- 跨服卡片从服务器 Loading 进入匹配完成后，Primary 海报没有显式选择“可见时异步完成必过渡”的策略。

## Root Cause

聚合 domain 已具备分区状态，但 use-case 返回的是一次性终值而非渐进更新；feature StateHolder 也缺少 per-server Job/generation 与 retry ownership。详情判同的 `MediaMatch?` 最佳努力路径丢失了失败原因。

## Decision

见 ADR-0042 v1.21 与 Stage 8 Plan v1.210：

- data 层先发服务器骨架，再逐服务器发更新；
- feature 按 server id reducer 合并并执行 latest-wins；
- `ExternalFailure` 复用既有 RetrySpec，耗尽后显式错误和手动单服务器重试；
- 详情明确未匹配卡保留并移至 rail 末尾；
- 跨服 Primary 海报复用 `PendingWhenVisible` 与统一图片动画常量。

## Added Limit

- **触发条件**：单服务器内容读取返回 `DomainError.ExternalFailure`。
- **限制**：复用 `RetrySpec` 的连续失败预算（初始 2 秒、指数增长、最大 30 秒、失败计数达到 3 后停止）。
- **目的**：覆盖用户正在浏览期间的瞬时网络抖动或临时服务端故障，同时避免永久请求占用。
- **影响范围**：聚合搜索、收藏、历史和详情判同的服务器级读取；正常首次成功路径不变。
- **叠加风险**：Emby safe GET transport 已有三次总尝试（2s/4s），UI 内容级预算可能产生多轮 transport 尝试；通过服务器级 Loading/Degraded、请求计数测试与取消测试保持可观测。
- **调整入口**：统一由既有 `RetrySpec` 管理，不在聚合模块复制参数。

## Implementation

- `shared/domain`：为 `ServerPartitioned<T>` 增加按 server id 替换分区的纯 reducer，未知服务器不追加，持久化顺序不变。
- `shared/data`：新增 `ServerPartitionUpdate.Initialized/Updated`；`fanOutByServer` 改为 skeleton-first Flow；聚合内容与详情判同均提供单服务器读取方法。
- `shared/ui/foundation`：新增 `retryContentLoad` 与集中式 `hasRetryableContentFailure`，统一复用 `RetrySpec`。
- 聚合搜索、收藏、历史：StateHolder 增加 main Job、generation、per-server retry Job；收到 Initialized 即进入 Content；分区独立 Loading/Success/Degraded，Degraded 提供本地化重试按钮。
- Details：`CrossServerMatchState.Ready` 持有完整分区快照；单卡渲染 Loading/Match/NotFound/Degraded；成功空结果稳定移至 rail 末尾；仅成功匹配进入既有 episode evaluation。
- 四个 StateHolder 的同服务器 retry 另有单调 partition token；旧任务即使忽略取消并晚完成，也不能覆盖新 retry 或删除新 Job 句柄。
- 跨服匹配卡 Primary 背景使用 `ImageTransitionPolicy.PendingWhenVisible`；AsyncMediaImage 的同步 memory-cache 快路径仍直接显示，不重复动画。
- force refresh 保留旧 items；服务器骨架建立后清除页级 refreshing，未完成请求继续由各分区局部加载态表达；刷新中重复触发为 no-op。

## Validation

- `:shared:domain:desktopTest`：分区替换、顺序保持、未知服务器忽略。
- `:shared:data:desktopTest`：Initialized 先发、乱序完成、单服失败隔离、collector 取消、详情强弱键错误/未匹配语义。
- `:shared:ui:foundation:desktopTest`：RetrySpec 退避、确定性错误、预算耗尽、ExternalFailure 资格矩阵。
- `:shared:feature:search:desktopTest`：骨架立即 Content、单分区渐进完成、刷新保留与重复刷新 no-op。
- `:shared:feature:favorites:desktopTest`：tab latest-wins、刷新保留与重复刷新 no-op。
- `:shared:feature:aggregate-history:desktopTest`：单服 ExternalFailure 自动重试且不阻塞成功分区、刷新语义。
- cancellation-resistant retry：旧手动重试被新重试替换后晚完成，最终仍保持新成功结果且调用目标始终为同一服务器。
- `:shared:feature:details:desktopTest`：自动单服重试、未匹配稳定后置、episode evaluation 只改展示状态、刷新语义。
- `:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin`：通过。
- `git diff --check`：通过；仅 Git 的 LF→CRLF 工作树提示，无空白错误。

## Risks

- 跨服单集质量评估仍是现有下游阶段；本任务不修改其质量选择、排名和播放安全边界。
- Emby safe GET transport 的三次总尝试会与本任务 UI 内容级 RetrySpec 叠加；持续瞬时故障时单个服务器可能产生多轮 transport 请求，但只影响该服务器并可由 Loading/Degraded 状态观测。
- 本轮完成 Android/TV/Desktop 编译与 Compose 状态测试；真实 Android/TV 的遥控焦点和窄屏视觉仍需在设备运行时复验。
