# ADR-0073：桌面 SQLite 驱动改为单一公平写队列（IMMEDIATE 事务 + 统一失败清理）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0073-desktop-sqlite-serialized-write-driver.md`，原SHA`767bc6e077cb5acebd5ca355ed51d933ec592c096983b69f80bb9225a4b3928f`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[logging.md](../../../development/logging.md)、[quality.md](../../../development/quality.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[local-membership](../../../development/data/local-membership.md)、[logging](../../../development/logging.md)、[quality](../../../development/quality.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

driver写路径串行与清理/采样有效；executeQuery写/外部进程/读者阻挡提交/真实IO故障不在已证范围，DB.3无真机。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

## Status

Accepted（2026-09-25）。实施工单 DB.1，前置为 DB.1b（ADR-0051 v1.2：数据库写入移出界面线程）。

**实施状态：已实施**（DB.1，完成提交 `946885c6`；后续 `5dadcfbb` 为其上的 DB.2 修订）。验收记录：
`:shared:data:desktopTest` 36 套 / 601 例 / 0 失败，20 轮变异 M1–M18 + M12b 每轮出现预期红；
真机验证见下方「真机验证」。**DB.3 新增的持锁方（holder）观测没有经过真机验证**，其证据只有本机
自动化测试（见 §8 下方修订），**不得借用 DB.1/DB.2 的真机日志证明它已真机通过**。

关联：[ADR-0051](../../../adr/0051-repository-storage-off-main-thread.md)（写库线程边界，DB.1b 前置）、
[ADR-0068](0068-local-first-write-queue-and-overlay.md) §12 与 P5p.5a（队列落库异常不再杀死工作协程）、
[ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md)（桌面单文件库）。
修复记录：`docs/fix-reports/desktop-sqlite-write-concurrency.md` 的 DB.1 节。

## Context

### 观察到的事实

- **2026-09-24 真机日志**：21 个陈旧缓存刷新里有 4 个以
  `org.sqlite.SQLiteException: [SQLITE_BUSY] The database file is locked` 结束。
- 桌面缓存库是**单文件、多连接**：SQLDelight 2.0.2 的 `JdbcSqliteDriver`（文件分支）为**每个线程**
  持有一个连接（`ThreadLocal<Connection>`），事务外的每条语句用**临时连接**。
- 这些写者由**不同的业务锁**保护：缓存刷新、待同步队列、播放进度、成员投影各自持锁，
  彼此之间没有任何协调机制。⇒ **现有多把业务锁彼此不协调**，它们合起来并不构成一道写入串行化。
  （**v1.1 修正**：原文写作「业务锁**不可能**协调数据库写入」，那是个过强的说法——业务锁当然能协调
  它自己那一摊，问题在于有多把、彼此不通。）
- SQLDelight 2.0.2 的事务开头是**字面量 `BEGIN TRANSACTION`**（延迟事务）：读后写的事务在第一次写之前
  只持 SHARED 锁，写时才尝试升级到 RESERVED。
- `JdbcSqliteDriver` 的事务结束路径**不关闭连接**：`ConnectionManager.Transaction.endTransaction` 先调
  `connection.endTransaction()`（只执行 `END TRANSACTION`），**之后**才把 `transaction` 置回 enclosing。
  文件分支的连接关闭只发生在事务外语句的收尾（`closeConnection` 里有 `if (transaction == null)` 守卫）。

### 由实验确定性复现的两条（`build/sqlite-concurrency-spike/run3-stock-poison.txt`、`run5-stock-poison2.txt`）

- **提交失败会残留事务状态**：延迟外键让 COMMIT 失败后，同一线程的后续写入「成功返回」但数据不可见，
  且其它连接读写全部 BUSY——因为 `Transaction.endTransaction` 未能执行到 `transaction = enclosing`，
  线程被永久留在一个仍然打开的写事务上。
- **长读阻挡提交**：读者持 SHARED 时写者的 COMMIT 报 BUSY，失败后同样残留事务并阻挡其它连接。

### 归因边界（事实与推断分开）

真机那 4 次失败只观测到「刷新事务报 BUSY」这一事实；**具体是哪一条并发连接持锁并未被直接观测**——
归因到「界面线程写库与后台写库争抢」是**推断**，依据是上面的多连接布局与业务锁不互通的代码事实。
实验中的两条残留路径则是**确定性复现**，与真机归因无关地成立。

### 为什么不能只调参数

- **WAL 解决不了读后写升级冲突**：WAL 允许读写并行，但「先读后写」的事务仍然要在写时从事务快照升级；
  另一个写者先提交会让升级失败（`SQLITE_BUSY_SNAPSHOT`）。冲突只是换了报错名，没有消失。
- **`transaction_mode` 不改变旧驱动的字面量 BEGIN**：sqlite-jdbc 的该配置只作用于驱动自己发起的隐式事务，
  SQLDelight 是显式执行 `BEGIN TRANSACTION` 字面量，该配置对它无效。
- **仅靠 `busy_timeout` 不提供公平排队**：它是「失败前的重试窗口」，既不保证先到先得，
  也不消除延迟事务已持读锁后再写造成的升级冲突。
- **不采用「全库业务锁」**：它要改遍所有业务入口，覆盖面随新增写点漂移；本单改用单一驱动实例内的写队列，
  是因为生产只经一个驱动实例访问该库，而不是宣称业务锁无法协调写者。
  （**v1.1 修正**：原文写作「无法覆盖 `executeQuery` 之外的路径」，这个描述是错的——`executeQuery`
  本身就是入口之一；问题不在某类路径天然覆盖不到，而在于覆盖要靠每个新写点自己记得取锁。
  §3 的维护说明会继续盯着 `executeQuery` 这条路径。）

## Decision

### 1. 归属：桌面驱动的唯一写序列化点

新增 `shared/data/src/desktopMain/.../cache/SerializedWriteSqliteDriver.kt`，
生产装配由 `createDesktopCacheDriver(databaseDirPath, logger)` 产出（`Scope.createCacheDriver` 只负责注入
`PlatformServices.logger`）。仅支持**文件数据库**（构造参数是 `File`，不接受 `:memory:`）。

**本单的全部保证都以「生产只经这一个驱动实例访问该库」为前提**：另有进程或绕过本驱动的连接时，
队列管不到它们（见「剩余风险」）。

### 2. 写事务用 `BEGIN IMMEDIATE`

`Connection.beginTransaction()` 先取得应用级写锁，再执行 `BEGIN IMMEDIATE TRANSACTION`。
IMMEDIATE 在 BEGIN 处就取得 RESERVED，**读后写事务不再有升级窗口**。
与 2.0.2 一致，**不触碰 JDBC 的 autoCommit 标志**（旧驱动的文件分支也从不设置它）；
事务边界仍由字面量 `BEGIN/END/ROLLBACK TRANSACTION` 表达。

### 3. 事务写入与事务外写入共用一把公平写锁

每个驱动实例持有一把 `ReentrantLock(true)`：

- 最外层事务从 **BEGIN 之前**持锁，到事务结束**及其必要清理完成后**释放；
- 事务外 `execute` 同样持锁（当前生产 SQL 不使用 `RETURNING`，写语句都走 `execute`）；
- 事务内语句与嵌套事务不重复取锁；
- `executeQuery` **不取**写锁（读不与写互斥；本单不为读引入排队）。
- 加锁用 `lock()`，**不设等待超时**，也不用可插队的无参 `tryLock()` 探测。

公平性使等待者按到达顺序获得锁。它**不提供等待时间上界**，也不代表用户点击顺序——
业务先后仍由既有业务锁负责。

> **维护说明**：若将来出现经 `executeQuery` 执行的写语句（如 SQLDelight 生成的 `RETURNING` 查询），
> 该路径**不在写锁覆盖范围内**，必须重新审查本决策的覆盖面。

### 4. 连接生命周期相对 SQLDelight 2.0.2 的变化

| 阶段 | 2.0.2 文件分支 | 本单 |
|---|---|---|
| 最外层事务结束（提交或回滚） | **不关闭**连接，连接留在该线程的 ThreadLocal 上 | **关闭并移除**引用 |
| 事务外语句结束 | 关闭并移除 | 关闭并移除（同） |
| 嵌套事务结束 | 复用外层连接 | 复用外层连接（同） |
| `driver.close()` | 空实现 | 空实现（同）。**DB.2 起**改为释放常驻锚连接，语义见 [ADR-0074](0074-desktop-cache-wal-anchor.md) §6 |

代价是每个事务多一次连接建立；换来的是「任何一次操作结束后，该线程不再持有连接」这一可断言的不变量，
从而使操作结束时漏掉的清理无法靠 `close()` 兜底（本单也不依赖它兜底）。

### 5. 统一清理契约

关闭连接与移除连接引用是**两个动作**，所有路径都必须做到：

1. 尝试关闭连接；
2. **无论关闭是否抛异常**，都移除对应的 ThreadLocal 引用（身份相同才移除）；
3. 需要结束最外层事务的路径，复位线程事务状态；
4. 无论此前哪一步失败，都释放本次实际取得的写锁；
5. 清理错误不得覆盖已有主要异常，而是作为 **suppressed 附加异常**保留；
6. 日志不放在会阻断必要清理的位置（都在清理与解锁之后）；
7. 关闭失败的连接不得再次从 `getConnection()` 返回；
8. **（v1.1 追加，DB.2）** `BEGIN` 之前的 `check(autoCommit)` **也在**这套清理范围内。它失败时连接已经
   建出来、父类也已设好事务对象，同样要关闭并移除连接引用、复位线程事务状态；且**只有本次确实取得过
   写锁才释放**写锁——无条件 `unlock()` 会抛 `IllegalMonitorStateException`，顶替掉真正的失败原因。

关不掉的连接只能保证「**引用已清理、禁止复用**」，**不能**保证底层资源已释放——
关闭抛异常时底层可能仍开着。测试也照此分开断言：`THROW_AFTER_REAL_CLOSE` 才允许断言 `isClosed`，
`THROW_WITHOUT_CLOSE` 只断言引用清理与「后续操作新建连接」。

### 6. 提交结果与关闭结果分开判断

`Connection.endTransaction()` 按两段处理，**禁止用一个大 try/catch 把提交后的关闭异常也送进提交失败分支**：

- **`END TRANSACTION` 失败** ⇒ 提交失败：尝试一次 `ROLLBACK TRANSACTION`（不重试），关闭并移除连接，
  复位事务状态，释放写锁，抛出原提交异常，回滚/关闭异常记 Error 并作为附加异常。
  **不发通知、不运行 afterCommit**（异常从 `endTransaction` 抛出，SQLDelight 的
  `postTransactionCleanup` 不会执行到通知分支）。
- **`END TRANSACTION` 成功、随后关闭失败** ⇒ **提交成功、资源清理失败**：不再回滚，移除引用、复位状态、
  释放锁，记 Error（`phase=close`、`outcome=committed`），**正常返回**，
  让 SQLDelight 照常执行通知与 afterCommit。

### 7. 原始异常、附加异常与显式回滚

- 事务体异常由 SQLDelight 的 `postTransactionCleanup` 重新抛出；驱动**不得**用回滚或关闭异常顶替它。
  因此 `Connection.rollbackTransaction()` **从不抛出**：回滚/关闭失败只记 Error。
- **显式回滚走 SQLDelight 的 `RollbackException` 契约**：最外层 `rollback()` / `rollback(value)`
  由 `postTransactionCleanup` 正常结束或返回指定值——它是一次**非异常**的事务收尾，
  **不表示提交成功**（数据没有提交）。
  ⇒ 不能把「显式回滚」写成「异常也会被重新抛出」。
- BEGIN 失败时父类已设置事务对象，驱动负责复位它并清理连接与写锁，原 BEGIN 异常照原样抛出。

### 8. 排队观测是采样，不是审计

排队日志（Verbose）只在**到达时锁已被持有**（确有竞争）时记录，不做阈值过滤，字段：
`db.write.wait_ms`、`db.write.queued`、`db.write.hold_ms`、`db.write.waiting`。
数量取自 `isLocked` / `queueLength` 的**取样**，存在竞态，**不是完整排队审计**，
也不影响锁的获取与释放。失败日志按 `db.write.phase`（begin/commit/rollback/close）分级，
关闭异常另带 `db.write.outcome`（committed / rolled_back / sql_failed / unconfirmed），
使「提交成功但关闭失败」不会被读成「提交失败」。

> ### 8 修订（DB.3，2026-09-26）：持锁方观测与角色字段
>
> **缺口**：原实现只在「到达时锁已被占用」时保存观测，于是**从未等待过的持锁者**既没有
> `acquiredAtNanos`、`hold` 也被置为 0、也不产生日志——可观测性只覆盖了队列的一侧，看不出是谁挡住了
> 后来者。**只加一个 holder 日志分支并不能修好它**：那样会继续用默认零值冒充持锁耗时。
>
> **改动**：现在**每次成功取得写锁都保存计时起点**（`contendedOnArrival` / `queuedOnArrival` /
> `waitedNanos` / `acquiredAtNanos`），保存状态本身不产生日志。
>
> **计时范围**：`hold` = 释放前采样时刻 − **实际获得锁的时刻**；`wait` = 获得锁的时刻 − **到达时刻**。
> 两者用不同的起止点，**不得把等待时长算进持锁时长**。使用单调时间源（生产 `System.nanoTime`；测试可
> 注入，见下）。**正常实际时长换算成整毫秒后可以为 0**——那是合法结果，不是「起点丢失」的证据；
> 测试不得把这种现象当错误。
>
> **角色决策表**（`db.write.role` ∈ {`waiter`, `holder`}）：
>
> | 到达时取样有竞争 | 释放前取样有等待者 | 记录 |
> |---|---|---|
> | 否 | 否 | 不记 |
> | 是 | 否 | 一条 waiter |
> | 否 | 是 | 一条 holder |
> | 是 | 是 | 一条 waiter（保留 waiting），不另记 holder |
>
> 第四行：既等待过、又阻挡后继的操作**仍记 waiter**——等待信息只能由它保留，而「它挡住了别人」已由
> `waiting` 表达。**每个被观测的持锁区间最多一条**，不是整个业务请求最多一条（一个请求可能含多个写入
> 区间）。waiter / holder 是**本条采样记录**的角色，**不是线程的永久角色**。
>
> **字段与文案**：waiter 的 message **一字未改**，原有 `wait_ms` / `queued` / `hold_ms` / `waiting` 全部
> 保留，只增 `role=waiter`；holder 写 `role=holder` + `hold_ms` + `waiting`，**不伪造没有采集意义的
> `wait_ms` / `queued`**（本次根本没等、到达时队列为空）。两种角色均为 Verbose、驱动 tag、domain 留空、
> 沿用原有 operation 口径、**不设阈值**。holder 的新文案走 `AppLanguageSettings.lockedDisplayLanguage`
> 分支（AGENTS 全局 i18n 前提）。
>
> **处理顺序**：先取释放前采样 → 保持原有清理与解锁 → 清除当前线程观测状态 → **解锁之后**才发日志。
> 不为产生日志跳过清理、不改 unlock 次数、不使用无参 `tryLock()`。
>
> **使用边界（不得误读）**：日志在**解锁后**发出，前后顺序可能与锁获取顺序不同。因此**不构成精确、
> 完整的阻塞关系审计**——并非所有竞争都必然被记录（两个取样都无信号时不记）、一条 waiter 后面相邻的
> holder **不必然是**挡它的那一个、waiter 的全部等待时间也**不等于**某一条 holder 的持锁时间。
>
> **上下文归属**：每条日志沿用**其自身执行上下文**——A 的 holder 归 A、B 的 waiter 归 B；**不**从等待者
> 复制身份给持锁者，也**不**把上一次线程使用者的 trace / request 留给下一次操作。缺 HTTP requestId
> **不默认视为缺陷**：本地入队与网络返回后的落库本就不在任何 `withNewRequest` 作用域内，为空是正确行为
> （DB.3 的调查结论与证据见 `docs/fix-reports/desktop-sqlite-write-concurrency.md` 的 DB.3 节）。
>
> **测试接缝**：新增 `nanoTime: () -> Long = System::nanoTime` 构造参数作为单调时钟注入点。它**必须排在
> `connect` 之前**——`connect` 是尾随 lambda，把它挤到非末位会破坏所有既有调用点的兼容性。生产只有默认
> 取值，不是故障开关。
>
> **真机状态**：本次改动**未做真机验证**，只有自动化测试证据（`:shared:data:desktopTest` 全绿 +
> 8 轮变异）。历史真机日志（真机 1 `app-log-20260926-005702.txt`、真机 2 `app-log-20260926-112903.txt` /
> `app-log-20260926-113842.txt`）产生于本次改动之前，**不能用来证明 holder 观测已在真机通过**。

### 9. 保证范围

- **覆盖**：经同一生产驱动实例的应用内写者协调，以及上述失败清理。
- **不覆盖（必须如实暴露）**：回滚日志模式下读者阻挡提交；其它进程或绕过本驱动的连接争用；
  磁盘满、I/O 错误等真实存储故障。
- **不宣称**：数据库锁错误已全部消除；任意故障后下一次写入必然成功；关闭报错后底层资源一定已释放。

## Consequences

- 桌面库上的写入从「按 SQLite 锁竞争」变为「按驱动内公平队列串行」，争抢失败面显著收窄。
- 每个事务多一次连接建立（sqlite-jdbc 打开本地文件的成本远低于一次网络往返）。
- 事务不再跨操作复用连接 ⇒ 任何依赖「连接级会话状态」的用法都会失效；当前生产不设置连接级 PRAGMA，
  也无临时表/ATTACH，故无影响。若将来需要，必须写进本文。
- 建库与 `.sqm` 迁移仍在工厂调用线程执行（沿用 DB.1b 的边界），本单不动启动调度。
- `driver.close()` 仍是空实现，因此**不能**用来弥补操作结束时漏掉的清理；清理必须发生在操作结束时。

## Verification

- `:shared:data:desktopTest`：基线 35 套 / 573 例 / 0 失败 → 实现后 **36 套 / 601 例 / 0 失败**。
- 新增 `SerializedWriteSqliteDriverTest`（T1–T21，26 例）与 `DesktopCacheMigrationTest` 的 2 例生产工厂用例。
- 变异 M1–M18 与补充的 M12b（共 20 轮）：每轮只改一处行为，跑完整 `:shared:data:desktopTest`，
  **每轮都出现预期红**（含公平锁改非公平由**配置断言**捕获，不靠概率性饥饿）。
- `:shared:platform:api:desktopTest` 8 套 / 58 例 / 0 失败；`:shared:data` 与 `:shared:platform:api` 的
  `compileAndroidMain` 通过（本单在该模块 commonMain 新增了 6 个 `LogContext` extras 键）。
- 未验证：Android 与桌面真机运行效果（本仓库无 Android host 单测；真机需用户执行）。

### 真机验证（DB.1 与 DB.2）

| 轮次 | 日志 | 覆盖 | 结论 |
|---|---|---|---|
| 真机 1 | `app-log-20260926-005702.txt` | DB.1 写队列上线后的首次真机运行 | 该次运行**未见 SQLITE_BUSY**。驱动排队记录 25 条，等待中位约 236ms、最大约 2745ms；其中 23 条**没有** HTTP requestId。同一次运行里「进入缓存提交 → 终态」最长约 13.1 秒 |
| 真机 2 | `app-log-20260926-112903.txt`、`app-log-20260926-113842.txt` | DB.2 之后：两次启动，覆盖已看 / 收藏 / 播放进度 / 切换服务器 | 两次启动均记录 WAL 就绪，**未见回退或数据库锁错误** |

**证据边界（必须与结论一起读）**：

- 真机 1 与真机 2 是**两轮**验证；真机 2 本身包含**两次启动**。它们覆盖的路径不同，不能合并成一次。
- 这些样本**不是控制变量性能实验**，也**不能证明未来永不发生锁错误**——只说明在已有日志里未再观察到
  应用内部写者竞争导致的数据库锁错误。
- **本地写入成功不等于所有远端同步成功**：真机 2 有一次收藏被 HTTP 403 拒绝。那是**远端接口拒绝**，
  不是数据库失败，也不表示本地写入未落库。
- 样本中的**缓存提交端到端延迟未观察到明确改善**；现有样本不足以做完整性能归因。
- **DB.3 新增的 holder 观测不在上述任何一次真机日志里**（改动晚于它们），其验证状态见 §8 修订。

## 维护要求

**升级 SQLDelight 或 sqlite-jdbc 时必须重跑本组驱动契约测试**，因为本实现依赖以下 2.0.2 / 3.45.2.0 的具体行为：

1. `JdbcDriver` 的 `newTransaction()` 在调用 `beginTransaction()` **之前**就设置了线程事务对象；
2. 事务结束由 `ConnectionManager.Transaction.endTransaction()` 调 `connection.endTransaction()` 表达，
   且只在最外层调用；
3. `postTransactionCleanup` 在 `endTransaction` 抛异常时**不会**执行（通知与 afterCommit 因此不发）；
4. sqlite-jdbc 的字面量 `BEGIN/END/ROLLBACK TRANSACTION` 与 autoCommit 标志互不干涉。

任何一条变化都会让上面的失败矩阵失效。**本单不升级依赖，也不承诺未来任何版本的升级都无需改动。**

## Alternatives Considered

1. **开 WAL + 只调 busy_timeout**：不改升级冲突，也不提供排队；WAL 还会改变读路径与文件布局，
   需独立验证。否决（本单不做 WAL）。
   （**v1.1 修正**：本单否决的是「**用 WAL 取代写队列**」，不是「永远不做 WAL」。WAL 作为写队列的
   **补充**由 DB.2 接入，见 [ADR-0074](0074-desktop-cache-wal-anchor.md)——无排队时读后写升级冲突仍在，
   WAL 解决的是另一面（读者阻挡提交）。）
2. **全库业务锁**：要改遍业务入口，覆盖面随新增写点漂移。否决——本单用驱动内队列，
   前提是生产只有这一个驱动实例。
3. **事务外写不排队（只串行事务）**：事务外写正是与事务争抢的一半来源。否决。
4. **沿用 2.0.2 的连接复用（事务结束不关闭）**：连接上的失败残留正是本单要消除的问题面，
   且「操作结束后线程不再持连接」是可断言不变量的前提。否决。
5. **给写锁设等待超时**：无依据的阈值，会把「排到队尾」变成「莫名失败」。否决。
6. **升级 SQLDelight / 换驱动**：把「写入排队 + 失败清理」的验证成本换成一次依赖大版本迁移。
   本单不做（不承诺未来也不必做，只要求升级时重跑契约测试）。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-09-25 | v1.0 | 初始决策：桌面驱动改为 `BEGIN IMMEDIATE` + 单一公平写锁，事务结束关闭连接，统一失败清理，提交结果与关闭结果分开判断 | 真机 09-24 出现 4/21 次陈旧刷新 `SQLITE_BUSY`；实验确定性复现了「提交失败后残留事务并阻挡其它连接」；当时判断「README 层无 WAL 规划」（**该判断已被 v1.1 修正**） |
| 2026-09-26 | v1.1 | DB.2 修订：WAL 由 [ADR-0074](0074-desktop-cache-wal-anchor.md) 作为写队列的**补充**接入；`close()` 语义更新为释放常驻锚连接；§5 追加「`BEGIN` 前的 autoCommit 检查也在清理范围内、且只有确已取得写锁才释放」；修正三处表述（「业务锁不可能协调写入」→「现有多把业务锁彼此不协调」；「全库业务锁无法覆盖 `executeQuery` 之外的路径」→「覆盖面随新增写点漂移」；「README 层无 WAL 规划」→ WAL 属 DB.2 阶段）。**DB.1 的回滚日志契约测试依据全部保留**，本修订不删除任何既有决策或测试 | DB.2 落地后回看 DB.1：它收窄了写入争抢，但读者阻挡提交与「最后一条连接」的副作用仍在，需要 WAL 补上；同时 DB.1 的三处表述在复核中被证明不准确，按「不静默覆盖」原则显式修正 |
| 2026-09-26 | v1.2 | DB.3 修订：Status 补「实施状态：已实施」与完成提交；Verification 补真机 1 / 真机 2 的记录与证据边界；§8 **修订而非替换**——每次持锁都保存计时起点、明确 `hold` / `wait` 各自的起止点、新增 `db.write.role`（waiter / holder）与四行角色决策表、holder 文案走语言分支、声明「日志在解锁后落盘故不是精确阻塞审计」、补单调时钟测试接缝。§8 原文（只记竞争、四个字段、采样非审计）**整段保留**，修订以引用块紧邻其后 | DB.1 的可观测性只覆盖了队列的一侧：从未等待过的持锁者不产生任何记录，看不出是谁挡住了后来者；且不能只加一个日志分支——那样会继续用默认零值冒充持锁耗时。同时按「不静默覆盖」原则明确 DB.3 的 holder 观测**未做真机验证** |
