# 图片身份、显示与预热

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/image-loading"],"sources":["docs/adr/0030-stage-8-image-loading-animation-strategy.md","docs/adr/0045-cache-and-image-loading-identity-lifecycle.md","docs/fix-reports/stage-8-library-recommendation-hero-refactor.md","docs/fix-reports/stage-8-library-recommendation-page-restore.md","docs/research/image-loading-strategy-grilling.md","shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/image/AppImageRuntime.kt"]} -->

来源为 [图片策略 ADR](../../adr/0030-stage-8-image-loading-animation-strategy.md) v1.4/v1.8–v1.14、[缓存身份 ADR](../../adr/0045-cache-and-image-loading-identity-lifecycle.md) 和 [推荐 Hero 重构记录](../../fix-reports/stage-8-library-recommendation-hero-refactor.md)。本专题替代 Stage 8 §1.1 中旧图片策略摘要的当前规范职责，历史决策原文保留。源码核对基线 `58cac656`；本次未重跑业务测试。

## 身份与资源所有权

- 图片鉴权头由媒体源通过 `ImageRequestPolicy` 提供。已有请求头优先，缺少令牌时才按 URL 解析，解析取消原样传播。壳层不定义具体媒体源的请求头名称。同步命中 Coil 内存缓存时，`AsyncMediaImage` 可直接绘制，未进入拦截链的请求不会产生 `ImageLoadLoggingInterceptor` 记录。

- Coil 是唯一位图缓存权威，不新建强持有全页位图的 Map，或以“已加载 URL”表代替真实缓存判断。页面终态ledger只记录本轮调度，不证明缓存仍驻留。
- AppShell 的图片 HttpClient、DiskCache 与 ImageLoader 由同一个应用组合生命周期 owner 持有，在后台 dispatcher 构造一次。未就绪时只组合现有 Splash，不向消费者提供 null loader；侧栏偏好、活动服务器读取与既有最短 Splash 计时同期进行，导航还须等待 runtime ready。初始化失败显式传播；owner 释放、构造取消后的晚到结果以及中途构造失败均释放已获得资源。Coil shutdown 不关闭外部注入的磁盘缓存和 Ktor client，二者由 runtime 在 loader 后关闭。
- Coil 3.5 的 DiskLruCache 构造时不读 journal，第一次 get/edit/size 才在缓存唯一的锁内解析。runtime 在构造期读一次 `diskCache.size`，让解析落在 owner 的后台构造段、开屏期间，而不是 Library 首批图片同时等锁的时候。这次预读失败不属于上一条的初始化失败：只记一条 `AppImageRuntime` Warning，runtime 照常就绪；DiskLruCache 只在解析成功后才标记已初始化，首次真实访问会重试并经 Coil 原有错误路径报告，与预读前一致。见[启动卡顿第一批修复（归档索引）](../../history/archive.md#source-2f410f0958ac00c8b41ffad417ae8c517cb176dc)。
- 首次启动读取、最短 Splash 计时和导航完成状态属于同一 nav 生命周期。runtime 更换不重读启动输入或重发导航；初次导航尚未完成时复用已读取结果并改为等待新 owner。Coil 单例由 App 的 UI 组合线程显式注册实际 loader（`setUnsafe` 替换已取用实例），和 LocalImageLoader 保持一致；释放注册只移除自身，过期 dispose 不清除新注册，放弃的组合恢复仍存活的前一注册，最后一个注册释放时 reset。注册不承担资源关闭，runtime owner 仍完整释放资源。
- 受保护图片使用 `ImageRequestIdentity` 派生 memory/disk/failure key，区分 server/user、请求变体与 loader 身份；不能因 token 位于 header 就只按 URL 共用缓存与失败计数。日志不能泄漏凭证。
- `ServerTokenResolver` 每次未被上层身份缓存复用的请求仍读取最新服务器元数据和所选token；JSON解码与URL归属选择在CPU调度器执行，请求URL与各owner各归一一次，最长归一化前缀相同保留首条记录。保留server/user隔离、原baseUrl、错误及取消传播，不以跨调用鉴权缓存换取启动性能。
- 同一个 `ImageSourceResolutionCache`、`identityRevision` 与 URL 的并发未命中共享一次在途 resolver 入口；可见图片与显式预热沿用同一 `resolveImageSource` helper。成功 Ready 仍可供同步首帧查询，公开 `publicContentKey` 直接就绪；Unavailable 不进入成功缓存，后续请求重新解析。缓存、等待者登记和源结果收尾均限定在同一 Compose UI dispatcher；resolver 内部可切后台，但返回后须回到该 dispatcher 操作缓存。
- `AsyncMediaImage` 的来源解析状态按 `url`、`publicContentKey`、`identityRevision`、`ImageSourceResolutionCache` 四个输入 `remember`：任一原位变化即换一份新状态，以同步可得的初值（公开内容或缓存命中）起步，否则回到占位并重新解析。不能写成 `produceState(initial, keys) { if (value != null) return }`——它的状态对象只在首次组合时创建，key 只重启生产协程，首次 Ready 后换 url（明暗 Logo）或换用户（revision）时协程看到旧值即返回，请求继续打向旧来源（2026-11-04 修复，`AsyncMediaImageInputChangeTest`）。
- 每个在途解析由独立操作 Job 及当前等待者共同持有，一方取消不影响其他等待者，最后一方离开清除条目并取消未完成源。所有等待者在源调度前已取消时不进入 resolver，源完成（含尚未调度即取消）会结束操作 Job。revision 变更清空旧成功值、摘除并取消旧源；晚到旧源即使不配合取消，也不能回写或删除替代源。此共享只覆盖来源身份解析，不改变 Coil 缓存、请求/重试/动画或预热调度。
- 约束卡片消费 `MediaImage.url` 的服务端缩略图，Hero/全幅背景消费 `fullSizeUrl` 原图。请求均按 `Size.ORIGINAL` 解码既定资源，再以 `FilterQuality.Medium` 绘制缩小；不能把小卡片统一改为下载原始大图。
- 图片质量 High/Medium/Low 对应既有 2×/1.5×/1× 显示框档位，默认 Medium；数据源通过 `ImageSizeTierProvider` 读取，不依赖 data 实现。切档的 SQL/图片内存失效与磁盘 LRU 策略沿用既有实现，不新增总缓存清空。
- 图片/媒体生命周期的 scope 清理与 contribution 所有权见 [请求与缓存](../data/request-cache-lifecycle.md)；不要从旧阶段快照恢复共享整行覆盖或 URL-only key。

## SQL 图片集合的来源边界

依据 [ADR-0061](../../adr/0061-cache-media-aggregate-ownership.md)，在 `d6a16d29` 核对 CachedMediaImage、writeCachedItems 与 CachedMediaSummary。以下是 URL 元数据集合的所有权，不是 Coil 位图缓存或请求身份的替代规则：

- SQL 图片身份含 server/user/owner_kind/owner_id/source_key/kind，Media、Library、Genre 的同名 ID 分开；source_key 是完整查询身份，不是静态优先级。普通来源替换自身 owner/source 的集合，不删除别人的贡献。
- WatchHistory 非空图片替换自身条目贡献，稀疏空图片保留自身旧贡献；条目退出快照时还须遵守当前详情/本机成员保护。旧“WatchHistory 永不写图片”已被真机反证取代，不能恢复。
- 精确 query 读取与 cachedSummary 不同：前者取该 source；摘要按 owner 将图片分组，优先有图片的非 WatchHistory 来源，没有普通候选才允许 WatchHistory。候选整组按最大 cached_at_epoch_ms、再按 source_key 选择，不跨来源逐 kind 拼接，也不使用媒体资料的 commit_id 逐字段投影算法。
- ADR 所说“不参与 canonical 图片优先级”不能读成 WatchHistory 永远不进入摘要：当前没有普通候选时它确实是 fallback。CachedMediaImage 仍无 position 列，同 source/kind 只有一个主键槽，不能从“整组选择”证明同 kind 多图或输入顺序保真；既有差异见[请求与缓存](../data/request-cache-lifecycle.md)。

以上未作真实图片网络/视觉验收，保留优化报告中的旧失败与修正，不由源码核对关闭设备验证。

## 可见渲染与动画

- 先布局卡片和文字，再放行可见图片；同步内存命中先于 `loadImage` 门控直接显示。未命中时才以 `loadImage` 控制是否发请求。
- 当前承载为 `rememberAsyncImagePainter` + 原位状态分支 + `Image(painter)`，不再恢复 `SubcomposeAsyncImage`。loading/error 仍保留带原 modifier 的占位容器，避免失去尺寸。
- 通用 Standard 使用既有 crossfade；推荐轮播使用 `PendingWhenVisible`：可见首帧同步命中则直显，进入异步 loading 后的成功才过渡，无论最终来自网络、磁盘还是内存。旧 NetworkOnly 判定已废弃。
- Preload 不播放可见动画；加载失败不能标记 ready。可见链必须等待成功或既有重试真正终止才上报终态，不能把瞬时错误当作完成。
- 推荐页保留稳定媒体身份和原子提交原则，避免换调用位置重挂载与热缓存黑闪；后续 Hero 已用 Rest/Transition 的舞台角色取代旧 previous/current/next 三页槽，不能为复现早期修复重新创建已删除的旧组件。种子色取自视觉主导图，规则见 [主题规范](theme.md)。
- 卡片缩放时才使用 Offscreen 合成；常态 Auto。此规则不适用于为 alpha 蒙版所需的 Hero 渐变离屏层。

### 场景背景交接与Hero占位

2026-10-03在`f48c85a3`核对[背景交接报告](../../fix-reports/stage-8-scene-backdrop-handoff.md)、SettledImageSource及调用方：首次源直接生效，null/已交接相同URL不warm；新URL先warm，再等deferAdvance=false才赋settled。warm与页面过渡可并行，实际等待取决于完成及之后首次idle，不采用报告“加载耗时＋剩余动画时长”的固定相加。此组件只按URL重启effect，用rememberUpdatedState读最新warm/defer；不能由它单独保证同URL身份/loader/revision变化仍重新预热。

- warm正常返回包括失败，交接仍推进，表示允许目标显示真实无图，不是把失败记为ready。显示/预热同身份和Size.ORIGINAL有利于缓存复用，但清除、驱逐、身份变更或普通失败后再加载都可能增加显示请求，报告“请求总数不变/两端必有像素”仅在对应成功缓存条件成立。
- 背景调用方只消费registry.running，未使用route/registrationEpoch门控；本批不以主题协调器的空档修复证明背景也覆盖同帧空档。预热Executor对普通ErrorResult/Unavailable返回Failure，但代码没有包住所有resolver/eventSink/execute异常的通用catch；非取消抛出会中止该effect，不能把“正常失败可推进”推广为任意异常都推进。
- 五交接测试为Unit回调/门闩和模拟defer：失败例直接正常返回，非真实Executor Failure；取消例使用协作Deferred；同URL例给MutableState重复相等值，不证明再次发射/重组下的全部路径。静态URL guard/生命周期保持，不补新token、超时或重试。
- Hero透明只针对毛玻璃态Current/Outgoing角色（Rest舞台的静止图为Current），Incoming仍需不透明挡离场层；Details无翻页舞台，毛玻璃态无图/未就绪可透明。普通空态卡、小卡片、毛玻璃关闭时保留原设计，不能统一清除所有surfaceVariant底。背景取色/文字依据的是实际显示旧背景，不由warm成功自动改为新背景。

旧报告对一次交接的测试与用户真实跨服务器/全平台验收分开；角色和9处缩放条件继续沿既有决定。imageScale!=1f包含缩放恢复期间，Auto仍可能因alpha/RenderEffect需要离屏；不把“正常最多一张悬浮卡”写成全程序峰值恒1或所有移除离屏必定更快。

## 预热范围和调度

- 目标为当前可见优先，然后从视口向页末逐 Rail 预热当前 UI 实际会展示的全部图片，再回绕补齐；不是只准备单相邻 MediaRow。Category/WatchHistory 也在目标内。
- 页/Rail 持有工作，身份变化、离页及 owner 释放时取消对应未完成请求；已完成 Coil cache 写入不回滚。不新增跨页面全局 scheduler。
- Library的预热台账、可见报告与ready状态由独立可重启的 `LibraryWholePageWarmEffects` 读取；LibraryContent持有State容器供回调写入，不因每张图完成而重执行整页。作用域隔离保留原计划/effect keys、单位内并发、刷新和取消，不等于改变预热范围或增设限流。
- 保留未变化 identity 的成功状态，刷新只把新增/变化项纳入，移除项退出；手动刷新允许后台失败项再尝试。Coil LRU 淘汰允许磁盘重解码，不据此重复下载有效资源。
- CacheOnlyProbe 显式禁用网络；probe miss 是调度结果，不计可见失败、不伪装成功。speculative failure 不消耗 visible budget。
- **推荐 Hero 的后续局部修订**：Stage 8 v1.224 / Hero 重构记录将早期“全部 probe 完成后顺序网络”替换为背景优先队列：当前背景、当前 Logo、下页背景、下页 Logo、其余背景、其余 Logo；每槽 probe 后再按需 Standard，沿用 `RecommendationPreloadConcurrency=3` 的局部窗口。这是既有推荐组件规则，不是本迁移给所有 Rail 新设并发上限。

### 整页完成状态、历史内存研究与当前执行器

2026-10-03 在 `ba50f87f` 对照整页预热任务的12份材料、ADR-0030 v1.8/v1.9与当前 Library planner/调用方、ImagePreloadExecutor、请求构造和 App 缓存配置。旧研究中的 URL-only key、0×0 隐藏卡片层和开发机堆估算均有版本边界，不作为当前所有图片的运行结论。

- Rail 当前使用 page-local `LibraryWarmLedger`，成功与失败分开，二者共同表示本轮终态；成功不会被后到失败覆盖。可见未终态请求使 planner 暂停全部后台单元；否则从最后一个可见 Rail 锚点向下再回绕，调用方只执行第一个剩余单元，其内部请求并发。还须等推荐当前页背景/Logo终态和可见 Rail 已报告，推荐的终态也包含失败，不等于两张图成功就绪。
- 当前 Rail ledger key 是 `constrained:$url`，随 `identityRevision` 重置；真正请求另由 resolver 生成 scoped identity。不能把页面台账称为完整 server/user/loader 请求键，或由去重计划证明跨页面、任意身份变化都不重复网络。列表对齐保留未变key，`isRefreshing=true` 重开失败；effect依赖单元key、revision和全部单元签名，排序/内容改变也可能取消未完成后台请求，不保证旧在途工作无重启地被promotion。
- Rail后台走显式Executor的单次Standard请求，正常Success/Failure分别记账，不消耗可见失败预算，也不在调度器追加重试。可见图片仍等待自身既有重试终止才报告失败；Hero离屏SlotWarmer是另一条链，probe miss后转AsyncMediaImage Standard并等成功/最终失败释放窗口。不能把旧PRD“所有单图沿既有重试”一律描述成当前后台Executor行为，或把普通抛异常等同于正常Failure；Executor的异常边界见上节。
- 当前Rail不再挂0×0图片层，携带目标宽高给Executor；请求builder却统一明确`Size.ORIGINAL`，宽高仅为兼容参数，不按它们重新降采样。卡片下载服务端缩略图，Hero/Logo取fullSizeUrl；旧研究的“隐藏层尺寸未指定”问题不能原样指认当前实现，真实解码尺寸/峰值仍未现场测量。
- App当前共享loader的配置仍为平台上下文内存25%与磁盘512MiB；这些是既有缓存配置，不是可安全占满的页面预算。台账完成、成功缓存写入、当前仍驻留缓存是三个事实。内存驱逐允许磁盘重解码，两级驱逐/清除/身份改变允许再网络读取；失败终态不证明已缓存。旧开发机JBR估算7.96GiB与ARGB粗算表不代表所有用户设备，不在本批调整容量、加图片数量上限或恢复旧诊断实验。

八个planner测试覆盖合成请求的遍历/回绕、前台抢占、成功/失败分离、去重、终态及刷新对齐；它们不执行Coil、真实Rail组合或缓存驱逐。ADR v1.9的显式multi-owner/attach-detach-promotion及真实双平台覆盖仍开放，不由静态核对关闭。

### Hero翻页、推荐池与界面位置恢复

依据[Hero报告](../../fix-reports/stage-8-library-recommendation-hero-refactor.md)和[恢复报告](../../fix-reports/stage-8-library-recommendation-page-restore.md)，本基线定向核对Pager、推荐池和选定断言：

- Rest使用Current，Transition叠放Outgoing/Incoming；图片smoothstep与更快揭示边界、错峰内容分别计算。原“曲线即保证无穿帮”依赖Incoming不透明，后续已补占位底，毛玻璃角色细则沿上节。纯函数测试在101个离散进度点核对曲线/单调，不能称连续区间或任意冷加载视觉全部实测。
- 按钮用`pendingDelta`累加净步数并串行消费；Pointer圆点使用优先的绝对目标，清空旧步数、停止旧动画后入队。拖动接管和过半提交、吸附/回弹共享进度；提交核对所属`animTransition`。不能统称按钮、圆点、拖动全部latest-wins。items改变会重置在途动画并按提前保存mediaId重定位；本批未验证所有快速连点、自动/手动交错。
- 背景优先队列是当前bg/logo、下页bg/logo、远端bg后logo；排除已渲染页/终态slot后取既有三槽窗口。Logo预热与渲染采用同一亮暗变体判据。局部终态表按items/索引/角色维护，不是Coil缓存目录或全页永久就绪证明；不把早期Logo优先PRD恢复为当前队列。
- 推荐已从Suggestions/Latest端点方案转为本地完整定稿池，显示出口过滤后沿既有`RecommendationMaxPages=10`；不足则真实空/不足，不补造条目。当前draft entry保存分区`sourceLibraryId`，推荐屏蔽按该键过滤，不沿报告早期“无归属仍保留”作为推荐池规则；继续观看归属仍按其独立契约。无观看记录时确定性洗牌依赖候选输入顺序及ID，不能把“同一集合”外推为任意排列结果相同；新增数据发射等重建时点不由旧“每次真加载只生成一次”概括。当前信息行是评分→年份→类型→流派→分级，已不同于重构首版年份优先。
- 外层页码、mediaId和背景主导索引用`rememberSaveable`保存界面位置，Pager内部动画/加载台账仍重置；列表变化命中mediaId则跟随新索引，未命中回首页。保存值不是跨服务器永久媒体身份或进程恢复已验收保证。现有Desktop恢复例使用SaveableStateProvider开关、无图三项、Pointer点击第2页，断言回调与真实条目；未组合整个App/NavDisplay、不验图片首帧或Android进程重建。CMP桌面`StateRestorationTester`未实现的旧观察保留为当时工具边界。

旧28/28、后续“仍应通过/待重建”、历史恢复红绿与当前测试源码分别记录；本次只跑文档工具，不补写Gradle或运行验收。推荐十页、离屏三槽、420ms和退化吸附至少1ms都是既有局部参数，未新增或调整；报告关于tween必须正时长的理由未在本批独立核验外部库，断言仅证明项目函数返回值。

## 错误与参数依据

图片自动重试沿用 `ImageRetrySpec` 委托的 `RetrySpec`；与 HTTP GET 重试不是同一预算，不能直接相加或共用生命周期。失败显式展示，占位不伪装成功；卸载取消重试，成功清失败记录，重挂载遵守既有重试准入。

旧 ADR 记录的 2s 初始退避、指数增长、30s 封顶、三次预算及 300ms 过渡是既有策略，不在本迁移新增或调整；准确触发边界以同一常量和其测试维护，不把文字“三次”扩展为另一次隐式尝试。横向窗口预取的旧 `maxPerSide=3` 也不是页面总图片数上限。

## 图片决策树的演化与适用边界

2026-10-03在`8ef52424`全文审定[2026-06-29决策树](../../research/image-loading-strategy-grilling.md)177行。Q1/Q2的“加载过URL”记录优先已在同文件Q16–Q25撤回：Coil为唯一位图权威，B+自管Map/LoadedImageRegistry/动态分档不恢复；磁盘文件存在不等于已解码位图驻留。Q22实现期修正把同步命中放在loadImage门控之前的职责继续有效，当前使用cached.image.asPainter而非旧命中分支AsyncImagePainter；不能由历史“无闪烁”保证任意缓存驱逐/首帧。

- Q12/Q18的完整URL键、header token足以稳定隔离已被[缓存身份决定](../../adr/0045-cache-and-image-loading-identity-lifecycle.md)§5的scoped identity替代。Q18/Q26“每次重组实查”与当前remember查询的差异仍保留；Q19相同modifier/contentScale等呈现参数不构成跨用户身份证明。Q21/Q26的Subcompose承载被后续原位painter状态分支取代，Q16磁盘必动画不能覆盖推荐PendingWhenVisible规则。
- Q9/Q21/Q26“滚动重新可见、loadImage翻转或组件重挂载清放弃”已被ADR-0045的共享失败所有权取代。当前FailedImageRegistry挂载/卸载不reset，成功/显式retry/clearAll清对应状态；新身份使用独立键，不是清旧身份。AsyncMediaImage先查询同步命中，再loadImage门控，再检查Standard是否given-up，顺序不同于旧Q26先拒放弃；命中可清对应失败计数。重试在failureCount<3时才安排，单consumer连续失败路径为2s、4s后达第三次终态，30s是共享退避曲线封顶，不能把2/4/8/30s说成该路径已执行四次等待。没有新增预算或手动重试按钮，方法存在不证明每个页面有可达retry入口。
- Q5/Q11/Q13/Q23两侧各三项与alpha=0层不是当前所有页面的统一预热。Library整页使用ledger/显式Executor，Hero使用既有背景优先窗口；但RailImagePreloadLayers仍被聚合搜索、聚合收藏、聚合历史调用，并未全仓删除。该helper依visible/attempted索引、0dp alpha层，onSuccess和普通onError都记attempted，没有使用onTerminalError；因而不能将Library“最终失败才推进”或Q11“预加载完整参与重试”泛化至这些消费者。保留此调用差异，不顺手迁移页面。
- Q14纯索引函数、可见/attempted分离与Q24不强行统一不同交互模型的理由保留；初版推荐逐页链式已被后续Hero队列替代。source resolution Unavailable会调用错误/终态回调，不是Coil请求失败加同一预算。FailedImageRegistryTest的“第二consumer”例只读取同一对象，并没有真实mount/卸载composition；索引样本也不测Coil取消、缓存驱逐、真实网络或视觉。Q27旧Stage同步制度只供追溯，当前变更维护所属专题与必要ADR。

## 未验收与已知差异

- ADR v1.9 明示 multi-owner handle / attach-detach-promotion 与 Android/Desktop 全页遍历、无重复网络、磁盘复用仍缺完整验收；后来的 Hero 局部重构不能自动关闭全部 Rail 产品验收。
- 旧 ADR 写“每次重组实查缓存、不 remember”；当前 `AsyncMediaImage` 在 `remember(imageLoader, memoryCacheKey)` 中查询。此处是明确文档/实现差异，未在本次做运行回归或裁定改法；不能把旧描述当作当前实测结论，也不能为消除文档差异擅自改代码。
- 本专题描述已有契约及其已知差异，不声称所有成功路径、内存行为与真实网络都已通过现版本验证。

修改图片链时验证 scoped identity 隔离、热缓存首帧、pending 动画、probe 零网络、终态失败不阻塞、owner 取消、刷新身份保持、磁盘复用、缩略图/原图与局部质量设置；视觉/网络主张须补真实运行证据，不能仅以编译替代。
