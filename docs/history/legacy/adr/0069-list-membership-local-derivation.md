# ADR-0069：列表成员关系本地派生（本地优先的最后一块）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0069-list-membership-local-derivation.md`，原SHA`7a3eab6b05b0afd4f1e4d8df0c787dc445b8ea62d2121639664e92a3611a6315`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[local-membership.md](../../../development/data/local-membership.md)、[request-cache-lifecycle.md](../../../development/data/request-cache-lifecycle.md)、[request-ownership.md](../../../development/ui/request-ownership.md)、[quality.md](../../../development/quality.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[local-membership](../../../development/data/local-membership.md)、[request-cache-lifecycle](../../../development/data/request-cache-lifecycle.md)、[request-ownership](../../../development/ui/request-ownership.md)、[quality](../../../development/quality.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

Resume/Favorites清单、候选成员、本机准入/GC有效；全库/按库/Ancestors/双轴增量及旧G1/G3覆盖被后续反证替代，保留P5p逐轮人工裁定。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

- 状态：**Accepted（2026-08-30，用户确认）—— P5 已实施并收口（2026-09-14），P7 清理完成（2026-09-15，水位单列见 v1.37）；真实 Emby 代价见 §4.8.6/§4.10；真机验收见 redesign v5.15 与 gate-4 报告。**
  **G1 已全部实测收口，无剩余前置。**
- 日期：2026-08-30
- 阶段：本地优先数据层重构 **P5**（排在最后）
- 关联：补上 [ADR-0068](0068-local-first-write-queue-and-overlay.md) 覆盖层够不着的缺口；
  依赖 [ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md) 的存储基础；
  重新审视 [ADR-0045](../../../adr/0045-cache-and-image-loading-identity-lifecycle.md) 的查询快照作为拉取单位
- 提案：[`local-first-data-layer-redesign.md`（归档索引）](../../archive.md#source-ab29bab775dfc9889c6be50e6129cde8362aeb5f)

> **§2 的两条实测（G1）会实质改变设计。在 G1 完成前不得开工。**
> —— **G1 已于 2026-08-30 在 nyamedia（Emby 4.8.0.62）完成,结果见 §2。
> 两条中第 1 条的答案是「否」,已改变水位线方案(§3);第 2 条的答案好于预期。
> 另实测出一条未预料的约束(§2 结论 3)。**

## 背景

### P4 之后仍然存在的缺口

离线看完一集，该集「已看」立即生效，但「继续观看」里它**不会消失**、下一集**不会补上**；
离线收藏一部电影，收藏页里**不会出现它**。

因为列表成员关系由服务端响应决定（`CachedQueryResult` 就是响应的存档），
而覆盖层贴在**条目字段**上，够不着**名单**。

⇒ **P5 不是可选优化，它是本地优先的最后一块。**

> **【v1.0 已废弃】** v1.0 把 P5 写成「省一次网络请求的优化，可无限期推迟」。
> **该定位是错的**（决策 20）：P5 真正的价值不是省请求，而是让本地修改能够影响列表成员关系。

### 但它仍排在最后

它是唯一依赖**未验证协议能力**的阶段，也是唯一改变「一次拉多少数据」代价画像的阶段。
前四阶段的收益不应被它的不确定性绑架。

## 一处必须更正的既往判断

> **【v3.3 已废弃】原判断：「Emby 增量拉取能力不存在。`MinDateLastSaved`、`DateLastSaved`、
> ETag、`If-None-Match` 全部零命中，协议文档亦无记载。」**

前半句（**本仓**零命中）成立；**后半句已被推翻**。

该结论是在 `docs/external/emby-sdk` **尚未就位**时、仅凭手写摘要 `docs/protocols/01-emby.md`
得出的——而那份摘要自己就把 SDK 指定为唯一权威来源（`:28`）。

**这是一类独立的方法论错误，与此前三次的「分环节验证」不同源，须单独记取：
来源不可得时只能记为「未知」，不得记为「不存在」。**

### 按官方 SDK（`4.9.5.0 Release`）复核的实际能力

| 原语 | 形态 | 证据 | **实测后的可用性** |
|---|---|---|---|
| `MinDateLastSaved` | 查询参数，按服务端元数据最后保存时刻过滤 | `openapi_v3.json` **114 处**；已确认挂在 `/Items`（`:8964`）与 `/Users/{UserId}/Items`（`:80827`）——**正是本应用实际使用的两个端点** | ✅ **可用**，且已实测只随元数据变化推进 |
| `MinDateLastSavedForUser` | 查询参数，按**用户数据**最后保存时刻过滤 | 同上，**57 处**。直接对应「哪些条目的收藏/已看/进度变过」 | ✅ **可用**，已实测收藏后即命中 |
| `ItemFields.DateLastSaved` | 可请求字段 ⇒ 水位线可读回 | plugin-api `ItemFields` 枚举 | ❌ **不可用**。4.8.0.62 显式请求也不返回该字段（§2 结论 1） |
| `ItemSortBy.DateLastSaved` | 可排序 | plugin-api `ItemSortBy` 枚举 | ⚠️ **未测**，且方案不依赖它 |
| `BaseItem.DateLastSaved` | 服务端实体属性，含 `IsGreaterThanDateLastSaved(DateTimeOffset)` | plugin-api `BaseItem` | 服务端内部属性，不对外暴露（与结论 1 一致） |
| `InternalItemsQuery.MaxDateLastSaved` | 服务端还支持上界 | `api_metadata.json:7376` | ⚠️ **未测**，HTTP 层是否有对应参数未确认 |

**ETag / `If-None-Match` 确认不存在**（各 0 处）—— HTTP 层条件请求确实没有。
但那不是唯一的增量形态，而按 `DateLastSaved` 水位线拉取更契合本地库。

⇒ **G1 不再是 go / no-go 门，而是「按哪种形态实现」的输入。**

## 决策

### 1. 本地不能复用现有的两份「库 → 条目」表示，必须自建成员关系

> **【v1.32 Superseded：库维度已随 §4.10 移除】** 本节为按库派生海报墙而立的「成员行必须
> 带库」规矩已整体作废——海报墙 P5o.2（§4.8.2）退回快照、库详情页标签自带 `ParentId` 接口
> 之后，该维度失去全部服务对象，却仍强迫本机准入先解析归属（P5i 死锁、P5k 方案 A 皆由此
> 而生）并把启动同步拖入逐条 Ancestors。「必须自建成员关系表」保留——退为**无库**候选集。
> 见 §4.10。

> **【v3.3 已废弃】原记录：「本地是否已有可信且完整的库→条目清单？代码里看不出答案，须实测。」**
> —— **判断过保守，代码直接给出了答案。**

两份候选**都不可用**，且都是从写入路径直接读出的事实，不是多环节推导：

**`ItemLibraryAttribution` —— 结构性不完整。** 写入只有两条路径：
- `LibraryBrowserStateHolder.cacheSeriesAttribution`（`:272-278`）**只写 `MediaType.Series`**，
  且只写用户实际打开过的库；
- `resolveItemLibraryId`（`CachingMediaRepository.kt:554-575`）按需单条回填。

**电影、集、季、合集从不写入；没打开过的库从不写入；无回填任务、无完整性不变量。**
（另外该表已有 `library_id` 方向索引与 `selectItemIdsByLibrary` 查询（P3 补入），
但已声明的 `selectLibraryIdByItemIds` 仍为零调用点；这些结构能力消除的是查询缺口，**救不了完整性**。）

**`CachedMediaItem.library_id` —— 语义就是错的，不只是覆盖面问题。**
该列可空，唯一来源是 Emby 的 `parentId`（`EmbyMediaMapper.kt:99`、`:140`）。
而 `parentId` 是**直接父级**：集的 `parentId` 是季 id，季的 `parentId` 是剧集 id ⇒
**对嵌套类型它根本不是库 id**。`ItemLibraryAttribution` 作为独立表存在，正是因为这一点。

> **【v1.25 部分废弃 / Superseded】**「按库全量枚举一次」已被 §4.8 推翻；「自建成员关系表 +
> 增量维护」继续成立。

⇒ **P5 必须自建成员关系表：按库全量枚举一次，之后靠 `MinDateLastSaved` 增量维护。**

### 2. G1 实测结果（2026-08-30，nyamedia / **Emby 4.8.0.62**）

> **实测环境与 SDK 文档版本不同**:SDK 文档是 `4.9.5.0`,被测服务器是 `4.8.0.62`。
> 下面的结论以**被测服务器**为准——因为那就是用户实际在用的版本。

#### 结论 1:`DateLastSaved` **不在响应里**,水位线无法逐条读回

显式请求 `Fields=DateLastSaved` 后,首条 Movie 返回的字段只有:

```
BackdropImageTags, Id, ImageTags, IsFolder, MediaType,
Name, RunTimeTicks, ServerId, Type, UserData
```

**没有 `DateLastSaved`。** plugin-api 的 `ItemFields` 枚举里有该成员,但 4.8.0.62 的序列化不输出它。
4.9+ 是否输出**未知,且不予依赖**——设计不能建立在用户没有的版本上。

⇒ **`ItemFields.DateLastSaved` 这一条从「可用原语」中划掉。** 表里保留该行只作为文档矛盾的记录。

#### 结论 2:两个过滤器的分工是**干净分离**的,这比预期更好

单变量实测(收藏前 → POST 收藏 → 定向查询 → DELETE 恢复):

| 过滤器 | 仅改收藏后 | 含义 |
|---|---|---|
| `MinDateLastSavedForUser` | **命中,`TotalRecordCount=1`** | 用户数据水位 |
| `MinDateLastSaved` | **未命中,`TotalRecordCount=0`** | 元数据水位 |

⇒ **用户数据的变化不会推进元数据水位。** 两个轴互不污染:
可以只拉「这个用户的收藏/已看/进度变了哪些」而**不必重拉元数据**。

这是 P5 真正需要的能力——它解决的是**别的设备改了什么**(手机、网页端、另一台机器)。
本机自己的改动由 P4 的队列负责,不需要这条通道。

#### 结论 3:**`IncludeItemTypes` 必须显式给出,但可以一次给多个**

> **【v1.33 部分废弃】** 「一次增量扫描」的请求形态已随 §4.10 消失——同步不再发增量请求；
> `IncludeItemTypes` 必须显式携带的教训对清单查询与集级补取仍成立。原文保留。

同一条定向查询(均带 `Recursive=true`),三次单变量实测:

| `IncludeItemTypes` | `TotalRecordCount` | 说明 |
|---|---|---|
| （不带） | **0** | **漏掉了确实变更过的条目** |
| `Movie` | 1 | 命中（测试条目是 Movie） |
| `Series` | 0 | 正确——测试条目不是 Series |
| **`Movie,Series`** | **1** | **多类型合并可用,且没有漏掉该变更** |

**成因未查明,不猜。** 按直觉不带类型过滤应当返回**更多**而非 0,这是反直觉的;
本轮只确定「必须带」这个事实,不推测服务端为何如此。

**对策(已由第四行实测确定,代价比先前判断低得多)**:

> **增量拉取的查询必须显式携带 `IncludeItemTypes`,但目标类型可以一次列全。**
> 一次增量扫描是 **1 个请求**,不是每类一个。
>
> 被否定的假设是「不带类型过滤 = 拿到全部变更」;
> **没有**被否定的是「一次查询可覆盖多个类型」。

> **【v1.23 部分废弃 / Superseded】** 上框「一次增量扫描是 **1 个请求**」这一**请求数结论**已被
> §4.6 推翻：metadata 轴改为按库枚举后，全量 1+N、增量 N（N=库数量）。
> 推翻理由是本条结论隐含「响应能给出库归属」，而该前提经实测否定（§4.6）。
> **本条其余部分不变且继续成立**：`IncludeItemTypes` 必须显式携带，且可一次列全——
> 逐库查询仍然一次列全 `Movie,Series`，N 来自库维度而非类型维度。

> **须写进测试的约束**：断言增量查询**始终携带** `IncludeItemTypes`。
> 这条不能只靠注释——它的失败形态是**静默的**:漏掉 `IncludeItemTypes` 会返回 0
> 而不报任何错,表现为「没什么变化」,是最难被发现的一类缺陷。

（仓内已有一条相关但**方向相反**的既有教训:条目端点即便带 `IncludeItemTypes&Recursive=true`
也可能返回**非**请求类型,须客户端按 `mediaTypes` 收敛。本条是**漏返**,与之不同源,须分别记。）

### 3. 水位线来源:用服务端时钟,不用客户端时钟

> **【v1.33 部分废弃】** §4.10 后水位不再驱动任何增量请求——它只作投影就绪标记
> （metadata 水位非空）与派生新鲜度；serverDate−1s 的取值与提交原子性（§3.2）不变。
> 原文保留。
> **【v1.37 注（P7.5）】** 双列已合并为单列 `watermark_epoch_ms`（schema 10）——就绪
> 判据与派生新鲜度不变，判据从「metadata 列非空」逐字迁移为「watermark 列非空」。

结论 1 使逐条水位线不可得,水位线只能是**一次查询的时间点**。两个候选:

| 方案 | 判断 |
|---|---|
| 客户端时钟(响应到达时刻) | **否决。** 客户端快于服务端时,水位线落在未来,**会永久漏掉这段时间内的变更**——静默丢数据 |
| **HTTP 响应的 `Date` 头**(服务端时钟) | **采纳。** 它就是服务端在响应那一刻的时间,结构上不存在偏移 |

**一处必须写明的重叠**:`Date` 头的精度是**秒**。与水位线同一秒内发生的变更可能被漏掉,
故下次查询须以 `Date - 1s` 为水位线。

这**不是**无依据的防御性余量,理由有二,均须记在实现注释里:
1. **客观限制**:HTTP `Date` 的格式精度就是秒(RFC 9110),不是可选的实现精度。
2. **代价为零**:三类操作全部 set-to-value 幂等(ADR-0068 §5),重复处理一个条目无副作用。

#### 3.1 `Date` 头已实测存在（2026-08-30）

```
HTTP/1.1 404 Not Found
Date: Sun, 30 Aug 2026 07:30:51 GMT
```

nyamedia 确实提供服务端 `Date`。**G1 至此全部收工。**

#### 3.2 但采集方式必须限定：`Date` 只能取自**成功交付了该批增量的那个响应**

上面这条实测**自带一个警告**：该请求是 `HEAD /emby/System/Info`，服务器返回 **404**，
**却仍然带了 `Date`**。

⇒ **`Date` 的存在不代表这次请求成功。** 由此两条实现约束：

1. **不建专用探针请求。** 不要为取水位线单独发一个 HEAD/GET——多一次往返，
   且如上所示还可能返回 404。水位线**搭在增量查询自己的响应上**即可。
2. **不做「全局统一采集」。** 不得设一个「随便哪个响应回来就更新一下服务端时钟」的钩子。
   `Date` 必须与**这一次增量查询**绑定：

   > 只有当该次增量查询 **①返回 2xx、②结果已成功落库** 之后，
   > 才用**同一个响应**的 `Date` 提交水位线；三件事在同一个事务里成立或一起回滚。

   否则会出现最糟的一种失败：查询失败了（或落库失败了），水位线却前进了——
   **那批变更从此永远不会再被拉到，且不报任何错。** 这与 §3 否决客户端时钟是同一个理由。

> 本节两条**必须写进实现注释**。它们看起来像谨慎，实际是由上面那个 404 实测直接推出的：
> 「有 `Date`」和「这次成功了」是两件独立的事，代码里不能把它们当成一件。

### 4. G4 实测结果:顶层规模完全可行,但**集级规模仍未测**

nyamedia,17 个媒体库,`IncludeItemTypes=Movie,Series` **合计 2322**:

| 规模档 | 库 |
|---|---|
| >300 | 番剧 617、新番计划 319 |
| 100–300 | 电视-华语 253、剧场版 215、电影-欧美 207、电视-欧美 150、电视-日本 129、电影-用户上传 124、电影-华语 108 |
| <100 | 电视-用户上传 69、电视-韩国 45、电影-韩国 30、电影-日本 22、动漫-华语 17、纪录片 16、演唱会 1、播放列表 0 |

**顶层成员关系:可行,且余量很大。** 2322 行的量级对 SQLite 与全量枚举都无压力;
单库最大 617,分页拉取是个位数请求。

> **【v1.23 部分废弃 / Superseded】** 「分页拉取是个位数请求」这一**请求数**描述已被 §4.6 推翻
> （全量 1+N、增量 N，本表这台 `nyamedia` 的 N=17）。**规模结论不变且继续成立**：
> 2322 行对 SQLite 与全量枚举仍无压力。另：本表这台服务器正是 §4.6 实测「响应不返回
> `ParentId`」的故障服务器。

> **⚠️ 但 G4 只关闭了一半。** 上表统计的是 `Movie,Series`——**集(Episode)没有统计**。
> 而「继续观看」、已看态、续播位置**全部作用在集级**,正是 §1 缺口的所在地。
> 11 个 tvshows 库共 1615 部剧集。

#### 4.1 但集级**全量**枚举很可能根本不需要 —— 须先定作用域,再决定要不要测

逐条推敷 §1 那两个缺口实际需要什么：

| 缺口 | 需要的本地数据 | 规模由什么界定 |
|---|---|---|
| 库分区浏览 / 首页 rail | **顶层成员关系** | **2322，已测,可行** |
| 收藏页出现离线收藏的条目 | 该用户的收藏集合 | 用户收藏数,天然很小 |
| 「继续观看」里已看的集消失 | **有续播位置的条目** | **只有用户播过的才有续播位置** ⇒ 由用户活动量界定,不是库规模 |
| 「继续观看」里补上下一集 | 该剧集的集列表 | **用户打开过的剧集**——`CachedMediaDetail` 的 blob 里已经有全部集 |

⇒ **需要的不是「全部 1615 部剧集的所有集」,而是「用户碰过的那些」**,
而后者今天就已经在本地了(详情 blob)。

**唯一的边缘情况**：别的设备播了某一集,而本机从未打开过那部剧集 ⇒
本地没有它的集列表。**对策是按 `MinDateLastSavedForUser` 的增量结果做定向补取**
（`Ids=` 批量取详情已验证存在），**不是预先全量枚举**。

⇒ **决策（2026-08-30 用户确认）：P5 采用「顶层全量 + 集级按需」，不做集级全量枚举。**
**G4 后半（集级规模）据此免测。**

**这一条是设计推敷，不是实测结论。** 若实施时发现某个 rail 的派生确实需要跨全库的集级视图，
本节即失效，届时须先补测再改设计——**不得直接改成全量枚举而不重新评估代价**。

一条命令即可测（每个 tvshows 库一次），留作备用：
```
{base}/emby/Users/{userId}/Items?ParentId={libraryId}&Recursive=true
  &IncludeItemTypes=Episode&Limit=0&EnableTotalRecordCount=true
```

#### 4.2 清除时已经建立的列表订阅（v1.12）

P5 关门判据 5 选择的语义是：**同一 Default 订阅在缓存清除完成后重新选择 SQL 上游，
经 DefaultMiss 重新校验并取得新内容**，不是靠重新打开页面恢复。清除期间不消费旧代次查询的
中间结果；成功回源并落库后不得发射 NotFound。CacheOnly 仍以真实 Miss/NotFound 表达缺失，
绝不因这次通知发起网络请求；后续同 scope 写入后可以恢复内容。

清除通知与数据库由同一个 `SqlCacheLifecycle` 拥有，按全局、服务器、用户三种实际范围生效。
清除开始与 finally 完成分别形成代次栅栏；完成后重建受影响的订阅及刷新意图，未受影响的
scope 不重建。SQL 回滚时原异常仍由清除调用传播，重新读取的是持久层真实状态，不把清除失败
报告成成功。保留旧快照四条 SELECT、构造零 SQL、12 小时 TTL 和既有 single-flight/取消规则。

原实现的实际红证据：`build/p5-gates/gate-5-tracer-red-detail/after-xml/`。
清除后的 `Miss + Idle` 触发 Resource 不变量并使 Flow 结束，回源次数为 0；并非用户取消。
修复与兼容性验证结果由独立判据 5 报告记录，不以本节决策代替测试通过。

#### 4.3 已打开剧集的生产读路径（v1.13）

> **待修正（2026-09-08，真机反证）**：本节关于覆盖面成立的验收推论已废弃 / Superseded，
> 原实现说明保留。用户标记已看后原集仍在继续观看，仅进度条消失，在线与同步后相同；集收藏
> 仅手动刷新后出现。fake 未按 mediaTypes 完整收敛，不能把局部 hook 测试绿当作真实页面成立。
> G1 当前未收口，具体运行根因待查；原话与覆盖缺口见 gate-1 / gate-4 报告。不修改 §1/§2/§3
> 决策或 §4.2 的长寿订阅语义。

关门判据 1 的生产 hook 测试严格让顶层查询只返回 Movie/Series。继续观看的集候选因此须
合并当前库成员对应、当前用户已经缓存的详情集列表，并用同源 effective user state 还原。
已有 canonical 集摘要优先；详情只提供其实际拥有的摘要字段与所属剧集/库关系。
这不把集写进顶层枚举，也不访问未触及剧集的远端详情。

本地操作后的列表必须由同一个 Flow 发射，不能仅靠再次调用 suspend 读证明生产更新。
季计数只在季号、episodeCount、完整且状态已知的集列表足以确定结果时从 effective 集状态派生；
数据不足时保持已有服务器计数，不把未知集算成未看或伪造零。验证见独立判据 1 报告。

**v1.14 补充**：SetProgress 按 ADR-0068 只覆盖播放列，不改 watched_status。继续观看入选
同时认可非零有效续播位置，不只检查服务端 InProgress；有有效续播的条目不同时触发“已看后补
下一集”。显式 SetWatched 仍由既有覆盖规则清空进度，不增加客户端播完比例或时长阈值。

#### 4.4 用户活动初始化与定向补取（v1.15）

> **【v1.32 注】** 本节的增量形态（`MinDateLastSavedForUser` 轴）与「归属必须复用库归属缓存/
> 祖先解析」将随 §4.10 的同步重写删除——启动改为两列表 + 剧集 `Ids=` 打包，零增量、零
> Ancestors；`Ids=` 批量补取保留。原文保留。

> **【v1.27 注】** 首次接触时 user bootstrap 同时建立 metadata 基线（§4.8.3）。

> **【v1.29 注】** 本节的「`details(session, refs)` 批量补齐」在 P5o.5a 之前生产**从未生效**：
> 生产绑定的 `TracingMediaDatasource` 只覆写了单条 `details`，装饰器实例上的批量调用走接口
> 默认实现（逐条循环），绕开了 `EmbyDatasource` 的批量端点。已修（§4.8.5a），契约测试
> `everyMediaDatasourceMethodIsOverriddenByTracingDecorator` 防再犯。

> **待修正（2026-09-08，真机反证）**：批量调用、基线与事务代码已落地，但本节端到端覆盖面
> 假设被用户第 1、2 项实测否定，G3 仅部分收口且当前不满足关门判据。与 §4.3 相同的
> fake/mediaTypes 覆盖缺口见 gate-1；具体运行因果仍待取证，不能用单测通过关闭。下方原文及
> v1.15–v1.17 历史保留。legacy 进度复活另属 P4 覆盖层缺陷，独立修复见 ADR-0068 v1.11，
> 不把该修复作为成员派生成立的证据。

空 user 水位线先分页读取当前用户的继续观看与媒体收藏集合，两者都显式请求 Movie/Series/Episode，
不是全库 Episode 查询。既有 watchHistory/favorites 使用同一响应的显式 Date 读取通道；普通
send 不变，普通页面读取也不会因此提交水位线。不新增 MediaDatasource 公共签名或专用探针。
初始化批次取所用成功响应中最早的 Date，再按既有规则减一秒，避免分页或两个集合读取期间的
变化被后一个响应时间跨过。缺 Date 或任一活动查询失败，不建立 user 水位线。

已有 user 下界后，用户增量显式包含 Episode；metadata 全量/增量仍只请求 Movie/Series。
缺少可用详情的集通过 `details(session, refs)` 批量补齐，严格核对返回 ref 集合；只为变更集涉及的
Series 补缺失的完整详情，不能把批量根 DTO 当作完整季集列表。集的直接 parentId 不是顶层库，
必须复用库归属缓存/祖先解析，并与补取结果一同保存。

metadata 轴独立提交且写入可读 canonical 摘要。user 轴在所有必要网络结果完整后，将详情、
canonical 摘要贡献、库归属、成员及 user 水位线同事务写入。增量写只更新出现的条目，不能把
一页增量当全量快照退休其它贡献；user 提交读取当前持久化 metadata 值，不写回同步开始时的旧值。
水位线仍来自原用户批次，绝不用后取详情的 Date。显式 forceFull 保持既有只刷新 metadata 轴的
维护语义；正常生产会话 hook 在首次 metadata 完成后继续用户初始化。

已知失败、缺失/重复/外来 ref、必要剧集上下文不完整、库归属失败、落库失败、取消或会话变化
都不能伪造用户批次成功；保持已独立提交的 metadata。实现和错误矩阵证据记录在判据 3 报告。

**v1.16 升级补充**：旧 metadata 只写成员 ID，旧 user 水位线只覆盖 Movie/Series。首次进入新版
时分别重建可读顶层摘要与有界用户活动基线；不能仅凭旧水位线非空就跳过。使用 CacheMetadata 中
按 scope 的版本化基线标记，只有对应全量/初始化事务成功才写入，沿用三条清除生命周期，
不改 schema。普通增量不重建标记，因此跨清除提交的增量不能冒充已完成全量基线。

**v1.17 所有权补充**：metadata 全量仅覆盖 Movie/Series，保留独立 user 轴已提交的 Episode
成员。有效 watched 状态一旦已确立，其播放列中的 null 是清空意图，不能逐字段从 legacy 列
复活旧进度；未确立观看状态的既有兼容路径保留。这两点均由判据 3 重放/全量测试实际变红证实。

#### 4.5 本地意图的成员所有权（v1.20，第 1 步已实施、待复核）

> **【v1.34 注】** 本节「摘要缺失/不可读…只跳过成员插入」自 P5p.5b 起收窄：**本地无独立
> 摘要但已缓存其所属剧集详情**时，准入从详情 blob 派生该集摘要行（服务器给过的数据，
> 集详情响应里的集清单——**不是伪造**；「不伪造摘要」的边界是「不凭空构造服务器未给过的
> 字段」，从既有缓存派生不在其内）并准入；无任何已缓存剧集上下文时仍 MissingSummary。
> 原文保留。

> **【v1.32 注】** 本节的归属校验（ItemLibraryAttribution → 摘要 library_id → Series blob
> 三条路径 + 「须由已缓存顶层库身份确认」）已随 §4.10 删除：本机准入改为「本地有可读摘要
> 即入成员表」，不再解析库；`local_intent` 所有权语义本身不变（§4.8.4 的释放规则继续有效）。
> 原文保留。

用户 2026-09-08 裁定 [P5h 提案选项 1（归档索引）](../../archive.md#source-64720e214c64ed9c4ecb091dd48fab88bbb74936)：
本地收藏/已看等意图与可读缓存实体的成员插入在 `PendingOperationStore.enqueue` 的同一事务内
提交；不能在用例返回后补第二次事务。入队事件仍只在提交后发出，SQL 异常整笔回滚。

成员表增加本地来源标记，既有服务端成员默认无本地来源；本地写入建立来源后，后续服务端
增量或全量不得将其降回远端独占或删除。**【v1.28 Superseded：「增量不得降回远端独占」已由
§4.8.4 推翻——任一 sync 响应观察到该媒体即释放其本地所有权；「不得删除」不变（增量无删除）】**
来源不等于队列状态：确认、失败、撤销操作后，仍由
有效用户态决定列表入选，不靠新增时间阈值退休候选。来源保护同时覆盖可读摘要及其缓存材料，
避免“成员在、摘要被回收”。显式 server/user/global 清除仍将成员与摘要一起清除，不改队列保护。

归属优先使用 ItemLibraryAttribution，其次摘要的 library_id，再次对应 Series 详情 blob。
普通 DTO 会把 ParentId 写到后两类材料（EmbyMediaMapper.kt:99、140），故其值只作为候选，须由
同 scope 已缓存顶层库身份确认，不能把季 ID 当库。该校验沿用既有已知库集合口径，不联网；
摘要缺失/不可读或归属未确认时，只跳过成员插入并记录原因，不伪造摘要、归属或水位。

本节不修改 §1/§2/§3、§4.2、列表候选算法或初始化判据；本地插入不会使无 metadata 水位的
scope 自动就绪。当前实施及验证结果见 P5h 报告 §11：450 项模块测试、迁移验证与 Android 编译
通过；同源反向验证覆盖事务、来源、材料、准入和成本。当前停止等第 1 步复核，尚未进入第 2 步，
真机仍未收口。

**v1.22 所有权移交补充**：用户裁定的选项 1 已补齐 metadata 轴全量枚举接管。本地成员写入仍
使用 `local_intent=1`；当同一 scope 的后续 metadata 全量响应实际枚举到该媒体时，事务内写入
服务端 ownership 并以 `CachedMediaLibraryMembership.sq` 的 sibling 相关子查询将本地行置为
`local_intent=0`。为保留 user 轴而并入的 Episode 不属于 metadata 枚举覆盖范围，继续保持原有
来源。增量同步不移交；未被全量观察的本地成员仍保持本地来源。**【v1.28 Superseded：移交已由
§4.8.4 迁到增量同步路径（按当批观察到的 media_id 释放），全量枚举与 sibling 子查询已删除；
「未被观察的本地成员保持本地来源」不变】**此处不改变候选集合、readiness、
TTL、队列或显式清除语义，F1(b) 红绿与全量门禁分类见 P5h 报告 §14。

#### 4.6 metadata 轴改为按库枚举（v1.23）—— 响应 `ParentId` 不可依赖

> **【v1.32 注】** 按库枚举的增量 N（全量 1+N 已随 §4.8.3 消失）将随 §4.10 的同步重写一并
> 删除：启动零增量、零 Ancestors。本节的「响应 ParentId 不可依赖」实测结论不受影响，
> 原文保留。

> **【v1.27 注】** 全量 1+N 已随 §4.8.3 消失（首次接触 0 次库枚举）；增量 N 保留。

##### 问题：一个不返回 `ParentId` 的服务器会让整条本地优先能力永久瘫痪

metadata 轴把响应里的 `ParentId` 当作库归属的唯一来源（`EmbyMediaMapper.kt:99`、`:140` →
`MediaItem.libraryId`），再由 `groupByLibrary`（`CachingMediaRepository.kt:3744-3751`）分组。
该函数对**任一** `libraryId == null` 的条目抛 `IllegalStateException`，经
`withStorageErrorMapping`（`:3694-3703`）变成 `StorageFailure`。它在 `:2588` 被无条件调用
⇒ 同步每次必抛 ⇒ metadata 水位永不建立 ⇒ `isMembershipProjectionInitialized`（`:2849`）恒 false
⇒ 四条读路径（`:229`、`:250`、`:273-274`、`:286`、`:309-310`、`:735`、`:1256-1257`）全部退回
`readCachedItems` 旧快照 ⇒ **本地写入永远不可见**。这正是判据 4 第 1/2 项的数据层根因。

**而「不返回 `ParentId`」是默认行为，不是个例。** 对封存现场副本按 scope × type 统计
`CachedMediaItem.library_id` 空值：

| scope | 缓存条目行数 | `library_id IS NULL` |
|---|---|---|
| 唯一有 metadata 水位的健康服务器 | 9934 | **0** |
| 其余**六台**服务器合计（含故障 scope 273 行） | 1034 | **1034（100%）** |

七台里六台全空。故障 scope 的 273 行按类型是 Series 166/166、Movie 92/92、Episode 15/15，
零例外，且横跨库内浏览、`watchHistory`、`favorites` 三个端点族。其中库内浏览这一族是决定性的：
查询**自身带** `ParentId=<libraryId>`，而 `writeCachedItems` 写入的是**响应里的**
`item.libraryId`（`:3148`）而非查询上下文 ⇒ 这些行为空只能解释为**响应不携带 `ParentId`**。
同 scope 的 `CachedMediaDetail` 3 行 payload 亦全无 `libraryId`，详情端点同样不带。

这与本 ADR §2 结论 1 完全自洽：那次实测就是在故障服务器（`nyamedia`，即 §4 记录的 17 库、
`Movie,Series` 合计 2322 的那台）上做的，返回字段清单里本来就**没有 `ParentId`**。
补充核实：`ParentId` 在官方 SDK 中确为门控字段
（`docs/external/emby-sdk/Documentation/Download/api_metadata.json:13030`，
`MediaBrowser.Model.Querying.ItemFields.ParentId`），而本仓 12 处 `Fields` 参数无一包含它
（`EmbyDatasource.kt:331/390/1431/1436/1447/1454/1524/1555/1576/1595/1604/1618`；`:1431` 的是
`ParentLogoImageTag`，不是 `ParentId`）。

> **一处必须记下的取证教训。** 首次分诊把规模误判成「现场 1 条坏数据」，因为
> `groupByLibrary` 用 `firstOrNull`（`:3745`）**只命名第一条**，日志里抽到的 id 集合恒为 1，
> 与受影响条目数无关。**诊断输出的形状不等于总体规模**；规模必须另行独立计数。
> 该误判差点导致下面被否决的 R3 被采纳。

##### 决策：库 id 来自查询，不来自响应

**metadata 轴不再发一条无库限定的全库查询，改为遍历已知库逐库枚举**，每库一次：

```
ParentId=<libraryId>&Recursive=true&IncludeItemTypes=Movie,Series
```

（`MediaQuery.libraryId` + `recursive=true` 经 `toEmbyItemQueryParameters`（`:1507-1518`）即得此形状。）

于是成员的 `libraryId` **由发出该请求时的查询参数决定**，不再读响应。这条改动的价值不在于
「多解析出几条」，而在于**孤儿类别从根上消失**：`Recursive=true` 下返回的每一条都是该库的后代，
其顶层库就是被查询的那个库，结构上永远已知、永远是真顶层库，与服务器是否序列化 `ParentId` 无关。

库清单来源：**优先读本地 `CachedLibrary`；本地为空时调用库端点**
（`EmbyEndpoint.kt:18` `Users/{userId}/Views`，经 `MediaDatasource.libraries`）。
本地为空不是理论情形——健康 scope 的 `CachedLibrary` 就是 **0 行**（它的 9934 条成员全靠响应
`ParentId` 建起来，从未缓存过库列表），所以该回退路径必须真实可用，不得假设本地有库行。

查询库清单时**不按 `mediaTypes` 过滤**（传空集合）。理由：过滤依据是库自报的
`supportedTypes`，一旦某库未申报或申报不全就会被整库漏掉，而漏掉一个库是**静默的**
（表现为「这个库的内容没同步」而不报错）；相反，多枚举一个不含 Movie/Series 的库
只会得到一个空结果，代价是一次请求。**用请求数换「不静默漏库」。**

同时，枚举得到的库 id 顺带写进该条目的可读摘要（`writeCachedItems` 的 `library_id`），
使 `CachedMediaItem.library_id` 首次拥有**真顶层库**语义，而非 §1 判定为「语义就是错的」
的直接父级 `ParentId`。

##### 取舍：请求数从 1 变成 1+N，明确打破 §2 结论 3 与 §4 的目标

> **【v1.30 部分废弃 / Superseded】** 「全量一次 1+N」已随 §4.8.3 消失（首次接触 0 次库枚举）；
> 「增量一次 N」保留。§4.8 的总代价重评见 §4.8.6。下方原文与七台实测数据保留作历史依据。

- **全量一次：1 + N 个请求**（1 次库清单 + 每库一次，各自分页）。
- **增量一次：N 个请求**，不再是 §2 结论 3 写的「一次增量扫描是 **1 个请求**」。
- **N = 该服务器的媒体库数量。** 现场七台的实际取值是 **7、15、17、20、20、25**
  （另一台无缓存库行）；§4 实测的 `nyamedia` 为 17。

**这是有意识地推翻 §2 结论 3 与 §4「个位数请求」的请求数目标，不是实现疏忽。**
理由：那两处的目标建立在「响应能给出库归属」这一前提上，而该前提已被上面的实测否定。
**正确性优先于请求数** —— 一条永远失败的 1 请求方案，其请求数优势没有意义。
§2 结论 3 中「必须显式携带 `IncludeItemTypes`」以及「多类型可一次列全」两条**不受影响，继续成立**：
逐库查询仍然一次列全 `Movie,Series`，不按类型拆分请求。N 的来源是库维度，不是类型维度。

##### 被否决的两个方案

**R2：把 `ParentId` 加进 `Fields`。** 一行改动且保持 1 个请求，但否决，两条独立理由：

1. **该服务器对门控字段「请求了也不给」是已实测行为，不是假设。** §2 结论 1 就是显式请求
   `Fields=DateLastSaved` 后服务器**静默不返回**。同一台服务器上再赌 `Fields=ParentId` 会被遵守，
   没有依据；而它的失败形态是静默的——继续返回 null，回到今天的局面。
2. **即便返回，`ParentId` 也不是库 id。** §1 已就此否决复用 `CachedMediaItem.library_id`：
   `ParentId` 是**直接父级**，对嵌套布局（合集、每片一目录）不是顶层库。R2 单独不成立，
   要用还得再叠一层「校验是否已知顶层库 + 不是则解析」的兜底，复杂度反而高于 R1。

**R3：对无归属条目逐条走 `resolveItemLibraryId` 解析，解析后仍无归属者排除但不整体失败。**
否决，两条理由：

1. **它的「排除但不失败」分支在这些服务器上会造成用户可见的数据消失，比现状更坏。**
   `full` 恒为 true（`:2571`，因 `current.metadata == null`）；把全部约 2322 条都排除后
   `members` 近空，而 `:2584-2614` 的事务**仍然成功提交**，水位写入、`:2616` 标记投影就绪
   ⇒ 四条读路径同时从「显示旧快照」切到近空的投影，且 `current.metadata` 从此非空
   ⇒ 后续只走增量，**永不再全量枚举一次**。现状的硬失败至少把读留在 legacy。
2. **它的解析分支代价失控。** 祖先链在该服务器确实可用（故障 scope 的 125 行
   `ItemLibraryAttribution` 中，30 行 Movie 与 46 行未缓存条目只可能来自
   `resolveItemLibraryId` 的 `/Items/{Id}/Ancestors` 兜底 `:1064`，因为
   `LibraryBrowserStateHolder.cacheSeriesAttribution` 只写 `MediaType.Series`），
   但 2322 条里仅 125 条已有归属缓存 ⇒ 首次全量约 **2200** 个额外请求，远差于 R1 的 N=17。

##### R1 之下仍保留的容忍语义，及其四项交代

R1 消灭的是「ParentId 缺失」这一**类别**，不是所有异常。仍需保留一层条目级容忍，
按 AGENTS.md「新增回退逻辑」四项写全：

- **触发条件（两条，均有依据，不是假想）**：
  1. 某库的响应里出现**不属于请求类型**的条目。依据：本 ADR §2 结论 3 已记的反向教训——
     Emby 条目端点即便带 `IncludeItemTypes&Recursive=true` 也可能返回非请求类型；
     且 `EmbyDatasource.browse`（`:607-621`）与 `latest`（`:457`）/`suggestions`（`:541`）不同，
     **没有**做客户端类型收敛。
  2. 某库的响应里出现 `ref.serverId` 不等于当前 scope 的条目（跨服务器引用）。
     依据：user 轴已就同一情形设 `MembershipFailure.ForeignRef` 守卫（`:2694`），
     metadata 轴此前没有。
- **目的**：让上述条目**不进入** metadata 轴拥有的成员集合（v1.17 已定 metadata 轴只拥有
  Movie/Series），同时**不使整个同步失败**——它们是条目级异常，与「整库没拉到」性质不同。
- **影响范围**：仅限被排除的那几条条目缺席本次成员名单；它们的可读摘要、用户态、队列、
  local-intent 成员均不受影响。**不改变** readiness、TTL、候选算法或显式清除语义。
- **失效模式与可观测性**：每条排除**逐条记日志**（含 media id、type、所属库 id）**并计数**，
  不截断、不只记条数；因此「本该在名单里的条目不见了」在日志中可直接读出来。
  若这层容忍本身写错（把合法条目排掉），失败形态是该条目在列表中缺席，
  由日志中的排除记录定位。

**与之明确分界的一条：请求级失败仍然整体失败，不做部分提交。** 任何一个库的枚举请求失败
（网络、非 2xx、分页未走完、缺 `Date`），整个 metadata 轴失败、**不提交水位**。
理由就是 §3.2：水位一旦越过一批没真正拉到的变更，那批变更**从此永远不会再被拉到，且不报错**。
「条目级排除」与「请求级失败」是两件事，代码里不能混。

##### 一条随之消失的 §4.5 遗留

§4.5（v1.20）要求归属候选「须由同 scope 已缓存顶层库身份确认，不能把季 ID 当库」，
但 metadata 轴在 `:2588` 是**直接采信**响应 `ParentId` 的，从未做过该确认——
健康 scope 的 9934 条成员分布在 14 个 distinct `library_id` 上，而该 scope 的 `CachedLibrary`
为 0 行，这 14 个是否真为顶层库**无法验证**（缺库列表，标为**推测（未验证）**）。
R1 之下该遗留自然消失：库 id 来自查询，不存在「候选需要被确认」这回事。
§4.5 对**本地意图**成员（`admitLocalMember`）的确认要求不变，那条路径仍读本地材料。

#### 4.7 投影就绪必须参与读源选择（v1.24）—— 与 §4.2 同类的读源转换，此前漏登记

##### 问题：投影就绪不推进任何订阅可见的状态，已存活的订阅永久绑死 legacy 分支

> **【v1.26 注】** 本节所述四条读路径中 **Browse 已于 §4.8.2 退回快照**，就绪重选现只覆盖
> WatchHistory 与 Favorites。原文保留。

> 本节所有 file:line 均指**本节修复后**的当前源码位置。描述缺陷的段落写的是「修复前这里是
> 什么形态」，行号则对齐修复后的同一处代码，便于后来的维护者直接跳转。

四条读路径的读源选择写成了 `if (isMembershipProjectionInitialized(scope)) observeDerivedItems(...)
else observeCachedItems(...)`（`CachingMediaRepository.kt:273`、`:310`、`:1284`，及对应的
suspend 侧 `:229`、`:250`、`:274`、`:287`、`:311`、`:763`、`:1285`）。该 lambda 由
`observeCachedResource` 在 `:605-612` **只求值一次**，且求值发生在 `:590` 那层
`observeReadGeneration(scope).flatMapLatest {}` 的内层里。

`observeReadGeneration`（`SqlCacheLifecycle.kt:34-35`）唯一的上游是 `invalidations`，而写入
`invalidations` 的唯一入口是 `invalidate()`（`:84-112`），只由 `invalidateServer` /
`invalidateUser` / `clearAll` 触发。而修复前的 `markMembershipProjectionInitialized`
（`CachingMediaRepository.kt:2903-2927`）**全程只改内存 memo `initializedMembershipScopes`**，
不触碰 `invalidations`。

⇒ 投影就绪不推进读代际 ⇒ `:590` 不重选 ⇒ 内层不重建 ⇒ **在投影就绪之前建立的订阅，其
derived/legacy 分支被永久冻结在 legacy 上**，此后无论投影何时就绪都不会切换。

这与真机实测的分布完全吻合（判据 4 第 2 项 vs 第 3/4/7/8 项）：枚举完成后才进入的页面走
derived、行为正常；启动期即建立订阅的收藏页 / 继续观看绑死 legacy，本地写入必须手动刷新
才出现。

##### 绑死 legacy 之后为什么「永不发射」——准确机制

`observeCachedItems`（`:1481-1489`）**是真 SQL 订阅**
（`selectReactiveSnapshotByKey(...).asFlow().mapToList(...)`）。它不发射不是因为「非响应式」，
那个说法不准确，且会留下「给 legacy 查询补一条 `PendingOperation` 表依赖就能修」的错误暗示。
准确机制有两层，第二层才是决定性的：

1. 该查询（`CachedQueryResult.sq:18-43`）引用的表是 `CacheMetadata` / `CachedQueryResult` /
   `CachedMediaItem` / `CachedMediaUserState` / `CachedMediaImage`，**不含 `PendingOperation`**。
   本地收藏只写 `PendingOperation` 行，因此这条订阅的表依赖里不存在会被触达的对象。
   （「`asFlow` 的通知依赖集等于查询引用的表」这一点未逐行核对 SQLDelight 生成代码，
   标**推测（未验证）**；但「该查询不引用 `PendingOperation`」可直接读出，已足够支撑结论。）
2. **legacy 路径的成员集合就是服务器快照。** `readCachedItems`（`:1666-1703`）读的是该 cacheKey
   下的 `CachedQueryResult` 行。本地收藏的那个条目从未被写进收藏快照，所以**即便 legacy 订阅
   重新发射，它也不可能出现在结果里**。给 legacy 查询加 `PendingOperation` 依赖修不好这个缺陷。

对照 derived 分支：`observeDerivedItems`（`:1491-1534`）combine 了成员 `asFlow()` 与
`selectEffectiveUserStates(...).asFlow()`，后者（`CachedMediaUserState.sq:20-163`）用相关子查询
join 了 `PendingOperation`。⇒ **落在 derived 分支时，本地写入落库即自动发射，脏位不参与。**
即反应式读边界本身已经成立（§4.3 与 ADR-0066 的要求已实现），缺的只是「让已存活的订阅切到
这个分支上去」。

##### 决策：就绪信号只重选缓存源订阅层，不进读代际、不是缓存失效

投影就绪与 §4.2 的 scope 清除是**同一类事件**：都是「持久层状态发生了转换，使同一条长寿订阅
应当改选 SQL 上游」。§4.2 已就清除登记了这条语义，就绪此前漏登记。本节补齐。

**但不能把就绪并进 `ReadGeneration`。** 那会让 `:590` 的 `flatMapLatest` 取消整个内层
`channelFlow`，连带取消 `:661` 的 `launch { inFlightCoordinator.execute(...) }`；协调器对生产者
取消的处理是 `entry.result.cancel(...)` + `state.current = null`
（`CacheInFlightCoordinator.kt:79-84`），随后新内层按 `:613-619` 重算 intent 并**重新发一次
请求**。收藏与继续观看的 `maxAgeMs = 0L`（`:1287`）意味着即使 `Default` 策略也恒判 stale，
于是每次就绪翻转都额外产生一次网络请求，并重复记一次 `logCacheResult`。这与「就绪是本地状态
转换、不应触发网络」直接矛盾，故否决。

采用的形态：

- `SqlCacheLifecycle` 持有一个**独立**的就绪集合（`MutableStateFlow<Set<CacheScope>>`），
  提供 `observeMembershipReady(scope)`（`.map { scope in it }.distinctUntilChanged()`）与
  `publishMembershipReady(scope)`。**不进 `ReadGeneration`、不进 `invalidations`、不产生
  `isClearing`。** 因此 `isCurrentReadGeneration`（`SqlCacheLifecycle.kt:37-38`）的清除围栏语义
  完全不变。**这不是缓存失效**：它不删除任何数据，也不使任何订阅进入暂停态。
  放在 `SqlCacheLifecycle` 的理由是它已持有 `membershipGeneration`（`:16`）这一同类概念，
  且清除与就绪重置需要在同一次状态转换内完成（见下）。实现见 `:32`（就绪集合）、
  `:41-42`（`observeMembershipReady`）、`:52-54`（`publishMembershipReady`）。
- `observeCachedResource` 内、`observeCached` 求值**之外**，再套一层**仅由就绪信号驱动**的
  `flatMapLatest`（`CachingMediaRepository.kt:605-610`）。`initialRead` / `intent` /
  `revalidation` / `:661` 那个 `launch { execute }` 全部留在外层不动。就绪翻转时发生的事只有：
  内层 SQL 订阅退订 → 按新分支重订 → 发射一次 → `currentSnapshot` 更新 → `:649-657` 的
  combine 照常发射。**不取消刷新、不重算 intent、不发任何请求。**
- 该层由 `observeCachedResource` 上一个**显式参数** `resubscribeOnMembershipReady`
  （`:546-554`，默认 `false`）控制，只有依赖投影就绪的 membership 读路径打开
  （`:277`、`:313`、`:1288`）；`observeFavorites` 的演员分支（`:1272`）保持关闭。把「哪条路
  依赖就绪」变成签名上可见的事实，而不是靠调用点自觉——否则与就绪无关的路径会白重订一次。
- **一处刻意接受的冗余**：就绪信号只是**重选触发器**，判据仍是 `observeCached` 内部的
  `isMembershipProjectionInitialized` 读持久化状态。因此进程启动后首次同步成功时，
  即使某条订阅本来就已落在 derived 分支，也会因这次信号重订一次。代价是一次 SQL 读、
  零网络；换来的是**构造期不读 SQL**（备忘录仍按需惰性加载，§4.2 / P5g 的既有约束）。
  不为消除这一次冗余而把就绪判据前移到订阅建立时。

##### 两条必须成立的时序不变量

**① 就绪信号严格后置于 memo 写入。** 必须在 `markMembershipProjectionInitialized` 成功写入
memo **之后**发布，且只在 `generation === sqlCacheLifecycle.membershipGeneration` 成立时发布
（复用 `:2881` 已有判据）。**早发一格就绪即缺陷原样复现**：重选时 `isMembershipProjectionInitialized`
仍读到旧 memo ⇒ 又选回 legacy，而此后再无信号到来 ⇒ 永久绑死。这条不靠注释保证，由专门的
反向测试锁死。

**② 清除完成与就绪重置是同一次状态转换。** 清除会真删水位行
（`SqlCacheLifecycle.kt:147`、`:166`、`:187`），所以清除后该 scope 确实不再就绪；重置不是
回退真相，而是恢复真相。若不重置，会留下「信号说 ready、而 `derivedLastLoadedAt`
（`CachingMediaRepository.kt:1652-1653`）返回 null ⇒ 恒 `CacheRead.Miss`」的空列表冒充成功。
因此就绪位的移除（`SqlCacheLifecycle.kt:107`）放在 `invalidate()` 的 `finally`（`:100-111`）内、
与 `active` 摘除（`:108-110`）**同一次** `update` 的临界区中，
按 target 的覆盖范围移除对应 scope。**不会回退已就绪的其它 scope**：移除只针对被清除 target
覆盖者。

##### 并发与边界结论

- **多 scope 并发就绪互不干扰。** 就绪状态是 `Set<CacheScope>`，每条订阅只看
  `scope in set` 的投影再 `distinctUntilChanged`。scope A 入集不改变 B 的投影值 ⇒ B 不重选。
  7 个 scope 同批建立水位时 StateFlow 的合并最多丢中间值，而就绪是**单向新增**、每个 scope
  只需看到自己那次 `false→true`，终值必然包含全部 ⇒ 合并无害。发布点位于
  `membershipStateMutex` 临界区之后，且只在锁内确认 generation 有效时才发。
- **不影响进行中的 `ForceRefresh`。** 就绪不进入 `:590` 的外层 `flatMapLatest`，
  `channelFlow` 不被取消、intent 不重算、协调器 entry 不被取消 ⇒ 既不丢失也不重复发请求。
- **`CacheOnly` 仍零网络。** `intent` 在 `:613-619` 一次算定，`CacheOnly` 恒为 null ⇒ `:661`
  的 launch 不存在，重选只做 SQL 订阅。另附一个正确结果：初始 legacy 读 Miss 时
  `revalidation = CacheOnlyMiss`，重选后 derived 读到 Hit，而 `toCachedResource` 的 Hit 分支
  只把 `Failed` 映成 `lastFailure`（`:2232-2238`）⇒ `CacheOnlyMiss` 不会污染成功结果。

##### 本节不改动的东西

- **不改 `FavoritesRoute` / `LibraryStateHolder` 的脏位机制**（`FavoritesRoute.kt:215-231`、
  `:190-213`；`LibraryStateHolder.kt:173-188`、`:194`）。脏位对**跨设备变更**仍是必要的——
  别的设备改了收藏，本地数据库里没有任何行会变，只能靠事件标脏后回源取真值。
  本节缺陷不在那里，且这两个文件自 `f0b802a0` 以来未被本轮修改过。
- 不改变 §1/§2/§3、§4.2 的清除语义、候选集合算法、readiness 的**判据**（仍是 metadata 水位
  是否存在）、TTL、队列或显式清除语义。就绪信号只改变「已存活订阅何时重选读源」，
  不改变「什么算就绪」。

已于 2026-08-26 由用户裁定不做缓存,本 ADR 不推翻。

#### 4.8 P5o：metadata 轴放弃全量枚举（v1.25）

§1 的决策依据是 2026-08-30 的实测规模：1 台服务器、17 库、2,322 条。现实是 8 台服务器、
125 库、62,834 条（约 27 倍），且每新增一台服务器即触发一轮全库枚举——§4.6 之后全量 = 1+N、
增量 = N（N=库数），8 台合计即 125 个请求的爆发式扫描，对第三方服务器构成高频请求压力。
用户于 2026-09-12 裁定（`docs/stages/changes/local-first-data-layer-p5o.md`，选项 B）：不做
全量枚举，库内容按用户实际打开的查询回源写各自快照（既有行为），成员关系由 user 轴
（收藏/继续观看/已看）与本地操作维护，metadata 轴只做水位与基线标记。【v1.30 注：准确表述为
「首次接触建基线（零请求）+ 之后按库增量 N」，见 §4.8.6】用户原话：
「没打开过的本地不存在缓存本身就该是空的」——唯一接受的代价是从没在线打开过的库离线
海报墙为空。已核实不受影响的路径：媒体库页横排（`sectionQuery` 按 `CreatedAt` 排序，
`readDerivedItems`（`CachingMediaRepository.kt:1542-1546`）对 `CreatedAt/UpdatedAt` 本就退回
legacy 快照）；打开过的库的海报墙（`allItemsQuery` 无分页，打开一次即写完整快照）；
收藏/继续观看（依赖 user 轴 + 本地操作）。

拆除分七步：.1 GC 安全网（本节 4.8.1）→ .2 Browse/Latest 读路径退回 `readCachedItems` →
.3 `synchronizeLibraryMembership` full 分支改写水位 + baseline 标记 → .4 F1(b) 所有权移交扩到
增量路径 → .5 `TracingMediaDatasource` 批量 details 契约与退避唤醒补齐 → .6 §4.6 R1 代价标
失效等文档修订 → .7 全量门禁 + 真机。后续各步实施时在此追加子节。

##### 4.8.1 GC 根语义：成员关系本身即 GC 根，与来源无关（P5o.1）

**缺陷机制。** 四张表（`CachedMediaItem` / `CachedMediaItemContribution` / `CachedMediaUserState` /
`CachedMediaImage`）的 GC 删除语句里，成员表保护子查询
`NOT EXISTS (... AS local_member ... AND local_member.local_intent = 1)` 只认本地操作写入的
成员（intent=1）。全量枚举在位时所有成员都被写进 metadata 快照
（`writeCachedItems(snapshot.scope, metadataKey, metadataFetched.items, ...)`），快照兜底
`media_id NOT IN (SELECT media_id FROM CachedQueryResult ...)` 总成立，缺陷不暴露。去掉全量后，
user 轴同步写入的成员（`upsertLibraryMembersAndWatermark` → `insertOrIgnore` →
local_intent=0，`CachingMediaRepository.kt:2705`）所指向的条目若不在任何快照、又没有
Pending/InFlight 操作，四表行会被 GC 删除，`readDerivedItems` 随即报
`Corrupt("Membership references missing media row")`（`:1578`），收藏/继续观看整体不可读。

**改动。** 8 处 `AND local_member.local_intent = 1` 全部删除，子查询别名 `local_member`
改为 `member`（8 处一致）。语义：**成员关系本身就是 GC 根，与来源无关**——任何成员行
（无论本地操作还是服务器同步写入）都保护其所指条目的摘要、贡献、用户态与图片行。配套护栏
（红绿均验证）：无成员、无快照、无 pending 的孤儿条目仍被回收，防止保护被放宽成「永不删」；
成员行经 `deleteByScope`（全量替换）清除后，同条目下次 GC 可回收——GC 根随成员退休而退休。

**为何不新增索引。** `CachedMediaLibraryMembership_scope_media_idx (server_id, user_id, media_id,
library_id)` 已存在且不含 intent 条件，改后的 `NOT EXISTS` 相关子查询按
`(server_id, user_id, media_id)` 前缀查找直接走它（实测查询计划：
`SEARCH member USING COVERING INDEX CachedMediaLibraryMembership_scope_media_idx`）。partial
index `CachedMediaLibraryMembership_local_intent_idx`（`WHERE local_intent = 1`）**保留**——
`selectLocallyOwnedMediaIds` 与 `releaseLocallyOwnedByMediaIds`（P5o.4）的 `local_intent = 1`
谓词仍依赖它；实测释放语句计划 `SEARCH CachedMediaLibraryMembership USING INDEX
CachedMediaLibraryMembership_local_intent_idx (server_id=? AND user_id=? AND media_id=?)`。
纯查询文本变更，不改 schema、不加 .sqm 迁移。

**`CacheQueryPlanTest` 断言为何变更。** 既有断言对 9 条语句逐条要求「走 partial index」。改后
8 条 GC 删除语句的成员查找不再带 `local_intent = 1` 谓词，partial index 失去 WHERE 匹配条件、
不可能被选中；仍断言它等于要求保留旧谓词，即「为保绿而保留缺陷」。断言改为：语句 0
（`selectLocallyOwnedMediaIds`）仍走 partial index；语句 1–8 必须走 `scope_media_idx`（或成员表
自身 AUTOINDEX/PRIMARY KEY），且不得出现 `SCAN member` / `SCAN CachedMediaLibraryMembership`。

##### 4.8.2 Browse/Latest 退回快照，派生只保留给 Favorites/WatchHistory（P5o.2）

**为什么。** Browse（海报墙）与 Latest（首页推荐）的派生成员来源是 metadata 轴全量枚举；
全量移除后（§4.8 裁定 B）该来源消失，派生路径失去数据。而两者的 legacy 快照本来就是
「打开一次即写该库全部条目」的完整快照（`allItemsQuery` 无分页），退回即恢复按需语义，
离线内容与「用户实际打开过什么」一致——这正是用户原话「没打开过的本地不存在缓存本身
就该是空的」。

**五处改动。** `latest`（`:231`）、`browse`（`:289`）、`observeBrowse`（`:312-313`）的读源
lambda 改为直接 `readCachedItems` / `observeCachedItems`；`observeBrowse` 删除
`resubscribeOnMembershipReady = true`（参数默认 false，就绪重选对快照读无意义）；
`DerivedListKind` 删除 `Browse`/`Latest` 两个值并清理 `readDerivedItems` 过滤分支
（`:1658`）。`observeCachedResource` 的就绪重选层（§4.7）与 `resubscribeOnMembershipReady`
参数本身不动——Favorites/WatchHistory 仍在用。

**保留 `libraryId` 分支的理由。** `readDerivedItems`（`:1549-1557`）的
`query.libraryId → selectByLibrary` 分支**不是 Browse 专属**：库详情页的「继续观看」「收藏」
标签复用带 `libraryId` 的查询（`LibraryBrowserStateHolder.kt:297/:299` 的
`continueWatchingQuery`/`favoritesQuery` 同为 `allItemsQuery`，后者设 `libraryId`）。
同理 `:1544-1546` 的 `CreatedAt/UpdatedAt` 退回快照守卫与 `derivedComparator` 保留。

**既有测试换载具。** 16 条（5 条工单内 + 11 条工单外）以 browse/observeBrowse 为载具测「投影就绪 / memo / 清除」生命周期的
测试（`membershipScopeInitializationIsLazy…`、`membershipClearReloadsMemoOnce…`、
`initializedEmptyMembershipIsAHit…`、`cacheOnlyAfterMembershipClearIsMiss…`、
`readinessDuringForceRefresh…`，及工单外发现同样依赖就绪门的
`membershipScopeReadFailureIsMapped…`、`concurrentMembershipSyncsPublishBothScopes…`）换载具为
favorites/observeFavorites——被测机制（就绪门惰性加载、memo、清除重置、在飞刷新不被就绪
翻转打断）不变，只换外层端点。`createdAtBrowseKeepsServerSnapshotOrder…` 保留原载具，注释
更新为快照路径顺序回归护栏。

##### 4.8.3 首次接触不再枚举：metadata 基线取自 user bootstrap 的服务器 Date（P5o.3）

> **【v1.33 注】** 本节的首次接触/增量分叉已随 §4.10 消失——同步只剩唯一路径（两份完整
> 清单），首次接触与既有安装走同一形态；「已有水位一律增量」随之失效。原文保留。

**核心规则。** `full` 概念消失，代之以 `firstContact = current.metadata == null`：

- **首次接触**（新 scope，无 metadata 水位）：不调 `enumerateMembershipByLibrary`，零次库枚举
  请求；直接进入 user 轴 bootstrap（watchHistory + favorites，本来就要跑）。在 user 轴的
  提交事务里**同时写两条水位**——`metadata := userFetched.serverDate.toMetadataWatermark()`、
  `user := userFetched.serverDate.toUserWatermark()`（serverDate 已含 -1s 重叠边界，§3）——
  并写 `metadataBaselineKey` 与 `userBaselineKey` 两个标记。两轴同源建基线，天然不会倒挂。
- **非首次接触**：走增量 `enumerateMembershipByLibrary(minDateLastSaved = current.metadata)`，
  **不再看 metadataBaselineKey 是否存在**。已有水位就从它增量，永不重新全量。这同时覆盖
  「旧安装有水位但无 v1 标记」的情形——接受代价：pre-R1 写入的 library_id 可能来自
  ParentId，但 §4.8.2 后 Browse 不用成员表，Favorites/WatchHistory 除库详情页标签外不按库
  过滤，风险有界。

**为何不单发轻量请求取基线**：零额外请求（bootstrap 本来必跑）；serverDate 是真实 HTTP Date
（语义正确）；两轴同一时刻建基线。

**删除的分支**（CachingMediaRepository.kt，改动前行号）：`:2625-2626` full 计算 →
firstContact；`:2629-2637` 首次接触跳过整个 enumerate + metadata 提交块；`:2646-2652`
Episode 保护（死代码）；`:2653` replaceSnapshot=full → 恒 false；`:2654-2663` replaceAll
分支（只剩 upsert）；`:2673` forceFull 提前返回。**forceFull 参数删除**（生产零调用）。
`markMembershipProjectionInitialized`：首次接触只在 user 轴提交成功后调一次；增量保持两次。

**.3→.4 临时缺口**：`MediaMembershipStore.replaceAllLibraryMembersAndWatermark`（承载 F1(b)
的 `releaseLocallyOwnedObserved` 本地所有权移交）自 .3 起**无 sync 调用点**——增量路径只
upsert，本地成员（local_intent=1）不会被服务器观察后移交为 0，直到 .4 把移交迁到增量路径。
已加注释标注；.4 决定迁移后是否移除该方法。**【已由 §4.8.4 关闭：移交迁到增量路径，
replaceAll 连同全量替换原语一并删除】**

##### 4.8.4 本地所有权移交迁到增量同步路径，删除全量替换原语（P5o.4）

> **【v1.33 注】** 释放语义（观察即释放、按当批 media_id、同事务）保留；载体自 §4.10 起
> 改为 `replaceMembersAndWatermark`（完整清单成员替换事务内）。「增量路径只 upsert 不删除」
> 的表述随替换语义失效——清单外远端成员退休。原文保留。

**核心规则。** 服务器在**任一 sync 响应**（metadata 增量 / user bootstrap / user 增量）里返回
某媒体，即视为观察到该媒体，其本地所有权声明（`local_intent=1`）在该响应的提交事务内被释放
（`local_intent` → 0）。释放按**当批观察到的 media_id** 进行（新增 SQL
`releaseLocallyOwnedByMediaIds`：`UPDATE CachedMediaLibraryMembership SET local_intent = 0
WHERE server_id = ? AND user_id = ? AND local_intent = 1 AND media_id IN ?`），不限定
library_id——服务器在任何库观察到该媒体，本地在任何库的声明都释放（与旧 sibling 语义一致）。
释放语句位于 `MediaMembershipStore.upsertLibraryMembersAndWatermark` 的同一事务内、成员
`insertOrIgnore` 循环之后、水位 upsert 之前（水位不越过未释放的所有权，与 §3.2 同一原子性
口径）；观察到的 id 按 `MediaSummaryBatchSize`（900）分批，空集零语句。两个生产调用点
（metadata 增量与 user 轴提交）自动覆盖三种 sync 形态，不改变 `CachingMediaRepository` 的
调用形态。

**为何 sibling 形 `releaseLocallyOwnedObserved` 不可用。** 它的条件是「同 media 存在
`local_intent = 0` 的 sibling 行」，依赖 replaceAll 的 `INSERT OR REPLACE`（同 PK 整行改写为
intent=0）制造 sibling。增量路径的 `INSERT OR IGNORE` 对同 PK **不产生任何行**，同库观察永不
产生 sibling ⇒ 原样搬进 upsert 永不触发。这正是改为「按当批 media_id 释放」的原因。

**被否决的方案。**

- 沿用 sibling 形 `releaseLocallyOwnedObserved`：如上，对 `insertOrIgnore` 永不触发。
- upsert 改 `INSERT OR REPLACE`（同 PK 整行改写成 intent=0）+ sibling 释放：零新 SQL，但每次
  增量都整行重写全部已存在的远端成员行（删+插、三个索引维护），且释放语义分散在写入与释放
  两处。
- `INSERT … ON CONFLICT DO UPDATE`（UPSERT）：`shared/data/build.gradle.kts` 未指定方言，
  SQLDelight 默认 sqlite 3.18 不支持；`android-minSdk = 24`（Android 7.0 的 SQLite 3.9）
  运行期也不支持。
- 循环内逐条 `UPDATE … WHERE media_id = ?`：语句数从 K 变 2K；分批 `IN ?` 只加 ⌈K/900⌉ 条，
  与 P5n .2f-b 既有范式一致。

**边界。** 只有 sync 两轴的响应算「观察」。Browse/Latest/Favorites 列表刷新写快照不算观察
（它们自 §4.8.2 起不碰成员表，本节不扩大）；队列确认（PendingOperation complete）也不释放。

**成员行在 sync 路径永不退休。** 增量只 `insertOrIgnore`，无删除；成员行只随显式清除
（`SqlCacheLifecycle` 的 deleteByServer/deleteByUser/deleteAll）消失。这不是 .3/.4 引入的退化：
pre-.3 生产 `forceFull` 零调用、增量从不删，首次全量之后同样从未退休——本节只是首次明文。

**删除的原语**（自 .3 起均无生产调用）：Kotlin `replaceAllLibraryMembersAndWatermark`；SQL
`selectEpisodeMembers`、`deleteByScope`、`insertOrReplaceRemote`、`releaseLocallyOwnedObserved`。
无 schema 变更、不加 .sqm。保留：`insertOrIgnore`、`insertOrReplaceLocal`、
`selectLocallyOwnedMediaIds`、partial index `CachedMediaLibraryMembership_local_intent_idx`
（`selectLocallyOwnedMediaIds` 与 `releaseLocallyOwnedByMediaIds` 仍依赖）、`deleteByLibrary`。

##### 4.8.5 装饰器批量契约与退避唤醒的持久化恢复（P5o.5）

> **【v1.33 注】** 本节不受 §4.10 影响：集级 `Ids=` 批量补取仍是同步路径的组成部分
> （两份清单拉回后对缺失集详情批量补齐），装饰器契约与退避唤醒恢复语义均继续有效。

**a. `TracingMediaDatasource` 批量 `details` 覆写（.5a）。** 生产 DI 绑定的是追踪装饰器
（`TracingMediaDatasource(EmbyDatasource(...))`），而装饰器只覆写了单条 `details`——
`MediaDatasource.details(session, refs)` 的**接口默认实现**是逐条循环单条 `details`，装饰器
实例上的批量调用（唯一生产调用点：`hydrateMembershipEpisodes` 的集级补取
`CachingMediaRepository.kt:2745`）落回默认循环，再经单条覆写逐条转发。`EmbyDatasource` 的
真批量覆写（一次 `Ids=` 请求）在生产**从未被调到**；§4.4 的「一次 `Ids=` 批量补齐」自始是假的。
真机表现为 user 轴增量后对同一服务器的几十条连续 `/Items/{id}` 单请求（P5n .2g 取证）。

修法一行：装饰器补 `details(session, refs) = withNewTrace { delegate.details(session, refs) }`。
否决：改接口默认实现为 abstract（波及其它数据源与测试桩）；在 `CachingMediaRepository`
绕过装饰器直调（丢 trace 归组）。契约固化：**装饰器必须覆写接口每一个方法，含带默认实现的**
——否则默认实现会把调用拆回单条方法、绕开被装饰者的特化实现。反射护栏
`everyMediaDatasourceMethodIsOverriddenByTracingDecorator`（commonTest）逐签名比对，防接口
日后新增默认方法时再犯。这是本轮重构第三次踩到「装饰器/替身须遵守被装饰者全部契约」
（前两次：P5n 的 `filterByMediaTypes`/`query.libraryId` 替身语义）。

**b. 退避唤醒的持久化恢复（.5b）。** 缺陷链（P5n .2g-b 取证）：退避唤醒
`scheduleRetry`（`PendingOperationSynchronizer.kt:472-476`，三处调用 `:288/:362/:444`）是
`scope.launch { backoffDelay; wakeups.send }` 的**内存协程，进程退出即丢**；行里的
`next_attempt_at_epoch_ms` 由 `markRetry` 持久化（`PendingOperationStore.kt:191-206`）且
`recoverInFlight` 不清除它（`resetInFlightById` 不动该列，`PendingOperation.sq:126-128`）。
离线操作 → Retry 持久化 `next_attempt_at = now+退避` + 内存协程排唤醒 → 用户关 app → 协程
消失 → 下次 `start()` 那一发 wakeup 时若仍在退避窗口内，`drainBucket`
（`PendingOperationStore.kt:455-470`）对未到期桶头**整桶静默 return** → 此后唯一唤醒源是
enqueue/网络翻转 → 队列躺平直到用户再操作。这是真机「离线收藏未通过」的根因。

修法：`start()` 在 `recoverInFlight()`/`restoreBlockedServers()` 之后、进入 `for (ignored in
wakeups)` 之前新增 `rescheduleDeferredRetries()`——读 `pendingOperations()` 中未来时刻的
`nextAttemptAtEpochMs`，`distinct()` 后按剩余时长各 `scheduleRetry` 一次。**为何不是新阈值**：
时长完全来自持久化行（用户意图的准确恢复）；已到期行由启动那一发 wakeup 直接排空；同一时刻
只排一次避免同桶多行起多个协程。唤醒到期后仍走 `drainIfOnline()` 的网络门（离线只记日志，
等网络翻转）。**边界**：不改 `scheduleRetry`、`drainBucket` 的桶内 FIFO / Retry 停桶 /
future-gate（ADR-0068 §3 `:118` 与 P4e 排序不变量 `:136` 明文），不加 Semaphore、不加轮询；
`drainOnce()` 是无消费循环的测试入口，不重排。真机判据（用户执行）：离线收藏 → 关 app →
退避窗口内重开 → 联网 → 请求发出。

##### 4.8.6 代价重评与并发门控裁定（P5o.6）

> **【v1.32 注】** 本节代价表基于「增量 N 保留」的前提；§4.10 之后启动每台只剩两个列表
> 请求 + 剧集 `Ids=` 打包，增量 N 与 Ancestors 均归零，.7 真机触发的复评条件
> （473 条 Ancestors 风暴）正是本表前提被推翻的现场证据。原文保留。

**前后对比（.1–.5 落地后）：**

| 场景 | 旧（全量枚举在位） | 新（P5o.1–.5 后） |
|---|---|---|
| 新增一台服务器（首次接触） | 1+N 次库枚举（N=库数，现场 7–25） | **0** 次库枚举——只剩 user bootstrap 的 watchHistory + favorites 两个请求（本来就要跑） |
| 每次会话恢复（登录/恢复后 sync） | N（按库增量） | N（不变） |
| 集级补取（user 轴增量后） | 每集 1 请求（`/Items/{id}` 连发——装饰器缺陷，§4.8.5a） | 一次 `Ids=` 批量请求（§4.8.5a 修复后） |

> 【v1.33 实测行占位】P5p.2 后每次同步（任何形态）每台 = 2 清单请求（Resume + 收藏，各含
> 分页）+ 剧集 `Ids=` 批量补取，零 Ancestors。**待 .4 真机填实测数字。**
>
> 【v1.35 实测（.6 真机，2026-09-13，`build/p5-gates/p5p-6/`）】三会话 254 条 HTTP：
> **零 Ancestors、零 MinDateLastSaved**；每台每轮同步 = Resume + 收藏两类清单请求
> （实测窗口 resume=1–3、favorites=1–2，含分页）+ 按需剧集 `Ids=` 打包（session#2 一例
> batchIds=1）；新增服务器 605305（佬友记）首次登录同步窗口 totalHttp=9、形态同 A（枚举
> 类 11 条 ParentId 请求经核实为库浏览**页面**请求，非成员同步）。P5p-A/B/C/D 全部通过。

**跨服务器同步并发门控：不设。** .2g 提案 ①「Semaphore=1」**不实施**：该提案针对的是
「8 台 × 首次全量 1+N」的启动突发，P5o.3 后首次接触零库枚举，突发主因已消；剩余的增量 N 只在
登录/会话恢复触发（`RealServerRepository.kt:183/:276 → onSessionUpdated`），且仓库规范无明文
并发/频次数值（spec 仅有重试预算 3 次 2s/4s；ADR-0042 `:252` 明文不设上限）。现状**不变**：
`onSessionUpdated` 对每台服务器独立 `refreshScope.launch`，`refreshScope =
CoroutineScope(SupervisorJob() + Dispatchers.IO)`（`DataModule.kt:243`）无并发上限。
**复评条件**：若 .7 真机仍观测到对第三方服务器的压力（请求密度/并发超出可接受），另开变更
提案处理，不在本 ADR 预设阈值。

**显式 Limit：不设。** `fetchMembershipItems` 的分页终止是 `TotalRecordCount` 计数校验
（`CachingMediaRepository.kt:3173-3180` 附近：`items.size >= totalRecordCount` 才停，提前结束
显式 `ResponseFailure`），正确性不依赖页大小。

**Option B 的准确表述。** 本节头段「metadata 轴只做水位与基线标记」系引述提案原文的简写；
实施形态为：metadata 轴 = **首次接触建基线（零请求）+ 之后每次 sync 按库增量 N 请求**。
增量 N 保留的理由：用户在其它设备/服务器端新增或改动的 Movie/Series 要进成员表，供
Favorites/WatchHistory 派生与库详情页标签（`readDerivedItems` 的 `selectByLibrary` 分支）使用。
裁定出处见 [P5o Change Proposal（归档索引）](../../archive.md#source-f27b013e559674b27f95218ca7cac33bdb44df2c) 的 Decision
与 Option B 实施形态澄清。

#### 4.10 P5p：成员表去库，列表 = 快照 + 本机叠加（v1.32）

**Problem（三条，均对 `caae97c8` 实核）。**

1. **启动同步逐条 Ancestors。** `hydrateMembershipEpisodes`
   （`CachingMediaRepository.kt:2760-2766`）对 user 轴增量响应里每个满足
   `item.type == Episode || item.libraryId == null` 的条目调用 `resolveLibraryId` →
   `/Items/{id}/Ancestors`；6/7 服务器不返回 `ParentId`（§4.6）⇒ 几乎全部条目命中。真机
   2026-09-12：两会话 648 条 HTTP 里 **473 条 Ancestors**（cf.miorina 451），同步 3 分钟
   未完成即被退出打断、水位不推进 ⇒ 每次启动重放。
2. **增量集合选错。** `MinDateLastSavedForUser`（`CachingMediaRepository.kt:2657-2658`）
   返回的是「服务器改过该用户记录的片子」，不是「用户碰过的」。DB 核实：cf.miorina
   424 个 Ancestors 目标里有用户态行的 249 个**全部** `Unwatched`、无播放位置、非收藏；
   该服务器真实收藏 2、可续播 10。
3. **「每行必须带库」失去全部服务对象。** 该规矩为按库派生海报墙而立（§1）；海报墙
   P5o.2 已退回快照；库详情页标签有自带 `ParentId` 的接口（`EmbyDatasource.kt:1541-1542`
   收藏查询、`:1610` 继续观看查询；`LibraryBrowserStateHolder.kt:297/:299`）。收藏页/
   继续观看页/首页/搜索都不用库标签。规矩还在，但它剩下的唯一作用是强迫本机准入先解析
   归属（P5i 死锁、P5k 方案 A 皆由此而生）并把启动同步拖入逐条 Ancestors。

**Decision（用户 2026-09-13 确认，方案 C）。** 列表 = 服务器清单快照 + 本机操作叠加；
成员表去库、退为**候选集**——主键 `(server_id, user_id, media_id)` + `local_intent`，
`library_id` 删除（schema 7→8，`7.sqm` 以 DROP+CREATE 重建，跨库重复行折叠、
`local_intent` 取最大——ADR-0067 允许非队列表 DROP+CREATE，本表零不可重建数据）；
启动每台只拉 watchHistory(Resume) + favorites 两列表 + 剧集 `Ids=` 打包，**零 Ancestors、
零增量（metadata/user 两轴都删）**。被否决：A 按库查询 user 轴（每台每次 2N——仍在问用户
没碰过的东西）；B 成员表允许「库未知」但保留归属补问（无任何页面需要该标签）。

**冲突规则**：多端冲突维持 [ADR-0068](0068-local-first-write-queue-and-overlay.md) §10
「后同步者赢」，不做自动合并。

**对账规则**：全列表对账（is_favorite / resume 位置，按响应时间守卫，pending overlay
不动，成员 replace-all 保留 `local_intent` 与 §4.8.4 已落的 release）——细化见
[P5p 提案（归档索引）](../../archive.md#source-aae7bff9e32020e8df69a76b0e6df472c7ff0d9d) .2 实施时补充。

**代价（用户已知悉）**：启动每台 2 个列表请求 + 剧集打包；别的设备的改动（含「取消」类
移除型变更）在下次启动同步时带回；不再带回用户未碰过的片子——成员表只做候选集，
列表内容以服务器清单快照为准。

**实施分四步**：.1 schema 去库 + 准入简化（本地有可读摘要即入；删
`MissingLibrary`/`CorruptSeriesContext`/`AmbiguousLibrary` 三种失败与 `cachedSeriesLibraryId`
回退）+ 带 `libraryId` 的 Favorites/WatchHistory 派生读退回快照（与 CreatedAt/UpdatedAt
同形态——库标签由页面自带 `ParentId` 接口提供，成员表不再有库维度）→ .2 同步重写 →
.3 清理与文档 → .4 门禁 + 真机。实施与红绿证据见
`docs/fix-reports/local-first-data-layer-p5p.md` 各单节。

**.1 实施记录（2026-09-13）**：schema 7→8（`7.sqm` DROP+CREATE，跨库行折叠、`MAX(local_intent)`
取最大；SQLDelight 迁移分析不把 DROP TABLE 视为释放索引名，需显式 `DROP INDEX` 后才能重建
partial index）。删除 `scope_media_idx`/`scope_library_idx`/`selectByLibrary`/
`selectLibraryIdsByMedia`/`deleteByLibrary`/`mediaIdsByLibrary`/`groupByLibrary`；
`upsertLibraryMembersAndWatermark` 改名 `upsertMembersAndWatermark(members: List<MediaId>)`；
四表 GC 子查询核验零改动（只引用三列，GC 成员查找实测走新表主键 autoindex，无 SCAN）。
红：主判据 `localFavoriteIsAdmittedWithoutAnyLibraryEvidence`（HEAD 准入对无库证据恒
MissingLibrary ⇒ 成员 0 行，`expected:<1> but was:<0>`）与
`libraryScopedFavoritesReadServerSnapshotNotMembership`（HEAD 带 libraryId 读走成员派生，
`expected:<[snapshot-item]> but was:<[member-only]>`）；迁移用例红态为运行时
`expected:<8> but was:<7>`。绿：`:shared:data:desktopTest` 33 suite / 494 / 0；既有测试
判定树 6 删 + 1 原位替换 + 1 重写 + 其余换签名/换断言/零改动（详见 fix report 本单 .1 节）。
同步流程（两列表 + 打包、删增量与 Ancestors）留 .2。

**.2 实施记录（2026-09-13）——同步形态 / 对账规则 / 成员替换 / favorites 键版本**：

- **同步形态**：`synchronizeLibraryMembership` 唯一路径，无首次/增量分叉——
  `pullActivityLists`（原 `fetchInitialUserMembership` 去 initial 语义）拉 Resume 与收藏两份
  **完整清单**（各自分页，`fetchMembershipItems` 删 `minDateLastSaved`/
  `minDateLastSavedForUser`/`libraryId` 参数），items 按 ref 去重、serverDate 取 min、
  receivedAt 取 max；两份 id 集分别保留供对账。`hydrateMembershipEpisodes` 删归属解析块
  （Ancestors 归零）、详情 `libraryId` 保持响应原值，只补 Episode 的 seriesRef；
  `MembershipFailure` 删 `Library`/`Libraries`。双轴水位同取清单 serverDate−1s；基线标记
  （`metadata-baseline:v1`/`user-episode-baseline:v1`）不再写入，旧行不清理（P7）。
- **对账规则**：`reconcileCommittedState`（新）在提交事务内、**成员替换之前**执行——范围是
  「本次同步前的成员集」（含被清单移出的条目，这是移除型变更唯一的带回通道）；committed 里
  「收藏但不在收藏清单」⇒ `is_favorite = 0`，「有续播位置但不在 Resume 清单」⇒
  `playback_position_ms = 0`；守卫 `cached_at_epoch_ms < 响应到达时刻`（队列刚确认的写入不动）；
  pending 覆盖层不碰（在 PendingOperation 表）。`NOT IN` 不能分批 ⇒ 先 SELECT 候选 id、
  Kotlin 侧减清单 id、差集按 900 分批 UPDATE。**watched_status 无完整清单可依，不对账**
  （已知局限）。冲突规则不变：ADR-0068 后同步者赢。
- **成员替换回归**：`replaceMembersAndWatermark`（新，替代 `upsertMembersAndWatermark`）：
  同一事务 `deleteRemoteByScope`（`local_intent = 0` 限定——现在拉的是完整清单，替换是正确
  语义）→ `insertOrIgnore` 全部清单成员 → `releaseLocallyOwnedByMediaIds` 分批 900 → 水位
  upsert。清单外远端成员退休；本机声明行保留、被清单观察到时释放（P5o.4 §4.8.4 语义不变）。
- **favorites 键版本**：`favoritesCacheKey` 补 `libraryId` 段并升 `favorites:v2`——P5p.1 起带
  libraryId 的收藏查询恒读快照，v1 键不含 libraryId 会让两个库的收藏标签页互相覆盖同一份
  快照（.1 实施时发现的真缺陷，本单修复）。
- **删除**：`enumerateMembershipByLibrary`、`membershipLibraryIds`、`membershipExclusionReason`/
  `logMembershipExclusion`/`logMembershipExclusionTotal`/`logMembershipLibrarySource` 及消息、
  `MembershipEnumeration`、`LogContext` 的 `membership.excluded.*`/
  `membership.enumerated.libraries`/`membership.library_source` 常量。`MediaQuery.minDateLastSaved*`
  字段与 Emby 端参数保留（datasource-api 契约，P7 清理）；详情路径 `resolveItemLibraryId` 不动。
- 红绿与回归：主判据 4 条 + 护栏（含守卫变异红）全落被测断言；绿 33 suite/492/0；全量三任务
  222 suite / 1804 test（=基线 1806 + 净增 −2：+5 新测试 −7 删除）/ 7 failed = 7 条基线身份
  逐字同（anime4k 本轮未复现，容许）。详见 fix report 本单 .2 节（含判定树与工单偏差）。

**实施记录（v1.33，2026-09-13 收口）**：.1 提交 `7ff4c47e`（schema 去库 + 准入简化）；
.2 提交 `e93eae0d`（同步重写）；.3 提交见 fix report（清理 + 本收口）。同步形态一句话：
**每台每次 = 两份完整清单（Resume + 收藏，各自分页）+ 剧集 `Ids=` 批量补取，零枚举、
零增量、零 Ancestors**。对账规则四条：① 范围 = 本次同步**前**的成员集（含被清单移出的
条目——移除型变更唯一的带回通道）；② 守卫 `cached_at < 列表响应到达时刻`（比响应更晚写入
的 committed 行不动）；③ pending 覆盖层不动（在 PendingOperation 表）；④ `watched_status`
无完整清单可依，不对账（已知局限）。成员替换语义：清单外 `local_intent = 0` 行退休
（`deleteRemoteByScope`），本机声明保留、被清单观察到时释放。favorites 键升 `v2` 补
`libraryId`（修跨库碰撞）。双轴水位同取清单 serverDate−1s，保留两列（P7）。P7 清理候选：
旧基线标记行、`MediaQuery.minDateLastSaved*`、水位双列冗余。

> **【v1.37 注（P7.5，2026-09-15）】** 上述三项清理候选已全部落地：
> ① `9.sqm`（schema 9→10）把双列合并为单列 `watermark_epoch_ms`——**只搬 metadata 列、
> 不 COALESCE**：就绪判定（`selectInitializedScopes`）只看 metadata 列，取它才保证升级前后
> 「哪些 scope 就绪」的集合逐字不变；user 列的值生产零读点，丢弃无损。`MediaSyncWatermark`
> 改单值（`MembershipSyncWatermark` value class 取代 `MetadataWatermark`/`UserWatermark`），
> 两个 `toXxxWatermark` 助手合一。② 同迁移 `DELETE` 两个基线后缀行
> （`…:metadata-baseline:v1`/`…:user-episode-baseline:v1`，精确条件非 `LIKE 'membership:%'
> 一刀切——无后缀的 `membership:{server}:{user}` 是 `MembershipFetch.cacheKey` 活键）。
> ③ `MediaQuery.minDateLastSaved*` 字段与 Emby 参数拼装删除（提交 `9dc5ed1d`；
> `enableTotalRecordCount` 保留，分页终止依赖它）。两项变异红钉死 .sqm 语义：COALESCE
> ⇒ B 行非 NULL 红；删 DELETE ⇒ 基线行仍在红。实施与 canary 见
> `docs/fix-reports/local-first-data-layer-p7.md` 本单 .5 节。

**实施记录（v1.34，2026-09-13 P5p.5）**：.5a 提交 `33b22abf`（同步器韧性，ADR-0068 v1.13——
单条操作落库异常不再杀死消费协程，commit_failed 留日志、行保持 InFlight、下次事件驱动唤醒
经 recoverInFlight 重试；enqueue 新增入队留证日志）；.5b 提交见 fix report（**集收藏准入可由
已缓存剧集详情派生摘要**——`admitLocalMember` 的 Miss 分支经注册钩子调用仓储的
`materializeEpisodeSummaryFromCachedSeries`：扫 `selectByScope` 找 `type == Series` 且集清单
含该 id 的详情 blob，由 `EpisodePayload` + 所属 Series 构造 `MediaItem` 经既有
`writeCachedItems` 路径落三表（item/contribution/image），收藏值取既有 committed 行（详情
blob 的集清单不携带收藏值，派生不得回滚已确认用户态），再入成员表并返回
`AddedFromSeriesDetail`；无已缓存剧集上下文仍 `MissingSummary`）。两缺陷成因均为代码层
推定（.4 真机八步用户裁定跳过，无设备日志；异常类型标推测）。**真机 A/B/C/D 仍未执行**，
判据 4 未收口。被否决：(i) 缓存剧集详情时批量写全部集摘要（每开一次剧集页写 N 行 + 详情
替换退休处理，影响面大）；(ii) UI 层传更多数据（破坏 `setFavorite(ref)` 契约）。

**实施记录（v1.35，2026-09-13 P5p.6 真机复测）**：v1.34 段的「两缺陷成因代码层推定、
异常类型标推测」**转为真机证实**——.6 真机实捕一次 `commit_failed`：
`org.sqlite.SQLiteException: [SQLITE_BUSY] The database file is locked (database is locked)`
（缺陷 1 真实异常类型；请求已 200、确认落库时被并发写锁挡住），修复行为完整复现
（Warning 留档、协程存活、下次事件驱动唤醒重发成功、终态队列清空）。.5b 真机实证：
`AddedFromSeriesDetail` ×2（230171/22412，均为「从未在列表出现过的集」）、零
`MissingSummary`、离线路径同样生效。P5p-A/B/C/D 全部通过；P5o-B 用户停测；判据 4 ①
离线半边暴露**新缺陷 3**（收藏页 UI 过滤层离线 ForceRefresh 失败后不降级——数据层
membership/摘要/overlay 全部正确，被挡住的是 `FavoritesRoute.filterByVisibleCategories`
的库列表联网读；已看切换立即反映证明 overlay 无恙），只登记不修。证据
`build/p5-gates/p5p-6/`，逐项判定见 fix report 本单 .6 节。

## 影响（待集级规模测得后细化）

- `datasource/emby` 新增 `MinDateLastSaved` / `MinDateLastSavedForUser` 参数与
  **服务端 `Date` 头的读取**（当前 HTTP 层不读任何响应头）
- `shared/data` 新增成员关系表、两个水位线的持久化、增量维护逻辑
- 首页 rail 与库分区列表的数据来源改为本地派生（排序/截取在客户端做）
- 「首次进入任何库分区必然 MISS + 真联网」消失
- 离线修改立即反映在列表上 —— **这才是本阶段的正题**
- **新增能力**：别的设备（手机 / 网页端）做的收藏与已看，可用一次窄查询拉回，
  不必等整表刷新。**注意这不改动 12 小时 TTL 的产品含义**（决策 16），是并列的新通道。
- 顶层全量枚举必须知道分页是否已完成：`PagedResult` 需承载 `totalRecordCount`，或另行确定可靠的分页终止判据。
- §4.1 的 `Ids=` 批量取详情当前仅存在于 `EmbyDatasource` 私有实现；须在 `MediaDatasource` 上新增批量取详情方法，解除对
  `MediaQuery` / `client` / `context` 私有签名的耦合。

## 验证（**计划，未执行**）

- 离线标记某集已看 ⇒「继续观看」中该集消失、下一集出现
- 离线收藏 ⇒ 收藏页立即出现该条目
- **水位线正确性（本阶段最容易写错的一条）**：
  - 水位线取自服务端 `Date` 头而非客户端时钟——**红检验**：把它换成客户端时钟并把
    客户端时钟拨快，断言「变更被漏掉」的测试必须变红
  - **失败不得推进水位线**：构造「增量查询返回非 2xx 但带 `Date`」（**这不是假设场景，
    §3.1 的实测就是这样一个响应**）与「查询成功但落库失败」两种情形，
    各断言水位线**未**前进。**红检验**：把 `Date` 改成无条件采集，两例必须变红
  - 同一秒内的变更不被漏掉（`Date - 1s` 的重叠生效）
  - 重复处理同一条目无副作用（幂等，与 ADR-0068 §5 共用断言）
- **`IncludeItemTypes` 必须始终携带**：断言增量查询在任何路径下都带上它。
  **这条不能只写注释**——漏掉它会返回 0 而不报错，表现为「没什么变化」，失败是静默的（§2 结论 3）。
  多类型合并已实测可用，故**不需要**断言「逐类发起」。
- 全量枚举一次的耗时与请求数（顶层 2322 的实际代价）

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-30 | v1.0 | 建立决策骨架：P5 定位为「本地优先的最后一块」；推翻「Emby 无增量能力」（SDK 复核发现 `MinDateLastSaved` / `MinDateLastSavedForUser` 等一整套原语）；确定本地两份库→条目表示均不可用、必须自建成员关系；G1 由 go/no-go 降为形态选择 | 见提案 v3.4 §P5。「增量能力不存在」是在协议 SDK 不可得时下的否定结论，G7 关闭后复核推翻；两份候选表的不可用性由写入路径直接读出，不再需要实测 |
| 2026-08-30 | v1.1 | **G1 实测收口**（nyamedia / Emby 4.8.0.62）：`DateLastSaved` 不在响应里 ⇒ 划掉 `ItemFields.DateLastSaved`，新增 §3 以服务端 `Date` 头作水位线（含 1 秒重叠的依据）；两个过滤器的分工实测为干净分离；新增 §2 结论 3。G4 顶层规模实测 2322（单库最大 617）⇒ 顶层成员关系可行；新增 §4.1 推敷「集级全量枚举很可能不需要」 | 实测优于文档：plugin-api 枚举里有 `ItemFields.DateLastSaved`，而被测服务器不输出它——SDK 文档版本（4.9.5.0）与用户实际服务器版本（4.8.0.62）不同，设计以后者为准 |
| 2026-08-30 | v1.2 | **§2 结论 3 修正 + 状态转 Accepted。** 多类型一次查询实测**可用**（`IncludeItemTypes=Movie,Series` ⇒ 命中且未漏；`Movie` ⇒ 命中；`Series` ⇒ 0，与测试条目类型一致）。约束由「必须按类型逐类发起（N 个请求）」放宽为「必须显式携带 `IncludeItemTypes`，但可一次列全（**1 个请求**）」。验证要求相应改为「断言始终携带」而非「断言逐类发起」 | v1.1 从「不带则漏」外推出了「须逐类」，属**在未验证的方向上过度收紧**。与本轮此前两次错误（以不可得来源下否定结论、代码能答却记为须实测）同属**推论超出证据**，只是方向相反——过严而非过松。一次追加实测即划清分界：被否定的只是「不带类型过滤」，从来不是「多类型合并」 |
| 2026-08-30 | v1.3 | **G1 全部收工，G4 集级免测经用户确认。** `Date` 头实测存在。新增 §3.1（实测）与 **§3.2（采集方式的两条硬约束）**：不建专用探针；**`Date` 只能取自「返回 2xx 且结果已落库」的那次增量查询，三者同事务成立或一起回滚**。验证一节相应新增「失败不得推进水位线」及其红检验 | 实测响应是 `HEAD /emby/System/Info` 的 **404**，**却仍携带 `Date`** ⇒ 「有 `Date`」与「这次成功了」是两件独立的事。若按「随便哪个响应都统一采集」实现，会出现查询失败而水位线前进的静默丢数据，与 §3 否决客户端时钟同一根因。该约束由实测直接推出，非防御性设计 |
| 2026-09-06 | v1.4 | 修正 §1 对 `ItemLibraryAttribution` 的现状描述；影响清单补充 `PagedResult.totalRecordCount`（或可靠终止判据）与 `MediaDatasource` 批量详情契约 | P3 已补入 `selectItemIdsByLibrary` 与 `library_id` 索引，但完整性缺口不变；P5 顶层枚举必须区分分页完成，集级按需补取不能依赖 `EmbyDatasource` 私有方法 |
| 2026-09-06 | v1.5 | **P5a 实施完成。** datasource-api 增加服务端 `Date` 元数据、分页总数与批量详情契约；Emby 增量参数和 `Ids=` 批量详情接入并完成定向回归 | 首段只触及 datasource/domain 契约，shared/data 的成员关系表、水位线事务与本地派生留待 P5b-P5d |
| 2026-09-06 | v1.6 | **P5b/P5c 部分实施。** 新增成员关系与双水位线表、3.sqm 迁移、索引断言；同步入口复用 `commitOrReject`，以服务端 `Date - 1s` 与成员写入同事务提交，并覆盖失败不推进 | 先固定持久化和原子提交边界；四条读路径本地派生及四条端到端验收留待 P5d |
| 2026-09-06 | v1.7 | **P5d 部分实施。** rail、库分区、收藏媒体、继续观看接入成员关系派生；客户端排序/分页、下一集补入与季未播放数本地计算完成，四条 follow-up 端到端断言通过 | 投影初始化前保留旧快照 Flow 以兼容升级期空表；生产触发与全量回归仍需最终收口 |
| 2026-09-06 | v1.8 | **P5e 收口实现偏离。** 双轴水位线改为类型隔离并仅由显式成员响应 Date 推进；增量空类型请求改为构造期拒绝；网络/响应/401 保留既有三分类；会话更新接入生产同步；投影可用性改为按 scope 持久化派生；CreatedAt/UpdatedAt 保留服务端快照顺序并补齐成员 freshness 三态 | P5a–P5d 曾把 §3.2 的结构性不变量实现成调用方约定，导致全局 Date 采集、轴混用、静默类型回退、测试专用同步入口、错误伪装与排序/freshness 契约偏离；本记录只修实现，不改变 §2/§3 决策 |
| 2026-09-06 | v1.9 | **P5f 补齐验证证据。** 更正 P5e 曾把轴隔离测试误记为客户端时钟红检验；新增客户端时钟领先服务端且后续变更仍需被拉到的行为测试，并记录 Date 变异的实际红/绿输出；构造期成员状态查询改为 storageContext 内惰性加载 | P5e 的变异确实替换过 `clock()`，但目标测试只证明轴隔离，未证明未来水位线造成的漏变更；同时属性初始化器引入了构造期阻塞 SQL，P5f 将两处遗留问题分别收口 |
| 2026-09-07 | v1.10 | **P5f 续做验证补证，决策不变。** 重跑客户端时钟变异，实际在 CacheOnly 列表缺少后续条目的断言变红，恢复后变绿；复核失败 Date 两例红/绿，并加强初始化窗口的旧/新投影区别性断言 | v1.9 中“目标测试只证明轴隔离”的解释已废弃（原文保留）：旧测试还比较 metadata 时间戳，但未验证漏变更；旧 P5f 红 XML 也不对应最后版本的成员断言。精确历史 patch、同源码红/绿输出与旧全量失败分类更正见 `docs/fix-reports/local-first-data-layer-p5f.md`；状态保持 Accepted |
| 2026-09-07 | v1.11 | **P5g 收口备忘录失效缺口，决策不变。** 三条 SQL 清除统一发布失效代次，仓储惰性备忘录绑定同源 lifecycle，并在 metadata 独立提交后发布可用性；保持构造零 SQL 与旧快照四条查询，清除后默认回源可读回内容 | 原备忘录在水位线删除后仍认为投影可用，导致回源成功却 Failed(NotFound)；跨清除的 metadata 成功/user 失败路径也须反映已提交状态且保留原始错误。查询成本比较、三路径行为、成功刷新无失败、CacheOnly 零网络与实际反向变异红绿见 `docs/fix-reports/local-first-data-layer-p5g.md`；四条 follow-up、真实 Emby 代价与真机验收未收口，状态保持 Accepted |
| 2026-09-08 | v1.12 | 增加 §4.2，明确清除时已建立列表订阅的重新选支和回源语义；五项关门门禁不变，状态保持 Accepted | 判据 5 红测试确认 `Miss + Idle` 生成非法 Resource 并终止同一订阅；P5g 的新订阅验证不覆盖该路径。按中变更同步 P5 阶段计划，实际验收另行记录 |
| 2026-09-08 | v1.13 | 明确已打开剧集的本地集候选、持续订阅更新与季计数完整性条件，保留 blob ownership 和顶层枚举范围 | 判据 1 严格生产 fake 下，已有详情中的进行中集未进入继续观看（实际返回空列表）；不能靠顶层查询返回 Episode 的测试替身关闭此缺口 |
| 2026-09-08 | v1.14 | 补充有效续播位置参与列表成员派生，不改变 P4 watched_status 的权威来源 | 真实 SetProgress 入队后的生产 hook 测试仍返回空列表；原列表只认 InProgress，但 P4 明确不由 SetProgress 改写该列，见 gate-1-progress-green-valid 的行为红证据 |
| 2026-09-08 | v1.15 | 明确有界用户活动初始化、增量 Episode 定向补取、摘要贡献增量写与原子 user 提交 | 两条生产边界测试和活动 Date 传递测试已真实变红；复用既有 API 即可补齐，不改成全库集扫描，见 §4.4 与 Stage Plan v5.7 |
| 2026-09-08 | v1.16 | 补充既有水位线的覆盖版本与一次性基线重建，不修改 schema | 旧水位线非空但不覆盖 Episode，升级测试实际跳过活动初始化而变红；基线标记只由成功全量/初始化提交，见 gate-3-legacy-coverage-red |
| 2026-09-08 | v1.17 | 明确两轴成员所有权与有效观看投影的空值所有权，保持 schema 与未知状态兼容 | 实际重放恢复了 legacy 30 秒进度，metadata 全量删除了不在其响应范围内的 Episode；见 gate-3-ownership-red |
| 2026-09-08 | v1.18 | 给 §4.3/§4.4 加待修正标记，撤回 G1/G3 已收口推论；原实现与取证历史保留，状态仍 Accepted，§1/§2/§3 与 §4.2 不动 | 用户真机第 1 项原集不消失、第 2 项集收藏仅手动刷新后出现；fake/mediaTypes 覆盖不完整，单测绿不能证明端到端成立。原文见 gate-4，覆盖缺口见 gate-1；第 3 项是往轮证据，第 4 项本次通过，不抵销失败。legacy 进度复活独立归 ADR-0068 v1.11 |
| 2026-09-08 | v1.19 | 记录 P5h 只读现场：故障 scope 无水位/成员，旧快照仍引用已看目标；本地意图候选缺口触发大变更提案，第一阶段结束时尚未选型或修复（后续选项 1 裁定见提案 Decision，仍未实施） | 见 `docs/fix-reports/local-first-data-layer-p5h.md` 与 `docs/stages/changes/local-first-data-layer-p5h-local-membership.md`。另一 scope 的 9,934 条成员不证明故障 scope 就绪；事发分支 Boolean 与成员同步返回结果不可观测。仅追加取证记录，§1/§2/§3 决策及 §4.2 不动，状态保持 Accepted |
| 2026-09-09 | v1.20 | 按用户选项 1 增加 §4.5，落地本地意图与成员同事务、来源及缓存材料保护、只读归属校验；保留独立初始化边界 | 第 1 步 450 项模块测试、迁移及 Android 编译通过，六项同源反向验证及移除差异见 P5h 报告；实现未提交、等待复核，第 2 步尚未开始。状态保持 Accepted，§1/§2/§3 与 §4.2 不动，不把模块验证当真机通过 |
| 2026-09-09 | v1.21 | 将本地 ownership 保护改为相关 SQL 子查询，分离 detail 根与 local-intent 集合；补 local_intent partial index 与 schema 6→7 迁移，并记录冷启动同步开始/成功/失败可见性 | 实际 SQLite `MAX_VARIABLE_NUMBER=250000` 的超限 fixture 在改造后通过；查询计划确认使用 partial index。摘要为空时仍保护本地材料，不改变 readiness、候选集合、TTL、队列或显式清除语义。F1(b) 所有权移交仍待用户裁定 |
| 2026-09-09 | v1.22 | 实施 F1(b) metadata 全量枚举 ownership 移交；区分真实服务端枚举与保留 Episode，增量路径不降级 | `fullMembershipEnumerationTransfersObservedLocalOwnershipAndAllowsRetirement` 变异红/恢复绿；未观察到的本地成员与增量不降级测试保持通过。见 P5h 报告 §14.2 |
| 2026-09-10 | v1.23 | **新增 §4.6：metadata 轴改为按库枚举，库 id 由查询参数决定而非响应 `ParentId`。** 明确取舍：全量 1+N、增量 N（N=该服务器库数，现场 7–25），**推翻 §2 结论 3 与 §4 的请求数目标**，但 §2 结论 3 的「必须显式携带 `IncludeItemTypes`、可一次列全」不变。否决 R2（`Fields` 补 `ParentId`）与 R3（排除孤儿不失败）。保留条目级容忍（非请求类型、跨服务器引用）并按「新增回退逻辑」四项交代；明确请求级失败仍整体失败、不部分提交水位。§4.5 对 metadata 轴的归属确认遗留随之消失 | 封存现场副本实测：**七台服务器六台 `CachedMediaItem.library_id` 100% 为空**（1034/1034），仅一台 9934 行全非空 ⇒ 不返回 `ParentId` 是默认行为而非个例。库内浏览查询自带 `ParentId=<libraryId>` 但 `writeCachedItems` 写响应侧 `item.libraryId`（`:3148`）仍为空，是决定性证据；与 §2 结论 1 在同一台服务器上实测到的字段清单无 `ParentId` 自洽。R3 的排除分支经代码链证实更坏：`:2571` `full` 恒 true → 成员近空但 `:2584-2614` 仍提交 → `:2616` 标记就绪 → `:2849` 转 true → 四条读路径切 derived → 库分区/rail/收藏/继续观看同时近空且此后永不再全量。首次分诊误判规模为「1 条」的根因是 `groupByLibrary` 用 `firstOrNull`（`:3745`）只命名第一条，已记入 §4.6 取证教训。详见 `docs/fix-reports/local-first-data-layer-p5n.md` |
| 2026-09-11 | v1.24 | **新增 §4.7：投影就绪必须参与读源选择。** 就绪信号独立存放于 `SqlCacheLifecycle`，只驱动 `observeCachedResource` 内一层**仅重选缓存源订阅**的 `flatMapLatest`；不进 `ReadGeneration`、不进 `invalidations`、不产生 `isClearing`、不删除任何数据、不重算 intent、不发请求。由 `observeCachedResource` 的显式参数控制，只有依赖投影就绪的 membership 读路径打开。明确两条时序不变量：就绪严格后置于 memo 写入（早发一格即缺陷复现，由反向测试锁死）；清除完成与就绪重置在 `invalidate()` `finally` 的同一次 `update` 临界区内完成。不改 `FavoritesRoute` / `LibraryStateHolder` 脏位机制（跨设备变更仍需它），不改 readiness 判据、候选算法、TTL、队列与显式清除语义 | `markMembershipProjectionInitialized`（`CachingMediaRepository.kt:2874-2891`）只改内存 memo，而 `observeReadGeneration`（`SqlCacheLifecycle.kt:21-22`）唯一上游是 `invalidations`（唯一写入点 `invalidate()` `:55-77`）⇒ 就绪不推进读代际 ⇒ `:579` 不重选 ⇒ `observeCached` 在 `:582-584` 只求值一次的分支被永久冻结在 legacy。与真机分布吻合：枚举后才进入的页面正常，启动期建立订阅的收藏页/继续观看需手刷。**更正上一轮的错误表述**：`observeCachedItems`（`:1452-1460`）是真 SQL 订阅，不是「非响应式」；准确机制是 legacy 成员集来自服务器快照 `CachedQueryResult`（`readCachedItems` `:1637-1659`），本地条目从未写进该快照 ⇒ 给 legacy 查询补 `PendingOperation` 表依赖修不好。否决「就绪并进 `ReadGeneration`」：`flatMapLatest` 会取消内层 `channelFlow` 连带取消 `:632` 的 `execute`，协调器按 `CacheInFlightCoordinator.kt:79-84` 清空 entry，新内层按 `:585-591` 重算 intent，而 `maxAgeMs = 0L`（`:1259`）使 `Default` 恒判 stale ⇒ 每次就绪翻转多发一次请求 |
| 2026-09-12 | v1.25 | **新增 §4.8：metadata 轴放弃全量枚举（P5o，用户裁定选项 B）；本节先登记子节 4.8.1「GC 根语义：成员关系本身即 GC 根，与来源无关」——四表 GC 删除语句的成员保护子查询去掉 `local_intent = 1` 限定（8 处），别名 `local_member` 改 `member`；`CacheQueryPlanTest` 断言改为语句 0 走 partial index、语句 1–8 走 scope_media_idx 且无成员表 SCAN；§1「按库全量枚举一次」标部分废弃 / Superseded | 决策依据规模 1 台/17 库/2,322 条 vs 现实 8 台/125 库/62,834 条（约 27 倍），每新增服务器即触发全库枚举，对第三方服务器构成高频请求压力，节流只减速不消除；见 `docs/stages/changes/local-first-data-layer-p5o.md`。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5o.md` 本单 .1 节 |
| 2026-09-12 | v1.26 | **新增 §4.8.2：Browse/Latest 退回快照，派生只保留给 Favorites/WatchHistory（P5o.2）。** 五处读源改动（latest :231 / browse :289 / observeBrowse :312-313 + 删 resubscribeOnMembershipReady + DerivedListKind 删 Browse/Latest）；§4.7 加 v1.26 注（就绪重选现只覆盖 WatchHistory 与 Favorites）；16 条以 browse 为载具的既有测试换载具 favorites（5 条工单内 + 11 条工单外） | Browse/Latest 的派生成员来源随 §4.8 全量移除而消失，legacy 快照本就是「打开一次即写全量」的完整快照；`readDerivedItems` 的 libraryId 分支为库详情页「继续观看/收藏」标签所需（LibraryBrowserStateHolder:297/:299），保留。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5o.md` 本单 .2 节 |
| 2026-09-12 | v1.27 | **新增 §4.8.3：首次接触不再枚举，metadata 基线取自 user bootstrap 的服务器 Date（P5o.3）。** `full`/`forceFull` 概念删除（参数一并删除，生产零调用）；首次接触 = 零库枚举 + 双轴水位同源 bootstrap Date + 双基线标记同事务写入；已有水位（无论 v1 标记有无）一律增量、永不重新全量；§4.8.1/4.8.2 顺序修正（4.8.1 排前）；v1.26 行「七条换载具」更正为 16 条；§4.6 加注（全量 1+N 消失、增量 N 保留）；§4.4 加注（bootstrap 兼建 metadata 基线） | 33 条既有测试按判定树分类迁移（A1 增量路径不变量 6 条 / A2 store 层直接验证 F1(b) 2 条 / A3 接受代价 1 条 / B 换种数 20 余条 / C 已核不动）；.3→.4 已知临时缺口：replaceAll 无 sync 调用点，本地成员移交暂停。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5o.md` 本单 .3 节 |
| 2026-09-12 | v1.28 | **新增 §4.8.4：本地所有权移交迁到增量同步路径，删除全量替换原语（P5o.4）。** 任一 sync 响应观察到该媒体即释放其 local_intent（按当批 media_id、不限 library_id、同事务、分批 900）；§4.5 v1.20「增量或全量不得降回远端独占」与 v1.22「增量同步不移交」标 Superseded（原文保留）；§4.8.1 释放语句名与实测索引更正；§4.8.2「六条」更正为 16 条（5 条工单内 + 11 条工单外） | sibling 形 releaseLocallyOwnedObserved 依赖 replaceAll 的 INSERT OR REPLACE 产生 intent=0 sibling 行，增量路径的 INSERT OR IGNORE 对同 PK 不产生任何行、永不触发，故改按当批观察到的 media_id 释放；成员行在 sync 路径永不退休（pre-.3 生产 forceFull 零调用、增量从不删，同样成立，本版首次明文）。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5o.md` 本单 .4 节 |
| 2026-09-12 | v1.29 | **§4.4 加 v1.29 注（批量补齐在 P5o.5a 前生产从未生效）+ 新增 §4.8.5a：TracingMediaDatasource 补批量 details 覆写。** 装饰器曾缺 `details(refs)` 覆写，接口默认实现把批量调用拆回逐条循环、绕开 EmbyDatasource 批量端点；修法一行（覆写转发），反射护栏逐签名钉死「装饰器必须覆写接口每一个方法含默认实现」 | 「装饰器/替身须遵守被装饰者全部契约」本轮重构第三次踩到（前两次：P5n 的 mediaTypes/libraryId 替身语义）；真机日志对同一服务器几十条连续 `/Items/{id}` 单请求即此缺陷（P5n .2g 取证）。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5o.md` 本单 .5a 节 |
| 2026-09-12 | v1.30 | **新增 §4.8.6（P5o 代价重评、并发门控与 Limit 裁定）：新增服务器由 1+N 次库枚举降为 0、会话恢复增量 N 不变、集级补取由逐条改一次 `Ids=`；跨服务器并发门控不设 Semaphore、显式 Limit 不设。** §4.6「取舍」段标部分废弃 / Superseded（全量 1+N 已消、增量 N 保留，原文与七台实测数据保留）；§4.8 头段「metadata 轴只做水位与基线标记」加注更正为「首次接触建基线（零请求）+ 之后按库增量 N」 | 首次接触零枚举后 .2g 提案针对的启动突发主因已消，规范无并发数值，若 .7 真机仍观测压力再另开变更；增量 N 保留的依据是其它设备的 Movie/Series 变更要进成员表供派生使用；分页终止是 TotalRecordCount 计数校验，正确性不依赖页大小 |
| 2026-09-13 | v1.32 | **新增 §4.10（P5p：成员表去库，列表 = 快照 + 本机叠加，用户确认方案 C）：主键改 `(server_id, user_id, media_id)`、删 `library_id`（schema 7→8，`7.sqm` DROP+CREATE 折叠跨库行、intent 取最大）；本机准入简化为「本地有可读摘要即入」（删 MissingLibrary/CorruptSeriesContext/AmbiguousLibrary 与 cachedSeriesLibraryId 回退）；带 libraryId 的 Favorites/WatchHistory 派生读退回快照；启动两列表 + 剧集打包，零增量、零 Ancestors；冲突维持 ADR-0068 后同步者赢。** §1「必须自建成员关系（按库）」标 Superseded（原文保留）；§4.4/§4.5/§4.6/§4.8.6 各加 v1.32 注指向 §4.10 | 真机 473 条 Ancestors 风暴（同步 3 分钟未完成、水位不推进、每次启动重放）触发 §4.8.6 复评条件；`MinDateLastSavedForUser` 选错集合（424 个 Ancestors 目标里 249 个有用户态行的全部 Unwatched/无进度/非收藏，该服务器真实收藏 2 续播 10）；库维度已无任何页面需要（海报墙 .2 已退快照、库详情页标签自带 ParentId 接口）。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5p.md` 本单 .1 节 |
| 2026-09-13 | v1.33 | **P5p 收口：§4.10 补实施记录（.1 `7ff4c47e` / .2 `e93eae0d` SHA、同步形态一句话、对账规则四条、成员替换语义、favorites 键 v2、Ancestors 归零、P7 清理候选）。** §4.8.3/§4.8.4/§4.8.5 各加 v1.33 注（分叉消失/释放载体改 replaceMembersAndWatermark/批量补取不受影响）；§4.8.6 代价表下加 v1.33 实测行占位（待 .4 真机）；§2 结论 3 与 §3 水位线标 v1.33 部分废弃（水位只作就绪标记，不再驱动增量请求）。原文一律保留 | P5p.2 已删除两轴增量与按库枚举，相关小节的请求形态描述成为历史；水位驱动增量的前提失效，须显式标注防止后来者按旧形态实现。实施与清理证据见 `docs/fix-reports/local-first-data-layer-p5p.md` 本单 .2/.3 节 |
| 2026-09-13 | v1.34 | **P5p.5：§4.5 加 v1.34 注（集收藏准入可由已缓存剧集详情派生摘要——Miss 分支经注册钩子从详情 blob 派生三表一致的摘要行，不伪造：派生只用服务器给过的数据，收藏值取既有 committed 行）；§4.10 实施记录补 v1.34 段（.5a `33b22abf` 同步器韧性 / .5b 集摘要派生，两缺陷成因代码层推定、真机 A/B/C/D 仍未执行）。** 新增 `LocalMembershipAdmission.AddedFromSeriesDetail` | 判据 4 ①② 复验动机下的两处代码层缺陷：HEAD 消费循环对落库异常零防护（队列静默躺平）；已缓存剧集详情的集无独立摘要被 MissingSummary 拒绝（用户在剧集页收藏过的集无法入成员表）。.4 真机八步用户裁定跳过，无设备日志，异常类型标推测。实施与红绿证据见 `docs/fix-reports/local-first-data-layer-p5p.md` 本单 .5a/.5b 节 |
| 2026-09-13 | v1.35 | **.6 真机复测落档：§4.8.6 v1.33 实测行占位填入真机数字（三会话零 Ancestors/零 MinDate、清单形态确认、新服务器 605305 通过）；.5a 真机实证生效（一次真实 `SQLITE_BUSY` 的 commit_failed → 协程存活 → 下次唤醒重发成功完整链路，缺陷 1 异常类型由推测转为证实）；.5b 真机实证生效（`AddedFromSeriesDetail` ×2、零 `MissingSummary`，含离线）。** P5p-A/B/C/D 全部通过；P5o-B 用户停测；判据 4 ① 离线半边暴露新缺陷 3（收藏页 UI 过滤层离线 ForceRefresh 失败后不降级，数据层无缺陷——membership/摘要/overlay 全部正确，被挡住的是 `FavoritesRoute.filterByVisibleCategories`），只登记不修 | 证据 `build/p5-gates/p5p-6/`（三日志 + DB + parse-out.txt）；逐项判定与新缺陷机制分析见 `docs/fix-reports/local-first-data-layer-p5p.md` 本单 .6 节。P5 收口待用户裁定（缺陷 3 处置 + P5o-B 补测） |
| 2026-09-14 | v1.36 | 状态行：真机验收已收口（P5p）；§4.10 最终形态即本 ADR 生效形态，§1/§4.4/§4.5/§4.6/§4.8.x 的 Superseded 标注保持 | 用户 2026-09-13/14 真机：零枚举零 Ancestors、跨设备对账、新增服务器、离线集收藏、30s 退避窗口重发均通过；SQLITE_BUSY 实捕由 .5a 兜住并登记 follow-ups |
| 2026-09-15 | v1.37 | **P7.5（ADR-0070 v1.10）：§4.10 三项清理候选落地。** 9.sqm 水位双列合并单列（只搬 metadata 不 COALESCE，就绪集合逐字不变）+ 同迁移删两条基线标记后缀行（活键无后缀 `membership:{s}:{u}` 存活）；`MediaQuery.minDateLastSaved*` 与 Emby 参数拼装删除（`9dc5ed1d`）。§3 v1.33 注补 v1.37 单列注；§4.10 加 v1.37 注 | 水位值生产零读点（v1.33 起只作就绪标记）+ 基线行写入已停（P5p.2）+ minDateLastSaved* 零写入方——三项均为无读者结构。变异红两次钉死 .sqm 语义。实施与升级 canary 见 `docs/fix-reports/local-first-data-layer-p7.md` 本单 .5 节 |
| 2026-09-15 | v1.38 | 状态行更正陈旧措辞：「P5a–P5e 已部分实施」→「P5 已实施并收口（2026-09-14），P7 清理完成（2026-09-15，水位单列见 v1.37）」。只改状态行，正文不动 | P7 收口（ADR-0070 v1.11）时发现状态行停留在 P5 中期表述，与已收口的实际进度不符 |
