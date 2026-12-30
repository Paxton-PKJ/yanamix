# Progressive Server Aggregation

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["data/progressive-aggregation"]} -->

来源：旧 `.trellis/spec/backend/progressive-server-aggregation.md`，SHA-256 `0b4813aef3bd0613e479d0f70012cd1b906c2c14703180113d173b585eb17593`；原件保留只读，逐文件映射见迁移工作记录。迁移仅整理已有约束，不代表重新执行了文中业务测试。

2026-10-02 校准（`36d22616`）：本页同时区分一次性分区答复与长期 Resource 更新。原“单台失败绝不结束 Flow”只适用于作为结果返回的失败，不能外推到未捕获异常；当前资格也不是所有 ExternalFailure。旧文可由 Git 基线与只读 spec 追溯，本次不改业务实现。

## 1. Scope / Trigger

Apply this contract when one logical read fans out to servers participating in aggregation, including aggregate search, favorites, continue-watching, and Details same-media lookup. It prevents `awaitAll` from blocking fast servers and prevents request or per-server visibility failures from being misreported as empty or unfiltered success.

### 聚合启用与参与集合

承接[聚合决定](../../adr/0042-server-aggregation-mode.md)的当前产品边界；质量判同/排名归cross-server-evaluation，导航显隐归navigation：

- app级aggregationEnabled与每服务器participatesInAggregation是两个正交配置，参与标记默认false；不能合并成一个开关或把loggedIn/在线/最快当作参与资格。
- 聚合影响搜索、收藏、聚合历史和详情跨服比较，不聚合媒体库首页。参与少于2时明确展示单服回退提示；聚合历史仍可见并带提示，不静默伪装多服。
- 搜索按参与服务器扇出同查询、分区展示，不跨服去重/判同；收藏外层五类型标签、内层服务器分区，演员不去重。聚合历史只有继续观看，不混进完整历史列表；关闭总开关时入口及独立栈销毁，窄屏呈现让位仍保持顶层语义。
- 详情比较保留当前服务器身份和卡片，关闭聚合为Hidden，开启未点击查找为Idle/零扇出；0055之后只有用户显式触发。判同、单集质量、推荐标记仅展示，不自动切活动服务器、播放目标、线路或发起测速/故障切换。
- 骨架、逐服务器分区、长订阅、失败与重试按下述当前契约，不恢复旧awaitAll或笼统“所有异常都不影响其他服务器”的保证。设置持久化、状态投影和真实设备体验仍分别验证，不借旧ADR实现状态代替当前全链验收。

## 2. Signatures

下面的 ServerPartitionUpdate 用于现有搜索/详情判同等一次性扇出；收藏与继续观看的主订阅使用另一形态，见本节后半。不要为统一文档而把两者压成同一个状态类型。

```kotlin
sealed interface ServerPartitionUpdate<T> {
    data class Initialized<T>(val value: ServerPartitioned<T>) : ServerPartitionUpdate<T>
    data class Updated<T>(val partition: ServerPartition<T>) : ServerPartitionUpdate<T>
}

fun <T> fanOutByServer(
    servers: List<ServerProfile>,
    query: suspend (ServerProfile) -> DomainResult<List<T>>,
): Flow<ServerPartitionUpdate<T>>

suspend fun <T> loadServerPartition(
    server: ServerProfile,
    query: suspend (ServerProfile) -> DomainResult<List<T>>,
): ServerPartition<T>
```

一次性聚合提供 Flow 与单服务器读取；响应式收藏/历史提供 observe Flow，分区重试在 use case 内经 awaitOnce 折叠一次。Details same-media accepts the already-loaded `MediaDetail` and returns `ServerPartitionUpdate<MediaMatch>`.

Aggregate content also owns this constructor dependency and internal visibility contract:

```kotlin
class RealAggregateContentUseCase(
    mediaRepository: MediaRepository,
    serverRepository: ServerRepository,
    categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
)

private data class HiddenLibraryContext(
    val hiddenIds: Set<LibraryId>,
    val knownLibraryIds: Set<LibraryId>,
)
```

### 长期响应式分区

当前 `observeFavorites` / `observeContinueWatching` 返回 `Flow<DomainResult<ServerResourceUpdate<T>>>`：外层失败表示无法建立服务器骨架；Initialized 只携带有序服务器清单，Updated 携带某台服务器的一份 Resource，同一服务器可反复更新。Resource 不再套一层 DomainResult，但骨架与分区的这层嵌套必须保留。

- feature 投影顺序为：有 lastFailure→Degraded；否则 value 和 lastLoadedAt 均为空→Loading；其余→Success，已加载空集合不是从未加载。完整度、PartitionStatus 和用户手动刷新不是 Resource 可吸收的轴。
- `fanOutResourceByServer` 使用 channelFlow 下的 launch/collect，没有逐子流 catch 或监督隔离。Resource.lastFailure 不结束 peer；若上游直接抛异常，则可能取消整个 channelFlow。正常仓储会将多类失败转成 Resource，但不能据此声称所有异常都已隔离。本批记录边界，不增加新兜底。
- 分区一次性重试的 awaitOnce：ForceRefresh 等首个非 revalidating，终态带错优先 Failure，即使仍有值；Default/CacheOnly 取首个有值或已终态，有值优先 Success。不能统一改为 first()，也不能把这次折叠改成页面自己管理的另一条长期 collector。
- 手动刷新何时结束、自动重试的 value/cachePolicy/token 门控见[请求归属](../ui/request-ownership.md)，错误类型资格见[请求与缓存](request-cache-lifecycle.md)。骨架先可见，不等于页级手动刷新立即结束。
- 当前聚合收藏两入口的辅助库清单固定 CacheOnly，主收藏查询仍用调用方策略；继续观看仍按其现有策略传递，不能一概套同一规则。归属解析另走 resolveItemLibraryId，不能只据辅助库清单 CacheOnly 就声称整个组合链路所有情形均已验证零网络；偏好/归属失败仍不得放行未过滤列表。

## 3. Contracts

- 聚合搜索、收藏和继续观看用 `ServerPartitioned.preserveItemsFrom` 将旧条目投影到新骨架，按新清单的顺序与服务器 ID 匹配。服务器退出后不保留对应分区。单服更新由 `replacePartitionKeepingItems` 应用，加载或降级时若本次没有条目则沿用该分区现有条目，同时保留新的状态和失败原因。成功的空结果会清空旧条目，非空的部分结果直接显示。
- 提交新的搜索时从新骨架开始。详情页的同媒体匹配继续用 `replacePartition` 直接替换。每个持有者各自持有 `PartitionRetryTracker`，由调用方确定服务器或页签加服务器的键、页面代次、提交资格与取消时机。策略归属见[请求与缓存](request-cache-lifecycle.md)。

- Emit `Initialized` before any target-server request can complete. It contains every target server in persistent repository order.
- Launch target reads as structured children of the Flow. Collector cancellation must cancel all unfinished requests.
- 一次性扇出每台完成后发一次 Updated；长期 Resource 订阅每次状态变化更新对应分区。到达顺序不改变 Initialized 的展示顺序。
- Server-list failure is outer `DomainResult.Failure` because no partition skeleton can be built.
- 初始化后的结果型失败只降级相应分区（DomainResult.Failure 或 Resource.lastFailure）；未捕获异常是另一条取消路径，不能承诺不会结束整个 Flow。
- Details same-media uses `Success + one MediaMatch` for a match, `Success + empty` for a confirmed miss, and `Degraded` for a request failure. Never map failure to a confirmed miss.
- Current Details server is an immediate Strong match and does not perform a duplicate lookup.
- Single-server retry methods reuse data-layer query construction. Feature code must not reconstruct `SearchQuery` or `MediaQuery`.
- Aggregate search, favorites, and continue-watching read `LibraryCategoryPreferenceRepository.get(server.id)` inside the same per-server data-layer function used by initial fan-out and single-server retry.
- Search preserves `SearchResult.Person`. Every `SearchResult.Media` uses the same reliable attribution rule as favorites and continue-watching; a direct id that is not a known top-level preference id is not proof that the item is visible.
- Search, favorites, and continue-watching trust a non-Episode direct `libraryId` only when it is in the known preference set. Otherwise resolve the item ref through `MediaRepository.resolveItemLibraryId`; Episodes resolve `seriesRef`. Deduplicate identical attribution refs within one partition.
- If no libraries are hidden, return repository items without attribution resolution. This prevents unnecessary Ancestors reads while preserving the exact original list.
- `resolveItemLibraryId` `Success(null)` preserves the item. Preference-read or attribution `Failure` remains a partition Failure and must never expose unfiltered items as Success.
- 分类偏好持久化成功后发送 `LibraryCategoryPreferenceChanged(serverId)`，写入失败不发送。当前普通/聚合收藏与聚合历史消费该事件，按各自 dirty/tab/onVisible 边界重读；聚合搜索的事件接线差异见下节，不能由数据层过滤能力推定所有 holder 均已订阅。
- Do not add request timeouts, concurrency limits, item caps, buffers, or another retry budget without an explicit product/platform contract.

### 分类过滤的读取顺序与历史接线差异

2026-10-03 在 `330a6f69` 核对 [隐藏库修复](../../fix-reports/stage-8-favorites-hidden-library-filter.md)及七月过滤任务；关联 [分类决定](../../adr/0034-stage-8-per-server-library-category-visibility.md)、[归属规则](../../adr/0035-stage-8-library-category-apply-on-dismiss-and-continue-watching-filter.md)、[收藏后续策略](../../adr/0054-favorites-cache-first-and-episode-attribution-columns.md)的本批条款，不整体重验这些决定。

- `filterSuccessfulResult` 先透传主查询 Failure；成功结果没有媒体项时直接返回，包含空集合或纯 Person。包含媒体项时才读取偏好和库清单，并在成功读取后 reconcile。已知顶层 ID 来自该次库清单，不是任意 parentId 或仅凭偏好原列表。无隐藏库只省去 attribution，不省去这两项辅助读取，也不保证整个链路零网络。
- 有隐藏库时保留原条目顺序、Person 和 `Success(null)`；Episode 没有 seriesRef 时同样保留为未知归属。单次过滤的 resolutionCache 不跨 Resource 发射、请求或服务器共享，不能把去重解释为永久 memo。库清单或 resolver 的 Failure 与未知归属不同，不放行未过滤媒体。
- 当前普通收藏和聚合收藏的库清单辅助读固定 CacheOnly；聚合搜索使用 Default，继续观看沿外层策略。长期 Resource 的过滤失败会产生 value=null、origin=None、非 revalidating 与真实失败；一次性分区再由 awaitOnce 折叠。不能将这类过滤失败、主刷新失败保留值以及合法空集合混成同一状态。
- 七月过滤 design 的“先读偏好再主查询”和“三个聚合 holder 都订阅事件”是历史方案。当前先取得主结果再过滤；`AggregateSearchStateHolder` 没有 DataChangeBus/dirty/onVisible 接线，app-shell 明确按一次性搜索装配。数据层搜索过滤仍存在；旧事件传播目标与当前实现差异保留为未决，不宣称已完成或擅自补业务。
- 普通收藏只处理自身 serverId 的相关事件；聚合收藏把所有已加载 tab 标脏，聚合历史置整页 dirty，当前二者并不在事件入口按参与服务器筛选。不把旧“只影响某台”的文字扩大为事件级精准增量更新。分类偏好不是 SQL Resource 上游，数据库长期订阅也不能替代偏好事件接线。

校准前的概括保留为历史：`A successful category preference write emits LibraryCategoryPreferenceChanged(serverId). Aggregate holders mark dirty and reload only at their next onVisible() boundary; write failure emits nothing.` 原句不能证明聚合搜索已具备该链路。当前 tests 的范围与历史证据边界见[质量规范](../quality.md)。本批未跑业务、联网归属或实际分类编辑。

## 4. Validation & Error Matrix

下表 Success/Degraded 描述最终分区状态；长期路径先携带 Resource，由 feature 投影，不能将两种更新类型的构造式混用。

| Condition | Required output |
|---|---|
| Server repository fails | Outer `DomainResult.Failure` |
| No participating servers | 一次性为 `Initialized(ServerPartitioned(emptyList()))`；响应式为仅含空服务器清单的 Initialized，均呈现真实空态 |
| Target read succeeds with items | `Updated(Success, items)` |
| Target read succeeds empty | `Updated(Success, empty)` |
| Target read fails | `Updated(Degraded(error), empty or preserved items)` |
| Category preference read fails | That server is `Degraded(error)`; peers continue |
| Search result is Person | Preserve it without attribution |
| Search media has known hidden direct library id | Remove it from that server partition |
| Search media has null/unknown/child direct library id | Resolve its own ref; filter by the resolved top-level library |
| Search Episode has any direct library id | Resolve its `seriesRef`; filter by the resolved top-level library |
| Search attribution is `Success(null)` | Preserve it |
| Search attribution fails | That server is `Degraded(error)`; never unfiltered Success |
| Favorite/history attribution resolves hidden library | Remove it |
| Favorite/history attribution is `Success(null)` | Preserve it |
| Favorite/history attribution fails | That server is `Degraded(error)`; never unfiltered Success |
| Preference has no hidden libraries | Preserve original list and perform zero attribution resolutions |
| Details strong lookup Unsupported/NotFound/empty | Continue to weak lookup |
| Details strong lookup other failure | Preserve Failure; do not run weak fallback |
| Details weak lookup succeeds without deterministic match | `Success + empty` |
| Collector is cancelled | Cancel outstanding target requests and rethrow cancellation |

## 5. Good / Base / Bad Cases

- Good: server B completes before server A; the Flow emits B first while the reducer keeps A/B in repository order.
- Good: server C 返回符合资格与请求生命周期门控的网络失败，只有 C 由 UI owner 重试，A/B 不被重启；不是任意 ExternalFailure 都重试。
- Good: two episodes share one `seriesRef`; resolve attribution once, then filter both from a hidden library.
- Good: search returns a child-folder `libraryId`; resolve the media ref to its hidden top-level library and remove it.
- Base: one server participates; initialization and its update still use the same progressive contract.
- Base: preference has no hidden entries; return the repository list unchanged without calling Ancestors attribution.
- Bad: `async { ... }.awaitAll()` followed by one `ServerPartitioned` return.
- Bad: converting a failed same-media request to `Success(empty)` and moving that card to the NotFound tail.
- Bad: swallowing a preference/attribution Failure and returning the repository's unfiltered list as Success.
- Bad: treating a search result's null, unknown, or child `libraryId` as visible without attribution resolution.
- Bad: filtering aggregate media in each feature holder or rebuilding a `MediaQuery` for retry.
- Bad: a feature StateHolder calling `MediaRepository` directly for its retry.

## 6. Tests Required

- Assert `Initialized` is observable before deferred server requests complete.
- Complete servers out of order and assert update emission order plus persistent snapshot order.
- 分开验证结果型失败只影响本分区与直接抛异常的真实取消边界，不拿前者证明后者；未验证的异常隔离必须明确保留。
- Cancel the collector and assert the unfinished request's `finally` block runs.
- Assert same-media current server is immediate Success, confirmed miss is Success-empty, and strong/weak failures remain Degraded.
- Assert single-server retry calls only the named server method.
- Assert initial fan-out and each `*Partition` retry apply the same hidden-library filter.
- Assert search preserves Person, removes known hidden ids, resolves null/unknown/child ids, uses Episode `seriesRef`, preserves `Success(null)`, and degrades on attribution Failure.
- Assert both initial search fan-out and per-server search retry enter the attribution path when the direct id is not a known top-level library.
- Assert favorites/history use Episode `seriesRef`, preserve `Success(null)`, degrade on attribution Failure, and resolve repeated refs once per partition.
- Assert no-hidden preference performs zero attribution resolutions.
- Assert category preference success emits one server event and failure emits none；普通/聚合收藏与聚合历史覆盖各自 dirty/onVisible 边界。聚合搜索的旧事件重读目标仍是上述未决差异，不能由共用过滤测试代证明其已接线。

## 7. Wrong vs Correct

### Wrong

```kotlin
suspend fun aggregate(): ServerPartitioned<Item> = coroutineScope {
    ServerPartitioned(servers.map { server -> async { load(server) } }.awaitAll())
}
```

### Correct

```kotlin
fun aggregate(): Flow<ServerPartitionUpdate<Item>> = channelFlow {
    send(ServerPartitionUpdate.Initialized(loadingSkeleton(servers)))
    servers.forEach { server ->
        launch { send(ServerPartitionUpdate.Updated(loadServerPartition(server, ::load))) }
    }
}
```

### Wrong: expose media when visibility cannot be established

```kotlin
val preference = preferenceRepository.get(server.id).getOrNull()
return DomainResult.Success(repositoryItems.filterWith(preference))
```

### Correct: keep the failure inside its server partition

```kotlin
val visibility = when (val result = preferenceRepository.get(server.id)) {
    is DomainResult.Success -> result.value.toVisibility()
    is DomainResult.Failure -> return result
}
if (visibility.hiddenIds.isEmpty()) return DomainResult.Success(repositoryItems)
return filterAttributed(repositoryItems, visibility)
```
