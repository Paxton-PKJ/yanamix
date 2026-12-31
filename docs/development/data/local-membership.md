# SQL 缓存、成员候选与本地意图

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["data/storage","data/membership"],"sources":["docs/history/legacy/adr/0067-storage-foundation-persistent-migrations-gc-roots.md","docs/history/legacy/adr/0068-local-first-write-queue-and-overlay.md","docs/history/legacy/adr/0069-list-membership-local-derivation.md","docs/history/legacy/fix-reports/cache-commit-timing.md","docs/history/legacy/fix-reports/shared-scope-media-gc.md","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/SharedScopeMediaGc.kt","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/DataModule.kt","docs/fix-reports/stage-8-library-browser-cache-schema.md","docs/adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md"]} -->

## 当前依据与历史边界

2026-12-29 的[独立清理记录（归档索引）](../../history/archive.md#source-8104787a8363448885d825de1b14681b134441d2)补充了下文旧仓储的处理结果。已核实真实装配使用 `CachingMediaRepository` 后，移除没有生产消费者的 `RealMediaRepository` 及其专属测试。此前 P7 与启动优化均未删除它，历史范围保持原记载。其他清除覆盖和诊断设备不在本项改动内。

由旧 `.trellis/spec/backend/database-guidelines.md` 提取，按 [ADR-0069](../../history/legacy/adr/0069-list-membership-local-derivation.md) §4.10/v1.37 和当前 SQL 校准。原件及旧 P5h/增量同步实验保持不变；本文不声称重新执行了其中的业务测试。

“成员表去库”指移除 `library_id` 维度，不是删除整张表。当前 [成员表](../../../shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/CachedMediaLibraryMembership.sq) 主键为 `(server_id,user_id,media_id)`，另有 `local_intent`；[水位表](../../../shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/CachedMediaSyncWatermark.sq) 保留单列 `watermark_epoch_ms`。

## SQL 与迁移

- 单一 YanamixCache 同时容纳可重建缓存与不可重建队列；同库 JOIN/事务是保留单库的理由，不按“缓存”文件名推导整库可删除。DataModule 将 AppDirectories.database 交给 driver；Android 是 filesDir/database，Desktop 是 configDirectory/database，不是 OS cache 目录。
- schema 变化走版本化 `.sqm` 和已提交 baseline 的 `verifySqlDelightMigration`；不在启动时探列、手写 ALTER 或 CREATE IF NOT EXISTS 维护 schema。
- 新缓存表必须登记 server/user/all 三条生命周期，排除项须有理由和测试。`PendingOperation` 是不可重建用户意图，禁止 DROP、缓存清理和引用回收；删除服务器由专属生命周期处理队列，登出保留。
- Pending/InFlight 操作和成员候选均参与媒体 GC 保护。不能只保护 `local_intent=1` 而漏掉远端成员；无界所有权用相关 SQL/索引，不展开成无限 IN 参数。
- payload 版本同时影响读命中与 GC 根时，两条路径一起验证；旧版本 fixture 不再保护是版本契约，不直接判为 GC 错误。
- SQLite 参数数量测试读取实际连接的 `MAX_VARIABLE_NUMBER` 并验证边界；测试规模不是产品上限。
- Repository 构造与属性初始化不得执行 SQL；就绪范围懒加载置于 storageContext/错误边界，区分未加载和已加载空集合。memo 初始化与提交发布共享互斥；volatile 不提供读改写原子性。
- 内容与 freshness 来自同一订阅查询；不每次发射后点查 metadata。详情主 blob + 有效用户态批量读沿用两 SQL 契约，不为统一形状新增 metadata 查询。
- 主行载荷提供后续 ID 时，用 outer Flow → decode → flatMapLatest inner，取消旧 inner，对去重 ID 批量查询。
- 共享表 invalidation 会唤醒无关身份；对完整 Resource 去重，不因此抹去 lastFailure。
- 刷新提交确认不等待“缓存反序列化值等于 datasource 原值”；排序/去重/投影允许不同。读取已提交快照或使用明确 commit token，测试覆盖表示差异。
- CacheOnly 的初始 Miss/NotFound 只描述当时快照，同订阅后来 Hit 必须恢复；不得永久粘住失败。

### 存储基础的版本与成本边界

依据 [ADR-0067](../../history/legacy/adr/0067-storage-foundation-persistent-migrations-gc-roots.md)及 [P3 报告（归档索引）](../../history/archive.md#source-77a70bfaaaa8f976585018ded10e6571c400f2c7)，在 `9c07e4d7` 定向核对双平台 driver、目录装配、SQLDelight 配置及仓储对应方法。这里描述既有实现，不执行迁库、清库或性能实验。

- SQLDelight 配置 schemaOutputDirectory、migrationOutputDirectory、deriveSchemaFromMigrations=false、verifyMigrations=true；版本由编号迁移推导，不恢复不存在的 schemaVersion DSL。Desktop 新库创建/已有库迁移与 user_version 写入在事务中，legacy user_version=0 解释为 v1；高于支持版本显式拒绝，不删库降级。当前生产工厂已使用 SerializedWriteSqliteDriver/WAL 锚连接，不把 P3 当时 JDBC 说明当成全部现行驱动契约。
- P3 的 1.sqm 清空重建发生在尚无不可重建队列的历史前提下。缓存表可在有依据的版本迁移中重建，队列表不能借此 DROP；不能把历史“回退提交后重建缓存”解释成当前用户数据库的通用回滚手段。旧 CacheSchemaMaintenance/幂等探列已退役。
- 详情保护根仍按当前 scope 解码当前版本的详情 payload，取自身、series、seasons、episodes ID；这不等于所有 blob 都是根。payload 版本不匹配直接跳过，当前版本解码/格式错误才记录警告并跳过，不伪造根。P3 报告把“旧版本或损坏均警告”合写得过宽，原文保留。详情、轨道、人物 blob 自身不因列表引用消失而被媒体 GC 删除，显式 scope 清除仍包含它们。
- 详情解码成本仍随该 scope 的有效详情载荷规模增长；后续共享 TEMP 根没有消除这项前置成本。不恢复“只认查询结果”的旧 GC，也不把旧设计列举的轨道、人物和归属表一概宣称为已实现的媒体保护根；当前根集合见本文“共享保护根与事务通知”。
- reprojectMediaRoots 对去重候选批量读 contribution/user-state，再对有 title/type 的根单写；缺失必要资料的候选另行删除。P3 的 N+2 是特定有效根样本的投影语句数，不是一次刷新全链路的查询上限；P7 后投影不再写 legacy 用户态列。
- 索引以实际查询的 EXPLAIN QUERY PLAN 和目标表断言为依据；不能把旧测试中的 SQL 草图当作当前 SharedScopeMediaGc 的生产查询，也不把“关键查询无 SCAN”扩成整个数据库禁止任何 SCAN。ItemLibraryAttribution 的反向索引只解决访问路径，不证明归属记录完整或能够派生完整库成员。

### CachedGenre旧补表报告的当前归属

2026-10-03在`ae7c9001`全文审定[类型缓存schema报告](../../fix-reports/stage-8-library-browser-cache-schema.md)，核CachedGenre.sq、1.sqm相关段与双平台工厂。旧ensureGenreCacheTable/CREATE TABLE IF NOT EXISTS是当时additive修复路径，已经由上述正式迁移制度替代，不恢复启动手写补表或“只编译就证明旧库可升级”的结论。

当前CachedGenre具有cache_key/server_id/user_id/library_id/genre_id复合身份及name/cached_at，查询按完整scope/key并由metadata LEFT JOIN表达合法空快照；不能按旧五列模型推导用户隔离。Desktop生产工厂读user_version，新库create、旧库migrate及版本写入在事务内，legacy0解释为1、超前版本拒绝；Android由AndroidSqliteDriver消费Schema。DDL存在、参数绑定、真实升级与失败保数是不同证明，不把本批静态阅读称为迁移运行通过。

页面调查的详情/轨道/人物blob“自身不随列表引用回收”与当前详情payload解码为媒体保护根是两个层次，仍按本节现行根集合和显式清除规则，不扩大成所有blob均参与或均不参与GC；登出保留与删除服务器也不混同。本批不打开数据库、不迁库或清库。

### P7 清理后的迁移与快照完整性

依据 [P7 报告（归档索引）](../../history/archive.md#source-8d56849c00ac35cb90fdd34fddc5eebca21e095b)、[过渡清理决定](../../history/legacy/adr/0070-transitional-cleanup-scope-and-exit-criteria.md)，在 `50dfa683` 核对 8/9.sqm、CacheMappers、readCachedItems 与 DesktopCacheMigrationTest：

- 8.sqm 将 22 个结构列 INSERT SELECT 到新表，删五个 legacy 用户态列，不把旧用户态搬进独立权威表，不清 CachedQueryResult。旧“不搬数据/升级清空一次”已被 ADR v1.8 收窄；这不是允许清队列或保证所有异常升级都无可见变化。
- 快照点名的去重 ID 数与媒体行数不同即 Corrupt，不能过滤缺行后返回短列表。初始 CacheOnly 非 Hit 映射 NotFound、零网络；已命中过的存活订阅随后 Corrupt+Idle 可发 Validation(reason)。Default 可按正常刷新流程重建，不承诺网络失败时也必然自愈，更不要求清整表。
- 9.sqm 只搬 metadata 水位，不以 COALESCE 接纳仅 user 有值的 scope；保留 last_refresh，按两种旧基线后缀删除 CacheMetadata，保留无后缀 membership 活键。水位是就绪标记，不恢复增量游标。
- 迁移保数按实际断言说明：现有 migrationEight 检查五列消失、快照 JOIN、行数和选定结构字段，并非逐列比较全部 22 个值；migrationNine 的 A 行实际为 metadata=1000/user=900，B 行才是 metadata=NULL/user=950，不能沿报告称 A 为“仅 metadata”。SQL 搬运、测试覆盖和历史 canary 是三层证据。
- Git revert 源码不等于降级已升级的磁盘库。P7.3 的“整体 revert 即回 schema 8”只能说明源码版本回退；Desktop 初始化拒绝高于支持版本的数据库，不提供逆向迁移，不以删库或修改 user_version 代替恢复方案。

2026-10-26 本分支的快照读取复用 `selectReactiveSnapshotByKey` 已有条目 JOIN，返回条目全部22列并沿原映射校验，不再随后单独 `selectByIds`。正常非空媒体列表投影由4条SELECT变为3条（快照/条目、当前来源图片、有效用户态）；缺metadata/空成员或缺行提前结束的路径不套用这个数量，会话、就绪和刷新等外层读取也不在其中。分组内条目值由同scope/media主键唯一确定，来源图片和Pending覆盖仍独立读取；不按刷新时间/成员引用过滤通知，不改变短连接关闭规则。该形态与全字段/NULL、缺行和持续更新回归见[实施记录（归档索引）](../../history/archive.md#source-a9a1aecb262b9e493a623bf29a63870e96a68b3a)，不以查询数下降宣称启动卡顿已解决。

P7 删除的是列明的过渡接口和 StorageDispatcherExperiment；PageTransitionFrameProbe、其他实验装置、RealMediaRepository 与清除覆盖欠账不能借“清理完成”顺手删除。（2026-10-30 用户明确要求后，`PageTransitionFrameProbe` 与 `ui/foundation/experiment` 下三个实验装置已在 `fix/library-startup-jank` 删除，见[第二批 work（归档索引）](../../history/archive.md#source-10636908e8883dfcb15a653027e4c98ab09b9163)“收尾”；RealMediaRepository 与清除覆盖欠账不在其列。）生产仓储 storageContext 固定 Dispatchers.IO，不等于启动建库/迁移已离开 UI 线程。历史 schema 10 也不是当前版本：后续 10.sqm 已将 schema 推进到 11。

### 磁盘占用与清除范围

当前 CacheDiskUsage 从同一 database 目录测量主库、WAL、SHM 文件；CacheCleaner 的 clearable 栏包括 SQL、图片磁盘、播放器磁盘、ServerCardDetails，userContent 栏包括弹幕字体和图标包。字体/图标包只统计，不随清缓存删除。

当前 clearAll 实际只调用 SQL 按表清除、图片内存/磁盘与失败状态清除，不清播放器磁盘或 ServerCardDetails；统计纳入不代表清除已接入。普通组件失败被收集并最终抛出 CacheClearException，取消原样传播；这些组件不是一个跨层原子事务，失败不表示先前清除被回滚。SQL 数字含同库队列及文件分配/WAL 开销，不等于可丢弃缓存行占用，也不承诺 DELETE 后文件立即缩小；currentClearActionBytes 不能当作实际可释放空间。本批只明确口径，不改统计/UI 或新增清除动作。

### 批量摘要的成本与等价性范围

依据 [P5n .2f（归档索引）](../../history/archive.md#source-f36fcc96287ea79bbdbe3d032a88aa10ab89d8fa)，在 `55913c1e` 全文核对 CachedMediaSummary 并定向读取 readDerivedItems：摘要入口先按请求ID去重，每个ID返回 Hit/Miss/Corrupt，再按 MediaSummaryBatchSize 分批查媒体行、所有来源图片和有效用户态。U为去重ID数时，正常完成的摘要读取是 `3 × ceil(U/900)` 条查询，空输入零查询；外层水位/成员查询、详情解码与WatchHistory上下文不在此公式内。单条读遇缺媒体行会提前返回，不能把批量缺行的执行次数也说成逐条完全相同。

900是已有SQLite宿主参数兼容批量常量，不是可接纳条目上限。图片在既有codec中整组选源一次，不改成按cacheKey过滤；成员消费按原ID顺序取首个返回的损坏/缺行结果。WatchHistory先解码相关Series，再对用户态ID并集分批读取；不宣称不同阶段的多重损坏/SQL异常顺序已由混合正常fixture全面证明等价。

旧合成基准的 `3N+3`、20,000条/72语句、550ms属于相应版本和数据形态；`3 × ceil(U/900)` 是阶梯关系，不是任意样本都与一条直线零误差，固定批量下也不能称复杂度不随N增长。现有基准未启用时打印SKIPPED后返回，JUnit通过不表示运行过大样本；P7已移除Browse库收窄对照，现有库限定读按快照契约解释。本批不运行基准或更改常量、阈值和测试。

### 仓储读写路径的 IN 列表分批与快照的队列依赖

依据[数据写回与缓存一致性修复记录（归档索引）](../../history/archive.md#source-ba96d1082f6a8d6d3a1de94db41bec7a0535ca19)第 5、6 项（2026-11-04，未提交）：

- 随数据规模增长的 id 列表（快照条目、详情的集、人物作品、退休候选）在 `CachingMediaRepository` 与 `MediaMembershipStore` 中一律经 `MediaIdBatches.kt` 或 `readEffectiveUserStates` 按 `MediaSummaryBatchSize` 分批。不超过一批时仍是原来那一条语句或那一个监听；超过一批的订阅以 `combine` 合并多个监听。
- 保护集不作为 `NOT IN` 参数列表发出：版本退休先取退休来源的候选 id，在 Kotlin 侧减去详情根，再分批删除差集；成员保护仍由 SQL 内的 `NOT EXISTS` 承担。
- 回归测试按绑定参数数（≤ 999）与批数断言，桌面 sqlite-jdbc 复现不了旧上限下的执行失败，Android API ≤ 30 上未做真机验证。
- 浏览快照订阅额外依赖 `PendingOperation` 表（只登记依赖，不执行该查询），只入队的离线收藏/已看也会让列表重发。每个快照上游因此有两个生成查询监听；队列状态变化会让活跃快照重读一次，成本未测量。

## 桌面写队列、WAL与关闭边界

依据 [数据库并发报告（归档索引）](../../history/archive.md#source-945d6e339810991398b8d2adfca5c7337ee14f43)、[驱动决定](../../history/legacy/adr/0073-desktop-sqlite-serialized-write-driver.md)决策§1–§9、[WAL决定](../../history/legacy/adr/0074-desktop-cache-wal-anchor.md)决策与运维节，在 `3c5a8541` 核对生产工厂与驱动相关实现：

- 同一文件、同一driver实例内，最外层事务在BEGIN IMMEDIATE之前取得ReentrantLock(true)，事务外execute共用该锁；executeQuery不取写锁，嵌套事务复用外层连接。它是线程阻塞锁，不是协程挂起锁；公平配置不提供耗时上界、点击顺序或跨driver/进程协调。未来写入若通过executeQuery/RETURNING，须重新核对覆盖。
- 业务连接按线程持有，最外层事务与事务外语句结束后尝试关闭并移除引用；锚连接独立且闲置，不给业务查询使用。当前已有TEMP根，不能沿用DB.1当时“无TEMP/连接级PRAGMA”的环境描述；TEMP必须完全落在同一拥有者事务的同一连接内。
- BEGIN/COMMIT失败路径保留原SQL错误，清理错误作为附加信息；COMMIT已成功而关闭失败则记录资源清理失败，不再回滚或误报未提交。引用移除不等于底层资源确认释放，提交后listener也可能抛错，调用失败不证明数据未提交。显式SQLDelight rollback的正常返回同样不表示提交成功。
- 工厂在打开锚连接前判断库是否存在；请求WAL、读回模式、完成并关闭锚读取之后才报告就绪。持久回滚模式delete/truncate/persist显式记Error后继续，off/memory/未知值则失败；不能把初始化异常自动转成回退。模式可能已持久化，构造失败不保证恢复旧模式。
- 既有journal_size_limit=512KiB约束满足回填/读者释放/重置条件后的保留空间，不是WAL实时上限，也不是桌面最优值证明。WAL不让多个写者并行，不消除外部争用、磁盘满或I/O错误。禁用walAnchor或close不将已有WAL库改回DELETE。
- close只处理锚连接；调用者须先停止在途读写，它不自动取消/排空业务。失败保存并重报同一异常，不隐式重试；成功后再次使用driver仍走短连接，但失去锚连接保证。当前未据此建立应用统一shutdown顺序；建库、迁移与锚初始化仍在工厂调用线程。

观测故障的保证不能跨层套用：CT参与/业务锁包装有窄保护块，驱动的nanoTime与logger调用未采用同一保护。当前驱动释放前取时位于unlock之前、取锁后还有取时；不能凭DB失败矩阵宣称任意观测异常都不会影响解锁或原异常。本批仅记录静态风险，未注入复现或修改驱动。

备份须在全部访问停止后保存主库及仍存在的WAL，或使用一致的SQLite备份机制；SHM可重建不等于WAL可丢。静止文件快照重开不是活动文件顺序复制、真实崩溃或断电恢复的证明；不为取证擅改模式或单删WAL。

### 贡献索引与共享根的验证分工

依据 [贡献索引（归档索引）](../../history/archive.md#source-2cb8dd24bc897df9e1a6412fdcad5cc38461393c)和 [共享根组件及接入](../../history/legacy/fix-reports/shared-scope-media-gc.md)：10.sqm只增加commit_id单列非唯一非partial索引，不改全局GC的NOT IN/DISTINCT、取号或调用频率。覆盖索引仍是SCAN，排序由ORDER BY保证；当前计划测试比较索引是否参与，七条语义测试只在有索引档运行，不冒充双倍语义矩阵。

迁移保数、索引计划、运行后quick_check和性能样本是不同证据。CT.3b.1比较两scope的相关表全列状态及sqlite_sequence，先比迁移后再取新号、另存重开期望；这不等于所有真实升级都已逐行核验，也不包含DDL失败注入。恢复旧副本会丢升级后写入，不能手删索引/改低user_version伪造回退。

CT.5c未启用→CT.5d共用DI driver并接入是后续链，报告页首与组件旧KDoc“不接入”只属旧时点。现行共享根契约沿本文既有章节；CT.5b连接测试、CT.5c组件测试与CT.5d装配测试各自独立，Windows接入不证明Android运行或生产净收益。NOTIFY_ID的旧无冲突扫描不是永久无碰撞保证，新增相关查询仍需核对。

## 媒体资料的来源与投影

依据 [ADR-0061](../../adr/0061-cache-media-aggregate-ownership.md)及缓存优化任务，在 `d6a16d29` 定向核对 writeCachedItems、reprojectMediaRoots、contribution SQL 和 CachedMediaSummary：

- 查询快照保存 membership 与 position，不拥有跨查询的完整媒体资料。contribution 按 server/user/media/source_key 保存来源，canonical 根从仍存活贡献物化；SQL 按 commit_id DESC、source_key DESC 排序，普通来源逐字段取首个非空值，缺口才使用 WatchHistory。commit 序号不是请求开始时间或静态端点 rank。
- 同来源写入是 INSERT OR REPLACE，不保留该 contribution 的历史版本。旧“缺失字段不得清空已有资料”是合并目标，不能外推为任意重复稀疏响应都保留旧值：若唯一普通来源的新响应缺字段，旧值已随本行替换消失，只能从其它存活来源回补。保留该目标/实现差异，未运行复现或修改写法。
- 普通资料与用户态有不同时间语义：旧响应仍可能更新 contribution，但确认用户态按响应到达时间保护，并叠加 Pending/InFlight 有效意图。旧提交说明“非 Favorites 的 false 不覆盖 true”不再是当前规则；有依据的当前服务端收藏值可更新确认层，不恢复 legacy 收藏列/hint 回退。
- 完整快照替换仅撤销该 source 的遗漏贡献，并遵守现有详情/本机成员保护；不把空列表当作清除所有来源。后续 replaceSnapshot=false 的物化入口仍存在，不能为了复刻旧阶段恢复已退役的增量同步任务。
- Latest 的旧读入口和 enum 已退役，存量 source_kind=Latest 仍按普通贡献字符串处理，不需要为历史行复活 endpoint。canonical 单写已由 P3 批量投影取代早期 INSERT OR IGNORE + UPDATE 双写。

媒体图片的整组选择归[图片规范](../ui/image-loading.md)，固有轨道与协商数据分工归[播放契约](../../architecture/playback.md)。媒体根的字段投影、图片整组选择、轨道文件去重是三种不同规则，不共享一个“最新来源胜出”的笼统算法。

## 用户态权威与详情结构

承接 [P1 用户态决定](../../history/legacy/adr/0065-user-state-single-local-authority.md)及后续 P4/P7 修订；在 `a19b6c9a` 定向核对详情/人物 payload、仓储读路径和 effective 用户态查询，不把 P1 时点的 legacy 回退与同步写入当作当前规则。

- `CachedMediaUserState` 保存确认层；Pending/InFlight 意图参与 effective 投影，Failed 不参与。详情根/季/集与人物作品 blob 只保留结构，不把收藏、观看、进度或季用户计数重新序列化为第二份用户态。
- 有效详情 blob 命中后，从 payload 收集去重 media ID，一次批量读取 effective 用户态并在 data 层拼装；人物作品同样按所属用户态组装，不让 feature 自行合并两份真相。既有详情“两条 SQL”针对 blob + 批量读取，不是所有路径、每次订阅重建或所有接口的全局查询上限。
- 当前媒体详情/人物详情 payload 版本分别为 3/2；版本不匹配是 Miss，不是 Corrupt。版本匹配但无法解码或缺少必要权威用户态才按相应损坏路径处理；不通过默认 false、清库或预热掩盖缺失。
- P7 已删除 CachedMediaItem 的 legacy 用户态列；不能恢复 P1 当时的“双 NULL 才判损坏”或用 contribution hint 替代当前确认层。独立权威收藏值缺失不能伪装为未收藏；无观看记录与明确 Unwatched 保持不同语义。
- 同事务写入与来源合并遵守现行响应时间/会话保护，不照 P1 旧代码样例重新建立服务器同步写入口。季计数在完整、唯一且状态齐全的集上下文中可本地派生，不能沿用旧“始终只由服务器决定”的阶段范围。

### 收藏字段存在性：样本、映射与本地权威分层

依据 [P2 原因分类（归档索引）](../../history/archive.md#source-6c40552f0b150b207d40f2c1bee028b16dd8e2ee)和 [IsFavorite 裁定（归档索引）](../../history/archive.md#source-a683680ba111cb366129ef9c467d399e33727c5a)，2026-10-03 在 `be7bb840` 核对 DTO/mapper、fixture断言，并只解析三份已入库响应的字段类型与数量：共22项均有Boolean IsFavorite（1 true、21 false）；浏览页20项、TotalRecordCount为30，不能称完整30项或全部端点实测。

`EnableUserData=true`、UserData对象存在、IsFavorite键存在是三个不同命题。当前DTO仍是Boolean?，MediaItem映射仍用 `userData?.isFavorite ?: false`；因此领域false本身已无法区分显式false与上游缺值。原分类报告从hint=0反推服务器必给false的论证不成立；后来22样本支持的是相应响应，不是所有版本/端点/条目的非空保证。保留历史允许按当时响应修正写入的裁定，但不据此扩大“任意响应都权威”的保证，也不在文档迁移中擅改领域签名或引入默认值。

P7以后缺权威用户态按独立表/effective投影解释，旧双NULL及把hint写回legacy列的自愈路径已退役。已核源码的映射信息损失作为边界保留；是否保留字段存在性需要另行业务裁决，不以本批修改规范偷偷修实现。手写fixture缺键只能证明替身覆盖该输入，官方客户端可空声明也不单独证明某次服务器实际省略；原报告历史SDK/实机版本差异和缺证过程均保留。

### 季计数与季观看状态不是同一个派生结果

依据 [季用户态决定](../../adr/0063-details-season-userdata-favorite-watched-and-unplayed-count.md)、[ADR-0069 §4.3](../../history/legacy/adr/0069-list-membership-local-derivation.md)，在 `e156acaa` 核对 CachedMediaDetailPayload 的 SeasonPayload.toDomain：

- 先要求季自身存在可还原的 effective 用户态；只有 seasonNumber、episodeCount 均已知，匹配该季号的集数量等于 episodeCount、ID 无重复且每集 watchedState 非空时，才从这些集统计未看数。该派生复用同次批量用户态，不额外查 SQL；资料不足时使用季用户态中的已有计数，不把缺失集视作未看或造零。
- 这段代码只派生 unplayedItemCount；SeasonSummary.watchedState 与 isFavorite 仍取季自身 effective 用户态。不能把“集全部已看/计数为零”写成季 watched 也必定变为 Watched。UI 另有本地季 override，显示边界见[请求归属](../ui/request-ownership.md)。
- 旧 ADR-0063 的 Season Played-only DTO 映射与 null/false 区分继续保留；“全部季用户态序列化进详情 blob”“计数永远来自服务器”“按钮等服务器重读”分别被 P1、P5 和本地队列策略替代。服务端级联是当时用户指定的产品契约，原研究未找到官方公开保证；本批未访问服务端验证，不把产品裁定写成官方协议事实。

## 共享保护根与事务通知

来源：[CT.5b 连接契约报告 §22](../../history/legacy/fix-reports/cache-commit-timing.md) 与 [CT.5c/d 组件及接入报告 §12–13](../../history/legacy/fix-reports/shared-scope-media-gc.md)。按 `88f305c3` 的 SharedScopeMediaGc、DataModule 和仓储接线静态核对；下列是既有实现约束，不是本次新增 GC 机制。

- `YanamixCache` 与 `SharedScopeMediaGc` 使用同一个 DI `SqlDriver` 实例；同一路径的两个 driver 不构成同一事务。仓储依赖必填、不可空，不在缺失时创建另一 driver 或静默改走旧 GC。
- TEMP 根的创建、填充、三表删除、正常 DROP 必须在已有的拥有者事务和同一连接内完成；组件不另开事务、线程切换或挂起点，不把 TEMP 加入持久 schema。SQL 使用 `identifier=null`，不缓存绑定到上一次 TEMP schema 的 statement。
- 数据库根包括当前 server/user 下的查询结果、所有成员候选和 Pending/InFlight 意图，再并入详情保护 ID；Failed 状态本身不产生保护根。重复详情 ID 用 `NOT EXISTS` 去重，不用通用 `OR IGNORE` 吞掉其他约束错误。
- body 异常或取消必须穿过外层事务；不在事务内部吞错继续提交，也不在 finally 的 DROP 中覆盖原错误。正常 DROP 失败同样使拥有者事务失败。
- 三张媒体表经 SQLDelight `notifyQueries` 登记真实表键，在最外层成功提交后通知；不直接 `driver.notifyListeners` 或另造 afterCommit 列表，删除零行也沿用生成查询的通知契约。嵌套/重复调用的合并通知及回滚不通知须保持。
- 组件只处理贡献、媒体条目、用户态三表。仓储随后做图片 GC，再由外层处理 commit GC；不能扩大到清除 PendingOperation。三删除子项在组件内计时，TEMP 准备/销毁归 `GcScopeTotal` 的 `gc_scope_other`，不重复包一层计时或借此改变调用频率。

当前装配已接入生产；组件 KDoc 仍写“不接入 DI”，这是 CT.5c 遗留文字，与 DataModule 的绑定及仓储调用不一致，本迁移只记录差异、不修改源码。CT.5d 历史证据只覆盖 Windows 指定契约；Android/其他平台运行、应用运行验收及净收益没有因此通过。报告 v2 撤回的 `SQLITE_LOCKED`/通知丢失“同源、结构性消除”结论不得恢复；CT.5a 离线回滚实验的 18%–30% 也不能换算成当前生产收益。

## 当前同步与对账

- 每台同步取 Resume 与收藏两份完整清单（各自分页）及必要剧集 Ids 批量补取；不恢复按库/全库枚举、metadata/user 增量轴或 Ancestors 风暴。
- 候选集不表示服务器完整媒体目录。列表来自服务端清单快照与本机操作叠加；带 libraryId 的收藏/继续观看使用对应快照，不按成员表派生库标签。
- 对账在提交事务内、成员替换前进行，范围是同步前成员集，包含此次清单移出的条目。
- 仅更新早于列表响应到达时刻的 committed 行；pending overlay 不动。无完整 watched 清单，不根据缺席推断 watched_status。
- 远端完整清单替换只删除 `local_intent=0` 行；本机声明保留，服务器在本批清单观察到该媒体时再释放。队列确认不等于成员所有权释放。
- 收藏键保留 libraryId 隔离，避免不同库快照碰撞。多端冲突沿用 ADR-0068 后同步者赢，不新建自动合并机制。
- 水位现在仅作为就绪标记，不驱动旧增量过滤；旧双列/两基线后缀/minDateLastSaved 结构已按 9.sqm 与 P7 清理。不从历史样例恢复。
- 同步先准备网络结果，再在正确 storageContext/互斥/事务内提交；不能在持锁提交内调用会再次拿锁的包装。取消或换会话不提交跨用户数据，原错误必须保留。

### 历史 G3 与现行补取链路的边界

依据 [G3 报告（归档索引）](../../history/archive.md#source-f609ecc22cb2b6295622d6f2b2db4ff904ed67ed)、[ADR-0069 §4.4/§4.8.5/§4.10](../../history/legacy/adr/0069-list-membership-local-derivation.md)，在 `e3e8c25e` 定向核对仓储同步/补取、MediaDatasource 默认方法、TracingMediaDatasource 与 Emby 装配：

- 当前先取 Resume、再取媒体收藏的完整分页清单，按 ref 合并候选；每页必须有 Date，列表取最早 Date、两列表取最早 Date，receivedAt 取两次取数完成时刻的最大值。列表去重不等于证明分页覆盖无重复；当前 fetchMembershipItems 不含 G2 测量脚本的逐 ID 重复拒绝，不能把脚本验证强度直接算到生产路径。
- 对清单中未命中可读详情的 Episode 调用 `details(session, List<MediaRef>)`，校验返回数量、完整 ref 集与 Episode 类型；仓储收到的不完整/重复/外来领域结果显式失败。Emby 实现先按 ID 关联原 DTO 再按请求映射，不能据仓储检查宣称原 HTTP 的重复/外来 DTO 全部被拒绝。随后只为所涉 Series 缺失的必要上下文调用单条详情；其判据是包含所需集、ID 唯一及已知季号/集数匹配，不证明服务器全库或未知总集数完整。
- 批量调用必须穿过实际装配的装饰器：接口默认批量方法会逐条调用单条方法，旧 G3 调用点存在曾不足以证明生产发 `Ids=`。当前 TracingMediaDatasource 已显式转发批量重载，Emby 实现使用批量端点，契约测试分别计数批量/单条委托并检查接口覆写；这些静态接线与测试断言不是本批实际网络验收。必要 Series 上下文仍可能产生单条请求，不能把整个同步称作始终一个 HTTP。
- 所有取数/补取完成后才进入成员提交，准备的详情行、摘要贡献、对账、成员替换与水位处于同一拥有者事务；复用详情行写体，不在持有写锁时再次调用加锁包装。失败不推进该次水位；旧 G3 的 metadata 独立提交、user 增量游标、升级基线标记与强制顶层全量已被后续替代，不为复刻旧用例恢复它们。既有会话/提交代际的静态风险仍按[请求专题](request-cache-lifecycle.md)解释，不外推任意交错已验证。

G1 的同源 effective 用户态、集候选和季计数分别遵守上文规则；生产 hook 的调用只是一层证据。旧 G1/G3 的失败、撤回与后续 G4 用户裁定均保留在报告，迁移不将其改写为本版本四项端到端全绿。

## 本机意图准入

- enqueue/coalesce 与成员准入在同一事务，失败一起回滚，提交后才发通知。准入不得自行另开提交。
- 本地有可读摘要即可准入，不要求顶层库归属，不恢复 MissingLibrary/CorruptSeriesContext/AmbiguousLibrary 分支。
- 若集摘要缺失，可从已缓存剧集详情中精确定位该集，经现有摘要写入路径形成一致的 item/contribution/image；收藏值使用已有 committed 用户态，不用详情缺省值回滚用户选择。
- 没有可用摘要/已缓存上下文时保留意图并记录明确跳过原因，不伪造实体，不发网络兜底请求。
- 本机声明不是队列状态或投影完整性的证据；显式清缓存可清成员和材料，但不清不可重建队列。
- 本机进度可以使条目进入继续观看，不要求先伪造 InProgress；缺少完整、唯一且状态已知的集清单时，不伪造季已看/未看计数。

### 准入、材料保留与旧 P5h 的替代范围

依据 [P5h 报告（归档索引）](../../history/archive.md#source-8850de29a945c4e3dd57cfbb58d784e3c070c093)及 [ADR-0069 §4.5/§4.10](../../history/legacy/adr/0069-list-membership-local-derivation.md)，在 `e156acaa` 核对 PendingOperationStore.enqueue、MediaMembershipStore、摘要物化方法和成员 SQL：

- 入队或合并后，在同一个 YanamixCache 事务内读取已包含新意图的摘要并准入；SQL 异常向外传播并回滚，不能当作 MissingSummary 跳过。缺失/不可读摘要属于准入结果，意图可以成功持久化；跳过日志登记在 afterCommit，队列唤醒/状态通知与调用方回调在成功提交后执行。收藏 StorageFailure 与已看 ExternalFailure 的既有映射不同，不借文档迁移统一错误类型。
- 只有摘要 Miss 才调用已注册的集摘要物化钩子，Corrupt 不走该路径。钩子精确匹配当前 scope 已缓存 Series 中的集 ID，使用已有结构与 committed 收藏值，经 writeCachedItems(replaceSnapshot=false) 写材料后准入；它在队列事务内执行，不经过仓储 cacheWriteMutex，不能声称新增了跨模块统一写锁。
- 物化当前会跳过版本不匹配、JSON 解码失败的详情，图片采用 mapNotNull；找不到可用上下文时返回 MissingSummary。该路径不能外推为“所有损坏详情都显式报 Corrupt”或“图片逐项保真已验证”。它扫描该 scope 的缓存详情，成本不是固定三条摘要查询；本批不新增回退、限制或修改现有处理。
- 旧 P5h 的四列成员主键、顶层库归属前置条件和永不交还本地所有权均有后续替代。当前三列主键与清单观察释放按本文“当前同步与对账”读取；释放 local_intent 不是立即删除该成员或确认所有本地意图已发送。
- F1(a) 的教训是无界本地成员集合不能全部展开为 SQL 参数；旧 250000/500000 是当时连接上限与测试规模，27 是该样本的参数数，不是产品上限。当前媒体 GC 保护所有成员，不能从旧 local_intent partial index 测试推导现行 GC 只保护本机行或仍必用该索引；媒体 GC 已由共享 TEMP 根承担。只有成员行存活也不足以保证摘要、贡献、图片和确认态可读。

P5h 旧任务中的分步停止、未勾选与已提交元数据同时保留；后续报告已记录 F1(b) 完成，不恢复旧待批准状态。反过来，该报告的阶段完成也不能代替当前业务或真机验收。

承接 [P5i（归档索引）](../../history/archive.md#source-74f95a6956685d7dd487ec761b71110858168bb1)、[P5j/P5k（归档索引）](../../history/archive.md#source-e5c976c620a0a43d2ec0f972e2bf997442153da2)、[P5m（归档索引）](../../history/archive.md#source-0e1a045a5054715928ba28ee9e67fc55c55ba763) 的现场教训：会话恢复/hook触发、成员同步成功、可读材料、本机准入、水位就绪和页面更新分别取证。P5i旧故障scope成员为零，P5m后来已有3条本机成员但无水位；不能沿用前次快照认定从未准入，也不能以成员非零宣布就绪。快照重算分支不是当时进程内Boolean观测。

P5j标题“死锁”指旧准入条件互相依赖，不是已证明的线程互锁；P5k方案A仅用父剧本地归属补救当时库前提。ADR-0069 §4.5/§4.10已移除该前提与groupByLibrary同步路径，不能为解释旧失败恢复MissingLibrary、父剧归属回退或自动Ancestors请求。异常日志只列第一条坏项也不代表总体只有一条；失败规模须独立计数。当前规则仍以上文可读摘要准入及两清单同步为准。

## Pending 合并与进度覆盖顺序

依据 [写队列决定](../../history/legacy/adr/0068-local-first-write-queue-and-overlay.md)与 P4e 来源，在 `a19b6c9a` 核对 PendingOperationStore.enqueue、PendingProgressPayload、effective SQL 与 mapper：

- 同 key 的 Pending 合并是一次新意图：在写互斥和同一事务内 DELETE+INSERT，取得新的 AUTOINCREMENT id；保留 created_at、attempt_count 以及 Blocked 原因。它与下节 Failed 手动重试“原 id 不搬尾”不同。
- InFlight 不被 Pending 合并覆盖，新意图可以形成后继；因此不能把旧“720 次合并深度 1”测试外推为整个队列或所有并发场景恒有一行。720 是测试样本数，不是条数/时长限制。
- 既有 InFlight 恢复链路发现同键 Pending 后继时使用 `deleteSuperseded`，只删除被取代的 InFlight；无后继时重置为 Pending。不能复用 `markSucceeded` 表达取代，也不能由“行被删除”推断远端已成功。
- `markRetry`/`markBlocked` 把 InFlight 改回 Pending 前同样在事务内检查同键 Pending 后继：有后继时删除被取代行（不违反 Pending 部分唯一索引），`markBlocked` 把 Blocked 原因写到后继上，`markRetry` 不转交退避。此前两者直接 UPDATE，请求在途期间再次点击时会稳定触发 `SQLITE_CONSTRAINT_UNIQUE`，Blocked 标记随后由恢复链路的取代丢失（2026-11-04 红绿见分支 2 work record）。
- 桶内重放按 id ASC，effective 意图按相应操作最新 id 决定；Progress 晚于 Watched 时使用结构化 payload 的三个播放值，显式 null 仍是该意图的值，不用 `?:` 回退确认层。Watched 更新时的清空语义与两方向优先级须保持。
- 全 null 的三个 Progress 播放值不构成有效进度；损坏/缺失 payload 须显式失败，不能默认成零进度。Progress 不自行伪造 watched_status，排队成功也不代表服务器确认成功。
- 保留 attempt_count 不等于冻结原 next-attempt 时间；当前合并建立新行，仅将 Blocked 原因/响应元数据按代码条件保留。不得据历史摘要额外承诺所有退避字段逐字继承。

`SetProgress` 除播放值外保留可空 `playSessionId` / `mediaSourceId` 及本机 `clientPlaybackSessionId`，取自生产者的原始报告。合并仍整体采用较新 payload，位置与关联 ID 同步替换；较新报告缺 ID 时不从旧 Pending 借用。旧 JSON 未包含这些字段时可继续读取为 null，不迁写或清除旧操作，也不承诺旧无身份操作在真实服务端一定成功。实现与跨层回归见 [Genshin 修复记录（归档索引）](../../history/archive.md#source-0cac496f9ac1b2ed3a39cd5b3ef1edc6008fce61)。

自 2026-12-30（[统一停止上报决定](../../adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md)）起，独立的 `PendingOperationKind.ReportStop`（`PendingStopPayload`）与 `SetProgress` 共同参与 `CachedMediaUserState.selectEffectiveByMediaIds` 有效进度投影与媒体 GC 保护，并遵循以下规则：

- **同会话清理与迟到抑制**：入队 `ReportStop` 时在同一事务内删除同 `clientPlaybackSessionId` 的 `Pending` `SetProgress`（不动 `InFlight` 及其他会话行）；同会话已存在活动 `ReportStop` 时，迟到的 `SetProgress` 在事务内直接抑制。
- **旧会话确认保护**：确认层按单调操作序号（`maxConfirmedPlaybackOrWatchedId`）及同桶是否存在更新的活动播放/已看意图拦截旧会话的迟到确认回写，支持主动回拉（seek-back）/重看/手动已看切换，不使用朴素 `max(position)`。
- **停止后对账而不伪造已看态**：`ReportStop` 远端成功后更新确认播放位置并安全发射 `DataChangeEvent.PlaybackProgressChanged` 触发订阅方按需向服务端对账，但绝不在本地伪造 `watched_status` 或 `unplayed_item_count`。

## Failed 意图的显式重试与丢弃

依据 [ADR-0068 的 P4f 决定](../../history/legacy/adr/0068-local-first-write-queue-and-overlay.md)，在 `b17c7d92` 定向核对 [PendingOperationStore](../../../shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/sync/PendingOperationStore.kt) 与 [队列 SQL](../../../shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/PendingOperation.sq)。这些是既有数据行为，不是本次新增队列策略。

- `retryFailed(id)` 只处理仍为 Failed 的目标行；在实例写互斥和 storageContext 中，将同键活动意图检查与状态修改放入同一事务。目标已不存在或已不是 Failed 时返回 NotFound，不创建替代行。
- 同 `coalesce_key` 存在其他 Pending/InFlight 时删除过时 Failed 行，返回 Superseded；否则原地 Failed→Pending，保留 id、created_at 和 attempt_count，清空 next_attempt、响应时刻与错误字段，不搬到队尾。不能把“重试”做成总是 INSERT，否则可能违反唯一约束或让旧意图覆盖现行意图。
- 只有 Requeued 才发既有 enqueue 唤醒；状态投影仍经订阅更新。立即具备发送资格不等于立即发 HTTP：离线门控和认证阻塞（按 server+user，见[按用户阻塞决定](../../adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md)）继续有效，重试按钮不会自行解除认证阻塞。
- `discardFailed(id)` 只删除显式选择且仍为 Failed 的行，不按桶/服务器批量丢弃。它与同步中心的 Pending 取消、Pending+Failed 清空不同；也不因删除失败行就释放成员所有权或伪造远端成功。
- Failed 不进入有效覆盖，读取回到确认层；详情红字/操作和同步中心的展示由各自 UI 订阅承担，不手动复制另一份确认值。队列互斥不是跨进程锁，本批不据静态阅读承诺任意并发调用安全。

旧 P4d 的阶段禁用项、旧 P4f 的全局提示形态及当时测试数量留在各自报告；当前 Blocked/页面内登录读[认证专题](../../architecture/server-authentication.md)，同步面板动作读[同步中心](../../architecture/sync-center.md)。本批未重跑这些业务测试。

## 就绪、清除与长期订阅

`SqlCacheLifecycle` 的 server/user/all 清除和 `observeReadGeneration`/`isCurrentReadGeneration` 共同决定读取代际；memo 只能在同代使用。清除与同步交错不能发布旧代就绪。清除失败保留原 rollback/storage 错误，后续重新读取真实持久状态。

长期订阅不能永远绑定建立时的 legacy/derived 来源；按就绪信号重新选择 SQL 源。就绪重选不同于清缓存触发的刷新意图，不应凭空增加网络。并发清除需保存各 scope 完成状态，不能仅保留最后一个事件。SQL 发射到 Resource 前检查代际，不能只依赖 flatMapLatest 已经切换。

### 清除代际、备忘录与就绪信号的分工

依据 [P5g 报告（归档索引）](../../history/archive.md#source-83e2e20cd5a16028deb359f78947bdadf395a725)、ADR-0069 §4.2/§4.7，在 `e156acaa` 核对 SqlCacheLifecycle 与仓储读源/发布方法：

- server/user/all 三入口均切到 storageContext，再进入唯一同步清除事务；membershipGeneration 在入口前与 finally 后换成新对象。备忘录失配后，在 storageContext 和 membershipStateMutex 内惰性读取 initialized scopes；全局集合可能因另一 scope 清除而重载一次，不是每次列表读都点查水位。失败同样废弃 memo，但不伪造清除成功；下次从回滚后的持久状态重建。
- ReadGeneration 按 All/Server/User 的 completed token 与 active 清除集合判断受影响范围；重叠清除在全部结束前保持 isClearing。就绪集合单独维护，按 scope 投影后去重，不以它代替 SQL 就绪判据。Default/CacheOnly 的存活订阅恢复规则归[请求专题](request-cache-lifecycle.md)。
- 同步在开始时捕获 membershipGeneration；markMembershipProjectionInitialized 与初次 memo 加载共享互斥，代际不匹配则废弃 memo，不把旧 scope 追加进新集合。成功分支先处理 memo 再发布 ready；本机准入不写水位，也不自行发布 ready。
- **目标与静态实现差异**：ADR-0069 §4.7 说 ready 移除与清除完成在“同一次 update 临界区”，当前实际是 membershipReadyScopes.update 后再 invalidations.update，属于两个 StateFlow。同步发布的代际检查在 mutex 内，publishMembershipReady 在锁外，清除也不拿该 mutex。不能据注释声称这几步对任意交错原子；本批未复现竞态，不改变已接受的顺序目标或业务实现。
- P5g 的 4、2+3N 与新增 8 条测试属于当时读取形态；Browse 后来退回快照，相关生命周期测试已改用 Favorites。旧双轴 metadata 成功/user 失败的独立发布教训保留，但当前已是两份完整清单同步、单列就绪水位，不恢复被删除的增量轴或方法来复刻旧测试。

## 队列与早期成员同步报告的适用版本

2026-10-03 在 `4896f30a` 核对 [P4a 基座（归档索引）](../../history/archive.md#source-353d68dced12a12ca06abe8425d6e994846f69db)、[P4a 复核（归档索引）](../../history/archive.md#source-5f895ef28b132c81610919be1433ba63a052d303)、[P4c（归档索引）](../../history/archive.md#source-1093ca935e87e980571f70b1e14e148badb7f670)及 P5a–P5f 全文；当前行为沿用上文，不恢复旧实现。

- Pending 唯一索引只约束同键的 Pending 行，不禁止 InFlight 与后继并存。恢复不能无条件批量改回 Pending；旧 `ab37725d` 的 resetInFlight 与后继冲突是确定性约束违反，不是初报所称的瞬态波动。当前按行检查后继、删除被取代 InFlight 或重置，队列 SQL 中仍保留的批量 reset 定义不等于生产恢复使用它。现有两条 restartRecovery 测试在同一个 store/driver 内调用恢复，不是进程崩溃或文件重开试验；Failed 的文件重开另有测试。
- P4a 原地合并和“单次入队≤3 SQL”已非当前形态。现有 `enqueueUsesConstantStatementBoundRegardlessOfExistingDepth` 用100次无摘要、未注册集物化钩子的进度写入，断言初次/合并总语句为4/5，其中一次是摘要缺失查询；不能外推有摘要准入、集物化扫描或所有数据规模均有同一上界。语句数不随队列深度增长也不代表执行时间或扫描量恒定。
- pending-only effective 行以最新活动意图的 `created_at_epoch_ms` 补行内时间；合并保留该首次创建时间，它不是最新点击、网络响应或成功加载时刻。列表/详情 freshness 使用自己的快照/派生提交时间，不用该值续期。CASE 的 nullable 确认分支要与 SQLDelight 生成类型一起核对，不能让生成的 `!!` 在 mapper 前把合法未知值变成异常；旧 SQL 注释提到 legacy 回退不授权恢复 P7 已删列。
- [P5b（归档索引）](../../history/archive.md#source-f0571fac9176df486ad3c389f303616c5f2f61a3)/[P5e（归档索引）](../../history/archive.md#source-ce971227afb4ea515bf6fe3e35e1b95fae2ec68b) 的四列成员主键、双轴水位、schema 4/5 与按库索引仅属于当时版本；当前按 [ADR-0069 §4.10](../../history/legacy/adr/0069-list-membership-local-derivation.md) 去库和 P7 单列水位解释。已同步空集合与未同步、缺实体的差异仍有效，但不把旧 library 索引测试的“无 SCAN”推广到当前所有查询。
- [P5f（归档索引）](../../history/archive.md#source-dab5645675e21973da3635f76f90a5bf48132d37) 懒加载与互斥发布仍有效，“加载一次”现在是同一生命周期代际内的成功备忘录，不是永久一次。初始化查询失败不会缓存一个假空集合；现有失败测试让一次性与 Flow 两次读取分别触发查询并保留 StorageFailure。同步在 memo 未加载时不建立不完整的已加载集合；清除与 ready 的原子性局限仍见上节，不因 P5f 的双 scope 测试而消失。

## 验证要求

覆盖：构造零 SQL、懒加载与稳态查询数、真实 server/user/all 生命周期、长期 CacheOnly 与 Default 订阅清除恢复、取消/换用户隔离、回滚与同源变异证据。测试 fake 尊重 Movie/Episode 查询语义，不手动调用内部同步原语伪装生产入口。

成员与队列验证覆盖同事务回滚、同 key 合并、本机/远端候选 GC 根、清单移除对账、响应时间守卫、队列确认不释放所有权、无库摘要准入、缓存剧集摘要物化。file-backed SQLite 约束不能只靠内存 driver 证明。

Windows SQLDelight worker 配置见 [构建规范](../build.md)。历史阶段的测试数字与接口只作为证据，不是当前自动验收结果。
