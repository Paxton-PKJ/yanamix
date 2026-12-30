# 同步中心：队列状态与覆盖层契约

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["feature/sync-center","data/sync-queue-presentation"],"sources":["docs/history/legacy/adr/0072-sync-center-side-sheet.md","docs/history/legacy/adr/0068-local-first-write-queue-and-overlay.md","docs/development/data/local-membership.md","docs/adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md","docs/adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md"]} -->

本专题收敛 [同步中心 ADR](../history/legacy/adr/0072-sync-center-side-sheet.md) A–H 及 v1.1–v1.8 修订。Stage 体系已退役，原阶段目标、交付、验收和真机反馈留在 [历史计划（归档索引）](../history/archive.md#source-cdc37103911919e133fbc81f84c748bfe2eb11e0) 与 [原报告（归档索引）](../history/archive.md#source-ba58a054d02e0147e9b836d1d7b2321d39a2e080)；后续按独立功能工作接续。源码核对基线 `2bb0083d`，本次未运行业务测试或操作真实队列。

## 归属与唯一数据源

- `shared/data` 的 `SyncQueueObserver` 消费队列 SQL 查询、`blockedServers` 与网络状态，输出 `SharedFlow<SyncQueueSnapshot>`；`SyncUiState` 是早期概念名，不另建同名数据模型。
- `shareIn(Eagerly, replay=1)` 的首次发射前没有快照；首次加载与已读取的空队列必须区分。列表、三个状态计数和 attention 来自同一次快照，不另开不一致的计数查询。
- 生产读取必须使用 `selectQueueRows().asFlow()`，不能以 store 的手工 `stateChanges` 替代 SQL 订阅。查询 LEFT JOIN 条目摘要，队列行按 id 排序；无摘要行仍可见，不能因 INNER JOIN 消失或用 entityId 冒充标题。
- `feature/sync-center` 的 holder 只投影快照、维护确认框并转发动作；队列变化仍经上游订阅进入，不在动作回调里自行增删列表。holder 对快照只建立一条订阅，不随 sheet 开合重建。
- `SyncQueueActions` 是 cancel/retry/discard/clearQueue 四动作面，结果通过快照体现；唯一 `PendingOperationStoreSyncQueueActions` 适配器接 store。foundation 的 `YanamixSideSheet` 只接受内容槽，不认识同步业务。

## 取消、清空与本机意图

- Pending 可取消：同一 DELETE 核对 id 与 Pending 状态；与 markInFlight 使用同一写互斥，删除和 `SELECT changes()` 在同事务、同连接背靠背执行。不能先查后删制造竞态。
- InFlight 不可取消；清空只删 Pending + Failed，不动 InFlight。Failed 沿用重试/丢弃；不发反向请求伪装 InFlight 撤销。`ReportStop` 同样遵守本契约：Pending `ReportStop` 可单独取消且不影响同媒体的其他待发意图，InFlight `ReportStop` 不可取消且不受清空影响（见[统一停止上报决定](../adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md)）。
- Failed 的同键取代、原 id 保留与离线/Blocked 门控统一见[本地意图处置](../development/data/local-membership.md)；UI 不把重试解释为必然新增一行、立即联网或自动重新登录。
- 清空必须由真实确认触发；打开确认框时锁定 InFlight 数，零时不显示“正在发送”补充句。快照更新不改正在展示的确认数字；实际删除仍按执行时 SQL 状态，不能把锁定数字当作可删除集合。
- 取消后 effective 用户态由 SQL 重新派生，页面无需手动逐个刷新。删除的是待同步意图，不是成功写入服务器；不得把“行消失”的存储形状相同误解为两动作业务语义相同。
- 取消不立即释放 `local_intent` 成员行。可能持续保护不可见摘要，这是已接受的代价；只按 [本地成员契约](../development/data/local-membership.md) 的同步/显式清理边界释放，不新增超时 GC。
- `cancelPending`/`clearQueue` 当前实现会发 store 的 `stateChangeFlow`，旧“本方法不做任何通知”注释并不准确。UI 唯一 SQL 来源与“禁止手动通知各页面”仍有效；本迁移不据此删除事件，也不伪称 store 完全无事件。

## Badge：由事实派生，不读时钟

按 `Blocked > Failed > Backlog > None` 取第一命中档：

| 档位 | 判据 | 数字 | foundation 档位 |
|---|---|---|---|
| Blocked | blockedServerIds 非空 | 被暂停服务器数 | Critical |
| Failed | Failed 行存在 | Failed 行数 | Failure |
| Backlog | Pending/InFlight 行中，Pending 且离线，或 lastErrorKind 非空 | 满足该条件的行数 | Notice |
| None | 上述均不满足 | 0，不画 badge | 无 |

正常在线首次排队/在飞不亮；失败过的行从 Pending 重试到 InFlight 不闪灭。手动 retryFailed 清错误痕迹后按新的首次尝试处理。取消、清空或真实成功等改变行集合时重新派生，不能把旧说明“只有成功才能熄灭”当作所有动作的绝对规则。

旧 `next_attempt_at > now` 角标判据、observer 的 clock 参数已退役；排空重试的时间机制仍归同步器，不归 badge。禁止界面计时器、时间防抖、凭空 conflictCount。多端冲突沿用 [写队列 ADR](../history/legacy/adr/0068-local-first-write-queue-and-overlay.md) 的后同步者赢，不新增自动合并。

## 覆盖层、导航与交互

- sheet 与触发它的“同步”项都是动作，不是 route，不进标签栈，不切 activeTab，不改变原页面位置。
- 一份 `syncSheetOpen` 供横竖屏使用。横屏从侧栏 Bottom 工具区进入；竖屏从 Drawer 内同一项进入，不加入 compact 底栏。悬浮导航按钮显示 Bottom 区最高档 badge。
- 面板位于导航壳内部 `overlay` 槽，在 frosted provider 内且在布局/Drawer 之上；位置是质感与命中测试契约的一部分。不能为获取内部上下文公开 LocalNavigationFrosted，也不能搬回壳外。
- 面板使用 `navigationOverlaySurface`，自身 Surface 透明，不重复叠加 tonalElevation；非毛玻璃对照既有抬升面，毛玻璃透出同款遮罩及下方内容，不声称真的模糊页面内容。
- 沿用左缘滑入、360.dp 单栏和整窗 scrim；这是已接受几何，不是任务数量或内容长度上限。内容区必须有界高度，长队列在剩余高度内滚动。
- 遮罩、返回键、导航变化及重新登录跳转关闭 sheet。Android 返回键不仅依赖 LIFO，还要求播放器/毛玻璃预览的深层槽位在 sheet 打开时显式让位；桌面默认没有系统返回键处理。
- Drawer 收起与 sheet 滑入同帧并发已被用户接受，不添加固定等待。拖动关闭未实现且当轮明确不做，后续是否增加必须另获授权。
- 新 Failed 提示按行 id 差集去重；Snackbar“查看”打开 sheet，Blocked 重新登录在分组头。用户主动发起被阻塞写入所触发的既有登录路径，不等同于 Snackbar 动作，不因合并入口而删除。
- 缓存预留项隐藏，NavId.Cache 与 navRouteFor 的 null 分支保留；不为它创建新路由。完整目的地契约仍见 [导航地图](navigation.md)。

## 已知边界与验收

`blockedServerIds` 自 2026-11-04 起只含「当前登录（或无登录）受阻」的服务器：同服务器旧用户的残留行只阻塞其自身用户键，不计入 Blocked 档；这些行带 `last_error_kind`，按上表落入 Backlog，分组头不显示重新登录。依据见[按用户阻塞决定](../adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md)。

原机器回归是“与既有失败身份对齐”，不是测试全绿；旧数字只适用于其提交。用户十一条结果中第 6/7/8 条及 `.6-B` 后 Android 第 9 条仍待验，UI 打磨未完成但不再是原业务分支合并前置。当前文档治理不授权业务实施或合并。

当前 holder 只有 Loading/Content，队列读取失败没有独立 Error 状态；旧计划“未读到/读失败与空队列区分”不能据此宣称错误展示已完整实现。后续若处理应显式保留错误，不以空列表伪装成功。

验证变更时覆盖：SQL 派生回退、InFlight 竞态保护、LEFT JOIN 无摘要、首次未读与空态、订阅数稳定、三档及正常首次不亮、重试周期不闪、动作转发次数、确认框、导航不变、四条关闭路径、overlay 上下文与 z 序。真机/服务端待验范围由接续工作维护，不写回历史表。
