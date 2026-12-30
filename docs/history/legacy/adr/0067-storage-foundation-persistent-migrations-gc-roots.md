# ADR-0067：存储基础 —— 持久目录、原生迁移、放宽引用回收根、索引

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0067-storage-foundation-persistent-migrations-gc-roots.md`，原SHA`e540047f693d8377b4835b1ba21d3062bc1de06a021494f8138b711c32d1dfbc`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[quality.md](../../../development/quality.md)。


<!-- migration-source-review:start -->
> 2026-10-02 文档迁移职责说明（基线 `9c07e4d7`）：持久目录、版本迁移、GC 与统计/清除的当前规则归[本地成员与存储](../../../development/data/local-membership.md)。下文设计、被否决选项、v1.1–v1.3 更正、历史测试和旧 Stage/Trellis 路径完整保留；后两者只作来源，不恢复写 spec 或阶段执行要求。
>
> 缓存可重建不授权删除含 PendingOperation 的整库；当前 Desktop 是 configDirectory/database，并已接入 SerializedWriteSqliteDriver/WAL 锚连接。保护根按后续成员/队列与 SharedScopeMediaGc 接线理解，详情 payload 仍有解码成本；P3 design 中更广的 blob 根列举不是全部已实现证明。当前旧 payload 版本直接跳过，损坏才警告。
>
> “可清除”统计栏不等于当前按钮覆盖或保证可释放字节；SQL 文件包含队列与文件开销。原 N+2、SEARCH 与 7 个失败均是当时限定证据，不自动覆盖当前完整刷新路径、生产 TEMP 查询或真实设备。本批未执行任何数据库变更或业务测试。
<!-- migration-source-review:end -->

- 状态：**Implemented（2026-08-31）**
- 日期：2026-08-30
- 阶段：本地优先数据层重构 **P3**（**P1 与 P4 的前置**；与 P2 互不依赖，可并行）
- 关联：放宽 [ADR-0045](../../../adr/0045-cache-and-image-loading-identity-lifecycle.md) §3 的 reference-safe cleanup 根集合（**部分 Superseded**）；
  为 [ADR-0065](0065-user-state-single-local-authority.md) 提供 `unplayed_item_count` 列与 GC 保护；
  为 [ADR-0068](0068-local-first-write-queue-and-overlay.md) 提供可存放不可重建数据的地基；
  **§2 的 `DROP` 窗口表述与 §3 的缓存大小显示口径由
  [ADR-0070](0070-transitional-cleanup-scope-and-exit-criteria.md) 收窄与细化（v1.1）**
- 提案：[`local-first-data-layer-redesign.md`（归档索引）](../../archive.md#source-ab29bab775dfc9889c6be50e6129cde8362aeb5f)

> **实施结果**：P3 已由提交 `d2beb97a`、`e69f9da4`、`30e6ab39`、`79e2f887`、`1c172c9b`
> 分片落地；「验证」一节记录实际执行结果。实现保持单库、零容量/时间阈值、零数据搬运逻辑。

## 背景

### 1. 库文件在 OS 缓存目录里，系统可随时回收

`DataModule.kt:152-157` 把 `AppDirectories.cache` 交给 `createCacheDriver`：

- Android：`context.cacheDir`（`AndroidPlatformModule.kt:196`）—— **系统可随时删除**
- Windows：`%LOCALAPPDATA%\Yanamix\yanamix_cache.db`
- Linux：`$XDG_CACHE_HOME/Yanamix/`

`AppDirectories`（4 个属性）**已经有**持久目录：`settings` / `downloads` / `fonts`，
Android 侧全部落在 `context.filesDir` 下。**新增一项不是新抽象。**

只要库里只有可重建的缓存，这个位置是对的。**P4 引入队列表后就不对了**——
队列里是用户的操作意图，被系统回收即丢失。

### 2. 迁移机制是 559 行手写维护，且 DDL 有两份拷贝

`sqldelight { }` 块只有 4 行实质内容（`shared/data/build.gradle.kts:54-60`）：
`schemaVersion`、`migrationOutputDirectory`、`deriveSchemaFromMigrations`、`verifyMigrations`
**全部未配置**。全仓 `.sqm` 文件 **0 个**、`.db` schema 基线 **0 个**。
**`verifySqlDelightMigration` 事实上不在构建里**——此前记录的「该任务通过」须重新理解为
「该任务无基线可比，等于没有验证」。

取而代之的是 `CacheSchemaMaintenance.kt`（**559 行、17 个步骤**），每次开库无条件全跑。
机制是 `PRAGMA table_info` 探测 + `ALTER TABLE ADD COLUMN`，其中 3 个步骤是 `DROP + CREATE`。
仅步骤 3–10 就发 **17 次** `PRAGMA table_info` 全游标扫描（helper 每次调用都重跑，无记忆化）。
**全仓无任何 `PRAGMA user_version` 读写**——没有版本号在管这件事。

最要命的是 `:299-559`：**全部 `CREATE TABLE` 语句在这里有第二份手写拷贝**，
四处注释明写「与 `xxx.sq` 的 CREATE 必须逐字一致」。两份不一致时无人报警。

### 3. 引用回收的根太窄 —— 实体行会因掉出列表而消失

旧实现中直接回收媒体行的 3 条 `deleteUnreferenced*` 查询（`CachedMediaItemContribution`、
`CachedMediaItem`、`CachedMediaUserState`）的根**只有一个**：`CachedQueryResult`；
`CachedMediaImage` 再根据剩余 owner 行间接受该根集合约束。

```sql
-- CachedMediaUserState.sq:25-31，另两张表同形
DELETE FROM CachedMediaUserState
WHERE server_id = :serverId AND user_id = :userId
AND media_id NOT IN (SELECT media_id FROM CachedQueryResult WHERE ...);
```

`CachedMediaDetail` / `CachedPlaybackTracks` / `CachedPersonDetail` / `CachedPersonList` /
`ItemLibraryAttribution` **一个都不在根集合里**（`SqlCacheLifecycle.kt:21-22` 明说详情快照
自身不参与引用清理）。⇒ **缓存了详情，并不能保护详情引用的摘要行与图片不被下一次无关的列表写入回收掉。**

GC 的运行时机是**每次 `writeCachedItems` 成功**，在同一事务内。无定时、无空闲触发、无容量触发。

### 4. 全库零索引

`CREATE INDEX` 全仓 **0 处**（唯二命中是两份文档在陈述这件事）。所有访问路径依赖隐式主键索引，
**只在左前缀匹配时有效**。而 GC 子查询的形状是 `WHERE server_id=? AND user_id=?`，
`CachedQueryResult` 的主键却以 `cache_key` 打头（`.sq:1-8`）——**这条路径用不上主键索引**。

## 决策

### 1. 库文件迁至持久目录；「可弃」继续由按表 DELETE 表达

`AppDirectories` 新增一项（如 `database`），Android 落 `context.filesDir/database`，
桌面落 `configDirectory`（`%APPDATA%\Yanamix`）——**持久目录在两端都已存在**，只是没被库用。

**不分库。** v1.0 曾主张拆成 `yanamix_cache.db` + `yanamix_data.db`，**已推翻**（决策 1）：
跨 driver 不能 JOIN、不能共享事务，而 P4 的覆盖层正是一句 `LEFT JOIN`。
「缓存可弃」本就由 `SqlCacheLifecycle` 的逐表 `DELETE` 表达（`clearAll()` 是 13 条
`DELETE FROM`，从来不是删文件），语义不变。

**同时须修一处维护陷阱**：那 13 行表清单在 `SqlCacheLifecycle.kt` 里**重复了三遍**
（`invalidateServer` / `invalidateUser` / `clearAll`，共 39 行）。新表必须同时加进三处，
文件里的注释正是因为历史上漏加过才写的。**队列表在 P4 加入时，必须明确排除在这三处之外**，
这使「漏加 = 数据丢失」变成「漏加 = 编译期就能发现」是不成立的——故须以测试钉住。

### 2. 切换到 SQLDelight 原生迁移

配置 `schemaOutputDirectory` / `migrationOutputDirectory` / `deriveSchemaFromMigrations=false` /
`verifyMigrations=true`，提交旧版 `1.db` baseline 与 `1.sqm`，CI 跑
`verifySqlDelightMigration --no-configuration-cache`，退役 `CacheSchemaMaintenance.kt` 全部 17 步。

> **【v1.2 实施更正】** SQLDelight 2.0.2 的 Gradle DSL 不存在 `schemaVersion` 属性；schema 版本由
> 编号迁移文件推导，`1.sqm` 表示 v1 → v2。原决策的目标是“启用版本化原生迁移与真验证门”，
> 该目标不变，只有不可用的 DSL 字段名被更正。

**本次迁移允许 `DROP + CREATE` 全部缓存表**（决策 13）：当前库内**零不可重建数据**，
**不写任何数据搬运逻辑**。

> **【v1.1 收窄】** v1.0 在此写「这个窗口只有一次——P4 建队列表之后就永久关闭」。
> **该表述过宽**（见 [ADR-0070](0070-transitional-cleanup-scope-and-exit-criteria.md) §2）：
> 真正不能碰的是**队列表**（内含不可重建的用户操作意图），不是全部表。
> 缓存表里始终零不可重建数据——P4 不改变这一点，队列行存在队列表里，不在缓存表里 ⇒
> **缓存表在 P4 之后仍然可以重建。**
>
> ⇒ 本节的硬约束应读作「**队列表禁止 `DROP`**」，这条永久有效；
> 「缓存表可重建」不设期限。P7 因此可以用真 `.sqm` 删除 `CachedMediaItem` 的 legacy 用户态列。

顺带解决 DDL 双份拷贝：`.sq` 成为唯一来源。

**本迁移一并新增 `CachedMediaUserState.unplayed_item_count`**，供 ADR-0065 使用
（季的未看集数是按用户计的，属用户态，但当前该表没有这一列）。

### 3. 放宽引用回收的根

把「详情 blob 中存在的条目」加入根集合；P4 建队列表后再把「有待同步操作的条目」加入。

> **【v1.2 实施更正】** API 24 的 AOSP SQLite 不保证启用 JSON1，不能用 `json_each` 在 SQL 内解析
> 详情 payload。P3 改为在 transaction 内只解码当前版本 `CachedMediaDetailPayload`，派生详情自身、
> `seriesId`、全部 seasons 与 episodes 的 media id，再把 `protectedMediaIds` 交给 source replacement、
> endpoint family retirement、重投影和最终 GC 的专用 SQL 查询。根集合契约不变，落地手段由
> `NOT EXISTS` 改为 Kotlin 派生 + SQL 参数集合。

> **【v1.3 代价画像补记】** §3 的原始 SQL 草图不可行不只是平台兼容问题：保护 id 位于详情 JSON
> payload 内，关系表并不存在，SQL 无法直接取得。实际 `detailProtectedMediaIds` 会在每次成功的
> `writeCachedItems` transaction 中解码当前 scope 的全部有效详情 payload，再把 root / series / season /
> episode id 作为参数传给 GC。故每次列表刷新新增的 CPU 成本随用户已缓存的详情页数量线性增长。
> P5 建立成员关系表后，可把保护根改回关系化 SQL；在此之前不以容量阈值、时间阈值或
> `last_accessed_at` 掩盖该成本。

**不引入任何容量阈值、时间阈值或 `last_accessed_at`。** v1.0 曾主张「重建实体生命周期 +
加 `last_accessed_at` + 观测后定淘汰策略」，**已推翻**（决策 12）：
现有引用回收机制**本身是正确的**，只是根太窄。加阈值属于无依据的防御性编程。

> **须正视的代价**：库迁出 `cacheDir` 后系统不再自动回收，而根集合又放宽了，
> 体积责任完全落到引用回收上。**因此必须同批修复缓存大小显示的系统性低估**
> （当前只统计 `yanamix_cache.db*` 与图片磁盘缓存，图标包、弹幕字体、mpv 磁盘缓存均不计入）。
> 这项从「显示不准」升级为「体积失控的唯一预警」。

#### 3.1 缓存大小显示：v1.1 把「同批修复」拆成两件具体的事

**（a）路径来源必须跟随库位置。** `App.kt:905-913` 把文件名与目录都写死了：

```kotlin
sqlCacheSizeBytes = {
    listOf("yanamix_cache.db", "yanamix_cache.db-wal", "yanamix_cache.db-shm")
        .sumOf { FileSystem.SYSTEM.metadataOrNull("$cacheDir/$it".toPath())?.size ?: 0L }
}
```

本 ADR 决策 1 把库迁出 `cacheDir` 之后，`metadataOrNull` 返回 null ⇒ 三项全 `0L` ⇒
**SQL 缓存那一栏恒为 0**。这不是「统计不全」，是统计对象消失后被 `?: 0L` 伪装成空，
正撞 AGENTS.md 禁止的默认 0 式兜底。**故这不是顺手修，是 P3 自己打坏的东西。**

**（b）统计与清除必须拆开。**「把图标包与弹幕字体纳入覆盖」若按 `CacheCleaner` 现有形状实现，
会连带把它们**删掉**——因为 `measure()` 与 `clearAll()` 共用同一份组件清单（`CacheCleaner.kt:11-16,47-74`）。

而弹幕字体是用户主动导入的文件（`DanmakuSettingsStateHolder.kt:185` `saveFont`，落 app 私有 `fonts` 目录），
图标包同理。**删了要用户重新导入，那是数据丢失，不是清缓存。**

⇒ **决策（2026-08-30 用户确认）：统计计入，清除不删。** `CacheSizeMeasurement` 拆成两栏：

| 栏 | 内容 | 清除按钮 |
|---|---|---|
| **可清除** | SQL 库、图片磁盘缓存、mpv 磁盘缓存、`ServerCardDetailsCache` | 作用于此 |
| **用户内容** | 弹幕字体、图标包 | **只显示占用**，删除各自去管理页 |

**分工须写明**：**P3 只修「统计」，不扩「清除」。** 把 `ServerCardDetailsCache` 与 mpv 磁盘缓存
纳入清除动作属独立欠账（见 [ADR-0070](0070-transitional-cleanup-scope-and-exit-criteria.md) §3），
P3 的义务止于「这些层在统计里可见」。

### 4. 索引依据由 `EXPLAIN QUERY PLAN` 给出，并写成断言

把实际查询逐条跑一遍，凡显示 `SCAN`（全表扫）而非 `SEARCH`（走索引）的补对应索引，
**并把该判定写成测试断言**，不靠人拍脑袋定，也不预先在本 ADR 里列出索引清单。

已知的一个确定候选：GC 子查询在 `CachedQueryResult` 上按 `(server_id, user_id)` 过滤，
而主键以 `cache_key` 打头 ⇒ 必然全表扫。

### 5. 补「库 → 条目」反向查询与索引 —— 但要正视它救不了 P5

`ItemLibraryAttribution` 当前**只有条目 → 库方向**的查询，无反向查询、`library_id` 无索引，
且已声明的 `selectLibraryIdByItemIds` 在 Kotlin 侧**零调用点**。补上是索引工作，不是建模工作。

**但必须写明**：这张表**结构性不完整**，补了反向查询也不能支撑 P5 的成员关系派生——
写入只有两条路径，一条只写 `MediaType.Series` 且只写用户打开过的库
（`LibraryBrowserStateHolder.kt:272-278`），一条是按需单条回填。
电影、集、季、合集从不写入；无回填任务、无完整性不变量。
（另一份候选 `CachedMediaItem.library_id` 语义就是错的——其来源 `parentId` 是**直接父级**，
集的 `parentId` 是季 id。详见提案 P5 一节。）

⇒ 本项的价值是消除一处结构缺口，**不是为 P5 铺路**。

### 6. 顺带修 `reprojectMediaRoot` 的 N+1

单次调用发 **4 条** SQL：两次 `selectByMediaIds(..., listOf(单个id))`（把批量查询当单条用）、
一次 `insertOrIgnore`、一次 `updateProjected`（**每次重投影都写两遍同一行**，
因为用的是「没有 ON CONFLICT 的 upsert」惯用法）。

驱动它的循环是 `(previousMediaIds + mediaIds).distinct().forEach { ... }`（`:1468`），
整页换新时是 **2N** 次重投影 ⇒ **最多 8N 条语句**。
加上每条目的其它写入，一次 N 条目的列表刷新约 **8–12 条语句/条目**。

## 明确不做的事

- **不分库**（决策 1）。
- **不加容量/时间阈值、不加 `last_accessed_at`、不设淘汰策略**（决策 12）。
- **不写数据搬运逻辑**——本次允许 DROP 缓存表（决策 13）。
  **v1.1 更正**：此处原写「这个窗口 P4 之后关闭」，见 §2 的收窄——**永久关闭的对象是队列表，不是缓存表**。
- **不预先在 ADR 里定索引清单**——依据由 `EXPLAIN QUERY PLAN` 给出（决策 14）。
- **不把用户导入内容纳入清除动作**（§3.1(b)）——弹幕字体与图标包只统计，不随「清除缓存」删除。
- **不在 P3 扩展 `CacheCleaner` 的清除覆盖**（§3.1(b)）——P3 的义务止于统计。
- **不删 `CachedMediaItem` 的 legacy 用户态列**（仍是 `CacheMappers` 的回退路径，清理归 P7）。

## 硬边界（须写入 `.trellis/spec/backend/database-guidelines.md`）

该 spec 当前**全文为空模板**（52 行、5 个章节正文全是 `(To be filled by the team)`）。

> **【v1.1 明确时机】** 提案 v3.7 把「填写该 spec」排在 P7。**该排期是错的**：
> 下面第 1 条是「队列表禁止 `DROP`」，它必须在 **P4 建表之前**存在——建完表再写规范等于没写。
> ⇒ **第 2、3 条随本 ADR（P3）落地时写入；第 1 条随 ADR-0068（P4）建表时追加。**
> `.trellis/` 按 AGENTS.md 只存在于 dev 工作树 `D:\code\Yanamix`，实际修改须在该处执行。

本 ADR 落地时须至少写入：

1. **从 P4 建立队列表那一刻起，队列表禁止 `DROP`、禁止进入按表清除、禁止进入引用回收。**
2. 新增表必须同时登记进 `SqlCacheLifecycle` 的三处清单（或明确记录为何排除）。
3. schema 变更一律走 `.sqm`，不得再手写 `ALTER`。

## 影响

| 文件 | 改动 |
|---|---|
| `shared/data/build.gradle.kts` | `sqldelight { }` 补 4 项配置 |
| `shared/data/src/commonMain/sqldelight/**/*.sq` | 3 条媒体行 GC 查询增加 `protectedMediaIds` 版本；详情 scope 查询；`CachedMediaUserState` 加列；`ItemLibraryAttribution` 加反向查询；新增索引 |
| 新增 `.sqm` | 首个迁移（允许 DROP + CREATE） |
| `shared/data/.../cache/CacheSchemaMaintenance.kt` | **整个退役**（559 行） |
| `shared/data/.../cache/CacheDriverFactory.kt`（3 处） | 目录来源改持久目录 |
| `shared/platform/api/.../AppDirectories.kt` + 两个平台绑定 | 新增一项 |
| `shared/data/.../media/CachingMediaRepository.kt` | `reprojectMediaRoot` N+1 |
| 缓存大小显示 | 修系统性低估（§3 的连带必修项）；路径跟随库位置；统计与清除拆两栏（§3.1） |
| `.trellis/spec/backend/database-guidelines.md` | 写入本 ADR 硬边界第 2、3 条（第 1 条由 P4 追加） |

**行为变化**：实体行在掉出所有列表快照后**仍然存活**（与今天相反）；
本次升级会清空全部缓存一次（DROP + CREATE），用户表现为首次进入各页面回源。

## 验证（2026-08-31 已执行）

- **详情根与相反行为**：`detailSnapshotReferencesProtectNestedMediaRowsFromGc`、
  `detailSnapshotRootsSurviveOlderFamilyRetirementWhileUnprotectedRowsAreCollected` 通过；临时把
  `protectedMediaIds` 置空后前者按预期失败，恢复后通过。
- **迁移是真门**：无 `.db` baseline 时任务固定失败；临时从迁移删掉
  `unplayed_item_count` 时 schema diff 失败；恢复后
  `:shared:data:verifyCommonMainYanamixCacheMigration` 与聚合 `verifySqlDelightMigration`
  均实际执行并通过。`DesktopCacheMigrationTest` 在 v1 baseline 中先插入真实行，再证明 v2
  `DROP + CREATE` 后缓存清空、`user_version=2`、14 张表与新列完整。
- **查询计划**：`CacheQueryPlanTest` 用 `EXPLAIN QUERY PLAN` 断言关键 scope GC、family retirement
  与 library 反向查询均为 `SEARCH`、无目标表 `SCAN`。
- **持久目录**：`:shared:platform:android:testAndroidHostTest` 与
  `DesktopAppFileSystemTest` 实际执行并通过，分别钉住 `filesDir/database` 与 config database 目录。
- **重投影语句数**：20 条目刷新只产生 1 次 contribution 批量读、1 次 user-state 批量读和
  20 次 canonical 单写，投影相关语句数为 `N + 2`；旧 `UPDATE CachedMediaItem SET` 双写被测试禁止。
- **缓存大小**：`CacheDiskUsageTest`、`CacheLifecycleTest`、`SettingsStateHolderTest`、
  `SettingsScreenDesktopTest.cacheDialogSeparatesClearableStorageFromUserContent` 与
  `ServerCardDetailsCacheStoreImplTest` 通过。临时把 SQL 目录改回 cache 目录后路径测试按预期失败，
  恢复后通过；用户内容测量在 `clearAll()` 前后保持不变。
- **编译**：`:shared:data:compileAndroidMain` 通过；`verifySqlDelightMigration` 与测试均使用
  `--rerun-tasks --no-build-cache`，未采用跨 worktree `FROM-CACHE` 结果。
- **全量 Desktop 基线**：200 classes / 1503 tests / 7 failures / 0 errors / 0 skipped。
  7 个失败与提案 G2 完全一致（app-shell 1、settings 2、ui-foundation 4），P3 未新增失败。

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-30 | v1.0 | 建立决策：单库迁持久目录；切换 `.sqm` 原生迁移并退役 559 行手写维护；放宽引用回收根（不加阈值）；索引依据由 `EXPLAIN QUERY PLAN` 给出；补库→条目反向查询但写明其救不了 P5；一并提供 `unplayed_item_count` 列 | 见提案 v3.4 §P3。v1.0 的「分库」与「重建实体生命周期 + 淘汰策略」两条主张已在 2026-08-30 评审中被推翻；`verifySqlDelightMigration` 无基线、DDL 双份拷贝、GC 根不含详情三条为定向复核新发现 |
| 2026-08-30 | v1.1 | **§2 收窄**：「P4 之后 `DROP` 窗口永久关闭」改为「**队列表**禁止 `DROP`；缓存表可重建不设期限」。**新增 §3.1**：缓存大小显示拆成「路径跟随库位置」与「统计/清除分离」两件事，并记录「统计计入、清除不删」的用户裁定与两栏模型。**硬边界明确时机**：第 2、3 条随 P3 写入，第 1 条随 P4 追加。验证新增「SQL 栏在库迁走后不为 0」的红检验 | 质询 P7 时查出三处：（a）P7 要用真 `.sqm` 删 legacy 列，而 v1.0 的「窗口永久关闭」把它堵死了——但堵错了对象，不可重建的是队列表而非缓存表；（b）`App.kt:905-913` 硬编码 `$cacheDir/yanamix_cache.db` + `?: 0L` ⇒ 本 ADR 决策 1 生效后该栏**恒为 0**，属本 ADR 自己打坏的东西，不是顺手修；（c）`CacheCleaner` 的 `measure()` 与 `clearAll()` 共用组件清单 ⇒「把字体/图标包纳入覆盖」会连带删除用户导入内容 |
| 2026-08-31 | v1.2 | 标记 P3 已实施；按 SQLDelight 2.0.2 实际 DSL 将 `schemaVersion` 更正为 `schemaOutputDirectory` + 编号迁移推导版本；按 Android API 24 无 JSON1 的约束，将详情根落地方式记录为 Kotlin 解码当前 payload + 参数化保护集合；更正实际直接依赖查询快照的 3 条媒体行 GC 查询；写入红检验、真迁移门、查询计划、双平台路径、N+1 与全量基线结果 | 实施阶段验证了两项原计划无法逐字落地：插件没有 `schemaVersion` DSL，API 24 SQLite 不能依赖 `json_each`。两项都只改变实现手段，不改变已接受的迁移与根集合契约 |
| 2026-09-01 | v1.3 | 补记详情保护根的实际成本：每次成功列表写入都由 Kotlin 解码当前 scope 的全部有效详情 payload，成本随缓存详情数量线性增长；P5 成员关系表可使保护根回到 SQL | P2c 收尾复核确认 §3 原始 `AND NOT EXISTS` 草图无法读取 JSON 内 id。P3 的实现选择是必要手段，不是捷径，但 ADR 此前只记录平台约束、未记录运行时代价 |
