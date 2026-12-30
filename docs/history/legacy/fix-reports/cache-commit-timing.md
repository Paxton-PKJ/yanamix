# 修复报告：缓存提交耗时归因（CT.1）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/fix-reports/cache-commit-timing.md`，原SHA`572070d291f875ef08ee2cdfdde7e2e66256b6454368e7d01fcb2c0911d896df`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[request-cache-lifecycle.md](../../../development/data/request-cache-lifecycle.md)、[logging.md](../../../development/logging.md)、[quality.md](../../../development/quality.md)。


<!-- migration-source-review:start -->
> **来源裁定（2026-10-03，基线 3c5a8541）**：本报告全文保留，现行知识归[存储](../../../development/data/local-membership.md)、[请求](../../../development/data/request-cache-lifecycle.md)、[日志](../../../development/logging.md)与[质量](../../../development/quality.md)；历史命令、旧Stage/Trellis任务与合并授权不自动恢复。关联ADR/计划仅按本批列明条款核对，不整体标为已迁移。
>
> 全文按CT.1→1a→1a.1→1b→1b.1→4/4.1→5a/5b及后续接入读取。ct1a阶段、cp1参与、cwl1锁尝试单位不同；缺键/未收尾/部分累计不补零，观测保护不吞业务。§18.2写锁汇总不在参与任何区间过宽：当前发送在c2后、t2前，仍计入cp1.post_commit/produce/total。§18的§18.8引用应按实际§19的CT.4.1定位。原无XML变异、错误复测计数、trace身份混淆、混合源码/覆盖副本偏差均保留。CT.4.1后已有29条cwl运行记录，不再整体称无真机；但累积等待不是墙钟，CT.5a ROLLBACK中位收益不是生产收益。
>
> 本批只核文档、选定当前源码/断言及Git身份，未重跑Gradle/native、复算历史XML/性能或读取私人数据库/日志。旧功能树相关build证据根原路径当前不可用，不推断其他备份不存在；具体范围与差异见迁移工作记录和映射。
<!-- migration-source-review:end -->

对应 ADR：[ADR-0075](../adr/0075-cache-commit-timing-attribution.md)、
[ADR-0048](../../../adr/0048-log-label-taxonomy.md) 的「28k 修订」。
证据目录：`build/cache-commit-timing/ct1/`（不入库）。

## 1. 工单条款 → 代码 → 测试映射

| 工单条款 | 代码落点 | 测试 |
|---|---|---|
| §1 测量单位 = 一次 `commitRefresh` | `CachingMediaRepository.commitRefresh` 入口建记录、出口收尾 | `successfulItemsCommitEmitsExactlyOneTimingSummary` |
| §3.1 显式传递记录对象 | `commitRefresh(context, path, write: (CacheCommitTiming) ->)`；四个写入函数加可空参数 | `separateAttemptsDoNotShareTimingStateAndMaterializerBypassProducesNone` |
| §3.1 材料器旁路不传记录 | `materializeEpisodeSummaryFromCachedSeries` 调用 `writeCachedItems` 时不传 | 同上 |
| §3.3 事务层级归属（深度记账） | `CacheCommitTiming.beginTransactionEnter/enterTransactionBody/leaveTransactionBody`、`CachingMediaRepository.timingTransaction` | `onlyTheOutermostTransactionOwnsTheSecondLayer`、`membershipCommitKeepsSecondLayerOnTheOuterTransactionOnly` |
| §4.1 独立单调时钟 | `currentMonotonicNanos()` + 构造参数 `monotonicClock` | 全部计时用例都注入 `StepNanoClock` |
| §4.1 先纳秒后格式化 | `snapshot()` 全程纳秒，`totalMs` 只用整数除显示 | `everyTimingKeyMatchesTheStepClockExactly` |
| §4.2 三种阶段状态 | `open`/`close`/`closeIfOpen`/`measure` + `interrupted` 集合 | `enteredInterruptedAndNeverEnteredAreThreeDistinctStates`、`phasesLeftOpenAreClosedAtSnapshotAndFlagged` |
| §4.3 余项与负余项 | `residual()`：不做 `coerceAtLeast(0)`，负值记 `negative_remainder:*` | `negativeRemainderIsReportedInsteadOfBeingClampedToZero` |
| §5 第一层四子项 + unaccounted | `commitRefresh` 的 `coordinator_enter/session_check/business_lock_wait/write` 区间 | `everyTimingKeyMatchesTheStepClockExactly`、`sessionRejection...`、`generationRejection...` |
| §5 第二层三子项 + write_other | `timingTransaction` 的 `tx_enter/tx_body/tx_exit` | `transactionEnterFailure...`、`commitFailureKeepsBodyAndExitPhases` |
| §5 第三层（items 事务体） | `writeCachedItems` 内 `body_rows/reproject/retire_versions/gc_scope_total/gc_commits/metadata` | `everyTimingKeyMatchesTheStepClockExactly` |
| §5 第四层（作用域 GC 四项） | `deleteUnreferencedMediaItemsAndImages` 内四个 `measureOrRun` | 同上 |
| §5 不用 afterCommit 切纯 COMMIT | 未注册任何 `afterCommit`；`tx_exit` 起点在事务 lambda 退出处 | `commitFailureKeepsBodyAndExitPhases`、`listenerFailure...` |
| §6 独立命名空间 `cache.timing.*` | `LogContext` companion 新增 30 个键常量 | `timingRecordsOnlyAvailableSizesAndNoGcAffectedRows`、`timingCoverageIsStatedPerWritePath` |
| §6 调用级 outcome 五取值 | `CommitAttemptOutcome` + `commitRefresh` 出口分支 | 五个 outcome 各有用例 |
| §6 规模只记已有内存值 | `recordSize(...)`；`previous_media_ids_size` 仅在 `replaceSnapshot` 时写 | `timingRecordsOnlyAvailableSizesAndNoGcAffectedRows` |
| §6 不记录 GC 删除行数 | 未新增任何 affected-rows 字段 | 同上（断言不存在该类键） |
| §7 每条尝试恰好一条汇总 | `logCommitTimingSummary` 在正常路径与异常路径各调用一次 | `successfulItemsCommitEmitsExactlyOneTimingSummary`、`failingSummaryLogger...` |
| §7 不在事务内逐段发日志 | 全部阶段只写内存记录，出口才发一条 | `everyTimingKeyMatchesTheStepClockExactly`（步长数证明了没有额外取时/日志） |
| §7 测量自身失败隔离 | `guard`/`noteInvalid`（记录侧）+ `try/catch`（日志侧） | `clockFailureDoesNotChangeBusinessResultAndIsFlagged`、`failingSummaryLogger...` |
| §7 查看器兼容性 | 不写 `refresh.status`/`cache.result`/`cache.commit` | `timingSummaryCoexistsWithCommitBreadcrumbAndRefreshTerminal`、`BuildLogTreeTest.commitTimingSummaryDoesNotChangeGroupingLabelsOrTerminal` |

## 2. SQL / 事务保持性证据

**未新增、未修改任何 SQL 文本、顺序或次数**：`.sq` 与生成文件零改动（`git status` 只有
`CachingMediaRepository.kt`、`LogContext`（`LogEntry.kt`）、测试与文档）。
`writeCachedItems` 内四条 GC 语句的**相对顺序与参数**逐字保持，只是在外面包了取时：

```
gc_contribution → cachedMediaItemContributionQueries.deleteUnreferenced...
gc_media_item   → cachedMediaItemQueries.deleteUnreferenced...
gc_user_state   → cachedMediaUserStateQueries.deleteUnreferenced...
gc_image        → deleteUnreferencedImages(scope)
```

**事务层级不变**：四个 `cache.transaction` 调用点一个不删、一个不加，位置不变；`timingTransaction`
只在它外面加了取时与收尾，事务仍在那里被调用**一次**，线程、嵌套关系、锁范围与取消行为不变。
membership 的内层仍是嵌套事务（SQLDelight 对 `enclosing != null` 不发物理语句），
`membershipCommitKeepsSecondLayerOnTheOuterTransactionOnly` 断言语句序列里**没有 SAVEPOINT**。

**未新增超时、阈值、采样率、条数上限或重试**：新增代码里没有 `withTimeout`、没有计数器上限、
没有条件跳过。唯一的「不做」分支是「记录为空时不取时」（`measureOrRun`），它照常执行业务语句。

## 3. 各类失败、取消与嵌套

| 场景 | 注入方式 | 断言要点 | 用例 |
|---|---|---|---|
| 会话身份拒绝 | 在飞请求期间改存储会话 | `coordinator_enter`+`session_check` 在；`business_lock_wait`/`write`/`tx_*` **不在**（不是 0）；coverage=`none` | `sessionRejectionRecordsCoordinatorAndSessionCheckOnly` |
| generation 拒绝 | 在飞请求期间 `invalidateServer` | 只有 `coordinator_enter`；回调内阶段全不在 | `generationRejectionRecordsCoordinatorEntryWithoutCallbackPhases` |
| 等业务锁被取消 | 另一协程持锁（测试侧 SQL 门卡在事务内），取消被测协程 | outcome=`cancelled`、`business_lock_wait` 有耗时且列进 `interrupted`、无 `write`/`tx_*`、原 `CancellationException` 传播 | `cancellationWhileWaitingForBusinessLockKeepsPartialPhaseAndSkipsWrite` |
| BEGIN 失败 | `SerializedWriteSqliteDriver` 的 `connect` 接缝注入 JDBC 代理，`BEGIN IMMEDIATE TRANSACTION` 抛 `SQLException` | `tx_enter` 有耗时并 interrupted；`tx_body`/`tx_exit` 不在；原异常 message 保留 | `transactionEnterFailureKeepsTxEnterAndDropsBodyAndExit` |
| COMMIT 失败 | 同接缝，`END TRANSACTION` 抛 `SQLException` | `tx_body`+`tx_exit` 都有值，`tx_exit` interrupted；原异常保留 | `commitFailureKeepsBodyAndExitPhases` |
| 事务体抛异常 | 测试侧对目标表建 `RAISE(ABORT)` 触发器 | `tx_body` 部分耗时、`tx_exit` 覆盖回滚与清理 | `transactionBodyFailureKeepsPartialBodyAndExitPhases` |
| 提交后通知抛异常 | 测试侧注册抛异常的查询 listener | outcome=`failed` 而**数据已落库**（实证 `failed ≠ 未提交`） | `listenerFailureAfterCommitIsRecordedAsFailedWhileDataIsCommitted` |
| 嵌套 membership | 真实 `synchronizeLibraryMembership` | 第二层只在外层；内层 items 的第三/四层在外层事务体内；`body_other` 非零（详情写入与对账） | `membershipCommitKeepsSecondLayerOnTheOuterTransactionOnly` |

## 4. 交付时发现的实现缺陷（绿轮回归捕获，已修）

**`timing?.measure(phase) { 既有语句 }` 会连语句一起跳过。** 安全调用短路时 lambda 根本不执行，
于是 `materializeEpisodeSummaryFromCachedSeries`（`timing == null` 的旁路）经 `writeCachedItems` 时
不再 `reprojectMediaRoots`、不再 `retireOlderQueryVersions`、不再执行作用域 GC、不再写 metadata，
后续 browse 的作用域 GC 遂把派生摘要整行删掉。

- **捕获方式**：绿轮全量回归（4 条既有用例确定性转红，隔离重跑同样红 → 非既有 flaky）。
  完整证据见 `build/cache-commit-timing/ct1/green/regression-note.md`。
- **修复**：新增 `CacheCommitTiming?.measureOrRun(phase) { ... }`——接收者为空时**照常执行 block**，
  只跳过取时；所有「包裹既有语句」的取时一律走它。`?.open/?.close/?.recordSize` 无 lambda，无同类风险。
- **教训**：这类缺陷不会被「新增功能的测试」发现——新增用例只跑 `timing != null` 的路径。
  它是被**既有语义的保持性断言**抓到的。

## 5. 覆盖盲区清单（交付要求 §1）

`grep -rn "cacheWriteMutex" shared/data/src/commonMain/` 的全部持锁写入点（行号为交付时工作区）：

| 位置 | 行 | 计时覆盖 |
|---|---|---|
| `commitRefresh`（唯一插桩点） | `CachingMediaRepository.kt:2654` | **有** |
| `cacheItemLibraryAttribution`（归属写入） | `:1073` | 无 |
| `writeCachedDetail`（详情写） | `:1964` | 无 |
| `writeCachedPersonDetail`（人物详情写） | `:2125` | 无 |

不经本次尝试计时、但会竞争驱动写锁的写入者：`PendingOperationStore` 入队、成员投影写入、
~~`RealPlaybackUseCase` 的 `playbackCacheCoordinator`（**另一个协调器实例**）~~。

> **【已更正：2026-09-27，CT.1b】** 上面这句里的「另一个协调器实例」**不成立**，原文保留划线以便对照。
> `DataModule` 只创建**一个** `CacheInFlightCoordinator` 单例，并同时注入本仓储与 `RealPlaybackUseCase`；
> 它的 `playbackTracksCache.write` 也经**同一个** `YanamixCache`。更正后的完整事实、证据行号与
> 仍未覆盖的范围见 ADR-0075 §12 与本文 §16。

⇒ **`business_lock_wait_ns` / `tx_enter_ns` 偏大只能说明本次尝试等了多久，不能从计时记录推断是
哪一方挡住了它。** 已在 ADR-0075 §12 与 `docs/stage-follow-ups.md` 登记。

## 6. 事务根与嵌套归属依据

- `commitRefresh` 一次调用 = 一次尝试；第二层归**本次尝试实际拥有的最外层** `cache.transaction`。
- 四个写入函数的调用结构：`refreshLibraries/refreshBrowse/refreshWatchHistory/refreshFavorites/refreshFavoritesPeople/refreshGenres`
  的 write lambda 里各自一次 `cache.transaction`；membership 的 write lambda 里是外层
  `cache.transaction`，其中再调 `writeCachedItems`（内层嵌套）。
- 深度只在进入过本对象的调用链内计数，**不冒充任意 SQLite 连接的真实事务状态**（ADR-0075 §3）。

## 7. SQLDelight 顺序与生成 API 的出处

- `build/sqlite-concurrency-spike/docs/_extract/Transacter.kt`（2.0.2）：
  `BaseTransacterImpl.postTransactionCleanup` 在成功路径先 `driver.notifyListeners(...)`，
  再 `transaction.postCommitHooks.forEach { it.invoke() }`；`TransacterImpl.transactionWithWrapper`
  在 `finally` 里先 `transaction.endTransaction()` 再 `postTransactionCleanup`。
  ⇒ `afterCommit` 晚于通知，切不出纯 COMMIT；本单合并为 `tx_exit`。
- `build/sqlite-concurrency-spike/docs/_extract/JdbcDriver.kt`：`newTransaction()` 只在
  `enclosing == null` 时 `connection.beginTransaction()` ⇒ 嵌套事务无物理语句。
- 生成 API 现状：GC 删除方法返回 `Unit`，`SqlDriver.execute` 的返回值不经生成方法暴露 ⇒ 删除行数不可得。

## 8. 各层算术与 coverage

见 ADR-0075 §4 / §11 的层级表。`coverage` 取值与适用路径：

| 路径 | coverage | 第三层 |
|---|---|---|
| items（Browse / WatchHistory / Favorites 媒体路径） | `items_body` | 六项 + `body_other` |
| membership | `membership_body` | 内层 items 的第三/四层归入外层事务体；详情写入与对账落在 `body_other` |
| libraries / genres / people | `tx_only` | **不插桩**；`body_other == tx_body`（整段都未细分） |
| 未进任何被插桩事务（拒绝 / 提交前失败） | `none` | — |

**未插桩 ≠ 该路径没有 GC**：libraries/genres 也调用 `deleteUnreferencedImages`，只是本单不为它们细分。

## 9. 完整示例 extras

`build/cache-commit-timing/ct1/examples.txt`（由一次性证据用例从真实执行中 dump，运行后该用例已移除；
每个场景的汇总条数都是 1）。摘录两例：

成功 / items（步进时钟，`clockReads=36`）：

```
message=缓存提交阶段耗时：Browse completed（DefaultMiss），共 35ms
level=Verbose tag=CachingMediaRepository
cache.identity=313ef8d0  cache.kind=Browse  cache.intent=DefaultMiss
cache.timing.version=ct1  cache.timing.path=items  cache.timing.outcome=completed
cache.timing.coverage=items_body  cache.timing.last_phase=tx_exit_ns
cache.timing.total_ns=35000000
  coordinator_enter_ns=1000000  session_check_ns=1000000
  business_lock_wait_ns=1000000 write_ns=27000000   unaccounted_ns=5000000
  tx_enter_ns=1000000  tx_body_ns=21000000  tx_exit_ns=1000000  write_other_ns=4000000
  body_rows_ns=1000000 body_reproject_ns=1000000 body_retire_versions_ns=1000000
  gc_scope_total_ns=9000000 gc_commits_ns=1000000 body_metadata_ns=1000000 body_other_ns=7000000
  gc_contribution_ns=1000000 gc_media_item_ns=1000000 gc_user_state_ns=1000000
  gc_image_ns=1000000 gc_scope_other_ns=5000000
cache.timing.items_size=1  items_write_calls=1
cache.timing.previous_media_ids_size=0  retired_media_ids_size=0
cache.timing.detail_protected_media_ids_size=0  locally_owned_media_ids_size=0
```

取消 / 等业务锁（真实时钟，非步进）：

```
message=缓存提交阶段耗时：Libraries cancelled（ForceRefresh），共 11ms
cache.timing.outcome=cancelled  cache.timing.error_kind=JobCancellationException
cache.timing.coverage=none  cache.timing.last_phase=business_lock_wait_ns
cache.timing.interrupted=business_lock_wait_ns
cache.timing.coordinator_enter_ns=13100  session_check_ns=61300
cache.timing.business_lock_wait_ns=11083400  cache.timing.total_ns=11227400
（无 write_ns / tx_* —— 未进入，不是 0）
```

失败 / BEGIN 失败：`outcome=failed`、`error_kind=SQLException`、`tx_enter_ns` 有值、
`interrupted=tx_enter_ns,write_ns`、**无 `tx_body_ns` / `tx_exit_ns`**。
失败 / COMMIT 失败：`tx_body_ns` 与 `tx_exit_ns` 都有值、`interrupted=tx_exit_ns,write_ns`。
拒绝（会话 / generation）：只有 `coordinator_enter_ns`（后者连 `session_check_ns` 都没有），
`coverage=none`；**未进入的阶段一个键都不写**。

## 10. 测试与验证

| 轮次 | 命令要点 | GRADLE_EXIT | 结果 |
|---|---|---|---|
| 基线（HEAD `50661036`） | 三模块 `--rerun-tasks --no-build-cache --continue` | 0 | data 37 套/632 例/0 红，api 8/58/0，log-viewer 8/60/0 |
| 绿轮 | 同上（修复 §4 缺陷之后） | 0 | data 37 套/**657**/0，api 8/58/0，log-viewer 8/**61**/0 |
| 终版 | 同上 + `:shared:data:compileAndroidMain`、`:shared:platform:api:compileAndroidMain` | 0 / 0 | data **657/0**，api **58/0**，log-viewer **61/0**；两个 Android 编译任务 `BUILD SUCCESSFUL` |

XML 一律用解析器统计（`count_xml.py`，不做正则匹配）；每轮开跑前先清掉 `test-results`
目录，避免编译失败时读到上一轮 XML 造成假绿。逐轮日志与 XML 见
`build/cache-commit-timing/ct1/{baseline,green,final}/`。

新增用例：`:shared:data` 组件层 9 例（`CacheCommitTimingTest`，commonTest）+ 仓储集成 16 例；
`:shared:feature:log-viewer` 1 例（`BuildLogTreeTest.commitTimingSummaryDoesNotChangeGroupingLabelsOrTerminal`）。
657 = 632 + 9 + 16；61 = 60 + 1。

**测试自身可查库**（`fixture.driver.singleLong(...)` 直接读临时库验证结果），
**生产测量路径未新增任何 SQL**。

### 测量自身开销的量级

由 `StepNanoClock.reads` 实测：一次 items 路径成功尝试取时 **36 次**（数量级：几十次），
与阶段数同阶（22 个阶段键，多数阶段开关各取时一次）。新增日志：**每次尝试 1 条** Verbose。
**不宣称测量没有开销**；本单不要求证明性能零影响。

## 11. 变异结果

每轮串行、只改一个行为，跑完立即恢复源码并逐字节核对（`run_mutation.py` 内断言）。
驱动脚本：`build/cache-commit-timing/ct1/mutations/run_mutation.py`，逐轮记录 `C*.txt` / `C*.log`。
**12 轮全部出现预期红。**

| 编号 | 变异（单一行为） | 落点 | 用例过滤 | GRADLE_EXIT | 实际红集合 |
|---|---|---|---|---|---|
| C1 | 业务锁等待起点放到锁内 | `commitRefresh` | T2、T4 | 1 | `cancellationWhileWaitingForBusinessLock...` |
| C2 | `tx_enter` 与 `tx_body` 边界错位（`tx_body` 起点挪到体尾） | `CacheCommitTiming.enterTransactionBody` / `leaveTransactionBody` | T2 | 1 | `everyTimingKeyMatchesTheStepClockExactly` |
| C3 | 全局 GC 同时计入作用域 GC（双重计时） | `writeCachedItems` | T2 | 1 | 同上（`gc_scope_total_ns` ≠ 9×步长） |
| C4 | 未进入阶段写 0 | `CacheCommitTiming.snapshot` | T3a、T3b、T5、T12 | 1 | 四条全红 |
| C5 | 已开始但失败的阶段不收尾 | `CacheCommitTiming.closeIfOpen` | T5、T6×3 | 1 | 四条全红 |
| C6 | 取消记成 `failed` | `commitRefresh` | T4 | 1 | `cancellationWhileWaitingForBusinessLock...` |
| C7 | 嵌套事务重复记录第二层 | `CacheCommitTiming.beginTransactionEnter` | T7 | 1 | `membershipCommitKeepsSecondLayerOnTheOuterTransactionOnly` |
| C8 | 一次尝试发两条汇总 | `commitRefresh` | T1 | 1 | `successfulItemsCommitEmitsExactlyOneTimingSummary` |
| C9 | 等待中取消丢弃已耗时长 | `CacheCommitTiming.closeOpen` | T4 | 1 | `cancellationWhileWaitingForBusinessLock...` |
| C10 | 重复阶段覆盖前值而非累计 | `CacheCommitTiming.closeOpen` | 组件层重复阶段用例 | 1 | `repeatedSubPhasesAccumulateAcrossCalls` |
| C11 | 计时记录跨尝试共享（改成仓库字段并复用） | `CachingMediaRepository` | T8 | 1 | `separateAttemptsDoNotShareTimingStateAndMaterializerBypassProducesNone` |
| C12 | 汇总日志异常覆盖业务结果（catch 改成 rethrow） | `logCommitTimingSummary` | T11 | 1 | `failingSummaryLoggerDoesNotChangeBusinessResultOrOriginalException` |

**与工单预设落点的偏差（一条）**：C1 只被 T4 捕获，**T2 未红**。原因是 T2 走的是无竞争的提交
（`cacheWriteMutex` 空闲），把等待起点挪到锁内不会改变其**步长数**——等待时长为零时测不到差别。
「等待中取消」才是这条变异的可观察面，故 T4 是正确且充分的落点；工单写「T2/T4」时尚未区分
「有竞争 / 无竞争」两种路径。C2–C12 与工单预设一致。

## 12. 未验证事项与已知限制

- **未做真机测量**：本单只交付测量能力与测试证据，不含任何真机样本，故不得据此宣称性能改善，
  也不得宣称 GC 是或不是主要瓶颈。
- **已做 Android 编译、未做 Android/Desktop 真机测量**。
- **「协调器入口等待中取消」结构性不可达**（ADR-0075「已登记偏差」），未构造该形状的用例。
- **GC 删除行数不可得**，未记录该维度。
- **`people` 路径**是工单未列举、核对后补上的真实写入路径，按 `tx_only` 覆盖。

## 13. CT.1a（2026-09-27）：测量正确性修补

对应工单 CT.1a；ADR：[ADR-0075](../adr/0075-cache-commit-timing-attribution.md) 的 v1.1 修订与
[ADR-0048](../../../adr/0048-log-label-taxonomy.md) 的「28k 修订」第七条。证据目录 `build/cache-commit-timing/ct1a/`（不入库）。

CT.1 虽已提交，但**暂不标记为完全验收**：已有重跑结果（data 38 套 / 657 例 / 0 失败，api 8 / 58 / 0，
log-viewer 8 / 61 / 0）不能替代对已确认测量缺陷的修正。CT.1a 只修**测量正确性**与**撤回错误结论**：
不改 SQL 文本/次数/顺序，不改事务层级、锁范围、调度与取消行为，不做性能优化，不新增生产超时/阈值/
采样率/条数上限/重试，不为测试新增生产开关或钩子。

### 13.1 四个问题的成因、后果与修正

| # | 问题 | 成因 | 后果（实测） | 修正 |
|---|---|---|---|---|
| 1 | 父子补偿收尾各自取时 | `leaveTransactionBody` 先 `closeIfOpen(tx_body)`、再逐个 `closeIfOpen(body_rows)`，**两次各读一次时钟** | 子项终点晚于父项：`body_rows` 越出 `tx_body` 区间、`body_other` 为负（旧实现实测 `body_rows=10000`、`tx_body=6000`） | 父子**共用事务体退出那一刻的唯一一次读数**（新增 `closeOpenAt(phase, endNs, …)`），且没有任何阶段需要收尾时不取时 |
| 2 | 规模字段覆盖而非累计 | `recordSize` 直接 `sizes[key] = value` | 同一尝试内多次 `writeCachedItems` 只剩最后一次的规模（7 与 11 → 只留 11） | 同一尝试内同一键**累计求和**；累加在转 Long 之后做；不同键独立、未记录键省略、显式 0 与未记录可区分 |
| 3 | snapshot 先算余项、后补收尾 | 顺序是「取 total 终点 → 生成阶段值与余项 → 补收尾（**重新取时**并更新阶段值）→ 余项不重算」 | 阶段值与余项出自两套数据；补收尾多读时钟（A3 场景实测 10 次而非 8 次）；`body_other` 未按最终值生成 | `snapshot` **只读一次时钟**，它同时是 `total_ns` 终点与补收尾终点；顺序固定为「固定终点 → 记下未收尾阶段 → 补收尾 → 从最终累计值生成阶段值 → 再算余项」 |
| 4 | 「协调器入口等待中取消结构性不可达」 | 把「登记参与者时取过一次 `state.mutex`」当成「提交时该锁必然空闲」，并以「尚未构造测试」推出「不可达」 | 该形状被错误登记为不可达、无任何覆盖 | **撤回该结论**（ADR-0075「已登记偏差」保留原记录），并用两条确定性用例覆盖（见 13.5） |

配套修正：

- **`closeOpen` 先取时再摘除**：取时失败时保持「打开」状态，交给 `snapshot` 用固定终点收尾或明确报成
  未收尾，而不是让一个**已经进入过**的阶段凭空变成「从未进入」。
- **新增 `cache.timing.left_open`**：快照时仍打开、且**未能收尾**的阶段名单（只有终点读数失败时才可能
  出现）。名单里的阶段可能保留着**已完成部分的累计**（不是「无值」的同义词，见 CT.1a.1 节）；
  `invalid_reason` 只保留**首个**原因，`clock_error` 会顶掉遗留阶段名单，故必须单独成键。
- **余项只在父子组完整时生成**：父项有值、且该层没有未收尾子项时才输出余项；把缺失片段按 0 算出来的
  余项会冒充完整。**CT.1a.1 补修**：门控还须看**父项自身**是否未收尾——父项在名单里时它的累计可能
  来自上一轮，与子项根本不同源。
- **记录版本 `ct1` → `ct1a`**：`*_size` 的语义由覆盖改为累计、并新增 `left_open`，消费方需要能区分两类记录。
- **两处纯换行修正**：`CacheCommitTiming.kt` 中 KDoc 与 `CommitWritePath` 声明原本连在同一行；
  `BuildLogTreeTest.kt` 中一个测试函数的左花括号与注释连在同一行。同批把该测试里的记录版本字面量
  由 `ct1` 更新为 `ct1a`（它只是样本 extras 的一个值，不参与查看器断言）。

### 13.2 补偿收尾点审计（工单 §2）

审计范围为所有「可能关闭某个阶段」的收尾点，判据是**该收尾点是否可能同时关闭一对父子阶段**：

| 收尾点 | 位置 | 可能同时打开的父子 | 同类问题 | 处理 |
|---|---|---|---|---|
| `measure` 的 `finally` | `CacheCommitTiming.measure` | 否（只关自己那一个阶段） | — | 不改 |
| `leaveTransactionBody` | `CacheCommitTiming.kt` | **是**：`tx_body`（父）+ `body_rows`（子） | **有** | 改为共用退出终点 |
| `timingTransaction` 成功 / 异常 / BEGIN 失败三分支 | `CachingMediaRepository.timingTransaction` | 否：`tx_enter` / `tx_body` / `tx_exit` 互不重叠（同层兄弟），且父项 `write` 在它们全部收尾之后才关闭 | 无 | 不改 |
| `commitRefresh` 的 `CoordinatorEnter` 收尾（回调起点与出口） | `CachingMediaRepository.commitRefresh` | 否：三处都在子阶段打开之前收尾 | 无 | 不改 |
| `commitRefresh` 异常分支的 `CoordinatorEnter` 收尾 | 同上 | 否：回调内的子阶段由各自的 `finally` 先收；异常到达此处时它们已收尾 | 无 | 不改 |
| `BusinessLockWait`、`Write` 的 `finally` | `CachingMediaRepository.commitRefresh` | 否：单阶段；`write` 在 `tx_*` 收尾之后 | 无 | 不改 |
| `snapshot` 遗留阶段收尾 | `CacheCommitTiming.snapshot` | **是**：可能同时含父子（如 `tx_body` + `body_rows`） | **有** | 改为固定终点 + 先收尾后算余项 |

只修了两处同类测量问题，**未调整任何业务控制流**。

### 13.3 收尾方案与对应变异（工单 §2 / §8 M1）

采用**方案 B：父子共用同一个明确的结束时间点**（而不是「子先父后各取一次时」）。理由：共用终点后
「子不越出父」由构造保证，不依赖两次读数的先后，也不依赖时钟单调。M1 因此破坏**共同终点契约**——
让子项改用父结束之后的**新读数**；只交换两个使用同一终点的关闭顺序仍是对的，不作为变异。

### 13.4 脚本时钟为何能发现原测试遗漏（工单 §2 A1）

设子项起点比父项晚 ε、收尾时两次读数相隔 δ。旧实现给出

```
tx_body   = ε + δ₁
body_rows = δ₁ + δ₂        ⇒  body_other = ε − δ₂
```

**固定步长时钟下 ε = δ₂**，`body_other` 恰好为 0，「子项越出父项」被抵消——这正是原用例漏检的原因。
A1 用**不等间隔**步进时钟（起点间隔 `1_000`、收尾间隔改到 `5_000`），于是旧实现确定性地给出
`body_rows=10000 > tx_body=6000`、`body_other=-4_000`，而新实现给出 `tx_body=6_000`、`body_rows=5_000`、
`body_other=1_000`（= 父子起点之差），且两类实现取时次数不同（新 9 次 / 旧 10 次）。

### 13.5 快照固定终点与失败处理（工单 §4）

**A3（终点可用）**——脚本读数：`tx_body` 起点 `4_000`、`body_rows` 起点 `7_000`、快照终点 `8_000`，
事务体内另有一个正常结束的 `body_reproject`（`1_000`）。断言：

| 断言 | 期望 | 旧实现 |
|---|---|---|
| 快照取时次数 | `8`（只读一次终点，补收尾不再取时） | `10` |
| `tx_body` / `body_rows` | `4_000` / `1_000`（收在同一终点：`4_000+4_000 == 7_000+1_000`） | `5_000` / `3_000` |
| 已完成片段 `body_reproject` | `1_000`（保留） | `1_000` |
| `body_other` | `2_000`（**基于补收尾后的最终阶段值**） | 不存在（父项当时还没有值） |
| `total_ns` / `unaccounted_ns` | `7_000` / `7_000` | `7_000` / `7_000` |
| `invalid_reason` / `interrupted` / `left_open` | `phase_left_open:tx_body_ns,body_rows_ns` / 两者 / 空 | 同（但阶段值错） |

**A4（终点读数失败）**——构造：`body_rows` 先完整测到一次（`60`），`body_reproject` 在收尾时取时失败
（保持打开、无值），`body_metadata` 正常（`30`），`tx_body` 正常收尾（`270`），随后 `body_rows` **第二次
打开**且未收尾；快照的终点读数抛异常。断言：

| 断言 | 期望 |
|---|---|
| 取时次数 | 比失败前只多 1 次（**不重试时钟**） |
| `invalid_reason` | `clock_error:IllegalStateException`（首个原因保留，不被遗留阶段顶替） |
| `phaseValues` | `body_rows=60`、`tx_enter=20`、`tx_body=270`、`body_metadata=30`（**已测得的值全部保留**） |
| `body_reproject` | **不在** `phaseValues` 里（无已完成片段 ⇒ 不输出虚构耗时） |
| `total_ns` / `unaccounted_ns` | 都不存在（终点不可得 ⇒ 不伪造 total、不算依赖它的余项） |
| `body_other` | **不存在**（`tx_body` 组里有未收尾子项 ⇒ 不把缺失片段按 0 算成看似完整的余项） |
| `interrupted` | 空（那里只列**有耗时**的中断阶段） |
| `left_open` | `body_reproject_ns,body_rows_ns`（未收尾阶段必须可诊断） |
| 异常 | 不抛出（测量异常不外泄、不改变业务结果） |

> 上表是**按脚本读数推出的记录内容**，与 A3/A4 的等式断言逐一对应；本轮**未**为这两个场景做运行时
> dump（CT.1 的 `examples.txt` 那种一次性证据用例），故不把上表当作执行输出。

### 13.6 协调器入口等待：撤回错误结论并补上覆盖（工单 §5）

**事实**：登记参与者时取过 `state.mutex`，不代表提交时它仍空闲。`commitIfCurrent` 的回调在
`state.mutex.withLock` **内**执行，回调里含会话校验、业务锁等待与写入；同一 identity 的其他参与者、
`invalidateServer` 与替代生产者都能在这两次取锁之间插入。原论证不成立，且「尚未构造 → 不可达」
本身不是有效推理。ADR-0075 保留原结论作为历史并标记撤回。

**构造（两条用例共用同一形状，各自独立 fixture）**：

1. A 以 `DefaultMiss` 成为生产者，停在**回源**（`firstNetworkEntered`）；
2. B 以 `ForceRefresh` 替代 A；B 的回源返回**前**武装会话读取门，于是 B 在提交回调内被挡在
   `settingsStore.readString("emby.servers")` 上——回调由 `CacheInFlightCoordinator.execute` 在
   `state.mutex.withLock` 内调用，**门被命中即证明该 identity 的 `state.mutex` 正被 B 持有**；
   回源返回到提交回调之间没有别的会话读取（`refreshLibraries` 只再取一次业务时钟），故被挡的必是回调内那一次；
3. 放行 A 的回源并 `runCurrent()`：A 只能停在 `commitIfCurrent` 的取锁处；此时门计数仍为 `1`
   （A 若越过锁进入回调会再次命中同一道门）；
4. 结果：

| 用例 | 断言 | 结果 |
|---|---|---|
| `cancellationWhileWaitingForCoordinatorStateLockKeepsCoordinatorEntryPartial`（A5） | 取消 A：outcome=`cancelled`、`error_kind=JobCancellationException`、`coordinator_enter_ns` 恰为一个步长且列进 `interrupted`、`session_check`/`business_lock_wait`/`write` 均不存在、coverage=`none`、原 `CancellationException` 原样传播；放行 B 后 B `completed` 且数据落库 | 通过 |
| `generationRejectionAfterWaitingForCoordinatorStateLockCountsTheWaitInCoordinatorEntry`（A6） | B 持锁期间推进可控单调时间：A 的 `coordinator_enter_ns` **恰等于**该推进量；outcome=`rejected_generation`；回调未执行；A 返回既有 `ExternalFailure` | 通过 |

- 两条用例**在修正前的实现上就已通过**：它们补的是**遗漏覆盖**，不是新行为；本单没有为了让它们变红而
  改动生产代码。
- 放行 B 之前**不等待 A 的整个 `execute` 退出**：A 的协调器清理也可能需要同一把锁。门闩全部在 `finally` 放行。
- 两条只证明**这是可达的等待形状**，**不证明真机实际发生过**同样的等待，也不解释真机长尾。
- 本单**未**调整协调器的取消清理逻辑；构造过程中没有发现需要另立工单的协调器行为缺陷。

### 13.7 被修改的既有测试

| 测试 | 原断言的问题 | 改动 |
|---|---|---|
| `CacheCommitTimingTest`（新增 4 例、新增可变步长时钟与重载） | — | 纯新增；原有 9 例**一行未改** |
| `CachingMediaRepositoryTest.cancellationWhileWaitingForBusinessLockKeepsPartialPhaseAndSkipsWrite` | 其 KDoc 复述了「协调器入口等待中取消结构性不可达」这一**已被撤回**的结论 | 只改注释：说明该形状由 A5/A6 覆盖；**断言一条未动** |
| `BuildLogTreeTest.commitTimingSummaryDoesNotChangeGroupingLabelsOrTerminal`（样本函数） | 样本里写死 `cache.timing.version = "ct1"`，与升级后的记录版本不一致 | 字面量改为 `ct1a`；该字面量不参与任何查看器断言，**断言强度不变** |
| `BuildLogTreeTest.staleHitWithRefreshFailedYieldsStaleRefreshFailed` | 测试函数左花括号与注释挤在同一行（格式问题） | 只换行 |

### 13.8 各轮证据（命令、退出码、XML 汇总、时间窗）

| 轮次 | 命令要点 | 退出码 | 结果 | 证据 |
|---|---|---|---|---|
| 基线（HEAD `9575508c`，工作区干净） | 三模块 `desktopTest --rerun-tasks --no-build-cache --continue --no-daemon` | 0 | data **657**/0，api **58**/0，log-viewer **61**/0 | `.../ct1a/baseline/`（首次尝试因 kotlin-compiler daemon `.alive` 缺失失败，日志另存 `gradle.attempt1-daemon-alive.log`） |
| 红轮（只加测试与测试侧时钟/替身） | `:shared:data:desktopTest --tests CacheCommitTimingTest --tests CachingMediaRepositoryTest` | 1 | 272 例 / **4 红**（A1/A2/A3/A4）；A5/A6 **已通过**（属遗漏覆盖） | `.../ct1a/red/` |
| 绿轮（定向） | 同上 | 0 | 272 / 0 | `.../ct1a/green/gradle-targeted.log` |
| 绿轮（全量） | 三模块全量 | 0 | data **663**/0，api 58/0，log-viewer 61/0 | `.../ct1a/green/{gradle.log,xml-summary.txt,xml-*}` |
| 并发用例重复 | A5+A6 连跑三轮（`--rerun-tasks --no-build-cache`） | 每轮 `BUILD SUCCESSFUL` | 每轮 2 例 / 0 红 | `.../ct1a/green/concurrency-repeat{1,2,3}.log` |
| 变异 | 8 轮串行，每轮全量 `:shared:data:desktopTest` | 每轮 1 | 见 13.9 | `.../ct1a/mutations/M*.{txt,log}` |
| 终版 | 三模块全量 + 两个 Android 编译任务 | 0 / 0 | data **663**/0，api **58**/0，log-viewer **61**/0；两个 Android 编译 `BUILD SUCCESSFUL` | `.../ct1a/final/` |

新增用例：`:shared:data` 组件层 4 例（A1–A4）+ 仓储集成 2 例（A5/A6）。657 → 663 = +6。
XML 一律用解析器统计（`count_xml.py`），每轮开跑前清 `test-results` 目录。

### 13.9 变异结果（串行，每轮只破坏一个行为）

| 编号 | 变异 | 落点 | 应红 | 退出码 | 实际红集合 |
|---|---|---|---|---|---|
| M1 | 子项补偿收尾改用父结束后的新读数 | `leaveTransactionBody` | A1 | 1 | `bodyPhaseCompensationSharesOneExitReadingWithItsParent`（`body_rows=10000 > tx_body=6000`） |
| M2 | 规模记录恢复覆盖写 | `recordSize` | A2 | 1 | `sizeKeysAccumulate…`（`18` vs `11`）+ `staleHitBackgroundRefreshInheritsParentTrace`（**与变异无关**，见下） |
| M3 | 先算余项，再补收尾更新阶段值 | `snapshot` | A3 | 1 | `snapshotSettlesLeftOpenPhases…`、`phasesLeftOpenAreClosedAtSnapshotAndFlagged`、`repeatedSubPhasesAccumulateAcrossCalls`（后两条是同一排序行为的必然连带） |
| M4 | 补收尾重新读取时钟 | `snapshot` | A3 | 1 | `snapshotSettlesLeftOpenPhases…`（取时 10 次 vs 8 次） |
| M5a | 协调器等待中取消不标 interrupted | `commitRefresh` 异常分支 | A5 | 1 | `cancellationWhileWaitingForCoordinatorStateLock…` |
| M5b | 被打断的阶段不记录该阶段耗时 | `closeOpenAt` | A5 | 1 | A5 + 9 条既有「部分耗时」断言（`business_lock_wait`/`tx_enter`/`tx_body`/`tx_exit` 各用例）——该变异面较宽，属预期 |
| M6a | 终点读取失败时用起点伪造终点 | `snapshot` | A4 | 1 | `snapshotEndpointFailure…`（`body_rows` 变 `-340`）+ `clockFailureMarksInvalidAndNeverThrows`（既有用例也钉住「不得伪造 total」） |
| M6b | 终点读取失败时清掉已测得的累计值 | `snapshot` | A4 | 1 | `snapshotEndpointFailure…`（`body_rows` 变 `null`） |

- 每轮**只改一处**，锚点必须唯一命中（命中 0 处或多处即中止），跑完立即从原始字节恢复并核对
  `sha256`（`run_mutation.py` 内断言）；8 轮全部恢复成功，`CachingMediaRepository.kt`
  的 `git hash-object` 与基线**完全相同**（`bdf32c20…`），证明变异未留在工作区。
- **M2 的额外红按已登记波动处理**：`staleHitBackgroundRefreshInheritsParentTrace` 断言的是后台刷新的
  `traceId` 继承。CT.1a 原报告写「`recordSize` 不可能影响它」，这个推理**过强**（间接时序影响不能仅凭
  「不操作 traceId」排除），已按 CT.1a.1 工单 §4 更正口径：**与已登记波动一致，隔离复测 3/3 未复现；
  未作为有效变异证据。** 该用例在 `docs/stage-follow-ups.md` 有一条既有待调查背景（真实 `refreshScope`
  与固定 `delay` 的时序赌注、配过 Unconfined 根除配方），**这是背景而不是已验证的根因**，因果判断仍未
  完成；本单**不修**它。CT.1a.1 的补跑若再次出现该失败，按同一口径记录并附本轮原始 XML
  （见 `build/cache-commit-timing/ct1a1/mutations/<编号>/xml/`）；CT.1a.1 补跑与该次隔离复测的**更正后**
  结果见 §14.5。
- 工单列的 M1–M6 **全部执行完毕**（M6 按单一行为拆成 M6a/M6b 两轮）。

### 13.10 未验证事项与偏差

- **未做真机测量**：CT.1a 只交付测量正确性修补与测试证据，**不含任何真机样本**，不宣称性能改善、
  不宣称测量零开销，也不宣称 GC 是或不是主要瓶颈。
- **已做 Android 编译，未做 Android/Desktop 真机测量**。
- **偏差（1 条）**：记录版本由 `ct1` 升到 `ct1a`。工单未要求改版本号；理由是 `*_size` 的语义由
  「覆盖」变为「累计」且新增了 `left_open`，消费方（CT.2）必须能区分两类记录。已同步更新
  `BuildLogTreeTest` 的样本字面量（不参与断言）与 ADR-0048 的 28k 修订。
- **未做的取舍**：`left_open` 是新增的日志键；之所以不把它塞进 `invalid_reason`，是因为那里**只保留首个
  原因**，塞进去会破坏既有语义与既有断言（`clock_error:*` 会被改写），而工单要求两段信息都要留住。
- **仍未覆盖**：ADR-0075 §12 列出的不带计时记录的竞争写入点（`cacheItemLibraryAttribution`、
  `writeCachedDetail`、`writeCachedPersonDetail`、`PendingOperationStore` 入队、成员投影）**保持未覆盖**，
  本单不扩大范围；协调器的**连带等待风险**只登记不处理（`docs/stage-follow-ups.md`）。
- **GC 性能事项保持未完成**：本单不做优化、不提前关闭该项。

## 14. CT.1a.1（2026-09-27）：余项门控补修与变异证据补齐

对应工单 CT.1a.1；ADR：[ADR-0075](../adr/0075-cache-commit-timing-attribution.md) 的 v1.2 修订。
证据目录 `build/cache-commit-timing/ct1a1/`（不入库）。

CT.1a 被验收层判为**暂缓通过**，三条原因：余项门控遗漏父阶段自身（§14.1）、CT.1a 原变异留档不满足
工单要求（§14.3/§14.4）、两处措辞过强（§14.5）。本单只做这三件事：不改 SQL/事务/锁/调度/取消行为，
不做性能优化，不新增生产超时/阈值/采样率/限制/重试，不为测试新增生产开关或钩子，不改
`CachingMediaRepository.kt`、协调器与驱动。**CT.1 与 CT.1a 仍未由验收层、规划层与用户判定为完全验收。**

### 14.1 门控遗漏：父阶段自身未收尾时也必须不生成余项

**成因**：`snapshot` 的局部函数 `derive` 只检查该层的**直接子项**是否未收尾
（`children.any { it in unsettled }`），没检查**父阶段自身**。

**后果（实测，A7 修正前）**：父阶段「此前完成过一次 → 后来又打开 → 快照终点读数失败」时，
`values[parent]` 仍带着**上一轮**的累计值，门控不拦截，于是输出

```
body_other = 上一轮的 tx_body(100) − 两轮的 body_rows(60 + 20) = 20
```

这个值既不是这一轮的余项，也不是完整累计的余项，却会当正常值写进记录。

**修正**：门控改为 `if (parent in unsettled || children.any { it in unsettled }) return`。
`Total` 不会出现在 `unsettled` 里（它的终点就是这次失败的读数，已由 `total == null` 处理），
故不需要为它另写分支。**未改任何业务控制流、未改生产 API**。

**A7 的构造**（`CacheCommitTimingTest.remainderIsNotGeneratedWhenTheParentItselfIsUnsettled`，
组件层 + `ManualClock` 脚本读数）：

| 步骤 | 调用 | 读数 | 结果 |
|---|---|---|---|
| 1 | `beginTransactionEnter()` / `enterTransactionBody(true)` | 0 / 50 | `tx_enter` 起 0 止 50 |
| 2 | `open(BodyRows)` / `close(BodyRows)` | 60 / 120 | 第一轮 `body_rows = 60` |
| 3 | `leaveTransactionBody(true)` | 150 | 第一轮 `tx_body = 100`（父阶段留下累计） |
| 4 | `beginTransactionEnter()` / `enterTransactionBody(true)` | 400 / 500 | 再次进入最外层事务，**重新打开** `tx_body` |
| 5 | `open(BodyRows)` / `close(BodyRows)` | 600 / 620 | 第二轮 `body_rows += 20` → 累计 80 |
| 6 | `snapshot()`（时钟抛异常） | — | 终点读数失败，`tx_body` 仍未收尾 |

数值来源：**按脚本读数推导**（`ManualClock` 由测试显式设值，故都是区间边界而非机器耗时），
本单**未**为 A7 做运行时 dump。

断言（全部通过）：

| 断言 | 期望 |
|---|---|
| `tx_body` | `100`（**已完成片段的累计保留**） |
| `body_rows` | `80`（两轮累计 60 + 20） |
| `leftOpen` / `cache.timing.left_open` | `[tx_body]` / `tx_body_ns` |
| `body_other` | **不存在**（旧门控给出 `20`） |
| `total_ns` / `unaccounted_ns` | 都不存在 |
| `invalid_reason` | `clock_error:IllegalStateException`（首个原因保留） |
| 异常 | 不抛出（测量异常不外泄、不改变业务结果） |

**红轮失败消息首行**（只加 A7、生产代码未改）：

```
java.lang.AssertionError: 父阶段自身未收尾时不得输出余项（旧门控会给出 100 − 80 = 20）: {BodyOther=20} expected null, but was:<20>
```

即红在 `body_other` 断言上，与工单预期一致。

**既有 API 可行性**：`open` 只拒绝**当前已打开**的阶段（记 `phase_reopened`），已完成并收尾过的
阶段可以再次打开，因此 A7 能按组件现有 API 构造，**不需要为它改生产 API**。

### 14.2 说明文字更正（三种情况的区分）

原文把「已进入但未能收尾」一律写成「不写值 / 既无耗时」，与「保留此前已完成片段的累计值」的
实际行为矛盾。四处一并按实际语义改写，并明确三种情况：

- **从未进入**：不输出该键；
- **有已完成片段、最后一段未收尾**：输出**已完成部分的累计**（不是完整累计），列入 `left_open`；
- **只有未收尾片段、没有已完成片段**：不输出值，列入 `left_open`。

| 位置 | 原文 | 改后 |
|---|---|---|
| `CacheCommitTiming.kt` `snapshot` KDoc | 「未收尾的阶段不写值、不补 0」 | 按上述三种情况分别说明，并写明两种未收尾都不补 0、不进 `interrupted` |
| `CacheCommitTiming.kt` `CacheCommitTimingSnapshot.leftOpen` KDoc | 「既无耗时，也不在 `interrupted` 里」 | 改为「最后一段的耗时不可得」，并区分「已完成部分的累计」与「没有该键」两种 |
| `LogEntry.kt` `CACHE_TIMING_LEFT_OPEN` KDoc | 「非空表示这些阶段的耗时**不可得**」 | 同上区分，并补上 CT.1a.1 的父项门控说明 |
| ADR-0075 §4 / §5 第 4 种状态 / §11 | 「该层没有未收尾子项时生成」 | 「父项与该层直接子项都已收尾时生成」，并在 §5/§11 写明名单里两种阶段的区别 |

### 14.3 CT.1a 原变异留档不完整的查找结果（如实说明）

**查找范围**：`build/cache-commit-timing/ct1a/` 全树、`build/cache-commit-timing/ct1/`（CT.1 自身）
以及 `build/` 下所有 `*mutation*` 目录与 `.diff/.patch` 文件。

**结论：未找到**。CT.1a 的变异留档只有 `mutations/M*.log`（Gradle 日志）、`mutations/M*.txt`
（本轮摘要）与 `mutations/summary.txt`（八轮摘要汇总），**没有每轮原始 XML，也没有任何源码差异或快照**。
`ct1a/baseline|red|green|final` 里的 XML 是各轮主证据，不是变异轮次的。
（CT.1 自身的 `ct1/mutations/` 同样是「日志 + 摘要 + 每轮命令 `.ps1`」的形态，也没有每轮 XML
与源码差异——这是本仓库变异留档的历史形态，不是 CT.1a 独有的遗漏。）

⇒ **CT.1a 原变异轮次留档不完整**：原 `M*.txt` 只含「应有红 / GRADLE_EXIT / 统计 / 红集合摘要」，
既不能独立确认每轮真实跑过哪些用例，也不能确认当时源码到底被改成了什么。本单**不改写、不删除**
原摘要，并在 §14.4 全部补跑。

### 14.4 九轮补跑（CT.1a.1，串行）

在**本单修正之后**的代码上补跑 M1–M6b 八轮 + 本单新增 M7，共九轮；每轮一个独立目录
`build/cache-commit-timing/ct1a1/mutations/<编号>/`，内容为：

| 文件 | 内容 |
|---|---|
| `mutation.diff` | 变异前后源码的**统一 diff**（含 green blob 哈希与 4 行上下文） |
| `anchor.txt` | 精确替换的原文与变异后文本（锚点必须唯一命中，否则中止） |
| `xml/` | **本轮完整原始 XML**（跑前已清空 `test-results`，跑后整目录复制） |
| `red.txt` | XML 解析器给出的**套数 / 例数 / 失败 / 错误** + 完整红集合 |
| `window.txt` | 本轮开始/结束时间、XML 数量与最早/最晚 mtime、**是否全部落在本轮时间窗内** |
| `restore-hash.txt` | 恢复后被变异文件的 sha256 与 green 比对（九轮全部「是」） |
| `command.txt` | 本轮命令与 `GRADLE_EXIT` |
| `gradle.log` | 本轮完整构建日志 |

驱动脚本副本：`build/cache-commit-timing/ct1a1/mutations/run_mutation.py`
（相对 CT.1a 原脚本的改动：每轮独立目录；新增 `mutation.diff` / `anchor.txt` / `window.txt` /
`restore-hash.txt` / `command.txt`；跑后复制完整原始 XML；`red.txt` 增加套数统计与时间窗核对；
变异表增加 M7），锚点预检脚本 `check_anchors.py`（九条锚点均唯一命中）。

| 编号 | 变异 | 落点 | 应有红 | 退出码 | 套/例/失败/错误 | 实际红集合（用例名简写） |
|---|---|---|---|---|---|---|
| M1 | 子项改用父结束后的新读数 | `leaveTransactionBody` | A1 | 1 | 38/664/1/0 | A1（`body_rows=10000 > tx_body=6000`） |
| M2 | `recordSize` 恢复覆盖写 | `recordSize` | A2 | 1 | 38/664/2/0 | A2（`18` vs `11`）+ 已登记波动（见 §14.5） |
| M3 | 先计算余项，再补收尾更新阶段值 | `snapshot` | A3 | 1 | 38/664/3/0 | A3、`phasesLeftOpenAreClosedAtSnapshotAndFlagged`、`repeatedSubPhasesAccumulateAcrossCalls`（后两条是同一排序行为的必然连带） |
| M4 | 补收尾重新读取时钟 | `snapshot` | A3 | 1 | 38/664/1/0 | A3（取时 10 次 vs 8 次） |
| M5a | 等待中取消不标 interrupted | `commitRefresh` 异常分支 | A5 | 1 | 38/664/1/0 | A5 |
| M5b | 被打断的阶段不记录该阶段耗时 | `closeOpenAt` | A5 | 1 | 38/664/10/0 | A5 + 9 条既有「被打断仍要留耗时」断言（`business_lock_wait`/`tx_enter`/`tx_body`/`tx_exit` 各用例）；该变异面较宽，属预期 |
| M6a | 终点失败时伪造终点 | `snapshot` | A4 | 1 | 38/664/3/0 | A4、`clockFailureMarksInvalidAndNeverThrows`、A7（伪造终点让 `tx_body` 变 `-400`，A7 的「已完成片段累计必须保留」同时生效） |
| M6b | 终点失败时清掉已有有效累计 | `snapshot` | A4 | 1 | 38/664/2/0 | A4、A7（`tx_body` 变 `null`） |
| M7 | 余项门控去掉 `parent in unsettled` | `snapshot` 的 `derive` | A7 | 1 | 38/664/2/0 | **A7**（`BodyOther=20`）+ 已登记波动（见 §14.5） |

- 九轮每轮**只改一处**、锚点唯一命中；恢复后逐轮核对 sha256，`CacheCommitTiming.kt` /
  `CachingMediaRepository.kt` 与 green 完全一致（`a955466c…` / `bdf32c20…`），证明变异未留在工作区。
- **编译失败不算证据**：九轮都是编译通过后的测试失败（`GRADLE_EXIT=1` 且红集合非空，无 `e:` 编译错误）。
- 补跑**不是** CT.1a 原轮次的证据，时间窗与代码状态都不同（本单修正了门控并改了说明文字）。

### 14.5 措辞修正：CT.1a 报告的「M2 额外红」（含本单复测结果更正）

**（a）CT.1a 报告的推理过强。** CT.1a 原写「`recordSize` 不可能影响它（traceId 继承）」——间接时序
影响不能仅凭「不修改 traceId 相关代码」排除。已按工单口径改写为：

> 与已登记波动一致，隔离复测 3/3 未复现；未作为有效变异证据。

那句「3/3 未复现」是 **CT.1a 自己那一组复测的历史事实**（见 §13.9，保留不改），
它不是 CT.1a.1 的判据，也不是对本单任何一轮结果的描述。

**（b）本单三次隔离复测的实际结果（更正）。** 该用例（`staleHitBackgroundRefreshInheritsParentTrace`）
在补跑的 **M2 与 M7 两轮**各失败一次。为核实是否属既有波动，本单在**未变异的 green 代码**上、
用同一命令单独跑该用例三次。**核对原始日志后的实际结果是**：

| 轮次 | 日志时间（Asia/Shanghai） | 结论 | 失败形态 |
|---|---|---|---|
| repeat1 | 02:10:48 → 02:12:29 | **构建失败** | `java.lang.AssertionError at CachingMediaRepositoryTest.kt:9170`——该行即用例 `staleHitBackgroundRefreshInheritsParentTrace`，其断言是后台刷新的 traceId 继承（日志只记到行号，未带断言消息） |
| repeat2 | 02:12:36 → 02:14:22 | **构建成功** | — |
| repeat3 | 02:14:28 → 02:16:42 | **构建失败** | `java.lang.NoClassDefFoundError`，`Caused by: java.lang.ClassNotFoundException`，位置 `CachingMediaRepositoryTest.kt:9442`（夹具里的 `YanamixCache.Schema.create(driver)`）——**不是** traceId 断言失败，也**不是**通过 |

⇒ 本单此前在报告与 `fa26f988` 提交正文里写的「一红两绿 / 失败一次、通过两次」，以及把三轮合并成
退出码「1/0/0」，**都是错的**，一律以本节为准。**退出码未随证据归档**（每轮 `.log` 里不含退出码；
三次复测的 XML 也未归档——每轮跑前清空 `test-results`，跑后即被下一轮与终版覆盖），故本节一律用
**「构建失败 / 构建成功 / 构建失败」**表述日志结论，**不编造退出码**。（更正期间在会话临时输出里曾
见到 `REPEAT_EXIT=1 / 0 / 1`，但该临时文件不在证据目录、不可长期复核，故不作为留档依据，
也不据此改写任何结论。）

**（c）统一因果与统计口径**：

> M2/M7 的额外失败与已登记波动表现一致；未变异代码的隔离复测也出现过同类 traceId 断言失败。
> 这说明该失败**不以变异为必要条件**，但**未证明变异与其完全无因果关系，也未排除间接时序影响**。
> 因此，不将这些额外失败计入有效变异证据。repeat3 的类加载异常单独记录，不与 traceId 波动合并归因。

本轮三次隔离复测的结果为：repeat1 出现 traceId 断言失败，repeat2 通过，repeat3 出现类加载异常。
**第三轮既不计作通过，也不计作同类 traceId 断言失败。** 现有证据说明同类 traceId 失败可在未变异
代码上出现，**但不能据此给出稳定通过率或确定其根因**。

`docs/stage-follow-ups.md` 里登记的「真实 `refreshScope`（`Dispatchers.Default`）+ 固定 `delay`
赌后台协程时机」是**既有的待调查背景**（2026-08 的观察，并配过 Unconfined 根除配方），
**不是本轮已经验证的根因**——本单只做测量正确性修补与证据补齐，没有开展该失败的根因调查，
因果判断仍未完成。

**（d）执行重叠迹象（证据边界）。** 按归档日志的文件**创建时间与最后修改时间**：

| 文件 | 创建 | 最后修改 |
|---|---|---|
| `final/flake-repeat1.log` | 02:10:48 | 02:12:29 |
| `final/flake-repeat2.log` | 02:12:36 | 02:14:22 |
| `final/flake-repeat3.log` | 02:14:28 | 02:16:42 |
| `final/gradle.log`（终版三模块测试） | **02:15:52** | 02:17:56 |

⇒ repeat3 与终版测试存在**执行重叠迹象（约 02:15:52–02:16:42）**。这些时间信息**不足以单独确认**
类加载异常的根因；本次**仅更正报告**，**不开展并发构建污染调查**，也**不把该异常记为已解决**。
（时区 Asia/Shanghai；以上是**文件时间**证据，不是进程启动/退出的精确记录。）

- 每轮 M2/M7 出现 traceId 失败的**原始 XML** 已随该轮留档（`mutations/M2/xml/`、`mutations/M7/xml/`），
  可直接核对；三次隔离复测**没有** XML 留档，只有 Gradle 日志。
- 本单**不修**该偶发失败，也不把它算作有效红；是否根治仍按 follow-ups 里的既有条目处理。

### 14.6 各轮证据（命令、退出码、XML 汇总、时间窗）

命令统一为 `.\gradlew.bat <任务> --rerun-tasks --no-build-cache --continue --no-daemon`
（Windows JBR + `gradlew.bat`，经 `powershell.exe -Command`，`*>` 落盘并回显 `GRADLE_EXIT`）。

| 轮次 | 时间窗 | 退出码 | 套/例/失败/错误 | 证据 |
|---|---|---|---|---|
| 基线（HEAD `d932e9d4`，起点 blob 与工单一致） | 01:33 → 01:38 | 0 | data 38/663/0、api 8/58/0、log-viewer 8/61/0 | `baseline/`（含 `start.txt`、`xml-*`、`xml-summary.txt`） |
| 红轮（只加 A7，生产代码未改） | 01:41 → 01:42 | 1 | 14 例 / 1 红（A7） | `red/` |
| 绿轮（门控 + 说明文字） | 01:44 → 01:47 | 0 | data 38/**664**/0、api 8/58/0、log-viewer 8/61/0 | `green/` |
| 变异 M1–M7（九轮） | 01:47 → 02:08 | 每轮 1 | 见 §14.4 | `mutations/<编号>/` |
| 偶发失败隔离复测 ×3 | 02:10:48 → 02:16:42 | 见下注 | **构建失败 / 构建成功 / 构建失败**（repeat1 traceId 断言失败；repeat3 类加载异常，**不是**通过） | `final/flake-repeat{1,2,3}.log`（**无 XML 留档**） |
| 终版（三模块 + Android 编译） | 02:15:52 → 02:19:02 | `TESTS_EXIT=0` / `ANDROID_EXIT=0` | data 38/664/0、api 8/58/0、log-viewer 8/61/0；`:shared:data:compileAndroidMain` 与 `:shared:platform:api:compileAndroidMain` 实际执行并 `BUILD SUCCESSFUL` | `final/`（XML 已归档，`git diff --check` 通过） |

新增用例：`:shared:data` 组件层 1 例（A7）。663 → 664 = +1。

> **注（2026-09-27 更正）**：三次隔离复测**未随证据归档退出码**（每轮 `.log` 里不含退出码，
> 复测的 XML 也未归档），故按日志结论表述为「构建失败 / 构建成功 / 构建失败」。
> 此前本节把三轮合并写成退出码「1 / 0 / 0」并把 repeat3 记成通过，**已更正**；
> 逐轮失败形态与证据边界见 §14.5，其中也记录了 repeat3 与终版测试的执行重叠迹象。

### 14.7 偏差与未验证事项

- **未做真机测量**：本单只交付门控补修、说明文字更正与变异证据补齐，**不含任何真机样本**，
  不宣称性能改善、不宣称测量零开销，也不宣称 GC 是或不是主要瓶颈。
- **已做 Android 编译，未做 Android/Desktop 真机测量**。
- **记录版本未变**：本轮只改门控与说明文字，字段语义与键集未变，`cache.timing.version` 仍是 `ct1a`。
- **更正（原「偏差」条已更正，2026-09-27）**：原写「本轮隔离复测 1/3 复现」。核对原始日志后，
  三次隔离复测的真实结果是**构建失败 / 构建成功 / 构建失败**，其中第三轮是**类加载异常**
  （`NoClassDefFoundError` / `ClassNotFoundException`），既不是通过、也不是同类 traceId 断言失败；
  原有「一红两绿」「1/0/0」的写法**作废**。现有证据只说明同类 traceId 失败**不以变异为必要条件**，
  **不能给出稳定通过率，也未证明变异与其完全无因果关系**。该偶发失败仍在 follow-ups 里保持未完成；
  repeat3 的类加载异常单独记录、不与 traceId 波动合并归因，本单不调查其根因。详见 §14.5。
- **留档格式差异**：九轮变异的恢复记录实际用的是 **SHA-256** 逐轮核对（`restore-hash.txt`，
  与 green 的 sha256 比对，九轮全部一致），**不是**工单指定的逐轮 `git hash-object`。
  两者只是校验方式不同，`sha256` **不是** Git blob 哈希；交付说明里的 hash 一律标明算法。
- **未验证事项（本单新增记录）**：repeat3 与终版测试存在**执行重叠迹象**
  （`flake-repeat3.log` 02:14:28→02:16:42 与 `final/gradle.log` 02:15:52→02:17:56 重叠约 50 秒，
  文件时间证据、非进程记录）。该迹象**不足以确认**类加载异常的根因；本单**不开展并发构建污染调查**，
  也**不把该异常记为已解决**。后续若要归因，应先把构建/测试执行改为严格串行并留档退出码。
- **仍未覆盖**：ADR-0075 §12 列出的不带计时记录的竞争写入点保持未覆盖；协调器连带等待风险保持
  「只登记不处理」（外围测量归 CT.1b）；GC 性能事项保持未完成。
- `docs/stage-follow-ups.md` 本单**未改**。

## 15. 审查后报告更正（2026-09-27，仅文档）

本节的更正**只改本报告**：不修改任何生产代码、测试、ADR、Stage Plan、`docs/stage-follow-ups.md`
或 `.trellis`；**未重新运行 Gradle、未补跑变异、未覆盖任何原始日志、XML 或历史摘要**；
不 amend / rebase 已有提交。已有提交（`fa26f988`）正文与此前交付说明中的**同一批表述**，
以本次更正为准——**提交正文不回改，靠本节澄清**。

### 15.1 更正清单

| 位置 | 原写法（作废） | 更正后 |
|---|---|---|
| §14.5 复测表与结论 | repeat1 失败、repeat2 通过、**repeat3 通过**；「一红两绿 / 失败一次、通过两次」；「本轮 1/3 波动」 | repeat1 **构建失败**（traceId 断言）、repeat2 **构建成功**、repeat3 **构建失败**（**类加载异常**）；第三轮既不计作通过、也不计作同类 traceId 断言失败 |
| §14.5 / §14.6 退出码 | 三轮合并写成「1 / 0 / 0」 | 退出码**未随证据归档**，改用「构建失败 / 构建成功 / 构建失败」表述日志结论；**不编造退出码** |
| §14.5 因果措辞 | 「这两轮变异……**与本用例无因果关系**」 | 「与已登记波动表现一致；该失败**不以变异为必要条件**，但**未证明变异与其完全无因果关系**，也未排除间接时序影响」；不把这些额外失败计入有效变异证据；repeat3 的类加载异常**单独记录、不合并归因** |
| §14.5 背景措辞 | 「属既有偶发失败一族（真实 `refreshScope` + 固定 `delay` 赌后台协程时机）」 | 「这是**既有的待调查背景**，**不是本轮已验证的根因**，因果判断仍未完成」 |
| §14.7 偏差条 | 「本轮隔离复测 1/3 复现」 | 按 15.1 第 1 行更正；并补记执行重叠迹象的证据边界 |
| §14.7 留档格式 | 工单指定的逐轮 `git hash-object` | 九轮恢复记录实际采用 **SHA-256**（`restore-hash.txt`，与 green 的 sha256 一致）；`sha256` **不是** Git blob 哈希，属留档格式差异 |
| §13.9 CT.1a 原轮次 | （**保留不改**）「隔离复测 3/3 未复现」 | 作为 **CT.1a 自己那一组复测的历史事实**保留；CT.1a.1 的结果是**新增证据**，不是对历史运行结果的替换 |

### 15.2 证据边界与未决事项

- **三次隔离复测的留档只有 Gradle 日志**：`final/flake-repeat{1,2,3}.log`（**没有** XML，也没有
  随证据归档的退出码）。失败形态与日志时间见 §14.5(b)。
- **执行重叠迹象**：`flake-repeat3.log`（02:14:28→02:16:42）与终版测试 `final/gradle.log`
  （02:15:52→02:17:56）在时间上重叠约 50 秒。这是**文件时间**证据，**不是**进程启动/退出的精确记录，
  **不足以确认**类加载异常的根因；本单**不开展并发构建污染调查**，也**不把该异常记为已解决**。
- **波动未修复**：`staleHitBackgroundRefreshInheritsParentTrace` 的偶发失败仍在
  `docs/stage-follow-ups.md` 里保持**未完成**；本单只更正报告，未动测试，也未做根因调查。
- **保留而不改写的既有结论**：§14.4 的九轮变异补跑（每轮一条独立留档、每轮都红、九轮恢复后
  校验一致）、终版 **783 例**（data 664 / api 58 / log-viewer 61）全绿与两处 Android 编译结果，
  均不受本次更正影响。
- **不宣称**：验收已全部完成、偶发波动已修复、repeat3 的类加载异常已解释、CT.1b 已完成。
  本单完成后返回验收层确认，不再派生生产补修工单。

## 16. CT.1b（2026-09-27）：按 `execute` 调用归属的协调器外围参与记录

对应工单 CT.1b；ADR：[ADR-0075](../adr/0075-cache-commit-timing-attribution.md) 的 v1.3 增补（§16）与
[ADR-0048](../../../adr/0048-log-label-taxonomy.md) 的「28l 增补」。证据目录 `build/cache-commit-timing/ct1b/`（不入库）。

CT.1（含 CT.1a / CT.1a.1）量的是 `commitRefresh` **内部**；它在协调器里被调用**前后**那两段此前完全没有
记录。CT.1b 只补这一层测量：**不改协调器、不改锁顺序与临界区、不改 SQL/事务/调度/取消行为、不做优化、
不新增任何超时/阈值/采样率/条数上限/重试**，也不为测试新增生产钩子。

### 16.1 设计条款 → 代码 → 测试

| 工单条款 | 代码落点 | 测试 |
|---|---|---|
| §4.1 一次 `execute` = 一次参与 | `CachingMediaRepository.measuredExecute` 建记录、取边界、出口汇总 | `successfulCommitHoldsBothLayerIdentitiesNextToCommitTiming` |
| §4.1 显式归属（produce 闭包 + 上下文） | `measuredExecute` 的 produce 第二参数；`CacheRefreshContext.participationTiming` | `twoRepositoriesSharingOneCoordinatorDoNotShareRecords`、`pathsOutsideExecuteLeaveNoParticipationRecordAndDoNotPolluteInFlightOnes` |
| §4.1 禁止仓库级共享记录 | 记录是 `measuredExecute` 的局部值，无任何仓库字段 | 同上 + 变异 Q7 |
| §4.2 六个边界与共用读数 | `CacheParticipationTiming.begin/enterProduce/exitProduce/enterCommit/exitCommit/finish` | `singleProducerSuccessSplitsBothLayersOnSharedBoundaries`、`everyTimingKeyMatchesTheStepClockExactly`（既有，保持绿） |
| §4.2 c1/c2 包住整个原函数体 | `commitRefresh` 包装 + `commitRefreshBody`（原函数体逐字搬迁，未改异常处理） | `rejectionPathsRecordCommitEntryWithoutInterruption`、`commitFailureKeepsProduceAndCommitInterrupted` |
| §4.3 第一层三子项 | `ParticipationInterval.BeforeProduce/Produce/AfterProduce` | 组件层 P1 + 集成层恒等式断言 |
| §4.4 第二层三子项（仅提交一次时） | `PreCommit/Commit/PostCommit` | `failedUpstreamRefreshKeepsTheFirstLayerOnly`、变异 Q4 |
| §4.4 与 CT.1 起止不同、不可相减 | 两条记录各自取键、互不引用 | `successfulCommitHoldsBothLayerIdentitiesNextToCommitTiming`（键空间互斥） |
| §4.5 事实独立于读数 | `produceCalls`/`commitCalls` 先记事实再取时 | 组件层逐端点失败用例 + 变异 Q11 |
| §4.5 `produced=false ≠ joined` | 记录不带 joined 命名；用 outcome/result 区分 | `joinedCallerRecordsOnlyItsOwnTotalAndCoversItsWait`、`cancellationWhileJoinedLeavesOnlyTheTotal` |
| §4.5 `interrupted` 语义 | `exitProduce/exitCommit(completed)` + 端点门控 | `commitFailureKeepsProduceAndCommitInterrupted`、组件层 `laterCleanupFailureDoesNotRetroactivelyInterruptProduce` |
| §4.6 重复进入只使测量无效 | `produce_reentered` / `commit_reentered` + 结构门控 | 组件层两条重复进入用例 + 变异 Q12 |
| §4.7 缺失端点逐键规则 | `captureInterval` 的端点返回 | `eachMissingEndpointSuppressesExactlyItsDependentIntervals`、`failedReadsAreNotRetriedAndLaterBoundariesStillRead` |
| §4.7 时钟失败不重试、不伪造 | `capture` 只尝试一次 + `missing_boundaries` | 同上 + `participationClockFailureDoesNotChangeBusinessResult` + 变异 Q10 |
| §5 命名空间与键集 | `LogContext.CACHE_PARTICIPATION_*`（21 键） | `participationKeysAreTheRegisteredLogContextConstants`、`participationExtraKeysAreExactlyTheRegisteredOnes` |
| §5 汇总位置与命名 | `logParticipationSummary`（Verbose、`cacheLogTag`、`operation=null`、`LogDomain.Library`） | `participationSummaryLandsBetweenCommitRecordsAndTheExistingTerminal` |
| §5 不驱动查看器状态 | 不写 `refresh.status` / `cache.result` / `cache.commit` | `BuildLogTreeTest.participationSummaryDoesNotChangeGroupingLabelsOrTerminal`（三种形态） |
| §5 观测故障隔离 | 观测侧逐点保护（CT.1b 只有时钟 try/catch；**CT.1b.1 起为 `runParticipationObservation` + 汇总自己的 try/catch**） | `participationSummaryLoggerFailureDoesNotChangeBusinessResult`、`participationClockCancellationIsNotBusinessCancellation` + 变异 Q8 |
| §5 logger 缺席允许没有这条 | `logger?.log` | `missingLoggerProducesNoParticipationSummary` |
| §5 membership 网络不在记录内 | 记录在 `execute` 之前才创建 | `membershipNetworkTimeStaysOutsideTheParticipationRecord` |
| §4.1 四站点覆盖 | 四个调用点各传自己的 `CacheParticipationSite` | `everyCoveredSiteEmitsExactlyOneParticipationRecord` |

### 16.2 四个调用点与「最多一次 `commitRefresh`」的核对

用内容搜索逐条读调用链核对（不凭命中数量断言）：

| 站点 | 调用点 | produce 路径 | `commitRefresh` 次数 |
|---|---|---|---|
| `genres_observe` | `observeGenres` 的 `launch` 内 | `refreshGenres` → `commitOrReject` | 成功路径 1 次；datasource 失败路径 0 次 |
| `resource_observe` | `observeCachedResource` 的 `launch` 内 | `refreshLibraries` / `refreshBrowse` / `refreshWatchHistory` / `refreshFavorites` / `refreshFavoritePeople`（各含一次 `commitOrReject`） | 同上 |
| `load` | `cachedLoad` 的 `coordinatedRefresh` | `refreshLibraries` / `refreshGenres` | 同上 |
| `membership` | `commitMembershipRefresh` | 直接 `commitOrReject` | 1 次 |

五个 `refresh*` 函数与 `commitMembershipRefresh` 都是「`when (datasource 结果)` → Success 分支一次
`commitOrReject`、Failure 分支直接返回」的同一形状，没有分支会调用两次。组件层的重复提交用例
（`reenteredCommitKeepsTheFirstLayerAndDropsTheSecond`）因此是**测量防呆**，不是当前可达路径。

### 16.3 P6 连带等待：到达证据、调度步骤与实际断言值

用例 `CachingMediaRepositoryTest.collateralRegistryWaitsLandInAfterProduceAndBeforeProduce`。
装置：X = `libraries`（identity A），Y/Y2 = `genres`（identity B，同 libraryId），Z = `genres`（identity C，
另一个 libraryId）；时钟是手动推进的单调时钟（只有测试显式推进才前进），故断言值就是推进量本身。

| 步骤 | 动作 | 正向到达证据 |
|---|---|---|
| 1 | 起 X 成为 A 的生产者，停在 `datasource.libraries` 的回源门闩 | `xNetworkEntered` 完成 |
| 2 | 起 Y，其回源返回**之前**武装单发会话门 | `sessionGate.entered` 完成且 `gatedReads == 1` ⇒ **B 的 `state.mutex` 被 Y 持有**（回调在 `state.mutex.withLock` 内执行）；该阻塞点在 `cacheWriteMutex` **之前**，故连带挡住 X 写入的可能性被排除 |
| 3 | 起 Y2（同 B identity）+ `runCurrent()` | 它先取到 `registryMutex`，再等 B 的 `state.mutex` |
| 4 | 放行 X 的回源 + `runCurrent()` | X 的 CT.1 汇总已出现（提交确实结束）；`taskX` 仍 active 且 `gatedReads` 仍为 1 ⇒ X 停在**退出清理**所需的 `registryMutex`（其剩余路径只有 A 的 `state.mutex` → `registryMutex`，中间没有别的挂起点） |
| 5 | 起 Z + `runCurrent()` | Z 的登记需要 `registryMutex` ⇒ `taskZ` 仍 active |
| 6 | 推进 Δ=9ms，再放行会话门 | —— |
| 7 | `advanceUntilIdle()`，收齐四个调用 | 四次调用全部成功返回 |

断言（实际值）：

| 断言 | 值 |
|---|---|
| 参与记录条数 | 4（X / Y / Y2 / Z 各一条） |
| X 的 `after_produce_ns` | **恰好 Δ**（9000000ns）——等待落在退出清理 |
| X 的 `produce_ns` | 0（produce 在推进 Δ 之前就已结束） |
| X 的 CT.1 `total_ns` | 0（CT.1 只覆盖 `commitRefresh` 内部，不含退出等待） |
| Y 的 `commit_ns` | 恰好 Δ（它的提交回调被会话门挡住） |
| Y 的 `before_produce_ns` | 0 |
| Z 的 `before_produce_ns` | 恰好 Δ——等待落在登记 |
| Y2 与 Y 的 `cache.identity` | 相同；Z 的不同 |

**Y2 最终是并入 Y 还是自己成为生产者，取决于 `state.mutex` 释放后的 FIFO 再取顺序（既有协调器行为），
本用例不钉它**——故断言不依赖 Y2 的 `produced` 取值。本用例**只证明这是可达的等待形状**，
不证明真机实际发生过，也不解释真机长尾。

### 16.4 时钟故障与异常形状矩阵

组件层（`CacheParticipationTimingTest`；脚本时钟逐次读数给定，计划读尽即抛异常，故「多读一次」不会被掩盖）：

| 形状 | 构造 | 断言要点 |
|---|---|---|
| 单端点失败 ×6 | 让第 N 次读数抛异常（N=1..6 = t0/t1/c1/c2/t2/t3） | 按 §4.7 表逐区间核对；`missing_boundaries` 只列该边界；`produced`/`commit_entered` 仍为 true |
| 读数失败不重试 | t0 失败 | 取时次数仍为 6；后续边界照常成功并保留其区间 |
| 时钟倒退 | c1 < t1（只有 `pre_commit` 为负） | 标 `negative_interval:pre_commit_ns`；`pre_commit_ns = -10` 原样保留；正区间不受影响 |
| 时钟抛普通异常 | 全部读数失败 | 不抛出；`invalid_reason = clock_error:*`；`total_ns` 不存在（不是 0） |
| 时钟抛 `CancellationException` | 全部读数失败 | 不抛出；仍标 `clock_error`；`outcome` 仍是 `returned` |
| 重复进入 commit | `enterCommit` 两次 | 第一层在、第二层三个键全不在、`commit_calls=2`、`commit_reentered` |
| 重复进入 produce | `enterProduce` 两次 | 只有 total 与事实字段、两层子区间都不在、`produce_reentered` |
| 后续清理失败 | produce/commit 正常结束但 execute 标 cancelled | `interrupted` 为空、两段耗时照常保留 |
| 快照不取时 | 连读两次 `toExtras()` | 取时次数不变 |

集成层（真实仓储 + 可控时钟）：

| 形状 | 断言要点 |
|---|---|
| 提交中抛非取消异常 | `outcome=failed`、`error_kind=IllegalStateException`、`interrupted=produce_ns,commit_ns`、`post_commit_ns` 存在、对外仍走既有 `StorageFailure` 映射 |
| 提交期间取消 | `outcome=cancelled`、`interrupted=produce_ns,commit_ns`、`commit_ns` 恰为被挡住的时长、原 `CancellationException` 传播 |
| 会话拒绝 / generation 拒绝 | `outcome=returned` + `result=failure`、`commit_entered=true`、**不标** `interrupted`、两层区间都在 |
| 时钟故障 + 业务成功 | 返回值与落库不变；`missing_boundaries=t0,t1,c1,c2,t2,t3` |
| 时钟故障 + 业务失败 | 仍是 `returned/failure` |
| 汇总 logger 抛异常 | 业务结果与落库不变；尝试次数恰为 1（不递归、不补发）；CT.1 汇总不受影响 |
| logger=null | 业务正常，允许没有这条汇总 |

### 16.5 实际示例记录

`build/cache-commit-timing/ct1b/examples.txt`：由一次性证据用例（`dumpParticipationExamplesForEvidence`，
跑完即从测试源码删除，与 CT.1 的 `examples.txt` 同处理）在**真实执行**中 dump 的八段记录，覆盖
成功 / 无提交 / 非生产者 / 取消 / 先等后转生产者 / 提交异常六类。摘录两段：

成功（`resource_observe`，步进时钟）：

```
message=缓存协调器参与耗时：Browse returned（DefaultMiss），共 41ms
level=Verbose tag=CachingMediaRepository
cache.participation.version=cp1  site=resource_observe  produced=true
produce_calls=1  commit_entered=true  commit_calls=1
outcome=returned  result=success  clock_reads=6
total_ns=41000000  before_produce_ns=1000000  produce_ns=39000000  after_produce_ns=1000000
pre_commit_ns=1000000  commit_ns=37000000  post_commit_ns=1000000
```

非生产者（并入者，等 3ms）：

```
message=缓存协调器参与耗时：Libraries returned（DefaultMiss），共 3ms
cache.participation.produced=false  produce_calls=0  outcome=returned  result=success
clock_reads=2  total_ns=3000000
（无 before_produce_ns / produce_ns / after_produce_ns / pre_commit_ns / commit_ns / post_commit_ns，
  也没有 commit_entered / commit_calls —— 未进入，不是 0）
```

### 16.6 观测开销

由交付时的实际记录读出：**未进入 produce 2 次取时、produce 一次无提交 4 次、produce 一次提交一次 6 次**
（失败也计入，不重试）。`examples.txt` 里六类样本的 `clock_reads` 分别是 6 / 4 / 2 / 2 / (4,6) / 6，
与规则一致。新增日志：**每条参与 1 条 Verbose**（`examples.txt` 里每个 `###` 块对应一次调用）。
**不宣称测量零开销**；本单不要求证明性能零影响，也不把「取时次数是常数」当作性能结论。

### 16.7 各轮证据（命令、退出码、XML 汇总、时间窗）

命令统一为 `.\gradlew.bat <任务> --rerun-tasks --no-build-cache --continue`（Windows JBR + `gradlew.bat`，
经 `powershell.exe -Command`，`*>` 落盘并回显退出码）。XML 一律用解析器统计（`count_suites.py`，不做正则）。
每轮开跑前先删本轮涉及的 `test-results` 目录，避免编译失败时读到上一轮 XML 造成假绿。

| 轮次 | 时间窗 | 退出码 | 套/例/失败/错误 | 证据 |
|---|---|---|---|---|
| 基线（HEAD `f128f738`，工作区干净，起点 blob 与工单一致） | 10:25:55 → 10:30:48 | 0 | data 38/664/0、api 8/58/0、log-viewer 8/61/0（合计 54/783/0） | `baseline/`（`start.txt`、`window.txt`、`xml-*`、`xml-summary.txt`） |
| 红轮（只加测试 + 无行为骨架） | 10:37:24 → 10:40:01 | 1 | data **39/695/30**、log-viewer 1/34/0 | `red/`（`gradle.log`、`window.txt`、`xml-data/`、`xml-logviewer/`、`red.txt`） |
| 绿轮（定向，第一次） | 10:41 → 10:42 | 1 | 5 条红（见 `green/targeted1-red.txt`） | `green/gradle-targeted.log`（**原始 XML 已被下一轮覆盖，未归档**，如实记录） |
| 绿轮（定向，修正测试后） | 10:45 → 10:48 | 0 | 2 套/293/0 | `green/xml-targeted2/`、`green/targeted2-summary.txt` |
| 绿轮（全量） | 10:48:58 → 10:50:51 | 1 | data 39/**698**/1、api 8/58/0、log-viewer 8/**62**/0 | `green/`（`xml-data`/`xml-api`/`xml-logviewer`、`xml-summary.txt`、`window.txt`） |
| 偶发失败隔离复测 ×3（严格串行） | 10:51:03→10:51:49 / 10:52→10:53 / 10:53→10:54 | 每轮 0 | 每轮 1 例 / 0 红 | `green/flake/repeat{1,2,3}-{log,exit.txt,window.txt,xml/}` |
| 变异 Q1–Q12（十二轮，严格串行） | 10:56:20 → 11:10:38（逐轮见各 `window.txt`） | 每轮 1 | 每轮 2 套/293 例，失败 1–15 条 | `mutations/Q*/`（每轮独立目录） |
| 终版（三模块全量 + 两个 Android 编译任务） | 11:13:32 → 11:19:25 | `TESTS_EXIT=0` / `ANDROID_EXIT=0` | data 39/**698**/0、api 8/58/0、log-viewer 8/**62**/0（合计 55/818/0）；`:shared:data:compileAndroidMain` 与 `:shared:platform:api:compileAndroidMain` 实际执行且 `BUILD SUCCESSFUL`（0 条 `e:` 编译错误） | `final/`（`gradle.log`、`gradle-android.log`、`window.txt`、`xml-*`、`xml-summary.txt`） |

新增用例：`:shared:data` 组件层 **14** 例（`CacheParticipationTimingTest`，commonTest）+ 仓储集成 **20** 例；
`:shared:feature:log-viewer` **1** 例（`BuildLogTreeTest.participationSummaryDoesNotChangeGroupingLabelsOrTerminal`）。
`664 + 34 = 698`、`61 + 1 = 62`。

**红轮的范围说明（如实记录）**：红轮的命令同时给了三个 `--tests` 模式（含只匹配 log-viewer 的
`*BuildLogTreeTest`），实际结果是 `:shared:data:desktopTest` **跑完了全部 39 个套件 / 695 例**（过滤器未按
预期收窄），log-viewer 只跑了 1 个套件。这反而使红轮成为一次**全量**回归：当时 30 条红**全部**是新加入的
用例，既有 664 例无一转红。第二次定向绿轮只给两个模式时过滤器正常收窄（2 套/293 例）。**未查明该差异的
机制**，仅如实记录命令、输出与统计。

**红轮里「应红」的三类归属**（工单 §6）：

- **原实现应红（30 条）**：组件层 14 例 + 集成层 16 例（`missingLoggerProducesNoParticipationSummary` 与
  查看器保持性用例不在红集合内，见下）。
- **保持性应绿（2 条）**：`missingLoggerProducesNoParticipationSummary`（logger 缺席时两种实现都「没有
  汇总」，断言的是业务行为与落库，故实现前即绿）与
  `BuildLogTreeTest.participationSummaryDoesNotChangeGroupingLabelsOrTerminal`（只对样本建树，不依赖新组件）。

  > **【已更正：2026-09-27，CT.1b.1】** 此处原文写的是「两者**由变异证明有效**：Q6（多发一条汇总）与
  > Q8（logger 异常传播）落在前者的射程内……」，**该归属错误**，原文作废。实际红集合见 §16.8：
  > `missingLoggerProducesNoParticipationSummary` 在 Q1–Q12 **十二轮里从未红过**（Q6/Q8 的红集合都不含它），
  > 它是一条**纯保持性**用例，**没有**变异证明。Q8 实际捕获的是
  > `participationSummaryLoggerFailureDoesNotChangeBusinessResult`（**logger 抛异常**那条，用
  > `onLog` 只让参与汇总这一条 message 抛）；Q6 捕获的是凡用 `.single()` 取记录的用例——
  > 两者都不是「logger 缺席」用例。查看器保持性用例则由「把 `cache.participation.*` 接进查看器派生」
  > 类改动负责，本轮未做该改动，故只登记其存在。
- **主要由变异证明**：见 §16.8。

### 16.8 变异结果（十二轮，串行，每轮只破坏一个行为）

驱动脚本 `build/cache-commit-timing/ct1b/mutations/run_mutation.py`（每轮独立目录、锚点唯一命中才执行、
跑前清 `test-results`、跑后复制完整原始 XML、逐轮核对恢复哈希；恢复失败立即中止）。
每轮命令：`:shared:data:desktopTest --tests "*CacheParticipationTimingTest" --tests "*CachingMediaRepositoryTest"
--rerun-tasks --no-build-cache --continue --no-daemon`。

| 编号 | 变异 | 落点 | 应有红 | 退出码 | 套/例/失败 | 实际红集合（简写） |
|---|---|---|---|---|---|---|
| Q1 | t1 分两次读取：`before_produce` 终点不再与 `produce` 起点共用读数 | `CacheParticipationTiming` | P1 | 1 | 2/293/14 | P1（脚本时钟「第 7 次取时没有计划」）+ 11 条同族恒等式断言 |
| Q2 | t3 提前到 produce 的 finally，漏掉 execute 退出清理 | `CachingMediaRepository` | P6 | 1 | 2/293/2 | **P6**（`X 的退出清理等待必须落在 after_produce`）+ 已登记波动 |
| Q3 | produced=false 时仍输出第一层并补 0 | `CacheParticipationTiming` | P3/P4 | 1 | 2/293/8 | P3、P4、P2、P8 等 8 条（同族门控） |
| Q4 | 未提交时仍输出第二层并补 0 | `CacheParticipationTiming` | P2 | 1 | 2/293/12 | P2、P3、P4、P8 等 12 条（同族门控）+ 已登记波动 |
| Q5 | execute 的取消归为 failed | `CachingMediaRepository` | P4/P7 | 1 | 2/293/4 | P4、P7（`expected:<cancelled> but was:<failed>`）、P5 |
| Q6 | 一次调用发出两条汇总 | `CachingMediaRepository` | P1 | 1 | 2/293/15 | 15 条（凡用 `.single()` 取记录的都红，含 P1、P3、P6、P9、P12） |
| Q7 | 调用局部记录改为仓库级共享记录 | `CachingMediaRepository` | P9 | 1 | 2/293/7 | **只有** `overlappingCallsKeepSeparateParticipationRecords`（同仓库重叠）红；`twoRepositoriesSharingOneCoordinatorDoNotShareRecords` **保持绿**。附带红：P1/P3/P4/P5/P6/P7（同一实例内的后续调用复用了前一条记录，必然串线） |
| Q8 | 新汇总 logger 异常向业务传播 | `CachingMediaRepository` | P11 | 1 | 2/293/1 | **P11**（业务返回值被异常顶掉）单条 |
| Q9 | `commitRefresh` 异常退出时漏记 c2 | `CachingMediaRepository` | P7 | 1 | 2/293/3 | P7 两条 + P4 一条 |
| Q10 | t3 读数失败时用 0 伪造终点 | `CacheParticipationTiming` | P8 | 1 | 2/293/4 | P8、P11、键集覆盖用例 + 已登记波动 |
| Q11 | produced / commit_entered 的真值绑定到读数成功 | `CacheParticipationTiming` | P8 | 1 | 2/293/1 | **P8**（逐端点失败用例）单条 |
| Q12 | 重复进入 commit 后仍输出看似完整的第二层 | `CacheParticipationTiming` | P8 | 1 | 2/293/1 | **P8**（重复提交用例）单条 |

- **十二轮全部出现预期红，无一轮是编译失败**（每轮都有实际失败用例，日志里无 `e:` 编译错误）。
- **恢复**：每轮用**原始字节**写回（不是反向替换），逐轮核对 `sha256` 与 `git hash-object`（Git blob，
  SHA-1）——两者十二轮全部一致（`restore-hash.txt`）。`CacheCommitTiming.kt`（`a955466c…`）与
  `CacheInFlightCoordinator.kt`（`731a32eb…`）全程未被任何变异触碰，恢复后仍与基线相同。
- **额外失败单列（不自动归因、也不自动排除关联）**：
  `staleHitBackgroundRefreshInheritsParentTrace` 在 **Q2 / Q4 / Q10 三轮**各失败一次——它与本单新记录的
  断言无关，是 `docs/stage-follow-ups.md` 里**已登记**的 traceId 波动（真实 `refreshScope` + `delay`
  赌后台协程时机）。它在同一轮的**全量绿轮**里也失败过一次，隔离复测 3/3 通过。按既有口径：**不计入有效
  变异证据，也不宣布已修复**；本单新增的那条 Verbose 汇总与刷新协程同 trace、同协程，属**时序扰动源之一**，
  故**不能**凭「没改那段代码」排除与本改动的间接因果，只能如实记为**未确定**。

### 16.9 未决失败、偏差与未验证事项

- **未决失败 1：`staleHitBackgroundRefreshInheritsParentTrace`**。全量绿轮 1 次失败（`expected:<uuid> but
  was:<null>`），原始 XML 归档在 `green/flake/original-failure.xml`；此后**严格串行**隔离复测三轮
  （`green/flake/repeat{1,2,3}-*`，含日志、XML、退出码、时间窗），**三轮回退为通过**。按工单口径：
  不凭后续通过宣布已修复，也不凭「不改该段代码」排除关联；**持续保留在 follow-ups**，本单不修。
- **未决失败 2：无**。本轮**未**出现类加载异常（`NoClassDefFoundError` / `ClassNotFoundException`），
  与 CT.1a.1 的 repeat3 不是同一现象，故不在本轮记录。
- **偏差 1（留档格式）**：第一次定向绿轮的原始 XML 未归档（被下一轮覆盖），只保留了该轮 Gradle 日志与由它
  逐行提取的失败清单 `green/targeted1-red.txt`。该轮不是交付轮次（是实现后的中间迭代），已如实登记。
- **偏差 2（工具行为未查明）**：红轮的 `--tests` 过滤器未按预期收窄 `:shared:data:desktopTest`
  （跑完全部 39 套件）。命令、输出与统计已如实记录，机制未查明。
- **未做真机测量**：本单只交付测量能力与测试证据，**不含任何真机样本**，不宣称性能改善，也不宣称
  「协调器连带等待解释了真机长尾」。
- **已做 Android 编译，未做 Android/Desktop 真机运行**。
- **未覆盖**：播放解析的 `execute`（共用同一个协调器单例，见 §16.2 与 ADR-0075 §12 的更正）、
  `invalidateServer`、不带计时记录的写入者（`cacheItemLibraryAttribution` / `writeCachedDetail` /
  `writeCachedPersonDetail` / `PendingOperationStore` 入队 / 成员投影）。membership 的**回源网络**
  也在记录之外。
- **不宣称**：CT.1 系列已完全验收、CT.2 已完成、测量零开销、既有 traceId 波动已修复。

## 17. CT.1b.1（2026-09-27）：补齐参与测量的收尾诊断、观测故障隔离与验收证据

对应工单 CT.1b.1；ADR：[ADR-0075](../adr/0075-cache-commit-timing-attribution.md) 的 v1.4 修订
（§16.5 第 6 条 + §16.12）与 §16.8 的更正。证据目录 `build/cache-commit-timing/ct1b1/`（不入库）。
本单只补三件事：遗漏退出诊断、观测保护边界、真实取消叠加观测故障；另加报告更正。
**架构不变**：每次 `execute` 独立记录、produce 闭包与 `CacheRefreshContext` 显式传递、六个边界、
两层区间、既有字段含义与正常路径 2/4/6 次取时规则全部保持；记录版本仍 `cp1`。

### 17.1 两处补修：原因 → 影响 → 修补

| # | 原因（CT.1b 的缺口） | 影响 | 修补 |
|---|---|---|---|
| 1 | `finish` 只按进入次数与可用读数算区间，**从不检查**「已进入的阶段是否收到退出观测」 | 「进了提交但漏掉 `exitCommit()`」会产出 `commit_entered=true`、无 `commit_ns`、却 `measurement_invalid=false` 的**不完整却未标无效**的记录；漏 `exitProduce()` 同理 | `finish` 收尾自检：`commitCalls>0 && !commitExited` → `phase_unclosed:commit`；`produceCalls>0 && !produceExited` → `phase_unclosed:produce`；同时遗漏时按固定顺序输出 `phase_unclosed:commit,produce`。**不补读、不伪造端点、不进 `missing_boundaries`**，首因语义不变 |
| 2 | 只有**时钟调用**包在 try/catch 里，而 KDoc 写成「每个公开方法都不会抛异常」；`measuredExecute` 里 `finish` 作为实参**先于** `logParticipationSummary` 的 try/catch 求值 | 快照生成一旦抛出会**顶替业务异常**；类文档的承诺超出代码实际覆盖范围 | 组件 KDoc 收窄到实际保证的范围；生产调用点用同文件内的窄 helper `runParticipationObservation` 逐点保护五步观测（建记录 / `enterProduce`+`exitProduce` / `enterCommit`+`exitCommit` / t3+快照 / extras+发送） |

**为什么「遗漏退出」要单独成诊断而不是复用 `clock_error`**：两者的事实不同——前者是记录**少了一段**，
后者是读数**失败了**。混在一起会让「记录不完整」看起来像「时钟偶尔读不出来」，前者才是必须立刻发现的
测量自检缺陷。两者都保持 `invalid_reason` 首因 + `missing_boundaries` 语义不变。

**固定顺序为何是 `commit,produce`**：按工单 §2 给出的列举顺序；`produce_calls` / `commit_calls` 两个
计数键不变，故消费方也能自行判断到底哪一段没收尾。

### 17.2 条款 → 代码 → 测试

| 工单条款 | 代码落点 | 测试 |
|---|---|---|
| §2 遗漏 commit 退出标无效 | `CacheParticipationTiming.noteUnclosedPhases` | **A1** `missingCommitExitIsFlaggedAsUnclosedWithoutFakingEndpoints` |
| §2 遗漏 produce 退出标无效 | 同上 | **A2** `missingProduceExitIsFlaggedAsUnclosedWithoutFakingEndpoints` |
| §2 两者同时遗漏用固定顺序 | 同上 | **A3a** `bothMissingExitsAreListedInAFixedOrder` |
| §2 与读数失败严格区分 | `produceExited` / `commitExited` 标记 | **A3b** `failedExitReadingIsNotReportedAsAnUnclosedExit` |
| §2 保留首因 | `noteInvalid` 不变 | **A3c** `earlierClockErrorSurvivesAlongsideAnUnclosedExit` |
| §2 正常路径不误报 | 门控只在 `> 0 && !exited` 时触发 | **A3d** `normalPathsWithoutProduceOrWithoutCommitAreNotFlagged` |
| §2 不补读、不伪造端点、不进 missing_boundaries | `capture` 不变 | A1/A2/A3a 的 `clock_reads` 与 `missing_boundaries` 断言 |
| §3 观测保护 helper | `runParticipationObservation`（生产调用点实际使用） | **A4a** `observationGuardKeepsFailuresInsideAndDoesNotRetry`、**A4b** `failedObservationDoesNotConsumeTheFollowingBusinessStep` |
| §3 建记录 / 边界 / 快照 / 汇总逐点保护 | `measuredExecute`、`emitParticipationSummary`、`commitRefresh` 包装 | 静态核对（§17.4）+ 既有 P11 两条 + A5–A7 |
| §3 业务 lambda 不在吞异常块内 | `execute` / `produce` / `commitRefreshBody` 全在保护块外 | 既有 `commitFailureKeepsProduceAndCommitInterrupted`（异常仍按原映射暴露）+ §17.4 |
| §4 真实取消 + 时钟故障 | —— | **A5** `cancelledBusinessKeepsItsPropagationWhileTheParticipationClockFails` |
| §4 真实取消 + 汇总 logger 故障 | —— | **A6** `cancelledRefreshSurvivesAParticipationSummaryLoggerFailure` |
| §4 真实取消 + logger 缺席 | —— | **A7** `cancelledBusinessKeepsItsSemanticsWithoutAnyLogger` |

### 17.3 红轮：A1/A2 的失败消息

红轮命令：`:shared:data:desktopTest --tests "*CacheParticipationTimingTest" --tests "*CachingMediaRepositoryTest"
--rerun-tasks --no-build-cache --continue`。结果 **2 套 / 304 例 / 5 红**（`red/red.txt`、`red/xml/`）：

| 用例 | 失败首行 | 归属 |
|---|---|---|
| A1 `missingCommitExitIsFlaggedAsUnclosedWithoutFakingEndpoints` | `java.lang.AssertionError: expected:<true> but was:<null>`（红在 `measurement_invalid` 断言上，与工单预期一致） | 原实现应红 |
| A2 `missingProduceExitIsFlaggedAsUnclosedWithoutFakingEndpoints` | `java.lang.AssertionError: expected:<true> but was:<null>` | 原实现应红 |
| A3a `bothMissingExitsAreListedInAFixedOrder` | `expected:<phase_unclosed:commit,produce> but was:<null>` | 原实现应红 |
| A4a `observationGuardKeepsFailuresInsideAndDoesNotRetry` | `java.lang.IllegalStateException: observation exploded`（保护块当时还不吞异常） | 骨架应红 |
| A4b `failedObservationDoesNotConsumeTheFollowingBusinessStep` | `java.lang.IllegalStateException: begin exploded` | 骨架应红 |

其余新增用例（A3b–A3d、A5、A6、A7）在红轮里**保持绿**——它们是**保持性/表征**用例，由 §17.5 的变异
（R3 / Q8-rerun）与既有 P11 证明其有效。**A1/A2 红在 invalid 断言而非编译错误**：该轮
`GRADLE_EXIT=1` 且失败是实际断言，`e:` 编译错误 0 条。
（该轮之前另有一次**编译失败**的尝试，已如实另存为 `red/gradle.attempt1-compile-failed.log`，
不计入任何一轮证据。）

### 17.4 观测保护范围清单（逐点核对）与 A4 的验证方式

| # | 观测步骤 | 生产落点 | 保护方式 | 失败后的行为 |
|---|---|---|---|---|
| 1 | 创建记录 | `measuredExecute` 开头 `runParticipationObservation { CacheParticipationTiming.begin(...) }` | 窄 helper | 本次**没有**参与记录；业务照常执行一次 |
| 2 | t1 | `observe { it.enterProduce() }` | 窄 helper | **放弃整条观测**（记录置空、不发汇总） |
| 3 | t2 | produce 的 `finally` 里 `observe { it.exitProduce(completed) }` | 窄 helper | 同上 |
| 4 | c1 / c2 | `commitRefresh` 包装里的 `runParticipationObservation { … enterCommit/exitCommit }` | 窄 helper | 记录**保留**并由 `phase_unclosed:commit` 标成结构性无效 |
| 5 | t3 + 快照 | `emitParticipationSummary` 里的 `runParticipationObservation { snapshot = active.finish(...) }` | 窄 helper | 没有这条汇总；原结果/原异常不受影响 |
| 6 | extras + 格式化 + 发送 | `logParticipationSummary` 自身的 try/catch（CT.1b 既有） | try/catch | 没有这条汇总；不递归、不补发 |

业务侧：`inFlightCoordinator.execute(...)` 调用、`produce(...)`、`commitRefreshBody(...)` **全部在保护块
之外**——业务 lambda 从不进入任何吞异常块（静态核对：上表 6 个保护块内没有任何业务调用）。

**A4 的直接注入验证 / 静态核对范围（必须分开读）**：

- **直接执行验证**：`runParticipationObservation` 本身——普通异常、`CancellationException` 都不外泄、
  成功时返回 `true`、动作只执行一次（A4a）；以及「观测失败不消耗紧随其后的业务步骤」（A4b，与
  `measuredExecute` 的语句顺序同形）。
- **集成验证（真实故障，不注入）**：`participationClockFailureDoesNotChangeBusinessResult`（时钟故障下
  返回值与落库不变）、`participationSummaryLoggerFailureDoesNotChangeBusinessResult`（参与汇总 logger
  抛异常时业务与 CT.1 汇总均不变）、A5/A6/A7（真实取消叠加观测故障）。
- **仅静态核对**：把 `begin` / `finish` **本身**注入成失败（生产没有、也按工单要求不新增故障注入钩子），
  因此上表 1 与 5 行的「失败后行为」是**按代码结构核对**的结论，不是执行验证。第六行由
  `participationSummaryLoggerFailureDoesNotChangeBusinessResult` 执行验证。

### 17.5 针对性变异（六轮，串行，每轮只破坏一个行为）

驱动脚本 `build/cache-commit-timing/ct1b1/mutations/run_mutation.py`（每轮独立目录、锚点唯一命中才执行、
跑前清 `test-results`、跑后复制完整原始 XML、逐轮核对恢复哈希；恢复失败立即中止）。每轮命令与 CT.1b
的变异轮相同（两个类，304 例）。

| 编号 | 变异 | 落点 | 应有红 | 退出码 | 套/例/失败 | 实际红集合 |
|---|---|---|---|---|---|---|
| R1 | 去掉 commit 遗漏退出的 invalid 检查 | `CacheParticipationTiming` | A1 | 1 | 2/304/2 | **A1**（`measurement_invalid` 仍为 null）+ A3a（同时遗漏时理由退化成只剩 produce） |
| R2 | 去掉 produce 遗漏退出的 invalid 检查 | `CacheParticipationTiming` | A2 | 1 | 2/304/3 | **A2** + A3a + **额外失败**：`staleConsumersShareOneBackgroundRefreshPerCacheKey`（见下） |
| R3 | 让新增观测保护边界的异常外泄 | `CacheParticipationTiming` | A4a/A4b | 1 | 2/304/2 | **A4a + A4b**（恰好两条，无附带） |
| Q8-rerun | 新参与汇总 logger 异常向外传播 | `CachingMediaRepository` | 原 P11 + A6 | 1 | 2/304/2 | **P11**（业务返回值被异常顶掉：`Expected value to be of type DomainResult.Success`）+ **A6**（同一断言形状） |
| Q9-rerun | `commitRefresh` 异常退出时漏记 c2 | `CachingMediaRepository` | 原 P7 | 1 | 2/304/3 | P7 三条（`commitFailureKeepsProduceAndCommitInterrupted`、`cancellationInsideCommitMarksCommitInterrupted`、`cancellationWhileWaitingForCoordinatorStateLockStaysInsideTheCommitInterval`） |
| Q10-rerun | t3 失败时用 0 伪造终点 | `CacheParticipationTiming` | 原 P8 | 1 | 2/304/3 | P8（逐端点失败用例）+ 键集覆盖用例 + `participationClockFailureDoesNotChangeBusinessResult` |

- **六轮全部出现预期红**，无一轮是编译失败（每轮都有实际失败用例，日志里 `e:` 编译错误 0 条）。
- **额外失败单列（不自动归因，也不自动排除关联）**：R2 轮里
  `staleConsumersShareOneBackgroundRefreshPerCacheKey` 失败一次（`expected:<2> but was:<3>`）。
  它是 `docs/stage-follow-ups.md` 里**已登记**的陈旧刷新类偶发（真实 `refreshScope` + 固定 `delay` 赌
  后台协程完成时机，期望 2 次回源、实测偶发 3 次），与本单的收尾诊断没有已知关联，但**不据此排除**
  间接时序影响——如实单列，不计入有效变异证据。本轮**未**出现 traceId 波动与类加载异常。
- **恢复**：每轮用**原始字节**写回（不是反向替换），逐轮核对 `sha256` 与 `git hash-object`（Git blob，
  SHA-1）——六轮全部一致（各轮 `restore-hash.txt`）。
- **R3 打的是生产实际使用的 helper**：`runParticipationObservation` 由 `measuredExecute` 的五个调用点
  与 `commitRefresh` 包装的两个边界观测共同使用，测试直接调用同一个函数，不是测试侧另写的 try/catch。
  构造保护与收尾保护**共用同一个实现**，故不需要按 R3a/R3b 拆分。

### 17.6 各轮结果与证据路径

命令统一为 `.\gradlew.bat <任务> --rerun-tasks --no-build-cache --continue`（Windows JBR + `gradlew.bat`，
经 `powershell.exe -Command`，`*>` 落盘并回显退出码；变异轮另加 `--no-daemon`）。XML 一律用解析器统计
（`build/cache-commit-timing/ct1b/count_suites.py`）。

| 轮次 | 时间窗 | 退出码 | 套/例/失败/错误 | 证据 |
|---|---|---|---|---|
| 基线（HEAD `e1b50fdd`，工作区干净，起点 blob 与工单一致） | 14:22:42 → 14:26:35 | 0 | data 39/698/0、api 8/58/0、log-viewer 8/62/0（合计 55/818/0） | `baseline/` |
| 红轮（第一次尝试：测试引用了私有属性，**编译失败**，不计入） | —— | 1 | 无 XML | `red/gradle.attempt1-compile-failed.log` |
| 红轮（第二次：测试假设修正前，7 条红含 2 条测试自身错误） | 14:32:22 → 14:35:40 | 1 | 2/304/7 | `red/red-attempt2.txt`、`red/xml-attempt2/` |
| **红轮（有效）** | 14:36:15 → 14:39:24 | 1 | 2/304/**5** | `red/`（`gradle.log`、`red.txt`、`xml/`、`window.txt`） |
| 绿轮（定向，c1/c2 保护前） | —— | 0 | 2/304/0 | `green/gradle-targeted.log` |
| 全量（c1/c2 保护前，中间检查） | 14:43 → 14:46 | 0 | data 39/709/0、api 8/58/0、log-viewer 8/62/0（829/0） | `green/gradle-full-attempt1.log`、`green/xml-full-attempt1/` |
| 绿轮（定向 + CT.1 系列保持，c1/c2 保护后） | —— | 0 / 0 | 定向 2/304/0；`*CacheCommitTimingTest`+`*CacheInFlightCoordinatorTest` 合并 4/324/0 | `green/gradle-targeted2.log`、`green/gradle-ct1-keep.log`、`green/xml-ct1-keep/`、`green/ct1-keep-summary.txt` |
| **绿轮（全量，官方）** | 14:52:39 → 14:56:15 | 0 | data 39/**709**/0、api 8/58/0、log-viewer 8/62/0（合计 55/**829**/0） | `green/`（`gradle.log`、`xml-data`/`xml-api`/`xml-logviewer`、`xml-summary.txt`、`window.txt`） |
| 新增取消测试串行重复 ×3 | 见各 `repeat*-window.txt` | 每轮 0 | 每轮 1 套 / **3 例** / 0 红 | `green/cancel-repeat/repeat{1,2,3}-{log,exit.txt,window.txt,xml/,summary.txt}` |
| 变异 R1–R3 / Q8–Q10-rerun（六轮串行） | 见各 `window.txt` | 每轮 1 | 每轮 2/304/2–3 | `mutations/<编号>/` |
| 终版（三模块全量 + 两个 Android 编译） | 见 §17.7 | 见 §17.7 | 见 §17.7 | `final/` |

新增用例：组件层 **8** 例（A1、A2、A3×4、A4×2）+ 集成层 **3** 例（A5–A7），共 **11** 例；
`818 + 11 = 829`。定向绿轮只为验证新用例与既有 CT.1b 用例，故是 304 例（不是全量）。

**绿轮的原始 XML 留档差异（如实记录）**：`green/gradle-targeted2.log` 那一轮的 XML 被紧随其后的
`CT1_KEEP` 轮覆盖，未单独归档（两轮退出码都在各自日志里）；`green/xml-data` 属于**官方全量绿轮**
（829 例），不是定向轮。

### 17.7 终版与未验证事项

**终版（2026-09-27 15:11:24 → 15:17:31）**：三模块全量 `TESTS_EXIT=0`，data **39/709/0**、api 8/58/0、
log-viewer 8/62/0（合计 55/**829**/0，失败 0、错误 0）；随后
`:shared:data:compileAndroidMain`（**实际执行**）与 `:shared:platform:api:compileAndroidMain`
（该模块源码未变，任务为 `UP-TO-DATE`）`BUILD SUCCESSFUL`，`e:` 编译错误 0 条，`ANDROID_EXIT=0`。
证据：`final/`（`gradle.log`、`gradle-android.log`、`window.txt`、`xml-{data,api,logviewer}`、
`xml-summary.txt`）。**禁止修改文件的 hash 与起点逐字相同**：`CacheCommitTiming.kt` `a955466c…`、
`CacheInFlightCoordinator.kt` `731a32eb…`、`LogEntry.kt` `1a5402b0…`、`DataModule.kt` `e00b16a7…`、
`RealPlaybackUseCase.kt` `333eb9ce…`；只有本单允许修改的两个文件变了 blob
（`CacheParticipationTiming.kt` `7e6b6ade…` → `303adf69…`、`CachingMediaRepository.kt` `244f3751…` → `d8d67562…`）。

**未验证 / 不宣称**：

- 本单**未做真机测量**、**未做 Android/Desktop 真机运行**，不宣称真机归因、CT.2 或性能优化有任何进展。
- **不宣称**「漏执行 `finally`」在正常生产流程中发生过：`phase_unclosed` 是**测量自检**，触发它说明
  记录本身少了收尾观测，不说明业务写入有问题；本单也没有为它补任何业务侧兜底。
- **不宣称**观测故障已被注入到真实仓库的每一个构造 / 快照步骤（见 §17.4 的「仅静态核对」一行）。
- **不声称**测量零开销：本单新增的诊断只在收尾多一次状态判断，不增加取时次数（A1/A2 各自断言
  `clock_reads` 为 5 / 3，正常路径仍是 2/4/6）。
- **未触及**：协调器、`CacheCommitTiming`、`DataModule`、`RealPlaybackUseCase`、SQL / 事务 / 锁 /
  调度 / 取消行为、采样 / 超时 / 重试 / 阈值；`LogEntry.kt` 与 ADR-0048 **未改**（没有新增日志键）。
- **既有未决项保持未决**：`staleHitBackgroundRefreshInheritsParentTrace` 的 traceId 波动、
  陈旧刷新类偶发（R2 轮再次出现一次）、既往类加载异常——本单不修、不调查、也不宣布已解决。

**本单偏差（逐条如实登记）**：

1. **红轮有两次不计入的尝试**：第一次因新测试引用了私有属性而**编译失败**（工单明确「编译失败不能算
   有效红」），日志另存 `red/gradle.attempt1-compile-failed.log`；第二次仍有 7 条红，其中 2 条是**测试
   自身假设写错**（`earlierClockErrorSurvivesAlongsideAnUnclosedExit` 的脚本时钟少给了一次读数、
   A6 忘了初始化前的 `browseOnce` 也发过一条汇总），修正后才得到有效红的 5 条。前两次的日志与
   汇总都保留（`red/red-attempt2.txt`、`red/xml-attempt2/`），未覆盖。
2. **一次中间全量**：c1/c2 保护补齐**之前**跑过一次三模块全量（829/0），它不是交付轮次，日志与 XML
   另存为 `green/gradle-full-attempt1.log`、`green/xml-full-attempt1/`，**不冒充**官方绿轮。
3. **定向绿轮的 XML 覆盖**：`gradle-targeted2.log` 那一轮的 XML 被紧随其后的 CT.1 保持轮覆盖，
   未单独归档；两轮退出码都在各自日志里。官方全量绿轮的 XML 完整归档。
4. **`:shared:platform:api:compileAndroidMain` 为 `UP-TO-DATE`**：该模块源码本单未改（`LogEntry.kt`
   未动），任务确实被调度但没有重新编译；`:shared:data:compileAndroidMain` 是**实际执行**的。
5. **A4 的验证边界**：见 §17.4——`begin` / `finish` 的**注入式**失败没有做（不新增生产故障注入钩子），
   那两行是静态核对结论，报告中没有把它写成「已在真实仓库注入过」。

### 17.8 原 §16 的报告更正清单

| 位置 | 原写法（作废） | 更正后 |
|---|---|---|
| §16.8 Q7 行 | 「P9 两条 + …」 | **只有** `overlappingCallsKeepSeparateParticipationRecords` 红；`twoRepositoriesSharingOneCoordinatorDoNotShareRecords` **保持绿**（变异只在一个仓库实例内共享记录，跨实例仍互不影响）。跨仓库用例保持通过是合理结果，**不**为了凑红改变异 |
| §16.7 保持性应绿 | 「两者**由变异证明有效**：Q6 与 Q8 落在前者的射程内」 | 该归属**错误**：`missingLoggerProducesNoParticipationSummary` 在 Q1–Q12 **从未红过**，是**纯保持性**用例、**没有**变异证明；Q8 实际捕获的是 `participationSummaryLoggerFailureDoesNotChangeBusinessResult`（logger 抛异常那条），Q6 捕获的是凡用 `.single()` 取记录的用例 |
| §16.7 全量绿轮 | 表格已记 data 698/**1 红**（既有 traceId 波动）、终版 818/0 | 数字本身正确；另加说明：**`e1b50fdd` 提交正文里「绿轮全量：data 698/0 … 合计 818/0」的写法把「绿轮」（含 1 条既有波动）与「终版」（全绿）混在一起**，以本报告表格为准；历史提交不改写 |
| §16.1 / ADR §16.8 | 「记录侧全吞」「记录侧不抛异常」 | 超出 CT.1b 代码实际覆盖范围（当时只有时钟调用有 try/catch）。改为：组件只主张实际保证的范围（取时失败 / 重复进入 / 遗漏退出 / 负区间记成诊断），逐点保护由 `runParticipationObservation` 提供（CT.1b.1 补齐） |
| §16.7 并发重复证据 | 未指明 | P3–P6 的通过证据取自**三轮未变异的既有轮次**：`green/xml-targeted2`（同轮 XML 未归档）、`green/xml-data`（官方全量绿轮）、`final/xml-data`（终版）——**没有**另做三轮专门复测，不冒充 |
| §16.9 未决失败 | 全量绿轮 1 次 traceId 失败 + 隔离复测 3/3 通过 | **保留不改**；本单全量绿轮与终版**未**再次出现该波动，但**不**据此宣布已修复 |

## 18. CT.4（2026-09-29）：业务写锁尝试的等待 / 锁内 / 退出观测

本单补的是**观测**，不是优化：不改锁范围、并发度、调度、SQL、事务与 GC 策略，不改协调器，不修鉴权。
它回答的是真机（CT.3c）留下的问题——「启动批次业务锁等待中位约 4788.68ms，但记录里只有
`commitRefresh` 一条有计时，另外三个持锁写入点完全没有记录」。新增命名空间与键的契约见
ADR-0048 决策 28m；覆盖边界与旧盲区的关系见 ADR-0075 §12 的 2026-09-29 补充。

### 18.1 工单条款 → 代码 → 测试映射

| 工单 §5 条款 | 落点 | 用例 |
|---|---|---|
| 一次锁尝试 = 一条记录；四个固定分类 | `CacheWriteLockAttempt.begin` 的 `operation` / `path` | `everyInstrumentedWriteLockSiteEmitsItsOwnOperationClass` |
| 锁实例标识 + 尝试标识，不共享「当前尝试」 | `cacheWriteLockId`（实例级）+ `CacheWriteLockAttempt.attemptId`（尝试级） | `twoRepositoriesReportDistinctWriteLocks`、`contendedWriteLockAttemptsKeepSeparateIdentitiesAndWaitInsideTheHoldersBody` |
| 四个边界与三个区间的语义 | `waitStart` / `bodyEnter` / `bodyExit` / `callEnd` | `uncontendedWriteLockAttemptEmitsOneRecordWithExactBoundaries`（步进时钟下每段恰为一个步长） |
| 等锁取消不得伪造 `body_enter`/`body_exit` | `snapshot` 里三个子区间由 `bodyEntered` 门控 | `cancellationWhileWaitingForTheWriteLockKeepsEnteredFalseAndPropagates` |
| 未取得时间值不补 0 / 不沿用上次读数 | `capture` 每边界只取时一次、失败记 `clock_error` 并留 `null` | `writeLockClockFailureKeepsBusinessAndEmitsNoFabricatedDurations` |
| 保持业务行为：原锁、原范围、不增挂起点 | `runObservedCacheWriteLock` 仍是同一个 `cacheWriteMutex.withLock` | 全量回归（§18.6） |
| 先完成解锁，再构建与发送日志 | 四个接入点的 `finally` 中 `emitCacheWriteLockAttempt` | `writeLockRecordIsEmittedAfterUnlockAndOutsideTheCoordinatorCallback` |
| `commit_refresh` 的发送必须在协调器回调之外 | `commitRefresh` 的 `finally`（在 `commitRefreshBody` 之外） | 同上（第二个探针 `invalidateServer`） |
| 观测自身失败不改变业务结果或覆盖原异常 | `runParticipationObservation` 包住每一步；业务 lambda 从不进吞异常块 | `failureInsideTheWriteLockIsRecordedAndTheLockStaysUsable`、`writeLockLoggerFailureDoesNotReplaceResultExceptionOrUnlock` |
| 不写会驱动查看器状态的键 | `toExtras()` 只写 `cache.write_lock.*` | `assertWriteLockKeysAreIndependent`（每个进入锁内的用例都调用） |
| 无阈值 / 采样 / 截断 / 重试 | 代码内不存在 | 静态核对（§18.7） |

### 18.2 四处接入点与发出位置

| # | 接入点 | 分类 | 发出位置 |
|---|---|---|---|
| 1 | `cacheItemLibraryAttribution` | `item_library_attribution` | 该方法的 `try/finally`，`runObservedCacheWriteLock` 返回之后 |
| 2 | `writeCachedDetail` | `media_detail` | 同上（早于外层 `catch` 的 `CacheWriteOutcome.Failed`，不改变其语义） |
| 3 | `writeCachedPersonDetail` | `person_detail` | 同上 |
| 4 | `commitRefreshBody` 内的提交写入 | `commit_refresh`（附 `path`） | **`commitRefresh` 的 `finally`**——协调器回调之外、`cacheWriteMutex` 之外、且晚于 CT.1b 的 `exitCommit`（c2），故不进 `cache.timing.*` / `cache.participation.*` 的任何区间 |

`membershipStateMutex` **不在**观测范围内；整个数据库驱动**没有**被包装；未经 `cacheWriteMutex`
的写入不归入本记录。四处接入点数量与锁语义在改前逐处核对，与工单一致（`grep -rn cacheWriteMutex`
共 4 处 `withLock`，另有一处注释提到 materializer 旁路不经该锁）。

### 18.3 记录字段（`cache.write_lock.*`，版本 `cwl1`）

- **身份**：`lock_id`（每个仓储实例一把锁一个标识，`Uuid.random()`，沿用项目既有 ID 生成能力）、
  `attempt_id`（每次尝试一个）、`op`（四个固定分类）、`path`（仅 `commit_refresh`，取
  `CommitWritePath` 既有取值）、`version`。
- **事实**：`entered`（是否执行到原 `withLock` lambda，与读数成败无关）、`outcome`
  （`returned` / `failed` / `cancelled`，只描述锁作用域如何结束）、`error_kind`（异常类简单名）。
- **区间**：`total_ns` = `lock_call_end − wait_start`；`wait_ns` = `body_enter − wait_start`；
  `body_ns` = `body_exit − body_enter`；`call_tail_ns` = `lock_call_end − body_exit`。
  未进入锁内时三个子项**都不写**（只留 `total_ns`）。
- **边界坐标**（`wait_start_ns` / `body_enter_ns` / `body_exit_ns` / `lock_call_end_ns`）：四个边界那次
  取时的**原值**（同一单调时间源、不归零、不额外取时；未到达或读数失败时**不写键**）。区间是同一份
  读数相减，坐标是那份读数本身。**这四个键初版没有**，是 CT.4 验收时发现的缺口，由 CT.4.1 补入
  （语义与证据见 §18.8）。
- **诊断**：`interrupted`（至多 `body_ns`）、`measurement_invalid`、`invalid_reason`、
  `missing_boundaries`（稳定顺序 `wait_start,body_enter,body_exit,lock_call_end`）、`clock_reads`（正常为 4）。
- **语义红线**（写进 `LogContext` 键注释与组件 KDoc）：`body_ns` 不是纯 SQL / 纯 CPU / 完整物理持锁
  时间；`lock_call_end` 不是精确的底层解锁时刻，`call_tail_ns` 因此不是「解锁耗时」；三者都不回答
  「谁挡住了我」。

### 18.4 测试（11 例，全部 desktopTest，真仓储 / 真 Mutex / 真 SQL / 真协调器）

| 用例 | 覆盖的工单要求 | 关键构造 |
|---|---|---|
| `uncontendedWriteLockAttemptEmitsOneRecordWithExactBoundaries` | 无竞争正常返回 | 步进时钟：四个边界各取时一次 ⇒ 三段各 1 步长、`total` 3 步长、`clock_reads=4` |
| `contendedWriteLockAttemptsKeepSeparateIdentitiesAndWaitInsideTheHoldersBody` | 同锁两次竞争、分类与标识不串线 | SQL 门闩挡住第一次尝试的锁内写入；第二次尝试的 `wait_start` 由步进时钟**第 3 次读数**标记（正向到达证据），门闩只在拿到该证据后才放行 ⇒ 持有者 `body_ns` 恰为 2 步长（等待者的 `wait_start` 落在其锁内） |
| `cancellationWhileWaitingForTheWriteLockKeepsEnteredFalseAndPropagates` | 等锁期间取消 | 同一个门闩构造；断言 `entered=false`、无三个子项、`total_ns` 可得、无 `missing_boundaries` / `interrupted`、原取消传播、分类与持有者不串线 |
| `failureInsideTheWriteLockIsRecordedAndTheLockStaysUsable` | 锁内业务异常 | 写语句钩子抛 `IllegalStateException`；断言 `outcome=failed`、`interrupted=body_ns`、异常链里能找回业务异常本体、随后一次调用仍能取锁并落库 |
| `cancellationInsideTheWriteLockIsRecordedWithoutReplacingIt` | 锁内取消 | 详情写入的**锁内会话校验**被门挡住 ⇒ 真实任务取消落在锁内挂起点；断言 `cancelled` + `body_ns` 中断 + 原取消传播 + 随后调用仍能取锁 |
| `writeLockClockFailureKeepsBusinessAndEmitsNoFabricatedDurations` | 时钟故障 | 全读数抛异常；断言 `entered=true`（事实不因读数失败被抹）、`clock_error:*`、四个边界全进 `missing_boundaries`、**没有任何 `_ns` 键**、业务落库不变 |
| `writeLockLoggerFailureDoesNotReplaceResultExceptionOrUnlock` | logger 故障 | 门控 logger 对写锁记录抛异常；分别验证「业务成功照常落库」「业务异常仍原样抛出」「两个装置随后都还能取锁」，并断言 logger 确实被调用过（防空转） |
| `twoRepositoriesReportDistinctWriteLocks` | 多仓储实例 | 两个 fixture 各自一把锁；`lock_id` 与 `attempt_id` 都不同 |
| `everyInstrumentedWriteLockSiteEmitsItsOwnOperationClass` | 四个调用点均接入 | 四条真实生产路径各一次，逐条断言分类与「恰好一条」；`commit_refresh` 另断言 `path=libraries` |
| `sessionRejectionInsideTheLockIsARecordedAttemptWhileEarlierReturnsAreNot` | 提前返回 / 会话拒绝 / 详情失败语义 | (a) 无会话 ⇒ 无记录；(b) generation 拒绝 ⇒ 回调未执行 ⇒ 无记录；(c) 锁内会话身份变化 ⇒ 有一次 `returned` 记录且拒绝语义不变；(d) 详情缓存写失败 ⇒ 详情仍返回，记录 `failed` |
| `writeLockRecordIsEmittedAfterUnlockAndOutsideTheCoordinatorCallback` | 发送位置 | 门控 logger 停住**第一条**记录发送，期间跑两个探针：归属写入（需 `cacheWriteMutex`）与 `invalidateServer`（需该 identity 的 `state.mutex`）。两者都在门闩未放行时完成 |

`writeLockRecords(...)` 按 **extras 里有 `cache.write_lock.version`** 筛选，不按文案，避免改文案后用例
变成永远为空。

### 18.5 变异结果（串行，每轮只破坏一个行为）

| 轮次 | 变异 | 期望红 | 结果 |
|---|---|---|---|
| M1 | 把 `commit_refresh` 的发送挪进**锁内** | 发送位置用例 | **红**（超时：探针取不到锁） |
| M2 | 把发送挪进**协调器回调内** | 发送位置用例 | **红**（超时：`state.mutex` 被占） |
| M3 | `entered` 恒为 `true` | 等锁取消用例 | **红**（`expected:<false> but was:<true>`） |
| M4 | 端点缺失时**补 0** | 时钟故障用例 | **红**（出现 `*_ns=0`） |
| M5 | `bodyExit` 不记中断 | 锁内异常用例 | **红**（`expected:<body_ns> but was:<null>`） |
| M6 | 读数失败**不留诊断** | 时钟故障用例 | **红**（`measurement_invalid` 缺失） |
| M7 | 丢掉 `commit_refresh` 的 `path` 分类 | 等锁取消用例 | **红**（`expected:<libraries> but was:<null>`） |
| M8 | 人物详情写入分类写成 `media_detail` | 四站点用例 | **红**（`expected:<person_detail> but was:<media_detail>`） |

每轮只跑映射用例（`--tests` 单个用例，日志 `logs/mutant-mN.log`，XML `xml-mutant-mN/`）；
八轮全部按预期红，且红都落在**为该变异选定的断言**上；随后逐轮回滚（回滚后 `grep` 变异标记为空）。
M1/M2 的红形是 `runTest` 的 60s 超时（探针在错误实现下永远等不到锁），其余六轮是断言失败，
消息见表内与 `xml-mutant-mN/`。

### 18.6 红轮、绿轮与证据

- **红轮（测试自身缺陷，2 例）**：① 等锁取消用例在**放行门闩之前**读记录，而持有者的记录要到解锁
  之后才发出 ⇒ 断言「两条」失败；② 原异常用 `assertSame` 断言，但 kotlinx.coroutines 的栈恢复会在
  异常跨 `withContext` 边界时生成副本（`_COROUTINE._BOUNDARY`，副本 `cause` 指回原对象）。
  改为「类型 + 消息 + cause 链里能找回本体」后转绿——这是**协程机制**的行为，不是观测替换了异常。
  这两轮的归档情况见 §18.7 的「红轮归档不完整」一条（第一次的日志/XML 被后续轮覆盖）。
- **定向绿轮**：13 例全绿（11 例新增 + 2 例调整期望值的 CT.1 用例），`TARGETED_EXIT=0`，
  `logs/targeted-green.log`、`xml-targeted-green/`。
- **全量轮（两轮，均为 `--rerun-tasks --no-build-cache --continue`）**：
  - 中间轮：**729 例 / 2 红**（正是 §18.7 那两条 CT.1 步长断言），`GRADLE_EXIT=1`；
  - 官方轮（冻结版本、上述两处调整之后）：**729 例 / 0 失败 / 0 错误 / 0 跳过**（40 个测试类），
    `FINAL_EXIT=0`；XML 归档在 `xml-full-final/`，日志 `logs/full-final.log`。
- **Android 编译**：`:shared:data:compileAndroidMain` 与 `:shared:platform:api:compileAndroidMain`
  两个任务都**实际执行**且 `BUILD SUCCESSFUL`（`ANDROID_EXIT=0`，`e:` 错误 0 条），
  日志 `logs/android-compile.log`。
- **证据目录**：`build/cache-commit-timing/ct4/`（不入库），含 `README.md`（命令、退出码、变异轮落点、
  红轮归档情况与偏差清单）与上述 logs / xml 子目录。

### 18.7 未验证事项与偏差（如实登记）

- **修改了两个既有 CT.1 用例的步长算术（必须单独说明）**：CT.4 的两个边界观测
  （`wait_start` / `body_enter`）落在 CT.1 的 `business_lock_wait_ns` 区间**之内**，而该用例用的是
  **步进时钟**（每次取时前进一个步长），故这一段从「2 次取时 = 1 个步长」变成「4 次取时 = 3 个步长」：
  - `everyTimingKeyMatchesTheStepClockExactly`：把 `business_lock_wait_ns` 从「一律 1 步长」的清单里
    单列出来，改为断言 3 步长并写明 4 次取时的来源；
  - `cancellationWhileWaitingForBusinessLockKeepsPartialPhaseAndSkipsWrite`：同一断言由 1 步长改为
    3 步长（open → wait_start → call_end → close）。
  两处都仍按**精确步长**断言（多取/少取一次立即不等），都只改**期望值**、不改断言方式与用例名；
  CT.1/CT.1b 的字段语义、版本与任何计时起止**均未改动**——变的只是「观测自身的两次取时也被步进时钟
  计入」这一事实。除这两处外，全量轮次没有其它 CT.1/CT.1b/G1 用例失败（见 §18.6）。
- **未做真机**：本单不含 CT.4 之后的运行样本，**尚未识别启动排队的根因**，也不宣称任何提速。
  上表所有耗时断言都来自可控时钟或门闩构造，不是生产读数。
- **红轮归档不完整（如实说明）**：开发期的第一次定向轮有 2 例失败（测试自身缺陷，见 §18.6），
  它的日志与 XML 被随后的定向轮**覆盖**，未单独归档——该轮结论以 §18.6 的逐条记录为准，
  不冒充有原件。另有两次红保留在证据目录：`logs/red-round-assertSame.log`（`assertSame` 那一轮的
  调试运行，含失败用例名与断言行号）与 `logs/red-round-emit-gate.log`（发送位置用例首次挂住的那轮）。
- **未覆盖驱动旁路写入**：`PendingOperationStore` 入队、成员投影等不经 `cacheWriteMutex` 的写入
  不产生本命名空间的记录（ADR-0048 决策 28m 第九条、ADR-0075 §12 补充）。
- **未做**：不改锁范围 / 并发度 / 调度 / SQL / 事务 / GC；不改协调器；不修鉴权；不给驱动持锁者
  建记录；不新增超时、阈值、采样率、截断或重试（代码内不存在这些形状，属静态核对结论）。
- **门控用例的红是超时红**：M1/M2 两轮以 `runTest` 的 60s 超时判红（探针在错误实现下永远等不到锁）。
  这依赖现有测试基座的超时，不是新加的阈值；生产代码里没有超时。
- **`:shared:platform:api` 的 `LogContext` 被修改**：工单把生产修改限定在 `shared/data`，但按
  ADR-0048 决策 6「extras 键全部上提到 `LogContext.Companion`」的既有约定，新命名空间的 17 个键常量
  必须落在这里（`cache.timing.*` / `cache.participation.*` 同理）。这是**观测契约**的更新，
  不涉及该模块的任何行为改动；如与工单的字面范围冲突，以此登记为准。
- **一次构建环境故障（非代码）**：首次编译报
  `NoSuchFileException: …\Temp\codeg-acp\5472-6e4e375f\kotlin-compiler-…alive`——该目录在编译时确实
  不存在。（**CT.4.1 更正**：初版把原因写成「被外部清理」，并指向 `logs/compile-env-tempdir-failure.log`
  作证据；主审核对发现**那个文件是成功日志**（`BUILD SUCCESSFUL`、无 `NoSuchFileException`），
  **当时的原始失败记录未保留**，故「被谁清理」这一归因**未经核验**，撤回。故障现象本身在 CT.4.1
  轮次再次出现且有原件，见 §18.8。<br>与本次改动无关，也未重启共享守护进程。）

## 19. CT.4.1（2026-09-29）：补齐写锁记录的四个边界坐标（CT.4 验收前补正）

本单**不是新的优化阶段**，只是把 CT.4 验收时被主审判为阻断项的缺口补上（`build/cache-commit-timing/ct4/REVIEW-ROOT.md`）。
CT.4 的四条边界、三个区间、四处接入、发送位置、诊断规则与业务行为**全部不变**；变的是那条记录多输出
四个**已经采集过**的读数。

### 19.1 缺口（主审原话，保留不改）

> `CacheWriteLockTiming.kt:91` 的 `readings` 保存单调时钟读数，但 `snapshot():200` 仅导出差值 `intervals`
> 与诊断；`CacheWriteLockSnapshot:328` 没有边界字段；`toExtras():360` 同样没有四个边界原始读数。
> 结果：同一锁上不同尝试只有持续时间，没有共同时间轴位置，无法可靠核对某次等待与哪一类锁内工作重叠。
> 日志 `t` 是发送时刻，且 `commit_refresh` 还要退出协调器后才发，不能拿它倒推出 `lock_call_end`；
> UUID 也没有时间位置。

这使得 `cache.write_lock.*` **达不到它被造出来的目的**（排队归因）：只有差值时，「B 等了 3ms」和
「B 的等待是否落在 A 的锁内」是两个问题，而后者才是「谁挡住谁」的位置证据。原有用例只断言差值，
故 729 例全绿**不能**证明该合同已满足。

### 19.2 补正内容（`CacheWriteLockTiming.kt` + `LogContext`）

- **四个坐标键**：`cache.write_lock.wait_start_ns` / `body_enter_ns` / `body_exit_ns` / `lock_call_end_ns`
  （`LogContext` 常量 `CACHE_WRITE_LOCK_WAIT_START_NS` / `_BODY_ENTER_NS` / `_BODY_EXIT_NS` / `_LOCK_CALL_END_NS`，
  命名空间由 17 键扩为 **21 键**）。`CacheWriteLockBoundary` 每个取值带 `logKey`，键与边界一一对应。
- **不可变复制**：`snapshot()` 把 `readings` 里**已到达且读数成功**的边界复制进
  `CacheWriteLockSnapshot.boundaries`；`toExtras()` 按稳定顺序输出。`snapshot()` **不取时**，故重复读取
  快照不新增边界、不改变坐标（组件用例钉住）。
- **语义**：四个值取自**同一个单调时间源**，是同一基准上的坐标，**不是** epoch 时间；同一 `lock_id`
  内可比较，**不宣称**跨进程可比；**不为每条记录归零**；**不新增任何时钟读取**；**不用**日志时间、
  快照时间或发送时刻代替。
- **缺省与失败**：**未到达**（等锁取消时的 `body_enter` / `body_exit`）与**已到达但取时失败**的边界
  都不写键——不补 0、不沿用旧值、不编造端点；后者继续由 `missing_boundaries` + `invalid_reason` 说明。
- **区间定义一字未改**：`total_ns` / `wait_ns` / `body_ns` / `call_tail_ns` 的起止与门控不变，坐标是它们的端点。
- **版本仍为 `cwl1`**：契约是扩展而非改写，且 `cwl1` 尚无真机样本、无按旧字段集实现的消费方。
- **不改**：四处接入点、原锁对象、锁范围、事务、异常传播、日志发送位置、业务行为；不改 SQL / 迁移 /
  驱动 / 协调器 / 调度；不新增超时、重试、采样、截断、阈值。`CachingMediaRepository.kt` 本轮**一字未动**
  （`build/cache-commit-timing/ct4/revision-1/mtimes.txt`）。`ct1a` / `cp1` 两版记录未触碰。

### 19.3 新增与加固的测试

| 用例 | 覆盖 | 关键构造 |
|---|---|---|
| `uncontendedWriteLockAttemptEmitsOneRecordWithExactBoundaries`（加固） | 工单 §5.1 非零起点坐标 | 步进时钟起点 `4_000_000_007`（非 0、非步长整数倍），逐条断言四个坐标原值；区间 = 端点之差 |
| `CacheWriteLockTimingTest.repeatedSnapshotsDoNotReadTheClockAgainOrMoveTheBoundaries`（新） | §5.2 快照稳定性 | 组件级：取时 4 次后连读两次快照、转换三次 extras，取时次数与坐标均不变 |
| `CacheWriteLockTimingTest.attemptThatNeverEnteredTheLockExportsNoLockInteriorCoordinates`（新） | §5.4 缺席形状 | 组件级：只到达 `wait_start` / `lock_call_end` 的取消形状 |
| `contendedWriteLockAttemptsKeepSeparateIdentitiesAndWaitInsideTheHoldersBody`（加固） | §5.3 同锁竞争时间轴 | 只凭两条记录发出的坐标认人（先开始等待者为持有者）：`A.body_enter ≤ B.wait_start ≤ A.body_exit`、`A.body_exit ≤ B.body_enter`；**不**断言 `A.lock_call_end ≤ B.body_enter` |
| `cancellationWhileWaitingForTheWriteLockKeepsEnteredFalseAndPropagates`（加固） | §5.4 等锁取消 | `wait_start` / `lock_call_end` 坐标照常、锁内两坐标缺席、三个子区间缺席 |
| `writeLockWaitStart/BodyEnter/BodyExit/LockCallEndClockFailureKeepsTheOtherThreeEndpoints`（新 4 例） | §5.5 单端点取时失败 | 只让第 k 次读数抛异常（第 k 次读数即第 k 个边界）：只省略失败端点与依赖它的区间，其余坐标/区间与诊断照常，业务落库不变 |
| `writeLockClockFailureKeepsBusinessAndEmitsNoFabricatedDurations`（加固） | §5.5 全部取时失败 | 四个坐标一个都不写（读数失败 ≠ 坐标等于 0） |

断言以**坐标**为准复算区间（`end − start`），因此「拿差值当坐标」「逐条归零」这类实现在坐标断言上必然
对不上，而只断言差值的旧断言完全看不出——这正是两项负向证明要展示的。

### 19.4 两项负向证明（手工变异 → 单项红 → 回滚）

| 轮次 | 变异 | 结果（XML 原文落点） |
|---|---|---|
| 负向 A | `toExtras()` 不输出 `body_exit_ns` | **2/2 红**：`到达且读数成功的端点必须输出坐标（cache.write_lock.body_exit_ns）` |
| 负向 B | 每条记录的四个坐标各自减去自己的 `wait_start`（**所有差值保持正确**） | **2/2 红**：坐标原值断言 `expected:<4001000007> but was:<0>`；同一条记录的 `wait_ns=1000000` / `body_ns=1000000` / `call_tail_ns=1000000` / `total_ns=3000000` **仍然全部正确**，旧断言全部通过 |

两轮都先核对 `:shared:data:compileKotlinDesktop` **实际执行**（非 UP-TO-DATE）后取 XML；回滚以
`grep -rn "CT4.1-MUTATION" --include=*.kt shared/` 为空 + `sha256sum` 与变异前一致核对；
原始日志与 XML 在 `build/cache-commit-timing/ct4/revision-1/`（`logs-mutant-negA/B.log`、`xml-mutant-negA/B/`）。

### 19.5 验证与证据

- 定向轮：**19/19 通过**（16 例写锁 + 2 例 CT.1 步进时钟 + 1 例锁内会话拒绝），`TARGETED_EXIT=0`
  （`revision-1/logs-targeted-green.log`、`xml-targeted-green/`）。另有一轮变异前定向轮 16/16 通过
  （`logs-targeted-first.log`、`xml-targeted-first/`）。
- 全量轮（两轮，均为 `.\gradlew.bat :shared:data:desktopTest --rerun-tasks --no-build-cache --continue`）：
  - run1：**735 例 / 1 红 / 0 错误 / 0 跳过**（41 个类），`FULL_EXIT=1`；唯一红是既有 flaky
    `staleHitBackgroundRefreshInheritsParentTrace`（见 §19.7 与 §14.5）；
  - run2（官方轮）：**735 例 / 0 失败 / 0 错误 / 0 跳过**（41 个类），`BUILD SUCCESSFUL`、退出码 0
    （`revision-1/logs-full-run2-attempt1.log`、`xml-full-run2/`）。
  - 用例数由 729 增至 **735** = 新增 4 例单端点失败 + 新增 2 例组件用例（`CacheWriteLockTimingTest`，新测试类）。
- Android 编译：`:shared:data:compileAndroidMain` 与 `:shared:platform:api:compileAndroidMain` 两个任务**都实际执行**
  且 `BUILD SUCCESSFUL`，`e:` 错误 0 条，`ANDROID_EXIT=0`（`revision-1/logs-android.log`）。
- **两次全量轮之间源码一字未改**（`sha256sum` 复检与轮前一致），故 run1 的红是同一份代码上的波动，
  而不是两版代码的差异。
- **G1 保护文件**（`CachedMediaItemContribution.sq`、`10.sqm`、`DesktopCacheMigrationTest`、`DesktopCacheWalTest`、
  `CachedMediaContributionCommitIndexTest`）的 SHA-256 与 CT.4 主审 `review-audit.json` 里的记录**逐条一致**。
- 证据目录：`build/cache-commit-timing/ct4/revision-1/`（**不覆盖** CT.4 原始证据；含命令、退出码、
  XML、负向轮、隔离复跑、源码指纹与 mtime）。

### 19.6 证据更正：`compile-env-tempdir-failure.log`

主审核对发现：CT.4 目录里名为 `compile-env-tempdir-failure.log` 的文件**是成功日志**（`BUILD SUCCESSFUL`、
0 处 `NoSuchFileException`、UTF-16 存储），不能支持「临时目录被外部清理」的归因。更正如下：

- **当时的原始失败记录未保留**（日志/XML 已被后续轮次覆盖），**「被谁清理」的原因未核验**，撤回该归因。
  执行方当时的回忆（「重建该目录后同一命令通过」）**作为未核验信息保留**：它与本轮独立观察到的事实
  （重建后通过，见下方原件）方向一致，但它描述的是**那次**运行，本轮不为它补写证据、也不据此下结论。
- 故障**现象**本身在 CT.4.1 轮次再次出现，且本轮保留了**真实失败原件**
  （`revision-1/logs-env-tempdir-missing-ct41*.log`）：`java.nio.file.NoSuchFileException:
  …\Temp\codeg-acp\5472-6e4e375f\kotlin-compiler-….alive`；已核实故障时该目录确实不存在，重建后同一命令通过；
  该目录父目录属于运行中的 `codeg` 进程（PID 5472）。**未人为制造故障来冒充历史证据**，也未重启共享守护进程。
- 同一更正已同步到 `ct4/README.md` §6 与本报告 §18.7。

### 19.7 未解决 / 未做（如实登记）

- **未做真机**：本轮不含 CT.4.1 之后的运行样本，启动排队的**根因仍未识别**，不宣称任何提速。
- **坐标给位置、不给归因**：能核对同一把锁上两次尝试的区间重叠；**不能**仅据此判断持锁者内部是 SQL、
  驱动写锁等待还是调度；不宣称可跨进程比较；`A.lock_call_end ≤ B.body_enter` **不是**契约。
- **未重跑 M1/M2**（工单明确不要求）：其红形态是测试基座 60s 超时，CT.4 记录仍有效。
- **未覆盖驱动旁路写入**（`PendingOperationStore` 入队、成员投影）。
- `staleHitBackgroundRefreshInheritsParentTrace` 的失败与已登记波动一致（CT.1a.1 §14.5 已在未变异代码上
  记录同名用例失败）。**主审更正（2026-09-29）**：原文把本轮隔离复跑的“红/绿/绿”归给此用例，
  但原始 XML 显示三轮跑的是另一个用例 `staleHitBackgroundRefreshInheritsParentTraceId`。
  两者必须分开：本轮全量 run1 的失败属于前者，三次隔离结果属于后者，不能互作隔离复测证据。
  当前补正不修改 trace 传播；仍不据代码位置或全量 run2 通过，声称已证明没有间接时序影响。

### 19.8 主审复核与验收（2026-09-29）

- 阻断项已修复：四个已采集单调时钟坐标不可变复制到快照并输出，不额外取时、不逐条归零；
  未进入或取时失败的端点缺席，保留原诊断。生产竞争测试直接核对两条输出记录的坐标及重叠关系。
- 主审复算原始 XML：执行方定向 19/19；全量 run1 为 735/1/0/0，run2 为 735/0/0/0；
  两份负向各 2 例均失败于端点缺失或逐条归零的专门断言，不是超时红。trace 两用例混淆已按 §19.7 更正。
- 主审用 Windows JBR、`gradlew.bat --no-daemon --no-configuration-cache --rerun-tasks --no-build-cache`
  **独立复跑**写锁相关与三条相邻回归用例：2 类 / 19 例 / 0 失败 / 0 错误 / 0 跳过，
  `GRADLE_EXIT=0`。未独立重跑 735 例全量，也未重新执行两份负向变异。
- 主审核对 Android 两个目标编译任务实际执行且构建成功；核对 G1 五个保护文件指纹一致，
  `CacheWriteLockTiming.kt` 与 `CachingMediaRepository.kt` 当前 SHA-256 均与执行方交付指纹一致。
- **CT.4 / CT.4.1 在本工单实现与自动化验证范围内验收通过**，可以进入运行包准备。
  既有 traceId 波动仍未解决；无 CT.4 真机样本，尚未确定启动排队根因，也不宣称性能改善。
- 主审证据：`build/cache-commit-timing/ct4/review-root-revision-1/targeted.log`、`xml/`、`audit.json`。
  本次主审只校正报告并补验收记录，不修改生产代码或测试、不提交或推送。

## 20. CT.4.1 开发运行验证与等待归属（2026-09-29）

用户通过当前工作树的 Windows `gradlew.bat :app:desktop:run` 完成首页、媒体库手动刷新、媒体详情与
人物详情操作，反馈均正常，约 21:13 退出；任务结束 `GRADLE_EXIT=0`。主审负责前后备份和日志采集，
原文件未移动；五个关键源码指纹在运行前后均未改变。本次为开发运行，不与先前打包运行作受控 A/B。

证据位于 `build/cache-commit-timing/ct4/runtime-run-20260929-2059/`：`before-database/`、`after-raw/`、
前后 manifest、`source-after.json`、`analysis.json`、`stats/`、`REVIEW.md`。
日志为 `app-log-20260929-210255.txt`，首条 21:02:55.839，末条 21:13:08.755；末条不等于退出时刻。

### 20.1 观测是否生效

本次共 29 条 `cwl1`，来自同一 `lock_id`：刷新提交 23、条目归属 4、媒体详情 1、人物详情 1。
四个坐标实际输出；未见无效诊断、缺失端点、差值不等、重复尝试或同锁锁内工作区间重叠。
全部锁调用 `returned`，不将该状态冒充物理提交结果。正常运行观测通过，取消和故障路径未在本次真机重测。

### 20.2 长等待来自哪类锁内工作

主审按同锁坐标计算每次等待与其他尝试锁内工作区间的交集并集：刷新提交等待累计 42036.88ms，
其中 41951.23ms（99.80%）与其他刷新提交的锁内工作重叠。最长等待 5265.09ms，其中 5252.89ms
有上述重叠。累计等待会对多个等待者重复计入同一持锁时段，**不是启动墙钟耗时或 CPU 工作量**。

本样本中详情、人物详情及归属写入未造成这些长等待。因此本次启动的直接同锁竞争类别收敛为
**刷新提交之间的串行积压**；不能由此认定持锁者内部全部时间都是 SQL，或排除驱动等待与调度。

### 20.3 内部阶段与两次手动刷新

23 条刷新写锁记录在本样本均有同请求 ID 的唯一 CT.1 记录，主审逐条对应；不推广为任意重复请求均可配对。
最长锁内工作约 1228.95ms，其中作用域 GC 约 944.57ms，图片 GC 为该父项中的 495.93ms，不能重复相加。
这为后续审查作用域清理提供方向，但不证明具体替代 SQL、更改锁或减少清理频率已具备实施依据。

| 手动刷新起始 | 输入条数 | cwl 锁等待 | cwl 锁内工作 | CT.1 全局 commit GC |
|---|---:|---:|---:|---:|
| 21:12:39.980 | 617 | 0.0054ms | 435.0527ms | 2.8133ms |
| 21:13:08.365 | 22 | 0.0026ms | 61.5806ms | 2.5095ms |

启动阶段全局 commit GC 仍观察到 244.03ms 长尾；不能将前次低毫秒级样本外推为所有运行均如此，
也不凭跨环境比较判定 G1 失效或归因于 JIT。全场另有 3 条会话失效、2 条网络超时刷新失败，
不概括为全场无错误，不归因于本次观测改动。

本轮无需用户补记操作时间或重复执行，不修改生产代码、不直接调整锁/并发度/GC频率。
性能归因与下一项设计继续由主审承担，不交由执行 Agent 自行选择。

## 21. CT.5a 共享保护根离线对照（2026-09-29）

主审指定A为现有五条GC，B在同连接事务内通过TEMP表一次构建查询、成员、Pending/InFlight与详情
保护根，仅替换前三条删除的根判断，图片与全局commit SQL保持不变。执行方完成装置及固定矩阵，
主审负责审核与分析。本轮不修改生产代码、schema、索引、锁、调度或GC频率。

输入为CT.4开发运行前的备份三件套，所有实验在派生副本进行。有效执行会话289，runId
`20260929-222929`；会话288只有截断回复，没有实验交付。证据：
`build/cache-commit-timing/ct5a/runs/20260929-222929/`，主审复核见 `ct5a/review-root/`。

### 21.1 主审核验

- 40行CSV与20份测量原始输出逐字段一致，矩阵完整，测量退出码均0。
- 主审只读比较已有正确性副本，max/median两组A/B的18张表（含sqlite_sequence）按主键、
  全列类型与值计算指纹，均无差异。未独立重跑计时。
- B计入TEMP创建、两部分填根及删除成本；目标计时内没有COUNT、计划或全表校验。
  总区间仍包含实验装置的SQL字符串/参数构造开销，不称纯SQL耗时。

### 21.2 结果与决策

每格5次，以下均为完整策略片段的中位毫秒值：

| scope / 连接轮次 | A现有GC | B共享根 | 中位值降低 |
|---|---:|---:|---:|
| max / 新连接首轮 |156.18|113.96|27.03%|
| max / 同连接后续 |148.30|118.57|20.05%|
| median / 新连接首轮 |42.54|34.81|18.17%|
| median / 同连接后续 |38.18|26.82|29.75%|

20个配对中19个B更快；max后续第5重复B慢14.78ms，不剔除。B根准备与清理成本已计入，
不是只比较DELETE。计划显示B通过TEMP主键进行IN判定，复用根集合的机制与本次结果方向一致。
但计时采用ROLLBACK、静态副本与两个scope，不能换算COMMIT、启动或页面收益。

**主审判断：该方向值得进入生产接入设计，但尚不批准直接修改生产实现。** 必须先明确SQLDelight
同连接事务保证、TEMP生命周期及失败清理、跨平台兼容与测试边界；设计与取舍仍由主审完成。

### 21.3 留档偏差

不能将执行方交付概括为完全符合工单：`run.py`的重复copy_unit覆盖同名工作副本，negative恢复
路径还删除并重建了负向工作目录，违反保留工作副本要求。原始输入三件套哈希仍匹配，未见真实用户库
被访问；被替换的是实验派生副本。历史失败stdout保留不等于历史物理副本仍在，首次class哈希缺失也
不能补造。正确性校验基于完整策略结束后的状态与顺序模型，并非逐SQL中间状态采样；主审另补了
A/B终态直接比较。现有数据可用于方向判断，但不得把以上偏差写成无偏差。

再次使用装置前必须改为独立新unit目录，不删除或覆盖历史work材料。主审本轮未清理任何文件。

## 22. CT.5b 桌面 TEMP 事务契约验收（2026-09-30）

本单新增 `shared/data/src/desktopTest/kotlin/me/paxton/yanamix/data/cache/DesktopSharedGcRootsConnectionTest.kt`，
完整测试代码由主审计划给定，执行方会话290实施并验证。当前文件与计划内容、baseline一致，
SHA-256为 `5f9eda4325f004a3f8845b9f50ff3842264fb9354e079ff6e94752da890bdcbc`。
没有把测试helper接入生产，也不修改schema或现有GC。

### 22.1 已验证与验收结论

- 真实 `createDesktopCacheDriver` 工厂下，事务外TEMP创建对下一事务外语句不可见；helper在SQL前拒绝
  缺少拥有者事务的调用。同一事务和嵌套事务内可见；正常路径DROP后连续调用无根集合遗留。
- body异常、取消、DROP失败、DROP后外层失败均保留对应错误，持久表修改回滚，后续事务可重新使用TEMP。
  外层事务内部暂时捕获body错误时TEMP仍存在，证明不能吞错继续。不同driver的TEMP命名空间隔离。
- 主审复算执行方原始XML：初绿11例通过，恢复绿11例通过，全量42类/746例/0失败/0错误/0跳过。
  N1只删DROP并失败于TEMP数量0→1；N2只删事务检查并失败于后续短连接找不到TEMP表，均为有效负向。
- 主审用Windows JBR、独立daemon、`--no-configuration-cache --rerun-tasks --no-build-cache`
  **独立复跑**新测试类：11例全部通过，`GRADLE_EXIT=0`。主审未重跑全量或负向变异。
- **指定桌面TEMP连接与事务契约验收通过**。Android运行、生产根集合、生成查询通知、并发写入调度及
  真实性能尚未验证；不得解释为共享保护根已接入生产。也不把后续新连接看不到TEMP，额外解释为同一
  物理连接在回滚后仍被复用的验证。

### 22.2 证据与执行偏差

执行证据：`build/cache-commit-timing/ct5b/run-01/`；主审：`ct5b/review-root/audit.json`、`gradle.log`、
`exit.txt`、`xml/`及`REVIEW.md`。两个traceId用例在本次全量各自通过，不因此宣布既有波动已修复。

执行方恢复时先尝试失败的反向patch，再用baseline复制恢复，没有严格采用规定的apply_patch方式；
最终源码与baseline逐字节一致，属于非阻断流程偏差。统计脚本位于ct5b目录而非run-01内，仍属本地build
证据。首次目录检查曾在mkdir后执行，执行方保留了更正说明，不将该单行当作独立事前证明。
本次主审直接同步验收记录，不另派文档整理任务，不修改测试或生产代码，不提交推送。
