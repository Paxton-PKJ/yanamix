# 请求重试、缓存与取消

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["data/requests","data/cache"],"sources":["docs/adr/0060-cache-inflight-session-identity.md","docs/adr/0061-cache-media-aggregate-ownership.md","docs/history/legacy/adr/0066-reactive-read-boundary-and-resource-type.md","docs/history/legacy/adr/0068-local-first-write-queue-and-overlay.md","docs/adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md","datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/http/EmbyHttpClient.kt","datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/http/EmbyKtorClient.kt","datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt","datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/http/EmbyRequest.kt","shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/CachedMediaImage.sq","docs/fix-reports/stage-8-page-entry-loading-state-investigation.md","docs/fix-reports/stage-8-search-empty-suggestions.md","docs/fix-reports/stage-8-search-filter-options.md"]} -->

来源：旧 `.trellis/spec/backend/network-retry-cache-governance.md`，按后续已接受决定校准，而不是原样提升。旧“共享行直接覆盖”“用户写只标 stale”“所有用户列表恒用旧 cachedLoad”分别由媒体聚合根、Resource 与本地写队列 ADR 取代。2026-10-02 在 `a32e704f` 静态核对时确认：早先迁入的自动重试与图片 position 已实现表述有误，本次纠正并在末节保留旧文与依据；不修改业务代码，不重跑业务测试。

## 传输、重定向与重试责任

- 当前 Emby 模块注入 `ImageRequestPolicy`，由 `EmbyImageRequestPolicy` 统一提供连接和读空闲配置，图片请求头复用 `EmbyHeaders`。这替代下方历史验收时两套独立的超时常量。图片与 API 的客户端实例、资源所有者和重定向方法条件仍各自独立。图标包下载和弹幕客户端不继承这组超时。

- [ADR-0068 §8](../../history/legacy/adr/0068-local-first-write-queue-and-overlay.md)明确不新增读路径自动重试。当前 `EmbyRequest` 没有 `retryPolicy`，默认 `EmbyHttpClient` 未安装 HttpRequestRetry；`execute` 与 `executeWithServerDate` 各发起一次逻辑请求，没有应用级失败重试循环。不能根据旧任务的完成声明补出三次 GET 重试机制。
- 307/308 跟随由现有 HttpRedirect 处理，并保持方法/请求体；同一逻辑请求可以含多个重定向 HTTP 跳转，不能把多跳当作失败重试，也不能把“一次逻辑请求”误写为任何情况下只有一条 HTTP。
- CancellationException 原样抛出，IO、状态码、序列化及其他异常按现有 mapper 返回真实失败。错误分类或“可重试”资格不等于本层已经实施重试；feature 不从泛化 Failure 推导写请求可重放。
- 持久写队列的重放、在线门控、Blocked/Failed 与退避由 ADR-0068 的独立契约承担，不套用旧 GET 三次预算；本次校准也不自动删除 Coil、libmpv 或已有 UI/分区策略。
- 默认客户端既有连接建立 15s、socket 读空闲 60s 配置，不设置请求总时长上限。代码注释记录了引擎默认 10s 对慢首字节的误伤，并明确 60s 是估计值、不是协议保证；本次不新增、调整或重验这些超时，不将它们变成全应用等待上限。
- 默认Emby传输在首次实际send时由CPU调度器初始化；同步URL辅助与reporter构造不安装传输插件。自[启动卡顿第一批修复（归档索引）](../../history/archive.md#source-2f410f0958ac00c8b41ffad417ae8c517cb176dc)起，同一`EmbyDatasource`的所有wrapper共用一个惰性创建的Ktor客户端，跨wrapper的并发首次发送也只创建一次；此前每次调用各建一套客户端，`b52788d7`版本本条写作“不新增跨wrapper共享或关闭策略”，那是上一批修复的范围说明。共用客户端显式使用OkHttp引擎，并取消其`Dispatcher`默认的总计64、每host 5个并发上限，使并发行为与共用前一致；是否需要并发上限另按实测决定。依据当前[容器资源约定](../../architecture/modules.md)，共用客户端由 EmbyDatasource 持有，Koin 关闭时由 OwnedEmbyTransport 串行关闭已创建的客户端，并拒绝关闭后的首次创建。显式注入的 HttpClient 仍由外部所有者关闭。初始化失败仍在HTTP错误映射边界外抛出，取消继续传播；不将同步构造已开始后的即时中断/资源关闭视为已保证。

### API 与图片传输的历史验收范围

依据 [重定向超时报告](../../fix-reports/emby-http-redirect-socket-timeout.md)，2026-10-03 在 `be7bb840` 核对 EmbyHttpClient 与 createImageHttpClient：两者是独立客户端、各自持有15s建连/60s读空闲常量，未来调整须同步核对；图片GET沿HttpRedirect默认方法条件，API另有POST跟随配置。报告只证明旧10s首字节故障及装配/回归，明确未重构10–60s慢CDN链路验收；不能称该服务器已实测恢复，也不能以60s空闲预算排除仍有字节传输的长响应或全部停顿。历史关于token/header保留的判断限于当时链路，不外推任意跨域、任意认证头的保留或安全保证。本批不调整任何超时。

取消与普通传输失败仍分流，图片侧取消可记Verbose后原样抛出，并非“完全不记取消”；API通用重试未开启。app-shell旧65例有1例失败，不写成受影响模块全绿或以“已登记”单独证明无因果。

## 错误映射与分区重试资格

- `domain/retry` 的 `PartitionRetryEligibility` 与 `RetrySpec` 定义资格和已有退避参数。`data/retry` 的 `retryContentLoad` 执行读取，`PartitionRetryTracker` 只管理当前持有者的分区任务与令牌。foundation 的 `ImageRetrySpec` 复用退避参数，页面控件只接收投影后的状态和操作。
- 播放请求和播放会话共用 `playback-session` 中的 `DatasourceError.toPlaybackError`。原有 `PlaybackError.ResponseFailure` 不携带状态码，不能把下表中一般域错误的 5xx 资格套到该类型。

在 `a19b6c9a` 核对 DatasourceDomainMapping、EmbyErrorMapper 与 `PartitionRetryEligibility`。下表的“资格”仅指已存在的 UI 分区谓词；不是 Emby HTTP 执行器或所有读路径自动重试已开启。

| 来源/错误 | 域层结果 | 分区谓词允许重试 |
|---|---|---|
| AuthenticationFailed / InvalidSession / PermissionDenied | Unauthorized | 否 |
| NetworkFailure | NetworkFailure，保留 cause | 是 |
| ResponseFailure 且 statusCode 为 5xx | ResponseFailure，保留 statusCode | 是 |
| 其余 ResponseFailure（含 4xx、未知/缺失状态） | ResponseFailure | 否 |
| Unsupported | Unsupported | 否 |
| StorageFailure、Validation 及其它域错误 | 保留对应语义，不混成网络失败 | 否 |

具体执行仍由调用方选择：`retryContentLoad` 消费注入的失败判据与既有 RetrySpec，不能由表中“是”推断仓储自行重复请求。取消原样传播；当前缓存仓储的 retainResourceOnFailure 将非取消异常映射为 StorageFailure 并保留可读 Resource，LibraryBrowser 的指定资源转换错误映射为 Validation。两者是具体边界，不泛化为所有 Throwable 都应映射成同一种错误，也不依据“timeout”消息字符串猜资格。

## Resource 与响应式缓存读取

- `CachingMediaRepository` 保留仓储接口和请求编排。同包的 `MediaCacheSnapshots` 读取快照，`MediaCacheWrites` 执行写入，`MediaCacheMembership` 管理成员同步，`MediaCacheCommitPipeline` 在原仓储实例内协调提交及计时。查询键和请求上下文分别见 `MediaCacheKeys.kt`、`MediaCacheRequest.kt`。不得把写入互斥范围扩大到网络请求。
- 数据层通过 `DataJson` 按数据用途选择编解码器。普通偏好、快照和图标协议忽略未知字段并省略默认值，显式写入默认值的偏好保留该格式，待上报进度载荷继续拒绝未知字段。

依据 [ADR-0066](../../history/legacy/adr/0066-reactive-read-boundary-and-resource-type.md)，在 `36d22616` 核对 Resource、CacheRead、MediaRepository 与相关 SQL/组装路径。Resource 只描述一份载荷，不吸收页面用户意图、rail 状态、分区状态或详情完整度。

- `value=null` 表示没有本地值，与已读取的 `emptyList()` 不同；`origin=None` 当且仅当 value 缺失。无值、无成功时间、不在校验且无失败的组合被类型约束拒绝，不能用这种状态伪造“正常空数据”。失败和 value 可以同时存在，不能再外套一层非此即彼的 DomainResult；聚合的外层 DomainResult 则负责服务器骨架，见[渐进聚合](progressive-aggregation.md)。
- `isRevalidating` 是数据层事实，UI `isRefreshing` 是用户本次刷新意图；二者不能直连。判断展示先考虑失败及已有值，不把 `value=null && lastLoadedAt=null` 在有失败时仍画成永久 Loading。
- origin 表示直接来源，不是“这次曾发过网络”：SQL 快照通常为 Cache，详情的 realtime 成功分支仍可发 Server。lastLoadedAt 不用当前时钟伪造；CacheRead.Hit 的 `lastLoadedAtEpochMs` 已非空，但 Resource 的未加载时间仍可为空。
- freshness 与对应内容从同一次快照取得。Genres 的 metadata 驱动 LEFT JOIN 保留空快照 sentinel，过滤条件不能移到 WHERE 而丢掉它；详情 ID 在 blob 中时使用外层解码→flatMapLatest 内层一次批量用户态查询。单条/两条查询是相应路径的成本契约，不是所有端点或每轮订阅的统一上限。
- 对完整 Resource 去重，而不是只对 value 去重；无关表 invalidation 不应抹掉既有 lastFailure。CacheOnly 初始 Miss 可由同一订阅的后续 SQL 写入恢复；成功写入后的确认读不能等待缓存值逐字段等于 datasource 原对象，排序/合并/投影可能合法改变表示。
- `CachedContentRefreshed` 已退役，缓存写入经 SQL 订阅更新，不恢复粗粒度事件重读；DataChangeBus 的动作事件与 CachedContentKind 身份仍保留。旧“并列接口直到 P7”是过渡史：当前 browse/watchHistory/favorites/latest 旧读已清理，但 libraries/genres/details/personDetails 等 suspend 方法仍存在，不能将“全部响应式”泛化成所有 suspend API 都应删除。

页面完整度、collector 复用及手动刷新终态归[请求归属](../ui/request-ownership.md)。本批仅静态核对，不宣称所有订阅、session 切换或失败路径已通过运行验收。

### 同身份 CacheRead 上游共享

依据[共享读源决定](../../adr/da85104f-8f80-4d5f-85b3-e6017bc7214d-shared-cache-read-lifecycle.md)，`observeCachedResource` 的 Libraries、Browse、WatchHistory、Favorites 与 FavoritePeople 只共享底层 CacheRead/SQL 上游；每个 collection 继续独立计算刷新意图、错误、revalidation、trace、成功后确认读和 Resource 去重，不以共享 Resource 或网络结果替代读源共享。详情 realtime、独立 observeGenres 和 suspend 读取不在此边界内。

- 完整读取身份包含 serverId/userId/CachedContentKind/完整带版本 cacheKey/reader 语义/session fingerprint/ReadGeneration。不同类型和语义 reader 使用独立的有类型登记表；fingerprint 仅内存比较，不记录凭据。新 collection 捕获的会话或代际不同，不能加入旧条目或回放旧快照；现存 collection 不因此自动切换账号，仍由既有页面/session 生命周期重建。
- 首参与者建立上游；活跃参与者共同拥有独立于首参与者取消的 Job。单个取消不终止其余订阅；末位退出在登记锁内标记 retiring 并取消上游，在锁外等待 SQL listener 清理完成，随后在同一登记临界区移除条目并完成 retired 信号。同 key 新订阅在锁外等待该信号后重新竞争新快照，不能与退休中的上游重叠；不同 key 不受清理等待阻塞。释放在取消期间也完成，无常驻无人持有 scope、轮询等待或容量阈值。真实上游失败传播到每个参与者，由既有 Resource 边界处理。
- 清除仍在逐订阅外层暂停与重算正常策略，共享键包含代际且发射前保留旧代围栏。membership-ready 只重选共享读源，不重算刷新意图、不取消在飞刷新、不额外回源；Browse 不订阅 ready。不同完整 query 仍分别读取，SQLDelight 无关表通知及同值写后的 SQL 重读允许存在，同值 Resource 继续去重。

### 详情快照与请求组装

承接[详情快照决定](../../adr/0056-media-detail-snapshot-cache.md)的有效结构条款，并按P1/P7/Resource校准，不复活旧CachedMediaSummarySource/cachedLoad或缓存刷新事件总线：

- 详情按完整server/user/media身份保存结构blob，列表摘要与完整详情分工；domain不为该缓存引入序列化注解，镜像DTO和payload版本留在data。收藏/观看/进度/季未播等用户态由当前确认层和本地意图批量拼装，不重新写进结构blob。
- payload版本不匹配是结构演进的Miss，不伪报Corrupt；当前版本不能解码或出现不认识的枚举时整份失败，不返回半份详情或猜默认用户态。blob版本演进与数据库编号迁移是两个层次，不恢复启动探列/手写ALTER。
- 首帧完整详情优先于摘要，摘要只补缺失完整载荷时的可读部分，两级都无值保持真实Loading。完整度与freshness/origin分别表示，完整详情的合法空字段不当摘要缺字段，回源失败可保留已有内容。
- details保持realtime职责，缓存垫首帧不免除真实刷新/协商；写缓存失败不改已取得的网络结果，但明确记录Warning。当前Resource订阅/提交确认和等值等待差异沿本页原边界，不借旧API测试宣称所有实时交接已通过。
- 详情缓存命中可提前确定选轨目标；同一目标的选轨字段由选轨轴拥有，真详情不能无条件重启在途选轨。旧shouldResolveTracks门装错位置的反证及cachedSources切目标残留继续保留在请求所有权，不恢复旧门或掩盖未实现差异。
- 剧集详情本体先确定类型；需要季/集时，两子请求独立并发，电影不凭空发两次子请求。任一必要子请求失败即整份失败，不用不完整结果假装“没有季/集”。这是已接受请求契约，旧合成/计时测试不是本次真实服务器验收。
- blob自身清除、详情派生的媒体保护根和登出/删除/显式scope清除分开，按当前local-membership规则；不把原“只在退出服务器消失”泛化成今天所有清除/GC路径。

### 页面首帧与搜索来源的历史收敛

2026-10-03以`ae7c9001`全文审定[页面加载调查](../../fix-reports/stage-8-page-entry-loading-state-investigation.md)及两份搜索报告。调查中的“唯一入口/现状台账”、零Flow、只有四缓存端点、CachedContentRefreshed重读和统一Phase 2排期均是原时点；当前按Resource、存储和[请求所有权](../ui/request-ownership.md)读取，不恢复旧总账或原执行顺序。

- 首页rail与分区整库查询的排序、递归与分页用途不同，不能为提高命中率强行对齐cacheKey；原调查已经否决这一手段。完整query身份继续有效，不由旧miss诊断自动授权整库预取。详情摘要、完整详情和文件固有轨道是不同载荷；缓存可垫首帧，不替代本次真实协商，完整度不由origin或先到后到推断。
- 当前CachingMediaRepository的search/searchResults/searchSuggestions/searchFilterOptions仍直接委托datasource，没有搜索关键词SQL快照。这符合8月26日搜索/聚合搜索主动不缓存决定，不能把它列成漏实现。搜索结果中的媒体、其图片和可见分类辅助读各有自己的材料/缓存职责，不据“搜索不缓存”声称整条页面零本地读取；人物收藏/详情已另有缓存路径，不再套旧Person不可缓存结论。
- 空输入建议先读Search/Hints，接受对象包装或裸数组；MatchedTerm/Name清洗、去空和去重后仍空才进入第二来源。成功空列表与解码/传输失败不同，失败不触发伪成功替换。当前第二来源已是Users/{id}/Items，Recursive=true、Movie/Series、DateCreated降序、EnableImages=false和Limit=100；旧报告Items/Latest路径保留历史，不作当前endpoint说明。100是既有建议请求批量，不是正式搜索结果上限或客户端截断保证，服务器不遵循Limit时不由此推导最多100个UI条目。
- Genre来自服务器全库Genres，区别于Movie/Series/Actor搜索范围和旧ItemTypes。Genres/Tags/Years/OfficialRatings共用UserId、Recursive、Movie/Series参数，按原始已加载行数推进StartIndex；一旦获得TotalRecordCount便以该值收尾，未知总数时继续到空页，已知总数前提前空页明确失败。文本去重在读取完成后，不把唯一标签数当分页游标；真实兼容服务的总数变动/重复页完整性未本批验证，也不新增页数或重试上限。
- Years选项只接受四位数字文本，排除原样“1”；这是选项表示约束，不是媒体ProductionYear范围验证，也不保证四位数字一定是合理生产年份。UI年代由十年桶去重，具体年份或年代任一匹配可保留媒体。Genres进入媒体Fields/mapper后由客户端筛选，不能把所有UI筛选项都画成服务端请求参数。

当前observeRealtimeResource内部已有shareIn(Eagerly,replay=1)，不能沿旧零热流检索否定它。它先发Server终态并yield；cacheCommitted=true时仍按CacheRead.Hit.value等于服务器返回值等待SQL快照交接，写失败时则等新的lastLoadedAt。等值确认与本页“不因有效投影不同而等待逐字段相等”的要求存在差异，不能用observeCachedResource的确认规则证明realtime也相同；本地用户态投影/缺失后续Hit等情况未本批运行复现，不加超时掩盖。

旧“摘要URL逐字相同所以一定零二次取色”、缓存只在退出服务器消失及所有页失败统一待开发的强结论按既有图片、清除与本地状态专题收窄。原用户真机确认保留当时范围，本批未重读其日志/截图或测量首帧/收益。

### 分区一次性读取不恢复旧仓储接口

依据 [P7 .1/.1b（归档索引）](../../history/archive.md#source-8d56849c00ac35cb90fdd34fddc5eebca21e095b)，在 `50dfa683` 核对 ServerFanOut.awaitOnce、四条合成 Flow 测试和聚合用例接线：分区重试保留 `favoritesPartition`/`continueWatchingPartition` 一次性签名，内部调用 observe、过滤，再按策略折叠。

- ForceRefresh 取首个 `!isRevalidating` 发射；有 lastFailure 即 Failure，即使 value 非空。Default/CacheOnly 取首个有值或非校验态；有值即 Success，否则返回真实失败。不用无条件 first() 吃掉 ForceRefresh 的陈旧首发，也不让 Default 等后台刷新。
- 这是一次性适配器，不替代页面长期 SQL 订阅；四条合成 Flow 测试不等于真实仓储、设备分区重试或所有交错都通过。测试侧 readOnce 是独立 oracle，不从生产 awaitOnce 获取期望值。
- 旧 repository latest/browse/watchHistory/favorites 退役不等于 datasource 同名契约全无读者。当前 CachingMediaRepository.refreshBrowse 仍调用 datasource.browse；ADR-0070 v1.5 修订行把 datasource latest/browse 合称“生产零调用”过宽，保留该历史差异，不删除仍使用的端点。

### 收藏过滤的失败与空结果验证

依据 [BR.2-F1 专项报告（归档索引）](../../history/archive.md#source-2ebe83c1e58e87c9780b08348fcb144ec9abe72b)，在 `eb2a7a96` 核对六条聚合测试、其有限 Flow/失败注入助手及真实缓存 T7：

- 分别断言主查询策略与辅助库清单策略，失败注入按实际 server/policy 入参命中，不让替身直接返回期望成功。过滤成功保留原 Resource 的刷新/失败字段；全被隐藏是 value=emptyList() 的成功，库清单缺失则是 value=null 与明确失败，二者不得互换。
- T1 的长期 Resource 可保留本地值和收藏刷新失败；T2 的 ForceRefresh 一次性分区按 awaitOnce 返回 Degraded、items为空，两者责任不同。辅助读成功不等于主刷新成功；过滤本身失败时也不承诺保留被过滤前的载荷。
- T6 的三次脚本发射证明逐份过滤、成功空列表与隐藏项不泄露，不证明 SQL 写入或任意多可见项排序。T7 才接真实缓存/队列与存活订阅，但前置已在线准备库清单、摘要、用户态和就绪投影，查询仅 Movie且归属已知；计数只覆盖 libraries/favorites，不能扩称全链零网络、Episode未知归属或清缓存后的冷启动都已通过。
- T7 在本地两次写入后检查条目和两类请求计数；outerFailures仅在写前断言为空，不能据报告“订阅期间无外层Failure”外推写后全程也有该断言。此处只登记现有覆盖，未改测试或新增兜底。

### 清缓存与投影就绪对同一订阅的不同影响

依据 [P5g 历史报告（归档索引）](../../history/archive.md#source-83e2e20cd5a16028deb359f78947bdadf395a725)与 [ADR-0069 §4.2/§4.7](../../history/legacy/adr/0069-list-membership-local-derivation.md)，在 `e156acaa` 核对 observeCachedResource：

- 清除推进外层 ReadGeneration：清除期间不消费旧代 SQL 中间结果；完成后重新选择读源和正常 cachePolicy 意图。Default 缺失可以回源，CacheOnly 缺失明确返回 NotFound 且不发请求，后续同订阅 Hit 可恢复。发射前仍检查代际，避免旧代 Miss + Idle 构成非法 Resource。P5g 只验证新订阅恢复，存活订阅由后续 §4.2 承接，不混用证据范围。
- ready 只驱动内部 SQL source 的 flatMapLatest；已有 intent、revalidation 和在飞 refresh 保留，不因就绪重算请求。只有媒体收藏/继续观看启用此参数，Browse 和演员收藏不启用；带 libraryId 或服务端排序的具体分支仍可能选择快照，启用信号不表示每个查询都读成员派生。
- ready 是重选触发器，SQL/memo 才是判据。进程启动后已有持久水位、首次 ready 发布仍可发生一次冗余 SQL 重订；它不增加网络请求，但不能把整条派生重读成本称为固定一条 SELECT。清除失败的原始异常由调用方接收，订阅重建不等于清除成功。
- 成功 refresh 后从当前缓存重读；读回 Miss/Corrupt 仍是明确失败，不能因为 HTTP 或事务已成功就伪造 Resource 成功。本批不新增等待、轮询或超时，也不据静态阅读宣布所有清除/同步交错已验证；就绪发布的原子性差异见[存储专题](local-membership.md)。

### 长期订阅的历史证据不能按端点名称套用

依据 [G5 报告（归档索引）](../../history/archive.md#source-6eb223019b4df60c4db6c8d19fc30a6b1a646f17)与 [ADR-0069 §4.2/§4.8.2](../../history/legacy/adr/0069-list-membership-local-derivation.md)，在 `e3e8c25e` 核对 observeCachedResource 与七条 activeBrowse/cancellingActiveBrowse 测试：原红是清除后的 Miss + Idle 触发 Resource 不变量并结束 Flow、回源零次，不是用户取消，也不必然先发 NotFound。清除开始暂停旧代读、完成后重算正常策略的规则仍有效；ready 只重选内部 SQL 源，与清除重新评估刷新意图分开。

当前这七条测试仍以 Browse 为载具，但 Browse 已读快照，种子由独立 genreId 的第二份 browse 快照替代已退役 latest；CacheOnly 用例另显式建立主快照。不能把 ADR 所述另16条就绪/memo测试改用 Favorites，扩大成全部 G5 用例改名或仍在验证旧 Browse 派生。验证要保持同一收集 job，断言前后不同内容、提交落库、清除窗口、取消、真实错误与无关 scope；只新建订阅或再次调用一次性读不足以证明恢复。历史通知变异七条中五条红，另外两条仅为兼容性断言，不称七条全都对该变异敏感。本批未重跑这些业务测试。

### 刷新成功与成功读回分开

2026-12-29 [并发刷新修复记录（归档索引）](../../history/archive.md#source-7db33aea7738bcc8820087994641d9a65a645135)补充了观察端的交付规则。下文历史版本中先写快照、再切换刷新状态的实现已替换。

- 列表类 `observeCachedResource` 与题材 `observeGenres` 按每次订阅建立 `CacheObservation`。一次确认读取的载荷、时间、刷新状态和错误作为一个状态发布。每个订阅独立串行化本地读回与通知处理，互斥区不包住网络调用、缓存写事务或其他订阅。列表读取仍在提交给 UI 前检查清除代次。
- 刷新确认命中后，当前仍有命中而 SQL 监听又交付 Miss 或 Corrupt 时，可能是较早发起的读取晚到。此时按原 scope 与查询键额外读取一次相同的本地投影。命中时以实际读回值为准，确实缺失报 NotFound，损坏报 Validation，不把缺失变为空列表。只读缓存、刷新失败和正常命中通知不触发这次核实，不产生网络请求或计时等待。
- 刷新确认读本身返回 Miss 或 Corrupt 时，继续记录无法读回的日志及其明确错误。取消仍向上传播。详情的实时服务器载荷与 SQL 交接另有契约，不套用上述列表规则。

依据 [P2 症状归因（归档索引）](../../history/archive.md#source-3eef8ab48f0f13e042d0392e1d7356a223ac31d4)及当前 observeCachedResource/observeGenres：refresh返回Success后仍要读取缓存；当前Miss映射NotFound、Corrupt映射Validation，不能用旧报告“二者均Validation”覆盖现状。Resource拒绝不可解释空终态，但不是单靠 `value == null && lastLoadedAt == null` 就应画Loading，失败须独立判断。

两条观察路径先记 `refresh.status=success`，随后才读回并设置Resource；因此该日志或查看器“缓存已刷新”不证明读回Hit、页面成功或之后不会StorageFailure。刷新调用的异常catch不覆盖后续回读与所有日志发送异常，不能把`.12`补终态扩大为任意故障均有且仅有一条终态。此处为静态边界，未注入新故障或修改实现。

## Date 采集与同步交付不是同一件事

依据 [P5a（归档索引）](../../history/archive.md#source-24b5b69f0ea17ccd08f4903e1f78f9093ba70975)、[P5c（归档索引）](../../history/archive.md#source-8b5e06948722052cae489575128f71ed07814c99)、[P5e（归档索引）](../../history/archive.md#source-ce971227afb4ea515bf6fe3e35e1b95fae2ec68b)、[P5f（归档索引）](../../history/archive.md#source-dab5645675e21973da3635f76f90a5bf48132d37)，2026-10-03 按 `4896f30a` 核对 HTTP 执行器和成员取数/提交：普通 send 不采集 Date，显式 sendWithServerDate 才读取本次响应。非2xx即使带 Date仍是失败；2xx也须解析载荷成功，Date 缺失/不可解析在 HTTP 包装层可表现为 null，成员同步层再显式拒绝，不补客户端时钟或额外探针。

每一页成功载荷、分页完整性、必要补取和事务提交是不同检查点。当前合法空页必须不早于已知 TotalRecordCount；失败响应直接保留域错误分类，缺 Date/提前空页是 ResponseFailure。水位随本次成员提交而写，不因观察到任意 Date 提前推进；它现在只作就绪标记，不恢复 P5e 的双轴增量和空类型增量构造器。历史“一次查询一个响应”不能代替当前两清单分页的最早 Date 规则，具体聚合和提交守卫见[存储专题](local-membership.md)。

同名测试也有版本：`productionSessionHookKeepsOldSnapshotDuringAsyncProjectionWindow` 在 P5f 验证旧 Browse 窗口读与提交后新读取切投影；当前 Browse 恒读快照，阻塞点已改在 watchHistory，同步前后均断言旧 Browse 内容不被污染，预热改为另一 genreId 的 Browse 快照。它使用新的 first()/一次性读取，不是同一个长期 collector 的跨源切换验证；Favorites/WatchHistory 就绪重选另由既有专项承担。

## 身份、并发与缓存材料

- 缓存身份为 CacheIdentity(serverId,userId,kind,cacheKey)，完整查询参数进入 cacheKey；key/version、清理边界、日志归属保持一致。一次回源捕获同一 SessionSnapshot，session、key、写入 CacheScope 不各自重读拼接。
- DefaultMiss、StaleRevalidate、ForceRefresh 进入同一协调器；ForceRefresh 只取代非 ForceRefresh producer，已有前台 ForceRefresh 会合流，不是每次点击必增 generation。取消共享 Deferred 用于唤醒 waiter，不等于已经取消底层 HTTP producer；提交正确性依赖 guard，不依赖网络响应取消。
- 同一 identity 的 generation 检查与 commit callback 在该 identity Mutex 内；registry Mutex 用于状态查找/移除，网络和 resolver 在协调锁外。不同 identity 网络可并发，但仓储写互斥及 Desktop driver 写串行仍存在，不能从身份并行推导 SQL 可并行写。
- producer 取消后活动 waiter 可重新竞争，由一个接任；waiter 自身取消原样传播，所有调用取消不凭空重启。已提交写入不会因之后 scope 取消而回滚。清理/新调用竞争的完整原子性仍须专项验证，见下方边界，不把旧“原子移除陈旧登记”摘要当证明。
- 媒体材料按当前 contribution/聚合根 ownership 合并，不能把稀疏 endpoint 返回的 null 直接覆盖更完整资料。新增 endpoint 核对 Fields、来源退休和非破坏性合并。
- 完整快照遇到非法 enum/JSON/image kind/用户态编码应明确失败，不默认 false/Primary、不丢坏项后返回部分成功。合法缺省字段与损坏分开。
- 图片顺序保真是待核实要求，不是已完成保证：当前 `CachedMediaImage` 无 position 列，主键为 `(server_id,user_id,owner_kind,owner_id,source_key,kind)`，读取也无 ORDER BY。不能据旧任务的 round-trip/已通过声明认定同 kind 多图及输入顺序已保留；版本闸变化仍须同步检查读命中与 GC 根。
- CacheOnly 始终零网络，即使该 endpoint 没有缓存，也返回明确 NotFound，而不是偷偷联网。
- Default、ForceRefresh、CacheOnly 意图必须贯穿聚合用例与嵌套读取，不用隐式默认参数漏传。具体页面的长期 Resource 与本地状态读写以当前响应式契约为准。
- 普通 metadata 快照沿用既有 TTL/SWR 策略；用户态由本地权威与 pending overlay 表达，不能把历史 endpoint 特例外推成所有新路径的硬编码 TTL。
- 用户写的入队/本地覆盖/同步不能退回“只标缓存 stale”的旧模式。不要泛化 invalidation 为“不删除快照”：`SqlCacheLifecycle.invalidateServer/invalidateUser/clearAll` 会在事务内删除对应缓存材料；它与写意图、在途登记失效是不同职责，清除与代际规则见本地存储专题。

### 提交权与版本退休的限定

依据 [ADR-0060](../../adr/0060-cache-inflight-session-identity.md)与两份 [并发报告](../../fix-reports/stage-8-cache-inflight-session-identity.md)、[优化报告](../../fix-reports/stage-8-cache-system-optimization.md)，在 `9c07e4d7` 核对协调器全文、六个协调器测试及仓储对应方法，仅作静态裁定：

- fingerprint 包含 sessionId、userId、token、serverUrl、authState，只用于比较，不写入日志。commitRefresh 在 identity guard 内重读 fingerprint，失配拒绝；仓储把拒绝转换为显式失败，而泛型协调器自身只向 producer 提供 Boolean guard，不会强制把任意 T 改写为 DomainResult.Failure。
- logout/deleteServer 的生产装配调用 invalidateServer 撤销在途提交权；logout 保留磁盘缓存，delete 另走 SQL 清除及队列专属删除。SqlCacheLifecycle 用户清除和协调器 invalidateServer 是不同 API，不声称每条 user/global 清除自动调用同一个网络取消机制。
- 保留两处未验交错：registry 移除前的 participants/current 判定和实际移除分属两次锁区间，第二次仅核对 state 身份；新参与者可能在间隙加入。commitRefresh 的 fingerprint 检查在等待仓储写锁之前，不能据一次检查宣称任意并发会话变更与 SQL 写入完全原子。这是静态风险边界，未构造运行复现，也不在迁移中修改锁或会话逻辑。
- endpoint family 由 key 去掉第二段版本标记、保留其余查询维度得到；退休 SQL 匹配同 server/user/family 且 key != 当前 key，并非数值比较“版本较小”。写入事务中撤销对应旧快照与来源、重投影并清理引用；媒体路径结合详情/成员/队列保护。不同版本键本身属于不同 in-flight identity，不能据此声称跨版本网络响应也按同一 generation 排序。
- 缓存刷新事件及其 userId=null 兼容分支属于历史机制，已由 Resource/SQL 订阅取代；动作总线仍非阻塞，但不是持久一致性通道。旧 275/278 项测试、无基线时的迁移任务通过和后续测试报告，均不替代当前业务验收。

### 协调器收尾不可被取消打断

依据[数据写回与缓存一致性修复记录（归档索引）](../../history/archive.md#source-ba96d1082f6a8d6d3a1de94db41bec7a0535ca19)第 4 项（2026-11-04，未提交）：生产者失败或取消后的收尾（清 `current`、完成 `entry.result`）与参与计数归还都在 `withContext(NonCancellable)` 内取 identity 锁。此前已取消的协程在锁有竞争时 `withLock` 直接抛取消，跳过 `result.cancel`，加入者永久停在 `await`，参与计数也不归还。代价是取消方在锁被占用时要等持锁方放锁后才退出；持锁区间仍只有登记、generation 检查与提交，不新增超时。上一条所列的两次锁区间交错未改。

## 退避恢复不等于放宽桶顺序

依据 [P5o .5b（归档索引）](../../history/archive.md#source-5194b7b11742cf7b9e8dae3faed4fc6625d238f2)、[ADR-0069 §4.8.5](../../history/legacy/adr/0069-list-membership-local-derivation.md)，在 `55913c1e` 核对同步器start与rescheduleDeferredRetries：启动恢复之后读取未来next_attempt_at时刻，去重后按剩余时长重排内存唤醒；已到期由启动唤醒处理，唤醒到期仍受网络和认证门控。该去重只针对这次恢复集合，不保证整个运行期同一时刻永远只有一个调度协程。drainOnce没有消费循环，不承担启动重排。

P5n曾建议Semaphore=1，P5o后续明确不实施；不能把被否决建议或30s历史样本当作现行并发/等待上限。Retry停桶与未来桶头阻挡后继是既有顺序规则，不通过跳过桶头“修复饥饿”。P5p另加的提交失败保留InFlight、下次事件恢复重发是不同机制；不把它追溯记入P5o或扩称启动的所有异常已受保护。

## 切换存储线程后的取消与通知

依据 [DB.1b（归档索引）](../../history/archive.md#source-945d6e339810991398b8d2adfca5c7337ee14f43)，在 `3c5a8541` 核对PendingOperationStore的enqueue、存储块与drainBucket，并沿用既有生产IO装配：suspend本身不换线程，队列先取writeMutex再进入storageContext，不通过调度先后代替业务顺序。drainBucket只把选取/标InFlight放在该块，可能联网的process仍在锁与存储块外。

enqueue的事务、提交后通知与onCommitted留在无挂起的同步存储块内；取消若发生在开始之前可无写入，已提交但返回调度遇取消时，调用方仍可能收到CancellationException而数据及必要通知已完成。不能因取消返回就自动重放写入。onCommitted必须不挂起、不阻塞、不回调持有同一mutex的store；这种取消边界不保证任意logger/listener/callback抛错时仍能走完所有通知，也不是清除跨组件原子性的承诺。

会话钩子、删除服务器以及播放停止本地入队（`DataModule` 中 `PlaybackStopSink.enqueue`）的不可取消本地段、进度/停止上报的至少一次投递边界仍按认证/播放专题各自契约，不扩大为所有网络操作都应 NonCancellable；自然完成等待服务端确认（`awaitStopConfirmation`）保持可取消，以便退出/手动切集立即打断等待（见[统一停止上报决定](../../adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md)）。本批不引入任意固定超时。

## 生产接线与验证

持久队列消费者必须在生产组合根 eager 创建或被生命周期明确启动；不能只在无人获取的懒 DI definition 里放 start()。除算法测试外，需要生产 module 生命周期断言，避免队列已写入却永远没有请求。

请求测试按当前执行路径验证：无重定向时 GET/POST/DELETE 失败不由 Emby 通用传输自动重放；307/308 保留方法/请求体，取消原样传播，确定性状态与序列化错误不伪装成功。不再要求为不存在的三次 GET 执行器编写恢复/耗尽测试。写队列、UI/分区或组件自己的测试按各自责任验证，不能混算尝试次数。在途测试覆盖 producer 取消与 waiter 接管、全部取消、清理/重建交错。

缓存测试覆盖完整内容、图片顺序、损坏字段、零网络 CacheOnly、server/user/query 隔离、刷新后读取、快照失效及当前 SQL 迁移。SQLDelight 用 Windows gradlew.bat 验证，具体方式见 [构建规范](../build.md)。

相关专题：[本地成员与存储](local-membership.md)、[渐进聚合](progressive-aggregation.md)、[UI 请求归属](../ui/request-ownership.md)。

## 2026-10-02 迁移校准：旧表述已取代

以下为 `a32e704f` 中被校准的原文，仅作反证保留，不是当前规则：

> `EmbyRequest.retryPolicy` 显式表达资格；GET 安全读取可用 TransientRead，POST/DELETE 默认 None，不能因 HTTP 写失败自动重放。
>
> 既有 TransientRead 仅对 IOException 和 HTTP 408/425/429/500/502/503/504 重试。既有预算为总计三次、间隔 2s/4s；这不是本迁移新增限制，也不隐含请求超时。
>
> 图像顺序沿用领域列表 position；版本闸变化同步检查读命中与 GC 根。
>
> 单纯 invalidation 不删除快照或主动发网络；用户写的入队/本地覆盖/同步不能退回“只标缓存 stale”的旧模式。
>
> 请求测试覆盖安全读恢复/耗尽、确定性失败、序列化、取消、POST/DELETE 不重放，延迟通过注入控制，不 sleep 真秒数。在途测试覆盖 producer 取消与 waiter 接管、全部取消、清理/重建交错。

校准依据：ADR-0068 §8 的已接受决定、[重构档案 §17.3 决策 17（归档索引）](../../history/archive.md#source-ab29bab775dfc9889c6be50e6129cde8362aeb5f)及当前 Emby/SQL/SqlCacheLifecycle 源码。旧 spec 的“已完整落地”、任务 PRD/implement 的已勾选与请求矩阵继续保留原件；它们和后续核验有冲突，不据当前缺失反推历史从未实施。旧任务指名的网络治理 ADR-0047 与 fix report 尚无可确认的版本化目标，保留未决，不猜为现存同号 ADR。
