# ADR-0051: 数据仓储读写离开调用方线程（`storageContext`）

## Status

Accepted（2026-08-24）

Builds on ADR-0045（缓存身份与快照语义）、ADR-0041（数据变更总线 + SWR）、ADR-0033（Nav3 与 holder 生命周期）。

调查依据：`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md` §六。

## Context

`CachingMediaRepository` 的全部读写此前**没有任何调度器切换**——`shared/data/src` 全树
零 `withContext`（Grep 全量核实）。而它唯一的调用方是各页面 Holder，其协程作用域全部派生自
`App.kt:456` 的 `rememberCoroutineScope()`，即 **Compose 主线程调度器**：

- 根标签 Holder：`App.kt:467-492` 的 `pageScopeContextElement` 子作用域直接复用
  `appScope.coroutineContext`（`:465-466` 注释明说不新建 Job）
- 子页 Holder：`AppNavigationState(holderScope = appScope)`（`App.kt:493`）→
  `entryHolder` 的 `holderScope.coroutineContext + SupervisorJob(...)`（`AppNavigationState.kt:131-135`）

同时 `LogTrace` 的 `withNewTrace` 只是 `withContext(asContextElement(...))`，**不换调度器**
（`desktopMain/LogTrace.desktop.kt:13`、`androidMain/LogTrace.android.kt:13`）；
`AndroidPlatformModule.kt:104` 的 `readString` 那次 `withContext` 返回后即回主线程。

后果：**SQLDelight 的阻塞查询（`executeAsList()`）与 DTO→domain 映射跑在 UI 线程上。**
量级不可忽视：

- 分区浏览页的 `browse` 是**整库、无 `limit`**（`LibraryBrowserStateHolder.kt:216-225`，
  `PageRequest` 默认 `limit = null`），一次要读出并映射整个媒体库的条目行 + 图片行。
- 每个仓储方法额外走两遍 `readStoredSession`（`cachedLoad` 的 `:326` 与 `:363` 各一次），
  每遍 = `settingsStore.readString` + **全部服务器记录 JSON 反序列化** + `tokenStore.read`
  （`StoredSessionReader.kt:22-33`）。

而这段工作恰好发生在页面推入动画启动前后那几帧内（Holder 在目标页首次组合时创建、`init{}` 即
`scope.launch { load() }`）——与 `stage-8-page-transition-jank-ledger.md` 记录的 C1 / C2
两个长帧时间窗重合。台账 §一之三/一之四把 C1/C2 全部摊给「目标页真实内容」的组合 / 布局 / 首绘，
**从未把「主线程 DB 读」单列为分项**；其纯色地板档很可能连 Holder 一起排除了，故这项成本
一直藏在那个桶里。

## Decision

`CachingMediaRepository` 新增构造参数：

```kotlin
private val storageContext: CoroutineContext = Dispatchers.IO,
```

并让**所有对外方法的单一收口点** `withStorageErrorMapping` 在该 context 上执行整段工作：

```kotlin
private suspend fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> =
    withContext(storageContext) {
        try { block() }
        catch (error: CancellationException) { throw error }
        catch (error: Throwable) { DomainResult.Failure(DomainError.ExternalFailure(...)) }
    }
```

三个设计取舍：

1. **放在 `withStorageErrorMapping` 而非逐个缓存 helper**。它本是错误映射的收口点，
   与线程属两件事；但它同时是本类**每个**对外方法的唯一入口，放这里能一处覆盖、
   不会随新增方法漏改。网络路径一并进入该 context 无额外代价（Ktor 自行挂起，多一次 dispatch 可忽略）。
2. **参数化而非硬编码 `Dispatchers.IO`**。既有测试依赖 `runTest` 虚拟时间与
   ThreadContextElement trace 断言（`CachingMediaRepositoryTest.kt:675` 注释明确「使用
   `Dispatchers.Default` 而非 TestDispatcher，使 ThreadContextElement 能正确触发」），
   硬编码会让二者失效。
3. **类型取 `CoroutineContext` 而非 `CoroutineDispatcher`**，使测试可传 `EmptyCoroutineContext`
   停留在调用方调度器上——那与「本参数不存在」**严格等价**，从而保证这次改动对既有 226 个
   `:shared:data` 测试是零行为变化。生产值 `Dispatchers.IO` 由一个专门的测试单独钉住。

`refreshScope`（后台 SWR 刷新）本已是 `Dispatchers.IO`（`DataModule.kt:175`），不变。
DI 处不传 `storageContext`，用默认值（`DataModule.kt:170-179`）。

**不新增**任何超时、重试上限、条数上限或降级路径；`CancellationException` 仍先重抛，
符合 `.trellis/spec/backend/network-retry-cache-governance.md` §3。状态写回仍在 Holder 原调度器上
（`withContext` 返回即恢复），故 UI 状态提交的线程语义不变。

## Consequences

- 缓存命中路径不再阻塞 UI 线程；整库读这种最重的一次也移出主线程。
- 这是**唯一同时作用于两个问题面的改动**：既缩短「加载态可见时长」，也可能削掉台账 C1/C2 的一个
  未列分项。
- 多一次线程切换（每次仓储调用一次 dispatch），相对一次 SQLite 查询可忽略。
- 仓储方法体内不得再假设自己在主线程；本类原本也没有这类假设（无 UI 触碰）。
- 台账 §一之三 的 C1/C2 分摊表**不再可当作已穷尽分项**，已就地补记该口径缺口。

## Verification

- **Passed** — `:shared:data:desktopTest` 全绿（`CachingMediaRepositoryTest` 20/20）。
  含新增 `storageWorkLeavesTheCallerThread`：注入具名单线程调度器
  （`Executors.newSingleThreadExecutor { Thread(it, "yanamix-storage-probe") }`），
  用 `clock` lambda 作线程探针（它在 `withStorageErrorMapping` 内被调用），断言
  观测到的线程集合恰为 `{"yanamix-storage-probe"}` 且不等于测试线程。
- **Passed** — 既有 226 例零行为变化（fixture 默认 `EmptyCoroutineContext`）。
  含此前被多份 fix report 登记为 flaky 的
  `staleConsumersShareOneBackgroundRefreshPerCacheKey`，本轮通过。
- **未做 — 真机 C1/C2 前后实测**。本环境无法常驻挂 profiler、探针需人工在真机上反复往返导航
  （台账 §九 同一约束）。**这是本 ADR 的核心收益假设，尚未证明。**

### ✅ 已实测（2026-08-24，同一次坐下的单变量 A/B）

装置：临时开关 `StorageDispatcherExperiment`（`-Pyanamix.experiment.storageMainThread=1` 复原旧行为），
探针激活用视觉中性的 `blurDp.personPhoto=48`。两轮**同机、同一批设置、背靠背**，样本自带标注确认
唯一变量：两轮均为 `毛玻璃=开 媒体库取色=开 图片档位=Low`，仅 `存储调度器` 不同。
原始证据 `build/probe-run9a-mainthread.log` / `build/probe-run9b-io.log`（**UTF-16LE**，见台账 §七 坑 6）。

进入方向（媒体库 → 分区浏览），剔除第 1 次冷样本：

| 指标 | A 调用方线程（旧） | B IO（生产） | Δ |
|---|---|---|---|
| n | 12 | 15 | — |
| **C1 mean** | 39.59 | **30.46** | **−9.13（−23%）** |
| **C1 median** | 39.44 | **28.57** | **−10.87（−28%）** |
| C1 min / max | 31.22 / 53.63 | **23.45** / 50.82 | 两分布下沿几乎不重叠 |
| **C1 末 6 样本 mean** | 38.24 | **26.23** | **−12.0** |
| C2 mean | 41.68 | 48.93 | +7.25 ⚠️ 见下 |
| 稳态 p50 median | 6.17 | 6.15 | 无回归（地板 6.06） |

**成立的结论**：

1. **C1 降 9–12ms，收益假设成立。** 机制自洽——C1 就是目标页首次组合/布局那一帧，Holder 的
   `init{}` 加载协程正落在这里；搬走阻塞 SQLite 读 + 两遍会话 JSON 反序列化就该减这个量级。
   B 的尾部收得很紧（23.4–30.9），A 始终在 31.6–45.5。
2. **C2 不变，且这本来就该如此**——C2 是目标页首次**绘制**（纹理上传等），DB 读不在绘制路径上。
3. **动画期无回归**，稳态 p50 两轮都贴地板。

**C2 那个 +7.25ms 不是退化，是样本污染（务必别据此判本改动有害）**：两轮 C2 都呈**双峰**——
A 为 `7.6, 8.3, 19.7, 20.8 ‖ 45.5…68.3`（12 个里 4 个落低峰），
B 为 `7.1, 9.7 ‖ 26.3, 43.1…67.5`（15 个里 2 个落低峰）。低峰是条目很少的那个库
（台账 §一之四 已记过同一离群现象）。**只比高峰簇：A 55.49（n=8）vs B 57.58（n=12），差 2ms 即噪声。**

**局限**：单机、单服务器、n=12/15；C2 的库构成两轮不同（该轮探针尚未记录进的是哪个库）。
后续 v1.264 已补齐 `库=` / `条目数=` 注记。C1 的判定不受此影响（C1 由整页组合/布局支配，
其分布单峰且两轮尾部不重叠）。

## Alternatives Considered

1. **逐个包裹 `readCached*` / `writeSnapshot` / `isStale`**：更贴近「只有存储才需要换线程」的语义，
   但站点多、随新增查询必然漏改，且 `readStoredSession`（每次调用两遍、含全量 JSON 反序列化）
   也在主线程上，仍需另行处理；放弃。
2. **在 Holder 侧把 `scope` 改成 IO**：会让 UI 状态写回也离开主线程，且要改 9 处根标签 Holder
   与 11 处 `entryHolder` 调用点，风险面远大于收益；且数据层不该把线程要求外推给每个调用方；放弃。
3. **硬编码 `Dispatchers.IO`**：见 Decision 2/3，会破坏既有虚拟时间与 trace 断言；放弃。
4. **改用 SQLDelight 的异步/挂起 API**：会牵动 schema 与全部查询封装，属独立工程量，
   且不解决 `readStoredSession` 那部分；本轮不做。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-27 | v1.1 | A/B 实测完成后删除 `StorageDispatcherExperiment` 与 `storageMainThread` 透传，生产固定 `Dispatchers.IO`；同步性能探针注记清理 | 临时实验已完成使命，保留可逆主线程分支会污染生产装配；run9 已证明 C1 下降 9–12ms、C2 不变 |
| 2026-08-24 | v1.0 | 初始决策：`CachingMediaRepository` 新增 `storageContext`（默认 `Dispatchers.IO`），在 `withStorageErrorMapping` 单一收口点切换调度器 | 缓存 SQLite 读与 DTO 映射此前跑在 Compose 主线程，落在页面推入动画帧内 |
