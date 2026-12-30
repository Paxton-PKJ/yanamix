# ADR-0074：桌面缓存库启用 WAL，并管理常驻锚连接与日志残留

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0074-desktop-cache-wal-anchor.md`，原SHA`54da008c4865a71cf751b274d654cbd8038f5daa77ad0dbd06974fb658f3d985`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[logging.md](../../../development/logging.md)、[quality.md](../../../development/quality.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[local-membership](../../../development/data/local-membership.md)、[logging](../../../development/logging.md)、[quality](../../../development/quality.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

WAL及专用锚连接/失败清理有效；journal_size_limit非实时上限，不恢复DELETE静默回退或close checkpoint，统一shutdown/崩溃恢复未验。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

## Status

Accepted（待实施验收）。实施工单 DB.2，前置为 DB.1（[ADR-0073](0073-desktop-sqlite-serialized-write-driver.md)：
单一公平写队列 + 统一失败清理）。

**实施状态：已实施**（完成提交 `5dadcfbb`）。验收记录：`:shared:data:desktopTest` 37 套 / 623 例 / 0 失败、
`:shared:platform:api:desktopTest` 8 套 / 58 例 / 0 失败、`:shared:data` 与 `:shared:platform:api` 的
`compileAndroidMain` 通过；变异 N1–N16 每轮出现预期红（N9 首轮未红，补断言后重跑才红，详见 Verification）。
真机验证见下方「真机验证（DB.1 与 DB.2）」。
**DB.3 新增的驱动持锁方观测不属于本 ADR**，也不在下列真机日志里——见
[ADR-0073](0073-desktop-sqlite-serialized-write-driver.md) §8 修订。

关联：[ADR-0073](0073-desktop-sqlite-serialized-write-driver.md)（本 ADR 在其驱动上追加 WAL 与锚连接）、
[ADR-0051](../../../adr/0051-repository-storage-off-main-thread.md)（写库线程边界）、
[ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md)（桌面单文件库）。
修复记录：`docs/fix-reports/desktop-sqlite-write-concurrency.md` 的 DB.2 节。

## Context

### 由 DB.1 收窄、但未消除的问题面

DB.1 把应用内写入收敛到驱动实例内的单一公平队列，`BEGIN IMMEDIATE` 消除了「读后写升级」窗口。
仍剩下的两条与 SQLite 锁模型直接相关：

- **读者阻挡提交**：回滚日志模式下，读者持 SHARED 期间写者的 COMMIT 无法取得 EXCLUSIVE，只能
  等 busy timeout 后报 `SQLITE_BUSY`。这是 SQLite 在回滚日志模式下的固有行为，与应用级写队列无关
  ——队列只协调本驱动的写者，管不到读者与 SQLite 自身的锁。
- **「最后一条连接」的副作用**：桌面库是业务短连接 + 每操作结束关闭（ADR-0073 §4）。在 WAL 模式下，
  最后一个连接关闭时 SQLite 会顺手把 WAL 回填并清理；连接反复开合使这条路径被反复走到。

### 事实与推断的边界

- **事实（本地实验）**：WAL 模式下，普通读事务不再阻挡写事务提交；未结束的读事务会阻挡 checkpoint
  完成或 WAL 重置；在「只执行 `PRAGMA journal_mode=WAL` 不读」与「pragma 之后再读一次」两种连接使用
  方式下，短连接关闭后 `-wal` 是否保留的表现不同（`build/sqlite-concurrency-spike/run8-wal-facts.txt`，
  Python sqlite3 3.39.4）。DB.2 用自己的 sqlite-jdbc 版本在 W4 复核了后一条。
  **本 ADR 不解释这些现象的底层机制**：记录的是观测到的行为，不是成因。
- **推断**：真机 2026-09-24 观察到的陈旧刷新 `SQLITE_BUSY` 与上述哪一条具体路径对应，并未被直接观测。
  DB.1 与 DB.2 都不是「定位到那 4 次失败的确切成因」之后才动的手，而是消除已知可复现的失败面。
- **不是实验结论**：实验里的文件大小、提交耗时样本都只在其自身条件下成立，不构成产品保证。

## Decision

### 1. 生产装配以 WAL 运行

`createDesktopCacheDriver(databaseDirPath, logger)` 以 `walAnchor = true` 构造驱动；驱动在**任何业务连接
创建之前**完成锚连接初始化。默认值 `walAnchor = false` 保留给回滚日志契约测试，它表示「不主动配置 WAL、
不创建锚连接」，**不表示把已有 WAL 库改回 DELETE**——日志模式持久在库文件里，不是连接级开关。

### 2. 锚连接的职责与初始化契约

锚连接是一条**已完成初始化、此后保持闲置**的连接：

1. 经同一份 `Properties` 打开；
2. 执行 `PRAGMA journal_mode=WAL`；
3. 读回并校验 SQLite 实际返回的模式；
4. 完整走一次 `SELECT count(*) FROM sqlite_master`，正常结束并关闭 ResultSet 与 Statement；
5. 就绪后交由驱动持有一个字段。

它不进业务的 `ThreadLocal`、`getConnection()` 从不返回它、不参与任何业务事务或查询，初始化之后不再被使用，
直到显式 `close()` 或进程结束。

**为什么必须完整读取、且不能留下活动游标**：实验显示只执行 pragma 而不读时，短连接关闭后 `-wal` 并未按
预期保留；而未结束的读事务会阻挡 checkpoint 回填与 WAL 重置（同一份实验）。因此第 4 步既不能省，
也不能留下未关闭的游标——「就绪」的定义里包含「没有活动读快照」。

**顺序要求**：必须先完成第 4 步，再记「锚连接已就绪」。不允许先宣布就绪、再执行可能失败的读取。

### 3. 日志模式的三种结果，不混为一谈

| 读回的模式 | 处理 | 日志 |
|---|---|---|
| `wal`（不区分大小写） | 保留锚连接，构造成功 | Info 一条，写明锚连接就绪与 `journal_size_limit` 配置值，extras 带 `db.journal_mode=wal` |
| `delete` / `truncate` / `persist`（已支持的持久回滚日志模式） | 保留闲置锚连接，构造成功，**继续运行** | Error 一条，写明请求模式、实际模式与继续运行的风险；不记 WAL 就绪 Info |
| `off` / `memory` / 未知值 / 无有效返回 | 清理锚连接，**构造失败**，不自动改成另一种模式重试 | Error 一条（cause 为抛出的异常） |

第三条的依据是**本库的持久性与恢复契约**：`off` 与 `memory` 不满足「提交落到磁盘且崩溃后可恢复」，
不能因为「至少不是 wal」就笼统当成安全回退。这不是新增的任意配置上限。

第二条之所以允许继续运行：回滚日志模式仍满足持久与恢复契约，只是读者阻挡提交的风险依旧存在，而 DB.1
的写入协调在两种模式下都有效。把它记成 Error 而不是静默接受，是为了让「悄悄退回了回滚日志」在日志里
可见。

**模式读取不做任何默认值兜底**：读不到就是读不到，不用 `delete` 或 `wal` 冒充成功。

### 4. 初始化与工厂失败的资源清理

- **connect 尚未返回就失败**：记录并抛出原异常（此时没有连接可清理）。
- **connect 已返回后任一步失败**（pragma 抛异常、模式不可接受、锚读取失败、ResultSet/Statement 关闭失败）：
  尝试关闭该连接；关闭异常作为 **suppressed** 附加到原异常，继续抛原异常。不重试、不转换成回退。
  清理不依赖构造函数成功完成，也不依赖外部调用 `close()`。
- **切换 WAL 可能已经在文件里生效，后续步骤仍可能失败**：因此**不得宣称构造失败一定恢复了原
  journal mode**，本实现也不自动执行「改回 DELETE」。
- **工厂 `initializeDesktopCacheSchema` 失败**：关闭已构造的驱动（即释放锚连接），初始化原异常保留、
  关闭异常作 suppressed。**不删除主库、WAL 或 SHM 来掩盖失败**，也不通过关闭驱动去撤销已经成功提交的
  迁移或模式切换。这属于构造失败清理，不是应用退出钩子。

### 5. `journal_size_limit` 的条件性语义

生产通过 sqlite-jdbc 的 `journal_size_limit` 连接属性把上限下发给**锚连接与所有业务连接**
（`DESKTOP_CACHE_JOURNAL_SIZE_LIMIT_BYTES = 512 KiB`）。

它是**「重置之后留在文件系统上的大小」的上限，不是日志文件的实时上限**：

- WAL 模式通常复用同一个文件，**不在每次 checkpoint 后立即缩小**；
- 收缩发生在「相关 WAL 内容已完成 checkpoint + 没有读者阻止重置 + 写者实际重置或复用 WAL」之后；
  随后的事务本身仍可能再次让文件增长（本 ADR 不承诺「任意一次 checkpoint 后的下一次写入都会缩回上限」）；
- 存在长读者时，即使执行过 PASSIVE checkpoint，文件也可能继续增长；
- 频繁收缩与随后重新增长也有成本，因此这是折中值，不是越小越好。

**取值依据**：512 KiB 参考已核对的 Android 框架默认值（`db_default_journal_size_limit`）。这是本项目选择的
初始策略，不代表各 Android 设备都采用同一个值，也**没有**证明它是桌面端最优值。规划期实验观测到的
0.01–4.14 MB 是特定负载下的样本，不写成正常运行时的文件大小保证。

### 6. 显式 `close()` 的契约

本阶段**不接入应用退出流程**：生产成功装配后锚连接按进程生命周期持有。理由是本阶段还没有统一的 shutdown
排序——接入正常关闭需要先停止接收操作、等待相关写入结束，再关闭数据库。**这不是「正常关闭必然与写入冲突，
所以不应关闭」**：SQLite 本来就应该被正常关闭，只是这件事要与应用 shutdown 顺序一起设计，不属本单。

`close()` 的契约：

- **调用前提**：调用方保证该实例没有在途操作、不与业务读写并发调用；本方法不取消业务任务、也不自动等待
  所有调用方；
- **没有锚连接时是 no-op**，与 SQLDelight 2.0.2 对文件数据库的 `JdbcSqliteDriver.close()` 行为一致；
- 释放锚连接；正常关闭成功后重复调用仍是 no-op；
- **引用先移除再关闭**：关闭失败也绝不把状态不可信的连接再交给任何路径。因此「引用已清理」与
  「底层资源释放未确认」是两件事，日志与测试都必须分开表述；
- 关闭异常**抛出原异常**，并保存该结果：重复调用只重报这次失败，既不伪装成功，也不隐式重试；
- 为保持本阶段范围，不新增通用驱动终止状态机。

显式关闭锚连接之后继续使用该驱动时：仍走业务短连接与 DB.1 写队列；**不重建锚连接**；已持久化的 WAL 模式
不会因为 `close()` 变回 DELETE；第 2 条「锚连接保持 WAL 文件」的保证不再适用。

### 7. BEGIN 前的 autoCommit 检查并入失败清理

`check(autoCommit)` 原本在 BEGIN 失败清理范围之外，而父类的 `newTransaction()` 在调用 `beginTransaction()`
之前就已设置事务对象、连接也已经建出来。检查失败（getter 返回 false，或 getter 直接抛异常）现在与 BEGIN
失败走同一套清理：关闭并移除业务连接引用、复位事务状态、**只在本次确实取得过写锁时才释放**（否则
`IllegalMonitorStateException` 会顶替真正的失败原因），记 Warning（`phase=begin`），重抛原异常。
正常事务路径与嵌套事务语义不变；锚连接不参与这条业务检查。

### 8. 保持不变的配置

沿用 DB.1 与 sqlite-jdbc 的既有取值，本单**不动**：`busy_timeout`、`synchronous`、`wal_autocheckpoint`、
`page_size`、`locking_mode`；不启用 mmap，不引入 `PERSIST_WAL` 文件控制，不新增业务路径上的主动
checkpoint、截断循环或增长超时，也不新增应用退出时的强制 checkpoint。

## Consequences

- 常规读写并发改善：普通读快照不再阻挡写事务提交（已验证场景见 Verification）。
- 业务短连接反复开合不再反复触发「最后一条连接」的清理路径；代价是本进程常驻一条空闲连接。
- 磁盘上会多出 `-wal` 与 `-shm` 文件；缓存库的磁盘占用统计（`CacheDiskUsage`）早已把两者计入。
- 每个连接多一次 `PRAGMA journal_size_limit`（由 sqlite-jdbc 在连接建立时下发），成本可忽略。
- 依赖新增：实现依赖 sqlite-jdbc 的 `journal_size_limit` 连接属性与 `PRAGMA journal_mode` 的返回语义。

## 保证范围与例外

- **不宣称**：所有 `SQLITE_BUSY` 都消失；WAL 实时受 512 KiB 限制；真实崩溃恢复已验证；DB.3 已完成；
  启动速度或提交耗时必然下降。
- **不覆盖**：写者之间仍由 DB.1 的公平锁协调（WAL 不让两个写者并行写）；其它进程、绕过本驱动的连接、
  独占访问、WAL 自身的例外锁冲突仍可能导致错误；网络文件系统上的 WAL 需要额外的共享内存支持，
  本库在本阶段按本地文件使用，不作为网络盘场景的保证；磁盘满、I/O 错误等真实存储故障照常失败并如实报告。
- **跨版本**：WAL 只是 SQLite 的文件格式与日志模式之一，**旧版本能否安全回退还取决于 schema 兼容**，
  不能只凭「SQLite 支持 WAL」就认为降级安全。

## 运维与取证

- 取证/备份前先**完全停止**访问该库的所有应用实例与工具，然后复制主库**及仍然存在的 WAL**；
  SHM 是可重建的共享索引，不是已提交数据的唯一持久来源。
- 运行中备份用 SQLite backup API（或其等价工具），不要依赖顺序复制多个活动文件。
- **不要孤立删除 WAL** 来「清缓存」或「修复文件过大」；那会把尚未回填的已提交内容一并丢掉。
- 替换整个数据库前必须关闭全部连接，把关联文件按一致状态处理。
- 源库不得为了取证而擅自切换日志模式。
- 若确需退回 DELETE：先取得独占访问，执行后**检查实际返回的模式**，不承诺命令必然成功。

## Verification

- `:shared:data:desktopTest`：基线 36 套 / 601 例 / 0 失败 → 实现后 **37 套 / 623 例 / 0 失败**。
- `:shared:platform:api:desktopTest`：8 套 / 58 例 / 0 失败（本单在该模块 `commonMain` 新增 1 个
  `LogContext` extras 键，故补跑该模块）。
- `:shared:data:compileAndroidMain` 与 `:shared:platform:api:compileAndroidMain` 通过。
  **未做 Android 真机 / 模拟器验证，也未做桌面真机验证。**
- 骨架轮（只加参数、常量、日志键与测试接缝，行为仍等价 DB.1）：37 套 / 623 例 / **24 失败**，
  24 条红**全部**落在新增或追加断言的用例上，既有 601 例零新增失败。
- 新增的驱动契约与 WAL 契约用例重复三轮（各 2 套 / 48 例）均通过，无波动。
- 变异 **N1–N16**：每轮一处反向修改、跑完整 `:shared:data:desktopTest`，**每轮都出现预期红**。
  其中 N9 首轮**未红**：`user_version`／行数／日志模式这几条断言不足以区分「新建库」与「迁移链重放」，
  因为 `.sqm` 迁移链从空库重放也能凑出可用 schema。查清差异（重建表的标识符被引号化、表内注释丢失）
  后，把「新库 schema 必须等于 `Schema.create` 的产出」补进 W2b，重跑才红。
- 三个契约测试类：`SerializedWriteSqliteDriverTest`（DB.1 契约 + E1）、`DesktopCacheWalTest`（W1–W13）、
  `DesktopCacheMigrationTest`（迁移 + 生产工厂的 WAL 断言）。
- 逐轮命令、`GRADLE_EXIT`、XML 汇总、完整红集合、偏差与未验证事项见
  `docs/fix-reports/desktop-sqlite-write-concurrency.md` 的 DB.2 节。

**结论口径**：生产装配在自动化验证中以 WAL 运行；已验证场景下普通读快照不再阻挡写事务提交；闲置锚连接
避免业务短连接反复触发「最后一条连接」的清理路径，且不钉住读快照；在 checkpoint 完成且读者允许 WAL 重置
的条件下，`journal_size_limit` 约束日志保留空间。初始化、工厂失败与显式关闭按本文的契约清理并保留真实错误。
**其它进程、WAL 例外锁冲突、真实存储故障仍可能失败**；提交耗时、磁盘占用与真实交互效果待真机验证。
不得据此宣称「数据库永不被锁」「WAL 实时受 512 KiB 限制」「真实崩溃恢复已验证」或「DB.3 已完成」。

### 真机验证（DB.2）

| 轮次 | 日志 | 覆盖 | 结论 |
|---|---|---|---|
| 真机 2（第一次启动） | `app-log-20260926-112903.txt` | 已看 / 收藏 / 播放进度 | 记录 WAL 就绪，**未见回退或数据库锁错误** |
| 真机 2（第二次启动） | `app-log-20260926-113842.txt` | 切换服务器 | 同上 |

（真机 1 `app-log-20260926-005702.txt` 属 DB.1 验收，早于 WAL 落地，**不构成本 ADR 的证据**；
其记录见 [ADR-0073](0073-desktop-sqlite-serialized-write-driver.md) 的同名小节。）

**证据边界（必须与结论一起读）**：

- 真机 2 包含**两次启动**，覆盖的是上表列出的那几类操作，不是全部写入路径。
- 这是**运行观察**，不是控制变量性能实验，**不能证明未来永不发生锁错误**；反过来说，本 ADR §「保证范围与
  例外」列出的不覆盖项（其它进程、WAL 例外锁冲突、真实存储故障）照旧成立。
- **本地写入成功不等于所有远端同步成功**：真机 2 有一次收藏被 HTTP 403 拒绝。那是**远端接口拒绝**，
  不是数据库失败，也不表示本地写入未落库。
- 样本中的**缓存提交端到端延迟未观察到明确改善**；现有样本不足以做完整性能归因，提交耗时与磁盘占用
  的真实表现仍需后续分项测量。
- **DB.3 新增的 holder 观测不在上述任何一次真机日志里**（改动晚于它们），**未做真机验证**。

## 维护要求

**升级 SQLDelight 或 sqlite-jdbc 时必须重跑 DB.1 与 DB.2 的契约测试**（`SerializedWriteSqliteDriverTest`、
`DesktopCacheWalTest`、`DesktopCacheMigrationTest`）。本实现依赖以下具体行为，任何一条变化都会让上面的
决策与失败矩阵失效：

1. `JdbcDriver` 的 `newTransaction()` 在调用 `beginTransaction()` 之前就设置线程事务对象；
2. `PRAGMA journal_mode=WAL` 的返回值语义（返回实际模式字符串）；
3. sqlite-jdbc 对 `journal_size_limit` 连接属性的支持与「每条连接各下发一次」的行为；
4. WAL 模式下「最后一条连接关闭」与「写者重置 WAL」的清理/收缩时机。

## Alternatives Considered

1. **只开 WAL，不做锚连接**：实验显示短连接反复开合时 `-wal` 未能按预期保留，日志清理路径被反复走到。
   否决——保留一条空闲锚连接的成本远低于反复走清理路径。
2. **用锚连接承担业务读写**：会把「一条长期连接」与「每操作结束关闭连接」的不变量（ADR-0073 §4）混在一起，
   并重新引入连接级状态与并发使用问题。否决。
3. **`close()` 里顺手做 checkpoint / 截断**：本阶段没有统一关闭排序，且截断与增长超时都属无依据的保护逻辑。
   否决。
4. **不支持的结果改成自动改回 delete 再继续**：把「模式没切过去」变成静默降级，违背「显式暴露问题」。
   否决——只记录并继续（持久回滚模式）或直接失败（off/memory/未知）。
5. **给 `journal_size_limit` 设一个更小的值**：更小意味着更频繁的收缩与重新增长，没有证据表明净收益为正。
   否决。
6. **改用 SQLite backup API 或自带压缩做常态备份**：那是独立的备份功能，不是本单范围。本单只规定取证口径。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-09-26 | v1.0 | 初始决策：生产装配启用 WAL + 常驻空闲锚连接 + `journal_size_limit`；日志模式三种结果分开处理；构造/工厂失败清理；`close()` 契约；BEGIN 前检查并入清理 | DB.1 之后仍剩下「读者阻挡提交」与「短连接反复触发最后连接清理」两条 SQLite 锁模型相关的问题面；DB.1 的契约测试与真机 1 已提供基线 |
| 2026-09-26 | v1.1 | DB.3 收尾修订：Status 由「待实施验收」改为「已实施」并写明完成提交 `5dadcfbb` 与验收记录；Verification 追加「真机验证（DB.2）」小节（两次启动的日志、覆盖范围与证据边界）；明确真机 1 属 DB.1 验收、不构成本 ADR 的证据；明确 DB.3 的 holder 观测不在这些日志里、未做真机验证。**原 Accepted 决策与日期、决策 1–8、失败矩阵、维护要求全部保留** | DB.2 已落地并取得真机记录，按 ADR-0073 v1.2 的同一口径把实施状态与证据边界写清楚，避免后来者把 DB.1 的日志当作 DB.2 的验证，或把 DB.3 的新观测算进历史真机结论 |
