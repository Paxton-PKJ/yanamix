# 日志写入与来源契约

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["development/logging"],"sources":["shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/logging/PlatformLogResources.kt","shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/AppLifetime.kt","docs/adr/0048-log-label-taxonomy.md","docs/adr/0049-log-viewer-detached-window-and-live-tail.md","docs/adr/0064-mpv-backend-log-source.md","docs/history/legacy/adr/0071-application-log-persistence.md","docs/history/archive.md","datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/http/EmbyResponseDiagnostics.kt","datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyPlaybackReporter.kt"],"archived_sources":["docs/history/migrations/af681ce8-ac74-4aea-a801-3f38cf21c883-document-memory-migration/migration-map.json"]} -->

来源：旧 `.trellis/spec/backend/logging-guidelines.md`。按 ADR-0071 v2.0 与当前 LogEntry/PersistentLogStorage 校准存储和发起方语义；原件的演进理由仍保留。本文不代表重新执行运行期日志验收。

## 数据源与持久化

应用日志经 AppLogger/StorageBackedLogger 写入，由 LogSink 接口隔离写入能力；不能为了落盘让调用方等待 IO。`StorageBackedLogger` 在入口处按运行时最低级别（`LogLevelController`）执行统一门控：低于当前最低级别的条目在调用平台 `delegate.log`、捕获线程局部 trace/request/page 元数据或启动异步写入协程前直接丢弃。实时查看器只读本进程内存缓冲（默认 2000 条），清空查看器只清内存。应用日志按启动独立建文件（`app-log-<yyyyMMdd-HHmmss>.txt`），并在单文件达到 2 MiB 时滚动至 `app-log-<timestamp>-part<n>.txt`，同时在启动与新建/滚动文件时按从旧到新顺序仅清理匹配 `app-log-*.txt` 的历史文件（默认保留上限 10 个文件、总计 20 MiB），不触碰旧格式文件（如 `app-log.txt`）、无关文件或子目录。旧无界策略见 [ADR-0071](../history/legacy/adr/0071-application-log-persistence.md) §8。

mpv 引擎日志使用独立 MpvLogEntry/MpvLogStore/MpvLogSink 数据源，与应用日志不合并时间线；不要人工转抄一份。各后端在自己的适配层接入，mpv 事件线程只允许非阻塞写入，不能在回调里等磁盘或 UI。旧文档“未来新增后端日志页”“恢复磁盘行到实时查看器”不再有效。

LogEntry.sequence 是内存视图事件身份，只由存储分配，不用时间戳/内容哈希/列表位置替代，不写入磁盘身份。当前查看器不重新加载历史磁盘行；不要为旧说明恢复该路径。

## 级别与敏感信息

| 级别 | 用途 |
|---|---|
| Verbose | 高频 HTTP 跳转、图片细节、正常取消 |
| Debug | 缓存判定、后台刷新中间状态 |
| Info | 正常业务里程碑 |
| Warning | 可继续但需排查的失败/降级 |
| Error | 不可继续的请求/应用异常 |

保留传输失败原因，不能在外层映射后让操作下没有失败证据。不记录密码、token、认证头或签名；URL 可能含敏感参数，不能因打印 URL 被允许就额外泄露凭证。用户身份只在排查确需且已脱敏时使用。

图标包缓存和服务器图标选择由仓储汇总操作结果，正常批次记录请求数量与缓存状态，不逐项打印。失败保留操作阶段、HTTP 状态码或异常类型，取消使用 Verbose 并原样传播。图标地址、标识、名称、本地路径和可能包含这些内容的原始异常消息不传给该日志出口。此规则不改变业务错误返回值，也不代表其他诊断通道已经完成隐私审计。

## Emby HTTP 失败与播放上报诊断

2026-10-23 根据用户批准的 Genshin 400 诊断任务补充；工作证据见[诊断记录（归档索引）](../history/archive.md#source-0cac496f9ac1b2ed3a39cd5b3ef1edc6008fce61)。

- 普通请求与携带 server Date 的请求共用非鉴权 HTTP 错误正文读取。保留原状态码和既有消息前缀，将处理后的完整正文附为技术字段 `responseBody`；空正文显式为空。401/403 继续走原认证错误处理，不依赖正文读取。
- 读取正文的取消原样传播；其他读取异常记为 `responseBodyReadFailure`，不把已收到的 400 改成可重试的网络失败。既有错误分类、重试与超时规则不变，不新增长度截断。
- 正文进入错误对象、队列或日志前，屏蔽当前 access token 的原文、URL 编码和 JSON 转义形式；对 JSON 中的常见凭证键递归屏蔽，并处理文本/HTML/损坏 JSON 中的常见凭证赋值格式。JSON 可重序列化，所得内容是脱敏诊断，不能称原始字节。该规则不等于所有未知凭证格式、私人内容或其他日志通道均已匿名化；对外共享仍按本页敏感信息规则处理。
- Start/Progress/Stop 的既有日志附带 `LogContext.EXTRA_PLAYBACK_*` 字段：条目、播放会话、媒体源、位置 ticks、可用时长 ticks、进度暂停态；缺失的可空字段记为字符串 `null`。它们记录当前调用输入，不补造 ID，也不改变 HTTP body。字段写入磁盘日志的 context；当前查看器未增加通用 extras 展示。
- 队列失败的错误消息与原 datasource 错误日志均可携带 `responseBody`。查看器能看到错误消息，不等于它展示全部请求上下文；实际 Genshin 拒绝原因仍需同场次运行证据。

## 播放统计模板的局部脱敏边界

2026-10-03在`aa0b4678`关联统计脱敏五任务材料、[OSD历史报告](../fix-reports/stage-6-mpv-stats-overlay.md)及两后端模板/断言：当前禁止直接展开filename、media-title、path、stream-open-filename、http-header-fields，不从URI拼安全显示名或回退完整URL。File分组仍保留Format/Size/Chapter；不能把“删除File行”理解成清除所有格式/章节信息。

- 模板纯ASCII/无ASS控制码只约束模板文字，`${property}`运行值仍可非ASCII；五属性字符串非包含断言不是完整信息流或所有未来展开字段的安全证明。两后端不因复制同规则就获得全native日志、字幕URL或媒体元数据脱敏认证。
- 当前MediaMP自定义option拒绝Warning直接插入name/value，其他backend诊断也有原字段；不由stats修复声称它们经过统一redact。保留“不记录凭据”规范与这个实现差异，不在本批记录真实配置值、请求头或读取私人日志，也不擅自添加截断/吞异常。
- stats展示、MpvLogSink与AppLogger是不同通道。osd-msg1设置成功不代表libass字体可渲染；旧Android字体缺口和多轮OSD转义/字号反证保留，不以日志存在、编译或模板测试冒充屏幕已正常显示。

## 身份与归属

- 业务写 level/tag/message/cause/context，timestamp/traceId/requestId/pageScope 由框架上下文注入，不自行生成第二套身份。
- 查看器的操作 → 请求 → 日志行依据 traceId/requestId；一次逻辑请求包括重定向链，Coil 缓存查找也可有 requestId，不代表一定发生网络。
- pageScope 表示发起方而非写日志时当前页。Holder 作用域继承来源；Composable 的 LaunchedEffect/rememberCoroutineScope 需要显式 withPageScope。
- 根页日志来源绑定在每代 Holder 的监督子 scope 上，旧代取消不会把新代或其他页一起取消。子页来源绑定在独立导航条目的 scope 上；相等路由的不同访问仍可使用同一页面标签，但不共享 Holder／Job。应用异常出口以 Error 把未捕获的非取消异常及原始 cause 交给 AppLogger，并经已有语言入口提示 Snackbar；根页同时取消失败的一代。正常取消仍正常传播，不作为未捕获页面错误提示。完整 Throwable 交给平台 logger 不等于磁盘保存完整异常栈，当前 `LogEntry.throwableMessage` 仍只保存异常类型和 message。
- 非页面的后台同步和启动会话恢复使用已有 Sync/SessionRestore 来源，不伪装成收藏页或媒体库页。标识保持稳定 key，由展示层本地化。
- 日志页面标签不能替代 Holder 依赖、导航条目或数据请求身份。来源随所属 Holder 代际／导航条目提供，不依赖全局当前页加“捕获时机”补丁；同标签不推导为同一条目或同一次请求。
- tag 使用实现类身份；层由上下文派生，不新增一份层字段。
- LogDomain 保留 Server/Library/Search/Favorites/Playback/Danmaku/Image 七值，按调用方功能语义，不按实现相似性。传输层 domain 留空；新增取值需同步枚举与穷尽展示，不以文档迁移为由扩词表。
- 缓存来源信号优先于 requestId；非空业务 domain 不意味着传输日志。旧域兜底不能覆盖已明确的发起方来源。

## 操作、请求与结果

- operation 只表业务目的，不是类名、方法名或“HTTP 请求”。同 trace 内只有业务层拥有操作名，通用 client、传输层、UI 结果日志不竞争标题。
- 一次逻辑取数的业务结果和 HTTP 收发在同一 withNewRequest 内；否则并发时无法配对。泛型 body<T>() 需要 reified 时沿用 inline 外壳 + parse 回调的既有形式。
- UI 把“调用用例 + 结果日志”放入同一 withNewTrace；独立并发操作有各自 trace，不把不相关条目混为一组。
- 每次取数尝试的业务结果在结果时刻记录一次，携带身份、用途和结果，不额外复制一份“开始取数”业务行。传输每一跳仍有自己的诊断记录。
- 取消单独 catch、按 Verbose 记录并原样抛出；失败记录实际原因，不变成成功或空集合。取消/失败不写真实数据来源 extras，避免污染统计分母。
- EXTRA_REQUEST_KIND 用稳定 key 表达用途，展示层同步本地化映射；extras 键统一来自 LogContext.Companion，不在调用方写裸常量或另立副本。
- 图片来源日志使用路由发起页，不用统一“图片”域遮蔽发起方。新增路由同步页面标签映射。
- 时间经平台时区转换，不用 epoch 算术恒按 UTC 格式化。

## 缓存协调与生命周期观测

依据 [缓存优化历史报告](../fix-reports/stage-8-cache-system-optimization.md)，在 `9c07e4d7` 定向核对 CacheInFlightCoordinator、DataModule observer、仓储提交/退休/GC 日志及 RealDataChangeBus：

- 使用既有 extras 区分 intent、generation、producer/join/supersede、generation_changed 与 session_changed。得到服务器结果、进入提交、提交成功是不同观察点；不能用中间日志推断最终落库。
- stableLogId 实际是拼接 server/user/kind/key 后的 Kotlin String.hashCode 十六进制值；不输出完整 key，但不是加密散列、无碰撞身份或安全匿名化保证。旧并发报告的“不可逆摘要”措辞不应作为安全承诺；token/fingerprint 不得跟随它打印。
- identity 摘要是逻辑对象分类，不是单次刷新 ID；generation 也不承诺跨 registry 重建或进程唯一。结合既有 trace/操作/顺序/终态仍不能唯一配对时明确歧义，不强算耗时或新造关联结论。
- 版本退休日志分别记录退休 key 数和受影响候选数；候选数不等于去重实体数或实际删除行数。reference-safe GC 动作日志也不独自证明事务最终提交，需结合外层结果与已存在的计时归属。
- 当前动作总线沿用 replay=0、extraBufferCapacity=64、DROP_OLDEST 和 tryEmit；64 是现有实现，不是本次增加的限制。API 不暴露被覆盖旧元素，tryEmit 成功也不证明所有订阅者收到，不能伪造精确 dropped-count。CachedContentRefreshed 已退役，不为补历史观测恢复它或另建队列。

本批未审定全部日志 sink 或真实并发关联效果，也未改变日志字段、缓冲或错误策略。

## 成员同步与队列观测的证据边界

依据 [P5j（含P5k）（归档索引）](../history/archive.md#source-e5c976c620a0a43d2ec0f972e2bf997442153da2)和 [P5m（归档索引）](../history/archive.md#source-0e1a045a5054715928ba28ee9e67fc55c55ba763)，在 `53ad8ba2` 定向核对仓储错误映射/日志、PendingOperationStore.drainBucket、同步器各操作与日志助手、DataModule及相关测试：

- 成员同步 `membership.sync.error_kind` 与 `error_detail` 分别承担分类和原因。当前 detail 是 `DomainError.toString()`；withStorageErrorMapping 会将非取消 Throwable 映射为 StorageFailure，cause 仅保存 error.message。因此 StorageFailure 名称不证明故障来自 SQLite/磁盘，toString 也不等于完整异常栈；P5m 的旧 IllegalStateException 正是协议资料缺库归属被外层映射的例子。
- 队列 tag 沿用 PendingOperationSynchronizer，SetFavorite 属 Favorites，SetWatched/SetProgress 属 Playback，层仍由上下文派生。离线/Blocked/session_missing/session_user_mismatch 是不同提前分支；正常发送段在后台同步来源和 trace 中，桶级 commit_failed/循环级 drain_failed 不冒充同一次 HTTP。仅有 serverId/kind 的状态 extras 不能唯一标识并发桶，结合已有 trace、传输和存储证据仍不唯一时明确歧义。
- `attempt_count` 在标 InFlight 时递增，早于 process 的网络/会话/载荷检查；不是 HTTP 次数。request_started 在调用 datasource/reporter 之前，只证明抵达调用边界。Retry/Failed 的 request_finished 在 store 持久化 disposition 之前；Completed 则在 completeFavorite/Watched/Progress 返回后记录。HTTP 200、映射结果、确认落库、服务端最终状态和 UI 可见状态不得互相替代。
- 保留当前覆盖缺口：无效载荷、缺 reporter 等可在 request_started 前直接返回 Failed，没有经过 logRequestFinished；未来退避桶头也可不进入 process。启动恢复位于消费循环 try 之外。不能把 P5m 的观测目标或12项历史回归说成每个提前返回/启动异常均有终态日志或均受后续韧性保护；本批不补实现。
- 日志 detail 优先保留原 DatasourceError/Throwable 的字符串表示，持久队列 errorDetail 可能仅为映射后的 message，两者不是同一字段。原文可含路径、标识或网络信息；“只在本地”“StorageFailure”不提供自动脱敏保证。对外摘要按授权保留诊断含义并脱敏，不为脱敏引入任意截断或伪造空原因。i18n、共享extras键及非阻塞日志规则继续有效。

P5m 的测试经 drainOnce 验证离线零请求与失败原因标记，不独自证明后台 worker 生命周期、所有操作/分支或真实服务器效果。旧构建没有同步器 tag 不能据此判从未发送；后续恢复/重试机制按其独立决定理解，不以观测迁移改变队列行为。

### 同步窗口不是请求所有权

依据 [P5n .2g（归档索引）](../history/archive.md#source-f36fcc96287ea79bbdbe3d032a88aa10ab89d8fa)、[P5o .7（归档索引）](../history/archive.md#source-5194b7b11742cf7b9e8dae3faed4fc6625d238f2)、[P5p .6（归档索引）](../history/archive.md#source-7d7c6b4c13fd383992a7e9bccbe78dd5613a74bb)：时间窗口中的ParentId/枚举形请求可能来自页面，而非同步；按URL参数顺序匹配还会误分类。核对实际发起方、请求身份与路径，再分别计算同步、页面和补取成本；不得将全窗口HTTP数写成同步请求数。

request_started与finished差额不能全部归给进程退出/日志轮转：completeX落库异常可在finished之前抛出，随后由桶层记commit_failed而worker继续。P5p .6同时记录此链路与“两条差额均为边界截断”的较强解释，后者需原始事件对齐才能成立；本批未重读原日志，不自动重算或改写旧差额。生产恢复行为按前节分层，不把HTTP 200作为本地确认已持久化。

## 存储观测：单位、区间与关联

依据 [DB.3（归档索引）](../history/archive.md#source-945d6e339810991398b8d2adfca5c7337ee14f43)、[CT系列](../history/legacy/fix-reports/cache-commit-timing.md)与 [ADR-0075](../history/legacy/adr/0075-cache-commit-timing-attribution.md)相关条款，在 `3c5a8541` 核对计时组件和仓储包装；以下是现有机制，不新增日志或测量：

| 记录 | 单位与边界 | 不能解释成 |
|---|---|---|
| cache.timing（ct1a） | 一次commitRefresh内部的阶段累计，事务层归本次拥有的最外层 | 一次HTTP、整页刷新、纯COMMIT或全部GC |
| cache.participation（cp1） | 一次execute调用，t0/t1/c1/c2/t2/t3六边界；produced与结果独立 | produced=false必为joined，或returned必为业务成功 |
| cache.write_lock（cwl1） | 一次cacheWriteMutex尝试，四类站点、lock_id/attempt_id、四坐标 | 驱动物理锁全程、纯SQL/CPU或精确解锁时间 |
| db.write | 驱动锁到达/释放前取样，按竞争记waiter或holder | 完整排队审计、相邻日志即阻塞关系 |

- ct1a同父直接子项可加，跨层不可加；重复阶段/规模累计，不把输入条数当删除行数。快照共用唯一终点补收尾后再算余项，父项或直接子项未收尾不生成该层余项；已完成片段可保留并列left_open，未进入不补0，负余项保留为无效诊断。tx_enter包含连接与驱动等待，tx_exit含提交/回滚、清理和通知，不用afterCommit切出“纯COMMIT”。
- cp1事实先于取时，未调用退出与调用退出但读数失败分别诊断；重复进入使相应层无效，不伪造端点或重试时钟。正常返回的DomainResult.Failure仍是returned/failure。membership回源在execute前，普通刷新网络可能在produce内；可达连带等待测试不证明某次真机长尾就是该原因。
- cwl1保留同一单调基准的原始坐标，不逐条归零、不用发送时间反推端点；同lock_id可判区间重叠，不跨进程比较。A.body_exit≤B.body_enter不要求A.lock_call_end≤B.body_enter；累计多等待者时长不是墙钟耗时。四站点之外的队列等驱动写者仍不在该命名空间。
- **发送成本校准**：commit_refresh写锁汇总在c2之后、退出produce的t2之前发送。它不计入ct1a.total或cp1.commit，但仍落入cp1.post_commit、produce与total；CT报告§18.2声称不在参与记录任何区间过宽，原文保留。各命名空间起止不同，不跨记录相减，也不因发送在锁外就称零开销。
- 观测保护只包观测，业务write/execute/produce不进入吞异常块；时钟自身抛CancellationException不是业务取消。logger缺席或观测作废可没有汇总，不递归补发。组件声明不能外推所有构造/快照故障均被真实注入，CT.1b.1的部分保护只有静态证据；驱动自己的观测保护范围另见存储专题。
- db.write的wait/hold分别起于到达/获得锁；既等待又有后继只记waiter，无竞争可不记。日志在解锁后发出，角色是每次取样的角色，不是线程身份；本地SQL无HTTP requestId是合法空值，不伪造请求身份来强行配对。CacheIdentity是对象分类，trace/request也不自动成为刷新唯一号。

CT.3c与CT.4.1后续已有桌面运行样本，不能沿早期“从未运行”概括整条系列；低毫秒GC、99.80%等待重叠只说明那些样本。CT.5a的18%–30%来自静态副本、ROLLBACK与两个scope，计入根准备也不能换算生产COMMIT/启动/UI收益；保留较慢配对，不挑样本宣称全优。

## 日志落盘的当前保证与旧报告边界

依据 [初版落盘报告（归档索引）](../history/archive.md#source-74c0b8dec7c19ebfc470a4cc378fade5da8c7f23)、[ADR-0071 §8](../history/legacy/adr/0071-application-log-persistence.md)，在 `3c5a8541` 全文核对并随有界落盘与统一级别门控更新 PersistentLogStorage、LaunchLogFileStore、StorageBackedLogger 与 PlatformLogResources：旧1MiB滚动/最多三段/前会话混读已退役，当前两平台DI使用2000条默认内存段，磁盘采用有界按启动分文件存储（单文件默认 2 MiB 滚动为 `-part<n>.txt`、保留上限默认 10 个文件 / 20 MiB）。256字节常量只是既有测试参考，不是单条上限。

- **统一级别门控与构建默认**：`PlatformLogResources` 持有线程安全的 `LogLevelController`（`MutableStateFlow<LogLevel>`），运行时调整立即生效且无需重启，并支持经 `SettingsStore`（键 `logging.diagnostic_verbose_override`）加载/持久化诊断用 `Verbose` 覆盖开关。Android 由 `ApplicationInfo.FLAG_DEBUGGABLE` 决定默认级别（Debug=`Verbose`，Release=`Info`）；Desktop 优先读取 `yanamix.log.level` / `yanamix.build.mode`，否则按是否处于 `jpackage.app-path` 打包运行决定默认级别（打包 Release=`Info`，本地开发运行=`Verbose`）。`StorageBackedLogger.log` 在 `level < minLevel` 时早退，不调用 `delegate.log`、不捕获 ThreadLocal 元数据、不启动协程，从而在 Release 下防止高频 `Verbose`/`Debug` 流量挤出 2000 条内存环中的 `Warning`/`Error`。
- 调用线程先捕获时间与trace/request/page，再异步append；时间戳不等于多协程入队顺序。内存序号、队列接收顺序与业务发生时刻不同，旧“落盘顺序就是时间顺序”不能作为并发保证。changes直接tryEmit带初始信号，不保证每次变更都被每个订阅者接收。
- **有界异步队列与失败区分**：`LaunchLogFileStore` 使用有界 `Channel`（默认容量 2048）和非阻塞 `trySend`，队列满时直接丢弃并原子累计丢弃数，按节流周期（默认 5 秒，及关闭时补报）经 `onFailure` 上报摘要，绝不阻塞调用方或递归调用 `AppLogger`。`writeBatch` 失败走独立 `onFailure`、不会重试，并将成功落盘数（`persistedCount`）与失败批次数（`failedWriteCount`）分开计数；`flush()` 等待启动清理与已入队条目的处理计数达成，不会因磁盘写入失败而挂起，但不证明字节全部成功落盘或 fsync 落盘。已有失败测试也会 flush 后检查失败通道与内存保留。
- **留存清理与单文件滚动**：启动时（`Dispatchers.IO`）、首次建文件、单文件达到 2 MiB 滚动为 `app-log-<timestamp>-part<n>.txt` 或估算目录字节超过 20 MiB 时，仅枚举 `directory` 下匹配 `app-log-*.txt` 的常规文件，按从旧到新排序删除最旧的非活跃文件，直至同时满足文件数 ≤ 10 且总字节 ≤ 20 MiB；旧格式文件（`app-log.txt` 等）、无关文件与子目录一律不动。磁盘 I/O 循环与留存清理中遇到 `CancellationException` 一律原样重抛。
- 文件名后缀只检查当时已存在文件，构造时不原子占名；不能据此承诺同秒并发多实例绝不共用路径。本批只标静态边界，未运行竞态复现或改命名机制。
- clear只清内存，查看器不读历史磁盘；测试读取辅助方法的maxCount不是生产持久化截断。平台 module 现由 `PlatformLogResources` 统一关闭：先 `StorageBackedLogger.close()` 等待已接受的异步 append，再关闭 `PersistentLogStorage` 的磁盘队列并等待消费者，最后取消资源 scope，不依赖 Koin 定义的关闭遍历顺序。队列关闭后的新 enqueue 走独立失败通道，不伪造写入成功。该接线替代旧实现“尚无统一 shutdown”的边界；既有 writeBatch 失败、flush 计数、无 fsync、文件名竞态与隐私限制继续有效。Desktop 正常退出可走该收尾；Android 系统杀进程或其他硬退出不保证执行关闭，旧硬杀后文件仍在仅证明已落盘部分存活，不证明最后积压完整。
- 初版两次日志敏感词扫描不是所有未来日志无凭证的证明；serverUrl/userId曾明文存在，独立失败通道也可能携带路径/错误信息。对外提供前按实际内容脱敏，不能以本地保存替代隐私审查。

## 条目身份、标题与后台终态的裁定边界

依据 [序号身份报告（归档索引）](../history/archive.md#source-6d00c35af4dfc1f24d8de6a25b22227163dff88c)、[后台来源系列（归档索引）](../history/archive.md#source-161c1d9e61f5b140b4c17cc121012c5e3c0f076d)全文和 [标签决定 §28](../adr/0048-log-label-taxonomy.md)，2026-10-03 在 `be7bb840` 定向核对存储、建树、刷新日志及显示分支：

- sequence由同一InMemoryLogStorage的Mutex内分配，clear不重置计数；外部传入sequence会被覆盖。它用于Standalone的 `sa-` key，不提供跨实例/跨进程身份。旧历史恢复与实时共用计数器的实现已被当前仅内存读取替代；codec不写sequence，不能将磁盘decode的默认序号直接当可用于实时列表的唯一key。
- 标题先过滤非空operation，再取最大timestamp，同毫秒取输入中先出现者；不是取最新条目后才判断operation。当前readRecentLogs是追加顺序倒序，不按timestamp排序，异步logger又可能晚到，因此ADR §28b和报告“首个非空与最大时间永远等价/零行为变化”的论证只适用于输入确已时间倒序的情况。domain/pageScope/serverName取首个非空，是另一个选择规则，不推导它们必然与标题来自同一行。
- 后台来源只认Sync/SessionRestore；功能chip限定这两值且domain非空，操作节点与Standalone同口径。旧outline配色被真机否决，现有固定紫两档沿应用背景亮度选择，不以系统主题代替。壳层会话恢复来源、三类本地写入trace、一次补发trace和一次成员同步trace职责不同；不要为了消灭所有Standalone，把合法提前返回和桶级错误硬包成操作节点。
- 陈旧终态按同trace可见条目的success > failed > cancelled合成，joined不参与。普通返回失败记Warning，意外Throwable记Error/failed并重抛，陈旧取消记Debug/cancelled（不同于传输取消Verbose）；不把所有取消统一改级别。三处ATOMIC与显式上下文传播服务既有取消留痕，不是不可取消的刷新或任意异常都能完整落日志的承诺。
- 查看器先按级别读取最多2000条当前内存日志再建树，环形淘汰/筛选/上下文复用可能使一个trace的记录不完整或包含多次尝试。“刷新中”只说明该输入里没有已识别终态，不证明任务仍在运行；HTTP码、commit前诊断记录、refresh.status与回读/UI成功分别解释。多种终态优先序是显示规则，不是同trace业务过程只可能有一次终态的证明。
- `.12` commit前记录已由DB.3转正，分类extras不承担唯一配对；不重新安排“确定原因后删除”的旧待办。当前观察路径success日志在回读之前，cachedLoad后台try还包含结果日志调用；任意logger抛错的行为不能由正常终态测试外推。前批记录的异步落盘/flush与隐私边界继续有效。

## 依赖边界与检查

2026-10-03在`2e4b0763`全文补核序号任务六材料：metadata为completed而PRD六验收全未勾，实施声称两次提交/恢复测试且同一勾选项注明GUI滚动未完成；原值并列保留，不补任务或运行验收。当前PersistentLogStorage只append内存后异步enqueue，旧恢复+实时共用编号要求已被仅本进程查看器决定取代；InMemoryLogStorage.assignSequence定义/KDoc仍在，不由其存在声称持久存储当前执行恢复。

BuildLogTreeTest的重复内容例手工给sequence=1/2，只证明Standalone key消费既有身份，不是存储分配/clear后续编号、并发或恢复+append测试。旧“保留Operation/Mpv/展开map唯一性结论”按各自traceId/requestId/sessionId/prefix结构解释，不推广为任意输入/上下文复用绝无冲突；MpvLogStore另一套序号测试不能补成应用日志存储的相同覆盖。本批不恢复磁盘混读、不改codec/容量或添加序号限制。

不能为了应用日志让 video-player 下层反向依赖 platform 日志门面。使用已有方向的可选回调，由拥有 AppLogger 的上层注入；需要协程上下文时回调为 suspend，在结果时刻同时覆盖成功/失败。复用被观测侧的结果文案和状态，不在上层重新推导一套。后端引擎自身日志仍进独立数据源。

修改日志时检查：发起方是否正确、operation 唯一、结果与 HTTP 是否同请求、取消是否独立、extras 是否真实且用共享 key、是否重复记录、时区是否正确、是否泄漏凭证。验证历史重放/实时过滤涉及的共享投影，不把与当前实现不符的旧例子当必须恢复的行为。
