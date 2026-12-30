# ADR-0075：缓存提交按尝试归属的分段耗时记录（CT.1）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0075-cache-commit-timing-attribution.md`，原SHA`0053d713807d62c05446b91ad35db6e02816ed44ffa8a848da2483815a5753c7`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[logging.md](../../../development/logging.md)、[quality.md](../../../development/quality.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[local-membership](../../../development/data/local-membership.md)、[logging](../../../development/logging.md)、[quality](../../../development/quality.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

四层业务时间/driver协调/参与/写锁命名空间有效；不把afterCommit当纯COMMIT、缺项不补0，当前观测不证明持锁内部SQL/调度根因。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

## Status

Accepted（已实施）。实施工单 CT.1，前置为 DB 系列（[ADR-0073](0073-desktop-sqlite-serialized-write-driver.md) /
[ADR-0074](0074-desktop-cache-wal-anchor.md)）——DB 系列解决的是写入**可靠性**，本 ADR 处理的是提交端的
**耗时归因**。CT.1 只增加测量，不优化 GC、不改 SQL/事务/锁/调度，也不承诺任何性能改善。

**修订（2026-09-27，CT.1a）**：CT.1 交付后发现四处**测量正确性**缺陷——父子补偿收尾各自取时、
规模字段覆盖而非累计、快照先算余项后补收尾，以及「协调器入口等待中取消结构性不可达」这一**错误论证**
（已撤回，见「已登记偏差」）。CT.1a 只修测量与结论，**同样不优化性能**、不改 SQL 文本/次数/顺序、
不改事务层级、锁范围、调度与取消行为。CT.1a 后 CT.1 **仍未被规划层与用户判定为完全验收**。

**增补（2026-09-27，CT.1b）**：新增 §16「按 `execute` 调用归属的协调器外围参与记录」，用独立命名空间
`cache.participation.*` 记录**协调器里**那两段此前完全没有记录的时间（登记 / 搭车等待 / 重新竞争 /
退出清理），并在实际进入 `commitRefresh` 时把 produce 再细分为提交前、提交、提交后。
CT.1b **同样只增加测量**：不改协调器、不改锁顺序与临界区、不改 SQL/事务/调度/取消行为、不做优化。
同批**原位更正并撤回** §12 中「`RealPlaybackUseCase` 使用另一个协调器实例」这一**已被生产装配证据
推翻**的陈述（见该节与「已登记偏差」）。CT.1b 后 CT.1 系列**仍未由验收层、规划层与用户判定为完全验收**，
CT.2 的真机采集与归因**未开始**。

**补修（2026-09-27，CT.1b.1）**：见 §16.12。三件事——① 补齐「已进入阶段却遗漏退出观测」的
无效测量诊断（`phase_unclosed:*`，与读数失败严格区分）；② 把新增观测的保护边界收敛成一个实际用于
生产调用点的窄 helper，并更正组件 KDoc 中超出代码范围的「不会抛异常」措辞；③ 补上「观测故障叠加
**真实业务取消**」的用例（CT.1b 只有时钟替身）。架构、六个边界、两层区间、既有字段含义与正常路径
取时次数**均不变**，记录版本仍为 `cp1`。

关联：[ADR-0048](../../../adr/0048-log-label-taxonomy.md)（新增日志与键在此登记）、
[ADR-0051](../../../adr/0051-repository-storage-off-main-thread.md)（仓库线程边界）、
[ADR-0060](../../../adr/0060-cache-inflight-session-identity.md)（协调器与会话身份校验）、
[ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md)（GC 根与作用域清理）。
修复记录：`docs/fix-reports/cache-commit-timing.md`。证据目录 `build/cache-commit-timing/ct1/`（不入库）。

## Context

### 已有的观测不足以做性能归因

- 真机 1：日志里「进入缓存提交 → 终态」最长约 13.1s。
- 真机 2：两次启动的中位分别约 12.3s 与 5.2s。
- 桌面 SQLite 副本实验显示 GC 有成本，但样本不足以说明它解释了多少延迟。

这些样本给出的是**一个笼统区间**，没有回答「这段时间花在哪一段」。CT.1 的任务就是把它切成可核对的段。

### 历史区间与本记录的口径**不同**

`.12 → refresh.status` 那段区间的起点在「取到服务器数据」前后、终点在终态日志；
本记录的 `total_ns` 起点是 `commitRefresh` 的**函数入口**、终点是汇总快照取样的那一刻。
两者既不同起也不同止，**不能不加说明地直接比较**，更不能用「区间变短」推断提交变快。

### 事实与推断的边界

- **事实**：本记录各段的**边界定义**与取值来自代码与测试，可逐键核对。
- **未观测**：真机上这几段各占多少，CT.1 没有采集（未做真机测量）。
- **不成立的推断**：`tx_enter` 偏大**不等于**驱动写锁等待偏大；`tx_exit` 偏大**不等于**纯 COMMIT 慢；
  `business_lock_wait_ns` 偏大**不能推出**是哪一方挡住了本次尝试（见下方覆盖盲区）。

## Decision

### 1. 测量单位：一次 `commitRefresh` 调用 = 一次提交尝试

不是一次 HTTP 请求、不是一次完整页面刷新、不是某个 `CacheIdentity` 的全部生命周期，
也不是「所有写入同一数据库的操作」。取数准备、网络响应、进入 `commitRefresh` 之前的处理，
以及 `commitRefresh` 返回后的页面刷新，都**不在** `total_ns` 之内。

`cache.identity` / `cache.kind` / `cache.intent` 只作**分类**：不是单次尝试的唯一 ID，不据日志相邻
关系合并记录，不伪造 HTTP `requestId`，不新增跨尝试配对表。多次刷新或上下文缺失导致关联不明确时，
应报告歧义，不得按相同 identity 强行配对。

### 2. 归属方式：显式传递记录对象，不做仓库级「当前尝试」

`commitRefresh` 入口创建一条记录，经 write lambda **显式**传给被测函数（`write: (CacheCommitTiming) ->`）。
被测量函数接收可空参数，不属于本次尝试的调用传 `null`。

为什么不能用仓库级字段、全局变量或裸 `ThreadLocal`：

- `writeCachedItems` **不只**从普通 `commitRefresh` 链路调用；
- `PendingOperationStore` 的 `episodeSummaryMaterializer` 回调也会进入
  `materializeEpisodeSummaryFromCachedSeries`，再调用 `writeCachedItems`；
- 该路径**不能靠 `cacheWriteMutex` 推断归属**——它根本不经过那把锁；
- 即使业务写入最终被数据库锁串行化，也不能保证仓库共享字段指向正确的那次尝试。

**materializer 旁路**（`materializeEpisodeSummaryFromCachedSeries`）不传记录，因此不产生任何计时记录，
也不被算进任何别的尝试。

### 3. 事务层级归属：只记本次尝试拥有的最外层事务

沿用既有 `cache.transaction` 调用点，一个不删、一个不加。记录对象里跟踪「已插桩事务作用域」的深度：

- 普通 items 路径从它现有的外层 transaction 开始；
- membership 路径从 `synchronizeLibraryMembership` 里那层外层 transaction 开始；
- 内层 `writeCachedItems` 的事务**不再记第二层**，其第三、四层归入外层事务体；
- 深度只用于判断「第二层归谁」，**不冒充任意 SQLite 连接的真实事务状态**。

**事实（SQLDelight 2.0.2）**：嵌套事务不产生物理语句——`JdbcDriver.newTransaction()` 只在
`enclosing == null` 时调用 `connection.beginTransaction()`。因此 membership 的内层事务是**逻辑**
嵌套，不额外 BEGIN、不引入 SAVEPOINT，只影响外层提交与否。同一尝试顺序经过多次被测事务或重复子阶段时，
耗时与次数**累计**，不覆盖前一次；输入数量明确为累计值，不误称去重对象数；父子同名区间不重复相加。

**补偿收尾的父子共用同一个终点（CT.1a 修订）**：事务体异常退出时，`tx_body`（父）与仍打开的
`body_rows`（子）在**事务体退出那一刻的唯一一次读数**上一起收尾（[leaveTransactionBody] 的实现见
`CacheCommitTiming.kt`）。若两次各自取时，后收尾的一方终点更晚，子项会越出父项区间、该层余项被算成
负数——那是测量缺陷，不是真实耗时。没有任何阶段需要收尾时不取时，正常路径的取时次数与插桩前一致。
`snapshot` 的补收尾同理（见 §4 与「测量自身的失败」）。

### 4. 分层与余项

四层，每层的**直接**子项互不重叠，父项减直接子项之和得到该层余项：

| 层 | 父项 | 直接子项 | 余项 |
|---|---|---|---|
| 1 | `total_ns` | `coordinator_enter_ns`、`session_check_ns`、`business_lock_wait_ns`、`write_ns` | `unaccounted_ns` |
| 2 | `write_ns` | `tx_enter_ns`、`tx_body_ns`、`tx_exit_ns` | `write_other_ns` |
| 3 | `tx_body_ns` | `body_rows_ns`、`body_reproject_ns`、`body_retire_versions_ns`、`gc_scope_total_ns`、`gc_commits_ns`、`body_metadata_ns` | `body_other_ns` |
| 4 | `gc_scope_total_ns` | `gc_contribution_ns`、`gc_media_item_ns`、`gc_user_state_ns`、`gc_image_ns` | `gc_scope_other_ns` |

- 余项表示**未单独细分的时间，不代表 CPU 工作**。
- **同父项可加，跨层不可加**：把父项与其子项一起求和必然重复计数。
- **不使用 `coerceAtLeast(0)` 掩盖负余项**，也不为凑等式去调已测得的阶段值，更不把未进入的阶段补成 0。
  负余项或不合法阶段关系是**测量缺陷**：测试失败、运行时标 `measurement_invalid` 并显式诊断，
  该记录不得当作正常性能样本，且不改变任何业务结果。
- **余项只在父项有值、且父项与该层直接子项都已收尾时生成**（CT.1a 修订；CT.1a.1 补修门控）。
  快照时仍打开且**未能收尾**的阶段（只有终点读数失败才会出现，见「测量自身的失败」）没有完整耗时：
  子项缺失时按 0 补齐会冒充完整；**父项自身**在名单里时，它的值还可能只是上一轮的累计，与子项根本
  不同源。两种形状都不得算出余项，比缺键更危险。

`gc_scope_total + gc_commits` 只能称为「本次已插桩 GC 区间合计」，**不是**全部缓存清理成本
（版本退休内部的清理、libraries/genres 路径的图片清理等不一定包含在内）。

### 5. 四种阶段状态

1. **未进入**：不写该阶段键。**不是 0**——0 是一个测得的零耗时。
2. **已进入并正常结束**：写耗时，可以为 0。
3. **已进入但因异常或取消中断**：写截至退出的耗时，并在 `cache.timing.interrupted` 里列名。
4. **已进入但未能收尾**（CT.1a 新增）：最后一段的耗时不可得，**不补 0、不进 `interrupted`**，改写进
   `cache.timing.left_open`。只有快照的终点读数失败时才可能出现（见下），其所在父子组不生成余项。
   名单里的阶段按已完成片段分两种：**此前完成过片段**的，阶段值里保留**已完成部分的累计**（不是完整
   累计）；**只有未收尾片段**的，阶段值里没有该键。

收尾走 `finally` 或等价结构，因此：等业务锁时被取消 ⇒ `business_lock_wait` 有部分耗时、`write` 不存在；
BEGIN 失败 ⇒ `tx_enter` 有耗时、`tx_body` 与 `tx_exit` 不存在；事务体失败 ⇒ `tx_body` 有部分耗时、
回滚与清理计入 `tx_exit`；COMMIT 失败 ⇒ `tx_exit` 已执行，不能省略。

**快照的固定终点与处理顺序（CT.1a 修订）**：`snapshot` **只读一次时钟**，这一次读数既是 `total_ns` 的
终点，也是所有仍打开阶段的补收尾终点；处理顺序固定为「固定终点 → 记下未收尾阶段 → 用该终点补收尾 →
从最终累计值生成阶段值 → 再算各层余项」，顺序不可交换（先算余项会让阶段值与余项出自两套数据）。
补收尾成功**不清除** `measurement_invalid`：遗漏收尾本身就是测量缺陷，而且固定终点也修不好此前已经
错误关闭的父区间——已有数据仍不合法时保留 invalid，不回写父项、不截断子项去凑合法值。

**终点读数失败时**：不重试时钟，不用 0、上一个旧读数或 epoch 时间冒充终点，也不为尚未结束的片段增加
虚构耗时。此前已完成并实际测得的累计值原样保留（同一阶段先完成一次、后来又打开一次时，保留前一次
累计并明确第二次片段未能收尾）；没有任何已完成片段的阶段不输出耗时；`total` 与依赖它的余项都不计算；
**父项自身或该层直接子项未收尾的层同样不计算余项**（CT.1a.1 补修：父项在名单里时它的累计可能来自
上一轮，与子项不同源）；`clock_error` 保持为首个原因，未收尾阶段名单写在 `cache.timing.left_open`
（`invalid_reason` 只保留首个原因，两者必须一起读）。

### 6. `tx_enter` 与 `tx_exit` 都是复合区间

- `tx_enter_ns`：调用最外层 `cache.transaction` 到事务 lambda 开始，或进入失败返回。含连接取得或创建、
  前置检查、**驱动写锁等待**、`BEGIN` 与事务包装开销。本单**不拆开**，故它**不等于**驱动写锁等待——
  这是阶段范围选择，不是「技术上必然需要跨模块接口」的结论。
- `tx_exit_ns`：lambda 退出到 `transaction` 返回或抛异常。成功路径含 `COMMIT`，失败路径含回滚或提交
  失败清理，此外还有连接清理、释放驱动锁、SQLDelight 通知与 afterCommit hook、事务包装收尾。
  它是「事务结束处理耗时」，**不等于纯 COMMIT**。

### 7. 不用 `afterCommit` 切出虚假的纯 COMMIT

SQLDelight 2.0.2 的既有顺序（出处：`build/sqlite-concurrency-spike/docs/_extract/Transacter.kt`，
`BaseTransacterImpl.postTransactionCleanup`）：

1. `transaction.endTransaction()` → 驱动的 `COMMIT`/`ROLLBACK`；
2. `postTransactionCleanup`：成功路径先 `driver.notifyListeners(...)`；
3. 再执行 `transaction.postCommitHooks`（即 `afterCommit` 注册的 hook）；
4. 返回调用方。

`afterCommit` 已经晚于通知，用它切不出「纯提交边界」。本单合并为 `tx_exit`，
**不为了计时注册新的 `afterCommit` hook**。

### 8. 发出位置与恰好一条

- 每次 `commitRefresh` 在出口发**一条**汇总，覆盖成功、拒绝、失败、取消；所有 intent 都覆盖；
  没有 attempt 之外的独立补发或重复汇总。
- 在业务锁与协调器临界区**退出之后**汇总；不在事务内逐段发新日志；不增加挂起点、不新起协程。
- `total_ns` 的终点在汇总格式化与日志发送**之前**固定；格式化与发送有实际开销，本单不声称零开销。
- 日志级别 `Verbose`，tag 沿用 `cacheLogTag`，domain 为 `Library`，**operation 留空**（不凭空新增操作身份）。
- **例外**：观测基础设施自身故障时允许没有这一条——不递归重试、不覆盖业务结果或原异常、不补发。
  故「每次尝试恰好一条」只在 logger 正常时成立。

### 9. 调用级 outcome **不等于**物理提交结果

取值：`completed` / `rejected_generation` / `rejected_session` / `failed` / `cancelled`。
不用 `committed` 命名：COMMIT 之后的 SQLDelight 通知与 afterCommit hook 仍可能抛异常，此时记录是
`failed` 而数据**已经提交**（已由 `listenerFailureAfterCommitIsRecordedAsFailedWhileDataIsCommitted`
实证）。`failed` / `cancelled` **不表示**必然未提交；本单没有新增驱动层物理提交结果信号。
原返回值与原异常一律保留：不吞、不替换、不把取消归类成 `failed`、不据 outcome 改变重试策略。

### 10. GC 删除行数不可得

当前 SQLDelight 生成的 GC 删除方法返回 `Unit`，底层 `SqlDriver.execute` 的返回值没有通过这些生成方法
暴露给仓储。因此：

- 不记录无法获得的 affected rows；
- **不写默认 0**；
- 不新增 `changes()` / `count(*)` / `RETURNING`；
- 不绕过生成查询或包装驱动截取返回值。

该数据维度**尚不可得**。若后续归因确实需要删除行数，另行评估范围。规模字段只记已有内存值
（`items.size`、`previousMediaIds.size` 等），并注明 `items.size` 是**输入条目数**而不是 SQL 受影响行数。

**同一尝试内同一个键累计求和（CT.1a 修订）**：`writeCachedItems` 可能在一次尝试里被调用多次
（membership 路径先写详情再写条目），因此「本次尝试写入的条目数」是**累计输入**而不是最后一次的规模。
累加在转成 Long 之后做（避免 Int 相加先溢出）；不同键互不影响；显式记录 0 的键存在且为 0，
与「没记录过」（不写键）不同；不同尝试各记各的累计值，不跨尝试继承。未新增任何规模查询或条数上限。

### 11. coverage 与无效测量

`cache.timing.coverage` 写明本次**实际覆盖到哪一层**（不是路径的静态属性）：`none`（未进入任何被插桩事务，
含「事务进入即失败」与提交前拒绝）、`tx_only`（进入并拥有第二层，第三层未插桩：libraries / genres / people）、
`items_body`（items 路径第一至四层全覆盖）、`membership_body`（第二层是外层事务，内层 items 贡献第三、四层）。
**缺键是「未插桩」还是「未进入」必须看 coverage 与 `last_phase` 一起区分**，不得把「未测该路径 GC」
解释成「该路径没有 GC」。

`cache.timing.measurement_invalid=true` + `cache.timing.invalid_reason` 标记缺陷类型
（`negative_remainder:*` / `phase_reopened:*` / `phase_left_open:*` / `clock_error:*` / `pending`…）。
此时各段原始值照常输出以便定位，但该记录不得当作有效性能样本。

**诊断分工与记录版本（CT.1a 修订）**：`invalid_reason` **只保留首个原因**，因此当 `clock_error`
先出现时，未收尾阶段名单不会被它顶掉——名单单独写在 `cache.timing.left_open`（快照时仍打开、
且**未能收尾**的阶段后缀，逗号分隔；终点可用时该键不写，此时那些阶段已收尾并进入 `interrupted`）。
名单里的阶段可能保留着**已完成部分的累计**（见 §5 第 4 种状态），不是「无值」的同义词。
两者必须一起读。`*_size` 的累计语义与这个新增键使记录版本从 `ct1` 升到 **`ct1a`**
（`cache.timing.version`），消费方据此区分两类记录的字段语义。

### 12. 覆盖盲区（必须与记录一起读）

**竞争 `cacheWriteMutex` 的不只是 `commitRefresh`**（`grep -rn "cacheWriteMutex"` 的全部持锁写入点）：

| 位置 | 计时覆盖 |
|---|---|
| `commitRefresh`（本单唯一插桩点） | 有 |
| `cacheItemLibraryAttribution`（归属写入） | **无** |
| `writeCachedDetail`（详情写） | **无** |
| `writeCachedPersonDetail`（人物详情写） | **无** |

**竞争驱动写锁的还有**：`PendingOperationStore` 入队、成员投影等其他写入，同样没有独立计时记录。

> **【已更正并撤回：2026-09-27，CT.1b】** 本行原文写的是——
> 「`RealPlaybackUseCase` 用的是**另一个协调器实例**（`playbackCacheCoordinator`），不经本仓储 `commitRefresh`。」
> 前半句**不成立**：`DataModule` 只创建**一个** `CacheInFlightCoordinator` 单例（`:205`），
> 并把它同时注入给本仓储（`:267` `inFlightCoordinator = get<CacheInFlightCoordinator>()`）与
> `RealPlaybackUseCase`（`:338` `playbackCacheCoordinator = get<CacheInFlightCoordinator>()`）。
> 原文作为历史保留于此，不再有效。
>
> **更正后的事实**（CT.1b 已核对代码）：播放解析**确实**不经本仓储的 `commitRefresh`（它有自己的
> produce），但它**与仓储共用同一个协调器实例**，因此与本仓储争用同一份 identity registry、
> 各 identity 的 `state.mutex` 与那把 `registryMutex`；它的 `playbackTracksCache.write` 又经**同一个**
> `YanamixCache`（`DataModule:322` 与 `:175`/`:179` 是同一单例），故也可能等在同一驱动的写队列上。
> **CT.1b 未给播放解析的 `execute` 调用加参与记录**，所以它在协调器里造成或承受的等待
> **仍无法从任何一条记录里单独识别**——这是 CT.1b 之后仍然存在的盲区，不是已解决项。

⇒ **`business_lock_wait_ns` 或 `tx_enter_ns` 偏大时，只能说明本次尝试等了多久，不能从计时记录推断
是哪一方挡住了它。**

> **【补充：2026-09-29，CT.4】上表与上段的原文作为历史保留，仍未删除**——它们描述的是 CT.1/CT.1b
> 记录（`cache.timing.*` / `cache.participation.*`）的覆盖边界，那两条记录至今仍**不能**回答
> 「谁挡住了我」。本日新增**第三个独立命名空间** `cache.write_lock.*`（ADR-0048 决策 28m，
> CT.4 工单）：把**一次实际尝试获取 `cacheWriteMutex`** 记成一条记录，四个接入点
> （`commit_refresh` / `item_library_attribution` / `media_detail` / `person_detail`）各带固定分类，
> 记录获取锁前区间、观测到的锁内工作区间与锁作用域的退出形态，并带锁实例标识与尝试标识。
>
> **本次覆盖的范围**（与上表逐行对着读）：
>
> | 位置 | CT.1/CT.1b | CT.4 起 |
> |---|---|---|
> | `commitRefresh` | 有 | 有（另有一条锁尝试记录，两者**不可相减**） |
> | `cacheItemLibraryAttribution` | 无 | 有 |
> | `writeCachedDetail` | 无 | 有 |
> | `writeCachedPersonDetail` | 无 | 有 |
> | 驱动旁路写入（`PendingOperationStore` 入队、成员投影等） | 无 | **仍无** |
>
> **仍然不能做的事**（避免把新增记录读成「根因已找到」）：
> - 仍**不能**从任何一条记录推断具体持锁者：驱动写锁、GC、调度与数据库物理锁都不在这条记录的
>   区间命名之内；`body_ns` 也不是纯 SQL / 纯净工作量。
> - 仍**没有**驱动旁路写入的记录，`body_ns` 与 `wait_ns` 都覆盖不到它们。
> - 真机运行样本尚未在 CT.4 之后采集，故**启动排队的根因仍未识别**；本轮只交付观测与测试，
>   不宣称任何提速、也不据此改锁、并发度或调度。
> - 播放解析（`RealPlaybackUseCase`）与 `invalidateServer` 的等待仍是盲区（同上文 CT.1b 更正）。
>
> **【补充：2026-09-29，CT.4.1（CT.4 验收前补正）】初版只输出区间差值这一缺口已补上**：记录现在
> 同时输出四个**边界坐标** `wait_start_ns` / `body_enter_ns` / `body_exit_ns` / `lock_call_end_ns`
> （同一单调时间源、原值不归零、不新增取时；契约与缺省规则见 ADR-0048 决策 28m「十一」，版本仍为
> `cwl1`）。补的原因：没有坐标时，同一把锁上不同尝试**只有各自多久、没有共同时间轴位置**，无法核对
> 「B 的等待是否落在 A 的锁内工作区间里」——那正是把本记录用于排队归因的前提。
>
> 补正后**能做**与**仍不能做**（两条必须一起读）：
> - **能做**：核对**同一把锁**（同一 `lock_id`）上两次尝试的区间是否重叠——谁的 `wait_start` 落在谁的
>   `[body_enter, body_exit]` 里、`A.body_exit ≤ B.body_enter` 是否成立。这正是「谁在等、谁在持有」的
>   位置关系，可用两条记录各自发出的坐标直接核对，不需要配对表。
> - **仍不能**：仅凭坐标判断**持锁者内部**那段 `body_ns` 是 SQL、驱动写锁等待还是调度造成的；也不能
>   把坐标当作 epoch 时间、跨进程比较，或与 `cache.timing.*` / `cache.participation.*` 相减。
>   `lock_call_end` 只是「调用返回/抛出」那一刻的读数，**不是**底层解锁时刻，故也**不应**要求
>   `A.lock_call_end ≤ B.body_enter`（A 解锁后可能晚于 B 恢复）。

### 13. 观测自身失败的隔离

隔离范围仅限新增的取时、记录、校验、格式化与日志调用，**不得**用同一个吞异常块包住业务 write。

- 取时或记录出错：标 `measurement_invalid` 并继续，不输出看似正常的耗时数据；业务结果不受影响。
  这里连 `CancellationException` 也一并吞掉——时钟抛出的取消不是业务取消，放它逃出去会把
  「测量坏了」伪装成「业务被取消」。
- 汇总 logger 抛异常：不递归用同一 logger 重试，不覆盖业务结果或原异常。
- 不伪造成功样本、不补 0、不声称该尝试未发生、不吞业务 `CancellationException`。

### 14. 查看器兼容性

新增键全部落在独立命名空间 `cache.timing.*`，**不写**会驱动查看器状态的
`refresh.status` / `cache.result` / `cache.commit` / `cache.commit_rejection`。
查看器的 extras 读取点不包含任何 `cache.timing.*` 键，故：操作分组与 HTTP 请求子节点不变、
缓存命中标签不变、刷新终态判定不变、`.12` 与耗时汇总都不成为刷新终态。
已由 `BuildLogTreeTest.commitTimingSummaryDoesNotChangeGroupingLabelsOrTerminal` 以「同一组样本
加不加这条汇总建树结果逐项相同」钉住。**CT.1 未修改查看器的任何生产分组或标签规则。**

### 15. 测量开销与后续阶段门槛

- 每条尝试的取时次数是常数级（见 fix report 的实测计数），没有采样率、没有阈值过滤、没有新增超时与重试。
- **不宣称测量没有开销**，本单也不要求证明性能零影响。
- 后续 CT.2 的门槛：先用本记录在真机采集足够样本，确认哪一段占主导，**再**决定优化方案；
  在此之前不得据副本实验或单次真机样本宣称 GC 是（或不是）主要瓶颈，也不得宣称已找到根因。

### 16. CT.1b（2026-09-27）：按 `execute` 调用归属的**协调器外围**参与记录

CT.1 量的是 `commitRefresh` **内部**。它在协调器里被调用**前后**那两段——登记、角色判定、搭车等待、
被顶替后重新竞争、退出清理与调度恢复——此前完全在记录之外：真机长尾若落在那里，CT.1 的记录看起来
依然「正常」。CT.1b 补上这一层，并且**只补测量**：不改协调器、不改锁顺序与临界区、不改 SQL/事务、
不改调度与取消行为、不做任何优化。

#### 16.1 单位与归属

- 单位：**一次 `CacheInFlightCoordinator.execute` 调用 = 一次参与**。不是一次 HTTP 请求、不是一次
  页面刷新、不是一次提交尝试，也不是某个 `CacheIdentity` 的生命周期。
- 归属：每次调用创建**独立记录**，经 produce 闭包参数与 `CacheRefreshContext.participationTiming`
  显式下传。不使用仓库级「当前记录」、全局变量、裸 `ThreadLocal` 或协程上下文元素。因此：同仓库重叠
  的两次调用各持一份记录；不同仓库实例即使共用同一个协调器也不共享记录；不经 `execute` 的路径
  （materializer 旁路、`details()` / `personDetails()` 的详情写入）**不产生**任何参与记录，
  也不会被卷进正在进行的另一条参与。
- 覆盖四个调用点：`genres_observe`（`observeGenres`）、`resource_observe`（`observeCachedResource`）、
  `load`（`cachedLoad` 的 `coordinatedRefresh`，前台调用与后台陈旧刷新共用同一站点）、
  `membership`（`commitMembershipRefresh`）。**播放解析的 `execute` 不在覆盖内**（见 §12 更正）。
- 分类沿用 `cache.identity` / `cache.kind` / `cache.intent`；`intent` 是**调用时请求的意图**，
  不因内部重新竞争而改写。不伪造 HTTP `requestId`，不新增操作身份，不建立跨记录配对表，
  也不按 identity / trace / 日志相邻关系强行配对。

#### 16.2 六个边界与两层区间

| 边界 | 位置 |
|---|---|
| t0 | 调用 `execute` 之前 |
| t1 | 实际进入 produce 的首个观测点 |
| c1 | `commitRefresh` 入口，早于既有 `.12` 面包屑 |
| c2 | **整个** `commitRefresh` 返回或抛出（含 `.12`、CT.1 计时与汇总、原有 return/异常路径） |
| t2 | produce 返回或抛出 |
| t3 | `execute` 返回或抛出之后、汇总格式化之前 |

第一层（父项 `total_ns`）：`before_produce_ns` / `produce_ns` / `after_produce_ns`；
第二层（父项 `produce_ns`）：`pre_commit_ns` / `commit_ns` / `post_commit_ns`。
**相邻区间复用同一个边界读数**，故结构完整且有效的记录上两个和式恒等成立（整数相减，无舍入）。
`c1`/`c2` 只增加边界观测，**未移动** CT.1 的任何计时起止位置，也未改原函数的异常处理与返回路径。

#### 16.3 两侧外围区间都不是纯锁等待

- `before_produce_ns`：登记（`registryMutex` 与该 identity 的 `state.mutex`）、角色判定、搭车等待、
  被顶替后重新竞争、调度恢复的**复合区间**。
- `after_produce_ns`：结果发布、参与计数变化、可移除时的 state 移除（又需 `registryMutex`）、
  调度恢复的**复合区间**。
- `commit_ns` 含 `.12` 与 CT.1 汇总日志的**格式化与发送开销**，不等于任何一段纯工作量。

⇒ 它们与 `business_lock_wait_ns` 一样只能回答「等了多久」，**不能**回答「谁挡住了它」。
`invalidateServer`、播放解析等同样参与协调器与驱动竞争的路径**未被本记录直接测量**。

#### 16.4 事实与读数分离：`produced` 是既成事实，不是取时结果

`produced` / `produce_calls` / `commit_entered` / `commit_calls` 由**进入次数**决定，先记事实再尝试取时。
时钟读不出来不得把「已进入」抹成「未进入」。`produced = false` **不等于 joined**——也可能在登记前或
登记中取消，或接收其他生产者的异常；记录不带也不该带「joined」这个名字。

#### 16.5 缺失端点、结构门控与无效诊断

- 每个边界只**尝试取时一次**；失败不重试、不用旧读数或 0 / epoch 伪造。后续真实边界仍照常尝试，
  因为那是一个**新**边界而不是补读。
- 区间只依赖它的两个端点：

| 缺失读数 | 不输出的区间 |
|---|---|
| t0 | `total_ns`、`before_produce_ns` |
| t1 | `before_produce_ns`、`produce_ns`、`pre_commit_ns` |
| c1 | `pre_commit_ns`、`commit_ns` |
| c2 | `commit_ns`、`post_commit_ns` |
| t2 | `produce_ns`、`after_produce_ns`、`post_commit_ns` |
| t3 | `total_ns`、`after_produce_ns` |

- **结构门控先于端点门控**：未进入 produce 只输出 `total`；`produce_calls > 1`（`produce_reentered`）
  时两层子区间都不输出；`produce_calls == 1 && commit_calls > 1`（`commit_reentered`）时第一层照常、
  第二层不输出。重复进入只让**测量**无效，不阻止也不减少业务调用——它不是业务上限。
- 边界序列倒退或区间为负时标 `negative_interval:*`，**不** `coerceAtLeast(0)`、不调读数去凑等式，
  原始差值留着诊断。
- `invalid_reason` 只保留**首个**原因，故未读出的边界单独写在 `missing_boundaries`
  （稳定顺序 `t0,t1,c1,c2,t2,t3`，只列**已到达**的，不列从未进入的）。重复进入的事实也由
  `produce_calls` / `commit_calls` 直接可见，不需要额外的布尔键。
- `interrupted` 只列**因异常或取消退出、且两端端点都可用**的区间（`produce_ns` / `commit_ns`）。
  `DomainResult.Failure` 是正常返回，不进这里；`commitRefresh` 返回 `false`（拒绝）同理。
  execute 的**后续清理**失败不倒推已经正常结束的 produce / commit 被中断。端点缺失时不虚构中断耗时。
- **遗漏退出（CT.1b.1 补齐）**：已**进入**的阶段必须收到对应的退出观测。`finish` 收尾时自检，
  发现 `enterProduce` 之后没有 `exitProduce`、或 `enterCommit` 之后没有 `exitCommit` 时，记
  `phase_unclosed:commit,produce`（固定顺序）并把该记录标成无效测量。它与「退出观测被调用过、
  但那次读数失败」严格区分——后者留下的是 `clock_error:*` 与 `missing_boundaries`：

| 情况 | 处置 |
|---|---|
| 从未进入该阶段 | 沿用既有缺键规则，不标遗漏退出 |
| 调用了退出观测、读数失败 | `clock_error:*`，该边界列入 `missing_boundaries` |
| 进入过但没有调用退出观测 | `phase_unclosed:*` 结构性无效；**不补读、不伪造端点、不进 `missing_boundaries`** |
| 重复进入 | 沿用 `produce_reentered` / `commit_reentered` 规则 |

  `invalid_reason` 的**首因语义不变**：更早的 `clock_error` / `*_reentered` 不被它顶替，
  两者并存时记录仍是 invalid，端点完整的区间照常保留。正常路径的 2 / 4 / 6 次取时规则不变。

#### 16.6 调用级结果不等于物理提交结果，也不等于业务结果

`outcome` 三取值（`returned` / `failed` / `cancelled`）描述的是 **execute 的出口形态**；
`result`（`success` / `failure`，仅 `returned` 时输出）描述的是它**实际返回的那个 `DomainResult`**。
两者都**不表示**数据库是否真的提交，也不表示页面是否拿到内容。「原样传播」的含义仅有一条：
测量包装层不改变 execute 实际返回或抛出的内容；外层既有的 `withStorageErrorMapping` / `Flow.catch`
仍按各自原规则映射错误。

#### 16.7 与 CT.1 的关系：并行、不可相减、不配对

- `commit_ns` 与 `cache.timing.total_ns` **起止都不同**（前者含 `.12` 与 CT.1 汇总的格式化与发送，
  后者起点是 `commitRefresh` 函数入口、终点在快照取样那一刻），**不能相减，也不能互相替代**。
- 新记录用独立命名空间 `cache.participation.*`，与 `cache.timing.*` 不共用任何键；一条记录自身量完
  `commitRefresh` 区间，不从 CT.1 的日志反算。
- 一次参与里可能**一次提交都没有**（并入他人、回源失败、登记中被取消），反过来 CT.1 的记录也从不
  声称自己属于哪一次参与。

#### 16.8 观测故障、logger 缺席与发出位置

- 记录侧（构造、取时、区间、快照、extras）**不抛异常**；这里连 `CancellationException` 也一并吞掉
  ——时钟抛出的取消属于观测故障，放它出去会把「测量坏了」伪装成「业务被取消」。业务 lambda
  **不放进任何吞异常块**。

  > **【已更正：2026-09-27，CT.1b.1】** 上面这句在 CT.1b 交付时**超出了代码实际覆盖的范围**：
  > 当时只有**时钟调用**包在 try/catch 里，记录构造与状态更新并没有兜底，而 `measuredExecute` 又是
  > 先求值 `finish` 再进 `logParticipationSummary` 的 try/catch —— 快照生成一旦抛出会顶替业务异常。
  > 现在改为：组件只主张它**实际**保证的范围（取时失败 / 重复进入 / 遗漏退出 / 负区间都记成诊断、
  > 不外抛），生产调用点用 [runParticipationObservation] 逐点保护每一步观测。详见 §16.12。
- 汇总 logger 抛异常时不递归重试、不补发、不覆盖业务结果或原异常。**logger 缺席、被过滤或观测基础
  设施自身失败时允许没有这一条**，故「每次 execute 恰好一条」只在 logger 存在且观测链正常时成立。
- 发出位置：t3 固定之后、返回到原调用点之前。因此新汇总**早于**原调用点的终态日志
  （如陈旧刷新的 `refresh.status`），但**不改变**既有日志彼此的相对顺序
  （`.12` → CT.1 汇总 → 参与汇总 → 终态）。
- 新汇总不写 `refresh.status` / `cache.result` / `cache.commit` / `cache.commit_rejection`，
  故不驱动查看器的任何状态。

#### 16.9 覆盖边界（必须与记录一起读）

- **membership 的回源网络在 `execute` 之前**（`pullActivityLists` / `hydrateMembershipEpisodes`），
  该段时间**不在**本记录之内；`pre_commit_ns` 对 membership 只覆盖提交前的事务准备工作。
- 普通刷新的 `pre_commit_ns` **可能**包含回源网络（网络在 produce 内）。
- 未覆盖：播放解析的 `execute`（§12 更正）、`invalidateServer`、`cacheItemLibraryAttribution` /
  `writeCachedDetail` / `writeCachedPersonDetail` 等不带记录的写入者。

#### 16.10 P6 只证明形状可达，不解释真机

CT.1b 的连带等待用例（`collateralRegistryWaitsLandInAfterProduceAndBeforeProduce`）用确定性门闩
把「某个 identity 的慢提交同时挡住其他 identity 的登记与先前生产者的退出清理」这一形状构造出来，
并断言等待确实落在 `after_produce_ns` / `before_produce_ns` 里。它**只证明这是可达的等待形状**：
**不证明**真机实际发生过同样的等待，**不解释**真机长尾，也**不据此**调整锁顺序或临界区。

#### 16.11 开销

每条参与的取时次数是常数级：未进入 produce 2 次、produce 一次无提交 4 次、produce 一次提交一次 6 次
（均在失败时不重试）。新增日志每条参与 1 条 Verbose。**不宣称测量零开销**，本单也不要求证明性能零影响；
后续 CT.2 的门槛（先在真机采集足够样本再决定优化）**不变**。

#### 16.12 CT.1b.1 补修（2026-09-27）：遗漏退出诊断、观测保护边界与真实取消叠加

CT.1b 交付后由验收层指出的三处缺口，本单只补这三件事，架构与既有字段语义一概不动。

**一、遗漏退出必须标无效测量。** CT.1b 的 `finish` 只按进入次数与可用读数算区间，**没有检查**
「已进入的阶段是否收到退出观测」，于是「进了提交但漏掉 `exitCommit()`」会产出一条不完整却
未标无效的记录（`commit_entered=true`、`commit_ns` 不存在、`measurement_invalid` 却是 false）。
现在 `finish` 收尾自检并记 `phase_unclosed:*`（规则见 §16.5 第 6 条）。
这是**测量自检**缺口：它不主张「正常生产流程会漏执行 finally」，也不涉及任何数据库写入行为；
正常路径的取时次数与字段含义不变，记录版本仍为 `cp1`（补齐既定诊断契约，不改已有键语义）。

**二、观测保护边界（补齐并收窄措辞）。** CT.1b 只对**时钟调用**做了 try/catch，却在 KDoc 里写成
「本类的每个公开方法都不会抛异常」——这句话超出了代码实际覆盖的范围（记录构造与状态更新没有兜底），
且 `measuredExecute` 里 `finish` 是作为实参先于 `logParticipationSummary` 的 try/catch 求值的，
快照生成一旦抛出会**顶替业务异常**。现在：

- 组件 KDoc 改为只主张它**实际**保证的范围：取时失败、重复进入、遗漏退出与负区间都记成诊断不外抛。
- 生产调用点用同一个窄 helper `runParticipationObservation` 包住**每一步观测**：① 建记录、
  ② `enterProduce`/`exitProduce`、③ `enterCommit`/`exitCommit`（在 `commitRefresh` 的包装里）、
  ④ 固定 t3 与生成快照、⑤ extras 与汇总发送（`logParticipationSummary` 自己的 try/catch）。
- **失败语义**：建记录失败 ⇒ 本次没有参与记录，业务照常执行一次；边界观测步骤失败 ⇒ **放弃整条观测**
  （记录置空、不再发汇总），绝不把缺失了步骤的记录当正常样本发出；提交段两步失败 ⇒ 记录保留并由
  `phase_unclosed:commit` 标成结构性无效（比一条看似完整的样本更诚实）；快照或汇总失败 ⇒
  只是没有这条汇总。
- **业务 lambda 从不进入保护块**：`execute` / `produce` / `commitRefreshBody` 原样传播其异常，
  外层既有的 `withStorageErrorMapping` / `Flow.catch` 映射不变。helper 只执行观测 lambda，
  不做调度、不重试、不接触日志框架。
- 组件内已处理的时钟失败**仍然尽可能输出 invalid 记录**，不是一遇时钟故障就整条丢掉。

**三、观测故障叠加真实业务取消。** CT.1b 只有「时钟抛 `CancellationException`」这种**替身**，
不能代替业务协程真的被取消。本单补三条用例：真实取消 + 参与时钟抛普通异常（取消按原契约传播，
不被 `clock_error` 替换）、真实取消 + 仅参与汇总的 logger 抛异常（`.12`、CT.1 汇总与协调器 Debug
日志不受影响，新汇总只尝试一次）、真实取消 + logger 缺席。三条都先用门闩证明业务已停在挂起点再取消。

**边界（与结论分开读）**：本单**不**宣称漏执行 finally 在正常生产流程中发生过；**不**宣称观测
故障已被注入到真实仓库的每一个构造/快照步骤（没有生产故障注入钩子，见 fix report 的覆盖范围表）；
**不**改动协调器、CT.1 组件、依赖注入与播放解析；**不**宣称真机归因、CT.2 或性能优化有任何进展。

## 已登记偏差

- **【已撤回：2026-09-27，CT.1a】「协调器入口等待中取消」结构性不可达。** 下引为 CT.1 交付时的原始
  结论，**作为历史保留、但不再成立**。

  > 原始记录（CT.1，2026-09-26）：`CacheInFlightCoordinator` 的 `participants += 1` 登记在
  > `registryMutex` 内先取同一把 `state.mutex`，因此任何协程能走到 `commitIfCurrent` 的
  > `state.mutex.withLock` 时该锁必然空闲，取锁不可能挂起。工单 §8 T4 要求的这一形状**未构造测试**；
  > 实现仍按「若在入口被取消则记 interrupted」写（`closeIfOpen(CoordinatorEnter, interrupted = true)`），
  > 但无集成用例可从外部触发。

  **撤回原因（事实，已核对代码）**：登记参与者时取过 `state.mutex`，**不代表之后提交时它仍空闲**。
  `commitIfCurrent` 的回调在 `state.mutex.withLock` **内**执行，而该回调包含会话校验、业务锁等待与
  写入（`CachingMediaRepository.commitRefresh`），因此锁的持有期可以很长；同一 identity 的其他参与者、
  失效操作（`invalidateServer`）与替代生产者（ForceRefresh 顶替）都能在这两次取锁之间插入。
  原论证把「登记时取过一次锁」当成了「提交时锁必然空闲」，且以「尚未构造测试」推出「不可达」，
  两条都不成立。

  **CT.1a 的实际覆盖状态：可达，本单已通过确定性用例覆盖**（不再是「未构造」）：

  | 用例 | 构造的到达证据 | 断言要点 |
  |---|---|---|
  | `CachingMediaRepositoryTest.cancellationWhileWaitingForCoordinatorStateLockKeepsCoordinatorEntryPartial` | A（`DefaultMiss` 生产者）停在回源；B（`ForceRefresh`）在提交回调内被会话读取门挡住 ⇒ 该 identity 的 `state.mutex` 被 B 持有；放行 A 后门计数仍为 1 ⇒ A 未越过锁 | outcome=`cancelled`、`coordinator_enter` 有耗时且标 interrupted、`session_check`/`business_lock_wait`/`write` 均不存在、原 `CancellationException` 传播 |
  | `...generationRejectionAfterWaitingForCoordinatorStateLockCountsTheWaitInCoordinatorEntry` | 同上（独立 fixture）；B 持锁期间推进可控单调时间 | A 的 `coordinator_enter_ns` **恰好等于**该推进量；outcome=`rejected_generation`；回调未执行 |

  两条只证明**这是可达的等待形状**，**不证明真机实际发生过**同样的等待，也不构成对真机长尾的解释。
  等业务锁等待中取消**另有**既有覆盖（`cancellationWhileWaitingForBusinessLock...`）。
- **`people` 路径**：`refreshFavoritesPeople` → `writeCachedPersonList` 是工单未列举、核对后确认的真实写入路径，
  已按 `tx_only` 覆盖第一、二层并记录 `cache.timing.people_size`。
- **【已撤回：2026-09-27，CT.1b】§12「`RealPlaybackUseCase` 用的是另一个协调器实例」。** 下引为原陈述，
  **作为历史保留、但不再成立**：

  > 原始记录（CT.1，2026-09-26）：`RealPlaybackUseCase` 用的是**另一个协调器实例**
  > （`playbackCacheCoordinator`），不经本仓储 `commitRefresh`。

  **撤回原因（事实，已核对 `DataModule`）**：那里只创建**一个** `CacheInFlightCoordinator` 单例，
  并同时注入本仓储与 `RealPlaybackUseCase`——两者共用同一个实例。原陈述把「构造参数名不同」
  当成了「实例不同」。详见 §12 的原位更正。CT.1b **未**给播放解析的 `execute` 加记录，
  它在协调器里造成或承受的等待**仍是盲区**（`docs/stage-follow-ups.md` 已登记）。

## Consequences

- 提交端延迟第一次有了**可核对的分解**，而不是一个大区间。
- 代价是 `CachingMediaRepository` 的四个写入函数多了一个可空参数，四个 `cache.transaction` 调用点
  改为经 `timingTransaction` 包裹（事务仍在那里被调用一次，层级、锁范围、调度与取消行为不变）。
- 已知未覆盖面（第 12 节）是**记录在案的**，不是遗漏。CT.1a 后原先登记为「结构性不可达」的形状
  已改为「可达且有确定性用例覆盖」；仍未覆盖的只有第 12 节列出的**不带计时记录**的竞争写入点。
- **未做真机测量**：本单只交付测量能力与测试证据，不含真机样本。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-09-26 | v1.0 | 初始决策（CT.1）：测量单位、显式归属、事务层级记账、四层算术与余项、三种阶段状态、outcome 语义、不发 afterCommit、规模只记已有内存值、coverage 与无效测量、覆盖盲区、观测失败隔离、查看器兼容性 | 提交端延迟此前只有 `.12 → 终态` 一个笼统区间，无法归因（真机 13.1s / 12.3s / 5.2s）。见 `docs/fix-reports/cache-commit-timing.md` |
| 2026-09-27 | v1.1 | CT.1a 修订：父子补偿收尾**共用同一个终点**；规模键**同一尝试内累计**；`snapshot` **固定终点** + 先补收尾后算余项、终点不可得时不重试/不伪造并新增 `cache.timing.left_open`（第四种阶段状态）；余项只在父子组完整时生成；记录版本 `ct1` → `ct1a`；**撤回**「协调器入口等待中取消结构性不可达」并登记新覆盖；其余决策与结论**全部保留不变** | CT.1 交付后复核发现四处测量正确性问题：两次取时的父子收尾会让子项越出父项（固定步长时钟恰好抵消，原测试漏检）、`recordSize` 覆盖而非累计、`snapshot` 先算余项后补收尾导致阶段值与余项出自两套数据、以及那条以「未构造测试」推出「不可达」的错误论证。判据与证据见 `docs/fix-reports/cache-commit-timing.md` 的 CT.1a 节 |
| 2026-09-27 | v1.2 | CT.1a.1 补修：余项门控同时检查**父阶段自身**是否未收尾（`parent in unsettled`），并更正 §4/§5/§11 中「未收尾阶段不写值」的措辞，明确「已完成部分的累计 / 只有未收尾片段 / 从未进入」三种情况的区别；其余决策与结论**全部保留不变** | 验收层核验 CT.1a 时发现：`derive` 只查直接子项，父阶段「已收尾一次 → 重新打开 → 终点读数失败」时会用**上一轮的父项累计**减**两轮的子项累计**算出一个既不完整也不同源的余项（`body_other=20`），且旧措辞与「保留已完成片段累计」的实际行为矛盾。见同报告的 CT.1a.1 节 |
| 2026-09-27 | v1.3 | CT.1b 增补 §16：新增按 `execute` 调用归属的参与记录（`cache.participation.*`，版本 `cp1`）、六个边界与两层区间、缺失端点与结构门控、`produced=false ≠ joined`、调用级结果语义、与 CT.1 的不可配对关系、观测故障与发出位置、覆盖边界（membership 网络在记录之外、播放解析未覆盖）、P6 只证明形状可达、取时次数；**原位更正并撤回** §12「`RealPlaybackUseCase` 使用另一个协调器实例」 | 缺口：CT.1 只量 `commitRefresh` 内部，它在协调器里被调用前后的两段（登记 / 搭车等待 / 重新竞争 / 退出清理）完全没有记录，真机长尾若落在那里 CT.1 记录看起来仍正常；风险背景见 `docs/stage-follow-ups.md` 的「协调器连带等待风险」与「启动期缓存写入全局串行」两条。更正原因：`DataModule` 只创建**一个** `CacheInFlightCoordinator` 单例并同时注入仓储与 `RealPlaybackUseCase`，原陈述与生产装配证据矛盾。见 `docs/fix-reports/cache-commit-timing.md` 的 CT.1b 节 |
| 2026-09-27 | v1.4 | CT.1b.1 补修：§16.5 增加「遗漏退出」规则（`phase_unclosed:*`，与读数失败严格区分，首因与 `missing_boundaries` 语义不变）；新增 §16.12（三处补修的边界、观测保护范围与失败语义、真实取消叠加）；组件 KDoc 更正「不会抛异常」的越界措辞 | 验收层指出三处缺口：① `finish` 只按进入次数与可用读数算区间，**没有**检查「已进入阶段是否收到退出观测」，漏掉 `exitCommit()` 会产出不完整却未标 invalid 的记录；② 观测保护只覆盖时钟调用，`finish` 作为实参先于 `logParticipationSummary` 的 try/catch 求值，快照生成抛出会顶替业务异常；③ 只有「时钟抛取消」的替身，没有真实业务取消的用例。见 fix report 的 CT.1b.1 节 |
| 2026-09-29 | v1.5 | CT.4 增补：§12 追加**带日期的补充**（原文与更正逐字保留），登记第四个持锁写入点之外的三个接入点自本日起有独立记录（`cache.write_lock.*`，版本 `cwl1`，详见 ADR-0048 决策 28m），并明确仍未覆盖驱动旁路写入、仍不能识别持锁者与排队根因；**未修改** §1–§16 的任何决策、字段语义或测量口径 | 真机（CT.3c）启动批次仍有中位约 4788.68ms 的业务锁等待，而 §12 表里除 `commitRefresh` 外的三个持锁写入点完全没有计时，无法区分四类写入各自的等待与持锁。本单只补观测与测试，不做任何优化。见 `docs/fix-reports/cache-commit-timing.md` 的 CT.4 节 |
| 2026-09-29 | v1.6 | CT.4.1（**CT.4 验收前补正**）：§12 的 2026-09-29 补充下追加同日期补正段——四个**边界坐标**纳入记录（`cache.write_lock.*_ns`，版本仍为 `cwl1`，契约见 ADR-0048 决策 28m「十一」），并写清「能核对同锁区间重叠 / **不能**据此判断持锁者内部的 SQL、驱动等待或调度，**不应**要求 `A.lock_call_end ≤ B.body_enter`」；§1–§16 与 CT.4 初版补充的原文**全部保留未改** | 缺口：CT.4 初版把边界读数留在记录内部、只输出差值，同一把锁上不同尝试没有共同时间轴位置，无法核对重叠关系——这阻断本记录用于排队归因的目的。补正只扩展字段集，不改四条边界、三个区间、未进入不伪造、缺失不补 0 的任何语义；负向证据（少输出端点 / 逐条归零）见 `build/cache-commit-timing/ct4/revision-1/` |
