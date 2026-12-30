# 待同步队列按用户阻塞，403/404 的领域错误语义

<!-- agent-docs {"kind":"decision","status":"accepted","id":"fda442c3-d651-4b68-ad56-19b9aa094fe0","scope":["data/pending-operations","data/server-session","datasource/emby"],"sources":["docs/history/archive.md","docs/development/data/local-membership.md","docs/architecture/server-authentication.md","docs/architecture/sync-center.md","docs/history/legacy/adr/0068-local-first-write-queue-and-overlay.md"],"archived_sources":["docs/work/8c4c6272-0414-4701-bc31-1ec19e5a7187-server-auth-sync-queue/record.md"]} -->

依据：2026-11-04，用户对本分支 [work record（归档索引）](../history/archive.md#source-bd632d7fba1c5220bbab273fe8721c1355408e57)"需用户裁定"中的各项答复"均按推荐策略进行"。第 2、8 项会改变写队列的阻塞语义和错误契约，按该授权写本决定，并同步受影响的专题。

## 决定

**认证阻塞的粒度是 (serverId, userId)。** 以下三种情况只阻塞该操作所属用户在该服务器上的阻塞键：

- 收到 401；
- 读不到已存会话；
- 已存会话的用户与队列行的用户不符。

同一服务器上的其他用户和其他服务器照常排空。被阻塞的行仍是 Pending，并保留 Blocked 原因；没有时间阈值或次数上限。

**对外的 `blockedServers` 表示"该服务器当前的登录受阻"。** 某服务器存在一个阻塞键，且以下条件之一成立时，该服务器计入集合：

- 阻塞键的用户就是已存会话的用户；
- 该服务器没有已存会话。

旧用户的残留行只阻塞它自己的键，不计入这个集合。因此当前登录用户的主动写入、播放、服务器卡片"登录失效"、同步中心分组头和 Critical 角标都不受它影响。

对外集合在以下时机重算：

- 每次排空开头，按当时的持久会话重算，覆盖登出、换用户和重启后的变化。
- 重启时先从持久 Blocked 行恢复阻塞键，并按服务器保守地计入对外集合（与旧版行为相同），首次排空时再按实际会话收窄。

**会话代际与阻塞写入互斥。**

- 处理一条操作时，先捕获会话代际，再读会话。
- 判定阻塞与写入阻塞键在同一个锁内进行；`onSessionUpdated` 推进代际并清除阻塞，也在这个锁内。
- `onSessionUpdated` 清除该服务器的全部阻塞键和 SQL 中的 Blocked 标记。其他用户的残留行会在下一轮排空时重新只阻塞自己的键。
- 删除服务器统一走同步器的 `discardServer`：推进代际、删除该服务器所有用户的行、清除阻塞键。删除前已经发出、删除后才返回的 401 或缺会话判定，代际已不匹配，只会变成对已删除行的无效 Retry。

**403 是 `DomainError.PermissionDenied`，不进认证阻塞。** 重新登录拿不到权限，所以 403 只让该操作进入 Failed：可见，可以重试或丢弃，同一服务器的其他写入继续发送。`Unauthorized` 只表示认证失败或会话失效。聚合页分区失败时显示"没有访问权限 / Permission denied"，按 `AppDisplayLanguage` 分支提供。

**远端 404 映射为 `DomainError.NotFound`。** 其他状态码保持 `ResponseFailure(statusCode)`，重试资格仍按 5xx 判断。映射只在 data 层的 `DatasourceError.toDomainError` 中完成，不给 `DatasourceError` 新增变体。

**被取代的 InFlight 行。** `markRetry` 和 `markBlocked` 把 InFlight 改回 Pending 之前，先在同一事务内检查同键是否已有 Pending 后继。有后继时：

- 删除被取代的 InFlight 行，与 `recoverInFlight` 的处理一致；
- `markBlocked` 把 Blocked 原因写到后继上，与 `enqueue` 合并时保留 Blocked 的规则相同；
- `markRetry` 不把退避状态转给后继。

## 与既有决定的关系

本决定**部分替代** [legacy ADR-0068](../history/legacy/adr/0068-local-first-write-queue-and-overlay.md) §8 以及其后验收清单中"401/403 → 整服务器 Blocked"的条款：403 不再阻塞，401 及会话缺失或不符改为按用户阻塞。ADR-0068 的其他内容不变，包括：

- 队列三态与桶内 FIFO；
- 阻塞期间行保持 Pending、不设时间阈值；
- 只有成功持久化会话后才解除阻塞；
- 用会话代际防止旧会话的迟到 401 重新阻塞。

原文保留。

播放路径的 `PlaybackError`（403 仍映射为 `AuthenticationExpired`）不在本决定范围内。它与 `DomainError` 的合并属于分支 9，见 work record。

## 已知代价

- 旧用户 A 的残留行在 B 登录期间不计入 Blocked 角标。这些行有 `last_error_kind`，按同步中心判据计入 Backlog（Notice 档）。行在同步中心可见，也可以取消；该服务器分组头不显示"登录失效"。要发送这些行，需要 A 重新登录。
- 阻塞键只存在于内存。重启后从持久 Blocked 行恢复，在首次排空之前按服务器保守投影。

## 验证口径

以下测试的红绿与变异记录在本分支 work record 的 `evidence/`：

- 同步器：A 残留行与 B 登录、重启与登出后的投影、删除后迟到的 401、删除时读会话的交错、403 只失败该操作；
- store：InFlight 加 Pending 后继时的 markRetry/markBlocked，以及 drainBucket 路径；
- 映射：404 与 403；
- 生产装配：删除服务器后阻塞集被清空；
- 搜索页 403 文案。

真实 Emby 服务器上的 403/404 行为未验证。
