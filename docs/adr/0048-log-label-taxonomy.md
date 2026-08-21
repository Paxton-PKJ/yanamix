# ADR-0048：日志标签体系规整（域 / 层 / 身份三分）

- 状态：已接受
- 日期：2026-08-09
- 关联：ADR-0045（缓存与图片加载身份生命周期）、`.trellis/spec/backend/logging-guidelines.md`

## 背景

日志查看器已具备「操作 → 请求 → 日志行」三级树，但各级挂载的标签缺少统一契约，逐步累积出以下问题：

1. **同一信息跨层换形态**：`component` 在操作节点是无底纯文本（primary），在日志行却是 primaryContainer 有底 chip；HTTP 状态码在操作节点渲染为 `HTTP 307`，在日志行是裸 `307`。
2. **跨层冗余**：操作节点标题已取自 `operation`，其下每条子日志又把同一个 `operation` 重复渲染成 chip。
3. **撞色**：请求子节点的「请求」chip 与操作节点的服务器名 chip 同为 secondaryContainer，语义完全无关却不可区分。
4. **色板语义耗尽**：primary / tertiary / secondary 同时被「标签种类」和「日志等级」争用（Debug=primary、Info=tertiary），颜色不再承载稳定含义。
5. **`component` 词表口径混乱**：实际取值十种，混着「实现类名」（`EmbyDatasource`、`CachingMediaRepository`）、「架构层」、「业务概念」（`ImageLoader`）三种口径。
6. **`operation` 词表混层**：既有业务目的（`获取继续观看`），也有传输层名词（`HTTP请求`），也有动作（`加载图片`）。
7. **extras 渲染不全**：`http.status` 有 chip，而 `image.page` / `image.kind` / `image.dataSource` / `refresh.status` 全不展示——导致一屏几十个同名「加载图片」节点无法区分，且看不到 `MEMORY_CACHE`/`NETWORK` 这个最关键的判断依据。

根因诊断：`component` 一个字段同时在扛两件正交的事——「这是哪个子系统的操作」（操作节点需要）与「这条日志是哪一层发的」（日志行需要）。

## 决策

### 1. `component: String` → `domain: LogDomain?` + 派生的 `LogLayer`

把原先挤在一个字段里的两个正交维度显式拆开：

- **域（`LogDomain`，枚举）**：`Server` / `Library` / `Search` / `Favorites` / `Playback` / `Danmaku` / `Image`。按「用户能指认的功能面」划分，不按代码模块或实现相似度划分；连接与认证归 `Server`。（初版为六值、收藏归入 `Library`，后经实测修正为七值，见决策 13。）
- **层（`LogLayer`，枚举，三值）**：`Business` / `Cache` / `Transport`。**全部由既有信号派生**，调用方无需声明。

选枚举而非字符串的理由有两条，缺一不可：
- 域标签是用户可见文本，须走 `localizedAppText`，故数据层只能存稳定 key、由展示层映射文案（AGENTS 全局 i18n 前提）。
- 枚举使词表在编译期收敛。原先 `component: String` 正是因为无约束才漂移出十种混合口径；换枚举后新增取值必须显式扩充枚举与展示层的 exhaustive `when`，拼写漂移不可能发生。

### 2. `domain` 可空，传输层不写

传输层无从知道自己服务于哪个域——同一个 `EmbyHttpClient` 实例同时服务连接、媒体库、搜索、播放上报，填任何单一值都会与实际所属操作矛盾。故传输层留空，由日志查看器取所在操作节点内**首个非空 domain 冒泡**得出。这与既有的 `EXTRA_SERVER_NAME` / `EXTRA_CACHE_RESULT` 冒泡路径完全一致，不引入新机制。

前置条件已核实：`TracingMediaDatasource` 覆盖 `MediaDatasource` 全部方法，故每条 HTTP 日志必然位于某个操作节点内，冒泡总能拿到域。

### 3. 层派生规则（缓存信号优先于 requestId）

```
1. extras 带 cache.result 或 image.dataSource  → Cache
2. requestId != null                          → Transport
3. 其余                                        → Business
```

顺序有意把缓存信号排在 `requestId` 之前。图片结果日志（`kind → MEMORY_CACHE`）由 Coil 拦截器写在 `withNewRequest {}` **内部**，故同时满足两个条件。它实际回答的是「数据从哪来」而非「网络收发了什么」——缓存命中时根本没走网络，判成传输层会与日志内容自相矛盾。

### 4. `operation` 收敛为「只表业务目的」，传输层置 `null`

传输层不再写 `operation = "HTTP请求"`（层次信息已由 `LogLayer` 表达）。

连带收益：`buildOperationNode` 中「先在 ownLogs 里找标题、再回退 entries」那段绕弯可**直接删除**。该绕弯原本是为规避「HTTP 日志时间戳晚于业务日志时，最新在前排序会把标题误取成 `HTTP请求`」；根因消失后，标题回归为 `entries.firstNotNullOfOrNull { it.context?.operation }` 一行。已加回归测试 `operationTitleNoLongerMistakenForTransportLog` 锁定。

### 5. `tag` 保留实现类名，降为弱化次位

`tag` 是唯一还携带「去哪个文件看代码」信息的字段，对排查有价值，故保留不动（零改动）。但它此前只在 `log.context == null` 的兜底分支渲染，而实际几乎所有日志都带 context，等于**永不可见**。改为在日志行右侧始终以无底弱化小字显示。

（附带事实：`LogStorage.readLogsByTag` 除接口与实现外无任何调用方，本轮不动，留待后续按需清理。）

### 6. extras 键全部上提到 `LogContext.Companion`

`image.page` / `image.kind` / `image.dataSource` 原为 `shared/app-shell` 的 `internal const`，`log-viewer` 跨模块读不到；`refresh.status` / `refresh.error` 则是散在两处的裸字符串字面量。全部上提为 `LogContext.Companion` 常量，使 extras 键契约收敛到单一定义处，避免「写入端与读取端各持一份字面量、改一边另一边静默失效」。

被否决的替代方案：
- 在 log-viewer 内硬写字面量副本 —— 双份常量，改一边另一边静默失效，典型埋雷。
- 把 app-shell 常量改 public 并让 log-viewer 依赖它 —— 要求 feature 模块反向依赖 app-shell（壳层），与现有模块分层相反。

### 7. 派生逻辑下沉到 `buildLogTree`

域冒泡、层派生、图片来源汇总三条规则均在 `buildLogTree` 内完成并存入节点模型，`LogViewerScreen` 只做「枚举 → 文案/颜色」映射。理由：`buildLogTree` 是纯函数且已有单测覆盖，规则写在 Composable 里则无法单测，且自动刷新每 2 秒一次会对全部条目重算。

### 8. 视觉分级：带底 chip 只给「分类主轴 + 结果判读」

> 本节的分级表已被**决策 22** 局部修订：服务器名从「弱化文字」升为带底 chip（`secondary` 色位）。下表保留原始判据以记录变更痕迹，当前有效分配见决策 22。

| 位置 | 带底 chip（有色） | 弱化文字（无底） |
|---|---|---|
| 操作节点折叠态 | 域、缓存态、`HTTP <码>`、图片来源汇总 | ~~服务器名~~（见决策 22）、图片页面、图片类型、`N 条` |
| 请求子节点 | （无） | `N 跳` |
| 日志行 | 层、状态码 | 等级名、时间、`tag` 类名 |

状态码按类别着色（2xx 绿 / 3xx 橙 / 4xx-5xx 错误色），常态码也带底；异常靠颜色本身跳出，并与左侧等级点（`maxLevel` 因 Warning/Error 变色）形成双重提示。

请求子节点的「请求」chip 直接删除：展开箭头 + 等宽的 `METHOD url → status` 已充分自证身份，该 chip 不携带新信息，且正是撞色问题的来源。

`Standalone`（无 trace 单条日志）从完整 Card 降为**无卡片素行**。顶层列表里「一组操作」与「一条散日志」语义不同，原先两者同为 `surfaceContainerHigh` 卡片、视觉重量相等，扫读时无法区分；降级后层级差异一眼可辨，且不再暗示它可展开（它没有子项）。

## 影响

契约变更（`LogContext.component` 移除）导致全部写入点编译失败——这是**有意的**，编译器逐个指出待迁移位置，避免漏改。实际迁移点集中在 `embyLogContext` / `reporterLogContext` 等工厂函数。

涉及文件：

- `shared/platform/api/.../logging/LogEntry.kt`：新增 `LogDomain`；`LogContext.component` → `domain`；extras 键上提
- `shared/feature/log-viewer/.../LogViewerStateHolder.kt`：新增 `LogLayer` / `deriveLayer` / `ImageSourceSummary`；节点模型新增 `domain` / `imagePage` / `imageKind` / `imageSourceSummary`；删除 ownLogs 绕弯
- `shared/feature/log-viewer/.../LogViewerScreen.kt`：新增 `TintedChip` / `SubtleLabel` / `StandaloneLogRow` 与枚举→文案映射；三级标签重排
- `datasource/emby/.../EmbyDatasource.kt`（31 个调用点）、`EmbyPlaybackReporter.kt`、`http/EmbyHttpClient.kt`
- `shared/data/.../CachingMediaRepository.kt`、`.../RealDanmakuUseCase.kt`
- `shared/app-shell/.../image/ImageLoadLoggingInterceptor.kt`、`.../EmbyImageInterceptor.kt`
- `shared/danmaku/danmaku-source-dandanplay{,-compatible}/.../Dandanplay*Client.kt`
- `shared/feature/player/.../PlayerDanmakuEffect.kt`

### 9. 图片日志合并为「每张图一条」，取消不再记录

原实现每张图记两条日志，且分居 `withNewRequest` 两侧：

```kotlin
withTraceId(groupTraceId(page, kind)) {
    logger.log(..., "加载图片: $kind", ...)   // 意图：在 withNewRequest 外 → 无 requestId
    withNewRequest {
        val result = chain.proceed()
        logResult(kind, result)                // 结果：在内 → 有 requestId
    }
}
```

后果是同一张图的「意图」与「结果」被拆到树的**两个层级**——意图无 `requestId` 故归为操作节点的自身日志，结果则自成一个请求子节点。一屏几十张图在同一帧并发时，所有意图日志先扎堆写完、`chain.proceed()` 挂起后结果才扎第二堆，两批按时间戳交织后配对关系彻底不可恢复：只能看到一堆 `加载图片: Images/Primary`，再看到一堆 `Images/Primary → MEMORY_CACHE`，无从知道哪条对哪条。

决策：**删除意图日志**，把 `image.page` / `image.kind` 挪到结果日志的 extras，每张图只记一条、写在 `withNewRequest` 内。请求子节点折叠态摘要即 `Images/Primary → MEMORY_CACHE`，一行就是完整故事；走网络时 Ktor 那条 `GET url → 200` 共享同一 `requestId`，展开即见完整链路。

被否决的替代方案：把意图日志**移进** `withNewRequest`（而非删除）。它同样能修复配对，但意图日志随之带上 `requestId`，会被层派生规则误判为传输层，必须给 `deriveLayer` 增加「带 `image.kind` 且无 `image.dataSource` → 业务」的第四条特例。三条干净规则塞进一条特例不值得——`component` 字段当初正是被这类特例累积搞烂的。删除方案零特例。

代价：被 Coil 取消的请求（滚动时离屏图片，`chain.proceed()` 抛 `CancellationException`）不再留下任何日志，「发起 N 次、完成 M 次」的 churn 量不可见。评估后接受：取消是高频噪声（滚动一次数十条），会挤占 2000 条环形缓冲并淹没业务日志；而「保留在导出日志中、不在查看器显示」这一分层方案的前提尚不成立——当前**没有任何日志导出/落盘实现**，`LogStorage` 唯一实现是 `InMemoryLogStorage`，桌面版 stdout 在打包运行时用户根本拿不到。需要该信号时再连同导出功能一并设计。

### 10. 连带修复：「N 跳」标签只数传输层条目

`RequestGroup` 新增 `transportCount`，「N 跳」改用它而非 `entries.size`。

原逻辑 `entries.size > 1` 在图片请求子节点上会误报：缓存命中时有 1 条（仅 ImageLoader 结果日志、零次网络），走网络时有 2 条（+1 条 Ktor 日志），后者会被显示成「2 跳」——而它一次都没跳。改为只数 `deriveLayer() == Transport` 的条目后四种情形均正确：Emby 重定向 `[307, 200]` → 2 跳；无重定向 → 隐藏；图片缓存命中 → 隐藏；图片走网络单跳 → 隐藏。

### 11. 图片节点的首位 chip 显示**页面名**而非域名

图片操作节点的标题恒为「加载图片」，其下再挂一个「图片」域标签是纯冗余——与决策 8 消除的「操作节点标题已是 operation、子日志又重复 operation chip」是同一类跨层重复。

改为：图片节点首位 chip 显示页面名（`媒体库` / `媒体详情` / `搜索`…），非图片节点仍显示域名。页面名原先是弱化次位文字，升为带底 chip 后从次位移除，不重复出现。

页面名是严格增信息：同页同类型是图片节点唯一的区分维度（traceId 正由这两者派生），而域名对每个图片节点都相同、零区分度。

实现约束与落点：`image.page` 存的是路由类简单名（`Library`/`Details`），是内部标识而非文案，故映射必须在展示侧（AGENTS 全局 i18n 前提：数据层只存 key）。映射函数 `imageLogPageLabel` 放在 `shared/ui/foundation/image/ImageLogScope.kt`——图片日志词表（`imageLogKindOf`）本就在此，且 log-viewer 已依赖 `ui/foundation`；放 app-shell 会要求 feature 反向依赖壳层。

未映射的标识**按原样返回**，不吞成「未知页面」：新增路由若忘记补映射，露出内部名能被一眼发现，静默吞掉则会让多个页面混作一团。

连带修掉一处不一致：未知页面的兜底值原先两处不同（`App.kt` 写 `"UnknownRoute"`、拦截器写 `"未知页面"`），现统一为 `ImageLogScope.UnknownPage` 常量。原状态下若 `App.kt` 侧兜底生效，查看器会把内部标识 `UnknownRoute` 直接显示给用户。

### 12. 页面归属在请求创建时捕获一次（修复错标 + 无谓重复加载）

决策 11 落地后暴露出一个更早就存在的缺陷：日志里出现「设置 · Images/Primary → DISK」——设置页根本没有海报图。

根因不在标签映射，而在数据本身写错。`AsyncMediaImage` 原先把 `logPageScope` 放进构建 `ImageRequest` 的 remember key：

```kotlin
val request = remember(identity, ready.httpHeaders, transitionPolicy, requestMode, logPageScope) { ... }
```

`LocalImagePageScope` 由 `currentRoute` 派生、是**全局单值**，导航到任何页面都会变；而离屏标签子树仍保持组合（`tabSaveableStateHolder` + `AnimatedContent` 保留离屏标签，ADR-0033 D2）。于是它一变，那些存活图片全部重建 `ImageRequest` 并让 Coil 重新执行，日志遂被记成导航后的当前页。

错标只是症状。**更实质的代价是每次导航都白跑一轮图片请求**——多数命中内存/磁盘缓存，但解码与调度开销仍在。而这个字段本就不该影响请求身份：它只进 Coil extras 供日志归组，不参与缓存 key（`buildYanamixImageRequest` 的既有注释已写明这一点，但 remember key 的写法与之矛盾）。

决策：页面归属**在请求创建时捕获一次**（`remember(identity) { logPageScope }`），此后随导航变化也不重建。语义上也应当如此——页面归属指「哪个页面发起了这次加载」，而非「加载完成时用户在哪一页」；这与 `ImagePreloadExecutor` 的既有意图一致（其注释原就写着「预热请求归属到发起预热的页面，而非完成时的当前页」，但实现同样把它放进了 remember key，本轮一并修正）。

`identity` 仍作为捕获 key：换一张图时应捕获其所在页面，否则新页面的图片会被全部错记到旧页面上。测试 `newImageOnNewPageCapturesThatPage` 锁定这一侧。

验证方式：`ImagePageScopeCaptureTest` 直接验证捕获行为（出问题的正是这一层，无需拉起真实 Coil）。已实证该测试能捕获此 bug——把写法改回 `remember(identity, current)` 后 `pageScopeStaysAtOriginPageAfterNavigatingAway` 失败，改回修复版则通过。

### 13. 收藏从 `Library` 独立为 `Favorites` 域

实测发现：在收藏页 / 聚合收藏页请求时，日志显示域为「媒体库」，与用户所在位置不符。

原因是决策 1 的粒度划分犯了错——当时把收藏归入 `Library`，理由是「本质仍是条目查询/写回」。但这是**按实现相似度归类，而非按用户视角**，与域词表自身的划分依据（「用户能指认的功能面」）矛盾。收藏有专属顶层入口（`Favorites` / 聚合收藏路由）、独立页面，用户不会认为自己在「媒体库」里。

决策：`LogDomain` 新增 `Favorites`，`获取收藏列表` / `设置收藏状态` 两个操作改归该域。域词表由六值扩为七值。

核查过的边界：缓存层 `CachingMediaRepository.logCacheResult` 硬编码 `LogDomain.Library`，但其 `cachedLoad` 仅覆盖「获取媒体库列表 / 获取推荐内容 / 浏览媒体内容 / 获取题材列表」四项，收藏不走缓存（该文件既有注释：「收藏列表不缓存，与 search / searchResults 一样直接读取当前 datasource（ADR-0037）」），故无需改动、也不存在同类错标。

此条一并修正了词表的划分原则表述：判据是用户能指认的功能面，**不是代码模块、也不是实现相似度**。后者正是本次错误的来源。

### 14. 全量复核域归属：服务器卡片概览改归 `Server`

决策 13 暴露的是一类系统性错误（按实现相似度而非用户功能面归类），故对全部 60 处 `domain` 赋值点做了一次全量复核，方法是**追踪每个操作的实际调用方**。

又查出 2 处同类错误：`获取媒体库计数` 与 `获取最近播放时间` 标为 `Library`，但唯一调用方是服务器管理页的服务器卡片（`ServerManagementStateHolder` 中与 `currentUser` 一批并发请求，用于填充「电影 N · 剧集 M · 最近播放」）。用户站在服务器管理页却看到「媒体库」标签。两者改归 `Server`。

复核后**判定正确、不改**的几处，理由一并记录以免后续反复：

| 操作 | 域 | 不改的理由 |
|---|---|---|
| `获取媒体库列表` | `Library` | 被媒体库页 / 服务器管理页 / 搜索页 / 聚合用例四处共用，无单一归属页面 |
| `获取媒体详情` | `Library` | 详情页 / 播放目标解析 / 跨服判同共用，同上 |
| `获取继续观看` | `Library` | 媒体库页与聚合历史页共用 |
| `按外部ID查找` | `Search` | 实为跨服判同的内部机制（服务于详情页「其他服务器上的同一部」），非用户搜索；但它无专属顶层入口，改归 `Library` 或新增域都不比现状更准确，而 `Search` 准确描述了「按标识检索」这个动作 |

由此提炼出可操作的判断方法，已写入 spec：**看调用方**——只服务于某个专属页面的，归该页面对应的域；被多个页面共用、无单一归属的，才按内容本质归 `Library`。原先「按用户能指认的功能面划分」这句话方向正确但不可操作，正是它让收藏与服务器卡片两次都归错。

### 15. 页面归属改为自动注入，域退居兜底

决策 13、14 各修一处归类错误后，第三处又暴露出来（`按外部ID查找` 归 `Search`，实为跨服判同的内部机制）。三次同类错误说明**问题不在个别取值，而在「人工声明归属」这个机制本身**：写日志的人在数据层，判断依据在 UI 层，隔着几层调用没法可靠对上。

决策：新增**页面归属**（`LogEntry.pageScope`），由日志框架经协程上下文自动注入，取代人工声明的域作为首位标签。

前置约束：业务日志发生在 StateHolder / repository / datasource 这些**非 Compose** 环境，而页面标识原先只是 CompositionLocal，只在组合内可读。故新增一条与 traceId 同机制（ThreadLocal + `asContextElement`）的传播通道，`StorageBackedLogger` 在同步段捕获后写入每条日志。

注入点（均为「页面创建时绑定一次」，其下所有协程自动继承，业务代码零改动）：

| 类别 | 注入位置 | 覆盖 |
|---|---|---|
| push 子页 | `AppNavigationState.entryHolder` 建条目作用域时并入（按路由键） | 详情/人物详情/媒体库浏览等 10 个子页，一处覆盖 |
| 根页 | 8 个 Holder 各绑定固定页面标识 | 服务器管理/媒体库/搜索/收藏/聚合历史/聚合搜索/聚合收藏/设置 |
| 后台刷新 | `refreshScope.launch` 显式传播（同 traceId 既有做法） | 缓存陈旧回源 |

聚合搜索 / 聚合收藏沿用「搜索」「收藏」标识——聚合模式下它们替换同名顶层入口（ADR-0042），用户在同一入口下应看到一致的页面名。

语义是「**发起页**」而非「写日志时的当前页」：归属绑定在页面自身作用域上，故后台刷新、预热、离屏完成的请求都仍归属发起它的页面（与决策 12 同一原则）。

`LogPageScopePropagationTest` 锁定六项：无上下文为 null、跨挂起/切线程不丢、作用域绑定被下属协程继承、**并发页面互不串味**、独立作用域显式传播后仍归属发起页、不传播则为 null（而非错记）。

### 16. `LogDomain` 暂留作兜底，待「功能标签」维度落地后退场

原计划连同决策 15 一并删除 `LogDomain`（66 处赋值点），但核查发现三类日志**拿不到页面归属**：

| 日志 | 发起处 | 原因 |
|---|---|---|
| 弹幕 | `rememberCoroutineScope()` | 组合作用域，非页面 Holder 作用域 |
| 图片 | Coil 内部 dispatcher | 不经应用协程作用域 |
| 播放上报 | datasource 创建的 reporter | 同上 |

这三类恰是**跨页功能组件**。此时删除域会让它们的首位 chip 变空白（图片尚有 `image.page` extras 兜底，弹幕与播放上报会彻底无标签）——是信息倒退而非前进。

决策：域暂留，仅在拿不到页面归属时兜底；首位 chip 优先级为 `pageScope → imagePage → domain`。待用户规划中的「功能标签」维度落地（专门承载弹幕/图片/播放上报这类跨页能力）后，域整体退场。届时功能标签应**重新设计取值**而非复用现有七值——现有值混着页面概念（收藏、搜索、服务器）与功能概念（弹幕、图片），只有后者属于功能标签。

因此决策 13、14 的归类修正**仍然有效**（它们决定兜底显示什么），但其判断依据已不再是主路径。

### 附带：`imageLogPageLabel` 更名为 `logPageLabel`

页面名映射现服务于全部日志而非仅图片，函数名随之更正。

### 17. 图片页面归属改由「所在路由条目」提供（错标第三修，根因终结）

决策 12 之后又实测到错标：播放视频时出现「播放器 · Images/Primary → DISK」共 13 条，而播放器只有一张 logo，且日志里的 URL 来自 `mwgy.stieff.uk` 与 `gy.meowfly.de` **两台不同服务器**的条目海报——播放器不会请求多台服务器的 `Items/{id}/Images/Primary`。

根因是决策 12 的修复**只做了一半**。当时把 `logPageScope` 从 remember key 改为 `remember(identity) { logPageScope }`，以为「捕获一次」即可；但 `identity` 变化时仍会**重新捕获**，而那一刻读到的仍是全局 `currentRoute`。具体路径：

1. 用户在媒体库/详情页，海报卡持续组合——播放覆盖层渲染在标签内容**之上**，底层页面并未卸载；
2. 进入播放器 → 全局 `imagePageScope` 变为 `Player`；
3. 底层某张卡因滚动复用 / 服务器切换 / `identityRevision` 变化而刷新 `identity`；
4. → 重新捕获，拿到 `Player`。

更本质的问题：**页面标识本身是全局单值**（`App.kt` 取 `currentRoute::class.simpleName`），任何读它的地方只能拿到「当前」路由。捕获时机怎么调都只是缩小窗口，消不掉——这是决策 12 修不彻底的原因。

决策：页面归属改由**所在路由条目**提供，即随组合树位置固定、与时间无关。壳层在 `NavDisplay` 的 `entryProvider` 处按**条目自身路由**注入 `LocalImagePageScope`，一处覆盖全部 20 个已登记路由。`AsyncMediaImage` / `ImagePreloadExecutor` 随之去掉时间捕获（`remember`），改为就地读取——位置固定后重复读取恒得同值。

实现选择：用 `NavEntry(entry, content)` 这个「包装」构造器（沿用原 entry 的 key / contentKey / metadata，只替换内容），而非 `NavDisplay` 的 `entryDecorators` 参数。后者需要连默认装饰器列表一并复现（含 `rememberSaveableStateHolderNavEntryDecorator` 等状态保存装饰器），漏一个就静默丢掉既有行为。

`App.kt` 的全局值保留为**壳层兜底**，仅覆盖不在标签栈内渲染的图片（侧边栏服务器图标、播放覆盖层内的 logo）——这类 UI 没有所属路由条目，取当前路由是正确的。

`ImagePageScopeCaptureTest` 改写为锁定新语义：底层页面归属不随导航变化、并存条目各报自身路由、壳层外的图片跟随当前路由。

### 18. 三类跨页组件接入页面归属，`LogDomain` 兜底职责随之消失

决策 16 保留 `LogDomain` 的唯一理由是弹幕/图片/播放上报拿不到页面归属。经核查三者都能接入：

| 组件 | 接入方式 |
|---|---|
| 图片 | `ImageLoadLoggingInterceptor.intercept` 本就是 suspend 且已包 `withTraceId`，加一层 `withPageScope(page)` 即可。**额外收益**：Ktor 传输层那条 `GET url → 200` 在另一模块的拦截器里发出、读不到 Coil 的 extras，此前无页面归属，现经协程上下文自动继承 |
| 弹幕 | 控制器的 `coroutineScope` 绑定 `Player`；7 处 `danmakuUseCase` 调用已逐个核对均在其内，无遗漏在裸 `LaunchedEffect` 中的 |
| 播放上报 | 包在 `PlayerPlaybackEventBridge` 的两个公开入口（`onEvent` / `close`）——所有上报的唯一必经之处，一处覆盖全部路径且调用方零改动 |

播放器是覆盖层、不入标签栈，故拿不到 `entryHolder` 的自动注入，需显式绑定；页面标识用 `PlayerPageScope = "Player"` 常量，与 `AppRoute.Player` 类简单名一致以便 `logPageLabel` 映射。

`LogDomain` 的兜底职责由此消失，可整体删除；本轮未删（待用户确认），follow-up 已记。

### 19. 弹幕链路对齐标签契约（`operation` 单一来源 + `withNewRequest` 边界 + 散行补页面标签）

实测反馈「手动加载弹幕日志和现有日志系统样式不匹配」。追查后发现不是单一样式问题，而是**弹幕链路整体没跟上决策 1/4 的契约**，共 5 处：

| # | 问题 | 根因 |
|---|---|---|
| 1 | 手动加载完成后是无标签素行 | `PlayerDanmakuEffect` 9 条 UI 层日志有 8 条既无 `context` 也无 traceId → 归 `Standalone` |
| 2 | 业务日志被标成「传输」 | `DandanplayClient.execute` 把**整个 try 块**包进 `withNewRequest`，业务日志因而带 requestId |
| 3 | 假「N 跳」 | 承 2：一次成功 fetch 的 requestId 组里有 2 条（HTTP + 业务），显示「2 跳」而实际单跳 |
| 4 | 手动路径无业务日志 | `manualFetchInner` / `countDanmakuInner` 一条不写，标题只能取 client 的「获取弹幕」 |
| 5 | 节点标题漂移 | client 写 `获取弹幕`、用例层写 `手动搜索弹幕`，标题取「组内首个非空」，多源 fan-out 时谁先谁后不定 |

两个源 client 的写法本身也不一致：`DandanplayCompatibleClient` 只把 `ktorClient.get()` 包进 `withNewRequest`（正确），官方源包了整块（错误）。

**决策 19a：`operation` 的写入方收敛为「只有业务层」。** 决策 4 只说了「传输层不写」，但没覆盖「客户端取数入口」这一层——`Dandanplay*Client.execute` 是通用入口，服务搜索/拉取/bangumi 多种目的，与传输层同理无从知道本次业务意图。契约收紧为：业务层（用例/datasource/缓存层）是操作名的**唯一**来源；client、传输层、UI 层结果日志一律不写。这同时修掉 4 与 5。

**决策 19b：`withNewRequest` 只包网络调用。** 它的语义是「一次逻辑取数尝试」，业务日志不属于其中。包进去会同时触发两个错误：层误判（决策 3 的规则按 requestId 判传输）与假跳数（决策 10 的 `transportCount`）。已让官方源对齐兼容源写法。

**决策 19c：UI 层日志包进业务操作的 trace。** `withNewTrace` 的「有则复用、无则新建」语义使得在 UI 侧包一层即可让内层用例复用同一 traceId——于是「取数 + 注入」聚成一个操作节点，而非此前「用例节点 + 独立的『注入弹幕』节点 + 一堆素行」三处割裂。原「注入弹幕」这个单独操作名随之取消（它是「加载弹幕」的最后一步，不是独立操作）。

并发的独立取数（逐条数量查询）各自开 trace，不共用：共用会把几十条混进一个节点、各自的请求子节点无从对应到条目。

**决策 19d：散日志素行补回首位 chip。** 决策 8 把 `Standalone` 降为素行是为了区分「一组操作 vs 一条散日志」，但连带把页面归属与域一并剥掉了——于是散日志成了唯一看不出「哪个页面、什么功能」的一类，而它恰恰最需要（没有父节点可供冒泡）。现补回带底 chip，取值口径与操作节点一致（`pageScope` → 域兜底），仅字号内距沿用素行风格。视觉重量的区分靠「无卡片」本身，不靠剥夺信息。

回归测试：`danmakuBusinessLogOutsideRequestScopeIsBusinessLayerAndNotAHop`（层判定 + 跳数 + 标题不被 client 污染）、`DanmakuUseCaseTest` 三例锁定手动路径操作名（含早退分支）。已实证 `countDanmaku_logsCountOperationDistinctFromLoad` 能捕获回归——把操作名改回与「加载弹幕」同名后该测试失败。

### 20. 实机复核四修：页面归属补 prepare 路径、取消照常记录、业务日志并入请求子节点、时间按系统时区

用户在详情页/播放器之间实跑，报四个问题。其中两个的表象与实际成因不同，记录以免后续重复误判。

**20a：「播放器 · Images/Primary」是正确的，上一轮的判断错了。**

上轮我据「播放器只有一张 logo」断定这是错标。实际 `RealPlaybackUseCase.kt:175` 有回退：
```kotlin
thumbnailUrl = episode.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
    ?: episode.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
```
播放器的**选集抽屉**为每集渲染缩略图，无 Thumb 图的集回退 Primary。20 条、同一台服务器（正在播的那台）完全符合。用户注意到「服务器都对得上」正是它与决策 17 那次真错标的判别点——那次的 URL 来自两台不同服务器。

教训：判断图片日志是否错标，须先查该页面**实际会加载哪些图**（含回退路径），不能凭对页面的印象推断。

**20b：取消不再记为失败，且改为照常记录（推翻决策 9 的取舍）。**

实机日志里出现 8 条 `请求失败: rememberCoroutineScope left the composition`——这是关闭选集抽屉时 Coil 取消在途请求，属正常行为，却被 `EmbyImageInterceptor` 的 `catch (Throwable)` 记成 Warning「请求失败」。这违反 AGENTS「区分用户取消 / 网络失败」，且是决策 19 那轮引入传输层失败日志时留下的缺口。

两处修改：
- 传输层（`EmbyImageInterceptor`）：`CancellationException` 单独 catch，记 Verbose「已取消」后原样抛出。
- Coil 层（`ImageLoadLoggingInterceptor`）：`chain.proceed()` 的取消也记一条 Verbose「已取消」。

**决策 9 原先「取消不记录」的取舍被推翻**——用户判定取消属正常应用行为、不应丢弃，否则「发起 N 次、完成 M 次」的 churn 量不可见。取消日志**不写** `EXTRA_IMAGE_SOURCE`：它没有数据来源，计入「缓存 N · 网络 M」会虚增分母。级别用 Verbose 以便按级别过滤。

**20c：页面归属漏了 `prepare()` 这条取数路径。**

用户只在详情页/播放器之间切换，却出现「获取媒体详情 · 媒体库」节点。`details()` 全项目仅 `DetailsStateHolder` 与 `RealPlaybackUseCase` 调用，故这条来自后者——即 `PlayerRoute` 的 `LaunchedEffect`。它用的是**组合作用域**，不是决策 18 给弹幕控制器绑的那个 scope，故 `pageScope` 为空、展示层回退到 `domain = Library`。

决策 18 声称「播放上报一处覆盖全部路径」只对**上报**成立，漏了取数。现给 `PlayerRoute` 的两个 `LaunchedEffect`（player lifecycle / media lifecycle）各包一层 `withPageScope(PlayerPageScope)`。

由此得出一条通则：**凡在 Composable 里直接调用用例的 `LaunchedEffect`，都需显式绑页面归属**——`entryHolder` 只覆盖经 Holder 作用域发起的调用，覆盖层页面（播放器）连 Holder 都没有。

**20d：业务日志并入请求子节点，层派生改用 `domain` 认业务。**

决策 19b 把弹幕客户端的 `withNewRequest` 收窄到只包网络调用，业务日志因而留在操作节点层、HTTP 在子节点层。实机显示二者「对不上」：多源 fan-out 并发时两批各自扎堆，按时间戳交织后无从配对——与决策 9 修图片双条日志时的症状同类，只是层级换了位置。

改为把业务日志与解析**一并**放进 `withNewRequest`，使「HTTP 收发 + 取数结果」聚成一个自解释的请求子节点。这要求层派生不能再只看 `requestId`，否则业务日志会被误标为「传输」（正是 19b 当初收窄的原因）。新增判据：

```
1. extras 带 cache.result / image.dataSource → 缓存
2. extras 带 http.status                     → 传输（传输层自身的收发日志）
3. context.domain != null                    → 业务（传输层从不写 domain，决策 2）
4. requestId != null                         → 传输
5. 其余                                       → 业务
```

「带 domain 即业务」成立的前提正是决策 2：传输层必须留空 domain。两条规则由此互为支撑。

连带修正 `buildRequestGroup` 的折叠态摘要——改为只取传输层条目，否则摘要会被业务日志的文本顶掉（显示「获取弹幕成功: /api/...」而丢掉请求去向与状态码）；无传输条目时（图片缓存命中）回退到首条日志，其 message 本身已自解释。

`reified T` 与非 inline lambda 的冲突用 `EmbyHttpClient` 既有范式解决：inline 壳 + 非 inline 实体，解析动作作 `parse` lambda 传入。

**20e：日志时间按系统时区显示。**

`formatTimestamp` 原用纯算术 `timestamp / 3600 % 24`，**等价于恒按 UTC**——UTC+8 用户看到的时刻比系统时钟早 8 小时，与播放器时钟等界面对不上，排查时易误判事件先后。项目本就有 `Instant.formatLocalDateTime()`（`platform/api/system`，JVM `ZoneId.systemDefault()`），只是没被用上；新增同机制的 `formatLocalTimeOfDay(epochMillis)` 供日志时间列使用，保持 `HH:mm:ss.SSS` 格式不变（日志只存 2000 条、跨日极少，不加日期以免加宽时间列）。换算失败回退裸 epoch 数值，不伪造一个看似正常却错误的时刻。

### 21. 请求子节点折叠态改显「用途 · 主机 → 状态码」（配对≠可读）

用户在决策 20d 落地后仍报「弹幕日志网络请求没有对应」，指向截图最顶那条孤立的 401。

复核发现**配对已经成立**：新增 `DandanplayCompatibleRequestGroupingTest` 直接断言 401 路径的 HTTP 日志与业务日志共享同一 `requestId`（RecordingLogger 在 `log()` 内同步读 `currentRequestId()`，与 `StorageBackedLogger` 同一取法，故覆盖真实注入路径），三例全绿；用截图场景跑 `buildLogTree` 打印树形，两条确实同属一个请求子节点。截图时间显示为 `00:27`（本地）而非 UTC，也印证运行的是含决策 20 的构建。

真正的问题在**渲染**：与 401 配对的业务日志在**折叠的**子节点内，界面上看不见；而折叠态摘要是 `GET <完整URL> → 401`，长 URL 撑满整行，「哪个源、在做什么」只能从域名与 `/api/v2/bangumi/7038678` 这类路径里辨认。一次自动匹配并发十余条请求，逐条展开才能分辨谁是谁——于是**配对成立、观感依旧「对不上」**。

这是决策 20d 的取舍留下的：当时让摘要只取传输层条目（避免被业务日志文本顶掉），代价是丢掉了业务日志携带的语义。两者本可并存。

决策：新增 `EXTRA_REQUEST_KIND`（稳定 key，非文案），由发起请求的客户端写入业务日志的 extras；`buildRequestGroup` 取组内首个非空得到它（**这一步正依赖 20d 的配对**——传输层日志在另一模块发出、读不到调用方的用途），并从传输日志 URL 解析 `host`。折叠态摘要遂渲染为「搜索番剧 · dm.wodenas.xin → 401」，展开态仍显示完整 URL（排查需要）。

取 key 而非直接写文案：用途是用户可见文本，须走 `localizedAppText`（AGENTS 全局 i18n 前提），故数据层只存 key、文案在展示侧解析（同 `EXTRA_IMAGE_KIND` / 页面标识范式）。未知 key 按原样返回而非吞成空，与 `logPageLabel` 同一取舍。

弹幕三个端点各给一个 key（`danmaku.search` / `danmaku.bangumi` / `danmaku.comment`）。未接入的调用方（Emby 等）`requestKind` 为 null，折叠态退回完整 URL 摘要，**行为零变化**——这也是把它做成可选 extras 而非必填字段的理由。

**方法论记录**：本轮用户的报告与代码事实不符（配对已成立），若按报告字面去"修配对"会白改一轮。先写测试断言 requestId 一致、再用真实场景打印树形，才定位到问题在渲染层。**表象是「对不上」，成因可以是配对断裂，也可以是配对成立但不可读**——两者的修法完全不同。

### 22. 服务器名升为 chip，并补给散日志行（修订决策 8 的分级）

用户要求「将日志对应的服务器作为一个 chip 标签」。

决策 8 当初把服务器名归入「弱化文字」，判据是「身份类信息，用于区分同名节点，不参与结果判读」。该判据对**单服务器**使用者成立，但对多服务器并用者不成立——排查「哪台服务器慢 / 返回 401」时，「这条打到哪台」与页面归属同属**定位维度**，是首要筛选依据，而非可略读的附注。混在一串无底小字里需要逐行辨认，与页面归属升为 chip（决策 11）要解决的问题完全同类。

**22a：操作节点折叠态的服务器名改为带底 chip，色位取 `secondary`。**

色位分配（本行当前全貌，明确记下以免重演背景第 3 条那次撞色）：

| chip | 色位 |
|---|---|
| 页面 / 域（归属） | `primary` |
| 服务器名（归属） | `secondary` |
| 缓存命中 / 图片全命中 | `tertiary` |
| 缓存回源 | `primary` |
| HTTP 状态码 | 自有 2xx 绿 / 3xx 橙 / 4xx-5xx `error` |

`secondary` 是本行唯一未被占用的主色位。不能与页面 chip 同用 `primary`——两个相邻同色 chip 会糊成一片，看不出是两类信息，那就等于没做这次修改。

排列顺序随之调整为「归属类（页面 → 服务器）→ 结果判读类（缓存 → 状态码 → 图片来源）→ 弱化文字 → 条数」，一行读下来即「谁在哪台服务器上做什么、结果如何」。

**22b：散日志素行补上服务器名 chip（真正的行为新增）。**

决策 19d 给散日志补回了首位归属 chip（页面/域），但漏了服务器名——它此前**只在操作节点渲染**。同一契约在两级节点不一致，会让「同一条日志在树里有服务器名、平铺时没有」看起来像丢数据。散日志无父节点可冒泡，故取本条自身 `extras[EXTRA_SERVER_NAME]`。

实际命中率低（绝大多数带服务器名的业务日志都经 `TracingMediaDatasource` 包裹、有 traceId，不会归为散日志），但契约一致性不按命中率打折。

**拿不到服务器名时不显示任何占位**：连接/认证类操作在会话建立前本就没有服务器名（`EmbyPlaybackReporter.reporterLogContext` / `EmbyDatasource.embyLogContext` 均为 `session.serverInfo?.serverName` 可空取值），编一个「未知服务器」会让用户以为存在一台叫那个名字的服务器。

**22c：展开后的子日志行不加服务器名（明确不做）。** 操作节点内的每条子日志（`LogEntryCard`）与请求子节点都不显示服务器名——父节点已显示，逐条重复正是决策 8 消除的那类跨层冗余（「操作节点标题已是 operation、子日志又重复 operation chip」）。请求子节点折叠态已有 `host`（决策 21），信息不缺。

**测试与变异验证**：新增 `LogViewerServerChipDesktopTest`（2 项）只覆盖 22b——那是唯一在语义树上可观察的新增行为；22a 是「无底文字 → 带底 chip」，文本不变、语义节点无差异，为它写文本断言会是空测（新旧实现都通过），故不写。已变异确认：注掉 22b 的 chip 渲染后 `standaloneRowShowsServerName` 失败（2 tests completed, 1 failed），恢复后 2/2 通过。

### 23. 图片日志按「页面 + 服务器 + 类型」归组（服务器成为第三个分组维度）

用户报告：「图片请求是按图片类型拆分日志树显示的，没有办法继续区分服务器拆分日志树吗」。

现状：图片节点的 traceId 是 `"image-load:$page:$kind"`，只有两维；Coil 请求 extras 也只写页面与类型，**服务器身份根本没进日志通道**。后果在聚合模式下很实在——聚合历史/搜索/收藏都是单个 `LazyColumn` 内按服务器分段渲染（`AggregateHistoryRoute` 的 `partitions.forEach { ServerPartitionSection(...) }`），详情页的「其他服务器上的同一部」横幅也跨服拉海报，于是 **N 台服务器的同类型海报全部塌进同一个 `Images/Primary` 节点**，该节点的「缓存 N · 网络 M」是几台服务器的混合值，无法回答「哪台在重下」。ADR-0042 明确不设服务器条数上限，故 N 无界。

**23a：服务器必须进分组键，不能只当标签。** 这是本决策最要紧的约束。`buildOperationNode` 取服务器名用的是 `entries.firstNotNullOfOrNull { extras[EXTRA_SERVER_NAME] }`——只写 extras 不参与归组，混服节点会**随机挑其中一台的名字**挂上去，得到一个看起来精确、实际错误的标签，比不显示更糟。两件事必须一起做。反过来，一旦服务器进了 traceId，节点内取值必然一致，与 `imagePage` / `imageKind` 的既有契约（「同一节点的 traceId 正是由这两者派生」）完全同构。

**空服务器段必须保留分隔符**（`"image-load:$page:${serverName ?: ""}:$kind"`）：省略分隔符会让「无服务器 + 类型 X」与「服务器名为 X + 空类型」这类键形塌到一起。已由 `missingServerDoesNotCollideWithAnyNamedServer` 锁定。

**23b：显示名顺路取，零新增读取。** 名字本就在 `ServerTokenResolver` 每次都要完整解析的那份 `emby.servers` JSON 里（`RealServerRepository` 写入时带 `name`），此前只是该类的私有 `ServerRecordDto` 未声明该字段、被 `ignoreUnknownKeys` 静默丢掉。补一个 `name` 字段即可。

被否决的替代方案：**复用业务日志那条取名路径**（`readStoredSession`）。其单次成本为 2 次 IO 调度 + 互斥锁 + 全量 JSON 解析 + 一次操作系统凭据库调用（Windows 上是 JNA `CredReadW`，无记忆化）。一屏几百张图，不可行。

另一个被否决的方案：**只传 serverId、在展示层映射为名字**。log-viewer 是 feature 模块、拿不到服务器仓库，要么给它加仓库依赖，要么显示不透明 id。而写服务器名可直接复用业务日志的键。

**23c：显示名挂在 `ImageSourceResolution.Ready` 上，不挂在 `ImageSourceIdentity.Authenticated` 上。** 后者是 `remember(identity)` 与 `key(identity)` 的 key，把显示名塞进去会让「改个服务器名」重建全部在途请求——正是决策 12 记录过的坑（无关字段进 remember key 导致白跑一轮图片请求）。`Ready` 本身不进 remember key（只有 `ready.httpHeaders` 进），故挂那里零风险。该字段也不进缓存 key（`ImageRequestIdentity.cacheKey()` 显式列举字段）、不发往网络（extras 在 Coil 的 ktor3 桥接处被丢弃）。

**23d：日志查看器零改动。** 图片日志写的是**业务日志同一个键** `EXTRA_SERVER_NAME`，故服务器名自动冒泡进节点模型，决策 22 刚加的 `secondary` chip 直接对图片节点生效。

**已知不覆盖的范围**（如实记录，不做假想兜底）：

- **侧边栏服务器图标与服务器管理页卡片拿不到服务器维度**。它们走 `ImageSourceIdentity.Public`（本地图标文件 / 内置矢量，见 `ServerLogo.kt`），从来没有 serverId。屏幕上明明列着多台服务器，日志里仍是一个不带服务器的节点。要覆盖须给 `Public` 也引入服务器归属，那是另一件事。
- **未登录的服务器没有名字**：取名依赖 token 存在（`StoredSessionReader` 无 token 即返回 null），按既有规则不显示占位。
- **节点数变为 page × kind × server**。非聚合页不变（单服务器）；聚合页乘以参与聚合的服务器数——这正是目的。日志条数不变，2000 条环形缓冲不受影响。
- 改动 traceId 键形会让**已展开状态复位一次**（`expandedOperations` 按 traceId 记忆），一次性、无害。

**测试与变异验证**：

- `ImageLogGroupingTest`（app-shell，6 项）：同页同服同类型共用一键、**两台服务器分成两个节点**、无服务器不与任何具名服务器撞键、页面维度未被削弱、extras 用业务日志同一个键、无名时不写空串占位。
- `ServerTokenResolverTest` 新增 2 项：解析结果携带显示名、缺名/空白名一律 null。
- `ImageLogScopeTest` 新增 1 项：三个 `Extras.Key` 实例互不相同——Coil 按 Key 实例身份取值，误用同一实例会让写入互相覆盖、归组静默塌成两维，而编译与运行都不报错。
- 变异确认：分组键改回不含服务器 → `differentServersOnTheSamePageSplitIntoDifferentGroups` 与 `missingServerDoesNotCollideWithAnyNamedServer` 双双变红（6 tests, 2 failed）；`displayName()` 改为恒返回 null → `resolvedServerCarriesItsDisplayName` 变红（6 tests, 1 failed）。两处均已恢复并复跑通过。
- `imageLogGroupTraceId` / `imageLogGroupingExtras` 由私有 companion 提升为模块内顶层 `internal`：分组键是本决策的核心契约，只有直接断言它才测得到；构造一整套 Coil `Interceptor.Chain` 假件才能间接触达同一逻辑，代价与脆性都远高于开一个测试缝（沿用同目录 `resolveEmbyTokenToAppend` 的既有做法）。

### 24. 图片日志树的**新建时机**：访问令牌（硬边界）+ 在途计数与空闲间隔（软边界）

用户指出决策 23 没解决问题：「你的修改将导致后续所有的同类图片请求全部放到一个日志树中，且仍然没有按照服务器+图片类型增加新日志树，同时还没有考虑到新建日志树的时机」。

复核确认这是对的，而且三句话是同一个根因：**分组键是纯身份函数，不含任何时间成分**。`(页面, 服务器, 类型)` 在整个应用运行期内是同一个字符串，离开页面再回来生成的键完全相同 → 新一批图片被追加进上次那个节点。决策 23 只是把**一个永久节点切成 N 个永久节点**，没让任何节点封口。

**后果比「混在一起」严重得多。** `buildOperationNode` 用 `entries.minOf { it.timestamp }` 作节点排序时间，顶层又 `sortedByDescending`。于是图片节点被永久钉在**首次出现**的时刻、随新日志到来不断下沉；此后所有新图片请求都进了一个已经沉到列表底部的旧节点——在实时追加视图（ADR-0049）里**等于看不见**。

**顺带纠正一处错误注释**：拦截器与 `LocalImagePageScope` 原先都写着「页面变化（离开页面）即产生新 traceId，旧节点自然封口」。键里没有任何随离开而变的东西，这句话从来不成立；我在决策 23 里沿用了它却没验证。

批次边界由两个机制叠加（用户从三个方案中选定「两者结合」）：

**24a：访问令牌 = 硬边界。** 新增 `LocalImagePageVisit`，由 app-shell 在 `NavDisplay` 的 `entryProvider` 里按条目 `remember` 一次（`nextImagePageVisitToken(pageScope)` → 如 `Library#7`）。它随条目的组合实例存活、随条目重建而变，故「离开后立刻回来」也开新树，不必等任何间隔。

与 `LocalImagePageScope` 分开而非合并：页面标识是展示用的（经 `logPageLabel` 映射成本地化页面名），也是 `LogEntry.pageScope` 的取值；把访问序号混进去会让展示层看到 `Library#7` 这种内部标识。

不在标签栈内渲染的图片（侧边栏服务器图标、播放覆盖层 logo）没有路由条目，令牌为 null，其批次边界仅由 24b 决定。

用递增序号而非对象 identity hash：日志里出现的是可读且严格递增的序号，排查时能一眼看出「这是第几次进这一页」。计数器只在组合期间（UI 单线程）自增，无需原子量。

**24b：在途计数 + 空闲间隔 = 软边界。** 新增 `ImageLogBatchTracker`：只要该组还有请求在途就绝不开新批；全部完成后若静默超过间隔，下一个请求开新批。最终 traceId = `image-load:<分组身份>:b<批次号>`。

**在途计数是主力，不是补充。** 它解决了单看时间戳做不到的事：一张大图可能下载数秒（远超间隔），若只按「距上次活动多久」判断，它完成后紧接着的下一个请求会被误判为新一波，同一次页面加载被拦腰切成两棵树。已由 `longRunningRequestDoesNotFalselySplitTheBatch` 锁定。

**批次号全局单调，不是每组各自计数。** 这使「清掉已空闲的组」完全安全——若每组从 0 计数，清理后该组的下一批会重新从 0 开始、与它自己早先那个 0 号批次撞键，日志被合回同一棵树，正是本决策要消除的缺陷。也因此 `states` 不需要任何人为条数上限：只保留最近一个空闲窗口内活跃过的组，规模自然有界。

**`endRequest` 必须在 `finally` 里。** 取消在图片链路上是高频的（滚动离屏、关选集抽屉、切集）。取消若不释放在途计数，该组计数永远回不到 0，此后**再也不会开新批**，精确退化回本决策要修的原始缺陷。跟踪器侧另有 `if (inFlight > 0)` 守卫，防止多余的释放把计数压成负数（负数同样使 `inFlight == 0` 永不成立）。

**新增阈值 `DefaultIdleGapMs = 1_000L`**（按 AGENTS「新增超时/上限」要求单独说明）：

- 触发条件：某分组全部请求完成后，静默超过 1 秒，则下一个请求开新批。
- 依据一：一波图片加载是**亚秒级**并发涌入。ADR-0049 已实测记录「一次页面加载会并发数十个图片请求 → 上百条日志在数百毫秒内涌入」（那是 150ms 刷新合并窗口的依据）。1 秒静默远大于波内间隔。
- 依据二：本阈值只在「全部完成后再等多久才算新一波」这一点起作用——波内切分已由在途计数挡住，故取值不敏感。
- 影响范围：**只决定日志分组粒度**。不丢日志、不截断内容、不让任何请求失败、不改变图片加载行为。取值偏小只是分得更细，偏大只是合得更粗，两端都不产生错误信息。
- 可调整：构造参数（`ImageLogBatchTracker(idleGapMs, nowMs)`），测试注入固定时钟与自定义间隔，非埋在函数体里的字面量。

**已知取舍**：

- 长驻页面内的持续滚动加载，只要中间有超过 1 秒的全空闲间隙就会切批。这是「两者结合」方案的预期行为（用户明确选它），而非缺陷；好处是每批的排序时间贴近实际发生时刻，故新批会浮到列表顶部、看得见。
- traceId 键形变了，故已展开状态复位一次（`expandedOperations` 按 traceId 记忆），一次性、无害。
- 侧边栏图标与服务器管理页卡片仍无访问令牌（无路由条目），只靠空闲间隔分批。

**测试与变异验证**（app-shell，共 17 项，全部通过）：

- `ImageLogGroupingTest`（9 项）：同身份共用一键；两台服务器分开；**同页两次访问分开**；类型与页面维度未被削弱；空段不跨字段撞键；同组不同批次 traceId 不同；extras 用业务日志同一个键；无名时不写空串占位。
- `ImageLogBatchTrackerTest`（8 项）：一波并发同批；全完成 + 静默超间隔开新批；静默未超不切批；**长下载不被误切**；不同组批次独立；**清理后批次号不复用**；取消释放后下一波能开新批；多余释放不把计数压成负数。
- 变异确认（四次，各恰好命中一个用例）：traceId 去掉批次号 → `traceIdSeparatesBatchesOfTheSameGroup` 红；`isIdle` 去掉 `inFlight == 0` → `longRunningRequestDoesNotFalselySplitTheBatch` 红；分组键去掉访问令牌 → `differentVisitsToTheSamePageSplitIntoDifferentGroups` 红；`endRequest` 去掉 `inFlight > 0` 守卫 → `unbalancedReleaseDoesNotDriveInFlightNegative` 红。四处均已恢复并复跑通过。

### 25. 真正的根因：`ServerTokenResolver` 的 URL 归属判定按字符串前缀匹配，默认端口写法不一致即全盘失效

用户第二次驳回：「图片加载仍然没有按最开始的需求显示服务器 chip」。

前两轮我都在**推理链路是否接通**，没有去看真实数据——这是本轮最该记下的方法论错误。这次改为实机插桩（临时给桌面控制台输出加上 extras 与 traceId，并在 `App.kt` 的解析器三个分支各打一条探针），一次运行就定性了：

| 探针 | 结果 |
|---|---|
| `PROBE-AUTH`（解析为认证图片） | **0** |
| `PROBE-PUBLIC`（解析为公开图片） | **269** |
| 9620 条图片日志中含 `server.name` | **0** |

链路本身没问题，**输入一直是 null**：`ImageSourceIdentity.Authenticated` 从未产生过。

**根因**：服务器记录里的 baseUrl 是用户输入的原样（`RealServerRepository.normalizeServerUrl` 只做 `trim` + 去尾斜杠），实测该用户 10 台服务器**全部**存成 `https://host:443`；而请求 URL 经 Ktor `URLBuilder` 序列化时会**省略默认端口**，形如 `https://host/Items/…`。而 `belongsTo` 是纯字符串前缀匹配：

```kotlin
this == baseUrl || startsWith("$baseUrl/") || startsWith("$baseUrl?")
```

`"https://host/Items/…"` 不以 `"https://host:443/"` 开头 → 每台服务器都匹配失败 → 一律判为「公开内容」。

**这个既有缺陷远不止影响日志**，三处同时静默失效：

1. **图片请求从不携带 `X-Emby-Token`**（`tokenForUrl` 走同一匹配）。之所以一直没暴露，是因为这些 Emby 服务器的图片端点不要求认证。
2. **图片缓存身份退化为公开形态**（`cacheKey()` 走 `Public` 分支，`contentKey = url`），ADR-0045 的「按服务器 + 用户隔离图片缓存」实际从未生效。
3. 图片日志拿不到服务器名，故决策 23 的服务器 chip 永不出现。

**决策：修根因，不在日志链路旁做第二套匹配。** 新增 `urlOwnershipPrefix(raw)`：用 Ktor 的 `Url` 解析，取 `scheme://host[:非默认端口][/path]`，小写 scheme 与 host、去 query/fragment、去尾斜杠；`belongsTo` 改为比较归一化结果。

- 用 Ktor `Url` 而非手写字符串处理：默认端口表、大小写、IPv6 字面量都由它负责，手写只会再引入一批同类边界错误。
- **无 scheme 时返回 null、不猜**（不默认成 http）：猜错会把请求判给错误的服务器，连 token 一起交出去。
- **非默认端口仍参与区分**：归一化只消除「默认端口写与不写」的差异，不能把端口一并忽略，否则同主机不同端口的两台服务器会互认对方的请求。已由 `nonDefaultPortsStillDistinguishServers` 锁定。
- **最长匹配改按归一化后的长度比**：用原始串长度会让「多写了默认端口」的记录凭空胜出，在同主机不同子路径部署（`https://h` 与 `https://h/emby`）时会判错归属。
- 被否决的替代方案：①只在日志链路另做一次端口宽容匹配——chip 能出来，但认证与缓存身份两处缺陷原封不动，且多一套平行的 URL→服务器匹配逻辑；②改写入端归一化 baseUrl——需数据迁移，且服务器 id 由 URL 派生，影响面更大。

**用户已知悉并接受的代价**：图片缓存 key 从公开形态变为认证形态，**图片会重下一次**。实机已观察到（修复后首轮运行 `image.dataSource=NETWORK`）。

**实机验证**（这次是真的看了数据）：修复后同样插桩运行，226 条图片日志中 **200 条带 `server.name=nyamedia`**，traceId 形如
`image-load:Library:nyamedia:Images/Primary:Library#1:b11`——页面、服务器、类型、访问令牌、批次五项全部到位。剩余 26 条无服务器名的是本地图标（`ImageSourceIdentity.Public`，属决策 23 已记录的不覆盖范围）。两次插桩均已按备份逐字节还原。

**测试与变异验证**（`ServerTokenResolverTest`，共 11 项）：新增 5 项——存储端带显式默认端口仍认领无端口请求（**这条直接复刻实机缺陷**）、请求端带显式默认端口仍匹配无端口记录、http 的 80 同样归一、非默认端口仍区分服务器、相似主机名（`host.evil.tld`）不被认领。变异确认：把 `belongsTo` 退回原字符串前缀匹配 → 前三项变红（11 tests, 3 failed），已恢复复跑 11/11。

### 26. 本地图标的类型改由调用点给出稳定 key（一批图标归为一棵树，且不带服务器归属）

用户看截图提问：那几条没有服务器归属的日志是不是 logo 加载，如果是，为什么类型是一串无意义字符。

是侧边栏的**服务器图标**。三项都能从代码解释：

- **类型是内容哈希**：图标包落盘的文件名就是 `stableHash(icon.remoteUrl)` 的十六进制（`RealIconPackRepository.kt:286`），无扩展名、无图标名。`imageLogKindOf` 对本地文件的回退是「取末段路径」，于是类型变成 `773a40051c2639c2`。该回退分支的原注释写着「本地图标包等回退末段路径」——写的时候设想末段是 `logo.png` 这类可读名，实际是哈希。
- **每张图各占一棵树**：类型逐文件不同 → 分组键逐文件不同 → 8 个图标 8 棵各含 1 条的树。这是决策 9 消灭的「一屏几十个同名节点无法区分」的镜像版：现在是几十个**不同名但都无意义**的节点。
- **没有服务器 chip**：它们走 `ServerLogo` → `AsyncMediaImage(publicContentKey = …)` → `ImageSourceIdentity.Public`，从来没有 serverId。

**用户裁定：图标不需要服务器归属，但同一批图标必须归为同一棵日志树。** 故本决策只解决类型与归组，不给 `Public` 补服务器维度（follow-up 里那条「给 Public 引入服务器归属」随之取消，改记为已由本决策否决）。

决策：`AsyncMediaImage` 新增可选 `logKind`（稳定 key），本地图标类调用点显式给出；`buildYanamixImageRequest` 用 `logKind ?: imageLogKindOf(url)`，故其余 27 处调用点零改动、Emby 图片行为不变。

- 取值：`ImageLogScope.KindServerIcon = "icon.server"`（`ServerLogo` 与服务器管理页卡片背景图）、`KindIconPack = "icon.pack"`（图标管理页的图标网格）。两者分开：前者是某台服务器的图标，后者是浏览图标包，用途不同不该合成一棵树。
- **为什么必须由调用点给出、不能在 `imageLogKindOf` 里认路径**：那要求它识别 `icon-pack-<hash>/<generation>/<filehash>` 这种内部布局，把展示层的类型推断耦合到图标缓存的目录结构上；调用点手里本来就有确切语义，直接给出即可。
- 稳定 key 而非直接写文案：类型是用户可见文本，须走 `localizedAppText`，故数据层只存 key、文案由新增的 `imageLogKindLabel` 在展示侧解析（同页面标识、请求用途的既有范式）。未知 key 按原样返回；`Images/Primary` 这类 Emby 类型本身可读，不做映射。

**实机验证**（插桩运行，图标日志 190 条）：

| traceId | 条数 |
|---|---|
| `image-load:Library::icon.server::b1` | **8** |
| `image-load:IconManagement::icon.pack:IconManagement#8:b10` | **180** |
| `image-load:ServerManagement::icon.server:ServerManagement#5:b9` | **2** |

侧边栏 8 个图标从 8 棵树合为 1 棵；图标管理页 180 个图标此前会是 180 棵树，现同为 1 棵。**含 16 位哈希类型的图片日志归零。** 插桩已按备份逐字节还原（`diff` 确认）。

**测试与变异验证**（`ImageLogScopeTest`，共 11 项）：新增 4 项——本地图标文件名经 URL 派生确实逐文件不同（**把被修的缺陷本身钉成断言**）、两个稳定 key 互不相同、稳定 key 有本地化文案、Emby 类型与未知 key 原样透传。变异确认：删掉 `imageLogKindLabel` 的两条映射 → `iconKindKeysAreLocalizedForDisplay` 变红（11 tests, 1 failed），已恢复复跑通过。

**未解决、且本轮刻意不动的一点**：侧边栏图标的页面归属仍是壳层兜底（`currentRoute`），故上表里它显示为 `Library`——你当时正好在媒体库页；切到搜索页再加载会标成 `Search`。侧边栏不属于任何页面，取当前路由本就不准确。这与决策 17 修掉的那次错标是同一机制（那次修的是标签栈内的图片，壳层兜底路径被明确保留）。用户本轮未要求，已记入 follow-ups。

### 27. 播放器轨道切换接入应用日志：观测经回调插槽下发，后端裸日志明确不并入

用户报告「播放器中进行轨道切换似乎在日志查看器中没有日志记录」。

**这次不是标签、分组或渲染问题**（前 26 条决策几乎都是），而是**日志压根没写**，且写不了：

| 事实 | 证据 |
|---|---|
| 选轨链路每一跳零日志 | `shared/video-player` 全树对 `AppLogger` / `LogDomain` / `logger` 的引用数为 **0** |
| 而且架构上写不了 | 该树 5 个模块**全都不依赖** `projects.shared.platform.api`，拿不到日志门面 |
| 播放器域此前只有 Emby 侧日志 | `LogDomain.Playback` 仅 3 个写入点（`EmbyDatasource` 请求播放信息 / 进度预览缩略图、`EmbyPlaybackReporter` 上报），播放器自身的控制动作一个都没有 |

链路上没有 state holder / 用例，overlay 直接调 `MediaPlayer`：`PlayerOverlayContent` 菜单 onClick → `VideoPlayerUi` 的 `runCommand` → `MediaPlayer.select*Track` → mpv/mediamp 引擎。`PlayerCommand.SelectAudioTrack` 虽存在但不在实际路径上（仅被自身文件与契约测试引用）。

**27a：观测经回调插槽下发，`video-player` 树不新增 `platform:api` 依赖。** `VideoPlayerUi` 新增 `onTrackSwitched: (suspend (PlayerTrackSwitch) -> Unit)? = null`，由 `feature:player`（唯一持有 `AppLogger` 的近播放器模块）注入。

被否决的替代方案：
- **给 `video-player-ui` 加 `platform:api` 依赖**。最直接，但把应用侧日志门面引入播放器模块树；该树至今与 app 层解耦（依赖只有 `videoPlayerApi` + `ui/*`），为一处观测点破这个边界不值当。插槽范式本模块已有两例（`seekPreviewImageUrl` / `videoSurface`），零新增机制。
- **只在 `PlayerPlaybackEventBridge.persistUserTrackSelection` 记**。改动最小且已包 `withPageScope`，但它由 `TracksChanged(origin == User)` 驱动——**只看得到成功的切换**。引擎拒绝选轨时压根不发该事件，于是最需要日志的失败场景恰好留不下痕迹。

**27b：上报在结果时刻、成功与失败各一条。** 新增 `runTrackCommand` 与 `runCommand` 并存：错误态处理完全相同，额外在拿到 `PlayerResult` 之后回调一次。不在点击时刻预先上报，故不产生「意图 + 结果」两条需要配对的日志（决策 9 踩过的坑）。

失败分支是**实质新增能力**：`runCommand` 原本只把 `PlayerError` 塞进 `commandError` 给 UI 显示，选轨被引擎拒绝（如 ADR-0028 修的那类 id 空间问题复发）在应用日志里一个字都不留。级别用 `Warning` 而非 `Error`——切换被拒时播放沿用原轨、仍可继续，属「降级但可继续」，与 `PlayerRoute` 既有的播放器命令失败日志同级。

**27c：插槽必须是 `suspend`。** 宿主要用 `withPageScope(PlayerPageScope)` 绑页面归属：播放器是覆盖层、连 Holder 都没有，且回调运行在 `rememberCoroutineScope()` 的组合作用域里，拿不到壳层 `entryHolder` 的自动注入。不绑则首位 chip 回退成域标签——决策 20c 正是漏绑取数路径导致播放器日志显示成「媒体库」。

**27d：不包 `withNewTrace`，记为散日志素行。** 一次选轨只产生这一条日志、不发起任何 HTTP 请求；包 trace 只会生成一个仅含单条子项的可展开操作节点。散日志素行本就是「一条独立日志」的正确形态（决策 8），且决策 19d 已给它补回首位归属 chip。相应地 `operation` **不写**（UI 层结果日志按契约不写，操作名只由业务层写），域沿用 `PlayerDanmakuEffect` 的 UI 层写法填 `LogDomain.Playback` 仅作兜底。

**27e：文案复用菜单同一函数。** `videoTrackDisplayLabel` / `audioTrackDisplayLabel` / `subtitleTrackDisplayLabel` 由 `private` 提升为 `internal`，使日志里的轨道名与用户实际点到的那一行**逐字一致**。不另写一份「`displayName ?: id`」的等价推导——那是决策 6 消除的「双份定义改一边另一边静默漂移」。字幕「关闭」项没有 track（id 与文案同时为 null），据此记成「关闭字幕」而非「切换字幕轨」。

**27f：mpv / mediamp 后端裸日志明确不并入应用日志（用户裁定）。** 后端现有输出走各自的 `System.err` / `android.util.Log`（`WindowsMpvEngine` `:904/:955`、`AndroidMpvEngine`、`DesktopMediampPlatform:195` 等），只进桌面 stdout / logcat，**不经 `StorageBackedLogger`、永不进 `InMemoryLogStorage`**。这正是「播放器里弹幕有日志、轨道切换没有」这一观感的成因。

用户裁定：后端日志量级与用途都与应用操作日志不同，后续在日志查看器里做**单独的「后端日志」切换选项**分开查看，而非混入现有应用日志。故本轮不迁移，`onSourceSelected` / 播放 / 暂停 / seek / 倍速等其余播放器命令也一并不接（范围严格限于轨道切换）。已记入 follow-ups。

**测试与变异验证**（`PlayerTrackSwitchLoggingTest`，6 项，desktop 6/6 通过）：成功态含文案与 datasource id、成功 `Info` / 失败 `Warning`、失败携带引擎原因（**把被修的缺陷本身钉成断言**）、字幕关闭不被表述成切轨、字幕关闭失败仍报原因且不编造目标、三类选轨在文案上互相可分。

变异确认两次，各恰好命中对应用例：`playerTrackSwitchLogLevel` 失败分支改回 `Info` → `successIsInfoAndFailureIsWarningBecausePlaybackContinuesOnTheOldTrack` 变红（6 tests, 1 failed）；字幕动作词去掉关闭分支 → `subtitleOffIsWordedAsTurningSubtitlesOffNotAsSwitchingToATrack` 与 `subtitleOffFailureStillReportsTheReasonWithoutInventingATarget` 双双变红（6 tests, 2 failed）。两处均已恢复，`--rerun` 复跑 6/6 通过，Android 侧 `compileAndroidMain` 亦通过。

**踩坑记录**：Kotlin **块注释可嵌套**——KDoc 正文里写 `shared/video-player/*` 会开启一个嵌套注释，随后的 `*/` 只关掉内层，外层未闭合，报 `Syntax error: Unclosed comment`。路径通配符不要写进块注释。

## 未纳入本轮

- `LogStorage.readLogsByTag` 无调用方，未清理。
- 按域/层筛选日志（当前只能按等级筛选）。数据侧枚举已就位，UI 侧留待后续。
- 日志导出/落盘功能（决策 9 的前提）。有了它之后可重新考虑「取消日志记入导出、不在查看器显示」的分层。
- `ServerTokenResolver.serverIdForUrl` 与 `resolveAll` 全项目零调用方（决策 23 走的是 `resolveRequest` 这条既有路径），未清理。
- ~~mpv / mediamp 后端裸日志（`System.err` / logcat）未迁入 `AppLogger`；日志查看器的「后端日志」切换选项未做（决策 27f，用户已裁定为后续单独一项）。~~ **已由 ADR-0050 实施**（仅 MediaMP 后端；自构建 mpv 后端按用户要求仍未接入）。注意最终形态与 27f 的措辞略有不同：mpv 日志**没有**迁入 `AppLogger`/`InMemoryLogStorage`，而是另立独立数据源（`MpvLogStore`）——27f 要求的「不并入应用日志时间线」由此更彻底地成立。
- 轨道切换之外的播放器命令（`onSourceSelected` / 播放 / 暂停 / seek / 停止 / 倍速 / 统计浮层）未接入观测插槽（本轮范围严格限于轨道切换）。

## 附带修复：`CachingMediaRepositoryTest` 既有 flaky

验证过程中发现 `CachingMediaRepositoryTest` 的陈旧刷新类测试存在既有竞态，与本次改动无关（已用 `git stash` 在原始 HEAD 上复现确认）：

| 代码状态 | 单测隔离跑 | 全套 `:shared:data:desktopTest` 上下文 |
|---|---|---|
| 原始 HEAD | 10/12 通过 | **0/6 通过** |
| 本次改动后 | 12/12 通过 | 5/6 通过 |

根因：`RecordingLogger.entries` 是普通 `mutableListOf`，而这些测试用**真实** `refreshScope`（`Dispatchers.Default`），后台刷新协程会在测试体迭代 `entries` 的同时追加日志，抛 `ConcurrentModificationException`。已改为 `CopyOnWriteArrayList`（写少读多，迭代器基于快照）。

该修复缓解但未根除：剩余失败源于测试用 `delay(500)` 赌真实后台协程的完成时机（`staleConsumersShareOneBackgroundRefreshPerCacheKey` 期望 2 次回源、实测偶发 3 次），属测试设计问题，不在本轮标签规整范围内。已记入 `docs/stage-follow-ups.md`。
