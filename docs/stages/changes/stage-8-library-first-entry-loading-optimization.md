# Stage Change Proposal：媒体库首次进入全屏 Loading 优化

- 日期：2026-08-27
- 分支：`perf/page-transition-jank`
- 变更等级：**中变更起步，若采用分阶段首屏提交则升级为大变更**
- 状态：**Phase 0 / Phase 1 已完成；Phase 2 已废弃 / Superseded；Phase 3 未启动**
- 范围：Stage 8 缓存 / 页面数据加载链路
- 非范围：页面转场帧耗时、C1/C2 探针、导航动画、分区浏览缓存键对齐

## Problem

媒体库首次进入时，即使 `cache-first` 已能从本地缓存立即返回数据，页面仍可能保持全屏 `Loading` 较长时间。原因不是缓存命中后又等待网络，而是 `LibraryStateHolder.load()` 在所有阶段完成后才一次性提交 `Content`：

1. `watchHistory`；
2. `libraries`；
3. 分类偏好读取、`reconcile` 及可能的偏好回写；
4. 按分类顺序逐个 `browse`；
5. 继续观看 / 推荐候选的归属解析（`resolveAttribution`）；
6. 推荐定稿池生成与最终状态提交。

已核实代码符号（行号会随本提案实现移动）：

- 初始状态和启动：`LibraryStateHolder._state`、`LibraryStateHolder.init`、`startLoad`
- 主加载：`LibraryStateHolder.load`
- 逐条归属解析：`LibraryStateHolder.resolveAttribution`
- 缓存命中立即返回、SWR 后台刷新：`CachingMediaRepository.cachedLoad`、`launchBackgroundRefresh`
- 当前 Holder 构造 key 未包含 `activeServerUserId`：`App.kt` 中 `libraryHolder = remember(...)`

## Why It Matters

- 当前 cache-first 主要解决了“网络等待”，但不能消除“Holder 在最终提交前仍是无载荷 `Loading`”这一状态门槛。
- 各分类 `browse` 目前串行执行，首次进入耗时近似所有请求耗时之和。
- `resolveAttribution()` 是首屏最后一个悬挂点；它会对未命中本地归属缓存的条目逐条调用仓储。
- 该页面的推荐、继续观看过滤和动态主题依赖同一份 sections/history 快照。任意提前提交都可能造成推荐重排、hero/主题二次变化或隐藏分类内容泄露。

## Invariants

实现必须保持以下既有契约：

1. `reconciled.orderedLibraries` 是 section 顺序权威；网络完成顺序不得改变展示顺序或推荐稳定排序。
2. 所有顶层库（含隐藏库）都要读取 `browse`，因为分类弹窗和推荐候选依赖完整集合。
3. `watchHistory` 与 sections 在生成推荐定稿池前必须来自同一代快照；当前 `Partial` 表示“部分失败终态”，不是“仍有分区正在加载”。
4. 初次加载 / 错误重试失败仍可进入整页 `Error`；已有 `Content/Partial` 的刷新必须保留旧内容并清除 `isRefreshing`。
5. attribution 失败继续沿用“无法确认归属则保留，不误伤”的语义，不得把失败静默变成过滤成功。
6. 所有并发子任务必须是 `loadJob` 的结构化子任务；`loadGeneration` 必须传递到最终 reduce，旧代不能提交状态、Holder 共享快照或在已知被取代后启动后续副作用。已经进入 Repository 的挂起写由该 Repository 的取消 / 事务语义决定，Holder 无法事后回滚。
7. 不新增固定超时、并发数量上限、重试上限、条目截断或根页整库预取。

## Options

### Option A：只做结构化并发，保持最终原子提交（推荐第一阶段）

- `watchHistory` 与 `libraries → preference/reconcile` 链并行。
- `reconcile` 完成后，各库 `browse` 使用结构化 `async` 并发，但按输入索引 `awaitAll` 还原 `orderedLibraries` 顺序。
- attribution 仍在 watchHistory 与所有 sections 汇总后执行。
- 推荐定稿池、`allSections`、`allWatchHistory` 和 `UiState` 继续一次性提交。

优点：不改变 `LibraryUiState`、页面渲染和缓存快照契约，回滚边界小；主要收益是缩短全屏 Loading 时长。

风险：如果缓存命中本身很快，页面仍会保留一次最终提交前的 Loading；它解决“等得久”，不解决“仍有全屏 Loading”本身。

### Option B：在缓存结果可用后分阶段提交首屏

新增“内容 + 未完成分区”状态形态，先提交已完成且可安全展示的缓存内容，再逐步填充 sections/history，并在最终快照齐备后生成推荐定稿池。

必须重新定义：

- `LibraryUiState` 中 Loading、Partial、Content 的边界；
- 推荐区在 history 或 sections 未齐时是否隐藏、冻结或使用旧定稿池；
- 隐藏分类归属尚未解析时是否允许展示；
- 分阶段提交期间动态主题和 hero 是否允许更新；
- 刷新、重试、切服和 generation 取代时如何回滚中间态。

该选项会改变现有首屏原子快照决策，属于独立大变更，不能直接复用当前 `Partial`。

### Option C：把 attribution 完全移出首屏关键路径（已废弃 / Superseded）

原计划是在当前偏好没有隐藏分类时直接跳过所有 attribution 请求；存在隐藏分类时，再评估批量归属接口或“待确认归属”状态。

2026-08-27 变异验证证明该条件不成立：分类管理弹窗允许用户在**同一次加载后**本地隐藏分类，且退出弹窗只基于 `allWatchHistory` 与既有 `itemLibraryById` 纯本地重组，不重新发 attribution。若初始“全部可见”时跳过解析，随后隐藏分类会让 `libraryId` 缺失或指向子文件夹的电影、以及按 `seriesId` 归属的剧集无法被过滤，造成隐藏分类内容泄露。联合测试中快速路径新测试通过，但 `continueWatchingFiltersMoviesAndEpisodesAndPreservesUnresolved` 与 `continueWatchingResolvesMovieWithUnreliableParentViaAttribution` 同时失败。因此当前实现必须在加载期继续完成 attribution；若未来要移出关键路径，必须先重设计本地分类切换时的归属数据来源。

## Decision（提案）

建议分四个独立提交推进：

1. **测试基线**：扩展 `LibraryStateHolderTest` 的 fake，为 `watchHistory`、`libraries` 和每个 library 的 `browse` 提供独立 gate / start signal；先写并发启动、乱序完成、旧代 fan-out 不提交的红测。
2. **并发读取**：仅在 `LibraryStateHolder.load()` 内使用结构化并发，保持最终 attribution、推荐和 UiState 单次原子提交；不改 UI state 类型。
3. **已废弃 / Superseded：无隐藏库快速路径**。实测与“同一次加载后可纯本地隐藏分类”的既有契约冲突，不实施；attribution 继续位于最终原子提交前。
4. **分阶段首屏（另立大变更）**：若并发后仍无法满足“进入即看到内容”，再单独创建 Stage Change Proposal，重新设计首屏状态模型和推荐/主题一致性。

此外，`activeServerUserId` 未进入 `libraryHolder` 的 `remember` key 是独立的身份正确性议题。应先补 App 层测试确认：用户身份变化时旧 Holder 不得继续消费新用户的刷新事件；不要把该修复隐藏在并发提交中。

## Implementation Plan

### Phase 0：红灯测试与测量边界

- 为每个独立输入增加可控 gate，证明当前实现确实串行阻塞。
- 记录状态提交顺序、请求开始顺序、sections 最终顺序、推荐顺序和 attribution 调用次数。
- 不引入页面性能探针；测试只观察 StateHolder 的公开状态和 fake repository 调用。

### Phase 1：结构化并发读取

- 使用 `coroutineScope` / 结构化 `async`，所有子任务受 `loadJob` 取消。
- `watchHistory` 与 `libraries` 并行；`libraries` 成功后在同一代内执行偏好 reconcile。
- 各库 `browse` 并行执行，按 `reconciled.orderedLibraries` 索引收集结果。
- 任一库失败只加入对应 `LibraryLoadFailure`；至少一个 section 成功时保持 `Partial` 语义，全部失败仍 `Error`。
- generation 校验覆盖每个子任务返回、偏好回写前后、attribution 完成后和最终 reduce；attribution 先写临时映射，当前代校验通过后才合并进 Holder 共享 map。

### Phase 2：无隐藏分类的 attribution 快速路径（已废弃 / Superseded）

- 不实施条件跳过；加载期继续解析可能在后续本地隐藏分类时需要的归属。
- 若未来要批量化或延迟归属解析，先在 `MediaRepository` / datasource 层建立明确契约，并保证分类弹窗退出后的纯本地过滤仍有完整归属数据，不在 feature 层拼接请求。

### Phase 3：首屏分阶段提交（单独立项）

- 先完成状态模型、推荐/主题一致性和隐私边界设计，再实现。
- 不把“仍在加载的 sections”伪装成 `Partial.errors`，不将缺失结果默认为空列表。
- 为每个中间状态补生产布局渲染测试和推荐定稿池一致性测试。

## Acceptance Criteria

- 在三库 fake 中，`watchHistory` 与 `libraries` 可同时开始；三库 `browse` 可同时开始。
- 无论按 A→B→C 还是 C→A→B 完成，最终 sections 和推荐顺序均保持 A→B→C。
- 旧 generation 的抗取消子任务在新一代完成后不得提交 `state`、更新 categories / 共享归属 map，或在已知被取代后继续启动偏好写 / attribution；已进入 Repository 的偏好写依赖其取消 / 事务语义。
- 一库失败、一库成功时保留成功 rail，并保留精确 `LibraryLoadFailure(source/libraryName/message)`。
- 初次加载仍保持当前 `Loading/Partial/Content/Error/Empty` 语义；本阶段不新增渐进 Loading 状态。
- attribution 保持现有调用与失败保留语义；本地隐藏分类的电影/剧集过滤测试全部通过。
- 缓存静默重读、force refresh 保留旧内容、推荐定稿池与 DataChangeBus 事件测试全部通过。
- `activeServerUserId` 变化的身份行为得到独立测试结论后，才能决定是否实施 Holder key 修正。

## Validation Commands

使用 Windows Android Studio JBR 与 `gradlew.bat`：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:feature:library:allTests
```

并在实现阶段补跑受影响模块的 `allTests` 与编译任务；本提案阶段不要求页面运行时性能实验。

## Rollback / Stop Conditions

- Phase 1 若发现结构化并发无法在现有 `MediaRepository` seam 保持 generation / cancellation 语义，停止并先扩充测试 fake，不引入非结构化 scope。
- 若并发后出现推荐顺序、隐藏库过滤、偏好回写或静默重读回归，回滚 Phase 1。
- 若目标是“首帧立即有内容”而非“缩短等待”，停止沿用本提案，另立 Option B 的大变更方案。
- 不以平均耗时下降作为唯一验收；必须同时满足顺序、错误、隐私和旧代隔离契约。

## Related Evidence

- `docs/stages/changes/stage-8-page-entry-cache-first-first-paint.md`
- `docs/fix-reports/stage-8-page-entry-loading-state-investigation.md`
- `docs/stage-follow-ups.md` Stage 8：媒体库失败语义、分区首次 MISS、切服旧内容保留
- `.trellis/spec/frontend/request-ownership.md`
- `.trellis/spec/backend/network-retry-cache-governance.md`

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-27 | v1.1 | 将 Option C / Phase 2 标记为已废弃，执行范围收敛为测试基线与结构化并发 | 条件跳过 attribution 会破坏同一次加载后分类弹窗的纯本地隐藏过滤；联合变异验证使两条既有过滤测试失败 |
| 2026-08-27 | v1.2 | 完成 Phase 0/1，并补充旧代 attribution 临时结果提交与偏好写取消边界 | 独立审计发现 attribution 原实现会在 generation 校验前写共享 map；外部 Repository 写一旦开始无法由 Holder 事后回滚 |
| 2026-08-27 | v1.3 | 串行化共享 YanamixCache 的 repository 写事务，保留网络 fan-out | 结构化并发使不同 browse identity 同时在单一 JdbcSqliteDriver 上开启 transaction，稳定触发 SQLite 嵌套事务错误 |

## Implementation Record

- `watchHistory` 与完整 `libraries → preference/reconcile → browse` 链在同一 `loadJob` 内结构化并发；慢 history 不再阻塞 browse 启动。
- 所有 library browse 同时启动，按 `orderedLibraries` 输入顺序归约；sections、错误与推荐定稿顺序不受完成顺序影响。
- library 分支在汇合前只返回局部快照，不写 `cachedLibraries` / `_categories`；当前 generation 确认后才提交 Holder 共享字段。
- attribution 返回本次局部解析映射，generation / state 校验通过后才 `putAll`，旧代迟到成功不会污染新代归属缓存。
- 保持最终 `Content/Partial/Error/Empty` 原子提交；未新增 UiState、超时、并发上限、重试或预取。
- 2026-08-27 后续修复：结构化并发暴露共享 `YanamixCache` 单一 JDBC driver 的跨 identity 写事务冲突；已在 `CachingMediaRepository` 写临界区增加 mutex。网络 fan-out 保持并发，详见 `docs/fix-reports/stage-8-library-storage-concurrency-failure.md`。

验证：

- `initialLoadStartsWatchHistoryAndLibrariesConcurrently`
- `libraryChainReachesBrowseWhileWatchHistoryIsStillPending`
- `initialLoadStartsAllLibraryBrowsesConcurrentlyAndKeepsLibraryOrder`
- `concurrentBrowseFailuresKeepLibraryOrderInPartialErrors`
- `supersededBrowseFanOutCannotCommitOrContinueIntoAttribution`
- `supersededAttributionCannotPopulateSharedOwnershipMap`
- `supersededAttributionCannotReplaceCategorySnapshotBeforeContentCommit`
- `:shared:feature:library:allTests`
