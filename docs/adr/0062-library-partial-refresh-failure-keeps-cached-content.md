# ADR-0062: 媒体库部分刷新失败保留本地内容（分区状态正交轴 + 胶囊单点提示 + rail 等高占位）

## Status

Accepted（2026-08-28）

Builds on ADR-0035（分类显隐本地重组 + 完整数据集）、ADR-0041（数据变更总线 + §4.5 重读失败保留旧数据）、ADR-0043（三平台手动刷新 + holder `forceRefresh` 契约）、ADR-0052（观看历史缓存端点）、ADR-0054（缓存优先 + 「不得拿缓存冒充刷新成功」）。

**取代** ADR-0043 关于「刷新失败**静默**」的部分（见下文 §5 与 Revision History）。

## Context

用户报告：在媒体库页点击刷新，若某个分区的请求失败，该分区组件**直接消失**（而非继续显示本地缓存已有内容），并且报错信息**显示在窗口最顶端**。

排查确认（已读代码，非推测）：

1. `LibraryStateHolder.load()` 的分区归约里，失败分区只记一条 `LibraryLoadFailure` 后 `return@forEach`，不进 `sections`；随后 `allSections = sections` 把上一轮完整数据整体覆盖。因此该 rail 不是「暂时空着」，而是**本地已有内容被抹掉**。同一次加载还会重算 `recommendationDraft`（其候选来自 `allSections`），推荐区随之跳变。

2. 同一函数存在**语义不一致**：`sections.isEmpty()`（全部分区失败）会走 `fail()` → 依 ADR-0043 保留旧内容；而部分失败却把失败分区的数据丢了。即「全失败反而保留，部分失败却丢数据」。

3. `LibraryScreen` 的 `Partial` 分支用 `Column` 把错误 `Text` 放在 `LibraryContent` 之上，而 `Content` 分支是 `YanamixRefreshablePage` 直接铺满。两态**布局结构不同**，失败瞬间整页上移。

4. 额外发现（同源问题）：`MediaRow` 在 `items.isEmpty()` 时渲染一行 `bodyMedium` 文字，高度远小于卡片行。**即便不涉及失败**，进出空态本身就在跳变。

关于「`ForceRefresh` 失败为何不回退本地快照」：这不是缺陷。`CachingMediaRepository.cachedLoad` 对 `ForceRefresh` 直接 `coordinatedRefresh(...)`、不读缓存，是 ADR-0054 的明确决策（否则「拿缓存冒充刷新成功」，违反 ADR-0043）。**回退语义的归属层是 holder 的 `preserveOnError`，不是仓储。** 本 ADR 不改仓储层。

既有可复用范式：聚合收藏 / 聚合历史 / 聚合搜索 / 详情页跨服卡片共 4 处同构实现「保留旧 items + 就地降级提示 + 局部重试」，其 domain 模型 `ServerPartition<T>(server, items, status)` 把 `items` 与 `status` 设为**正交**两轴，注释明确写了这是为「部分成功 + 降级提示」留的表达空间。媒体库页当前用自有 `LibrarySection`（无 status）+ 扁平 `LibraryLoadFailure` 列表，错误与分区对不上位置——这正是错误只能堆在页面顶部的原因。

项目内**不存在** snackbar / toast / 全局提示宿主，`YanamixNavigationScaffold` 未接 `snackbarHost`；走浮层提示属新增架构面，非复用。

## Decision

### 1. `LibrarySection` 增加与 `items` 正交的 `status` 轴

```kotlin
sealed interface SectionStatus {
    data object Loaded : SectionStatus
    data class Degraded(val error: DomainError) : SectionStatus
}

data class LibrarySection(
    val library: LibrarySummary,
    val items: List<MediaItem>,
    val status: SectionStatus = SectionStatus.Loaded,
)
```

与 `ServerPartition`/`PartitionStatus` 同构。正交是关键：`Degraded` **不代表没有内容**。「刷新失败但有旧内容」与「失败且本地无内容」的区分完全由 `items.isEmpty()` 给出，**不额外设状态位**——避免同一事实两处表达而漂移。

`status` 取默认值 `Loaded`，使既有构造点（成功路径、静默重读、测试）无需逐个改写。

`Degraded` 持有 `DomainError` 而非压平成 `String`：保留领域层错误分类，便于后续按类型分流（如只对 `DomainError.ExternalFailure` 自动退避重试，见 `PartitionRetryEligibility`）。

### 2. 失败分区保留上一轮 items，不再从 `sections` 消失

`load()` 的分区归约改为：失败分区带**上一轮 `allSections` 中同库的 items** + `Degraded` 入列，保持偏好顺序。本地也没有旧内容时 `items` 为空。

由此 `allSections = sections` 不再抹数据，同时守住 ADR-0035 的「完整数据集」与「原子一次性提交 + 同代快照」两条约束（仍是一次性提交，未引入分片渲染）。

整页 `Error` 的判定随之从 `sections.isEmpty()` 改为 `sections.all { it.items.isEmpty() }`：**只要有任一分区仍持有内容（本轮成功或保留了旧值）就继续走内容态**。这同时消除了 Context §2 的不一致。

### 3. 失败提示收敛为「胶囊单点提示」，撤除页面顶部错误行

`Partial` 分支不再在内容上方插入错误 `Text`，与 `Content` 分支布局结构完全一致（消除失败瞬间整页上移）。

提示改由左上角 `ServerBadge` 胶囊承载，紧贴刷新按钮左侧，文案只说明「部分内容刷新失败」——**刻意不列哪个库、不列错误原因**（用户明确要求）。放在胶囊内而非内容区的理由：胶囊是浮层，无论几个分区失败都不改变内容区布局。

`LibraryUiState.Partial.errors` 保留，但用途变更：只承载「本轮有失败」这一事实供胶囊判断；具体哪个分区失败改由该分区自己的 `SectionStatus` 就地表达。原按库名拼接的 `displayText()` 随顶部行一并废弃。

### 4. rail 三态等高，占位尺寸由真实卡片构成推出

rail 位置的三种状态行高一致，进出任一状态都不跳变：

| 状态 | 渲染 |
|---|---|
| 有内容（含 `Degraded` 但有旧 items） | 照常渲染 rail，**该位置零提示** |
| `Degraded` 且 `items` 为空 | 等高错误占位 + 重试按钮（挂 `SectionHeader` 的 chevron 之后） |
| 成功但 `items` 为空 | 等高空态占位，无重试（不是失败，无可重试） |

**占位高度不写死 dp**，而是用与真实卡片完全相同的构成搭出：`cardHighlightPadding` + 图片区（海报 `posterHeight` / 继续观看 `continueWatchingCardImageHeight`）+ 标题行（1 行）+ 副标题行（`bodySmall`，1 行）+ `cardHighlightPadding`。

理由：标题/副标题行高来自字体度量，随主题字体与显示密度变化，写死总高必然与真实卡片错位——那正是本次要修掉的跳变。两行文本占位用 `" "`，沿用 `ContinueWatchingCard` 副标题「始终占位」的既有手法。

继续观看的占位走自己的横版 16:9 约定（`continueWatchingCardWidth` / `continueWatchingCardImageHeight`），**不套海报卡的 210dp**。

顺带修掉 Context §4 的既有空态跳变（`MediaRow` 的短文字行改走同一占位）。

### 5. 继续观看的失败语义

`LibraryContent` 增加与 `watchHistoryItems` 正交的 `watchHistoryFailed` 信号（继续观看不是 section，无 `SectionStatus` 可挂）。

需要独立信号的理由：「成功但为空」（用户确实没有在看的内容）与「失败且无内容」在 UI 上**必须区分**——前者本就不该出现该区块，后者要显式暴露失败，不能伪造成空（AGENTS.md 错误处理原则）。

有旧内容时照常渲染 rail、位置零提示（提示只在胶囊）；失败且无内容时该区块**仍须出现**，渲染等高占位 + 重试。

### 6. `SectionHeader` 新增 `afterTitle` 插槽

紧跟标题（及 chevron）之后、**不并入标题点击区**。与既有 `actionLabel`/`onAction` 的区别：后者渲染在行尾最右端（标题 `weight` 之后），用于「查看全部」这类行级操作；`afterTitle` 紧贴标题，用于挂该分区自己的重试按钮——位置需与标题相邻才能表达「是这个分区失败了」。

重试按钮复用公开的 `YanamixRefreshButton`。媒体库的分区加载没有独立的单库重试入口（一次刷新会重读全部分区），故其语义等同整页手动刷新。

## 与 ADR-0043 的冲突及取代

ADR-0043 L25 / L104 把手动刷新失败定调为「保留旧内容 + **静默**」，并记录「覆盖为 Error」是经 AskUserQuestion 确认后否决的。

本 ADR **取代其中「静默」这一条**，理由：静默会让用户误以为刷新成功了。用户明确要求「保留旧内容，但在刷新按钮一侧胶囊中提示部分内容刷新失败，不显示具体失败内容」。

**保持不变**的部分：ADR-0043「保留旧内容 + 仅清 `isRefreshing`、不覆盖为 Error、不伪造成功、不注入 logger」全部继续有效；ADR-0041 §4.5 重读失败保留旧数据继续有效。本 ADR 只是把「失败这一事实是否对用户可见」从「不可见」改为「一处非侵入可见」。

需要说明的既有状态：`LibraryUiState.Partial` 本身**无 ADR**（由 change proposal follow-up + 提交 `dcfe61f6` 引入，KDoc 写的是「首屏加载」），而 `stage-follow-ups.md:134` 又要求「Partial 也沿用手动刷新保留语义」。本 ADR 一并把 `Partial` 的适用范围明确为**首屏与手动刷新共用**，并明确其 `errors` 的新用途（§3）。

## Consequences

- 刷新某分区失败不再让该 rail 消失，本地缓存内容继续可浏览；失败仍显式可见，不伪造成功、不静默吞掉。
- 全失败与部分失败的语义统一（都保留可用内容），消除原有不一致。
- 页面布局在「成功 / 部分失败 / 空」三态间不跳变，含修掉此前既有的空态跳变。
- 失败提示全页只有一处（胶囊），失败分区数量不影响布局。
- `items` 与 `status` 正交后，「部分成功 + 降级」在媒体库页有了与聚合三页一致的表达方式，跨页范式收敛。
- `SectionHeader.afterTitle` 为其它页面的「标题旁局部操作」留了同一入口，避免各页再平行拼一套。
- 未引入任何超时、重试上限、长度截断或静默降级（AGENTS.md 禁止无依据防御性编程）。`Degraded` 持有原始 `DomainError`，为后续按错误类型分流留了口子但本轮不启用。

## Alternatives Considered

1. **在仓储层让 `ForceRefresh` 失败时回退本地快照**：与 ADR-0054 L162「拿缓存冒充刷新成功违反 ADR-0043」直接冲突，且会让「刷新失败」这一事实在数据层被抹掉；放弃。回退归 holder。
2. **错误文本挂在失败 rail 下方**（聚合三页的做法）：用户明确否决——不希望在 rail 位置出现错误文字。改为胶囊单点提示 + rail 位置零提示。
3. **保留页面顶部提示但改为叠加浮层**：布局不再被挤压，但项目内无 snackbar / toast / 全局提示宿主，需新建该层基础设施；且错误与具体 rail 仍对不上位置；放弃。
4. **给 `SectionStatus.Degraded` 再加「是否有旧数据」字段**：同一事实两处表达，易漂移；`items.isEmpty()` 已足够判定；放弃。
5. **完全静默（严格遵守 ADR-0043 L104）**：改动最小、无文档冲突，但用户无从得知刷新其实失败了，与用户诉求相悖；放弃，并显式记录对该条的取代。
6. **占位高度写固定 dp**：标题/副标题行高随字体与密度变化，写死必然与真实卡片错位，等于没修跳变；且属 AGENTS.md 禁止的无依据硬编码；放弃。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-28 | v1.0 | 初版：`LibrarySection.status` 正交轴、失败分区保留旧 items、胶囊单点提示取代页面顶部错误行、rail 三态等高占位、`SectionHeader.afterTitle` 插槽；取代 ADR-0043 的「刷新失败静默」 | 用户报告刷新失败导致分区组件消失且报错占据窗口顶端 |
| 2026-08-28 | v1.1 | 五条修订（见下文 §Revision v1.1 详述）：① 重试按钮门控放宽为「只要 `Degraded`」；② `Content`/`Partial` 归一为单一 `LibraryContent` 调用点；③ 静默重读改逐库独立替换；④ `fail()` 与 `reloadWatchHistory` 失败带上 errors；⑤ 静默重读不清 errors，并补上「重读成功撤销该来源错误」的对称面 | v1.0 落地后用户报告四个缺陷：失败分区无重试入口、刷新结束整页闪一下、刷新失败后部分本地内容不再加载、网络失败但胶囊无提示 |
| 2026-08-28 | v1.2 | 局部继续观看重读按提交时最新内容态合并；内容态刷新进行中重复触发直接 no-op | 合并质量检查发现局部重读可能覆盖同代静默缓存更新，且重复刷新会违反 request-ownership 的同一可见内容防重契约 |

## Revision v1.1 详述（2026-08-28）

v1.0 落地后用户报告四个缺陷。排查确认（已读代码）它们互相咬合，其中三个由 v1.0 自身的实现收窄引入。

### 1. 失败分区没有重试按钮（缺陷一）

v1.0 把按钮双重门控在 `degradedWithoutContent`（= `Degraded` **且** `items.isEmpty()`）上。而 v1.0 §2 的全部意义正是让失败分区**保留旧 items**——于是「刷新失败但本地有内容」这一最常见场景 `items` 非空，按钮反而不出现。用户只看到胶囊说「部分内容刷新失败」，无从知道是哪个库、也无法就地重试。

**改为**：只要 `section.status is Degraded` 就渲染重试按钮，不再要求本地无内容。按钮由此承担两个职责——既是「是这个库失败了」的定位标记（呼应胶囊那句不列库名的提示），也是该库的重试入口。继续观看侧同一约定（`watchHistoryFailed` 即给按钮）。

这不改变 §4 的三态表格：**rail 位置**仍然零提示，按钮挂在 `SectionHeader` 的 chevron 之后，不进内容区。

### 2. 刷新结束整页闪一下（缺陷二）

`Content` 与 `Partial` 原是 `LibraryScreen` 中 `when` 的两个分支，各自持有一个独立的 `YanamixRefreshablePage` + `LibraryContent` 调用点。Compose 按**调用位置**确定身份，跨分支切换等于整棵子树销毁重建：`LazyColumn` 滚动位置、`rememberLazyListState`、rail 图片加载态全部丢失重来。刷新成功也闪，因为 `Partial → Content` 同样跨分支。

v1.0 §3「撤掉顶部错误行使两态布局一致」只统一了**视觉**，没统一**调用点**，故未解决此问题。

**改为**：先把两态归一到 `LibraryContentSnapshot`（`Content` 的 `errors` 视作空），由**单一** `LibraryContent` 调用点渲染；`when` 只负责 `Loading`/`Error`/`Empty`。两态互转降级为纯入参变化，子树保持存活。

考虑过的替代：把 `Partial` 彻底删掉、让 `errors` 成为 `Content` 的字段。更彻底，但波及状态模型、全部测试与本 ADR 的描述面；同样能解决闪烁的前者改动可控，故选前者。

### 3. 刷新失败后某些本地内容不再加载（缺陷三，最严重）

`reloadFromCacheSilently` 原有「任一库 `CacheOnly` 未命中就整次 `return`」的收窄（v1.0 KDoc 第 3 条），理由是避免「某几个 rail 换新、其余留旧」的错位。

但 v1.0 §2 让失败分区带着旧 items + `Degraded` 留在 `allSections` 后，**未命中缓存的库往往正是刚刷新失败的那个**（`ForceRefresh` 不写缓存，失败更不会落库）。于是其它库落库触发的静默重读会稳定命中这个 `return`，本地确有新快照的库也一起不更新——正是用户看到的「刷新失败之后某些本地内容直接不加载」。

**改为**逐库独立替换：未命中的库**保留其现有 section（连同 status）**，命中的库换新内容并把 status 归位 `Loaded`。这不会产生错位——未命中的库保持原样、不被清空。

同时修掉 v1.0 的一处附带缺陷：该路径原先用 `LibrarySection(library, items)` 构造、**未传 status**，走默认 `Loaded`，一旦提交会把 `Degraded` 悄悄擦成 `Loaded`。

继续观看未命中时同样保留旧值，但**不重算 `recommendationDraft`**——ADR-0052 要求「继续观看 → 推荐 → hero → coverSeed → 场景主题」整链用同一份快照算定，拿旧继续观看配新 rail 去重算会让推荐轮播跳变、触发 480ms 全色板动画。

### 4. 网络失败但胶囊无提示（缺陷四）

三条独立路径都会让失败无声：

- `load()` 的 `fail()`：`preserveOnError` 是 `Content` 时恢复成裸 `Content`、不带任何错误。**全部分区失败**走的正是这条（v1.0 §2 把整页 `Error` 判定改成 `sections.all { it.items.isEmpty() }` 之后更常走到）。这是 ADR-0043「静默」的残留行为。
- `reloadWatchHistory` 失败：原先直接 `Unit`。
- `reloadFromCacheSilently` 提交时把 `Partial` 换成 `Content`，清掉 `errors`。

**改为**：前两条失败时带上 errors（`Content` 升格 `Partial`；`fail()` 无具体失败项时兜一条 `LibrarySection` 归属的整体失败，不伪造成功）。既然 v1.0 已判定部分失败要提示，全部失败更该提示——这是同一条取代 ADR-0043「静默」的延伸，不是新决策。

第三条见下。

### 5. 静默重读不得清除 errors，但重读成功必须撤销该来源的错误

`reloadFromCacheSilently` 提交时若当前是 `Partial`，**只替换内容字段、保留 `errors`**。理由：该路径走 `CacheOnly`，拿到的只是**本地快照**，不代表网络已恢复；失败是否解除只能由「下一次真加载成功」决定，不能被一次零网络的缓存重读宣布解决（同 ADR-0054「不得拿缓存冒充刷新成功」的精神）。重建落到 `Empty` 等非内容态时保持现状，静默路径不降级已显示的页面。

对称面（实现时补上，v1.1 计划未列）：`reloadWatchHistory` **成功**时必须撤掉 `WatchHistory` 那条错误项，否则一次失败会永久钉住胶囊提示，即使继续观看早已刷新成功。该路径有权这么做而静默重读没有——它走的是 `ForceRefresh`（服务器真值）。分区侧错误不受影响，只有 errors 全空时才降回 `Content`。

## Verification

- `:shared:feature:library:compileKotlinDesktop`、`:shared:ui:foundation:compileKotlinDesktop` 通过。
- `:shared:feature:library:desktopTest` 全部通过。
- 新增回归 `refreshFailureKeepsPreviousSectionItemsAndMarksDegraded`：首屏两库成功 → 刷新时第二库失败 → 断言该分区保留首屏 items 且标记 `Degraded`、`isRefreshing` 已清。
- 修正两条此前把缺陷断言为预期的测试（`concurrentBrowseFailuresKeepLibraryOrderInPartialErrors`、`failedLibrarySectionKeepsSuccessfulSectionsAndExposesPartialState`）：失败分区现出现在 `sections` 中并带 `Degraded`。
- **未验证**：三端真机上胶囊提示与 rail 占位的实际观感，以及等高占位在不同字体缩放下与真实卡片的像素级一致性（需运行时布局断言或真机核对）。

### v1.1（2026-08-28）

- `:shared:feature:library:desktopTest` 全部通过，共 36 个用例（`LibraryStateHolderTest`），模块全套 100 个用例 0 失败。
- 新增 4 条回归：
  - `silentCacheReloadReplacesHitLibrariesEvenWhenAnotherLibraryMissesCache`（缺陷三）：两库，其中一库 `CacheOnly` 未命中；断言命中库换到新快照、未命中库保留原 items 而非被清空。这条在改动前会失败——旧代码整体 `return`，命中库也拿不到新内容。
  - `silentCacheReloadKeepsPartialErrorsWhileRefreshingContent`（缺陷四/决策 5）：`Partial` 态下静默重读；断言内容已换新而 `errors` 仍在（状态仍是 `Partial`），即一次零网络的缓存重读无权宣布网络已恢复。
  - `dirtyWatchHistoryReloadFailureSurfacesAsPartial`（缺陷四）：置脏后 `onVisible` 重读失败；断言 `Content` 升格 `Partial` 且带 `WatchHistory` 错误、旧继续观看数据保留。改动前该路径是 `Unit`，完全无声。
  - `successfulWatchHistoryReloadClearsOnlyWatchHistoryError`（v1.1 期间发现的对称缺陷）：先失败留下错误、再成功重读；断言 `WatchHistory` 错误被撤销、分区侧错误不受影响。
- 修正两条因决策 4 而语义改变的既有测试：`forceRefreshFailureKeepsOldContentAndClearsRefreshing` 与 `supersededLoadFailureCannotOverwriteNewerContentWithError` —— 内容态刷新失败现在落到 `Partial`（带错误）而非裸 `Content`，这正是决策 4 的目的。两者的原有断言（旧内容保留、`isRefreshing` 已清、旧代不得覆盖新意图）全部保留不变。
- **未验证**：缺陷二（跨分支重建导致的闪烁）只做了结构性修正——`Content`/`Partial` 已归一到单一 `LibraryContent` 调用点，但「刷新结束不再闪一下」需真机核对；单测无法断言 Compose 子树是否被销毁重建。同样未验证的还有 v1.0 遗留的两项真机观感条目（见上）。

### v1.2（2026-08-28）

- 新增 `dirtyWatchHistoryReloadMergesIntoLatestSilentlyReloadedSections`，确定性复现「继续观看 ForceRefresh 挂起期间，Browse 缓存事件先更新 rail」的交错；提交必须保留最新 rail，不能用请求启动时快照回退。
- 新增 `forceRefreshWhileAlreadyRefreshingDoesNotRestartTheSameLoad`，断言同一内容已刷新时重复触发不增加 `libraries()` 调用、不取消并重启当前请求。
