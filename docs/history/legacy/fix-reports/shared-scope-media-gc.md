# CT.5c 共享保护根清理组件与事务通知契约（未启用）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/fix-reports/shared-scope-media-gc.md`，原SHA`c935f958dd94105fecf1b63058146ad8755ec638e0dc9cb6d4b9a7246249c8d9`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[request-cache-lifecycle.md](../../../development/data/request-cache-lifecycle.md)、[logging.md](../../../development/logging.md)、[quality.md](../../../development/quality.md)。


<!-- migration-source-review:start -->
> **来源裁定（2026-10-03，基线 3c5a8541）**：本报告全文保留，现行知识归[存储](../../../development/data/local-membership.md)、[请求](../../../development/data/request-cache-lifecycle.md)、[日志](../../../development/logging.md)与[质量](../../../development/quality.md)；历史命令、旧Stage/Trellis任务与合并授权不自动恢复。关联ADR/计划仅按本批列明条款核对，不整体标为已迁移。
>
> 页首未启用只属CT.5c，§13的CT.5d已接入共同DI driver；同路径两driver不是同事务。组件不另开事务、正常DROP后登记三表通知，失败穿过拥有者事务；TEMP成本在gc_scope_other，图片/commit仍由外层处理。CT.5c补重开后换测试版本、CT.5d绿/恢复同轮、稳定性重复XML、10次复现时序与两类异常未证同源均保留。只核Windows限定接入，不把Android编译、旧无冲突NOTIFY_ID扫描或离线18%–30%扩成运行兼容/永久无碰撞/净收益。
>
> 本批只核文档、选定当前源码/断言及Git身份，未重跑Gradle/native、复算历史XML/性能或读取私人数据库/日志。旧功能树相关build证据根原路径当前不可用，不推断其他备份不存在；具体范围与差异见迁移工作记录和映射。
<!-- migration-source-review:end -->

**结论：共享保护根三表清理组件及指定事务通知契约通过测试，当前没有生产调用。**

| 项 | 值 |
|---|---|
| 工作目录 | `D:\code\Yanamix.worktrees\refactor-local-first-data-layer` |
| 分支 | `refactor/local-first-data-layer`（`build/cache-commit-timing/ct5c/run-01/before/branch.txt`） |
| HEAD | `4a5bc4b23133ddf775ab8bc5e962c0ea395e7799`（`before/head.txt`，与工单给定值一致，未回退） |
| 执行日期 | 2026-09-30 |
| 证据目录 | `build/cache-commit-timing/ct5c/run-01/`（权威）；第一次运行的完整证据原样保留在 `…/ct5c/run-01-superseded/`，原因见 §9.1 第 1 条 |
| 计划底稿 | `docs/superpowers/plans/2026-09-30-ct5c-shared-scope-media-gc.md`（只读，未修改） |

本单只新增三个受版本控制文件，不接入 DI、不替换仓储调用、不改 `.sq`/`.sqm`/生成源码/schema/索引/版本/依赖/配置，
不修改任何既有测试，不加锁、挂起点、超时、重试、截断或上限，不做真机与性能采集，不提交推送。

---

## 1. 前置事实（来自 CT.5a / CT.5b，本单不重测）

- **CT.5a（离线对照，`docs/fix-reports/cache-commit-timing.md` §21）**：在派生副本上，同连接事务内用 TEMP 表一次构建
  查询/成员/Pending 与详情保护根、只替换前三条删除的根判断，四个策略片段的中位耗时比现有五条 GC 低
  18.17%–29.75%，20 个配对中 19 个更快。主审判断「该方向值得进入生产接入设计」，但**不批准直接改生产实现**，
  并要求先明确 SQLDelight 同连接事务保证、TEMP 生命周期与失败清理。
- **CT.5b（桌面 TEMP 契约，同文档 §22）**：真实 `createDesktopCacheDriver` 下，事务外 `CREATE TEMP` 对下一事务外
  语句不可见；同一事务与嵌套事务内可见；正常 `DROP` 后连续调用无根集合遗留；body 异常/取消/DROP 失败均保留原错误、
  持久修改回滚、后续事务可重新使用 TEMP；外层事务内**吞掉错误不能让 TEMP 状态自愈**；不同 driver 的 TEMP 命名空间隔离。
  证据 `build/cache-commit-timing/ct5b/run-01/`，验收「指定桌面 TEMP 连接与事务契约通过」。
- **本单只消费这两条结论**：CT.5a 提供方向，CT.5b 提供 TEMP 的连接归属与失败语义。本单**不重测任何性能数字**。

## 2. 交付物

| # | 路径 | 行数 | SHA-256（终态 = `after/source-sha256.txt`） |
|---|---|---|---|
| A | `shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/SharedScopeMediaGc.kt` | 80 | `345e32350980d0f2814f74426a76f7a332f0e532d36df38dc0c641f26abb1f51` |
| B | `shared/data/src/desktopTest/kotlin/me/paxton/yanamix/data/media/SharedScopeMediaGcTest.kt` | 741 | `179d79c9bf425d5dbec6df42a5d3147ccaaaa08a34713b148f8a0b474baf36a1` |
| C | `docs/fix-reports/shared-scope-media-gc.md`（本文件） | — | — |

A 与计划 Task 2 的 ```` ```kotlin ```` 代码块**逐字一致**：从计划抽取该代码块（80 行）后 `diff` 输出为空，
未做任何编译适配、未改断言、未改常量。B 由执行方按计划 §Task 3 的固定夹具规格编写（计划未给测试代码块）。

## 3. 组件接口与 SQL 契约

```kotlin
internal class SharedScopeMediaGc(driver: SqlDriver) : TransacterImpl(driver) {
    fun deleteUnreferencedMediaRows(
        scope: CacheScope,
        detailProtectedMediaIds: List<String>,
        timing: CacheCommitTiming? = null,
    )
}
```

**顺序固定**：事务前置检查 → `CREATE TEMP` → 数据库根 → 详情根 → contribution DELETE → item DELETE → userstate DELETE
→ `DROP` → `notifyQueries`。三步删除分别用 `timing.measureOrRun(GcContribution/GcMediaItem/GcUserState)` 包裹；
TEMP 建表、填根与 DROP 的成本**不计入**任何单个 GC 子阶段，也没有改计时版本或仓储。

| 用途 | SQL（逐字） |
|---|---|
| 建根表 | `CREATE TEMP TABLE YanamixScopeGcRoots (media_id TEXT NOT NULL PRIMARY KEY) WITHOUT ROWID`（无 `IF NOT EXISTS`） |
| 数据库根 | `INSERT INTO temp.YanamixScopeGcRoots(media_id)` + 三段 `UNION`：`CachedQueryResult.server_id/user_id`、`CachedMediaLibraryMembership.server_id/user_id`、`PendingOperation`（`entity_id` 且 `state IN ('Pending','InFlight')`）；三组 `?` 共 6 个绑定，值为 `serverId, userId` ×3 |
| 详情根 | `INSERT INTO temp.YanamixScopeGcRoots(media_id) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM temp.YanamixScopeGcRoots WHERE media_id = ?)`，两参同 ID |
| 三表删除 | `DELETE FROM <表> WHERE server_id = ? AND user_id = ? AND media_id NOT IN (SELECT media_id FROM temp.YanamixScopeGcRoots)`，表名固定为 `CachedMediaItemContribution` / `CachedMediaItem` / `CachedMediaUserState`，无任意表名接口 |
| 收尾 | `DROP TABLE temp.YanamixScopeGcRoots`（无 `IF EXISTS`、**不放 finally**） |

其它契约：

- 所有 raw SQL 走 `driver.execute(identifier = null, …)` + `bindString`，不拼接用户输入（本组件没有用户输入面）。
  `identifier = null` 的理由是 TEMP 对象每次重建，不缓存绑定到旧 TEMP schema 的 prepared statement。
- 不在事务内建事务、不换线程、不挂起、不吞异常：`check(driver.currentTransaction() != null)` 失败时
  **不执行任何 SQL、不做任何通知**；body 失败保留原异常，正常 `DROP` 失败同样向外传播，由拥有者事务回滚。
  组件内没有旧 GC 回退、没有重试、没有“失败也通知”。
- 前置错误文案经 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供
  （`SimplifiedChinese` → 「共享保护根清理必须在已有数据库事务内执行。」，其余 → 英文）。

### 3.1 通知契约（SQLDelight 2.0.2 语义，本单已在字节码层复核）

登记语句是 `notifyQueries(NOTIFY_ID) { emit -> emit(三张真实表键) }`，`NOTIFY_ID = -2_086_202_141`
（`"SharedScopeMediaGc.deleteUnreferencedMediaRows"` 的稳定 `String.hashCode`，已用脚本复核；并在生成源码中
`grep` 确认当前无任何生成查询使用该值）。没有直接调 `driver.notifyListeners`，也没有另建 afterCommit 回调列表。

已复核的运行时语义（`app.cash.sqldelight:runtime-jvm:2.0.2` 的 `BaseTransacterImpl` 字节码）：
`notifyQueries` 在有当前事务时把 `queryId` 加入该事务的 `registeredQueries`，**只有该 id 首次被登记**时才通过
`emit` 收集表键进 `pendingTables`；嵌套事务把自己的 `registeredQueries`/`pendingTables` 合并进外层事务；
`postTransactionCleanup` 只在**最外层事务**且 `successful && childrenSuccessful` 时调用
`driver.notifyListeners(pendingTables)`，而该调用发生在 `endTransaction()`（COMMIT）**之后**；回滚不通知。
桌面驱动 `SerializedWriteSqliteDriver.notifyListeners` 用 `linkedSetOf<Query.Listener>` 对同一提交内的多表键去重。
因此：零删除也登记（与生成查询一致）、三表在同一次提交内只回调一次、提交前不回调、回调里读到的是已提交结果。

## 4. 测试夹具与 10 例覆盖

夹具是本测试类内的 `private inner class`，不抽公共测试框架；每例新建临时目录并经**生产工厂**
`createDesktopCacheDriver(createTempDirectory("ct5c-").toString(), logger)` 建真实文件库，
`assertIs<SerializedWriteSqliteDriver>` 断言生产驱动，随后用**同一个 driver** 构造 `YanamixCache` 与
`SharedScopeMediaGc`。夹具另有 `reopen()`：关掉当前驱动并在**同一目录**重新走生产工厂打开，供测试 1
在提交之后比较已落盘状态（不是原连接上的状态）。夹具在一个 `cache.transaction` 内建 `commit_id = 1` 与主 scope `S/U` 的 9 个材料
（`query`、`member0`、`member1`、`detail`、`pending`、`inflight`、`failed`、`garbage`、`multi`），另给 `S2/U`
与 `S/U2` 各一个同名 `garbage`，三表各 11 行；根为 `CachedQueryResult`（query/multi）、
`CachedMediaLibraryMembership`（member0 `local_intent=0`、member1 `local_intent=1`、multi）、
`PendingOperation`（pending/inflight/failed/multi，状态分别为 Pending/InFlight/Failed/Pending）；
四张哨兵表与 `CachedMediaContributionCommit` 按计划固定 SQL 插入。参数固定 `listOf("detail","detail","multi")`。
绿轮 10 例共打印 **12 个互不相同**的 `CT5C_TEST_DATABASE=`（两例各建两份夹具）——证明每例都是全新空文件库。

完整状态比较：`PRAGMA table_info` 取列与主键顺序，按主键（无主键的表按全列）排序后取 `quote(列)` 的
**嵌套 List 逐行逐列**比较；不拼裸分隔符、不只比行数。

| # | 方法（类内行号） | 断言要点 | 骨架轮 | 绿轮 |
|---|---|---|---|---|
| 1 | `sharedRootsMatchLegacyThreeTableGcAndPreserveOtherTables`（:418） | 两份同构夹具先断言完全一致；A 跑三条现有生成 protected GC，B 跑新组件；**两边都关库重开**后全业务表 + `sqlite_sequence` 逐行逐列相等；主 scope 恰为 7 个 ID、其他 scope 仍各 1 行；四张哨兵表 + commit 表前后一致且各 1 行 | 红 | 绿 |
| 2 | `emptyAndRepeatedDetailRootsKeepExactProtectionSemantics`（:468） | 重复详情参数保留 7；空详情参数保留 6；member0/member1、pending/inflight 始终保留；failed 不受 Failed 状态保护 | 红 | 绿 |
| 3 | `requiresTransactionBeforeAnySql`（:490） | 事务外抛 `IllegalStateException`；记录器 SQL **0 条**；三表各 11 行 | **绿**（前置保持性） | 绿 |
| 4 | `generatedQueriesInvalidateOnlyAfterOuterCommit`（:504） | 三表生成 `countAll` 加 listener：事务内 0 次；提交后各 1 次；回调读到各 9 行 | 红 | 绿 |
| 5 | `nestedAndRepeatedCallsCoalesceAtTheOutermostCommit`（:537） | 同一外层事务内两次嵌套调用：内层始终 0 次通知，每次调用后 TEMP 计数 0；外层提交后每个 listener 恰 1 次 | 红 | 绿 |
| 6 | `joinedGeneratedQueryIsNotifiedOnceForThreeChangedTables`（:576） | 监听生成 `selectReactiveSnapshotByKey("ct5c-query","S","U")`（注册 5 张表）：外层提交后恰 1 次回调 | 红 | 绿 |
| 7 | `rollbackDiscardsChangesAndNotifications`（:595） | 组件在事务内确实删除（事务内三表 9 行）后抛固定 marker；`assertSame`；三表回到 11；TEMP 不可见；三个 listener 均 0 | 红 | 绿 |
| 8 | `secondDeleteFailurePreservesOriginalErrorAndRollsBack`（:630） | 测试 driver 在第二条 DELETE 前抛 marker：`assertSame`；第一条 DELETE 回滚；TEMP 不可见；未尝试 DROP；listener 0；故障关闭后同一驱动可正常清理 | 红 | 绿 |
| 9 | `dropFailurePreventsCommitAndNotification`（:670） | DROP 注入 marker：原对象抛出；三表回滚；TEMP 不可见；listener 0；故障关闭后同一驱动可正常清理 | 红 | 绿 |
| 10 | `zeroDeletionStillMatchesGeneratedNotificationContract`（:709） | 先清理使主 scope 只剩保护材料；第二次清理删除 0 行，提交后三个 listener 仍各 1 次（登记不因 0 行跳过） | 红 | 绿 |

通知断言一律用 `Query.addListener` / `removeListener` + `try/finally` 的**同步**形式（沿用计划给定模式），
不使用 Flow 或 `delay` 猜时机。故障注入只用测试侧委托驱动 `RecordingDriver`（记录 SQL、可在指定整条 SQL 文本前抛错），
组件本身没有任何故障钩子。

## 5. 各轮命令、退出码与证据

统一环境：Windows 侧，PowerShell 形态，`JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`，
日志用 PowerShell 内部 `*>` 逐步落盘，结束即写 `exit.txt` 并回显 `GRADLE_EXIT`。

```powershell
.\gradlew.bat --no-daemon --no-configuration-cache :shared:data:desktopTest --rerun-tasks --no-build-cache --tests me.paxton.yanamix.data.media.SharedScopeMediaGcTest
```

| 轮次 | 附加 `--tests` | GRADLE_EXIT | XML 汇总（ElementTree） | 证据目录 |
|---|---|---|---|---|
| 冒烟前置（非轮次） | `.sharedRootsMatchLegacyThreeTableGcAndPreserveOtherTables` | **0** | 1 套 / 1 例 / 0 失败 | `precheck-smoke/` |
| 骨架红 | 整类 | **1** | 1 套 / 10 例 / **9 失败** / 0 错误 / 0 跳过 | `skeleton-red/` |
| 首次绿 | 整类 | **0** | 1 套 / **10 例** / 0 失败 / 0 错误 / 0 跳过 | `green/` |
| N1 | `.generatedQueriesInvalidateOnlyAfterOuterCommit` | **1** | 1 套 / 1 例 / **1 失败** | `n1/` |
| N2 | `.generatedQueriesInvalidateOnlyAfterOuterCommit` | **1** | 1 套 / 1 例 / **1 失败** | `n2/` |
| N3 | `.sharedRootsMatchLegacyThreeTableGcAndPreserveOtherTables` + `.emptyAndRepeatedDetailRootsKeepExactProtectionSemantics` | **1** | 1 套 / 2 例 / **2 失败** | `n3/` |
| 恢复绿 | 整类 | **0** | 1 套 / **10 例** / 0 失败 / 0 错误 / 0 跳过 | `green-restored/` |
| 全量 | 无（`--continue`） | **0** | **43 套 / 756 例 / 0 失败 / 0 错误 / 0 跳过** | `full/` |
| Android 编译 | `:shared:data:compileAndroidMain` | **0** | 非测试任务（实际编译，见下） | `android/` |

`precheck-smoke/` 是补上「提交后重开」之后、正式轮次之前对测试 1 的单例前置验证（2 个独立临时库），
不是被算进上面的轮次；保留它是为了说明改动的第一手结果。

- 上表八个测试轮都是 `--rerun-tasks --no-build-cache`，日志结尾均为 `40 actionable tasks: 40 executed`，
  无 UP-TO-DATE 空转。Android 编译轮**先**按工单 §8 原命令跑了一次，得到
  `> Task :shared:data:compileAndroidMain UP-TO-DATE`——那不足以作为编译证据，故该次记录原样保留在
  `android/attempt1-up-to-date/`，另以 `--rerun-tasks --no-build-cache` 强制真实编译放到 `android/`：
  `> Task :shared:data:compileAndroidMain`（无 UP-TO-DATE）、`28 actionable tasks: 28 executed`、退出码 0。
- 每轮的原始 XML 都在**进入下一轮之前**复制到该轮目录（`…/xml/`），汇总是 `build/cache-commit-timing/ct5c/summarize_xml.py`
  （ElementTree，非正则）。
- 全量相对 CT.5b 的基线（42 套 / 746 例，同文档 §22）恰好 **+1 套 +10 例**，没有别的套数变化。
- 全量中两个既有 traceId 用例如实各自通过（`staleHitBackgroundRefreshInheritsParentTraceId`、
  `staleHitBackgroundRefreshInheritsParentTrace`），**不因此宣布既有 flaky 已修复**。
- Android 侧：`> Task :shared:data:compileAndroidMain` 实际执行（无 UP-TO-DATE），退出码 0。这只说明 Kotlin 编译通过，
  **不说明 Android SQLite 的 TEMP 语法、连接归属或通知运行时安全**（Android minSdk 24 用的是另一套驱动）。

### 5.1 骨架红轮（Task 1）的形态

骨架只含类、方法签名与事务前置检查，不执行 SQL、不通知。红轮 10 例中 **9 红 1 绿**：唯一通过的是
`requiresTransactionBeforeAnySql`（前置保持性用例，按计划本就应为绿）；其余 9 例红在真实业务断言上——
例如 `emptyAndRepeatedDetailRootsKeepExactProtectionSemantics` 红于
`CachedMediaItemContribution 主 scope 保留集合不符 expected:<[detail, inflight, member0, member1, multi, pending, query]> but was:<[detail, failed, garbage, inflight, member0, member1, multi, pending, query]>`，
`generatedQueriesInvalidateOnlyAfterOuterCommit` 与 `joinedGeneratedQueryIsNotifiedOnceForThreeChangedTables`
红于通知计数 `expected:<1> but was:<0>`，两条故障注入用例红于
`Expected an exception of class java.lang.IllegalStateException to be thrown, but was completed successfully.`
（骨架不执行删除，故障注入点自然没被触发）。编译成功、测试确实执行，因此是**有效红**而非编译失败。
红轮同时给出一条旁证：夹具里的旧生成 GC 对照侧（测试 1 的 A 夹具）在红轮就准确保留了那 7 个 ID、
删掉了 `failed`/`garbage`，与所设预期一致。

## 6. 负向证明：注入点、断言、恢复指纹

三轮都只破坏**一个**语义，补丁由 `build/cache-commit-timing/ct5c/mutate.py` 从 green 归档源码精确生成
（每处替换必须恰好命中一次，否则脚本报错退出，避免“没变异成”冒充负向证据），应用/恢复都用 `patch`。

| 轮 | 补丁 | 变异 | 实际断言（XML 原文） | 恢复后 SHA-256 |
|---|---|---|---|---|
| N1 | `n1/mutation.patch` | 只删 `notifyQueries` 登记块（1 hunk，−5 行） | `AssertionError: expected:<1> but was:<0>`，位置 `SharedScopeMediaGcTest.kt:522`（**提交后**通知计数断言）——数据删除本身仍然正确 | `345e3235…` = green |
| N2 | `n2/mutation.patch` | 把登记块换成 `driver.notifyListeners(三张表)`（1 hunk） | `AssertionError: 提交前不得通知 expected:<0> but was:<1>`，位置 `SharedScopeMediaGcTest.kt:518`（事务内，栈帧 `:516`）——**不是**超时，也不是提交后才通知 | `345e3235…` = green |
| N3 | `n3/mutation.patch` | 从数据库根删去 `PendingOperation` 的 `UNION` 分支**并同步移除那两个绑定**（2 hunk，单一语义） | 测试 1 红于 `SharedScopeMediaGcTest.kt:453` 的**重开后**全表比对（组件侧少 `pending`/`inflight`）；测试 2 红于 `:474` 经 `assertScopeProtection`（`:408`）的 `CachedMediaItemContribution 主 scope 保留集合不符 expected:<[detail, inflight, member0, member1, multi, pending, query]> but was:<[detail, member0, member1, multi, query]>` | `345e3235…` = green |

N3 的两个 hunk 是**同一语义变异的最小完整表达**：只删分支而不减绑定参数会造成参数数量与占位符不符，
那不是被测语义的失败，故两者必须一起改。三处红都不是编译失败、不是绑定数量错误、不是环境错误或超时。

恢复方式：`patch -R -p1 < mutation.patch`（反向应用），随后 `sha256sum` 与 `diff -q` 双重核对等于 green 归档；
`n1/restored-sha256.txt`、`n2/restored-sha256.txt`、`n3/restored-sha256.txt` 三处取值与 `green/source-sha256.txt` 相同。
历史负向证据（补丁、日志、退出码、XML、失败明细）全部保留，未删除、未用后续成功覆盖。

## 7. 与 CT.5a 的差别（不得照搬其收益数字）

1. **详情填根的语法不同**：CT.5a 实验用的是 `INSERT … ON CONFLICT DO NOTHING`；本实现改用
   `INSERT … SELECT ? WHERE NOT EXISTS (…)`，因为 `ON CONFLICT DO NOTHING`（upsert 语法）在本项目的
   Android minSdk 24 目标上不是无条件可用的前提；本单选用不依赖 UPSERT 的 `NOT EXISTS` 形式，
   且**不吞掉非目标约束错误**。这不等于已经证明 Android 运行兼容，实际运行边界见 §9.2。
   代价是每个详情根多一次存在性判定，行为相同、成本形态不同。
2. **本单没有重测任何耗时**：CT.5a 的 18.17%–29.75% 是那份实验装置在派生副本、`ROLLBACK` 与两个 scope 下的中位值，
   **不能**直接套到这份实现上。本单不新增基准、不引用该数字作为本实现的收益，性能结论仍待后续阶段用真实提交路径测量。
3. 本单的删除顺序、根集合与 CT.5a 一致（查询/成员/Pending+InFlight/详情），但 CT.5a 是离线装置，
   本单是唯一一次把这套顺序放进真实驱动与真实事务通知的组合里验证。

## 8. 未接入生产（调用扫描）

`grep -rn "SharedScopeMediaGc" --include=*.kt`（排除 `build/`）的全部命中：

- `shared/data/src/commonMain/.../media/SharedScopeMediaGc.kt` —— 定义本身（含注释里的 hash 原文）；
- `shared/data/src/desktopTest/.../media/SharedScopeMediaGcTest.kt` —— 测试构造与调用；

计划文本另位于 `docs/superpowers/plans/2026-09-30-ct5c-shared-scope-media-gc.md`；它不是上述
`--include=*.kt` 命令的命中结果（主审更正：原清单将文档引用混入了 Kotlin 扫描结果）。

**没有** `DataModule`、仓储、DI 注册、feature、app 或任何其它生产调用点；没有 feature flag、没有回退分支。
组件被编译进产物（`shared/data/build/classes/…/SharedScopeMediaGc.class` 存在）**不等于**启用：
`CachingMediaRepository.deleteUnreferencedMediaItemsAndImages` 仍走原来的三条生成 protected GC，一字未改
（该文件在本单只是被读取，未编辑）。

## 9. 偏差、失败与未验证事项（必须与结论一起读）

### 9.1 偏差

1. **第二次运行（自查发现，已修正）**：第一次运行的全部证据原样保留在 `ct5c/run-01-superseded/`
   （含 `SUPERSEDED.md`），未删除、未改写；权威证据是本报告的 `ct5c/run-01/`。原因是自查发现测试 1
   当时缺少工单 §6 明写的「**提交重开**」——原版只在与 GC 相同的驱动上比较。生产组件未受影响
   （哈希至今 `345e3235…`），改动只在测试文件：夹具新增 `reopen()`，测试 1 在比较前关库重开。
   为保持证据一致，全部轮次（骨架红 → 绿 → N1/N2/N3 → 恢复绿 → 全量 → Android）在新目录里重跑了一遍；
   两份测试文件哈希不同（旧 `bebc3763…`／新 `179d79c9…`），因此**不得混用**两个目录的轮次证据。
2. **夹具路径写法**：计划写 `createDesktopCacheDriver(createTempDirectory("ct5c-").toString(), logger)`；
   实现里先把 `createTempDirectory("ct5c-")` 存进 `val directory`，再传 `directory.toString()`。
   同一个调用、同一个前缀，只多一个局部变量（并把 `directory.toAbsolutePath()` 打进 stdout 作证据）。
3. **恢复方式**：计划写「只允许 apply_patch」。实际用的是 `diff -u` 生成标准 unified diff + `patch -p1` 应用、
   `patch -R -p1` 反向恢复，而不是把归档副本复制回源文件（复制会掩盖「补丁是否真的可逆」）。恢复结果用
   `sha256sum` 与 `diff -q` 双重核对等于 green。
4. **测试 7 的加强**：计划只要求「组件成功后外层抛 marker」。实现额外在事务内断言三表已变为 9 行，
   使该用例在骨架轮也变红（否则「组件什么都没删」也会通过回滚断言），不改变计划给出的任何断言。
5. **无主键表的排序**：完整状态比较按主键排序；`sqlite_sequence` 没有主键，按全列排序。这是对「按主键排序」
   在无主键表上的等价展开，已在代码注释与本节登记。
6. **Android 轮加了 `--rerun-tasks --no-build-cache`**：按工单 §8 原命令第一次执行时该任务为 UP-TO-DATE
   （因为同一份组件源码在本会话此前已被编译过），那不能作为编译证据，故强制重跑一次；两次日志都在
   `android/` 下可见（`attempt1-up-to-date/` 与强制轮）。
7. **`before/status.txt` 的拍摄时机**：它是在两个新代码文件写入之后、任何构建之前拍的，所以它已含那两个
   `??` 条目，`before`→`after` 的差异只剩第三个文件。开工时的「目标不存在」证据是 `before/precheck.txt`
   （注销检查 + 两文件创建时间，另有一份原件在 `run-01-superseded/before/precheck.txt`），该快照不是
   干净工作树的证明，本报告不把它当作那类证明使用。

### 9.2 未验证（不得由本单外推）

- **Android 运行时**：只编译，未在 Android 上执行 SQLite；`CREATE TEMP … WITHOUT ROWID`、`temp.` 限定名、
  `INSERT … SELECT ? WHERE NOT EXISTS` 与 SQLDelight 通知在 Android 驱动上的行为未验证。
- **并发**：全部用例单线程、每个 fixture 一个驱动实例；未验证多线程/多连接竞争下 TEMP 与通知的行为。
- **生产接入**：未注册 DI、未替换仓储调用、未改动 `CachingMediaRepository`、未做真机、未做数据迁移，
  也**没有**验证「不重跑图片 GC / 全局 commit GC 时，只清三表是否仍然引用安全」——本单只证明本组件在其自身职责内正确。
- **性能**：未测量，未重测 CT.5a 的任何数字，未宣称排队或启动耗时改善。
- **`timing` 参数**：签名保留 `CacheCommitTiming?`，实现用 `measureOrRun` 包裹三步删除；测试全部走默认 `null`，
  未验证非空记录的实际分段取值（那属于未来接入时的计时验证）。
- **通知 id 的长期稳定性**：`NOTIFY_ID` 现在与生成 id 无冲突（已 `grep` 核对），但**没有**任何机制阻止将来
  新增查询复用它；接入生产前应重新核对一次。

## 10. 证据索引（`build/cache-commit-timing/ct5c/`）

```
run-01/before/{branch.txt, head.txt, status.txt, status-before-work.txt, precheck.txt, readonly-sha256.txt}
run-01/precheck-smoke/{gradle.log, exit.txt, xml/, summary.txt}          非轮次：补重开后测试 1 的前置验证
run-01/skeleton-red/{SharedScopeMediaGc.skeleton.kt, SharedScopeMediaGcTest.kt, source-sha256.txt, to-skeleton.patch, gradle.log, exit.txt, xml/, summary.txt, failure-detail.txt}
run-01/green/{SharedScopeMediaGc.kt, SharedScopeMediaGcTest.kt, source-sha256.txt, gradle.log, exit.txt, xml/, summary.txt}
run-01/n1/{mutation.patch, gradle.log, exit.txt, xml/, summary.txt, failure-detail.txt, restored-sha256.txt}
run-01/n2/{mutation.patch, gradle.log, exit.txt, xml/, summary.txt, failure-detail.txt, restored-sha256.txt}
run-01/n3/{mutation.patch, gradle.log, exit.txt, xml/, summary.txt, failure-detail.txt, restored-sha256.txt}
run-01/green-restored/{gradle.log, exit.txt, xml/, summary.txt, source-sha256.txt}
run-01/full/{gradle.log, exit.txt, xml/×43, summary.txt}
run-01/android/{gradle.log, exit.txt, attempt1-up-to-date/{gradle.log, exit.txt, README.txt}}
run-01/after/{status.txt, source-sha256.txt, diff-check.txt}
run-01/plan-task2-extract.kt
run-01-superseded/（第一次运行的完整证据，未被删除；含 SUPERSEDED.md 说明为何废弃）
summarize_xml.py（ElementTree 汇总，沿用 CT.5b 脚本）
collect_round.py（轮次归档：拷 XML + 汇总 + 失败明细，ElementTree）
mutate.py（负向变异生成器，精确替换，未命中即失败）
```

`git diff --check` 退出码 0（只有 LF/CRLF 提示，无 whitespace error）；三个新文件的
`git diff --no-index --check` 输出同样只有 LF/CRLF 提示。`before/status.txt` → `after/status.txt` 的差异只有
一行（`?? docs/fix-reports/shared-scope-media-gc.md`），原因见 §9.1 第 7 条（`before` 快照在两个代码文件
写入之后才拍）；`after/status.txt` 的其余条目均为进入本单前工作树里已存在的未提交内容，未被本单触碰。

## 11. 建议提交（未执行）

```
feat(cache): 实现未启用的共享保护根清理组件及事务通知
```

本单未执行 `git add` / `commit` / `push` / `stash` / `reset` / `checkout`。

## 12. 主审验收（2026-09-30）

- **CT.5c 在“未启用组件及指定事务通知契约”范围内验收通过**。没有注册DI，没有仓储或其他生产调用，
  不代表应用已启用新GC；Android运行、非空timing接入、并发和真实净收益仍按§9.2保持未验证。
- 当前组件与计划Task 2内容一致，组件及测试与最终 `run-01/green/` 副本逐字节一致；20项只读输入
  （含原SQL、驱动、仓储、计时类、生成查询及计划）SHA-256均与执行方记录一致。
- 主审复算最终目录原始XML：骨架10例/9失败；绿轮10例全过；N1为1例1失败、N2为1例1失败、N3为2例2失败；
  恢复绿10例全过；全量43类/756例/0失败/0错误/0跳过。未混用 `run-01-superseded/` 的测试版本。
- N1/N2失败分别是提交后缺通知、事务内提前通知；N3同步调整SQL与参数数，失败为Pending/InFlight保护丢失，
  不是参数绑定错误。主审核对负向补丁和原始XML，未重新执行负向变异。
- 主审使用Windows JBR与独立daemon，以 `--no-configuration-cache --rerun-tasks --no-build-cache`
  独立复跑新测试类：10例全部通过，`GRADLE_EXIT=0`。未独立复跑756例全量或Android编译；
  Android结果核对执行方强制轮确实执行 `:shared:data:compileAndroidMain` 且成功。
- 测试中的重开、生成Query监听、回滚后的数据与通知断言已核查。`TEN_ROWS=11L` 是命名不准确，
  数值与夹具实际11行一致，不作为阻断项，也未为此改动已验证测试。
- 执行摘要中“计划与三个目标文件当时均不存在”不准确：计划是提供实现的只读输入，且留有开工哈希；
  仅三个目标文件原先不存在的陈述与任务一致，不引用前述混写作为证据。
- 反向恢复采用patch而非指定apply_patch、事前status拍摄晚于两个代码文件创建等流程偏差保留于§9.1，
  不将执行过程表述为零偏差。当前最终文件一致性与测试证据足以支持上述限定验收。

主审证据：`build/cache-commit-timing/ct5c/review-root/audit.json`、`gradle.log`、`exit.txt`、`xml/`。
本轮主审只校正文档和保存证据，未修改组件或测试，未提交或推送。

## 13. CT.5d Windows 主线真实接入（2026-09-30）

**结论：共享保护根组件已在 Windows 桌面主线的缓存刷新路径启用，并通过红/绿/负向/全量/桌面编译验证。
§1–§12 的「未启用、没有生产调用」描述属于历史，不再描述当前状态。只声称 Windows 已验证。**

> **审查修订记录（2026-09-30，v2）**：主审复核归档证据后确认，本节原版（v1）的 §13.3/§13.4 存在
> 轮次计数与时序不符、归因越界两处问题——即「12 次相同配置复跑」与「两异常同源、换生产驱动后结构性
> 消除」。现按归档 XML 的 `timestamp` 与文件 mtime 重排轮次表（§13.3）、分开记录两类历史异常并撤回
> 未证实的归因（§13.4）；纠错对照与缺失证据登记见 §13.6。本轮修订只改本报告与 `DataModuleTest.kt`
> 注释，未重跑构建、未重跑负向变异、未改可执行代码。

### 13.1 接入形态

- `DataModule` 改为三个单例：`single<SqlDriver>`（`createCacheDriver(databaseDir)` 的唯一调用点，建库与
  `.sqm` 迁移仍由它完成）→ `single { YanamixCache(get<SqlDriver>()) }` + `single { SharedScopeMediaGc(get<SqlDriver>()) }`。
  **同一路径的两个 driver 不算同一条事务**，所以必须共用实例；eager 启动、关闭与 storageContext 策略未动。
- `CachingMediaRepository` 的 internal constructor 在 `sqlCacheLifecycle` 之后新增**必填、不可空**参数
  `sharedScopeMediaGc`：无默认值、无 `getOrNull`、无「未注入走旧查询」回退。
- `deleteUnreferencedMediaItemsAndImages` 的前三条旧生成 protected GC 被替换为
  `sharedScopeMediaGc.deleteUnreferencedMediaRows(scope, detailProtectedMediaIds, timing)`；图片 GC、Debug 日志、
  `GcScopeTotal`、全局 `deleteUnreferencedCommits`、`retireOlderQueryVersions`、业务锁与事务边界不动。
  旧生成查询仍保留在 `.sq`（对照测试与无关路径仍可用）。`SharedScopeMediaGc.kt` 一字未改
  （SHA-256 仍为 `345e3235…1f51`）。
- 全部 5 处构造点（`DataModule` ×1、`CachingMediaRepositoryTest` ×3、`DerivedReadCostBenchmarkTest` ×1）
  均传入该依赖；测试夹具中「被 `SqlStatementRecorder` 包装后的 driver」同时构造缓存与组件，不绕过记录器。

### 13.2 计时归属

三步删除（contribution / media item / user state）继续各自一个子区间，但改由组件内部用同一个
`CacheCommitTiming` 测量；TEMP 根表的 CREATE / 填根 / DROP 不计入任何子项，落在 `gc_scope_other`。
既有 `everyTimingKeyMatchesTheStepClockExactly` 的四子项、`gc_scope_total_ns = 9×step`、
`gc_scope_other_ns = 5×step` 期望值**未修改**，新路径下原样通过。

### 13.3 新增测试（5 例）与轮次证据（`build/cache-commit-timing/ct5d/windows-run-02/`，v2 修订）

> 本节表格为 v2（2026-09-30 修订）：v1 表格按「绿 → N1 → N2 → 恢复 → 稳定性 ×2 → 全量」排列，与归档
> XML `timestamp`/文件 mtime 不符，并把同一 `green-six` 轮记成「绿（接入后）」与「恢复（hash=green）」
> 两行、把同一份稳定性 XML 记成两轮。现按证据重排，纠错对照见 §13.6。

五个新用例：组件级两例（非空计时三子项各一步长；失败时中断标注与回滚）、仓储级两例
（TEMP 区间语句序列与计时；共享根建表失败 → `StorageFailure` + 回滚 + 图片 GC/全局 commit GC 不执行 + 重试成功）、
DI 级一例（同 driver 与提交后通知）。

下表用例数/失败数一律来自 XML 独立解析（ElementTree；重算脚本
`build/cache-commit-timing/ct5d/report-revision-01/scripts/verify-rounds.py`，输出
`build/cache-commit-timing/ct5d/report-revision-01/rounds-verify-output.txt`），不从 `BUILD SUCCESSFUL` 文本推算；
时间为 XML `timestamp`（UTC，本地 = UTC+8）与文件 mtime 交叉核对结果。

| # | 轮次（本地时间） | 目的 / 可支持结论 | exit | XML 独立解析 | 失败用例全名与原始错误（首行） |
|---|---|---|---|---|---|
| 1 | `skeleton-red`（12:45） | 接线前骨架红：B1/B2 已写、仓储仍走旧生成 GC；支持「B1/B2 对新路径敏感」 | 1 | 1 套 / 2 例 / 2 失败 / 0 错误 / 0 跳过 | `me.paxton.yanamix.data.media.CachingMediaRepositoryTest.repositoryRollsBackWhenSharedRootBuildFailsAndCanRetry[desktop]`：`Expected value to be of type <…DomainResult$Failure…>, actual <…DomainResult$Success…>`；`…CachingMediaRepositoryTest.repositoryUsesSharedRootsBeforeImagesAndCommitGc[desktop]`：共享保护根必须建 TEMP 根表；相关语句：[] |
| 2 | `green-six-attempt1-matcher-red`（12:49） | 六例组合尝试 1（轮次名含 matcher-red）；该轮 B2 失败，此后 `CachingMediaRepositoryTest.kt` 哈希由 `734a3262…` 变为 `8c397263…`（定型） | 1 | 3 套 / 6 例 / 1 失败 / 0 错误 / 0 跳过 | `…CachingMediaRepositoryTest.repositoryRollsBackWhenSharedRootBuildFailsAndCanRetry[desktop]`：共享根建表失败后，图片 GC 不得继续执行: `[CREATE TABLE CacheMetadata (…` （原文后接记录器捕获的建表语句清单，已截断） |
| 3 | `green-six-attempt2-b2-matcher-red`（12:53） | 六例组合尝试 2；支持「提交后通知丢失曾出现一次」 | 1 | 3 套 / 6 例 / 1 失败 / 0 错误 / 0 跳过 | `me.paxton.yanamix.data.DataModuleTest.productionSharedGcUsesTheCacheDriverAndDefersNotifications[desktop]`：提交后 countAll 监听器应恰好收到一次通知 `expected:<1> but was:<0>` |
| 4 | `probe-c-run1` / `probe-c-run2`（13:00 / 13:02） | 复现尝试（主审归类为「隔离」形态 ×2）；未复现 | 0 / 0 | **无 XML（缺失）**；日志 `BUILD SUCCESSFUL`、`40 actionable tasks: 40 executed`、测试任务执行，**用例计数不可核实** | — |
| 5 | `probe-diag/run1`–`run3`（13:09 / 13:11 / 13:13） | 带 `CT5D-DIAG` 诊断打印的复现尝试 ×3；未复现（**非「同一配置」**） | 0 / 0 / 0 | 各 1 套 / 1 例 / 0 失败 / 0 错误 / 0 跳过；system-out 各含 3 行 `CT5D-DIAG` 打印 | — |
| 6 | `probe-repro/run1`–`run5`（13:20–13:28） | 还原原配置后的复现尝试 ×5；未复现 | 0 ×5 | 各 1 套 / 1 例 / 0 失败 / 0 错误 / 0 跳过；system-out 为空 | — |
| 7 | `n1`（13:31） | 负向变异 A：仅把仓储传给组件的 timing 改 null；支持「计时段缺失可被既有断言捕获」 | 1 | 1 套 / 2 例 / 2 失败 / 0 错误 / 0 跳过 | `…CachingMediaRepositoryTest.everyTimingKeyMatchesTheStepClockExactly[desktop]`：gc_contribution_ns 应恰为一个步长；`…repositoryUsesSharedRootsBeforeImagesAndCommitGc[desktop]`：`expected:<1000000> but was:<null>` |
| 8 | `n2`（13:34） | 负向变异 B：仅换回旧三段查询；支持「未接入的新路径可被断言捕获」 | 1 | 1 套 / 2 例 / 2 失败 / 0 错误 / 0 跳过 | `…repositoryRollsBackWhenSharedRootBuildFailsAndCanRetry[desktop]`：`Expected value to be of type <…DomainResult$Failure…>, actual <…DomainResult$Success…>`；`…repositoryUsesSharedRootsBeforeImagesAndCommitGc[desktop]`：共享保护根必须建 TEMP 根表；相关语句：[] |
| 9 | `green-six-attempt3-sqlite-locked`（13:36） | 六例组合尝试 3；支持「`SQLITE_LOCKED` 曾出现一次」 | 1 | 3 套 / 6 例 / 1 失败 / 0 错误 / 0 跳过 | `…DataModuleTest.productionSharedGcUsesTheCacheDriverAndDefersNotifications[desktop]`：`org.sqlite.SQLiteException: [SQLITE_LOCKED] A table in the database is locked (database table is locked)` |
| 10 | `green-six`（13:40） | 换生产驱动后的六例组合，首次六例全绿；同时是 N1/N2 恢复后的绿（见注记 2） | 0 | 3 套 / 6 例 / 0 失败 / 0 错误 / 0 跳过 | — |
| 11 | `full`（13:43） | 全量 `--rerun-tasks --no-build-cache --continue` | 0 | **43 套 / 761 例 / 0 失败 / 0 错误 / 0 跳过** | — |
| 12 | `desktop-compile`（13:46） | `:app:desktop:compileKotlin`，桌面入口可编译 | 0 | 非测试任务：日志含 `> Task :app:desktop:compileKotlin`（无 UP-TO-DATE）、`70 executed, 117 up-to-date` | — |
| 13 | `stability` 运行 A（构建 13:48:38 结束，`stability-run1/` 日志+退出码） | 「修复后稳定性」第 1 次构建 | 0 | 仅单套件：`DataModuleTest` 1 套 / 1 例 / 0 失败（05:48:31Z，存 `run1` 根目录）；另外两个套件 XML 无独立归档（见注记 3） | — |
| 14 | `stability` 运行 B（构建 13:50:47 结束，`stability-run2/` 日志+退出码） | 「修复后稳定性」第 2 次构建 | 0 | 3 套 / 6 例 / 0 失败 / 0 错误 / 0 跳过（05:50:40Z）；该份 XML 同时被归档于 `stability-run1/xml/` 与 `stability-run2/` 两处（哈希与 mtime 逐字节一致，属同一运行） | — |
| 15 | `reviewer-run-01`（13:56） | 主审独立复测（五个新用例 + 原精确计时用例，独立 daemon）；独立记录，不计入执行方次数 | 0 | 3 套 / 6 例 / 0 失败 / 0 错误 / 0 跳过 | — |

注记（证据边界，须与表格一起读）：

1. **全量相对 CT.5c 基线（43 套 / 756 例）恰好 +5 例**，无套数变化；未执行任何 Android 任务。
   「+5 例」已由主审复算与本轮独立解析双重核对。
2. **「绿轮」与「恢复轮」没有两份独立证据**：这两项对应的归档均为 `green-six`（13:40），它同时承担
   「（换生产驱动后）首次六例全绿」与「N1/N2 变异恢复后的绿」两重语义（n1/n2 的 `restored-sha256.txt`
   与 `green-six/source-sha256.txt` 的 `CachingMediaRepository.kt` 均为 `94883e88…`，且与当前工作树一致；
   恢复动作本身无独立日志）。同一轮不得按两次成功重复计数。
3. **「修复后稳定性 ×2」只能核实一次完整六例**：两份 `gradle.log` 是两次不同的成功构建（2m6s / 2m8s，
   均无 UP-TO-DATE、40 tasks executed），但完整 3 套 / 6 例 XML 只有运行 B 一份（重复归档两处）；
   运行 A 仅单套件 XML（DI 用例 1 例通过）。运行 A 的其余产物未归档，其过滤范围无法从证据判定。
4. **N1/N2 的时序在 `green-six` 之前**（13:31 / 13:34 对 13:40，按 XML `timestamp`）：两轮变异基线是
   「B1/B2 已绿、DI 用例未绿」的中间态，各只跑 repository 两例；这与 v1 表格中「绿 → N1 → N2」的
   排列相反，v1 排列不予保留。
5. **驱动形态沿革**：attempt1–attempt3 的 `DataModuleTest.kt` = `a3b32480…`（内存 `JdbcSqliteDriver` 版）；
   `green-six` 起 = `6f146721…`（生产桌面驱动版），该哈希保持至本次注释修订前；本次仅注释变化后为
   `5a4387f4…`。换驱动发生在 attempt3（13:36）与
   `green-six`（13:40）之间。
6. **`probe-c-run1/run2` 缺归档 XML**：两轮有 `gradle.log` 与 `exit.txt`（均 0），但无 XML 归档，
   也未在其它目录找到可归属的 XML；不拿当前 `build/test-results/`、主审复测或新运行冒充。该两轮的
   用例计数不可核实。诊断版（`CT5D-DIAG`）源码也未单独留档，仅有三轮 XML `system-out` 可证其存在。

### 13.4 偏差：DI 用例的驱动与两类历史异常（v2 修订，2026-09-30）

- 计划原文：DI 用例「使用同一**内存** driver 构造 cache」。实施中改为**生产桌面驱动**
  （`createDesktopCacheDriver(临时目录, TestLogger())`，即 `SerializedWriteSqliteDriver`）；`koin.get<SharedScopeMediaGc>()`
  等断言不变，`driver.close()` 在 finally 收口。换驱动发生在 attempt3（13:36，内存版 `a3b32480…`）与
  `green-six`（13:40，生产版 `6f146721…`）之间，以 `DataModuleTest.kt` 哈希变化为证。
- **保留生产驱动的理由（当前唯一依据）**：本用例的真实并发方是 `dataRealServerModule` 的 `createdAtStart`
  同步器（它在本驱动上做启动/排空事务），生产驱动的写队列按**事务**串行化（ADR-0073），与生产路径的
  事务串行化语义一致。这是「当前测试用生产驱动验证同 driver 与提交后通知」的理由，**不是**「历史异常
  已被确定性修复」或「所有并发问题消失」的证明。
- **两类历史异常分别记录（各有且仅有一次归档出现）**：
  1. `org.sqlite.SQLiteException: [SQLITE_LOCKED] A table in the database is locked (database table is locked)`
     —— `green-six-attempt3-sqlite-locked/`（13:36，内存驱动版，事务体内组件调用处）；
  2. 「提交后 countAll 监听器应恰好收到一次通知 `expected:<1> but was:<0>`」——
     `green-six-attempt2-b2-matcher-red/`（12:53，内存驱动版）。
  可以认定的只是**两种失败分别出现过**。**「同源」结论尚未证实**：没有做根因实验，无法证明二者同一根因；
  **通知异常的根因未确认**。内存驱动走 `StaticConnectionManager`（全线程共用一条连接）是对 SQLITE_LOCKED
  情形的一种机制性解释，同样未获根因实验确认，按未验证处理。v1 的「换生产驱动后结构性消除」表述
  **撤回**（换驱动后未再出现，不等于确定性修复）。
- **复现尝试的实际次数为 10 次**（v1 写「12 次相同配置复跑（含隔离与诊断打印）」不实于此）：主审归类为
  隔离 ×2 + 诊断打印 ×3 + 原配置 ×5，均未复现；其中诊断打印版本（probe-diag）**不是同一配置**，
  probe-c 两轮**无归档 XML**（用例计数不可核实），probe-repro 5 轮为原配置。明细见 §13.3 第 4–6 行。
  其中 probe 的 8 次通过发生时驱动仍是内存版——与 attempt2/attempt3 两次红轮的驱动形态相同；两类失败
  在该阶段均为间歇出现（通知异常在 12:53 出现一次后 10 次尝试未再现；`SQLITE_LOCKED` 在 13:36 出现
  一次后未再现），不是每轮必现。
- **换驱动后含该用例的通过记录**：执行方归档 4 处——`green-six`（13:40）、`full` 内同一用例（13:43）、
  `stability` 运行 A 的 DI 套件（13:48）与运行 B（13:50，完整六例 XML 仅此一份，见 §13.3 注记 3）；
  另有主审独立复测 `reviewer-run-01`（13:56，六例，独立记录，不计入执行方次数）。均为已记录的通过，
  不构成对历史异常根因或全面并发安全的证明。
- **流程偏差（如实记录）**：更换测试驱动与追加 `CT5D-DIAG` 诊断打印，均未在实施前返回主审确认，
  属于实施方先行调整、事后在原 §13.4 自标「需主审复核」的上报方式；归档中未见事前授权记录。
  本节不将事后审查表述为事前授权，也不声称该轮执行零偏差。

### 13.5 未验证（不得外推）

- **Android 与其他平台运行时**：本单只跑 Windows 桌面；`CREATE TEMP … WITHOUT ROWID`、`temp.` 限定名与
  通知语义在 Android 驱动上的行为未验证（用户 2026-09-30 裁定平台验证统一后置）。
- **性能**：未做任何基准，未重测 CT.5a 的 18%–30%，也未宣称排队/启动耗时改善。
- **并发（组件层）**：CT.5c 的单线程边界未变；本单新用例的并发场景只有「生产同步器 + 生产驱动写队列」，
  其他并发形态未覆盖。
- **历史异常根因**：`SQLITE_LOCKED`（一次，内存驱动版）与提交后通知丢失（一次，内存驱动版）的根因均
  未经实验确认；两者是否同源无证据；换用生产驱动后未再出现，不等于确定性修复。

### 13.6 审查修订记录（2026-09-30，CT.5d 审查修订轮）

修订原因：主审复核 `windows-run-02/` 全部轮次目录后确认，§13.3/§13.4 存在轮次计数、时序与归因与
归档证据不符。本轮（证据留痕于 `build/cache-commit-timing/ct5d/report-revision-01/`）只修订本报告 §13
与 `DataModuleTest.kt` 注释：未重跑构建、未重跑负向变异、未修改可执行代码。

纠错对照（v1 → v2）：

| v1 表述 | v2 修正 | 依据 |
|---|---|---|
| 「12 次相同配置复跑（含隔离与诊断打印）均未复现」 | 10 次复现尝试：隔离 ×2（probe-c，**无 XML**）+ 诊断 ×3（**非同一配置**）+ 原配置 ×5 | probe-* 目录清单、各 XML 与 mtime |
| 「其并发背景与上述 SQLITE_LOCKED 同源……换生产驱动后结构性消除」 | 两类异常各仅一次归档出现、分别记录；同源结论尚未证实；通知异常根因未确认；换生产驱动不宣称确定性修复 | attempt2/attempt3 的 XML 原文 |
| 「修复后稳定性 ×2……各 3 套/6 例/0 失败」 | 两次成功构建；完整六例 XML 只有运行 B 一份（重复归档于 run1/xml 与 run2，逐字节相同）；运行 A 仅单套件 XML | XML 哈希与 mtime 比对 |
| 「绿（接入后）」「恢复（hash=green）」两行 | 合并为 `green-six`（13:40）单轮：同一轮不得计为两次成功 | XML `timestamp` 05:40:44Z |
| v1 轮次表顺序（绿 → N1 → N2 → 恢复 → 稳定性 ×2 → 全量） | 按实际时间重排（N1/N2 早于绿轮；全量早于稳定性） | XML `timestamp` + 文件 mtime |

缺失证据登记（不重建、不补造）：

- `probe-c-run1/run2` 无归档 XML（用例计数不可核实）；
- `CT5D-DIAG` 诊断版源码未单独留档（仅三轮 XML `system-out` 可证其存在）；
- `stability` 运行 A 的另外两个套件 XML 未归档。

未确认事项（本报告不外推）：

- 通知异常（提交后通知丢失）的根因；
- `SQLITE_LOCKED` 的根因实验；
- 两类异常是否同一根因；
- 其他并发形态的覆盖情况。

本轮不改写 §12 对 CT.5c 的限定验收范围，也不代表主审对 CT.5d 的最终验收结论；CT.5d 验收由主审在
收到本修订后自行判定。

### 13.7 本次报告修订的主审复核（2026-09-30）

- 本轮报告与注释修订验收通过；不是应用运行、性能或历史异常根因的验收。
- 主审对比本轮 baseline，确认 `DataModuleTest.kt` 仅指定 KDoc 与关闭说明两处注释改变，可执行代码不变；
  本报告 §1–§12 保持不变。另校正「同源不成立」为「同源结论尚未证实」、诊断 XML 为三轮，以及哈希的历史时间范围。
- 独立复核 24 个受保护 dirty/untracked 文件及三个历史证据目录（13 / 174 / 8 个文件）SHA256，均未改变。
  `stability-run1/xml/` 与 `stability-run2/xml/` 三套 XML 的内容哈希与测试时间戳相同，不能计成两个完整六例轮次。
- 本次只作静态复核，未运行 Gradle；此前全量 761 例与主审独立 6 例结果仍按 §13.3 各自原始目录引用。
  执行方 `report-revision-01/revised-files-sha256.txt` 是主审文字收口前的交付快照，不代表本报告收口后的哈希。
