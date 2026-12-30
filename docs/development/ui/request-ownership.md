# Feature Request Ownership and Latest-Wins

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/request-ownership"],"sources":["docs/fix-reports/stage-8-page-entry-loading-state-investigation.md","docs/fix-reports/stage-8-details-episode-preview-selection.md","docs/fix-reports/stage-8-details-four-experience-fixes.md","docs/history/archive.md"],"archived_sources":["docs/history/migrations/af681ce8-ac74-4aea-a801-3f38cf21c883-document-memory-migration/migration-map.json"]} -->

来源：旧 `.trellis/spec/frontend/request-ownership.md`，SHA-256 `464885b74a1f2f0de747bd6ad6a651381f86d3c11c9f1ec9899eb364fb89dfa1`；原件保留只读，逐文件映射见迁移工作记录。迁移仅整理已有约束，不代表重新执行了文中业务测试。

2026-10-02 校准（`36d22616`）：原文的 ExternalFailure 重试与“骨架到达即清页级刷新”不能泛化到 P2d 后的长期 Resource 聚合。下面按已接受的 ADR-0066 和当前 holder 区分；旧措辞留在 Git 基线与原 spec，不改原件。

## 1. Scope / Trigger

Apply this spec to a feature state holder that loads by query, filter, media/server target, tab, visibility, retry, or force refresh. It prevents an older request from overwriting the state for a newer user intent.

## 2. Signatures

Each holder owns local request identity. 以下是可用的既有形状，不要求每个 holder 同时复制所有字段；例如详情主读已用 Flow 生命周期，而 mutation/跨服分区仍有独立身份：

```kotlin
private var loadJob: Job? = null
private var loadGeneration: Long = 0L
private val partitionRetryJobs = mutableMapOf<ServerId, Job>()
private var partitionRetrySequence: Long = 0L
private val partitionRetryTokens = mutableMapOf<ServerId, Long>()
private var mutationSequence: Long = 0L
private val mutationVersions = mutableMapOf<ItemId, Long>()
```

采用 generation 形态时，新意图递增代号、取消旧主 load，并把捕获代号传到异步提交点。采用 Flow 替换生命周期的 holder 仍须保证旧请求不能提交，但不因本示例机械添加同名字段。

## 3. Contracts

- Only the current generation may commit Loading, Content, Error, refresh completion, or background detail fields.
- 对长期收集的 Resource Flow，一次性加载意图（如 `preserveOnError`、重新协商选轨）只能存活到首个终态；
  终态后必须清零，后续普通数据库发射不得继续按那次手动刷新处理。
- mutation 若与长期 Resource collector 并行，不能只取消 collector 而不恢复订阅；要么保持 collector 存活，
  要么在 mutation 结束后显式重新订阅，并用测试证明后续数据库写入仍能更新 UI。
- 同一页面同时消费不同完整度载荷时，必须按完整度建立显式优先级，不得用到达顺序或当前是否 Loading
  推断谁能覆盖谁。普通低优先级发射不得让完整内容退回摘要内容。
- `forceRefresh()` is a no-op while the same visible content is already refreshing.
- Content refresh failure preserves old content and clears refreshing; initial/error reload failure is explicit Error.
- Page-level `isRefreshing` belongs to the visible tab that started it. Tab switch, retry, dirty reload, or another superseding load clears the old flag immediately instead of relying on a cancelled coroutine's tail statement.
- 当多个 tab 各自保有长期 Resource collector 时，切到已加载 tab 也必须立即清页级 `isRefreshing`；旧 tab
  后续发射不得把该标志带到新 tab，也不得阻止新 tab 发起手动刷新。
- Mutations such as favorite/watched/server writes run outside the replaceable main load job unless product behavior explicitly says the new load cancels the mutation.
- A mutation that must re-read server truth after a successful write owns the write + read as one visible operation. It must cancel/invalidate an older replaceable load before starting, block competing refresh intents, and keep its loading state until the truth read commits or fails.
- Write-after-read commit must merge against the **current Content at commit time**, not the mutation-start snapshot. Preserve still-valid current selection by stable item identity; request-start values are only comparison baselines.
- If other mutations remain usable during the truth read, record per-item mutation versions. Merge only keys whose version changed since the truth read began. Comparing values alone is insufficient because two toggles may return to the original value while still representing newer user intent.
- When the write succeeds but the truth read fails, preserve old Content, expose a distinct refresh-stage error, mark the holder dirty, and retry only the read. Never replay the already-successful write.
- Feature code does not infer HTTP retry eligibility from `DomainResult.Failure` and does not contain generic retries for datasource writes.
- Progressive server aggregation commits `Initialized` immediately as Content, then replaces only the matching server partition for each `Updated` event. Response order must not reorder the persistent server list.
- 分区重试资格按[请求与错误分类](../data/request-cache-lifecycle.md)，不能因 ExternalFailure 名称就重试。响应式收藏/历史还要求 `!isRevalidating`、同分区无活动重试 token，且 `value == null || cachePolicy == ForceRefresh`；默认读取已有内容后的后台失败保留内容并降级，不因此再开重试。实际进入重试时该分区可显示 Loading，确定性失败直接 Degraded。
- 自动与手动分区重试使用 data 层单服务器方法，不重置无关服务器分区。目标允许显式重试 Success 或详情 Missing/NotFound；下游质量评估可因成功 match 集合改变而整批重跑，不能将“单分区判同”推广为完整链路只请求该服务器。
- Each new retry for the same server receives a monotonically increasing partition token. A cancelled retry that ignores cancellation may commit or remove its Job only when its token still owns that server key.
- 一次性扇出与长期 Resource 聚合的刷新生命周期分开。当前聚合收藏/历史用本代 `userRefreshActive` 与服务器集合记账：Initialized 建骨架但不代表各台已有终态，首个本地发射也不能直接结束手动刷新；各台首个 `!isRevalidating` 答复移出集合，清空后才清用户刷新。旧“收到骨架即清”不能覆盖这两条链路；单台长期不发终态的行为仍需专项验证，不加超时掩盖。
- When a visible card state is derived from more than one async source (for example partition status + downstream evaluation), define one exhaustive projection and make ordering, animation target, message/icon selection, and retry visibility consume that same projected state. Do not let rendering re-infer a narrower matrix from only one source.
- Every projected terminal state must have an explicit render payload path. In particular, a downstream `Failed` state cannot reuse a `Ready`-candidate lookup for its message; doing so turns a valid failure state into a UI crash.

### 分区按钮、详情重试与动画帧的职责

2026-10-03 按 [分区状态前置](../../fix-reports/stage-8-aggregate-partition-leading-status.md)、[渐进加载](../../fix-reports/stage-8-aggregate-media-per-server-loading.md)、[缺集终态](../../fix-reports/stage-8-cross-server-missing-card-state.md)全文，核对 `330a6f69` 的三页分区标题及详情方法。校准前的 `They never restart successful, NotFound, or unrelated server partitions.` 保留为历史措辞：不重置 peer 与目标终态可手动重试是两个不同条件。

- 搜索、聚合收藏和历史的标题直接复用 YanamixRefreshButton；状态控件在服务器名称前，Loading 禁用，Success/Degraded 可调用本服务器 onRetry。错误文本仍在标题下方；共享组件只承担尺寸、fade、禁用和无障碍描述，不拥有 PartitionStatus、策略、Job 或 retry budget。旧独立固定槽组件已废弃，不恢复同义组件。
- 图标/加载圈 fade 可以暂时同时保留退出内容；按钮是否启用读取当前 isRefreshing，不以“旧加载圈还可见”判断请求尚未结束。标题实测间距和位置断言属于指定布局与测试容差，不能推广成所有密度/字体下精确像素保证。
- 详情三终态按钮都走 retryCrossServerPartition：目标先置 Loading（可保留旧 items），新 token 替换旧重试；提交仍要通过 token、generation、当前 detail.ref。Missing/NotFound 手动入口与自动错误资格分开，不新增预算。
- successMatches 只取 partition Success。目标进入 Loading/重新成功使 ref 集合变化，Holder 清 evaluation 并对当前成功集合重新评估；当前服务器复用现有 sources，其他候选仍可能重新读取/解析。现有两条 Missing/NotFound 用例断言最后传入的候选服务器集合，不证明整条重试链仅目标服务器零额外请求，也不覆盖任意抗取消交错。
- AnimatedContent 的 displayedState 可以是淡出旧态，而 partition/evaluation 已是 live 新态。当前 crossServerStatusMessage 已为旧 Degraded/Match 读到 Loading 或 items 清空提供显式过渡文案；自洽的真实 Degraded 仍显示真实错误。不能只测试静态五态就宣称所有重试/切集/fade 组合不崩溃，也不从当前代码存在反推本批已重新验收。

当前五态排序与质量载荷语义归[评估专题](../data/cross-server-evaluation.md)，分类事件接线差异归[聚合专题](../data/progressive-aggregation.md)。旧“骨架即清页级刷新”及传输三次重试不覆盖后续 Resource/当前请求策略；本批不恢复这些历史链路。

### Resource collector、完整度与订阅身份

- `Resource.origin` 是直接来源，不是字段完整度。详情用 `hasFullDetailFields` 保护完整详情优先于迟到摘要；旧 DetailProvenance/PersonProvenance 不是应恢复的 API，人物页也不因 Cache 再发射而丢弃已有 Content。
- Library 的 rail 订阅当前按 LibraryId 增量维护：相同身份复用、消失时取消、新出现时建立；主观察代取消时同时清 job 表，避免复用已取消的 job。名称等展示字段变化不等于订阅身份变化。2026-10-13 补核（**提交基线** `b4faf669`；下列修正仍在 `fix/library-startup-jank` 未提交工作区，**不在 HEAD 内**，勿把 HEAD 当含修复）：改名的库**不重建订阅**，且分区 collector **每次发射时按 LibraryId 从当前 `allSections` 现读展示元数据**（`LibraryStateHolder.syncSectionSubscriptions`），因此复用的旧订阅不会把改名后的分区名/失败项 `libraryName` 回退成旧名，也不为已移除库提交内容/错误；由 `LibrarySubscriptionRebuildTest.renamedLibrarySectionEmissionKeepsCurrentNameAndFailureIdentity` 钉住（同成员改名后基线曾把分区名回退为旧名，已修复）。**库失败身份**按稳定 `LibraryId` 判同（`LibraryStateHolder.setReactiveFailure`：有 `libraryId` 时按 `source + id` 替换同 id 旧错误，改名不改变失败身份；无 `libraryId` 的继续观看/库清单骨架失败仍按 `source + name` 区分，避免误并不同来源），由 `LibrarySubscriptionRebuildTest.renamedLibraryReactiveFailureKeepsSingleIdentityAndClearsByLibraryId` 钉住；离线红绿、命令、源码/证据 SHA 与延期边界见工作记录 [61b28a71-ee28-40cb-afe3-91d9f261ec43 离线验证 §12（归档索引）](../../history/archive.md#source-afc1d608aa9caf2d7deac61fcae9e2e6cfb8994b)。
- 不把无限 collector 全部挂在外层 collectLatest 的一次发射 lambda 内再逐次重建；这可能让每次 metadata 写入触发重新订阅与回源循环。ADR-0066 已将旧 P2c 的该表述标为缺陷而非设计，本批不为“稳妥”新增 shareIn、debounce 或固定等待。
- 验证除了载荷值还要检查订阅建立次数、旧 inner 取消、mutation 后订阅继续存活、当前 tab/generation 的终态提交。四个单服与两个聚合页面各自的 rail/Partial/PartitionStatus 仍是不同状态轴，不压成一个页面 Resource。
- 现有 holder 的 route 复用是否正确处理同服务器切换用户，本批未核验；不要由 query 身份或 SQL scope 隔离推导页面生命周期也已覆盖该场景。

### 订阅计数报告的断言边界

依据 [P2 重订阅报告（归档索引）](../../history/archive.md#source-4138491a954fa84bc56b588440805b9e4a423321)，2026-10-03 核对 `be7bb840` 的 LibrarySubscriptionRebuildTest全文及Holder增量job表，另核对历史 `27971ff3` 相应片段：首测三次给MutableStateFlow写入相等Resource（相同库、固定时间1000、相同状态），会被相等性合流，不能证明发生三次上游发射后仍不重建。次测确实换B为C，但只断言C出现、A计数不变，没有断言B collector取消；该历史报告的红轮记录保留，不能由当前断言反推原轮已验证全部目标。

生产代码按LibraryId复用、取消并删除多余job及代际清表的规则继续有效；修复证据与测试缺口分开，不据此恢复旧嵌套结构。已知每库首次2次订阅是预读加长期观察，不等于2次HTTP，也不是产品上限；不要以debounce、TTL或日志截断代替生命周期修正。本批未修测试、未重跑变异。

2026-10-13 补核（**提交基线** `b4faf669`；下列加强仍在 `fix/library-startup-jank` 未提交工作区）：上文「未修测试、未重跑变异」是 2026-10-03 的时点。此后执行批次已将 `LibrarySubscriptionRebuildTest` 加强为**真发射（不同 `lastLoadedAt`）+ 分结束语义计数（正常结束/取消）+ B→C 取消归零 + 重新加入建新生产者**，并跑出负对照红轮（详见工作记录 [61b28a71-ee28-40cb-afe3-91d9f261ec43（归档索引）](../../history/archive.md#source-a73389884afc3e9764376945a864fe6c875baf86) 的 [offline-validation（归档索引）](../../history/archive.md#source-afc1d608aa9caf2d7deac61fcae9e2e6cfb8994b) §3、§5），另新增「改名后 section 再发射不回退旧名」永久回归（§11）与「失败身份按 `LibraryId` 判同」永久回归（§12）；旧「相等值被相等性合流」的缺口在该加强版中不再存在。首载每库 2 次 collection 入口仍是「预读 `first` + 长期观察」的有界常量，本批**未**收敛为 1；两次订阅仍不表示两次 HTTP。

### 手动刷新入口与输入分派

依据 [手动刷新报告](../../fix-reports/manual-refresh-three-platform.md)及 [ADR-0043](../../adr/0043-manual-refresh-three-platform.md)，在 `be7bb840` 核对共享组件与搜索接线：Touch用下拉，Pointer/Remote用F5/Menu的KeyUp；按键生效依赖组件位于焦点传播路径，不是全局快捷键保证。按钮在刷新中禁用，但按键分支本身不检查isRefreshing，重复刷新仍由Holder语义守卫承担。

页面自放按钮时关闭默认浮层；不恢复早期所有页面右上角统一按钮。搜索/聚合搜索没有整页刷新包装及holder.forceRefresh接线，但聚合搜索当前用YanamixRefreshButton调用单服务器retryPartition；不能把“无整页刷新”误读成删除分区重试。旧Favorites/Details等“实时端点无条件load”分类已由Resource/缓存策略细化，保留内容不等于抹掉lastFailure或宣布刷新成功。三平台编译/holder测试与真实触控、键盘、TV目视验收分开，本批不补跑界面。

### 单服务器媒体库首载与长期订阅

2026-10-03任务材料补核（`2e4b0763`）：manual-refresh目录六文件全文，原PRD称九页、设计表含十holder、实施写Search(+AggregateSearch)，数量不强行统一。原“右上浮层所有页/实时端点无条件load”已按前述后续接线与Resource契约收窄；单服搜索缺少提交守卫和拒重入的差异沿本页后续段保留，不用旧done或七模块绿关闭。

旧设计一处要求Remote不夺焦，另一处要求出现即FocusRequester取焦；当前Pointer/Remote分支确有LaunchedEffect(Unit).requestFocus。一次请求只对应本次分支挂载，不证明跨InputMode/双live页面只取焦一次，组件也没有独立activeRoute可见性判据。KeyUp仍不检查isRefreshing；按钮禁用不能代证键重复触发或Holder门控。真实F5/Menu、下拉、TV焦点和浮层遮挡原未验保持，不能把“已组合”当唯一可见页面保证。

依据[首载历史提案](../../stages/changes/stage-8-library-first-entry-loading-optimization.md)、[失败保留决定](../../adr/0062-library-partial-refresh-failure-keeps-cached-content.md)，在 `d6a16d29` 核对 LibraryStateHolder 的 load/startCacheObservation/resolveAttribution：

- watchHistory 与 libraries→偏好 reconcile→各库 browse 链并发；browse 按 orderedLibraries 创建任务并按输入顺序收结果，不按完成顺序重排。包含隐藏库，以支持本次加载后纯本地改变分类显隐；它是页面现有 rail 查询，不是整库预取或新并发上限。
- 首载与后续观察由同一加载代的 `LibraryObservationSession` 持有：history、libraries 和初始各 rail 各建立一次 producer，保持首读的 Default/ForceRefresh 策略。首次满足 `value != null || !isRevalidating || lastFailure != null` 的 Resource 完成 initial Deferred，collector 在该次消费内等待 commit gate；偏好对齐、全部 rail 首份读取和归属解析完成后，Holder 无挂起原子提交共享快照，再释放 gate。后续值、失败和 revalidation 终态继续从原 producer 顺序消费，不重复处理首份、不以 `first` 取消并重新建立回源，也不增加事件缓冲、shareIn、conflate 或 debounce。
- producer 是代级 session 的子 job，不是首载有限归约或 libraries 单次回调的无限子协程；因此不阻止首载方法返回，也不因库清单再发射重建全部 rail。换代取消整会话并清表；rail 仍按 LibraryId 增删，改名继续使用当前元数据。有限 Flow 正常结束后保留该成员的已完成记录，直到移除/重新加入或新加载代才建立新 producer。初始空库清单提交 Empty 后继续观察，后续新增库能恢复 Content；首载无法形成可展示快照的失败仍走既有 Error/旧内容 Partial，并取消未提交会话。
- 首份 revalidation 标记随该 producer 保留，后续终态成功可清除相同来源错误；失败保留 Resource.value 或已提交旧内容，并暴露 Partial/Degraded。首载 gate 之前的更新不写共享分类、归属 map 或内容快照；换代与成员取消后的迟到结果不允许提交。首载原子归约不等于之后所有 rail 永远成批更新，也不把跨服务器渐进骨架规则套到此页。上文 2026-10-03/13「首载每库两次」是旧实现的时点结论，本条替代当前实现契约，测试和证据归 [启动重构 Task B（归档索引）](../../history/archive.md#source-6d8cd1b2a36c41ac012cb0a0e1bfe0dde65c1284)。
- 旧“全部分区失败必定整页 Error”已由失败保留规则收窄：失败 rail 保留 Resource.value 或上轮 items，并标 Degraded；只有没有可用 rail 内容且有错误才进入 fail 分支，内容态刷新仍可保留旧内容为 Partial。合法空结果不是失败，Partial 不用来伪装尚在加载。
- 不恢复“当前无隐藏分类就跳过 attribution”：同次加载后仍可本地隐藏分类，历史变异已否决该捷径。归属解析串行去重，失败/无归属的条目保留，不称过滤成功；不得为迁移新增并发解析、吞错或零网络保证。
- 区分目标与核对范围：最终 generation 检查保护 Holder 共享 map/快照提交，但 resolveAttribution 的循环内部没有逐条 generation 检查，抗取消返回后的后续调用不能据此保证不会发生；已进入 Repository 的偏好/归属写也不能由 Holder 事后回滚。该边界未运行复现，不声称旧 AC 已在全部交错下成立。
- 网络扇出、repository 写 mutex 与生产 Desktop driver 写锁是不同层。旧[并发存储失败报告](../../fix-reports/stage-8-library-storage-concurrency-failure.md)只证明当时单仓储锁修复；当前 SerializedWriteSqliteDriver 的同实例写协调是后续机制，不代表跨 driver/进程或 Android 也通过相同验证。

同 route 换用户的 remember key、抗取消后续副作用、首帧/视觉收益及所有平台仍需专项验证；本批不恢复旧 Stage 门禁或重启 Option B 渐进首屏方案。

### 季按钮在本地优先架构下的当前边界

依据 [ADR-0063](../../adr/0063-details-season-userdata-favorite-watched-and-unplayed-count.md)及后续本地写队列/成员决定，在 `e156acaa` 定向核对 DetailsStateHolder、DetailsUiState 与 SeasonRail/SeasonCard：

- 上文 write + truth read 规则只适用于实际拥有这两步的操作；旧季任务及下文季重读示例是历史场景，不代表当前 toggleSeasonWatched 仍等待服务端。当前只向季 MediaRef 入队，成功后记录 mutation version、设置本地 override 并清 in-flight；不在该方法主动重读详情，也不逐集发写请求。成功表示本地持久化，远端重放由同步器负责。
- 全 rail watched guard 和目标 spinner 仍存在，但覆盖本地操作窗口，不是远端 HTTP/级联确认窗口。favorite 与季选择独立可用；收藏也只操作季本身。seasonWatchedRefreshError 字段及“写入 + 服务端真值重读”的旧 KDoc 仍在，不据字段存在声称该错误路径当前可达，也不为迁移删除字段或既有 UI 文本。
- watched 显示优先用季 override，其次季自身 watchedState；未看数量来自 data 层的有条件派生或已有季计数，不由 UI 遍历集计算。当前 explicitlyUnwatched 为“override 为 false **或**基础状态为 Unwatched”，数量显示只检查它与 count > 0，没有另检查 !watched。因此 override=true、基础仍 Unwatched 且计数为正时，静态表达式允许已看图标与数字同时出现，与旧 ADR 的 watched 优先目标存在差异；未运行 UI 复现，不宣称已修。
- 原研究的 value 比较合并规则不能覆盖两次切换回原值的情况；现行通用要求仍按 mutation version 判断。旧选择保持、焦点归还和截图证据保留在来源；本批未重跑桌面组合、截图、真机或验证全部交错。不得从旧季 AC 已勾选推导这些当前场景已通过。

### 外部集收藏事件与可见性重读

依据 [P5i（归档索引）](../../history/archive.md#source-74f95a6956685d7dd487ec761b71110858168bb1)及 [P5j/P5k（归档索引）](../../history/archive.md#source-e5c976c620a0a43d2ec0f972e2bf997442153da2)，在 `53ad8ba2` 定向核对 DetailsStateHolder 的事件/可见性/Resource投影与两条外部收藏测试：先排除其他服务器，再匹配详情自身或当前 Content.detail 已知的 Episode/Season ID。命中只置脏，不立即重读；onVisible 在未刷新且无季已看操作占用时保留内容发起重读，季操作占用时保留脏标记。这不是“任何子资源事件都强制重新加载”，也不能外推用户切换或所有事件交错已验证。

当前 favoriteMutationVersions 仍分别记录根/季/集键，但 mergeFavoriteChangesSince / FavoriteSnapshot 只见定义，无活动调用；不能用这段死辅助逻辑解释当前两集值互换，也不因此删除通用 mutation-version 约束。当前完整详情仍优先于摘要；按MediaId乐观写与外部事件置脏是两条路径。P5k的正向测试验证返回重读次数及新标题，负向测试验证无关ID不重读，均未构造“交替操作两集＋首帧/后续发射＋动画”的完整场景。

历史快照的 effective/committed 两组值恰好对应用户两帧描述，只能支持候选解释，不能证明哪次Resource发射造成变化。P5j后文仍标该时序为推测；外部事件修复、日志增强和后续人工收口不将它自动变成已观测或已修复。必要证据应关联同一构建的逐次载荷/媒体身份/时刻，不把动画同时结束当因果；本批未采集运行数据。

### 收藏主查询与隐藏分类辅助读的策略分开

依据 [P5p .7（归档索引）](../../history/archive.md#source-7d7c6b4c13fd383992a7e9bccbe78dd5613a74bb)、[ADR-0054 v1.1/v1.2](../../adr/0054-favorites-cache-first-and-episode-attribution-columns.md)，在 `55913c1e` 定向核对单服务器FavoritesStateHolder及三条策略测试：收藏主查询仍按外层Default/ForceRefresh等策略，隐藏分类的库清单辅助读固定CacheOnly。辅助读缺失/失败仍显式失败，不跳过过滤让隐藏内容泄露；不能把“主查询该联网”推成所有辅助输入也必须联网。

无媒体结果直接返回；有媒体时先读偏好和缓存库清单，再判断隐藏集合是否为空。隐藏非空时，Episode按seriesRef、其他不能直接确认顶层库的条目按自身ref解析，单次发射内复用resolutionCache；归属解析仍可能联网，Success(null)保留条目而Failure使该次过滤失败。因此库清单CacheOnly不保证整个过滤链零网络，离线本身也不保证所有缺失材料都能成功。

P5p三条测试使用已知库归属的Movie或明确库Miss，证明该策略分离与隐藏过滤，不覆盖所有Episode/未知归属路径。其报告“聚合无此过滤”仅是当时在Route文件的检索，后续ADR v1.2已记录聚合用例层相同缺陷与收敛；不据Route零命中否定下层过滤。聚合现行链路按既有专题读取，本批不重验BR.2或重启旧事件总线方案。

### 聚合收藏与详情主体的后续收敛

依据 [分支收尾 §9.7–9.9（归档索引）](../../history/archive.md#source-38454e442b3369d35efa95f3048b75697c73bbf7)、[详情主体决定 §6/§7](../../adr/0047-details-episode-card-favorite-watched-and-progress-overlay.md)，在 `50dfa683` 定向核对 RealAggregateContentUseCase、DetailsStateHolder/DetailsUiState 与覆盖断言：

- 聚合收藏的 observeFavorites 与 favoritesPartition 都将隐藏分类库清单辅助读固定 CacheOnly；主查询和 awaitOnce 仍用外层策略。过滤失败发 value=null 与真实失败，不放行隐藏内容。归属 resolver 仍可能联网，不能宣布完整过滤链零网络；继续观看两个入口仍传外层策略，本次收藏修复不自动覆盖它们。
- 主已看按钮读 `detailWatched`，写 `detail.ref`；选集/选季只改变播放目标。只写一个主体意图，不枚举后代或新增本地级联；本地成功不证明服务器后代均已改变。季/集按钮各有自己的对象和覆盖，不混成主体状态。
- 主体覆盖表示本地写成功后尚未被资源确认的布尔值。完整详情与摘要两条重投影入口都仅在同一 detail.ref 下继承；watchedState 非空且 `(status == Watched)` 等于覆盖时释放。null 不是未看确认，InProgress 按 false 比较；资源先到而写函数后返回时也做该确认。释放后相反资源必须正常显示，其余字段继续更新，不冻结整份 Content。
- 这里的“确认”是资源值匹配，不是服务端 ACK、响应时间或 mutation token 证明；不添加计时器、延迟或强刷。当前 toggleWatched 在挂起返回后取最新 Content，未在该点比较捕获 detailRef 或版本；同主体重投影规则不能外推为任意换主体/并发点击都已具备提交隔离。本批只登记静态边界，未复现竞态、未改代码。

F2a 首轮遗漏摘要入口，后续 run-02 才补齐；其日志只证明同步写往返，不含按钮逐帧数据。用户“没有发现回跳”仅覆盖已走场景，不将七项人工清单、Android 或全部服务器自动标为通过。

### 详情主体专项的测试入口与版本边界

依据 [F2 主体目标报告（归档索引）](../../history/archive.md#source-0cf8fe317fada0c8806bc9ecfde307e4c5a11e48)、[F2a 覆盖交接报告（归档索引）](../../history/archive.md#source-69ced8dad5d3eef6e816b391a0c93976bb789ed7)，在 `eb2a7a96` 核对相关 Holder 用例、Hero 两测试与页面主按钮接线：

- 用根/集相反状态分别验证显示与实际写入ref；页面按钮测试只验证主按钮语义和回调，不能代替Holder写入断言。无障碍文案按锁定语言选择，不用季/集按钮冒充主按钮。延迟写入中切集仍是同一主体，不证明跨主体或多次并发写入隔离。
- `summaryEmissionDoesNotRevertSuccessfulMovieWatched` 已先取得完整详情，只推进摘要流会让combine使用旧完整详情重投影；它不覆盖 `fullDetail == null` 的摘要态分支。run-02两例通过门闩阻住完整详情，先断言hasFullDetailFields=false、新摘要标题生效，再放行旧完整详情，最后由新完整详情确认并释放覆盖。
- 上述摘要态两例都由完整详情完成确认，没有独立测试“仍停在摘要态时，仅新摘要确认便释放”的分支。生产摘要入口已有该判据，不能据此说它没有实现，也不能把静态代码当额外已执行测试。InProgress按false匹配属于既有判据，不把Watched/Unwatched样本扩称覆盖所有状态。
- 覆盖交接测试还需区分写先完成/资源先到、null不确认、释放后相反状态正常显示，以及新字段照常更新；采样序列不是设备逐帧记录。测试中的本地成功与资源投影均不等于服务器后代级联已验证。

版本说明：当前DetailsStateHolder及这批Holder/Hero测试相对交付提交28ba41f1未变；DetailsUiState后来新增版本名上下文，DetailsScreen及其他页面文件也有后续改动，当前主按钮仍接detailWatched。本批未重跑UI，历史113/121/123例及主审75/85例不作为当前整个详情模块的验证结果。ADR-0065背景表中的旧字段名保留历史身份，不为迁移批量改名。

### 详情预览轴与单服搜索的实际边界

2026-10-03在`ae7c9001`审定[详情预览报告](../../fix-reports/stage-8-details-episode-preview-selection.md)、[四项体验报告](../../fix-reports/stage-8-details-four-experience-fixes.md)及[页面加载调查](../../fix-reports/stage-8-page-entry-loading-state-investigation.md)，定向核Holder与现有断言，不重写旧业务验收。

- selectedEpisodeRef是显式选择，playbackTargetRef是预览/播放目标；无续播时可预览首集而卡片不选中，外部有效指定集/续播目标可初始选中。切季用季简介并清显式集，切集用集简介；当前页面第一次点未选中集只选择，再点已选中集才onPlay。主已看只写detail.ref，选季/集不改变主体状态；旧报告“标记已看必须跟预览目标”已被主体决定替代。Source偏好、datasource轨道ID和真实协商规则归[播放契约](../../architecture/playback.md)。
- 完整详情与摘要combine投影仍遵守完整度优先；选轨轴只在同一非null目标继承。dirty返回保留轨道而不主动再次协商，forceRefresh显式重新协商并暂留旧真值；一次性renegotiate/preserve意图在首个终态后清掉，后续SQL发射不是另一轮手动刷新。不能由旧“同目标永不倒退/返回请求1→0”推导所有刷新都零请求或任意失败均成功。
- **局部选轨重试仍存在**：resolveTracksFor先取消旧job、读cachedSources，再循环读取持久选择与resolvePlayback；两种DomainResult.Failure共用failureCount，到3次失败即Unavailable，实际只等2s/4s，30s只是共享曲线最大值，不是每轮必等待。当前该循环没有瞬态错误资格谓词，不能用通用分区分类表声称它已只重试网络/5xx；也不能由Emby通用传输不重试反推此UI循环不存在。取消和目标ref守卫不等于独立请求generation或同目标往返全部交错已验。
- selectSeason/selectEpisode清tracks/sources等字段时没有显式清cachedSources；若新目标缓存miss，commitCachedTracks直接返回，displaySources仍可能读到旧缓存字段。这与“每个选轨字段只属于当前目标”的要求有差异。真详情投影换目标的清空测试使用真sources，不能代证这两条选择入口携缓存预览时的清空；本批只登记静态边界，未复现UI或改代码。
- **单服搜索尚未落实完整请求归属**：SearchStateHolder的search/切范围/selectSuggestion/forceRefresh仍裸scope.launch，load结束无query/generation校验；updateQuery变空不取消旧搜索，forceRefresh也没有isRefreshing拒重入。旧请求可在静态路径上提交捕获的query/结果，不能将本页latest-wins通用要求当作这条实现已经满足。失败回退用请求开始时Content，成功重建Content会复位filter/sort；不据顺序刷新测试承诺保留所有新筛选或抗取消交错。建议加载只更新suggestions字段，是另一条生命周期，不等于正式搜索已受同一代号保护。
- 搜索可见分类辅助读失败当前返回原结果，单条归属解析失败视为未知并保留；这与收藏辅助读显式失败的后续契约不同，不借迁移统一为严格过滤或声称隐藏内容绝不会泄露。聚合搜索现有扇出/分区token按既有专题，不把单服缺口推广成所有聚合链路，也不按旧聚合注释恢复另一份过滤规范。

调查的400ms pop重入竞态仍是未复现推断：当前entryHolder按route值复用、延后dispose按同键移除，没有据此验证重新占用守卫。旧立即取消测试和后来代码各守版本，不把它变成已复现故障或授权修改导航生命周期。上述差异不自动转为业务任务。

## 4. Validation & Error Matrix

| Event | Required state behavior |
|---|---|
| Query/filter/target changes | Cancel old main job; old result cannot commit |
| Force refresh during refresh | Do not launch a duplicate |
| Refresh succeeds | Replace relevant content and clear refreshing |
| Refresh fails with existing content | Preserve old content and clear refreshing |
| Tab changes during refresh | Clear page refreshing and load/reuse the selected tab |
| Old server card fan-out completes | Ignore when generation is stale |
| Server skeleton initialized | Enter Content immediately with every server visible |
| One server completes | Replace only that server partition; preserve order and peers |
| One server failure | 先按错误类型、Resource/CachePolicy 与分区 token 判断是否重试；不符合时直接保留内容并 Degraded |
| One server deterministic failure | Commit that partition Degraded without automatic retry |
| Mutation runs while load is replaced | Mutation remains owned by its mutation coroutine |
| Mutation starts while an older load is active | Invalidate/cancel the old load before the mutation write; old result cannot clear mutation loading or commit content |
| Write succeeds, truth read succeeds | Commit server truth while preserving valid latest selection and newer mutation versions |
| Write succeeds, truth read fails | Preserve Content, clear mutation loading, expose refresh-stage failure, mark dirty; do not repeat write |
| Another mutation toggles twice during truth read | Final local intent is merged because its mutation version changed, even when its value equals the start value |

## 5. Good / Base / Bad Cases

- Good: search query B starts while query A's fake ignores cancellation; A completes later but generation prevents it from replacing B.
- Base: one load completes normally and commits Content.
- Good: a season watched write succeeds, its detail read is pending, and the user toggles favorite twice. The final favorite value wins because the favorite mutation version changed twice; the older detail response cannot overwrite it.
- Bad: `scope.launch { load(...) }` at every entry without Job ownership.
- Bad: setting `isRefreshing=true`, cancelling that job on tab switch, and expecting code after the suspended call to clear the flag.
- Bad: after a mutation, rebuilding Content from the server response plus the mutation-start snapshot. It loses selections and writes completed while the read was in flight.
- Bad: detecting concurrent mutations only with `currentValue != startValue`; an even number of toggles returns the same value and escapes detection.

## 6. Tests Required

- Use cancellation-resistant or deferred fakes to complete old requests after new requests.
- Assert selected query/tab/target and final Content match the newest intent.
- Cover refresh success, refresh failure with old content, duplicate refresh guard, and refresh-then-tab-switch.
- Mutation-triggered truth reads must cover: old load cancellation, duplicate mutation guard, competing refresh guard, write failure without read, write success + read failure, dirty read-only recovery, commit-time selection preservation, and a double-toggle interleaving whose final value equals its start value.
- Fan-out holders must test or statically verify generation reaches the final update functions, not only the network return site.
- Progressive holders must assert the skeleton is visible before a slow partition completes, a fast partition updates independently, and a target retry does not reset peers.
- Favorites retry identity must include both tab and server; switching tabs must reject a late partition update from the previous tab.
- Use a cancellation-resistant fake to start retry A, replace it with retry B, complete B, then complete A. Assert A cannot overwrite B or remove B's Job ownership.
- For combined display projections, cover every projected state with both a pure projection assertion and at least one production-layout render assertion for failure states. The render test must prove the message/action path does not require data that only exists in a different source state (for example candidates available only in `Ready`).

## 7. Wrong vs Correct

### Wrong

```kotlin
fun selectTab(tab: Tab) {
    state.value = state.value.copy(selectedTab = tab)
    scope.launch { load(tab) }
}
```

### Wrong: await every server before Content

```kotlin
val partitions = requests.awaitAll()
state.value = Content(partitions)
```

### Correct: reduce one server update at a time

```kotlin
updates.collect { update ->
    if (generation != loadGeneration) return@collect
    when (update) {
        is ServerPartitionUpdate.Initialized -> state.value = Content(update.value.partitions)
        is ServerPartitionUpdate.Updated -> replacePartition(update.partition)
    }
}
```

### Correct

```kotlin
fun selectTab(tab: Tab) {
    state.value = state.value.copy(selectedTab = tab, isRefreshing = false)
    val generation = ++loadGeneration
    loadJob?.cancel()
    loadJob = scope.launch { load(tab, generation) }
}
```

### Wrong: merge by start value

```kotlin
val changed = latest.favorite != favoriteAtRequestStart
val committedFavorite = if (changed) latest.favorite else response.favorite
```

### Correct: merge by mutation version

```kotlin
val versionAtStart = favoriteVersions[itemId]
val changedDuringRead = favoriteVersions[itemId] != versionAtStart
val committedFavorite = if (changedDuringRead) latest.favorite else response.favorite
```
