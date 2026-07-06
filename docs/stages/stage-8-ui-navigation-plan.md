# Yanamix 阶段 8：Material3 UI 与导航体验重构开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md`、`docs/architecture/01-navigation-map.md`、`docs/architecture/03-adaptive-ui.md`、ADR-0006、ADR-0007、ADR-0012 与 `docs/stage-follow-ups.md` 制定阶段 8 计划。

## 1. 阶段目标

阶段 8 的核心目标是把阶段 2 到阶段 6 形成的可运行界面升级成一套可长期维护的 Material3 设计系统和导航体验，同时为后续 TV 适配预埋低成本扩展点。

### 1.1 当前有效计划

<!-- v1.3: 明确 adaptive UI 调整/重构以现有导航契约为基线。 -->
Stage 8 当前有效计划是：在 `docs/architecture/01-navigation-map.md` 已定义的 route key、route 参数、顶层目的地和 ADR-0006 app-shell 自有导航状态边界之上，调整 / 重构 `shared/ui/adaptive` 的形态与输入策略、导航 shell 的响应式呈现，以及核心页面的 layout policy。换言之，本阶段优先重构“同一套导航在不同窗口、输入和形态下如何呈现”，而不是把 adaptive UI 重构解释为新增 route、改顶层目的地、替换导航状态模型或引入新的导航库。

如果后续为了 adaptive 体验确需改变导航契约，必须先更新 `docs/architecture/01-navigation-map.md`，并按影响范围判断是否需要 ADR；在文档完成前，不把该类变更混入普通 UI 重构任务。

<!-- v1.76: 媒体库横排图片加载按当前窗口可见顺序触发。 -->
<!-- v1.94: 媒体库顶部推荐页图片加载当前页优先，当前页主视觉图完成后按顺序预加载后续推荐页。 -->
<!-- v1.77: 搜索页新增范围选项、结果筛选/排序/展示样式和人物结果，见 ADR-0028。 -->
<!-- v1.78: 搜索页移除独立搜索按钮，输入框完成提交时触发搜索。 -->
<!-- v1.79: 搜索页背景图横版卡片和横幅卡片改为网格，并为剧集卡片显示总集数。 -->
<!-- v1.80: 搜索页媒体卡片、背景横版卡片和横幅卡片的主副标题移到卡片下方居中显示。 -->
<!-- v1.81: 搜索页空输入时展示服务器搜索建议文本气泡网格，见 ADR-0028 修订。 -->
<!-- v1.82: 修复 Emby 搜索建议原始数组响应导致搜索页进入失败。 -->
<!-- v1.83: 空 SearchHints 时改用服务器最近媒体标题作为未输入状态建议。 -->
<!-- v1.84: 空 SearchHints 的 Latest 回退显式请求 100 条预取批量，搜索建议改用懒网格按视口组合。 -->
<!-- v1.85: 搜索建议气泡改为紧凑流式布局，宽度随单行文本内容变化，气泡之间不留网格列空隙。 -->
<!-- v1.86: 搜索范围电影/剧集/演员改为靠左排列的高亮状态按钮，不使用勾选框或一行均分宽度。 -->
<!-- v1.87: 搜索建议气泡云每行居中排列，并用 spacingS 稍微拉开 x/y 间距。 -->
<!-- v1.88: 搜索筛选项改为服务器级读取，年份/标签/类型/分级点击后进入二级多选窗口并在行下方展示已选标签。 -->
<!-- v1.89: 修正搜索筛选项容器、年份年代筛选和 Emby 筛选项分页/映射。 -->
<!-- v1.90: 搜索筛选“类型”改为服务器全库 Genre，废弃 `/ItemTypes` 作为筛选类型来源。 -->
<!-- v1.93: 媒体库分类内容行和搜索结果按 PremiereDate 补开始年份，搜索结果显示年份跨度，Latest/Resume 不为该规则请求日期字段。 -->
<!-- v1.92: Series 缺少 EndDate 时显示至今，见 ADR-0029 修订。 -->
<!-- v1.91: 媒体库分类内容行媒体卡片副标题改为类型与年份范围，见 ADR-0029。 -->
媒体库 `Library` 页面在 Stage 8 追加媒体卡片副标题规则：除推荐轮播、媒体库分类卡片、继续观看卡片之外，媒体库分类内容行内列出的媒体卡片副标题统一显示为 `类型 · 年份`；跨年份内容在有开始年份与结束年份且二者不同时显示为 `类型 · 开始年份-结束年份`；Series 有开始年份但缺少结束年份时显示为 `类型 · 开始年份-至今`。类型名称和 `至今` 继续通过 `AppLanguageSettings.lockedDisplayLanguage` 对应的 `AppDisplayLanguage` 分支提供。Emby 数据源从 `BaseItemDto.ProductionYear ?: BaseItemDto.PremiereDate.year` 与 `BaseItemDto.EndDate.year` 映射开始/结束年份，列表缓存同步保存结束年份；Browse / Items 请求为该规则请求 `PremiereDate,EndDate`，推荐轮播 Latest 与继续观看 Resume 不为该规则请求年份或日期字段。该变更不新增 route、不改变顶层目的地、不改变媒体点击导航契约，不影响推荐轮播、媒体库分类卡片或继续观看卡片的展示；中变更记录见 ADR-0029。
搜索页在 Stage 8 追加搜索体验增强：搜索范围提供电影、剧集、演员三项，默认电影和剧集开启、演员关闭，至少保留一个范围开启；范围选项使用靠左排列的状态按钮，选中时高亮、未选中时不高亮，不使用勾选框，也不按三等分占满一整行。电影 / 剧集通过既有 Emby Items 搜索，演员通过 `/Persons` 返回独立人物结果并进入既有人物详情页。搜索输入区不放置独立搜索按钮，输入框通过键盘 Search / Done 完成提交时触发既有搜索动作。用户未输入搜索词时，搜索结果区域通过服务器搜索建议接口展示只含文本的不等大气泡网格；气泡使用流式布局，宽度只随单行文本内容变化，气泡之间使用 `spacingS` 在 x/y 方向稍微拉开，每行按居中对齐排布，不保留固定网格列空隙。Emby 当前优先使用 `/Search/Hints?SearchTerm=&UserId=...`，响应可为 `SearchHintResult.SearchHints[]` 对象包装或原始 `SearchHint[]` 数组；若该端点成功但返回空建议，则使用 `/Users/{UserId}/Items/Latest?IncludeItemTypes=Movie,Series&Limit=100` 的 Movie / Series 标题作为未输入状态建议文本，点击建议后填入搜索词并复用既有搜索结果请求。搜索结果支持客户端筛选类型、标签、年份、官方分级、收藏状态和播放状态，筛选项内容以服务器为单位读取：已废弃 / Superseded：Emby 使用 `/ItemTypes` 作为筛选“类型”来源。当前有效方案：筛选“类型”表示服务器全库媒体类型/Genre，Emby 使用 `/Genres` 按服务器读取并限定 `IncludeItemTypes=Movie,Series`；标签、年份和官方分级使用 `/Tags`、`/Years`、`/OfficialRatings`，同样携带 `IncludeItemTypes=Movie,Series` 并按 `TotalRecordCount` 分页拉取全部选项；年份只接受四位生产年份，忽略兼容响应中的非年份数值。搜索结果请求携带 `Fields=...,Genres,Tags,PremiereDate,EndDate`，以便客户端按 Genre 与标签过滤并显示年份跨度；媒体结果副标题显示类型、年份信息与官方分级，其中年份信息使用 `ProductionYear ?: PremiereDate.year` 和 `EndDate.year`，Series 缺少结束年份时显示 `开始年份-至今`。播放状态为固定枚举，收藏状态来自搜索结果媒体项 `UserData.IsFavorite`。筛选弹窗中类型、标签、年份、官方分级四行点击后打开二级多选窗口，完成选择后在同一筛选行容器内以文本标签展示已选项；年份二级窗口在年份列表上方按已存在年份归并展示年代选项，例如存在 1967 时展示 `1960s`。搜索结果支持相关性 / 标题 / 年份 / 播放状态排序，并支持列表、媒体库海报卡片、背景横版卡片、横幅长卡片四种展示样式。背景横版卡片和横幅长卡片都使用网格卡片布局，按 adaptive grid 最小单元宽度控制卡片大小和每行列数；媒体卡片、背景横版卡片和横幅长卡片的主副标题均不显示在卡片内，统一显示在卡片下方并居中；剧集搜索结果卡片右上角显示 Emby `ChildCount` 映射得到的总集数。展示样式通过 `SettingsStore` 持久化；搜索范围、筛选和排序不持久化。该变更不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界；中变更记录见 ADR-0028。
<!-- v1.75: 服务器未设置自定义图标时按类型显示应用内置默认图标，并修复图标选择网格重复 key。 -->
<!-- v1.74: 媒体库顶部推荐区域拖拽切换改为实时跟手。 -->
<!-- v1.73: 继续观看 episode 进入同一剧集详情页，并指定目标集用于播放按钮、进度和选轨。 -->
<!-- v1.72: 继续观看卡片改用详情页集横版卡片，剩余时长显示在右下角。 -->
<!-- v1.71: 媒体库分类行下方新增服务器继续观看行，见 ADR-0027。 -->
<!-- v1.70: 优化服务器卡片拖拽重排判定，减少抖动和大偏移需求。 -->
<!-- v1.69: 修复图标管理页同名图标 LazyGrid key 冲突。 -->
<!-- v1.68: 修复服务器卡片拖拽松手归位闪现，改为回归动画。 -->
<!-- v1.67: 增强服务器卡片长按进入拖拽态的提示动画。 -->
<!-- v1.66: 修复列表视图拖拽卡片移出已有卡片覆盖范围后不可见。 -->
<!-- v1.65: 服务器卡片拖拽态增加放大提示，并在拖拽过程中实时预览重排。 -->
<!-- v1.64: 服务器卡片在两种图标展示方式下支持长按拖拽排序，并持久化服务器顺序。 -->
<!-- v1.63: 服务器卡片图标展示方式菜单合并为单项切换，并持久化显示模式，见下文 v1.63 执行留痕。 -->
<!-- v1.62: 背景图标模式改为右下角贴边显示，见下文 v1.62 执行留痕。 -->
<!-- v1.61: 修复服务器选择图标后服务器管理页未刷新，并调整左侧图标垂直居中，见下文 v1.61 执行留痕。 -->
<!-- v1.60: 补充服务器卡片自定义图标展示方式切换，见下文 v1.60 执行留痕。 -->
<!-- v1.59: 调整图标管理卡片和标签条视觉，见下文 v1.59 执行留痕。 -->
<!-- v1.58: 修订图标管理标签页样式与缓存语义，见 ADR-0026 修订和下文 v1.58 执行留痕。 -->
<!-- v1.57: 校准图标管理页面交互与导入修复，见下文 v1.57 执行留痕。 -->
<!-- v1.56: 新增服务器图标管理 push 页面与本地图标包缓存能力，见 ADR-0026。 -->
服务器管理页在 Stage 8 追加图标管理能力：服务器管理页右上角可进入图标管理页管理图标包；服务器卡片选项可进入同一页面的选择模式，为目标服务器设置自定义图标。图标包通过来源 URL 导入/更新；已废弃 / Superseded：导入与更新时缓存包内所有图标到本地。当前有效方案：导入/更新只等待 JSON 元数据完成并立即展示卡片，图标图片按当前窗口可见顺序优先写入本地缓存；服务器保存图标包图标引用与当前本地缓存文件路径。该变更新增 `IconManagementRoute(mode)` push 页面，不改变顶层目的地集合，不接入 Stage 7 下载/离线体系。

<!-- v1.57: 校准图标管理页导入入口、搜索语义与 GitHub 文件页导入。 -->
图标管理页的图标包导入只通过页面右上角选项进入，不在搜索框旁放置独立导入按钮；搜索框只过滤当前选中图标包内的图标名称，不过滤图标包标签条。导入图标包链接支持常见 GitHub 文件页链接归一化为 raw 内容链接，并用仓储测试覆盖导入后落库与本地图标缓存。

<!-- v1.59: 调整图标管理展示视觉。 -->
图标管理页当前视觉要求：图标卡片为小型纵向卡片，图标统一放在正方形区域内渲染；非正方形图标保持原比例等比缩放，不裁剪；图标包标签条使用横向滚动的下划线式标签，选中项以主色文字和底部指示条表达。

<!-- v1.69: 修复图标卡片 key 身份。 -->
图标管理页图标网格的 LazyGrid item key 必须包含图标包身份，不能只使用图标名称；不同图标包允许存在同名图标，图标卡片 key 以图标包 id、图标名和远程图片 URL 组成，避免导入或切换到同名图标时触发 Compose duplicate key 崩溃。该修复只影响 UI 列表 item 身份，不改变图标包导入、缓存、选择、服务器自定义图标持久化格式或导航契约。

<!-- v1.75: 服务器默认图标与图标网格重复项 key。 -->
服务器管理页服务器未设置自定义图标时，按 `ServerType` 显示应用内置默认图标；当前只提供 Emby 默认图标。默认图标不属于导入图标包、不写入图标包缓存，也不填充 `ServerProfile.customIcon`，仅作为服务器卡片 UI 派生展示；用户设置自定义图标后仍优先显示自定义图标。图标管理页图标网格 key 在 v1.69 的 pack id / name / remote URL 基础上，还必须能区分同一图标包中完全重复的图标项；当图标包元数据没有更强唯一身份时，可把当前可见图标列表位置纳入 LazyGrid UI key，但不得改变图标包元数据或服务器自定义图标持久化格式。

<!-- v1.76: 媒体库图片加载顺序。 -->
媒体库页面横向媒体行、继续观看行和媒体库分类行的图片加载按当前窗口可见项顺序触发，行为与图标管理页按 LazyGrid 可见项优先缓存一致：先布局卡片和文字，再根据 `LazyListState.layoutInfo.visibleItemsInfo` 将当前可见卡片加入图片加载队列；窗口宽度变化、横向滚动或可见项集合变化时，新进入可见区域的图片按当前可见顺序继续加入。该变更只调整 `feature:library` 图片请求触发时机，不新增用户可见文本，不改变媒体数据来源、媒体点击导航契约或图片缓存契约。

<!-- v1.94: 媒体库顶部推荐页图片加载顺序。 -->
媒体库顶部推荐区域的图片加载以当前显示页为第一优先级：初始只放开当前推荐页图片请求；当前页主视觉图加载成功后，再按推荐列表顺序逐页放开后续推荐页预加载。拖拽过程中相邻页只有在已被顺序放开后才加载图片，否则先显示既有文字与渐变内容，避免相邻拖拽层抢占当前页图片请求。该变更只调整 `feature:library` 推荐区域图片请求触发时机，不新增用户可见文本，不改变推荐数据来源、媒体点击导航契约或图片缓存契约。

<!-- v1.95: 图片加载与动画策略（统一动画 / 窗口外预加载 / 推荐页专属 / 失败退避）。 -->
Stage 8 统一图片加载体验，作为 v1.76 媒体库图片可见顺序加载与 v1.94 推荐页当前页优先预加载的延续升级，中变更记录见 ADR-0030，grilling 决策树见 `docs/research/image-loading-strategy-grilling.md`。当前有效方案：

- **通用页面策略**：某页面应用生命周期内首次可见性窗口内的图片加载完成时播 crossfade（Coil 原生 crossfade，300ms，集中常量 `ImageTransitionSpec`）；可见窗口内图片加载尝试结束（成功或失败）后预取视口外两侧各最多 3 项（`railPreloadIndexes`，依据「覆盖 2 次滚动步进」），纵向 LazyColumn 同策略预取紧邻视口外的下一个 rail；视口内新可见项需加载时卸载预加载层做优先级抢占，视口内完成后再恢复挂载；`loadImage` 沿用现有「追加不回退」语义（一旦 true 不翻回 false，避免来回滑动时色块↔位图硬切闪烁），视口外合成开销靠 LazyList 回收处理；窗口外预加载用隐形 `AsyncMediaImage` 层（alpha=0，仿 `RecommendationImagePreloadLayers`），复用 `AsyncMediaImage` 全套策略、自身不播动画。
- **推荐页专属策略**：「推荐页」仅指 `RecommendationPager` 轮播组件，`LibraryContent` 中其余 rail 走通用策略；加载顺序为当前页优先 → 当前页主视觉图加载尝试结束后逐页链式预取后续页（`recommendationNextImageLoadIndex`），预加载资源集合 = primary backdrop + logo 不扩展；动画判定复用通用规则（查 Coil 内存缓存）不另起一套；翻页到尚未预加载完成的页 = 立即最高优先级抢占 + 播 crossfade。
- **动画判定（方案 C）**：Coil 内存缓存为唯一位图权威（保留现有 25% 上限，不另建自管位图缓存，撤回 B+ 自管 Map 与动态分档上限）。`AsyncMediaImage` 渲染前每次重组实查 `imageLoader.memoryCache.get(url)`：命中 → `AsyncImagePainter` + `Image(painter)` 直接渲染，绕过 `SubcomposeAsyncImage` 的 loading 子组合、无闪烁、无动画（消除子组合切换这层反复进加载态来源），**命中无视 `loadImage`**（位图已在内存，渲染不发请求无开销，避免纵向快速滚动时 LazyColumn 回收 rail 后重组首帧 `loadImage` 暂为 false 先显占位色块造成的 1 帧闪烁）；未命中（首次或磁盘解码）→ `SubcomposeAsyncImage` + crossfade + 退避重试，此分支才受 `loadImage` 约束（阻止发起新加载）。分支切换不套 `AnimatedContent`，靠未命中分支自身 crossfade 完成淡入后切到命中分支渲染同一张位图、视觉无变化。registry key = 完整 URL（token 经 `X-Emby-Token` header 注入，URL 天然稳定）。
- **失败处理**：失败不伪造成功、不写入「已加载」记录；`AsyncMediaImage` 新增 `onError: () -> Unit = {}`，`onSuccess`/`onError` 都推进预加载链（失败不阻塞）；进程级 `FailedImageRegistry`（`{url: failureCount}`，经 `LocalFailedImageRegistry` CompositionLocal 在 `YanamixApp` 顶层 provide，不设上限）记录失败计数，退避参数集中常量 `ImageRetrySpec`：初始 2s × 2 指数、上限 30s、最多 3 次（依据「覆盖瞬时网络抖动，3 次后判持续性故障停止以免无效占用带宽」），仅在该 URL 可见或处于预加载队列时运行、组件卸载即取消，3 次后标记放弃停止自动重试、组件重新挂载（= 重新可见）时清放弃标记重新尝试，加载成功后移除失败计数条目；错误占位沿用现有 `placeholderLabel`、不新增错误图标、不加手动重试按钮。
- **数据结构改造**：保留 `appendVisibleImageLoadKeys` 现有纯函数与测试，新增 `railPreloadIndexes` / `isRailContentLoaded` 等纯函数各配单元测试；`imageLoadKeys`（允许加载）与 `attemptedKeys`（已尝试结束）分离；推荐轮播 `primaryImageLoadedIndexes` 对齐为「已尝试结束」并接入 `onError`；`AsyncMediaImage` 内聚动画/退避/失败追踪，调用方只传 `url` + `loadImage` + `onSuccess`/`onError`。

该变更不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界、不改变媒体数据来源或导航契约；新增限制类参数（退避 2/4/8/30s、3 次重试、预取 `maxPerSide=3`、动画 300ms）均做成集中常量并注释依据、不暴露为用户设置、不改变正常成功路径。已废弃 / Superseded：方案 B+（自管位图 Map 强引用 + 绕过子组合，与 Coil 内存缓存功能重叠、内存冗余）；`LoadedImageRegistry`（方案 C 后动画判定查 Coil 内存缓存、无实际职能）；动态分档位图上限（随 B+ 撤回，沿用 Coil 25%）。

<!-- v1.60: 补充服务器卡片图标展示方式。 -->
服务器管理页右上角选项提供服务器卡片自定义图标展示方式切换：左侧图标模式直接在服务器卡片左侧显示已配置图标；已废弃 / Superseded：背景图标模式将已配置图标放在卡片左下角。当前有效方案：背景图标模式将已配置图标按低透明度、提亮处理后放在卡片右下角，图标区域贴住卡片右边缘和下边缘并裁切为水印式图形。右上角菜单只显示一个与当前模式相反的切换选项：当前为左侧图标时显示切换为背景图标，当前为背景图标时显示切换为左侧图标；切换后的显示模式通过既有 `SettingsStore` 保存，下一次应用启动继续使用用户上次选择。该切换只影响服务器管理页卡片视觉，不改变服务器自定义图标保存格式、图标包缓存语义或导航契约。

<!-- v1.61: 修复服务器图标选择后的列表刷新与左侧图标对齐。 -->
服务器卡片从图标管理页选择图标成功后，app-shell 必须刷新长期持有的 `ServerManagementStateHolder` 再返回服务器管理页，确保服务器列表读取到刚写入的 `ServerProfile.customIcon`；左侧图标模式下图标按服务器卡片 y 轴居中显示。

<!-- v1.62: 调整背景图标位置。 -->
服务器卡片背景图标模式下，水印图标显示在卡片右下角，图标区域穿过 `YanamixCard` 内容内边距并紧贴卡片右边缘和下边缘，不在边缘处保留空隙。

<!-- v1.64: 补充服务器卡片长按拖拽排序。 -->
服务器管理页服务器卡片在左侧图标模式和背景图标模式下均支持长按拖拽调整顺序；列表布局和网格布局共享同一服务器顺序，拖拽完成后的顺序写回服务器列表持久化存储，下一次应用启动或重新读取服务器列表时继续使用用户调整后的顺序。该交互只改变服务器列表排序，不改变 `ServerProfile` 字段、服务器自定义图标保存格式、图标包缓存语义或导航契约。

<!-- v1.65: 补充拖拽态视觉反馈与实时预览重排。 -->
服务器卡片进入长按拖拽态后应略微放大，作为进入拖拽状态的视觉提示；已废弃 / Superseded：拖拽过程中卡片跨过最近目标卡片中心时，列表 / 网格立即在本地预览新的卡片顺序并让其他卡片实时让位。当前有效方案见 v1.70。拖拽松手后只提交最终顺序并执行一次持久化写入，避免拖动过程中反复写设置存储。该变更只调整服务器管理页拖拽视觉和拖拽中本地预览排序，不改变服务器顺序持久化契约。

<!-- v1.66: 修复列表拖拽可见范围。 -->
列表视图的拖拽承载区域必须填满服务器管理页剩余内容区域，避免服务器数量较少时 `LazyColumn` 只包住已有卡片高度，导致拖拽卡片移动到当前页面空白区域后被列表自身边界裁剪不可见。该修复只调整列表视图容器尺寸，不改变排序提交时机、服务器顺序持久化契约或网格视图行为。

<!-- v1.67: 增强拖拽进入态提示动画。 -->
服务器卡片长按进入拖拽态时的放大提示需要比 v1.65 更明显：进入拖拽态后使用更高的卡片缩放幅度，并通过缩放动画表达已进入拖拽状态；拖拽过程中的实时预览排序、拖拽结束提交一次最终顺序、服务器顺序持久化契约和两种图标展示方式保持不变。

<!-- v1.68: 修复拖拽松手归位闪现。 -->
服务器卡片拖拽松手后不应瞬间清除拖拽位移导致卡片闪现归位，而应从松手位置通过位移动画回到最终卡片槽位；拖拽过程中仍必须即时跟随指针并实时预览重排，拖拽结束仍只提交一次最终顺序，服务器顺序持久化契约和图标展示方式保持不变。

<!-- v1.70: 优化拖拽重排判定。 -->
服务器卡片拖拽开始时记录当前可见卡片槽位快照；拖拽过程中用稳定槽位快照计算拖拽中心最近的目标槽位，并从拖拽开始时的原始服务器顺序重新生成预览顺序。列表模式下只按纵向距离选择最近槽位，网格模式下按二维距离选择最近槽位。这样拖拽越过相邻槽位中点即可触发位移，并避免其他卡片 `animateItem()` 过程中移动的 bounds 反过来导致预览顺序来回抖动。该变更只影响拖拽过程中的本地预览重排，不改变拖拽结束只提交一次最终顺序、不改变 `ServerRepository.reorderServers(serverIds)` 持久化契约、不改变服务器 profile 字段或导航契约。

<!-- v1.71: 媒体库继续观看行。 -->
媒体库页在媒体库分类展示行下方、各媒体库内容行上方新增继续观看行；数据通过 `MediaRepository.watchHistory(MediaQuery)` 从服务器读取，Emby 实现使用 `GET /Users/{UserId}/Items/Resume`。继续观看卡片使用与媒体详情页“集”一致的横版缩略图卡片形态，横图底部显示观看进度条，剩余时长显示在横图右下角。Episode 条目主标题显示剧名，副标题显示 `S01 · E02 集名称`；Movie 条目主标题直接显示电影名。该变更不新增 route、不改变顶层目的地、不改变 `onMediaClick(media.ref)` 路由行为，不接入 Stage 7 离线缓存；中变更记录见 ADR-0027。

<!-- v1.73: 继续观看详情入口目标集。 -->
继续观看 episode 卡片进入与普通剧集媒体卡片相同的 Details 页面：使用 `seriesRef` 作为 `DetailsRoute.mediaRef`，并通过可选 `DetailsRoute.playbackTargetRef` 传入被点击的 episode ref。详情页优先用该目标集决定默认季、播放按钮文案/进度和轨道预览；详情页选轨写入当前播放目标 ref，保证点播放时读取的是该集内容。继续观看 movie 卡片仍直接进入 movie 详情。该变更不新增页面、不改变顶层目的地、不改变 Player 路由语义；中变更记录见 ADR-0027 与 ADR-0023 修订。

<!-- v1.74: 推荐区域拖拽跟手。 -->
媒体库顶部推荐区域拖拽切换必须在拖拽过程中实时移动当前页和相邻页，不再只在松手超过阈值后触发 `AnimatedContent` 切页动画。拖拽跨过整页宽度时当前推荐索引实时推进，并保留余下拖拽位移继续跟随指针；松手后沿用既有 60dp 切页阈值决定吸附到相邻页或回弹到当前页。该变更只调整 `feature:library` 推荐区域 UI 交互，不新增用户可见文本，不改变媒体点击导航契约或数据契约。

完成后应满足：

- 所有可交互 Material3 组件、可点击行为和媒体横排/列表都经过 Yanamix 自有封装层，业务 feature 不再散落裸 `Button`、`Card`、`Surface`、`.clickable {}`、`LazyRow` 等调用点。
- `shared/ui/adaptive` 具备明确的输入模式与形态模型，至少提供 `LocalInputMode` 与 `LocalIsTv` 或等价 CompositionLocal；手机端、桌面端先作为 no-op / 策略输入，不提前实现完整 TV 焦点系统。
- 自适应 UI 重构以现有导航契约为起点：先调整导航呈现、adaptive local、页面 layout policy 和诊断可观测项，不静默改变 route key、route 参数、顶层目的地或 back stack 语义。
- 屏幕层保留按形态切换 layout 的扩展点，尤其 `Library` / `Search` / `Details` 这类浏览页不能只靠 WindowSizeClass 拉宽。
- 顶层导航改为 Material3 响应式导航：紧凑触摸使用底部导航，中大屏/桌面使用左侧侧边栏，侧边栏支持展开完整标签与收起仅图标两态，TV 先保留十英尺布局入口，不在本阶段强行完成遥控器全量体验。
- 播放页、详情页、媒体库、搜索、服务器管理和设置页完成一次一致的视觉、信息密度和交互梳理。
- `docs/stage-follow-ups.md` 中 Stage 8 已登记事项纳入计划：收藏状态通用建模、弱设备播放性能 gating 评估。

本阶段执行时按用户当前要求：暂时忽略阶段 6 中已被标记为忽略/延期的任务；不展开阶段 7 的缓存、离线与下载功能。

## 2. 当前基线

已存在：

- `shared/ui/foundation` 已有 `YanamixTheme`、`YanamixButton`、`YanamixCard`、`MediaPoster`、三态组件等 Material3 基础封装。
- `shared/ui/adaptive` 已有 `WindowSizeClass`、`LayoutProfile`、`InputProfile` 与 `AdaptiveScaffold`，但当前输入模式由 app-shell 固定传入 `InputProfile.Touch`。
- `shared/app-shell` 使用 ADR-0006 的自有导航状态，顶层目的地仍是 `ServerManagement` / `Library` / `Search` / `Settings`，`Details` / `Player` / `Diagnostics` 为 push。
- 代码中仍存在大量 feature 直接 import Material3 组件、直接 `.clickable {}`、直接 `LazyRow` / `LazyColumn` 的情况。
<!-- v1.1: 同步 adaptive UI 文档已补齐后的当前基线。 -->
- `docs/architecture/03-adaptive-ui.md` 已补齐 Stage 8 当前策略：先分竖屏 UI / 横屏 UI，再按 `touch` / `pointer` / `remote` 布局尺寸选择导航与页面布局。

阶段 8 开发前必须先确认这些基线，不得把已有 wrapper 或 ADR 决策当成空白重做。

## 3. 开发边界

### 3.1 本阶段要做

<!-- v1.3: 将“基于现有导航重构 adaptive UI”落到本阶段范围。 -->
- 基于现有导航契约做 adaptive UI 重构：
  - 保留 `ServerManagement` / `Library` / `Search` / `Settings` 顶层目的地、`Details` / `Player` / `Diagnostics` push 语义，以及 `MediaRef` 路由参数边界。
  - 重构 adaptive 策略注入、导航 shell 呈现、页面 layout policy 与诊断展示。
  - 若任何实现任务需要改 route key、route 参数、顶层目的地集合或 ADR-0006 导航状态模型，先暂停该实现并按 Stage Plan 变更流程补文档。
- 完善 `shared/ui/foundation` 的 Material3 设计系统封装：
  - `YanamixButton` / icon button / text button / tonal button。
  - `YanamixCard` / media card / list item / surface container。
  - `YanamixTextField` / dialog / sheet / segmented control / switch row / settings row。
  - `YanamixClickable` 或 `YanamixActionSurface`，统一承载点击、enabled、role、语义和未来 focus 修饰。
  - `YanamixMediaRail` / `YanamixLazyList` / `YanamixGrid` 等列表和横排 wrapper。
- 完善 `shared/ui/adaptive`：
  - 在现有 `InputProfile` 基础上确定 `InputMode` 命名与迁移策略。
  - 增加形态模型，例如 `UiFormFactor.Handheld` / `Tablet` / `Desktop` / `Tv`。
  - 提供 `LocalInputMode`、`LocalUiFormFactor`、`LocalIsTv` 或等价 CompositionLocal。
  - 让 app 入口按平台与窗口注入形态/输入策略，业务屏幕只读 adaptive local。
- 规划并落地 Material3 响应式导航 shell：
  - 紧凑触摸：底部导航。
- 平板/桌面：左侧侧边栏，支持展开完整标签与收起仅图标两态。
  - TV：保留横向浏览与十英尺 layout 入口，不把 TV 当成“手机 + 焦点”。
- 重构核心页面：
  - `Library`：首页化媒体浏览，使用统一 media rail/grid，保留 TV 横向排布局扩展点。
  - `Search`：从空壳/基础搜索升级为可扫描的结果页，保留当前 server / 聚合搜索入口的导航语义。
  - `Details`：重排详情 hero、播放动作、收藏动作、剧集列表和外部 ID 诊断信息。
  - `ServerManagement`：把添加、登录、切换、退出动作纳入统一表单与操作组件。
  - `Settings` / `Diagnostics`：用统一 settings row、section、状态组件表达运行态。
  - `Player` / `video-player-ui`：播放器控制层继续使用 Material3 与 `ui/mediaselect`，控制差异通过输入模式入口预留。
- 纳入 Stage 8 follow-ups：
  - 收藏状态通用建模、展示与写入能力。
  - 弱设备播放性能 gating 评估，优先建模和可观测信息，不在无依据时加入硬编码转码阈值。
- 补齐阶段 8 相关文档：
  - 新建或更新 `docs/architecture/03-adaptive-ui.md`。
  - 如果修改路由 key、参数或顶层目的地，同步更新 `docs/architecture/01-navigation-map.md`。
  - 如果设计系统封装层、输入模式、导航职责发生中等以上契约变更，新增 ADR。

### 3.2 本阶段不做

- 不实现 Stage 7 的下载任务、离线详情、离线播放、本地缓存完整体系。
- 不恢复 Stage 6 已延期/忽略的 Linux libmpv runtime sourcing、surface binding 或真实播放验证。
- 不引入 Jellyfin、WebDAV、TMDB 刮削等 datasource 扩展。
- 不把 feature 目录按 phone/tablet/tv/desktop 拆分。
- 不在本阶段完成完整 Android TV DPAD 焦点体验、焦点记忆、focusGroup 边界、遥控器特殊按键或复杂页面的 focus-as-state 兜底。
- 不新增无依据的固定超时、列表上限、文本截断、重试上限或静默回退。

## 4. 总体设计约束

- **全部 UI 基于 Material3。** 业务页面可以使用 `Text`、`Row`、`Column`、`Box` 等 Compose 基础布局，但可交互控件和容器必须通过 Yanamix wrapper 间接使用 Material3。
- **组件过壳。** feature、app-shell、video-player-ui 不直接使用裸 `Button`、`Card`、`Surface`、`IconButton`、`TextButton`、`Switch`、`RadioButton`、`AlertDialog`、`.clickable {}` 承载业务操作；统一走 `shared/ui/foundation` 或更高层 wrapper。
- **列表/横排过壳。** 媒体 rail、设置列表、搜索结果、剧集列表应使用统一 wrapper，让后续焦点、间距、滚动行为和 TV 横向浏览策略可以集中调整。
- **一个逻辑操作等于一个可聚焦单元。** 卡片上的多个独立动作必须有清晰分组；不要让一张媒体卡同时暴露多个互相竞争的 clickable。
- **形态切 layout，而不是只拉宽。** `WindowSizeClass` 可用于桌面/平板尺寸分支，但 TV 需要 `UiFormFactor.Tv` 或 `LocalIsTv` 参与决策。
- **TV 能力分阶段叠加。** 本阶段只建立 wrapper、输入模式和 layout 扩展点；获焦视觉、初始焦点、焦点记忆、DPAD 按键等留给后续 TV 深化阶段。
- **路由契约仍以导航地图为准。** 不新增屏幕或改路由参数时，不修改 `docs/architecture/01-navigation-map.md`；一旦改动，先更新文档再实现。
- **错误显式表达。** 收藏、搜索、详情、播放性能评估等新增能力失败时要暴露真实错误原因，不伪造空数据或默认成功。

## 5. 开发顺序

### 5.1 P0：文档与契约校准

任务：

- 新建 `docs/architecture/03-adaptive-ui.md`，定义 Stage 8 采用的 `WindowSizeClass`、`LayoutProfile`、`InputMode`、`UiFormFactor`、`LocalIsTv` 与 layout policy 规则。
- 做一次 wrapper 命名决策：沿用现有 `Yanamix*` 命名，或迁移到 `App*` 命名。若迁移会影响公共 API，应记录 ADR。
- 扫描当前裸 Material3 与 `.clickable {}` 使用点，形成迁移清单。
- 确认导航是否只改视觉壳，还是要改顶层目的地/路由参数。若改导航契约，先更新 `docs/architecture/01-navigation-map.md` 并记录 ADR。

完成标准：

- adaptive UI 架构文档存在，并被 Stage 8 plan 引用。
- wrapper 命名和导入边界明确。
- Stage 8 的 route 变更范围明确；无静默修改导航契约。

#### 5.1 执行留痕

##### v1.2（2026-06-15）

状态：P0 文档与契约校准已完成。

已完成范围：

- adaptive UI 架构文档已存在，并补齐 `WindowSizeClass`、`LayoutProfile`、`InputMode`、`UiFormFactor`、`LocalIsTv` 与现有 adaptive 代码的迁移关系。
- wrapper 命名决策为继续沿用 `Yanamix*`，不迁移到 `App*`，因此无需新增 ADR。
- 已扫描裸 Material3 交互组件、业务 `.clickable` 与业务 Lazy 使用点，并形成 P1-P5 迁移清单。
- 当前 Stage 8 只调整导航视觉壳和 adaptive 呈现，不修改 route key、route 参数或顶层目的地契约；如后续接入缓存 route，必须先更新导航地图并重新判断 ADR 需求。

证据：

- P0 校准结果记录：`docs/stages/stage-8-p0-document-contract-calibration.md`
- adaptive UI 架构文档：`docs/architecture/03-adaptive-ui.md`
- 导航地图：`docs/architecture/01-navigation-map.md`

### 5.2 P1：Material3 foundation wrapper 完整化

任务：

- 在 `shared/ui/foundation` 补齐按钮、图标按钮、卡片、surface、list item、settings row、text field、dialog/sheet、segmented control、selection row 等 wrapper。
- 增加 `YanamixActionSurface` / `YanamixClickable`，集中处理 click、enabled、role、语义描述、未来 focus modifier。
- 增加 `YanamixMediaRail`、`YanamixMediaGrid`、`YanamixList` 这类结构 wrapper，内部仍使用 Compose Lazy 组件。
- 让 wrapper 使用现有 Material3 theme、shape、typography、colorScheme；不在 feature 内散落局部色值和圆角。
- 给 wrapper 增加 focused/pressed/disabled 的参数入口，但本阶段可先不实现 TV 获焦视觉。

完成标准：

- 新增或重构后的业务交互点均通过 foundation wrapper。
- `shared/ui/foundation` 不依赖 feature、data、datasource、playback 或平台实现。
- wrapper 不引入无依据的内容长度截断、条数上限或固定超时。

#### 5.2 执行留痕

<!-- v1.4: 记录 P1 foundation wrapper 完整化实现结果与验证证据。 -->
##### v1.4（2026-06-15）

状态：P1 Material3 foundation wrapper 完整化已完成。范围限定为 foundation 设计系统 API，不在 P1 直接重构 feature / app-shell / video-player-ui 页面调用点；P0 迁移清单中的业务调用收口继续按 P3 / P4 / P5 执行。

已完成范围：

- 扩展 `YanamixButton` 系列：补齐 primary、tonal、text、icon button 入口。
- 新增 `YanamixActionSurface` 与 `YanamixSurfaceContainer`，集中承载 click、enabled、role、语义描述与后续 focus 入口。
- 新增 `YanamixTextField`、`YanamixDialog`、`YanamixModalSheet` 与 `YanamixDialogActions`。
- 新增 `YanamixListItem`、`YanamixSettingsRow`、`YanamixSwitchRow`、`YanamixSelectionRow`。
- 新增 `YanamixSegmentedControl`。
- 新增 `YanamixList`、`YanamixMediaRail`、`YanamixMediaGrid`，为后续业务 Lazy 列表 / 横排 / 网格迁移提供统一 wrapper。

验证：

- Windows Gradle 命令：`.\gradlew.bat :shared:ui:foundation:allTests`，结果：`BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "me\.paxton\.yanamix\.(feature|data|datasource|playback|platform)" shared\ui\foundation\src\commonMain\kotlin` 无匹配，确认 foundation 未新增 feature、data、datasource、playback 或 platform 依赖。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- foundation wrapper API：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/`

### 5.3 P2：adaptive 输入模式与形态模型

任务：

- 将现有 `InputProfile.Touch` 固定注入改为由 app 入口或 app-shell 按平台传入。
- 增加 `InputMode.Touch` / `Pointer` / `Remote` 或对现有 `InputProfile` 做兼容扩展。
- 增加 `UiFormFactor` 与 `LocalIsTv`，避免 TV 只由 expanded width 推断。
- 为 Android mobile、desktop、Android TV 入口定义默认注入策略。
- Diagnostics 展示当前 window size、layout profile、input mode、form factor，便于验证。
<!-- v1.12: 补充 Android 方向切换时保持 Activity / Compose 内容树，只更新 adaptive 布局。 -->
- Android mobile 与 Android TV 入口声明处理方向相关配置变化，使屏幕方向切换不重新创建应用内容、不重新加载数据，只由窗口尺寸变化触发布局更新。

完成标准：

- 手机/桌面现有路径行为不变。
- TV 入口即使暂不做完整焦点，也能在 CompositionLocal 中表达 `Remote` / `Tv`。
- feature 只读取 adaptive local，不直接读取 Android `Context`、desktop window 或 app module 类型。

#### 5.3 执行留痕

<!-- v1.5: 记录 P2 adaptive 输入模式与形态模型实现结果与验证证据。 -->
##### v1.5（2026-06-15）

状态：P2 adaptive 输入模式与形态模型已完成。范围限定为 P2 模型、CompositionLocal、入口注入和 Diagnostics 可观测项；导航 shell 视觉重构仍按 P3 执行。

已完成范围：

- 新增 `InputMode.Touch` / `Pointer` / `Remote`，并保留 `InputProfile` 作为兼容别名。
- 新增 `UiFormFactor.Handheld` / `Tablet` / `Desktop` / `Tv`。
- 新增 `AdaptiveLayoutSize`、`OrientationUi` 以及 `LocalInputMode`、`LocalAdaptiveLayoutSize`、`LocalUiFormFactor`、`LocalIsTv`、`LocalOrientationUi`。
- `YanamixApp` 增加 `inputMode` 与 `uiFormFactor` 注入参数；Android mobile 注入 `Touch` / `Handheld`，desktop 注入 `Pointer` / `Desktop`，Android TV 注入 `Remote` / `Tv`。
- Diagnostics 展示当前 window size、layout profile、input mode、layout size、form factor、TV 形态与导航形态。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:adaptive:allTests :shared:feature:diagnostics:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "InputProfile.Touch\\)|AdaptiveScaffold\\(inputProfile|LocalInputProfile provides" shared\app-shell shared\ui\adaptive app` 无匹配，确认 app-shell 不再固定注入 `InputProfile.Touch`。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- adaptive 模型与 CompositionLocal：`shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/`
- 入口注入：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- Diagnostics 可观测：`shared/feature/diagnostics/src/commonMain/kotlin/me/paxton/yanamix/feature/diagnostics/DiagnosticsScreen.kt`

##### v1.12（2026-06-16）

状态：补充 Android 方向切换布局更新行为。用户要求 Android 端屏幕方向切换时不重新加载内容，只更新布局；该变更属于 Android app 入口与 adaptive 布局契约补充，不改变 route、导航状态模型或 feature 模块边界。

已完成范围：

- Android mobile `MainActivity` 在 manifest 中声明处理 `orientation`、`screenLayout`、`screenSize`、`keyboardHidden` 配置变化。
- Android TV `MainActivity` 同步声明相同配置变化处理，保持 Android 入口行为一致。
- 方向切换后保留当前 Activity 与 Compose 内容树，`AdaptiveScaffold` 继续通过窗口尺寸变化重新计算 `WindowSizeClass` 与 `OrientationUi`，从而只更新布局。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  .\gradlew.bat :app:android-mobile:processDebugMainManifest :app:android-tv:processDebugMainManifest
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- Android mobile manifest：`app/android-mobile/src/main/AndroidManifest.xml`
- Android TV manifest：`app/android-tv/src/main/AndroidManifest.xml`

### 5.4 P3：导航 shell 重构

任务：

- 把当前 `AppNavigationBar` 抽为自有 wrapper，例如 `YanamixNavigationScaffold`。
- 根据 adaptive profile 选择底部导航或左侧侧边栏；横屏左侧栏按输入档位决定默认收起 / 展开状态。
- 顶层目的地继续遵守 `ServerManagement` / `Library` / `Search` / `Settings` tab 语义，除非先完成导航地图更新。
- 为 `Details` / `Player` / `Diagnostics` 提供一致的 back affordance，避免每个 screen 自行拼接返回入口。
<!-- v1.54: 补充 Android 系统返回键接入 app-shell 自有导航返回栈。 -->
- Android mobile 与 Android TV 入口将系统返回键通过可注入槽位交给 app-shell；push 页面优先调用 `AppNavigationState.goBack()` 返回来源，顶层页面保留 Android 默认退出行为。
<!-- v1.55: 修正 Android runtime 不兼容的返回栈弹出实现。 -->
- `AppNavigationState.goBack()` 不得使用会在 Android 字节码中解析为 `java.util.List.removeLast()` 的调用；返回栈弹出使用 Android 兼容的索引删除路径。
<!-- v1.10: 修正 desktop 窗口控制呈现：不保留顶部标题栏占位，导航侧栏与页面内容覆盖完整 y 轴。 -->
- Desktop 入口隐藏系统原生标题栏，并在应用 UI 右上角叠加 Windows 系统图标字体风格的最小化、最大化 / 还原、关闭控制；侧边栏与页面内容从 y=0 开始铺满窗口，实现只落在 `app/desktop` 与 app-shell 的 `windowOverlay` 可选覆盖层槽位，不把 desktop window API 泄漏到 feature。
<!-- v1.11: 补充 desktop 透明拖拽区，不恢复可见标题栏。 -->
- Desktop 入口在顶部叠加透明窗口拖拽区，用于无标题栏窗口移动；拖拽实现只落在 `app/desktop`，不改变 app-shell / feature 的平台边界。
<!-- v1.24: v1.9-v1.11 的 undecorated + Compose 透明拖拽方案已废弃 / Superseded；改为保留系统窗口框架 + JNA 窗口过程接管，见 ADR-0020。 -->
- Desktop 入口改为保留标准（非 undecorated）窗口框架，通过 JNA 自定义窗口过程隐藏标题栏（`WM_NCCALCSIZE` 返回 0）并把拖拽 / 缩放命中交回系统（`WM_NCHITTEST`），从而恢复系统级最小化 / 最大化 / 还原动画、Aero Snap、阴影与原生边缘缩放；窗口控制按钮继续由 `windowOverlay` 自绘并上报 bounds，标题可拖拽区用几何命中、左上角导航控件固定让位。该实现替代 v1.9–v1.11 的 undecorated + 透明拖拽方案，仍只落在 `app/desktop` 与 app-shell `windowOverlay`，不把 desktop window API 泄漏到 feature。见 ADR-0020。
<!-- v1.39: 修正 desktop 窗口 chrome 的 app/shared 边界；v1.24 中“窗口控制按钮视觉仍落在 app/desktop”的表述已废弃 / Superseded。 -->
- Desktop 窗口 chrome 当前边界：`app/desktop` 只保留 Compose Desktop `Window` 创建、Windows JNA / Win32 窗口过程接管、窗口状态回调与命中状态适配；窗口控制按钮视觉、hover、语义、bounds 上报组件放在 `shared/ui/foundation`，desktop window chrome overlay 与 adaptive 让位几何放在 `shared/app-shell`。`app/desktop` 不直接依赖 Compose Material3 / foundation 视觉组件，不保留非必要 UI 代码。见 ADR-0020 v1.39 修订。
<!-- v1.25: 修复 v1.24 JNA 方案运行期窗口拖拽 / 边缘缩放失效、控制按钮悬停反馈、内容与控制组件重合、竖屏侧边栏遮罩。 -->
- Desktop 窗口拖拽与原生边缘缩放修复：v1.24 的窗口过程在子渲染窗口未及时安装命中过程时会被 Compose / Skiko 子窗口独吞鼠标，导致标题拖拽与边缘缩放失效；改为延迟并在父窗口 `WM_WINDOWPOSCHANGED` 中重复安装子窗口命中过程，直到成功一次为止（子窗口可能在窗口首帧后才创建）。
- Desktop 窗口控制按钮最小化 / 最大化（还原）补齐灰色悬停高亮：悬停背景改用 `onSurface` 半透明叠加（跟随浅 / 深色主题），与关闭按钮红色悬停一致提供可见反馈。
- Desktop 内容顶部安全区：为页面内容预留与窗口控制按钮等高的顶部 inset（经 `YanamixApp.windowContentTopPadding` → app-shell → `YanamixNavigationScaffold.contentTopInset` 注入），避免横屏 / 竖屏内容与右上角窗口控制组件重合。
- 竖屏侧边栏展开呈现：展开侧边栏与遮罩停在底部导航栏上方（不延伸到导航栏之后），并为非侧边栏覆盖区域加浅灰色遮罩，明确展开态并保留点击 / 拖动收起；遮罩不显示焦点高亮、ripple 或点击动画。
- 增加导航选择状态、禁用状态和无服务器状态下 Library/Search 的明确空态。
<!-- v1.13: 调整竖屏 Android 导航呈现，不使用标题栏和全屏覆盖抽屉。 -->
- 竖屏 UI 取消顶部标题栏；左上角导航按钮以浮层按钮呈现，展开后显示定宽侧边栏，不使用全屏覆盖式导航页。
<!-- v1.14: 补充竖屏悬浮按钮融合与侧边栏过渡动画。 -->
- 竖屏左上角导航按钮保持悬浮可见，展开时与定宽侧边栏顶部控制融合；竖屏侧边栏出现 / 退出和横屏侧边栏展开 / 收起均使用过渡动画。
<!-- v1.15: 补充竖屏标题避让与横屏侧边栏标签显示时机。 -->
- 竖屏 UI 存在左上角浮层导航 / 返回按钮时，导航 shell 为页面内容预留顶部安全空间，确保任意页面标题不与按钮重合；横屏侧边栏展开时，完整标签在宽度过渡完成后再显示，避免窄宽度下文本竖排换行。
<!-- v1.16: v1.15 的横屏标签延后显示方案已废弃 / Superseded；改为横排裁剪式露出。 -->
- 横屏侧边栏展开时，完整标签从展开开始保持单行横排渲染，由侧边栏当前宽度裁剪，并随着宽度扩大逐步露出完整文本。
<!-- v1.17: 补充横屏收起时横排标签逐步收入与图标稳定。 -->
- 横屏侧边栏收起时，宽度动画期间继续保持单行横排标签并随宽度缩小逐步收入；收起态图标与动画期间图标保持一致的起点对齐，避免图标弹跳。
<!-- v1.18: v1.17 的收起态图标起点对齐方案已废弃 / Superseded；收起态图标改为按钮内居中。 -->
- 横屏侧边栏收起完成后的仅图标按钮中，图标必须位于按钮中心。
<!-- v1.19: 补充横屏侧边栏图标随宽度动画同步移动。 -->
- 横屏侧边栏打开 / 收起过程中，图标应随侧边栏宽度动画在展开态图标位置与收起态按钮中心之间同步移动。
<!-- v1.20: v1.19 中用当前侧边栏宽度作为收起态端点的实现已废弃 / Superseded；改为固定端点插值，避免左右弹跳。 -->
- 横屏侧边栏打开 / 收起过程中，图标位置必须只在固定的收起态按钮中心与固定的展开态图标槽位之间插值：展开时从收起态按钮中心略微左移到展开态位置，收起时从展开态位置略微右移回收起态按钮中心。
<!-- v1.21: 补充侧边栏中段入口布局与竖屏展开关闭交互。 -->
- 侧边栏中段入口不再通过上下弹性留白垂直居中，改为紧跟顶部入口区排列；底部入口仍固定在底部。
- 竖屏 UI 侧边栏展开后，点击非侧边栏覆盖页面区域应收起侧边栏；在展开侧边栏内向左滑动也应收起侧边栏。
<!-- v1.22: 细化竖屏侧边栏拖动关闭与外部点击层反馈。 -->
- 竖屏 UI 展开侧边栏的拖动关闭不得在拖动过程中立即触发；用户长按或拖动停顿时保持展开，松手时按最后一段水平拖动方向决定：最后向左则关闭，最后向右或无水平拖动则保持展开。
- 竖屏 UI 展开侧边栏外部覆盖区域的点击关闭层不显示焦点高亮、ripple 或点击动画。
<!-- v1.23: 补充竖屏侧边栏拖动过程位置跟随。 -->
- 竖屏 UI 展开侧边栏在水平拖动过程中应跟随手指移动；松手后仍按最后一段水平拖动方向决定关闭或保持展开。

完成标准：

- app-shell 中不直接散落裸 `NavigationBar` / `NavigationBarItem`。
- 导航视觉与布局可由 adaptive profile 切换。
- ADR-0006 的自有导航状态边界仍成立，或已有新的 ADR 说明替代方案。

#### 5.4 执行留痕

<!-- v1.8: 修正横屏侧边栏收起/展开说明：Rail/Side 不再表示两套侧栏组件，而是同一个左侧栏的默认收起/展开状态。 -->
<!-- v1.6: 记录 P3 导航 shell 重构实现结果与验证证据。 -->
##### v1.6（2026-06-15）

状态：P3 导航 shell 重构已完成。范围限定为导航视觉壳、adaptive 导航布局切换、push 页面统一返回入口和无服务器空态；未新增 route，未修改 `ServerManagement` / `Library` / `Search` / `Settings` 顶层 tab 语义，也未替换 ADR-0006 的 app-shell 自有导航状态。

已完成范围：

- 新增 `YanamixNavigationScaffold`、`YanamixNavigationItem`、`YanamixNavigationLayout` 与 `YanamixNavigationPlacement`，将底部导航、横屏左侧栏和竖屏完整抽屉收口到 foundation wrapper。
- `shared/app-shell` 按 `OrientationUi` 与 `AdaptiveLayoutSize` 选择底部导航或横屏左侧栏；`Rail` / `Side` 只决定横屏左侧栏的默认收起 / 展开状态。
- 竖屏底部导航只显示服务器、媒体库、缓存占位；竖屏顶部展开按钮打开完整导航抽屉，包含搜索、服务器、媒体库、缓存占位和设置。
- 横屏侧边栏顶部提供固定展开 / 收起按钮；展开时显示完整侧边栏，收起时保留左侧栏并仅显示图标，不打开抽屉、不覆盖内容区。
- 缓存入口保持显式禁用占位，不新增 `AppRoute.Cache`，点击不触发导航。
- `Details` / `Player` / `Diagnostics` 由 shell 提供统一返回 affordance。
- `Library` / `Search` 在无 active server 时展示明确空态，并提供进入服务器管理的操作。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "NavigationBar|NavigationBarItem|AppNavigationBar|YanamixNavigationScaffold" shared\app-shell shared\ui\foundation` 显示 app-shell 只引用 `YanamixNavigationScaffold`，裸 Material3 导航组件仅存在于 foundation wrapper。
- 本轮未新增 route key、route 参数、顶层目的地、内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 导航：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/`

##### v1.7（2026-06-15）

状态：补充 P3 横屏侧边栏顶部展开 / 收起按钮实现记录。用户指出 P3 交付遗漏侧边栏展开按钮。

已完成范围：

- 横屏侧边栏顶部增加固定展开 / 收起按钮。
- 点击展开按钮时，侧边栏从收起状态（仅图标）切换为展开状态（完整标签）。
- 点击收起按钮时，侧边栏从展开状态切换为收起状态，仅保留图标，不打开抽屉、不覆盖内容区。
- 该修正补齐 `docs/architecture/03-adaptive-ui.md` 的横屏侧边栏顶部固定展开按钮要求。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests
  ```
  结果：`BUILD SUCCESSFUL`。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 导航状态：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/`

##### v1.8（2026-06-15）

状态：修正 P3 横屏侧边栏收起 / 展开实现记录。用户指出收起侧边栏行为被误实现为错误布局。

已完成范围：

- 修正文档描述：`NavigationRail` / `Side` 不再表示两套独立的侧栏组件。
- 明确横屏左侧栏是同一个组件的两种状态：展开状态显示完整标签，收起状态仅显示图标。
- 收起后左侧栏仍保留在左侧，内容区继续在右侧，不打开抽屉覆盖。
- 本次只修正文档描述和实现理解，不改变代码逻辑（代码已按正确理解实现）。

验证：

- 本次为文档修正，无需重新构建。

证据：

- 修正后的文档描述：本文件 5.4 节 v1.6 记录

##### v1.9（2026-06-16）

状态：补充 desktop 应用内窗口控制。参考 Animeko 的应用内窗口控制方向，改为隐藏系统原生标题栏，并通过 app-shell 可选标题栏槽位嵌入 Compose 标题栏、拖拽区和窗口控制按钮；不新增 route、不改变导航状态模型。

已完成范围：

- desktop 入口隐藏系统原生标题栏。
- app-shell 增加可选标题栏槽位 `windowTitleBar`。
- desktop 入口传入自绘标题栏：包含应用名称、窗口控制按钮（最小化、最大化/还原、关闭）。
- 窗口控制按钮使用 Compose 实现，调用 desktop window API 执行最小化、最大化、关闭操作。
- 标题栏与控制按钮实现限定在 `app/desktop` 与 app-shell 的 `windowTitleBar` 槽位，不把 desktop window API 泄漏到 feature。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  .\gradlew.bat :shared:app-shell:allTests
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- desktop 窗口控制修复记录：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`
- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- app-shell 标题栏槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

##### v1.10（2026-06-16）

状态：修正 desktop 窗口控制呈现。用户指出顶部显眼类标题栏不需要，侧边栏和页面区域应直接覆盖完整 y 轴，并要求控制组件使用系统风格。

已完成范围：

- 移除顶部整条标题栏与 app-shell 顶部高度占位。
- 改为在应用 UI 右上角叠加 Windows 系统图标字体风格的最小化、最大化/还原、关闭控制。
- 侧边栏与页面内容从 y=0 开始铺满窗口，覆盖完整 y 轴。
- 窗口控制实现继续只落在 `app/desktop` 与 app-shell 的 `windowOverlay` 可选覆盖层槽位，不把 desktop window API 泄漏到 feature。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  .\gradlew.bat :shared:app-shell:allTests
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- app-shell 覆盖层槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

##### v1.11（2026-06-16）

状态：补充 desktop 顶部透明窗口拖拽区。用户确认标题与控制组件效果正确后要求增加窗口可拖拽区域；该变更只影响 desktop 窗口壳。

已完成范围：

- desktop 入口在顶部叠加透明窗口拖拽区，用于无标题栏窗口移动。
- 拖拽区覆盖顶部区域，不遮挡窗口控制按钮和侧边栏展开/收起按钮。
- 拖拽实现调用 desktop window API，限定在 `app/desktop`，不改变 app-shell / feature 的平台边界。
- 保持 v1.10 的右上角控制覆盖层和完整 y 轴布局。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL`。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`

##### v1.13（2026-06-16）

状态：修正竖屏 Android 导航呈现。用户要求竖屏 UI 安卓端侧边栏展开不能覆盖全屏，并取消竖屏 UI 安卓端标题栏；该变更只调整导航 shell 呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `YanamixNavigationScaffold` 的竖屏 `Bottom` 布局移除 `TopAppBar` 标题栏。
- 竖屏普通页面保留左上角浮层导航按钮；push 页面保留左上角浮层返回按钮。
- 竖屏导航展开改为复用定宽 `SideNavigation` 面板，不再使用 Material3 `ModalNavigationDrawer` 的全屏覆盖式呈现。
- 展开面板内仍保留搜索、服务器、媒体库、缓存占位和设置入口。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  .\gradlew.bat :app:android-tv:compileDebugKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.14（2026-06-16）

状态：补充侧边栏按钮与展开 / 收起动画。用户要求竖屏 UI 侧边栏展开按钮悬浮显示在左上角，展开侧边栏时和侧边栏融合，并为竖屏 UI 与横屏 UI 的侧边栏展开 / 收起添加过渡动画；该变更只调整导航 shell 视觉呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 竖屏导航按钮继续悬浮在左上角；展开定宽侧边栏时，按钮位置由侧边栏顶部的展开 / 收起控制承接，避免视觉上消失。
- 竖屏定宽侧边栏出现 / 退出增加滑入滑出与淡入淡出过渡。
- 横屏侧边栏展开 / 收起增加宽度与内容尺寸过渡。
- 动画使用 Compose 默认动画规格，未新增硬编码动画时长。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.15（2026-06-16）

状态：修正竖屏标题避让与横屏侧边栏展开瞬间文本换行。用户要求任意页面的竖屏 UI 标题不能与侧边栏展开按钮重合，并修复横屏 UI 侧边栏展开时出现一瞬间文本从竖排到横排切换的问题；该变更只调整 navigation scaffold 的内容 padding 与侧边栏标签显示时机，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。横屏标签“宽度过渡完成后再显示”的实现方案已废弃 / Superseded by v1.16。

已完成范围：

- 竖屏 `Bottom` 布局在存在左上角浮层导航 / 返回按钮时，为页面内容追加顶部安全 padding；页面标题统一通过 app-shell 内容容器避让按钮，不要求每个 feature 页面自行加间距。
- 横屏侧边栏展开 / 收起仍使用宽度过渡；展开过程中先保持图标态，待侧边栏达到展开宽度后再渲染完整标签，避免标签在窄宽度下被挤压成竖排。
- 竖屏定宽侧边栏展开、横屏侧边栏宽度动画和既有导航契约保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.16（2026-06-16）

状态：调整横屏侧边栏展开文字动画。用户要求横屏 UI 侧边栏展开的文本动画效果是保持横排文字，但随着侧边栏宽度扩大逐渐伸出完整文本；该变更替代 v1.15 中“宽度过渡完成后再显示完整标签”的方案，只调整标签渲染方式，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 横屏侧边栏展开时立即渲染完整标签内容，但标签文本设置为单行、不换行，并使用裁剪溢出。
- 侧边栏宽度动画过程中，文本始终保持横排，由当前侧边栏宽度裁剪，随宽度扩大逐步露出完整文本。
- 底部导航标签保持原有多行能力，避免竖屏底部导航受横屏侧边栏动画策略影响。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.17（2026-06-16）

状态：补充横屏侧边栏收起动画与图标稳定性。用户要求横屏 UI 收起动画也要做横排文本的逐渐收入，同时修复收起时图标会弹跳一下的问题；该变更只调整侧边栏收起过渡期间的内容态与收起态图标对齐方式，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。收起态图标“起点对齐”方案已废弃 / Superseded by v1.18。

已完成范围：

- 横屏侧边栏收起宽度动画期间继续使用展开态条目内容，标签保持单行横排并随当前宽度裁剪，从而随侧边栏宽度缩小逐步收入。
- 宽度动画完成后再切回收起态图标条目，避免收起开始时文本立即消失。
- 收起态图标改为与展开态条目的图标起点对齐，不再在收起过程中按侧边栏当前宽度居中移动，避免视觉弹跳。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.18（2026-06-16）

状态：调整侧边栏收起态图标位置。用户要求侧边栏图标位于按钮居中；该变更替代 v1.17 中收起态图标起点对齐方案，只调整收起态按钮内部图标对齐方式，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 收起态 `CollapsedNavigationSurface` 内部图标改为按钮中心对齐。
- 横屏侧边栏展开 / 收起的宽度动画、横排标签裁剪收入，以及竖屏导航行为保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.19（2026-06-16）

状态：补充横屏侧边栏图标随动画同步移动。用户建议收起侧边栏时图标同步移动到按钮居中位置，打开侧边栏时也同步移动；该变更只调整侧边栏条目内部布局和宽度动画进度映射，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。图标位置由当前侧边栏宽度计算的方案已废弃 / Superseded by v1.20。

已完成范围：

- 横屏侧边栏条目改为统一的内部布局，图标位置由当前侧边栏宽度计算，在展开态图标位置与收起态按钮中心之间插值移动。
- 打开侧边栏时，图标从收起态按钮中心随宽度动画移动到展开态图标位置。
- 收起侧边栏时，图标随宽度动画移动到按钮中心；横排标签继续随宽度缩小逐步收入。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.20（2026-06-16）

状态：修正横屏侧边栏图标同步动画端点。用户明确要求展开时图标从原按钮中心位置同步略微左移到展开后位置，收起时图标从展开后位置同步右移到收起后按钮中心位置；该变更只修正图标插值端点，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 横屏侧边栏图标插值改为固定端点：收起态按钮中心使用收起宽度下的按钮中心，展开态使用展开后图标槽位中心。
- 展开过程中图标从收起态按钮中心连续左移到展开态图标槽位；收起过程中图标从展开态图标槽位连续右移到收起态按钮中心。
- 不再用当前侧边栏宽度重新计算收起态端点，避免图标在动画过程中先右移再左移或结束时弹跳。
- 横排标签逐步露出 / 收入、收起完成后图标按钮居中、竖屏导航行为保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.21（2026-06-16）

状态：补充侧边栏中段布局与竖屏展开关闭交互。用户要求侧边栏中段图标取消居中，并要求竖屏 UI 侧边栏展开时可以点击非侧边栏覆盖页面部分收起，以及在展开状态下向左滑动关闭；该变更只调整导航 shell 布局与交互，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 侧边栏中段入口不再由上下两个弹性留白垂直居中，改为紧跟顶部入口区排列。
- 底部入口继续由弹性留白推到侧边栏底部，保持设置等底部入口位置稳定。
- 竖屏 UI 侧边栏展开时，在侧边栏外的页面覆盖区增加点击关闭层，点击即可收起侧边栏。
- 竖屏 UI 展开的侧边栏支持向左水平拖动关闭。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.22（2026-06-16）

状态：细化竖屏侧边栏拖动关闭与外部点击层反馈。用户说明拖动关闭应支持长按保持，并按最后一段拖动方向决定关闭还是保持开启；点击非侧边栏区域关闭不应有焦点高亮和点击动画。该变更只调整竖屏侧边栏交互，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 竖屏侧边栏拖动时不再因为任意一次向左拖动立即关闭。
- 拖动过程中可长按或停顿保持展开，只有手势结束时才根据最后一段水平拖动方向判定。
- 最后一段水平拖动向左时关闭侧边栏；最后一段向右或没有水平拖动时保持展开。
- 非侧边栏覆盖页面区域的点击关闭层改为 pointer input 处理，不使用 Material `Surface(onClick)`，避免焦点高亮、ripple 或点击动画。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.23（2026-06-16）

状态：补充竖屏侧边栏拖动过程位置跟随。用户要求拖动过程中侧边栏要跟随；该变更只调整竖屏侧边栏拖动反馈，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 竖屏侧边栏展开后，水平拖动期间侧边栏按当前拖动偏移移动。
- 拖动偏移限制在侧边栏自身宽度范围内，避免拖出自身几何范围或向右超过打开位置。
- 松手时仍按最后一段水平拖动方向判定：最后向左关闭，最后向右或无水平拖动回到打开位置。
- 外部点击关闭层继续保持无焦点高亮、ripple 或点击动画。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.24（2026-06-16）

状态：重构 desktop 窗口控制为“保留系统窗口框架 + JNA 窗口过程接管”，替代 v1.9–v1.11 的 `undecorated` + Compose 透明拖拽方案。用户要求参考 Animeko 隐藏标题栏 / 应用内窗口控制 / 系统窗口动画的实现方法落地；该变更属于 desktop 窗口壳实现契约的中变更，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。实现范围按用户选择的“完整原生 + 几何命中”，见 ADR-0020。

已完成范围：

- desktop 入口改回标准（非 undecorated）窗口，保留 `WS_CAPTION | WS_THICKFRAME`，让 DWM 继续提供最小化 / 最大化 / 还原动画、Aero Snap、阴影与原生边缘缩放。
- 通过 JNA `SetWindowLongPtr(GWL_WNDPROC)` 安装父窗口过程：`WM_NCCALCSIZE` 返回 0 隐藏标题栏（最大化按 frame+padding 内缩），`WM_NCHITTEST` 按几何返回缩放边框 / 标题区命中码，`DwmExtendFrameIntoClientArea` 恢复阴影。
- 给填满客户区的子渲染窗口安装命中测试窗口过程：客户区返回 HTCLIENT 交给 Compose，标题区 / 缩放边框返回 HTTRANSPARENT 透传回父窗口；子窗口用纯 Win32 `EnumChildWindows` 定位，不依赖 Skiko API。
- 标题可拖拽区用几何命中：控制按钮 bounds 经 Compose `boundsInWindow` 上报为客户区保持可点击，左上角导航控件按竖屏 / 横屏固定让位。
- 控制按钮点击仍走 `WindowState` 触发原生最小化 / 最大化动画。
- version catalog 新增 `jna-platform`，`app/desktop` 依赖 `jna` + `jna-platform`；新增 `me.paxton.yanamix.window` 下的 Win32 绑定、命中状态与窗口过程实现。
- 未引入 Compose 内部反射命中、未实现 Win11 最大化按钮 snap 浮层、未做 Win10 背景擦除 workaround；安装失败时显式报错并回退系统标准标题栏，不静默吞异常。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑（窗口过程安装失败的回退已显式打印错误且回退为可见系统标题栏，属可观测行为）。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL`。
- 运行期窗口行为需在 Windows 实跑验证（本次实现环境无 GUI，无法观察窗口动画 / 命中），验证清单见 ADR-0020 与 fix report。

证据：

- ADR：`docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`
- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.25（2026-06-17）

状态：修复 v1.24 desktop 窗口控制运行期遗留问题。用户在 Windows 实跑后反馈：窗口拖拽区与边缘缩放不可用；窗口控制只有关闭有红色悬停，最小化 / 最大化无悬停反馈；两种 UI 内容与右上角窗口控制组件重合；竖屏侧边栏展开缺少遮罩且未让出底部导航栏。该变更继续落在 `app/desktop`、app-shell `windowOverlay` 与导航 shell 呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界，沿用 ADR-0020 的窗口框架决策。

已完成范围：

- 点 1 / 点 2（窗口拖拽 + 边缘缩放）：v1.24 在窗口创建初期一次性查找并安装渲染子窗口命中过程；当 Compose / Skiko 重量级渲染子窗口在首帧之后才创建时，子窗口以默认过程把标题区 / 缩放边框命中返回 `HTCLIENT` 独吞鼠标，标题拖拽与原生边缘缩放全部失效。改为延迟安装：`WindowsCustomTitleBar` 提供 `ensureChildProc()`，在 `init` 与父窗口稳定收到的 `WM_WINDOWPOSCHANGED` 中重复尝试，直到成功安装一次为止；单一渲染窗口（无子窗口）时父窗口过程独立工作不受影响。
- 点 3（控制按钮悬停）：最小化 / 最大化（还原）按钮悬停背景改用 `MaterialTheme.colorScheme.onSurface` 半透明叠加（跟随浅 / 深色主题），与关闭按钮红色悬停一致提供可见反馈；移除原 10% 固定黑悬停色。
- 点 4（内容与控制组件重合）：新增 `YanamixApp.windowContentTopPadding` → `AppShell` → `YanamixNavigationScaffold.contentTopInset` 注入链；desktop 入口传入与窗口控制按钮等高的顶部 inset，横屏侧栏内容与竖屏内容均为右上角窗口控制组件让出顶部安全区。
- 点 5（竖屏侧边栏遮罩与底部导航让位）：竖屏展开侧边栏与遮罩按底部导航栏高度收底，停在底部导航栏上方；非侧边栏覆盖区域加浅灰色遮罩（半透明黑），遮罩沿用 pointer input 点击收起，不显示焦点高亮、ripple 或点击动画。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；子窗口命中过程的“重复安装直到成功一次”有明确根因（子窗口延迟创建），且为幂等的一次性安装，非无依据重试上限。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin
  ```
- 运行期窗口拖拽 / 边缘缩放 / 悬停 / 让位 / 遮罩需在 Windows 实跑确认（验证清单见 ADR-0020 与 fix report）。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`、`WindowsNativeApi.kt`
- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 注入：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.26（2026-06-17）

状态：修复 v1.25 引入 / 暴露的两处问题。用户反馈：(1) 窗口控制按钮在横屏 / 竖屏均不可点击；(2) 竖屏侧边栏展开应覆盖底部导航栏，即侧边栏高度覆盖整个应用纵轴（推翻 v1.25 “停在底部导航栏上方”的理解）。该变更继续落在 `app/desktop`、app-shell `windowOverlay` 与导航 shell 呈现，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界，沿用 ADR-0020 窗口框架决策。

已完成范围：

- 点 1（控制按钮不可点击）：v1.25 把渲染子窗口命中过程可靠安装后，子窗口会把标题区 / 边框命中透传回父窗口；此时控制按钮能否点击取决于窗口过程能否正确把按钮区域判为客户区。问题根因为高 DPI 缩放下 Win32 `ScreenToClient` 物理像素坐标与 Compose `boundsInWindow` 上报几何不在同一坐标空间，按钮被误判为标题区而透传给系统（变成拖拽）不可点击。修复：desktop 覆盖层经 `onGloballyPositioned` 上报 Compose 覆盖层根尺寸；窗口过程对标题 / 按钮命中按 `物理客户区尺寸 / Compose 覆盖层尺寸` 实测比例把物理坐标换算回 Compose 像素再比较；缩放边框命中仍用物理坐标。尺寸未上报时按 1:1 处理（等价无缩放）。
- 点 2（竖屏侧边栏覆盖底部导航栏）：`YanamixNavigationScaffold` 竖屏 `Bottom` 布局把展开侧边栏与遮罩从 `Scaffold` 内容槽内移到 `Scaffold` 之上整窗渲染，侧边栏与遮罩铺满整个纵轴、覆盖底部导航栏；移除 v1.25 的底部导航让位 inset。遮罩浅灰色与无 ripple 点击 / 拖动收起保持不变。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；坐标换算在尺寸未上报时按 1:1 处理为明确定义行为，非静默兜底伪装。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin
  ```
- 运行期需在 Windows 实跑确认：窗口控制按钮在横屏 / 竖屏（含高 DPI）可点击且 hover 正常、标题区可拖拽、边缘可缩放；竖屏侧边栏展开覆盖底部导航栏、非侧边栏区域浅灰遮罩、点击 / 左滑收起。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`、`WindowsCaptionHitState.kt`
- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.27（2026-06-17）

状态：v1.26 后用户反馈窗口控制按钮仍无法点击、也无法触发悬停高亮（横屏 / 竖屏均如此），并提示排查是否被透明组件覆盖等渲染层级问题。复核后定位为窗口过程命中坐标的**坐标系原点错位**，与渲染层级无关；该变更继续落在 `app/desktop`，沿用 ADR-0020 决策。

已完成范围：

- 排查渲染层级：app-shell 中 `windowOverlay` 在导航 shell 之后调用，为最上层；覆盖层内仅三个控制按钮注册指针输入，空白区域不消费事件、不遮挡，确认 Compose 侧无透明组件覆盖按钮。
- 定位根因：按钮悬停与点击同时失效，说明按钮像素的鼠标事件根本没送达 Compose（被系统判为非客户区标题）。`computeHitResult` 被父窗口过程与子渲染窗口过程共用，却始终用 `ScreenToClient(parentHandle)` 换算；而 Compose `boundsInWindow`（按钮矩形）与覆盖层尺寸都相对**渲染根窗口（Skiko 子渲染窗口）客户区原点**。当子渲染窗口相对父窗口客户区存在偏移（AWT 内容面板内缩 / 下移）时，按钮矩形与命中点整体错位，按钮落到标题区判定，既不可点击也无悬停。
- 修复：`computeHitResult(lParam, target)` 改为按**实际接收 `WM_NCHITTEST` 的窗口**做 `ScreenToClient` 与客户区尺寸读取（父窗口过程传父窗口，子渲染窗口过程传子窗口，各自的 `hwnd`），使命中点与 `boundsInWindow` 原点一致；缩放边框按该窗口客户区尺寸判定；DPI 实测比例换算保留。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin :shared:ui:foundation:allTests :shared:app-shell:allTests
  ```
- 运行期需在 Windows 实跑确认：横屏 / 竖屏（含高 DPI）控制按钮可点击且悬停高亮正常、标题区可拖拽、边缘可缩放。

证据：

- 窗口过程实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.28（2026-06-17）

状态：v1.27 后用户实测仍无效，窗口控制按钮仍无法点击且无悬停高亮。继续观察当前 Git 修改后，定位为 Compose 覆盖层虽然在最上层，但按钮矩形没有可靠发布到 Win32 命中状态；该变更继续落在 `app/desktop`，沿用 ADR-0020 决策。

已完成范围：

- 定位根因：`DesktopWindowOverlay` 原先用 `mutableStateMapOf` 收集三个按钮的 `boundsInWindow()`，再用 `SideEffect { hitState.buttonRects = buttonRects.values.toList() }` 发布给窗口过程。`onGloballyPositioned` 在布局阶段更新 map，不保证触发该 `SideEffect` 再次运行；若初次 SideEffect 发生在按钮 bounds 写入前，窗口过程会持续读取空 `buttonRects`，于是顶部控制按钮区域被判为 `HTCAPTION`，Compose 收不到鼠标移动和点击。
- 修复：按钮 `onBoundsChanged` 每次收到新矩形时直接更新本地 `mutableMapOf` 并立即写入 `hitState.buttonRects`，取消依赖 `SideEffect` 转发。这样窗口过程的按钮客户区命中数据与实际布局回调同步。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin :shared:ui:foundation:allTests :shared:app-shell:allTests
  ```
- 运行期需在 Windows 实跑确认：横屏 / 竖屏控制按钮可点击且悬停高亮正常；标题区拖拽、边缘缩放继续可用。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- fix report：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`

##### v1.29（2026-06-17）

状态：用户反馈 Android 竖屏 UI 页面内容和展开悬浮栏之间的间隙过大。复核后定位为竖屏 `YanamixNavigationScaffold` 对存在左上角悬浮导航按钮 / 返回按钮的页面内容追加了状态栏、顶部间距、按钮高度和额外底部间距；其中额外底部间距会把所有页面内容整体继续下推，导致视觉间隙偏大。该变更只调整竖屏导航 shell 的内容顶部安全空间，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `portraitContentPadding` 的顶部预留改为状态栏高度 + 顶部间距 + 悬浮按钮高度，移除按钮下方额外 `spacingS`。
- 页面内容仍从悬浮按钮命中区域之后开始，保留“不与左上角悬浮按钮 / 返回按钮重合”的安全空间；各页面自身标题的垂直 padding 继续提供视觉呼吸感。
- `docs/architecture/03-adaptive-ui.md` 同步补充 v1.17，明确竖屏顶部安全空间应收紧到不重叠所需的最小范围。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。
- 运行期需在 Android 竖屏实跑确认：左上角悬浮按钮 / 返回按钮不遮挡页面标题，展开侧边栏仍覆盖整个应用纵轴并可点击遮罩或左滑收起，页面内容与展开悬浮栏的空白明显缩小。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.30（2026-06-17）

状态：用户提供对比截图后指出 v1.29 没有明显改善，实际问题是 Android 竖屏页面标题与左上角展开按钮之间仍存在过大垂直距离，而桌面端竖屏 UI 无此问题。复核后确认 v1.29 只移除了额外 `spacingS`，保留了“状态栏 + 顶部间距 + 完整 48dp 悬浮按钮高度”的内容避让；在 Android edge-to-edge 状态栏场景下，这仍会把标题下推得过多。该变更继续只调整竖屏导航 shell 的内容顶部安全空间，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `portraitContentPadding` 改为先读取 `WindowInsets.statusBars`。
- 当状态栏 inset 大于 0dp 时，内容顶部预留改为状态栏高度 + 顶部间距 + 半个悬浮按钮高度，使标题更接近左上角展开按钮，解决 Android 竖屏截图中的大间隙。
- 当状态栏 inset 为 0dp 时，仍使用顶部间距 + 完整悬浮按钮高度，保持桌面端竖屏当前无问题的观感。
- `docs/architecture/03-adaptive-ui.md` 同步补充 v1.18，记录 v1.17 的完整按钮高度避让对 Android 仍偏保守，并标明新的当前有效策略。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL`。
- 运行期需在 Android 竖屏实跑确认：页面标题明显上移并接近左上角展开按钮，标题与按钮无视觉重合；桌面竖屏 UI 保持原有标题位置。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.38（2026-06-17）

状态：用户要求横屏 UI 下拥有返回按钮的页面不允许把返回按钮加入侧边栏，且之后除非用户指定，任何按钮不准加入侧边栏。复核发现横屏（`Rail` / `Side`）此前把页面 `backLabel` / `onBack` 传入左侧栏 `SideNavigation`、由侧栏顶部渲染返回项，且各页面自身未渲染返回按钮（如 `DetailsContent` 接收 `onBack` 但未使用），侧栏返回项是横屏唯一返回途径。按用户选择，横屏返回入口改为内容区左上角浮层（与竖屏一致）。该变更只调整横屏返回入口的呈现位置与侧边栏内容边界，不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界，见 ADR-0022。

已完成范围：

- `YanamixNavigationScaffold` 横屏分支调用 `SideNavigation` 改传 `backLabel = null` / `onBack = null`，侧栏不再渲染返回项；侧栏顶部保留整宽展开 / 收起控件与导航入口。
- 横屏内容区 `BoxWithConstraints` 左上角新增返回浮层（`YanamixIconButton`）；有返回时为内容预留顶部安全空间（`contentTopInset + spacingS + PortraitNavigationActionSize`），避免页面标题与浮层重合。
- 返回浮层 `top` 锚定在 `contentTopInset`（桌面 = 标题栏高度）之下，落在 desktop 标题拖拽带以外，保证浮层可点击（见 ADR-0020）。
- `app/desktop/main.kt` 让位区注释同步更新：侧栏顶部现仅为展开 / 收起控件，`LandscapeNavReservedWidth = 220dp` 因该控件仍有效、数值不变。
- 竖屏抽屉 `SideNavigation` 仍传入 `backLabel` / `onBack`，竖屏返回呈现不变（本规则仅约束横屏）。
- 同步文档：新增 ADR-0022；`docs/architecture/03-adaptive-ui.md` 补充 v1.19；ADR-0020 追加后续修订。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令（Git Bash + Windows JBR）：
  ```bash
  MSYS_NO_PATHCONV=1 JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" ./gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL in 57s`（`:app:desktop:compileKotlin` 执行、`:shared:app-shell:allTests` 通过）。
- 运行期需实跑确认：横屏侧边栏无返回项；横屏 Details / Player / Diagnostics 内容区左上角出现返回浮层并可返回；桌面横屏返回浮层在标题栏之下可点击、不被拖拽带吞没；页面标题不与返回浮层重合。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- desktop 让位区：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- ADR：`docs/adr/0022-stage-8-landscape-back-out-of-sidebar.md`、`docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`
- adaptive UI 文档：`docs/architecture/03-adaptive-ui.md`

##### v1.39（2026-06-18）

状态：按 `docs/01-initial-project-structure.md` 的优先边界修正 desktop window chrome 实现。此前 v1.24-v1.38 把 Win32/JNA 窗口过程和窗口控制按钮视觉都放在 `app/desktop`，虽然没有泄漏 desktop window API 到 feature，但仍让 app 承载了非必要 UI 代码。用户要求按“app 只作为应用入口，UI 使用 shared 自适应 UI”拆分代码。本次属于模块边界中变更，已同步修订 ADR-0020。

已完成范围：

- 新增 `shared/ui/foundation` 的窗口控制组件：承载最小化、最大化 / 还原、关闭按钮视觉、hover、语义与 `boundsInWindow` 上报；desktop actual 保留 Segoe Fluent Icons glyph，Android actual 使用通用符号兜底以保证 common 组件可编译。
- 新增 `shared/app-shell` 的 desktop window chrome overlay：承载 `windowOverlay` 可视层组合、窗口控制顶部安全区、竖屏 / 横屏标题命中让位几何。
- `app/desktop` 精简为平台入口：创建 Compose Desktop `Window`、设置 minimum size、安装 Windows JNA / Win32 自定义标题栏、接收 shared 上报的几何并写入 `WindowsCaptionHitState`、把按钮回调适配到 `WindowState` / `exitApplication`。
- 移除 `app/desktop` 对 Compose Material3 / foundation 视觉依赖；保留 `compose.desktop.currentOs` 与 JNA / platform / datasource / backend 入口依赖。
- 删除 Android mobile / TV app 内仅用于预览的 `@Preview` root Composable，并移除 app 预览工具依赖；Android app 仍只通过 `setContent { YanamixApp(...) }` 做入口装配。
- 同步 ADR-0020：明确可视窗口 chrome 在 shared，`app/desktop` 只保留窗口和平台适配。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- 边界扫描：
  ```powershell
  rg -n "androidx\.compose\.(foundation|material3)|@Composable|@Preview|\.clickable\s*\{|Text\(|Button\(|IconButton|compose\.foundation|compose\.material3|uiToolingPreview|uiTooling" app
  ```
  结果：无匹配，确认 app 未残留扫描范围内的非必要 UI 代码 / 预览依赖。
- Windows Gradle 命令：
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  $env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL in 14s`；仍输出既有 Coil / Skiko 版本兼容 warning，本轮未处理该既有依赖告警。
- 运行期需在 Windows 实跑确认：窗口控制按钮视觉、hover、点击、标题拖拽、边缘缩放、高 DPI 命中仍与 v1.38 行为一致。

证据：

- shared window controls：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixWindowChrome.kt`
- shared window control glyph actuals：`shared/ui/foundation/src/desktopMain/kotlin/me/paxton/yanamix/ui/foundation/component/WindowChromeGlyphs.desktop.kt`、`shared/ui/foundation/src/androidMain/kotlin/me/paxton/yanamix/ui/foundation/component/WindowChromeGlyphs.android.kt`
- shared chrome overlay：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/DesktopWindowChromeOverlay.kt`
- desktop entry：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- ADR：`docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`

<!-- v1.54: 记录 Android 系统返回键崩溃修复与验证证据。 -->
##### v1.54（2026-06-22）

状态：Android 系统返回键接入 app-shell 自有返回栈已完成。该变更修复 Android 端点击系统返回键时绕过 `AppNavigationState` 的问题；范围限定为 Android app 入口注入返回事件与 app-shell 导航状态可观测项，不新增 route、不修改 route 参数、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `AppNavigationState` 新增 `canGoBack` 状态，随 push / pop / 顶层 tab 切换同步更新。
- `YanamixApp` 新增 `systemBackHandler` 可组合槽位，默认 no-op；app-shell 仅在 `canGoBack == true` 时消费系统返回。
- Android mobile 与 Android TV 入口通过已有 `androidx.activity.compose.BackHandler` 注入系统返回处理；desktop 入口保持默认 no-op。
- 新增 `AppNavigationStateTest` 覆盖 push 后可返回、返回后清空可返回状态、顶层导航清空返回栈。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

验证：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
```

结果：`BUILD SUCCESSFUL`。当前本机 `adb devices` 未发现连接设备，因此未能抓取真机 logcat；真机复核重点是 Android push 页面点击系统返回键后回到来源页，顶层页系统返回仍按 Android 默认行为退出。

证据：

- app-shell 返回状态：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/AppNavigationState.kt`
- app-shell 返回处理槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- Android mobile 注入：`app/android-mobile/src/main/kotlin/me/paxton/yanamix/MainActivity.kt`
- Android TV 注入：`app/android-tv/src/main/kotlin/me/paxton/yanamix/MainActivity.kt`
- 回归测试：`shared/app-shell/src/commonTest/kotlin/me/paxton/yanamix/appshell/navigation/AppNavigationStateTest.kt`

<!-- v1.55: 记录 Android 返回栈 removeLast runtime 崩溃修复与字节码验证。 -->
##### v1.55（2026-06-22）

状态：修复 v1.54 后仍崩溃的真实根因。用户提供 logcat 证明页面内返回按钮和系统返回都会崩在 `AppNavigationState.goBack(AppNavigationState.kt:38)`；反汇编 Android class 后确认 `backStack.removeLast()` 被编译为 `java/util/List.removeLast()`，Android 运行时不保证该方法存在，因此主线程抛出未捕获异常并强退。

已完成范围：

- 将 `backStack.removeLast()` 改为 `backStack.removeAt(backStack.lastIndex)`，保留同样的“弹出最后一个 route”语义。
- 保留 v1.54 的 Android 系统返回接入；本次修复同时覆盖系统返回和页面内统一返回按钮，因为二者最终都调用 `AppNavigationState.goBack()`。
- 增加代码注释说明为何不能使用 `removeLast()`，避免后续重构重新引入 Android runtime 不兼容调用。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

验证：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:compileAndroidMain
```

随后反汇编 `AppNavigationState` 并断言输出不包含 `java/util/List.removeLast`，结果：

```text
PASS: AppNavigationState.goBack does not call java/util/List.removeLast
```

完整回归：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
```

结果：`BUILD SUCCESSFUL`。真机仍需复核点击页面内返回按钮与系统返回键均不再崩溃。

### 5.5 P4：核心浏览页面 UI 重构

任务：

- `Library`：
  - 媒体 rail / grid 全部走 wrapper。
  - compact 使用纵向 section + 横向 rail；desktop/tablet 使用更高信息密度布局；TV 预留大海报横向排布局。
  - 媒体卡只暴露一个主点击单元，二级动作进入详情或统一 action menu。
- `Search`：
  - 搜索输入、scope 切换、结果列表/网格走 wrapper。
  - 当前 server / 聚合搜索的 UI 入口与导航语义保持清晰，不改变当前激活 server。
- `Details`：
  - 详情 hero、播放按钮、收藏按钮、剧集列表、元数据区重新组织。
  - 收藏功能作为 Stage 8 follow-up 落地时，状态和写入经 data/domain/datasource-api 边界，不在 UI 写 `if (emby)`。
  - 外部 ID 等诊断性信息默认放入低优先级区域，不抢主要观看路径。

完成标准：

- 三个页面在 compact、expanded、desktop profile 下都有可扫描布局。
- TV layout 入口存在，但完整遥控器焦点体验不作为本阶段完成标准。
- Details 收藏动作具备明确 loading/error/success 表达。

#### 5.5 执行留痕

<!-- v1.40: 记录 P4 核心浏览页面 UI 重构实现结果与验证证据。 -->
##### v1.40（2026-06-18）

状态：P4 核心浏览页面 UI 重构已完成。范围包含 Library / Search / Details 三个页面的 wrapper 迁移、布局重整、收藏功能全栈落地；未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界。

已完成范围：

- **收藏功能全栈建模**（Stage 8 follow-up）：
  - domain：`MediaDetail` 新增 `isFavorite: Boolean = false`；`MediaRepository` 新增 `setFavorite(ref, favorite)`。
  - datasource-api：`MediaDatasource` 新增 `setFavorite(session, ref, favorite)`。
  - emby：`EmbyEndpoint` 新增 `userFavoriteItem`；`EmbyDatasource` 实现 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`；`toMediaDetail` mapper 从 `UserData.IsFavorite` 解析。
  - data：`RealMediaRepository` 实现 `setFavorite`，经 datasource 边界转发；`FakeMediaRepository` 补充空实现。
  - 同步更新所有受影响的测试 fixture（domain contract、emby placeholder/details、data fake datasource、playback use case、server repository test）。
  - 收藏请求不经过 UI 层的 `if (emby)` 判断，状态与写入经 domain/data/datasource-api 边界。

- **Library 页面重构**：
  - `LazyColumn` → `YanamixList`，`LazyRow` → `YanamixMediaRail`。
  - 媒体卡点击 `.clickable { }` → `YanamixActionSurface`，统一承载点击、enabled、语义描述与后续 focus 入口。
  - 内边距改用 foundation theme spacing tokens（`spacingL` / `spacingS`）。

- **Search 页面重构**：
  - `OutlinedTextField` → `YanamixTextField`（搜索输入框）。
  - `LazyColumn` + `.clickable` 搜索结果行 → `YanamixList` + `YanamixActionSurface`。
  - 内边距改用 foundation theme spacing tokens。

- **Details 页面重构**：
  - 布局重组：Hero（poster + 元数据）、操作按钮行（播放 + 收藏）、简介、季/集列表、外部 ID 诊断区。
  - 播放操作与收藏操作并排呈现为 `YanamixButton` + `YanamixTonalButton`。
  - 剧集列表按钮 `YanamixActionSurface` 替代 `YanamixButton`，单集长文本适应。
  - `DetailsStateHolder` 新增 `toggleFavorite()` / `clearFavoriteError()`；`DetailsUiState.Content` 增加 `favoriteError` 字段，错误显式展示不伪装成功。
  - 外部 ID 区使用 `onSurfaceVariant` 淡化处理，不竞争主要观看路径。

验证：

- Windows Gradle 全平台编译 + 测试：
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  $env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:library:allTests :shared:feature:search:allTests :shared:feature:details:allTests :shared:app-shell:allTests :shared:domain:allTests :shared:data:allTests :datasource:emby:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL`。

- 边界扫描：Library / Search / Details feature 模块无残留裸 M3 交互组件 (`OutlinedTextField` / `Button` / `Card` 等)、无 `.clickable` 调用、无裸 `LazyColumn` / `LazyRow`。

- 本轮未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

证据：

- domain model：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaDetail.kt`
- repository contract：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/MediaRepository.kt`
- datasource contract：`datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/MediaDatasource.kt`
- emby endpoint：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/http/EmbyEndpoint.kt`
- emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`
- emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`
- real repository：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/RealMediaRepository.kt`
- Library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- Search screen：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`
- Details screen：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`
- Details state holder：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsStateHolder.kt`
- Details UI state：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsUiState.kt`

<!-- v1.41: Details hero 布局重排，海报/名称/元数据/简介预览上移叠加到 hero 下边缘。 -->
##### v1.41（2026-06-19）

状态：Details 页面 hero 区域布局重排完成。属于 P4 范围内小变更，未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界、未触及模块边界或数据流，不建 ADR。

已完成范围：

- hero 高度比例由屏幕高度 35% 提高到 55%，为叠加内容留出空间。
- 海报、名称、年份/时长元数据、类型、简介预览从 hero 下方独立区上移，叠加到 hero 下边缘（`align(Alignment.BottomStart)`），带 start/end inset + spacingL 内边距。
- hero 内简介预览限制 3 行并 `TextOverflow.Ellipsis` 截断；完整简介仍保留在 hero 下方独立"简介"区，不截断。
- 渐变遮罩起点由 `size.height * 0.5f` 上移到 `size.height * 0.35f`，改为三段渐变（透明 → background 0.6 alpha → 完全 background），保证 hero 下边缘足够暗以承载叠加文字。
- 叠加层文字颜色显式指定浅色：标题 `Color.White`，元数据/类型 `Color.White.copy(alpha = 0.7f)`，简介预览 `Color.White.copy(alpha = 0.85f)`，避免 `onSurfaceVariant` 在暗背景上不可读。
- hero 内海报改用 `AsyncMediaImage` 直接构建 100×150dp 圆角框（沿用 `cornerRadiusM`），避免 `MediaPoster` 空 title 占位影响贴底对齐；海报图源优先 Primary，回退 Backdrop。
- 播放/收藏按钮行保留在 hero 下方，位置不变；收藏错误提示、季/集列表、外部 ID 区不变。

验证：

- Windows Gradle 编译 + details 模块测试：
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  $env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
  .\gradlew.bat :shared:feature:details:allTests :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin
  ```
  结果：`BUILD SUCCESSFUL in 22s`；仍输出既有 Skiko / Coil 版本兼容 warning，本轮未处理该既有依赖告警。

- 运行期需在 Windows / Android 实跑确认：hero 区域明显加高且海报/名称/元数据/简介预览叠加在下边缘；渐变遮罩在 backdrop 场景与 primary blur 兜底场景下都保证文字可读；简介预览超 3 行显示省略号；播放/收藏按钮行仍在 hero 下方；完整简介区内容完整不截断；竖屏/横屏形态下 hero 比例都合理（横屏 55% 高度若偏高，后续按小变更补 `OrientationUi` 分支）。

- 本轮未新增超时、长度上限（3 行省略号为 UI 呈现约束，非数据截断）、条数上限、重试上限、截断、降级或静默回退逻辑。

证据：

- Details screen：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

<!-- v1.45: 记录详情页布局重构与轨道选择持久化全栈实现结果与验证证据（对应 commit 24a0add，补 PLAN.md 第 93 行要求的执行留痕）。 -->
##### v1.45（2026-06-20）

状态：详情页布局重构与轨道选择持久化全栈实现已完成（commit `24a0add`）。架构决策见 ADR-0023，领域术语见 `CONTEXT.md`，计划见根 `PLAN.md`。本块为该实现提交补登执行留痕——实现提交本身只新增了 `PLAN.md` 与一行 `stage-follow-ups.md`，未在阶段计划留痕，此处补齐。范围跨 domain / datasource / data / playback-resolver / video-player 公共契约 / feature，未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界、未改变 `AppRoute.Player(ref, resume)` 路由参数契约。

已完成范围：

- **Domain（additive）**：
  - `MediaDetail` 新增 `contentRating` / `communityRating` / `genres`。
  - `SeasonSummary` 新增 `images`(Primary) / `overview`；`EpisodeSummary` 新增 `images`(Primary) / `overview` / `watchedState`。
  - `WatchedState` 新增 `lastPlayedDate`（续播目标判定）。
  - 新增 `UserTrackSelection` 与 `TrackSelectionRepository` 契约。
- **Emby datasource**：
  - DTO 新增 `OfficialRating` / `CommunityRating` / `Genres`。
  - mapper 映射分级 / 评分 / 标签、季集 Primary 图与简介、集 `watchedState` 与 `lastPlayedDate`（ISO-8601 解析失败按缺失处理，不伪造时间）。
- **Playback resolver**：`resolve` 增 `userSelection` 参数——非空直接覆盖选轨，空则走「语言偏好 > isDefault」。
- **video-player 公共契约**：`PlayerEvent.TracksChanged` 新增 `origin: TrackChangeOrigin` 与 `containsUnmappedTracks`；新增 `TrackChangeOrigin` 枚举；backend-fake 同步；backend-mpv 内部完成 ordinal→datasource id 反向映射，查不到则标记 `containsUnmappedTracks`。
- **Data 层**：新增 `RealTrackSelectionRepository`（SettingsStore JSON，key=`serverId + userId`）、`RealResolvePlaybackTargetUseCase`；`DataModule` 注册，Fake 实现供预览 / 测试；`PlaybackUseCase` 新增 `resolvePlayback`（不开会话、读选轨预览）。
- **Feature**：
  - `DetailsScreen` 重排：hero 叠加 Logo / 标题、分级·年份·评分、标签流式排布、播放按钮（进度填充）+ 分割线 + 视频 / 音频 / 字幕选择器、集卡片（缩略图 + 时长 + 播放态 + 进度 + 剩余时间）在季卡片上方、按选中季联动简介。
  - `DetailsStateHolder` 接入续播目标解析、切季联动、轨道预览与持久化、`resolvePlayback` 失败显式报错（不伪造空轨道）。
  - `PlayerPlaybackEventBridge` 仅在 `origin == User` 且无 unmapped 时回写选轨。
  - `App.kt` / `DetailsRoute` / `PlayerRoute` DI 全链路接线。

验证（依据实现提交 `24a0add` 的收尾验证记录）：

- 以下模块 `allTests` 全绿：`:shared:domain`、`:datasource:emby`、`:shared:playback:playback-resolver`、`:shared:data`(playback)、`video-player-api` / `-mpv` / `-fake`、`:shared:feature:details`、`:shared:feature:player`。
- 收尾验证暴露两处陈旧断言并修复（生产代码本身正确）：`EmbyDatasourceDetailsTest` 改为比较 `Instant` 值而非 `toString()` 原始字符串；`MpvMediaLoadingAndControlTest` 改为先 `filterIsInstance` 再 `take(2)`（User 源 `TracksChanged` 为 load 后第 5 个事件，原 `take(4)` 会丢弃）。
- `DataModuleTest` 为计划改动前干净 HEAD 即存在的失败（`CachingMediaRepository` 绑定需 `PlatformServices`，测试未更新），与本实现无关，已登记到 `stage-follow-ups.md` Stage 8。
- 本轮未新增无依据的超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

证据：

- 计划：根 `PLAN.md`；ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`；术语：根 `CONTEXT.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/UserTrackSelection.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/TrackSelectionRepository.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaDetail.kt`、`SeasonSummary.kt`、`EpisodeSummary.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/WatchedState.kt`
- emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`、DTO：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/dto/EmbyItemDtos.kt`
- resolver：`shared/playback/playback-resolver/src/commonMain/kotlin/me/paxton/yanamix/playback/resolver/DefaultPlaybackResolver.kt`、`PlaybackResolver.kt`
- video-player 契约：`shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/TrackChangeOrigin.kt`、`PlayerEvent.kt`；mpv：`MpvEventAdapter.kt`、`MpvMediaLoader.kt`、`MpvMediaPlayer.kt`
- data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealTrackSelectionRepository.kt`、`RealResolvePlaybackTargetUseCase.kt`、`ResolvePlaybackTargetUseCase.kt`、`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/DataModule.kt`
- feature：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`、`DetailsStateHolder.kt`、`DetailsPlaybackTarget.kt`、`DetailsUiState.kt`、`shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerPlaybackEventBridge.kt`

<!-- v1.46: 记录详情页四项体验修复的实现结果与验证证据。 -->
##### v1.46（2026-06-20）

状态：详情页四项体验修复已完成。该变更在 P4 Details 范围内调整 UI 呈现，并对 Source（版本）选择补充 additive 契约字段；因涉及 domain / datasource-api / data / playback-resolver / video-player-api / feature 的数据流与接口字段扩展，按中变更处理：已更新 ADR-0023 与本 Stage Plan Revision History，不改变 Stage 8 目标、不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界，也不改变 `AppRoute.Player(ref, resume)` 路由参数契约。

已完成范围：

- **Hero Logo**：`MediaImageKind` 新增 `LogoLight`；Emby `LogoLightColor` 映射到浅色 Logo；`DetailsHeroBackdrop` 按 `colorScheme.background.luminance()` 在普通 Logo / 浅色 Logo 间选择，并用 `heroHeight` / `maxWidth` 约束自适应尺寸，替代固定 320x96。
- **播放按钮**：`PlayButton` 改为单一胶囊 `Box` 自绘，进度填充在同一裁剪容器内显示，避免旧实现中进度层被不透明 Button 遮挡以及胶囊 / 圆角矩形叠加。
<!-- v1.107：详情页 logo 下方按钮行新增「标记已看」按钮（接 MediaUserDataUseCase.markWatched/markUnwatched，作用于 playbackTargetRef，与播放按钮同集），并将版本/音轨/字幕三分离选轨器合并为单个三分胶囊（TrackSegmentedPicker，无数据段隐藏）；属小变更，见 Revision History v1.107。 -->
<!-- v1.108：详情页剧集点击改为“未选中先切换内容、已选中再播放”，简介/播放按钮/选轨器跟随当前预览目标快速淡入淡出；无继续观看目标时默认无集选中但预览第一季第一集，点击季显示季简介并预览该季继续观看集或第一集；选中集卡增加 primary 边框；选轨/播放信息请求抽取通用 RetrySpec 并自动退避重试，达到上限后页面不显示错误文案但状态保留错误并显示不可用态。属 Details 交互与 UI 请求策略小/中变更，不改变 route、导航契约或 datasource/domain 契约，见 Revision History v1.108。 -->
- **Source（版本）选择器**：删除实际难以出现的视频轨选择器门控，改为列出 `PlayerMedia.sources`；`UserTrackSelection.preferredSourceId` 持久化所选 Source，`RealPlaybackUseCase` 经 `PlaybackPreference.preferredSourceId` 传给 resolver，resolver 将匹配 source 排到首位；视频流 `title` / `bitRate` / `videoRange` 从 Emby DTO 透传到 datasource-api 与 video-player-api，用于 Source 选项展示。
- **简介位置与全文**：简介移到操作行下方、剧集列表上方；页面内展示为 4 行预览，点击后用 `ModalBottomSheet` 展示完整简介。该 4 行限制是可见 UI 预览约束，不截断数据、不影响播放/持久化路径，完整内容仍可访问。
- **研究文档**：新增 `docs/research/danmaku-engine-integration.md` 记录弹幕引擎集成调研，作为后续讨论材料，不改变本次 Details 交付范围。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:details:allTests :datasource:emby:desktopTest :shared:domain:allTests :shared:playback:playback-resolver:allTests
  ```
- 结果：`BUILD SUCCESSFUL`（验证记录见根 `PLAN.md` 与本次 fix report）。
- 追加文档检查：`git diff --cached --check` 未发现暂存区空白错误。
- 本轮未新增超时、条数上限、重试上限、静默降级或隐藏兜底；UI 预览行数与选择器标签单行省略只影响可视呈现，不改变合法内容的数据链路。

证据：

- 计划：根 `PLAN.md`
- ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`
- fix report：`docs/fix-reports/stage-8-details-four-experience-fixes.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaImage.kt`、`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/UserTrackSelection.kt`
- datasource：`datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/DatasourcePlayback.kt`、`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/dto/EmbyPlaybackDtos.kt`、`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`、`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyPlaybackMapper.kt`
- data / resolver：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealPlaybackUseCase.kt`、`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealTrackSelectionRepository.kt`、`shared/playback/playback-resolver/src/commonMain/kotlin/me/paxton/yanamix/playback/resolver/DefaultPlaybackResolver.kt`
- feature / video-player：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`、`DetailsStateHolder.kt`、`DetailsUiState.kt`、`DetailsRoute.kt`、`shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/PlayerTrack.kt`

<!-- v1.47: 记录详情页演职人员卡片与 MediaDetail credits 数据链路。 -->
##### v1.47（2026-06-20）

状态：详情页“季”下方演职人员卡片已完成。该变更在 P4 Details 范围内补充详情信息展示，并新增 `MediaDetail.credits` / `MediaCredit` 通用字段；因涉及 domain / datasource / data fake / feature 的数据流与接口字段扩展，按中变更处理：已更新 ADR-0023、本 Stage Plan Revision History 与 Emby 协议文档，不改变 Stage 8 目标、不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界，也不改变 `AppRoute.Player(ref, resume)` 路由参数契约。

已完成范围：

- **Domain**：`MediaDetail` 新增 `credits: List<MediaCredit>`，`MediaCredit` 承载姓名、职责、类别与可选头像，默认空列表兼容既有调用方。
- **Emby datasource**：`EmbyBaseItemDto` 增加 `People` / `EmbyPersonDto`；详情读取按协议文档使用 `GET /Users/{UserId}/Items?Ids=...&Fields=...,People&EnableUserData=true`，不把 `Fields=People` 猜测性挂到 `/Users/{UserId}/Items/{Id}`；mapper 将 `Name / Role / Type / PrimaryImageTag` 映射为通用 `MediaCredit`。
- **Fake data**：补充 fake `MediaDetail.credits`，无真实服务器时也能查看新卡片行。
- **Details UI**：在“季”横排卡片下方新增“演职人员”横排；电影没有“季”时仍在详情信息流中展示该区块；无头像人物显示“无图”占位，不伪造图片。
- **文档**：ADR-0023 补充“详情演职人员映射”；`docs/protocols/01-emby.md` 记录 Stage 8 People 字段读取路径。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:emby:allTests :shared:data:compileKotlinDesktop :shared:feature:details:allTests --console=plain
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --console=plain
  git diff --check
  ```
- 结果：两条 Gradle 命令均 `BUILD SUCCESSFUL`；`git diff --check` 无空白错误，仅提示 Windows 工作区 LF/CRLF 转换 warning。
- 本轮未新增超时、条数上限、重试上限、文本长度截断、静默降级或隐藏兜底。

证据：

- ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`
- Emby 协议：`docs/protocols/01-emby.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaDetail.kt`、`MediaCredit.kt`
- datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`、`dto/EmbyItemDtos.kt`、`mapper/EmbyMediaMapper.kt`
- data fake：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/fake/FakeRepositories.kt`
- feature：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

<!-- v1.48: 记录应用展示语言占位与演职人员标签语言来源。 -->
##### v1.48（2026-06-20）

状态：设置页应用语言占位与演职人员标签语言来源已完成。该变更在 P4/P5 范围内补充 Settings 与 Details 的共享应用展示语言入口，并新增 `AppDisplayLanguage` / `AppLanguageSettings`；因涉及 domain / settings feature / details feature 的数据流与接口字段扩展，按中变更处理：已更新 ADR-0023 与本 Stage Plan Revision History，不改变 Stage 8 目标、不新增 route、不修改顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- **Domain**：新增 `AppDisplayLanguage`、`AppDisplayLanguageOption` 与 `AppLanguageSettings`；当前 `lockedDisplayLanguage` 固定为 `SimplifiedChinese (zh-Hans)`，并列出常见应用语言选项。
- **Settings**：设置页新增“应用语言”行；弹窗展示常见语种，但所有应用语言选项禁用，当前选中“简体中文”，点击不会改变状态、不写入 `SettingsStore`。
- **Details**：演职人员 `category` 标签通过当前应用展示语言格式化；简体中文下显示 `演员 / 导演 / 编剧 / 制片 / 客串`，未知 category 保留原值。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :shared:feature:settings:allTests :shared:feature:details:allTests --console=plain
  ```
- 结果：`BUILD SUCCESSFUL`。
- 本轮未新增超时、条数上限、重试上限、文本长度截断、静默降级或隐藏兜底；“应用语言锁定简体中文”是本次用户明确要求的当前行为。

证据：

- ADR：`docs/adr/0023-stage-8-details-track-selection-and-layout.md`
- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/settings/AppDisplayLanguage.kt`
- settings：`shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/SettingsScreen.kt`、`SettingsStateHolder.kt`、`SettingsUiState.kt`
- details：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

<!-- v1.50: 媒体库卡片缩略图、缓存清理功能、字幕轨道语言摘要。 -->
##### v1.50（2026-06-21）

状态：媒体库分类栏缩略图、设置页缓存清理功能和详情页字幕轨道语言摘要已完成。变更跨 P4（Library / Details）与 P5（Settings），同时涉及 domain / datasource / data / foundation；未新增 route、未修改顶层目的地、未改变 ADR-0006 导航状态边界。

已完成范围：

- **Domain**：`LibrarySummary` 新增 `images: List<MediaImage>` 字段，支持媒体库级图片元数据。
- **Emby datasource**：
  - `EmbyDatasource.getLibraries` 请求新增 `EnableImages`、`EnableImageTypes`、`Fields=PrimaryImageAspectRatio,ImageTags` 参数。
  - `EmbyMediaMapper.toLibrarySummary` 新增 `imageUrlFactory` 参数并映射库图片。
- **Data 层**：
  - `CacheMappers.CachedLibrary.toDomain` 新增 images 参数并读取缓存图片。
  - `CachingMediaRepository.readCachedLibraries` 批量读取库图片缓存；`cacheLibraries` 写入库图片。
  - SQLDelight：`CacheMetadata.sq`、`CachedLibrary.sq`、`CachedMediaImage.sq`、`CachedMediaItem.sq`、`CachedQueryResult.sq` 新增 `deleteAll` 查询；`CachedLibrary`、`CachedMediaImage`、`CachedMediaItem` 新增 `countAll` 查询。
  - 新增 `CacheCleaner`：统一清理 SQL 缓存（事务内清空所有表）与 Coil 磁盘图片缓存，并提供 `totalSizeBytes()` 估算（图片磁盘缓存 + 数据库记录数 × 200B）。
- **App-shell**：
  - `DiskCache` 实例提升为 `remember` 级别，传入 `CacheCleaner` 构造。
  - `SettingsRoute` 注入 `cacheCleaner`。
- **Feature Library**：
  - `CategoryRail` 重构为带缩略图的卡片式布局（180dp × 100dp + 库名）；优先使用 Primary 图，无图时显示 `surfaceVariant` 占位背景。
- **Feature Details**：
  - 字幕轨道选择器使用 `subtitleLanguageCodeSummary` 显示语言代码摘要副标题。
  - `TrackOption` 新增 `subtitle` 字段。
  - 模块新增 `shared:ui:mediaselect` 依赖。
- **Feature Settings**：
  - 设置页新增「清理缓存」入口，显示当前缓存大小（格式化 B/KB/MB/GB）。
  - 点击弹出确认对话框，确认后异步清理并更新缓存大小显示。
  - `SettingsUiState.Content` 新增 `cacheSizeBytes` / `isClearingCache`。
  - `SettingsStateHolder` 新增 `clearCache()` 方法。
- **Foundation**：
  - `YanamixDropdownMenuItem` 新增 `subtitle` 参数，支持菜单项显示副标题（bodySmall / onSurfaceVariant）。
- **UI Mediaselect**：
  - `trackLanguageCodeSummary` / `subtitleLanguageCodeSummary` 由 `internal` 改为 `public`，供 `feature:details` 跨模块使用。

本轮未新增超时、条数上限、重试上限、文本长度截断、静默降级或隐藏兜底。`CacheCleaner.totalSizeBytes()` 使用记录数 × 200B 估算数据库大小，属于轻量近似，不引入硬编码数据限制。

证据：

- domain：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/LibrarySummary.kt`
- emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`、`mapper/EmbyMediaMapper.kt`
- data cache：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/cache/CacheCleaner.kt`、`CacheMappers.kt`
- data repository：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/CachingMediaRepository.kt`
- SQLDelight：`shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/*.sq`
- app-shell：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- library：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- details：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`
- settings：`shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/SettingsScreen.kt`、`SettingsStateHolder.kt`、`SettingsRoute.kt`、`SettingsUiState.kt`
- foundation：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixMenu.kt`
- mediaselect：`shared/ui/mediaselect/src/commonMain/kotlin/me/paxton/yanamix/ui/mediaselect/TrackLanguageCodeFormatter.kt`

##### v1.51（2026-06-22）

状态：**计划校准（未实现）**。媒体库分类浏览页（全部/类型/文件夹三 tab）与媒体列表页计划经 grilling + 实跑校准定稿，见 ADR-0025 与根 `PLAN.md`。实现完成后在此补执行留痕。

校准要点（grilling 5 项决策 + 实跑反转 1 项）：

- **Q1=A**：文件夹下钻把 folderId 当 `MediaQuery.libraryId` 传（复用 `ParentId` 语义），接受 `MediaId`/`LibraryId` 同为 `value class(String)` 的类型权衡。
- **Q2=B**：`Genre` 不带 `itemCount`（`BaseItemDto` 无 `ItemCounts` 字段，`api.ts:1491-1539` 只有 `RecursiveItemCount`/`ChildCount`）；类型卡片主标题只显类型名。
- **Q3=C**：`MediaListFilter` 定义在 domain，只装引用（`Genre(genreRef)` / `Folder(folderRef: MediaRef)`）；`LibraryBrowse(libraryId, libraryName)`、`MediaList(serverId, libraryId, title, filter)` 不传整个 model（遵守导航地图 line 37）。
- **Q4=A**：新建 `feature:library-browser` 模块（对齐 ADR-0024）；`build.gradle.kts` 砍 `:shared:data` 依赖，`MediaRepository` 从 app-shell 注入。
- **Q5=B（实跑反转 A'）**：`Filters=IsFolder` 经 nyamedia 实跑排除（库级返回 Series/Genre/Studio/Tag 等非子文件夹项），`IncludeItemTypes=Folder` 未验证；folder 列表走 `browse(libraryId, recursive=false)` + StateHolder 客户端过滤 `type==MediaType.Folder`，datasource 零改动。
- 缓存原则（泛化 ADR-0024）：列表/目录读缓存 12h SWR，单条详情不缓存；browse 缓存键扩展修复 `CachingMediaRepository.kt:74` 的键冲突。

<!-- v1.52: 记录媒体库分类浏览页实现、验证结果与缓存表兼容维护。 -->
##### v1.52（2026-06-22）

状态：媒体库分类浏览页与媒体列表页已实现。该实现落地 ADR-0025 与根 `PLAN.md` 的当前计划：点击媒体库卡片进入 `LibraryBrowse`，三 tab 展示全部媒体、类型和直接子文件夹；点击类型或文件夹进入单层 `MediaList`，媒体卡片继续跳转详情页。

已完成范围：

- Domain 增加 `Genre` / `GenreQuery` / `MediaListFilter`，`MediaQuery` 增加 `genreId` 与三态 `recursive`，`MediaRepository` 增加 `genres()`。
- Datasource API 与 Emby 实现增加 `/Genres` 读取，`/Users/{UserId}/Items` 查询支持 `GenreIds` 与三态 `Recursive`；`Recursive=null` 保留既有“由 libraryId 派生”行为。
- Data 层增加 `genres` 12h SWR 缓存、`CachedGenre` SQLDelight 表、browse 缓存键筛选维度扩展，以及旧缓存 DB 的 additive 表创建维护。
- 新增 `shared:feature:library-browser` 模块；模块只依赖 domain、foundation、adaptive 和 Compose，不依赖 `shared:data` 或 datasource 实现。
- App-shell 新增 `LibraryBrowse` 与 `MediaList` push 路由，并将媒体库首页卡片接入点击跳转；两个新路由仍归媒体库导航项选中态。
- 新增用户可见文本集中在 `AppLanguageSettings.lockedDisplayLanguage` 分支中；本次未新增无依据超时、长度上限、条数上限、重试上限、截断或静默回退逻辑。
- 缓存表兼容维护说明见 fix report：`docs/fix-reports/stage-8-library-browser-cache-schema.md`。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :datasource:emby:compileKotlinDesktop :shared:data:compileKotlinDesktop :shared:feature:library-browser:compileKotlinDesktop :shared:feature:library:compileKotlinDesktop :shared:app-shell:compileKotlinDesktop
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  .\gradlew.bat :shared:data:compileKotlinDesktop :shared:data:compileAndroidMain :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：上述命令均 `BUILD SUCCESSFUL`。
- 全量 `:shared:data:allTests` 仍受既有陈旧断言影响失败：`DataModuleTest.realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided` 仍按旧 `RealMediaRepository` 绑定断言，且未注入 `PlatformServices`；该问题已登记在 `docs/stage-follow-ups.md`，不属于本次功能实现引入。
- 边界扫描：`rg "if \(emby\)" shared/feature/library-browser`、`rg "projects.shared.data" shared/feature/library-browser/build.gradle.kts`、`rg "datasource|shared\.data" shared/feature/library-browser/src/commonMain/kotlin` 均无匹配。
- `git diff --check` 未发现空白错误，仅输出既有行尾转换 warning。

证据：

- 新页面模块：`shared/feature/library-browser/`
- 路由接线：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- domain 契约：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/`
- Emby 实现：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`
- 缓存实现：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/media/CachingMediaRepository.kt`
- cache schema 维护：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/cache/CacheSchemaMaintenance.kt`

<!-- v1.53: 按用户实跑反馈修正媒体库分类浏览卡片与返回布局。 -->
##### v1.53（2026-06-22）

状态：媒体库分类浏览页体验修正。该变更不新增 route、不改变导航栈语义；在 ADR-0025 范围内补充 `Genre.images` additive 字段，并统一三类浏览卡片与媒体库页面竖向卡片行为。

已完成范围：

- 全部 tab 与类型/文件夹下钻媒体列表的 `MediaQuery.mediaTypes` 调整为 `Movie` / `Series`，与媒体库首页保持一致。
- 全部、类型、文件夹及下钻媒体列表卡片均复用 `YanamixActionSurface` + `MediaPoster`，横向间隙使用媒体库页面同一 `spacingS`。
- 卡片点击和悬停范围限制到 `posterWidth`，避免 LazyGrid 单元格右侧空白区域被一并高亮。
- 类型卡片使用 `Genre.images` 展示服务器返回图片，主标题只显示类型名；文件夹卡片使用 `MediaItem.images`，主标题只显示文件夹名。
- 删除 `feature:library-browser` 内自建文字返回按钮，保留 app-shell 统一左箭头返回入口；页面标题放到返回箭头下方，与诊断信息页面的标题位置关系一致。
- ADR-0025 同步修订：记录 `Genre.images`、服务器类型图片映射、电影/剧集过滤范围和卡片复用要求。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :datasource:emby:compileKotlinDesktop :shared:data:compileKotlinDesktop :shared:feature:library-browser:compileKotlinDesktop :shared:app-shell:compileKotlinDesktop
  .\gradlew.bat :shared:data:compileAndroidMain :shared:feature:library-browser:compileAndroidMain :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  .\gradlew.bat :datasource:emby:allTests
  .\gradlew.bat :shared:feature:library-browser:allTests
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 复核 `.\gradlew.bat :shared:data:allTests`：仍失败于既有 `DataModuleTest.realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided`，原因是陈旧断言与缺少 `PlatformServices` 注入；该问题已登记在 `docs/stage-follow-ups.md`，与本轮卡片/图片/返回布局修正无关。
- 边界扫描：`rg "if \(emby\)" shared\feature\library-browser`、`rg "projects.shared.data" shared\feature\library-browser\build.gradle.kts`、`rg "datasource|shared\.data" shared\feature\library-browser\src\commonMain\kotlin` 均无匹配。
- `git diff --check` 未发现空白错误，仅输出既有 LF/CRLF 行尾转换 warning。

<!-- v1.77: 搜索页结果体验增强实现落地。 -->
##### v1.77（2026-06-26）

状态：搜索页范围选项、人物结果、筛选 / 排序 / 展示样式已完成。该变更按 ADR-0028 作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `SearchQuery` 增加 `includePeople`，`MediaRepository` / `MediaDatasource` 增加兼容旧 `search()` 的 `searchResults()` union 结果接口。
- `MediaItem` 增加 `contentRating` / `tags`，`MediaImageKind` 增加 `Banner`；Emby mapper 映射 `OfficialRating`、`Tags` 与 `ImageTags.Banner`。
- Emby 搜索在媒体范围开启时使用 Items 搜索，在演员范围开启时使用 `/Persons`，人物结果点击进入既有 `PersonDetailsRoute`。
- 搜索页新增电影 / 剧集 / 演员范围勾选、筛选底部弹窗、排序底部弹窗、展示样式底部弹窗；展示样式写入 `SettingsStore`。
- 新增 UI 文案集中通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:search:allTests :datasource:emby:allTests
  .\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :shared:data:allTests :datasource:emby:allTests :shared:feature:search:allTests :shared:app-shell:compileKotlinMetadata
  .\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.78: 搜索页输入完成触发搜索。 -->
##### v1.78（2026-06-26）

状态：搜索页移除输入框旁的独立搜索按钮，改为输入框键盘 Search / Done 完成提交时调用既有搜索动作。该变更只调整搜索页交互与 foundation 输入框参数透出，不新增 route、不改变搜索数据契约、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `YanamixTextField` additive 透出 `KeyboardOptions` 与 `KeyboardActions`，供页面配置输入完成动作。
- `SearchHeader` 使用 `ImeAction.Search`，并在 Search / Done 键盘动作中调用既有 `onSearch`。
- 移除搜索页显式搜索按钮及其已无使用场景的新增文案字段。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:compileKotlinMetadata :shared:feature:search:allTests
  .\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.79: 搜索结果横版/横幅网格与剧集总集数角标。 -->
##### v1.79（2026-06-26）

状态：搜索页背景横版卡片和横幅卡片已从列表改为网格卡片布局；剧集搜索结果卡片右上角显示总集数。该变更按 ADR-0028 修订作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `SearchDisplayStyle.BackdropCards` 与 `SearchDisplayStyle.BannerCards` 改走 `YanamixMediaGrid`，分别用不同最小单元宽度控制卡片大小与每行列数。
- `MediaItem` 增加可选 `episodeCount`，Emby mapper 将剧集 `BaseItemDto.ChildCount` 映射为该字段。
- 搜索页卡片右上角新增剧集总集数角标；新增文案通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- Emby datasource 测试覆盖搜索结果中剧集 `ChildCount` 到 `episodeCount` 的映射。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:domain:allTests :datasource:emby:allTests :shared:data:allTests :shared:feature:search:allTests
  .\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`；Android 编译仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.80: 搜索结果卡片标题移到卡片下方。 -->
##### v1.80（2026-06-26）

状态：搜索页媒体卡片、背景横版卡片和横幅卡片的主副标题已从卡片内部移到卡片下方，并居中显示。该变更只调整搜索页结果卡片展示，不新增 route、不改变数据契约、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- 媒体卡片不再通过 `MediaPoster` 在卡片内绘制主副标题，改为卡片下方统一标题区。
- 背景横版卡片与横幅卡片移除图片底部标题遮罩，主副标题改为卡片下方居中显示。
- 剧集总集数角标仍保留在卡片右上角。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.81: 搜索页空输入搜索建议。 -->
##### v1.81（2026-06-26）

状态：搜索页用户未输入搜索词时，结果区域展示由服务器接口获取的只含文本搜索建议；建议以不等大文本气泡网格显示，点击建议后填入搜索词并触发既有搜索。该变更按 ADR-0028 修订作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- `MediaRepository` / `MediaDatasource` 增加 `searchSuggestions(SearchSuggestionQuery)`，不支持的数据源显式返回 `Unsupported`。
- `RealMediaRepository` 与 `CachingMediaRepository` 转发当前服务器 session 下的搜索建议请求。
- Emby datasource 使用 `GET /Search/Hints?SearchTerm=&UserId=...`，从 `SearchHints[].MatchedTerm` / `Name` 映射文本建议。
- 搜索页 `Idle` 状态加载并展示建议气泡；建议气泡只展示文本，点击后进入既有搜索结果链路。
- 新增 UI 文案集中通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- `.\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :shared:data:allTests :datasource:emby:allTests :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`；Android 编译仍输出既有 `kotlinx.io.IOException` deprecation warning 与 app-shell `ExperimentalCoilApi` opt-in warning。

<!-- v1.82: Emby 搜索建议响应形态修复。 -->
##### v1.82（2026-06-26）

状态：修复进入搜索页时，Emby `/Search/Hints?SearchTerm=&UserId=...` 返回原始数组 `[]` 导致 datasource 按对象包装解码失败的问题。Emby 搜索建议响应现在接受 `SearchHintResult.SearchHints[]` 对象包装和原始 `SearchHint[]` 数组两种成功形态；原始空数组映射为空建议列表，未知 JSON 形态仍显式返回 `ResponseFailure`。

已完成范围：

- `EmbyDatasource.searchSuggestions()` 先解析为 `JsonElement`，再按 `JsonObject` / `JsonArray` 分支解码搜索建议。
- 新增 `searchSuggestionsAcceptsRawArrayResponse` 回归测试覆盖真实服务器返回 `[]` 的场景。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；`[]` 作为已观察到的成功响应形态处理。

验证：

- `.\gradlew.bat :datasource:emby:allTests`
- 结果：`BUILD SUCCESSFUL`；仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.83: 空输入搜索建议可见性修复。 -->
##### v1.83（2026-06-26）

状态：修复搜索页未输入状态不显示搜索建议的问题。根因是 Emby `/Search/Hints?SearchTerm=&UserId=...` 对空 `SearchTerm` 可成功返回原始空数组 `[]`，v1.82 仅避免崩溃并把它映射为空建议，导致页面回到“输入关键词”空态。当前实现保留 `/Search/Hints` 作为第一来源；当该端点成功但建议为空时，改从同一服务器的 `/Users/{UserId}/Items/Latest` 读取 Movie / Series 标题作为未输入状态建议文本。

已完成范围：

- `EmbyDatasource.searchSuggestions()` 在 hints 非空时仍直接使用 `MatchedTerm` / `Name`。
- 当 hints 成功但为空时，调用 `/Users/{UserId}/Items/Latest` 并从返回的媒体 `Name` 映射建议文本；该分支只在空 hints 时触发。
- 新增 `searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty` 回归测试覆盖真实 `[]` 后仍展示服务器建议的场景。
- 该修复不改变搜索框输入行为，不新增输入联想弹窗，不改变搜索页路由或顶层导航。

新增受控分支说明：

- 触发条件：`/Search/Hints?SearchTerm=&UserId=...` 请求成功，但返回空建议列表。
- 目的：满足“用户未输入搜索词时，在搜索结果区域显示服务器获取的建议”需求。
- 影响范围：仅 Emby datasource 的 `searchSuggestions()`；失败时仍返回真实 datasource failure，不伪装成功空结果。
- 测试方式：`searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty` 使用 `[]` + `/Users/{UserId}/Items/Latest` fixture 验证建议文本。

验证：

- `.\gradlew.bat :datasource:emby:allTests`
- 结果：`BUILD SUCCESSFUL`；仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.84: 搜索建议预取批量与懒网格。 -->
##### v1.84（2026-06-26）

状态：搜索页未输入状态的建议内容偏少，根因是空 `/Search/Hints` 后回退到 `/Users/{UserId}/Items/Latest` 时未显式携带 `Limit`，会落入 Emby 服务端较小默认返回量；同时 UI 使用 `FlowRow` 一次性组合全部建议，不是按屏幕可见范围懒加载。当前实现将 Latest 回退请求改为 `Limit=100` 的预取批量，并将建议气泡展示改为 `LazyVerticalGrid`，由 Compose 按当前窗口可见区域组合和追加建议项。

已完成范围：

- `EmbyDatasource.searchSuggestions()` 的空 hints 回退分支请求 `/Users/{UserId}/Items/Latest` 时显式使用 `PageRequest(limit = 100)`。
- `SearchSuggestionGrid` 从 `FlowRow` + `verticalScroll` 改为 `LazyVerticalGrid(GridCells.Adaptive(minSize = 128.dp))`，保持只含文本的气泡样式和点击触发搜索行为。
- `searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty` 补充断言 Latest 请求包含 `Limit=100`。

新增受控限制说明：

- 触发条件：仅 `/Search/Hints?SearchTerm=&UserId=...` 成功但返回空建议，需要使用 Latest 作为第二来源时触发。
- 目的：避免省略 `Limit` 时 Emby 采用服务端小默认值，无法填充桌面或大屏搜索建议区。
- 影响范围：仅未输入搜索词的建议预取请求；不是对搜索结果或服务器响应后的客户端静默截断。
- 测试方式：Emby datasource 单测验证请求 URL 携带 `Limit=100`。

验证：

- `.\gradlew.bat :datasource:emby:allTests :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`；仍输出既有 `kotlinx.io.IOException` deprecation warning。

<!-- v1.85: 搜索建议紧凑文本气泡。 -->
##### v1.85（2026-06-26）

状态：修复搜索页未输入建议气泡间距过大的视觉问题。v1.84 的 `LazyVerticalGrid(GridCells.Adaptive(minSize = 128.dp))` 会让每个短文本气泡占用固定列宽，并在行列之间留下网格空白；该展示方式已废弃 / Superseded by v1.85。当前实现改回紧凑 `FlowRow`，但明确气泡文本单行展示、不换行，气泡之间 x/y 方向间距为 0，使每个气泡只按文本内容和既有内边距决定宽度与高度。

已完成范围：

- `SearchSuggestionGrid` 从固定单元宽度的 `LazyVerticalGrid` 改为 `FlowRow` + `verticalScroll`。
- 气泡文本设置 `maxLines = 1`、`softWrap = false`，避免长文本换行导致高度变化。
- 气泡之间 `horizontalArrangement` / `verticalArrangement` 使用 `Arrangement.spacedBy(0.dp)`，消除固定网格列空隙。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑；`Limit=100` 预取批量沿用 v1.84 已记录依据。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.86: 搜索范围状态按钮。 -->
##### v1.86（2026-06-26）

状态：搜索页顶部电影 / 剧集 / 演员范围选项从勾选框行改为靠左排列的状态按钮。选中项使用主题高亮容器，未选中项使用普通 surface + outline，不显示勾选框，也不再通过 `Modifier.weight(1f)` 三等分占满一整行。该变更只调整搜索范围控件视觉与布局，不改变 `SearchOptions` 状态模型、至少保留一个范围开启的约束、搜索请求参数或搜索页导航边界。

已完成范围：

- `SearchHeader` 使用 `SearchScopeButton` 渲染电影 / 剧集 / 演员三个范围选项。
- `SearchScopeButton` 复用 `YanamixActionSurface`，选中时高亮，未选中时仅普通轮廓。
- 范围选项 `Row` 保持靠左排列，按钮按文本内容自身宽度布局。
- 本次未新增用户可见文本，未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.87: 搜索建议气泡云居中与间距。 -->
##### v1.87（2026-06-26）

状态：搜索页未输入建议气泡云从左对齐的零间距紧贴排列调整为每行居中排列，并使用既有 `spacingS` 作为 x/y 方向的轻量间距。v1.85 关于废弃固定列懒网格、保留文本单行和宽度随内容变化的决策继续有效；其中 `Arrangement.spacedBy(0.dp)` 的零间距细节已废弃 / Superseded by v1.87。

已完成范围：

- `SearchSuggestionGrid` 的 `FlowRow.horizontalArrangement` 改为 `Arrangement.spacedBy(spacingS, Alignment.CenterHorizontally)`。
- `SearchSuggestionGrid` 的 `FlowRow.verticalArrangement` 改为 `Arrangement.spacedBy(spacingS)`。
- 气泡仍只显示单行文本，宽度仍由文本内容和既有内边距决定。
- 本次未新增用户可见文本，未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- 结果：均 `BUILD SUCCESSFUL`。

<!-- v1.88: 搜索筛选项服务器级读取与二级多选。 -->
##### v1.88（2026-06-26）

状态：搜索页筛选弹窗已按服务器级筛选项和二级多选交互更新。类型、标签、年份、官方分级选项通过当前服务器 datasource 读取；点击对应筛选行后打开多选窗口，选择完成后已选项以标签文本显示在该行下方。该变更按 ADR-0028 修订作为 Stage 8 中变更落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界。

已完成范围：

- 新增 domain `SearchFilterOptions` / `SearchFilterOptionsQuery`，并在 `MediaRepository`、`MediaDatasource`、`RealMediaRepository`、`CachingMediaRepository` 和 fake repository 中接入。
- 已废弃 / Superseded：Emby datasource 使用 `/ItemTypes` 读取筛选“类型”。当前有效方案见 v1.90。
- Emby datasource 使用 `/Tags`、`/Years`、`/OfficialRatings` 读取服务器级筛选项，携带 `UserId`、`Recursive=true`、`IncludeItemTypes=Movie,Series`。
- Emby mapper 将 `UserData.IsFavorite` 映射到 `MediaItem.isFavorite`，搜索页收藏筛选基于当前结果集执行。
- 搜索筛选弹窗保留播放状态下拉和收藏开关；类型、标签、年份、官方分级行点击进入二级多选窗口，已选内容以标签展示在行下方。
- 新增 UI 文案通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :shared:data:allTests :datasource:emby:allTests :shared:feature:search:allTests`
- `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`
- `git diff --check`
- 结果：Gradle 命令均 `BUILD SUCCESSFUL`；`git diff --check` 无空白错误，仅输出既有 CRLF 替换提示。Gradle 仍输出既有 `kotlinx.io.IOException` deprecation warning 与 app-shell `ExperimentalCoilApi` opt-in warning。

<!-- v1.90: 搜索筛选类型改为服务器全库 Genre。 -->
##### v1.90（2026-06-26）

状态：搜索页筛选“类型”已改为从当前服务器全库 Genre 获取，不再使用 `/ItemTypes` 的 Movie / Series 媒体对象类型。

已完成范围：

- `SearchFilterOptions` 新增 `genres`，`MediaItem` 新增 `genres`，Emby 搜索结果将 `BaseItemDto.Genres` 映射到 `MediaItem.genres`。
- Emby datasource 的 `searchFilterOptions()` 使用 `/Genres`、`/Tags`、`/Years`、`/OfficialRatings` 读取服务器级筛选项，并按 `TotalRecordCount` 分页。
- 搜索结果请求 `Fields` 补充 `Genres,Tags`，筛选弹窗“类型”行展示 `/Genres` 返回的 Genre 文本并按 `MediaItem.genres` 过滤结果。
- `/ItemTypes` 作为筛选“类型”来源已废弃 / Superseded；电影 / 剧集 / 演员仍由搜索范围按钮控制。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。

验证：

- `.\gradlew.bat :datasource:emby:allTests :shared:feature:search:allTests --rerun-tasks`
- 结果：`BUILD SUCCESSFUL`。

<!-- v1.95: 图片加载与动画策略实现落地。 -->
##### v1.95（2026-06-29）

状态：图片加载与动画策略（方案 C）已完成。该变更按 ADR-0030 作为 Stage 8 中变更落地，延续 v1.76 媒体库图片可见顺序加载与 v1.94 推荐页当前页优先预加载；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界、不改变媒体数据来源或导航契约。grilling 决策树见 `docs/research/image-loading-strategy-grilling.md`。

已完成范围：

- **方案 C 动画判定**：`AsyncMediaImage` 渲染前每次重组实查 `imageLoader.memoryCache.get(MemoryCache.Key(url))`——命中用 `AsyncImagePainter` + `Image(painter)` 同步直接渲染，绕过 `SubcomposeAsyncImage` 的 loading 子组合，无闪烁、无动画（满足「已加载过不反复进加载态」）；未命中走 `SubcomposeAsyncImage` + Coil 原生 crossfade(300ms) + 退避重试。显式设置 `memoryCacheKey(url)`/`diskCacheKey(url)` 使命中预判的 key 与请求执行用的 key 一致确定。`ImageTransitionSpec`（crossfade 300ms 集中常量）。
- **失败退避重试**：`AsyncMediaImage` 新增 `onError` 回调；进程级 `FailedImageRegistry`（`{url: failureCount}`，经 `LocalFailedImageRegistry` 在 `YanamixApp` 顶层 provide）记录失败计数，`ImageRetrySpec` 集中常量（初始 2s × 2 指数、上限 30s、最多 3 次），退避用 `key(retryNonce)` 重发请求，3 次后标记放弃、组件重新挂载时清放弃标记触发自然重新加载，加载成功后清失败计数；`App.kt` 提升 `ImageLoader` 构造并经 `LocalImageLoader` provide 同一实例。
- **推荐页专属策略**：`primaryImageLoadedIndexes` → `primaryImageAttemptedIndexes`（「已尝试结束」语义），`onPagePrimaryImageAttempted` 在 `onSuccess`/`onError` 都推进逐页链式预加载链（失败不阻塞后续页预加载）。
- **横向 per-rail 窗口外预加载**：新增纯函数 `railPreloadIndexes(itemCount, visibleIndexes, attemptedIndexes, maxPerSide=3, preloadable)` 与 `isRailContentLoaded`，`rememberRailImageLoadState` 拆出 `imageLoadKeys`（允许加载，追加不回退）与 `attemptedIndexes`（已尝试结束）；`RailImagePreloadLayers` 仅在可见项全部尝试结束后挂载隐形 `AsyncMediaImage`（alpha=0）预加载视口外两侧各 3 项，「可见项未完成时不挂载」天然实现视口内优先抢占；`MediaPoster` / `WatchHistoryLandscapeCard` / `CategoryRail` 接入 `onImageSuccess`/`onImageError` 标记 attempted，无图项经 `LaunchedEffect` 标记。
- **限制类参数**：crossfade 300ms、退避 2/4/8/30s、3 次重试、预取 `maxPerSide=3` 均做成集中常量（`ImageTransitionSpec`/`ImageRetrySpec`）并注释依据，不暴露为用户设置，不改变正常成功路径。
- **延期项**：纵向 LazyColumn rail 级窗口外预加载登记为 Stage 8 follow-up（需跨异构 rail 类型提取预加载 URL 与状态上提），见 `docs/stage-follow-ups.md`。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :shared:feature:library:allTests
  .\gradlew.bat :shared:feature:library-browser:compileKotlinDesktop :shared:feature:search:compileKotlinDesktop :shared:feature:details:compileKotlinDesktop :shared:feature:person-details:compileKotlinDesktop
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`；新增 `LibraryRailPreloadTest` 覆盖 `railPreloadIndexes`（两侧扩展、跳过 attempted/visible、边界裁剪、空可见、`preloadable` 谓词）与 `isRailContentLoaded`。
- 运行期需在 Windows / Android 实跑确认：首次加载 crossfade、内存命中直接显示无闪烁、来回滑动无色块↔位图硬切、rail 横向滚动一步即命中、推荐页翻页当前页优先且失败不阻塞后续预加载、失败退避重试与重新可见自然重新触发。
- 实跑修复：用户反馈媒体库多个 rail 横向行处上下快速滑动时屏幕闪烁。定位为内存缓存命中分支在 `loadImage` 检查之后——纵向 LazyColumn 回收 rail 后重组，`rememberRailImageLoadState` 首帧 `imageLoadKeys` 为空导致 `loadImage=false`，命中位图被先显占位色块、下一帧才渲染，造成 1 帧闪烁。修正：命中分支移到 `loadImage` 检查之前，命中时无视 `loadImage` 直接渲染（位图已在内存，渲染不发请求无开销）。见 ADR-0030 v1.2。

证据：

- ADR：`docs/adr/0030-stage-8-image-loading-animation-strategy.md`
- grilling 决策树：`docs/research/image-loading-strategy-grilling.md`
- foundation 图片组件：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/image/`
- app-shell 注入：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- library rail 与推荐页：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- 预加载纯函数测试：`shared/feature/library/src/commonTest/kotlin/me/paxton/yanamix/feature/library/LibraryRailPreloadTest.kt`

<!-- v1.96: 含图片卡片悬停/焦点高亮底板与图片放大动画。 -->
##### v1.96（2026-07-01）

状态：含图片卡片新增悬停/焦点/按压高亮底板与图片略微放大动画已完成。该变更属于 Stage 8 P1（foundation wrapper）与 P4（核心浏览页面 UI）范围内小变更；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界、不改变数据流契约。grilling 决策树覆盖 24 项设计决策（触发态、间隙、底板形态/颜色/动画、图片放大参数/动画规格、封装层级、CompositionLocal 透传、焦点/按压接入、迁移范围与顺序等）。

已完成范围：

- **新增 `ColorScheme.focusHighlight` 扩展属性**（`YanamixTheme.kt`）：默认映射到 `primaryContainer`，作为卡片高亮底板主题语义色接入点；后续新增专用 token 时只改这一个 getter，所有 `YanamixHighlightableCard` 全局跟随。
- **新增 `YanamixHighlightableCard` 组件 + `LocalCardHighlighted` CompositionLocal**（`YanamixHighlightableCard.kt`）：基于 `Box + clickable(indication=null)` 绕开 Material3 Surface 默认反馈（hover 颜色变化 / ripple），保留与 `YanamixActionSurface` 一致的全参数签名（onClick/modifier/shape/color/contentColor/border/contentPadding/interactionSource/role/contentDescription/enabled）。内部聚合 `collectIsHoveredAsState` + `collectIsFocusedAsState` + `collectIsPressedAsState` 得 `isHighlighted`，驱动背后高亮底板淡入（`animateFloatAsState(alpha, spring())`）并通过 `CompositionLocalProvider(LocalCardHighlighted provides isHighlighted)` 透传给内容 lambda。
- **底板几何**：外层 `Box` 撑出底板空间，底板 `matchParentSize + clip(shape) + background(focusHighlight.copy(alpha))`，卡片本体 `padding(spacingXS)` 内缩露出底板边缘作间隙；底板圆角继承卡片 `shape`，外扩后圆角自然稍大。
- **`MediaPoster` 加 `imageScale: Float = 1f` 参数**：应用到内部图片 Box 的 `graphicsLayer(scaleX, scaleY)`；`MediaPoster` 不感知高亮语义，只接收数值，推荐轮播等不传即无缩放。
- **5 类卡片迁移**（排除推荐区轮播）：
  - `SearchPosterCard` / `SearchLandscapeCard` / `WatchHistoryLandscapeCard`：内联图片 Box 读取 `LocalCardHighlighted`，`animateFloatAsState(1f→1.08f, spring())` 后 `graphicsLayer` 应用缩放。
  - `SearchResultRow` / `PosterActionCard`（LibraryBrowser）：卡片层做 `animateFloatAsState`，把 animated scale 传给 `MediaPoster(imageScale=)`。
- **图片放大参数**：1.08f（"略微"的常用值），`spring()` 动画规格与项目既有动画一致；文字标题/副标题保持静止不参与缩放。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:library:allTests :shared:feature:search:allTests :shared:feature:library-browser:allTests
  .\gradlew.bat :shared:app-shell:compileKotlinDesktop :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`；foundation / library / search / library-browser 测试全绿。
- 运行期需在 Windows / Android 实跑确认：搜索海报卡 / 搜索横版卡 / 搜索列表行 / 观看历史横版卡 / 媒体库浏览海报卡在鼠标悬停（桌面）、D-pad 焦点（TV）、点按（触屏）时背后出现 `focusHighlight` 色底板（与卡片本体留 `spacingXS` 间隙），同时图片略微放大 1.08f；松开/移出后底板淡出、图片缩回；推荐区轮播卡片无此效果。

证据：

- 主题接入点：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/YanamixTheme.kt`
- 高亮卡片组件：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixHighlightableCard.kt`
- MediaPoster imageScale：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/MediaPoster.kt`
- 搜索卡片迁移：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`
- 观看历史卡片迁移：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- 媒体库浏览海报卡迁移：`shared/feature/library-browser/src/commonMain/kotlin/me/paxton/yanamix/feature/librarybrowser/LibraryBrowserScreen.kt`

<!-- v1.97: 修正卡片高亮与图片放大实现。 -->
##### v1.97（2026-07-01）

状态：v1.96 卡片高亮与图片放大实现的全面修正。用户实跑后反馈三个核心问题并追加多个遗漏场景，经第二轮 grilling 重新校准设计后落地；不新增 route、不改变顶层目的地、不改变 ADR-0006 app-shell 自有导航状态边界、不改变数据流契约。

已完成范围：

- **底色层重写**：`YanamixHighlightableCard` 从 v1.96 的外扩底板（`matchParentSize` + `padding` 内缩）改为容器自身 `animateColorAsState(surface → focusHighlight)` 填满整个卡片，`clip(shape)` 圆角。底色层平时为 `surface`，悬停/焦点/按压时过渡到 `focusHighlight`（灰色）。
- **`focusHighlight` 改为灰色**：`ColorScheme.focusHighlight` 默认值从 `primaryContainer` 改为 `surfaceVariant`（深色主题下比 `surface` 亮的灰色调）。
- **间隙加大**：新增 `cardHighlightPadding` = 10dp token（`spacingS` + 1/4，用户明确要求），替代 v1.96 的 `spacingXS`(4dp)。所有卡片 `contentPadding` 统一使用此 token。
- **图片放大幅度降低**：从 1.08f 改为 1.06f（减少 1/5）。
- **修复 `LocalCardHighlighted` 读取位置**：v1.96 在 `YanamixHighlightableCard` 的 content lambda **外面**读取 `LocalCardHighlighted.current`，永远拿到默认值 `false`，导致 `imageScale` 恒为 1f、图片永远不放大。修正：把 `isHighlighted` / `imageScale` 的读取移到 content lambda **里面**（所有 8 处卡片）。
- **修复 `graphicsLayer` modifier 顺序**：v1.96 的 `.clip().background().graphicsLayer()` 中 `clip` 在外层，缩放后被 `clip` 裁回原尺寸，放大不可见。修正：改为 `.graphicsLayer().clip().background()`，`clip` 先在原始尺寸裁剪圆角，然后 `graphicsLayer` 把整个结果含圆角和背景一起放大，溢出到 `contentPadding` 区域由卡片底色层的 `clip(shape)` 裁剪。
- **搜索页三种样式标题移入卡片内部**：`SearchPosterCard` / `SearchLandscapeCard` 的 `SearchResultCaption` 从 `YanamixHighlightableCard` 外面的 `Column` 移到卡片 content lambda 内部（底色层内、图片下方）。
- **新增迁移 MediaRow / CategoryRail**：`LibraryScreen.kt` 中媒体库分类内容行和媒体库分类展示行从 `YanamixActionSurface` 迁移到 `YanamixHighlightableCard` + 图片放大。
- **新增迁移 EpisodeCard / CreditCard / SeasonCard**：`DetailsScreen.kt` 详情页三种卡片迁移到 `YanamixHighlightableCard` + 图片放大。`SeasonCard` 移除选中态图片边框（`drawWithCache` 的 `drawRect` stroke），尺寸对齐 `CreditCard`（`Column(width=120dp)` + `fillMaxWidth` 图片），标题居中。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。`cardHighlightPadding`=10dp 是用户明确要求的视觉间距值。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:compileKotlinDesktop :shared:feature:search:compileKotlinDesktop :shared:feature:library:compileKotlinDesktop :shared:feature:library-browser:compileKotlinDesktop :shared:feature:details:compileKotlinDesktop :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 运行期经用户实跑确认：图片放大可见、底色层灰色高亮填满卡片、间隙加大、媒体库分类行/详情页卡片高亮+放大生效。

证据：

- 主题接入点：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/YanamixTheme.kt`
- 间隙 token：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/Dimens.kt`
- 高亮卡片组件：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixHighlightableCard.kt`
- MediaPoster：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/MediaPoster.kt`
- 搜索卡片：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`
- 媒体库卡片：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- 媒体库浏览卡片：`shared/feature/library-browser/src/commonMain/kotlin/me/paxton/yanamix/feature/librarybrowser/LibraryBrowserScreen.kt`
- 详情页卡片：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`

### 5.6 P5：管理、设置、诊断和播放器控制 UI 重构

任务：

  - `ServerManagement`：
  - 服务器卡片、登录表单、登录时连接校验、使用/退出动作全部走 wrapper。
  - 登录弹窗使用统一 dialog/text field/button，并在弹窗内直接展示连接/认证失败信息，不再提供独立测试连接按钮。
- `Settings`：
  - 使用统一 settings section、settings row、switch row、selection row。
  - 播放语言设置继续使用现有 data 层偏好，不引入 Stage 7 缓存功能。
- `Diagnostics`：
  - 增加 adaptive/profile 与 backend 信息的可扫描分组。
  - 保持诊断信息显式，不把真实错误伪装成正常无数据。
- `Player` / `video-player-ui`：
  - 控制按钮、进度条、轨道选择入口走 wrapper。
  - 按 `InputMode` 预留 touch/pointer/remote 控制层布局入口。
  - 不在本阶段新增 DPAD 特殊按键、焦点记忆或复杂 focus state。

完成标准：

- app-shell、feature、video-player-ui 的业务交互导入基本收口到 foundation / mediaselect / adaptive wrapper。
- 播放页不直接依赖任何具体 backend，仍只通过 `video-player-api` 与注入的 `MediaPlayerFactory`。

#### 5.6 执行留痕

<!-- v1.31: 记录服务器管理页短加载防闪与竖屏标题高度对齐。 -->
##### v1.31（2026-06-17）

状态：修复服务器管理页在顶层导航切换时的短加载闪屏，并统一竖屏 UI 下服务器管理页与媒体库页的页面标题高度。该变更只调整 app-shell 中服务器管理页状态持有范围、foundation 加载状态的可选显示延迟，以及 ServerManagement 页面标题布局；不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- `ServerManagementStateHolder` 提升为 app-shell 长期持有，避免每次切到服务器管理页都重新创建 holder 并重新进入初始 Loading。
- `LoadingState` 增加可选 `visibilityDelay` 参数，默认保持立即显示；服务器管理页单独设置 150ms 加载指示器显示延迟，用于短加载不显示“正在加载服务器…”。
- 服务器管理页标题栏改为与媒体库页标题相同的标题垂直 padding，右侧“添加”按钮不再撑高标题栏。
- 新增加载显示阈值说明见 fix report：`docs/fix-reports/stage-8-server-management-loading-and-title.md`。
- 本次未新增数据请求超时、失败判定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；150ms 只影响加载指示器何时显示，不影响数据加载、错误暴露或成功路径。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server route 持有范围：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- loading state：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/state/LoadingState.kt`
- fix report：`docs/fix-reports/stage-8-server-management-loading-and-title.md`

<!-- v1.32: 记录添加服务器弹窗结构化表单与备选线路契约扩展。 -->
##### v1.32（2026-06-17）

状态：添加 Emby 服务器弹窗已改为结构化表单，并将备选线路从纯 UI 状态提升为 domain/data 可持久化的服务器连接线路契约。该变更影响 `ServerProfile`、`ServerLoginRequest` 与 `RealServerRepository` 的服务器记录结构，属于中变更；见 ADR-0021。不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。

已完成范围：

- 主线路表单改为四行：服务器名称（placeholder：选填，自动获取）、服务器地址 + 端口、路径（placeholder：选填，无则留空）、用户名 + 密码。
- 弹窗左下角增加“添加备选线路”按钮；每次点击在下方增加备选线路的名称、地址 + 端口、路径三行表单。
- 每条备选线路分割线上提供“删除备选线路”按钮；线路名称为空时标记为必填并阻止提交。
- 新增 `ServerConnectionLine`，`ServerProfile` 增加 `alternateLines`，`ServerLoginRequest` 增加 `serverName` 与 `alternateLines`。
- `RealServerRepository` 登录成功后持久化服务器名称和备选线路；旧记录按空备选线路读取。
- 本次只完成表单、登录请求和持久化；备选线路的手动切换 / 自动故障切换和诊断展示已记录到 `docs/stage-follow-ups.md`，不伪装为已完成。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:desktopTest :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- ADR：`docs/adr/0021-stage-8-server-connection-lines.md`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server contract：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/server/ServerProfile.kt`
- login request：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/ServerRepository.kt`
- persistence：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/server/RealServerRepository.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.33: 修正添加服务器弹窗必填字段与触发式错误展示。 -->
##### v1.33（2026-06-17）

状态：修正添加 Emby 服务器弹窗表单校验。用户明确只有标注“选填”的服务器名称和路径是选填；其余字段应为必填，且初始不标红，只在字段失焦一次后仍为空，或点击登录后统一展示缺失必填项。

已完成范围：

- 主线路必填字段调整为：服务器地址、端口、用户名、密码。
- 备选线路必填字段调整为：线路名称、服务器地址、端口；路径仍为选填。
- 必填字段初始不显示错误；字段获得过焦点并失焦后若仍为空则标红并显示“必填”。
- 点击“登录”时，如果存在缺失必填项，不提交登录请求，并标红所有缺失必填字段。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.35: 补充服务器弹窗端口默认值、连接成功提示色和列表编辑入口。 -->
##### v1.35（2026-06-17）

状态：按用户要求补充服务器管理细节交互。v1.34 中“移除测试连接按钮”的表述已被本次用户要求对测试连接成功反馈的要求覆盖，当前有效行为以 v1.35 为准。该变更只调整服务器管理页 UI 状态、表单默认值和 foundation 菜单 wrapper；不新增 route、不改变顶层目的地、不改变 domain/data 持久化契约。

已完成范围：

- 测试连接成功时，添加 / 编辑服务器弹窗内提示文本显示为绿色；失败仍显示错误色并保留真实错误文本。
- 服务器地址填写 `http` / `http://...` 时端口提示显示 `80` 并默认填充 `80`；填写 `https` / `https://...` 时端口提示显示 `443` 并默认填充 `443`；用户直接填写端口后保持用户输入。
- 服务器列表中每个服务器增加选项按钮；当前选项列表只提供“编辑”。
- 点击“编辑”后复用添加服务器窗口结构，标题改为“编辑服务器”，确认按钮改为“保存”，并回填服务器名称、主线路和备选线路。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server state：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementUiState.kt`
- foundation menu：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixMenu.kt`
- success color token：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/theme/Color.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.36: 修复添加服务器弹窗输入框聚焦时的细微抖动。 -->
##### v1.36（2026-06-17）

状态：修复添加 / 编辑服务器弹窗中输入框获得焦点时整个弹窗细微抖动的问题。该变更只稳定 Dialog 文本区域与成对输入行的宽度测量，不新增 route、不改变顶层目的地、不改变 domain/data 持久化契约，也不改变表单校验与登录逻辑。

已完成范围：

- `YanamixDialog` 的文本内容容器改为填满 Dialog 可用宽度，避免内容按当前 focus 状态的 intrinsic 宽度反复测量。
- 添加 / 编辑服务器弹窗的可滚动表单容器、地址 / 端口行、用户名 / 密码行显式填满可用宽度，稳定带权重输入框的布局计算。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- dialog wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixForm.kt`
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.37: 修复添加 / 编辑服务器弹窗聚焦时的高度抖动，保持浮动标签并锁定字段高度；弹窗尺寸只随增删备选线路变化。 -->
##### v1.37（2026-06-17）

状态：在 v1.36 宽度稳定基础上修复添加 / 编辑服务器弹窗高度方向的尺寸变化，要求除显式增删备选线路外整个弹窗不应有尺寸变化。本条记录经多轮排查与用户复核，最终定位与方案如下。

排查过程（含已废弃方案）：

1. 必填提示撑高 / 失焦报错：必填输入框无论是否报错都恒定保留一行 supporting text 高度（保留）。
2. 已废弃 / Superseded：曾推断聚焦瞬间弹跳来自可滚动弹窗的 `BringIntoViewRequester` 自动滚动，并用 `LocalBringIntoViewSpec` 在指针 / 遥控输入下关闭“聚焦即滚动”。**用户复核确认抖动并非聚焦自动滚动导致**，且该改动会移除聚焦自动滚动这一有用能力，故本轮已回退该方案、恢复默认 `BringIntoViewRequester` 行为。
3. 当前方案：用户精确观察到——单独点击一个输入框无抖动；切换点击两个输入框时，在两个输入框 label 上浮 / 下沉动画时长内出现一次轻微抖动；若切换发生在两个有“必填”提示的输入框间抖动稍大。据此定位根因为 **Material 浮动标签（label）在空输入框聚焦 / 失焦时的上浮 / 下沉动画，叠加必填提示文本出现 / 消失，使 OutlinedTextField 在动画期间测量高度发生细微变化**，从而让聚焦框以下元素弹跳。按用户决定：**保留浮动标签，锁定字段高度**。

该变更只调整必填输入框 supporting text 高度占位与弹窗内输入框的高度锁定，不新增 route、不改变顶层目的地、不改变 domain/data 持久化契约，也不改变必填判定与提交校验逻辑，且恢复了聚焦自动滚动能力。

已完成范围：

- `RequiredServerTextField` 无论是否报错都恒定保留一行 supporting text 高度：报错时显示“必填”并标红，未报错时使用不可见占位空行。
- 新增 `Modifier.lockGrownHeight()`：记录弹窗内输入框出现过的最大高度，用 `heightIn(min)` 钉住，使字段高度只增不减、不随聚焦 / 失焦 / 报错回缩，label 动画期间布局不再变化；字体放大等更高需求仍可继续增大、不裁剪。已应用到主表单与备选线路的服务器名称 / 线路名称、服务器地址、端口、路径、用户名、密码等输入框。
- 回退“聚焦关闭自动滚动”方案，恢复默认 `BringIntoViewRequester`：聚焦输入框仍会按 Compose 默认滚动进可视区（保留该能力，且在 Android 软键盘下不回归）。
- 弹窗宽度沿用 v1.36 的 `fillMaxWidth` 稳定方案；尺寸变化只来自显式增删备选线路。
- 状态提示文本与端口默认值提示由测试连接 / 登录 / 地址输入触发，不在聚焦路径上，本轮未改动其显示策略。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；高度锁定为“只增不减”的稳定策略、有代码注释说明依据，不裁剪合法内容、不静默降级。

验证：

- Windows Gradle 命令（Git Bash 经 `cmd.exe` 调用 Windows `gradlew.bat`，因 Git Bash 导出 `NoDefaultCurrentDirectoryInExePath` 需用 `.\gradlew.bat` 显式相对路径）：
  ```bash
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:feature:server-management:allTests :shared:ui:foundation:allTests'
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin'
  ```
- 结果：两条命令均 `BUILD SUCCESSFUL`；`server-management` 的 `compileKotlinDesktop` / `compileAndroidMain` 实际执行通过，`app-shell` 的 `desktopTest` / `allTests` 通过。构建仍输出既有 Skiko 版本兼容 warning，本轮未处理该既有依赖告警。`Modifier.lockGrownHeight()` 已编译通过；高度锁定为运行期交互表现，建议在真机 / 真实窗口手动复核聚焦切换不再弹跳。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`（`Modifier.lockGrownHeight()` 及其在必填 / 普通输入框上的应用）
- fix report：`docs/fix-reports/stage-8-server-dialog-connection-lines.md`

<!-- v1.56: 记录服务器图标管理页面、本地图标包缓存与服务器自定义图标实现结果。 -->
##### v1.56（2026-06-25）

状态：服务器图标管理与服务器自定义图标入口已完成。该变更按 ADR-0026 作为 Stage 8 中变更落地：新增 `IconManagementRoute(mode)` push 页面，不改变 `ServerManagement` / `Library` / `Search` / `Settings` 顶层目的地，不接入 Stage 7 下载 / 离线体系。

已完成范围：

- 新增 `shared:feature:icon-management`，同一页面支持 `ManageOnly` 与 `PickForServer` 两种模式；从服务器管理页右上角进入时，点击图标卡片无动作；从服务器卡片“自定义图标”进入时，点击图标卡片写回目标服务器图标并返回。
- 服务器管理页右上角选项新增“图标管理”，服务器卡片选项新增“自定义图标”；新增 UI 文案按 `AppLanguageSettings.lockedDisplayLanguage` 分支。
- 图标管理页提供搜索框、图标包横向单选标签条、图标包更新 / 删除选项、顶部添加图标包 / 更新所有图标包选项，以及图标卡片网格展示。
- 新增 `IconPackRepository` 与 `RealIconPackRepository`，支持按图标包链接导入、更新单个图标包、更新全部、删除图标包和本地图标缓存；图标包身份按来源 URL 归一化。
- `ServerProfile` 增加可选 `ServerCustomIcon`，`ServerRepository` / `RealServerRepository` 增加服务器自定义图标写回与持久化；删除被服务器使用的图标包时会清理对应服务器图标引用。
- 图标包仓储层新增错误文案按 `AppLanguageSettings.lockedDisplayLanguage` 分支，避免本轮新增的用户可见错误提示硬编码单一语言。
- 修复 `DataModuleTest` 对 `dataRealServerModule` 绑定的陈旧断言，补齐 commonTest 侧 `PlatformServices` fake，并将断言更新为当前真实绑定 `CachingMediaRepository`。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；导入 / 更新失败会暴露真实错误，更新现有图标包失败时不覆盖旧包。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:allTests :shared:feature:icon-management:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- ADR：`docs/adr/0026-stage-8-server-icon-management.md`
- 导航地图：`docs/architecture/01-navigation-map.md`
- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/`
- icon data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepository.kt`
- server persistence：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/server/RealServerRepository.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`

<!-- v1.57: 记录图标管理页面交互校准与导入修复。 -->
##### v1.57（2026-06-25）

状态：图标管理页面交互校准与导入修复已完成。本次为小变更，不改变路由集合、模块边界或 ADR-0026 决策，仅修正实现与需求 / ADR 之间的偏差。

已完成范围：

- 移除图标管理页面内独立的"导入图标包"按钮，导入入口统一收敛到右上角选项菜单（添加图标包）。
- 搜索框语义从"按图标包名称过滤图标包列表"改为"按图标名称过滤当前选中图标包内的图标"，搜索框标签同步更新为"搜索图标名称"。
- 修复导入功能无效：`RealIconPackRepository.normalizeSourceUrl` 新增 GitHub 文件页链接（`github.com/owner/repo/blob/branch/path`）到 raw 链接（`raw.githubusercontent.com/owner/repo/branch/path`）的规范化，用户粘贴 GitHub 网页链接时不再把 HTML 当 JSON 解析失败。
- 导入成功后自动选中新导入的图标包，避免用户认为"没有变化"。
- 新增 `RealIconPackRepositoryTest` 回归测试，用 Ktor MockEngine 验证 GitHub blob 链接导入后图标包落库且图标字节缓存到本地。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:allTests :shared:feature:icon-management:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- icon data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepository.kt`
- icon test：`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepositoryTest.kt`
<!-- v1.58: 记录图标管理标签页样式与可视区优先缓存修订。 -->
##### v1.58（2026-06-25）

状态：图标管理标签页样式与导入 / 缓存语义修订已完成。该变更修订 ADR-0026 的图标缓存契约：导入 / 更新只等待 JSON 元数据，不再等待全部图标图片下载；图标图片按当前窗口可见顺序优先缓存到本地。

已完成范围：

- 图标包切换器从分段按钮改为类似浏览器标签页的横向标签条；每个标签固定宽度，标签过多时横向滚动，每个标签内保留更新 / 删除选项按钮。
- 图标包链接导入成功后，JSON 元数据落库即展示图标卡片；未缓存图标先使用远程图片 URL 展示，不继续用全屏“正在导入”遮罩等待图片缓存。
- `IconPackRepository.cacheIcons(packId, iconNames)` 支持按调用方传入顺序缓存图标；图标管理页通过 `LazyGridState.layoutInfo.visibleItemsInfo` 按实时可见卡片顺序触发缓存。
- 服务器选择未缓存图标时，`setServerIcon` 会先缓存该单个图标，再保存服务器自定义图标引用和本地路径。
- `RealIconPackRepositoryTest` 改为验证导入阶段只请求 JSON，随后 `cacheIcons` 按 `second`、`first` 的可视顺序请求图片并写入本地缓存。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；固定标签宽度只是 UI 尺寸约束，不限制图标包数量。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:data:allTests :shared:feature:icon-management:allTests
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- ADR：`docs/adr/0026-stage-8-server-icon-management.md`
- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- icon state holder：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementStateHolder.kt`
- icon data：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepository.kt`
- icon test：`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/icon/RealIconPackRepositoryTest.kt`

<!-- v1.59: 记录图标管理卡片和标签条视觉调整。 -->
##### v1.59（2026-06-25）

状态：图标管理展示视觉调整已完成。本次为小变更，只调整 `IconManagementScreen` 展示样式，不改变 `IconManagementRoute(mode)`、图标包导入 / 缓存契约或服务器自定义图标数据流。

已完成范围：

- 图标卡片改为更紧凑的小型纵向卡片，网格自适应最小宽度收紧为更小卡片密度。
- 每个图标统一在正方形显示区域内渲染，`AsyncMediaImage` 使用 `ContentScale.Fit`，非正方形图标按原比例等比缩放，不裁剪。
- 图标包标签条改为接近附件的横向下划线式标签：标签文字与三点菜单横向排布，选中标签使用主色文字和底部主色指示条，底部保留细分隔线。
- 标签条继续保持横向滚动；标签固定宽度和图标正方形显示区域均为 UI 尺寸约束，不限制图标包数量、图标数量或图片内容。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:icon-management:allTests
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- icon feature：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`

<!-- v1.60: 记录服务器卡片图标展示方式切换。 -->
##### v1.60（2026-06-25）

状态：服务器卡片自定义图标展示方式切换已完成。本次为小变更，只调整服务器管理页卡片视觉与页面内 UI 状态，不改变 `ServerProfile.customIcon`、图标包缓存契约、`IconManagementRoute(mode)` 或顶层导航目的地。

已完成范围：

- 服务器管理页右上角选项新增两种图标展示方式：左侧图标、背景图标；新增文案按 `AppLanguageSettings.lockedDisplayLanguage` 分支。
- `ServerManagementUiState.Content` 增加页面内 `ServerIconPresentation`，`ServerManagementStateHolder` 在测试连接、登录、退出、删除、重新加载等状态切换中保留当前展示方式。
- 左侧图标模式沿用服务器卡片左侧展示，改为 `ContentScale.Fit` 等比显示。
- 背景图标模式将服务器自定义图标放在卡片左下角，使用低透明度和白色提亮叠色，并向左下偏移裁切为约五分之四可见的水印式背景。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；固定图标尺寸和裁切偏移只是 UI 尺寸约束，不限制图标内容或数量。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server feature：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/`

<!-- v1.62: 记录服务器卡片背景图标右下角贴边调整。 -->
##### v1.62（2026-06-25）

状态：服务器卡片背景图标模式已改为右下角贴边显示。本次为小变更，只调整服务器管理页卡片视觉，不改变 `ServerProfile.customIcon`、图标包缓存契约、`IconManagementRoute(mode)` 或导航契约。

已完成范围：

- 背景图标模式从卡片左下角改为右下角显示。
- 背景图标区域改为右下方向偏移裁切，使图标紧贴卡片右边缘和下边缘，不在边缘处留下空隙。
- 移除服务器卡片内部内容框的 `clipToBounds()`，避免图标被裁在 `YanamixCard` 默认内容内边距以内；最终裁切交给 Card 外形完成。
- 背景图标使用 `ContentScale.Crop` 填充水印区域，避免非正方形图片在背景区域内留下空白。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；固定水印尺寸、裁切偏移和移除内部裁切只是 UI 呈现约束，不限制图标内容或数量。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests
  ```
- 结果：`BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`

<!-- v1.68: 记录服务器卡片拖拽松手归位动画。 -->
##### v1.68（2026-06-26）

状态：服务器卡片拖拽松手后已改为通过位移动画回到最终卡片槽位。本次为小变更，只调整服务器管理页拖拽释放视觉反馈，不改变拖拽排序算法、拖拽中实时预览排序、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或导航契约。

已完成范围：

- 拖拽位移从直接由 `graphicsLayer` 读取当前拖拽中心改为由 `animateOffsetAsState` 管理。
- 拖拽过程中位移动画使用 `snap()`，保持卡片即时跟随指针。
- 松手或取消拖拽后，位移通过 spring 动画回到 `Offset.Zero`，避免立即清空拖拽位移导致卡片闪现归位。
- 缩放提示动画、列表 / 网格实时预览重排和拖拽结束只提交最终顺序的行为保持不变。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；spring 和 snap 仅属于 UI 呈现动画参数。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 过程记录：首次测试编译暴露 `dragVisualCenter` delegated state 无法 smart cast 的 Kotlin 编译错误，已改为先保存局部 `currentDragVisualCenter` 后重新验证通过。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.76: 记录媒体库横排图片可见顺序加载。 -->
##### v1.76（2026-06-26）

状态：媒体库页面横向媒体行、继续观看行和媒体库分类行已改为按当前窗口可见项顺序触发图片加载。本次为小变更，只调整 `feature:library` 图片请求触发时机和 foundation 媒体卡片的图片加载开关；不新增用户可见文本，不改变媒体数据来源、图片缓存契约、媒体点击导航契约或顶层目的地。

已完成范围：

- `YanamixMediaRail` 暴露 `LazyListState` 参数，允许业务行读取当前横向可见项。
- `WatchHistoryRow`、`MediaRow`、`CategoryRail` 分别持有横向列表 state，并通过 `layoutInfo.visibleItemsInfo` 按当前可见顺序加入图片加载队列。
- 非可见项仍正常渲染卡片尺寸、背景和标题文本，但暂不创建 `AsyncMediaImage`，避免不可见图片抢占当前窗口可见图片加载。
- `MediaPoster` 增加默认开启的 `loadImage` 参数，既有调用保持原行为；媒体库页面按可见加载队列决定是否传入图片加载。
- 新增 commonTest 覆盖可见项按顺序追加、窗口扩大时追加新增可见项、可见顺序变化时不重复加入已加载项。
- 本次未新增固定超时、重试上限、条数上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:library:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- library test：`shared/feature/library/src/commonTest/kotlin/me/paxton/yanamix/feature/library/LibraryVisibleImageLoadOrderTest.kt`
- foundation lazy rail：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixLazy.kt`
- media poster：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/MediaPoster.kt`

<!-- v1.91: 记录媒体库分类内容行媒体卡片副标题年份范围。 -->
##### v1.91（2026-06-26）

状态：媒体库分类内容行媒体卡片副标题已按 `类型 · 年份` / `类型 · 开始年份-结束年份` 展示。本次为中变更，影响 `MediaItem` additive 字段、Emby `BaseItemDto.EndDate` 映射、媒体列表缓存和 `feature:library` 展示规则；已新增 ADR-0029 并同步 Emby 协议文档。不新增 route，不改变顶层目的地，不改变媒体点击导航契约，不影响推荐轮播、媒体库分类卡片或继续观看卡片。

已完成范围：

- `MediaItem` 增加可选 `productionEndYear`；Emby mapper 从 `BaseItemDto.EndDate` 解析结束年份。
- 已废弃 / Superseded by v1.93：Items / Latest / Resume 列表请求 `Fields` 补充 `EndDate`，确保服务器可返回结束日期。当前有效方案为 Browse / Items 与 Search Items 请求 `PremiereDate,EndDate`，Latest / Resume 不为该副标题规则请求日期字段。
- `CachedMediaItem` 增加可空 `production_end_year`，缓存写入和读取同步映射该字段；旧缓存库缺少该列时，启动后的 schema maintenance 会显式补列，影响范围仅为可丢弃媒体列表缓存。
- `MediaRow` 媒体卡片副标题使用 `libraryMediaCardSubtitle()`，类型名称遵守当前应用展示语言；跨年份只在开始和结束年份都存在且不同时时展示范围。
- 推荐轮播、`CategoryRail` 和 `WatchHistoryRow` 保持既有展示路径。
- 本次未新增固定超时、重试上限、文本截断、条数上限、静默回退或隐藏降级。

<!-- v1.92: 修订 Series 缺少 EndDate 时的媒体库卡片年份显示。 -->
##### v1.92（2026-06-27）

状态：媒体库分类内容行 Series 卡片在有开始年份但缺少 `EndDate` 时，副标题从单年份修订为 `类型 · 开始年份-至今`。本次为 ADR-0029 的规则修订，仍只影响 `feature:library` 的 `MediaRow` 副标题展示与相关测试 / 文档；不新增 route，不改变顶层目的地，不改变媒体点击导航契约，不影响推荐轮播、媒体库分类卡片或继续观看卡片。

实现要点：

- `libraryMediaCardSubtitle()` 在 Series 缺少 `productionEndYear` 时显示 `开始年份-至今`。
- `至今` 通过 `AppDisplayLanguage` 分支提供，遵守 `AppLanguageSettings.lockedDisplayLanguage`。
- Movie 等非 Series 缺少结束年份时仍显示单年份，不显示 `至今`。
- 更新 ADR-0029 与 Emby 协议文档，补充副标题测试覆盖。

验证（v1.91 + v1.92 当前累计）：

- `.\gradlew.bat :shared:feature:library:allTests :datasource:emby:allTests :shared:data:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。
- 构建只出现既有 Emby `kotlinx.io.IOException` deprecated warning。
- v1.92 补充覆盖：Series 缺少 `productionEndYear` 显示 `开始年份-至今`；Movie 缺少 `productionEndYear` 仍显示单年份。

证据：

- ADR：`docs/adr/0029-stage-8-library-media-subtitle-year-range.md`
- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- domain media item：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaItem.kt`
- Emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`
- cache schema：`shared/data/src/commonMain/sqldelight/me/paxton/yanamix/data/cache/CachedMediaItem.sq`

<!-- v1.93: 修订媒体库与搜索年份字段请求和搜索年份跨度展示。 -->
##### v1.93（2026-06-27）

状态：媒体库分类内容行和搜索结果的年份请求 / 显示策略已修订。该变更在 ADR-0029 基础上补齐 `ProductionYear` 缺失时的开始年份来源，并将搜索结果媒体副标题纳入年份跨度显示；同时明确推荐轮播 Latest 与继续观看 Resume 不为本规则请求 `PremiereDate` 或 `EndDate`。本次仍为中变更，影响 Emby DTO / mapper / Items 字段请求、`feature:search` 副标题规则、ADR-0028 / ADR-0029 与 Emby 协议文档；不新增 route，不改变顶层目的地，不改变媒体点击导航契约。

已完成范围：

- `EmbyBaseItemDto` 增加 `PremiereDate`；`toMediaItem()` 将开始年份映射为 `ProductionYear ?: PremiereDate.year`，结束年份继续使用 `EndDate.year`。
- Browse / Items 请求 `Fields` 包含 `PremiereDate,EndDate`，用于媒体库分类内容行补齐年份与显示跨度。
- Search Items 请求 `Fields` 包含 `PremiereDate,EndDate`，搜索媒体结果副标题显示类型、年份跨度与官方分级。
- Latest 推荐轮播与 Resume 继续观看请求不再携带 `PremiereDate` 或 `EndDate`。
- 搜索 Series 有开始年份但缺少结束年份时显示 `开始年份-至今`；`至今` 通过 `AppDisplayLanguage` 分支提供。
- 本次未新增固定超时、重试上限、文本截断、条数上限、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :datasource:emby:allTests :shared:feature:library:allTests :shared:feature:search:allTests :shared:data:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。
- `git diff --check`：通过；仅提示当前工作区文件下次 Git 写入时 LF 会替换为 CRLF。

证据：

- ADR-0028：`docs/adr/0028-stage-8-search-results-experience.md`
- ADR-0029：`docs/adr/0029-stage-8-library-media-subtitle-year-range.md`
- Emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`
- Emby mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt`
- Search screen：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt`

<!-- v1.75: 记录服务器类型默认图标与图标选择重复 key 修正。 -->
##### v1.75（2026-06-26）

状态：服务器管理页未设置自定义图标时已按服务器类型显示应用内置默认图标；当前只覆盖 Emby。图标管理页为服务器选择图标时，同一图标包内完全重复的图标项不再触发 LazyGrid duplicate key 崩溃。本次为小变更，只调整 server-management / icon-management UI 派生展示和列表 key；不新增 route，不改变 `ServerProfile.customIcon` 持久化格式，不改变图标包元数据或缓存目录语义。

已完成范围：

- `ServerCardItem` 将图标来源抽象为自定义图标优先、服务器类型默认图标其次；Emby 默认图标由应用内置绘制，不属于导入图标包，也不写入图标缓存。
- 左侧图标模式和背景图标模式均支持默认图标展示；设置自定义图标后仍显示用户选择的图标。
- `IconManagementScreen` 的图标网格改用 `itemsIndexed`，在 pack id / icon name / remote URL 基础上加入当前图标列表位置作为 UI key，用于区分同包同名同 URL 的重复项。
- 新增 server-management 测试覆盖 Emby 默认图标、自定义图标优先、暂未支持类型不显示默认图标。
- 新增 icon-management 测试覆盖同包同名同 URL 重复项的 key 唯一性。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:server-management:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :shared:feature:icon-management:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- server-management：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server-management test：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementDefaultIconTest.kt`
- icon-management：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- icon-management test：`shared/feature/icon-management/src/commonTest/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreenTest.kt`
- ADR：`docs/adr/0026-stage-8-server-icon-management.md`

<!-- v1.74: 记录媒体库顶部推荐区域拖拽跟手修正。 -->
##### v1.74（2026-06-26）

状态：媒体库顶部推荐区域拖拽切换已改为实时跟手。本次为小变更，只调整 `feature:library` 推荐区域 UI 交互；不新增用户可见文本，不改变媒体点击进入详情页的导航契约，不改变推荐数据来源或媒体数据契约。

已完成范围：

- `RecommendationPager` 移除释放后才执行的 `AnimatedContent` 切页呈现，改为在拖拽过程中同时渲染当前页与相邻页并按 `dragOffsetPx` 实时位移。
- 拖拽跨过整页宽度时实时推进当前推荐索引，并保留剩余拖拽距离继续跟随指针，避免页面在整页宽度处停住。
- 松手吸附继续沿用既有 60dp 切页阈值；小于阈值回弹，大于阈值吸附到相邻推荐页。
- 新增 commonTest 覆盖轻微左右拖动的即时位移、跨整页拖动后的索引推进与余量保留、既有阈值吸附规则。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:library:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- library test：`shared/feature/library/src/commonTest/kotlin/me/paxton/yanamix/feature/library/LibraryRecommendationPagerDragTest.kt`

<!-- v1.73: 记录继续观看详情入口目标集修正。 -->
##### v1.73（2026-06-26）

状态：继续观看 episode 卡片已改为进入同一个剧集 Details 页面，并通过可选 `playbackTargetRef` 指定被点击的 episode 作为播放目标。本次为中变更，影响导航参数、domain episode 所属剧集引用、feature:library 继续观看导航、feature:details 目标集和选轨持久化键；已修订 ADR-0027、ADR-0023、导航地图和 Emby 协议文档。不新增页面，不改变顶层目的地，不改变 Player 路由语义。

已完成范围：

- `MediaItem` 增加可选 `seriesRef`；Emby mapper 从 `BaseItemDto.SeriesId` 映射 episode 所属剧集引用。
- 继续观看 episode 点击进入 `DetailsRoute(mediaRef = seriesRef, playbackTargetRef = episodeRef)`；movie 继续进入自身详情。
- `DetailsRoute` / `AppRoute.Details` 增加可选 `playbackTargetRef`；详情页优先用它决定默认季、播放按钮文案/进度和轨道预览。
- 详情页选轨持久化改为写入当前 `playbackTargetRef`，保证点击播放该集时读取同一集的选择。
- 继续观看卡片剩余时长文本放大，浮层背景改用主题 `inverseSurface` / `inverseOnSurface`，主副标题居中。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级。

验证：

- `.\gradlew.bat :shared:feature:library:allTests :shared:feature:details:allTests :datasource:emby:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。
- 过程记录：首次测试编译暴露 `MediaItem.seriesRef` 为跨模块 public 属性无法 smart cast，已改为局部变量后重新验证通过；构建只出现既有 Emby `kotlinx.io.IOException` deprecated warning 与 app-shell Coil experimental warning。

证据：

- library：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- details：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsStateHolder.kt`
- navigation：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/route/AppRoute.kt`
- ADR：`docs/adr/0027-stage-8-library-watch-history-row.md`、`docs/adr/0023-stage-8-details-track-selection-and-layout.md`

<!-- v1.72: 记录继续观看横版卡片展示修正。 -->
##### v1.72（2026-06-26）

状态：继续观看行卡片展示已从竖版海报改为媒体详情页“集”同款横版缩略图卡片，剩余时长已移动到横图右下角。本次为小变更，只调整 `feature:library` 继续观看行的 UI 呈现，并修订 ADR-0027 中的展示描述；不改变 `MediaRepository.watchHistory` / `MediaDatasource.watchHistory` 数据契约，不改变 Emby Resume endpoint，不新增 route，不改变导航契约。

已完成范围：

- `WatchHistoryRow` 改为横版卡片宽度与详情页集卡片一致，图片区域使用 200dp x 112dp 横向缩略图。
- 观看进度条显示在横图底部，剩余时长以右下角浮层显示。
- 标题与副标题显示在横图下方：episode 主标题仍为剧名，副标题仍为 `S01 · E02 集名称`；movie 仍直接显示电影名。
- 移除上一版为 `MediaPoster` 添加的继续观看专用进度/footer 参数，避免污染通用竖版媒体卡片。

验证：

- `.\gradlew.bat :shared:feature:library:allTests --rerun-tasks`：BUILD SUCCESSFUL。
- `.\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin`：BUILD SUCCESSFUL。

证据：

- library screen：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt`
- ADR：`docs/adr/0027-stage-8-library-watch-history-row.md`

<!-- v1.71: 记录媒体库继续观看行。 -->
##### v1.71（2026-06-26）

状态：媒体库页面继续观看行已接入。本次为中变更，影响 domain / datasource-api / data / datasource:emby / ui foundation / feature:library 的数据流与展示契约；已新增 ADR-0027，并同步 Emby 协议文档。不新增 route，不改变顶层目的地，不改变 ADR-0006 导航状态边界。

已完成范围：

- `MediaRepository` / `MediaDatasource` 新增 `watchHistory` 入口；Emby 实现接入 `GET /Users/{UserId}/Items/Resume`。
- `MediaItem` additive 增加 episode 展示元数据：`seriesTitle`、`seasonNumber`、`episodeNumber`，Emby mapper 从 `SeriesName`、`ParentIndexNumber`、`IndexNumber` 映射。
- `LibraryStateHolder` 加载服务器继续观看条目；`LibraryScreen` 在分类行下方、各媒体库内容行上方展示继续观看行。
- `MediaPoster` additive 增加进度条和 footer 文案能力；继续观看卡片展示观看进度和剩余时长。
- 新增 `LibraryWatchHistoryDisplayTest`、`EmbyDatasourceAuthTest.watchHistoryUsesResumeEndpointAndMapsEpisodeDisplayMetadata`，并更新 datasource / repository contract 测试。
- 本次未新增固定超时、重试上限、文本截断、静默回退或隐藏降级；继续观看失败会显示真实错误。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:library:allTests :shared:data:allTests :datasource:datasource-api:allTests :datasource:emby:allTests --rerun-tasks
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。
- 过程记录：构建只出现既有 `kotlinx.io.IOException` deprecated warning 与 app-shell Coil experimental warning，未出现本次继续观看行相关编译或测试失败。

证据：

- ADR：`docs/adr/0027-stage-8-library-watch-history-row.md`
- Emby protocol：`docs/protocols/01-emby.md`
- library feature：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library`
- Emby datasource：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby`

<!-- v1.70: 记录服务器卡片拖拽重排稳定性优化。 -->
##### v1.70（2026-06-26）

状态：服务器卡片拖拽过程中其他卡片反复抖动、以及需要较大偏移才触发换位的问题已修复。本次为小变更，只调整服务器管理页拖拽过程中的本地预览重排算法，不改变拖拽结束提交时机、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包语义或导航契约。

已完成范围：

- 拖拽开始时记录当前卡片槽位快照，后续重排目标基于该稳定快照计算，不再使用 `animateItem()` 过程中不断变化的其他卡片 bounds 参与反复判定。
- 每次拖拽更新都从拖拽开始时的原始服务器顺序重新生成预览顺序，拖回起始槽位时可恢复初始预览顺序，避免增量移动带来的来回抖动。
- 重排目标从“跨过目标卡片中心”改为“当前拖拽中心最近的稳定槽位”：列表模式按纵向距离，网格模式按二维距离；相邻槽位中点即为自然换位边界。
- 新增 `ServerManagementDragReorderTest.listDragMovesToNextSlotAfterCrossingSlotMidpoint`，覆盖列表拖拽越过相邻槽位中点即可换位。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；最近槽位判定只使用现有卡片几何位置。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests --rerun-tasks
  ```
- 结果：先以旧判定确认新增测试失败，再修复后同一命令 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- regression test：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementDragReorderTest.kt`
- fix report：`docs/fix-reports/stage-8-server-card-drag-reorder-stability.md`

<!-- v1.69: 记录图标管理页同名图标 LazyGrid key 修复。 -->
##### v1.69（2026-06-26）

状态：图标管理页同名图标导致 LazyGrid duplicate key 崩溃的问题已修复。本次为小变更，只调整图标卡片的 UI item key 生成方式，不改变图标包导入/更新、图标缓存、服务器图标选择、服务器 `customIcon` 持久化格式、`IconManagementRoute(mode)` 导航契约或 Stage 8 目标。

已完成范围：

- 图标网格 item key 从只使用 `IconPackIcon.name` 改为结构化 key：图标包 id、图标名和远程图片 URL。
- 新增 `IconManagementScreenTest.iconGridKeyDistinguishesSameIconNameFromDifferentPacks`，覆盖两个图标包中同名 `Emby` 图标不会生成相同 key。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；key 组成只表达已有图标身份字段，不限制图标包数量或图标名称。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:icon-management:allTests --rerun-tasks
  ```
- 结果：先以旧 key 行为确认测试失败，再修复后同一命令 `BUILD SUCCESSFUL`。

证据：

- icon management screen：`shared/feature/icon-management/src/commonMain/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreen.kt`
- regression test：`shared/feature/icon-management/src/commonTest/kotlin/me/paxton/yanamix/feature/iconmanagement/IconManagementScreenTest.kt`
- fix report：`docs/fix-reports/stage-8-icon-management-duplicate-icon-key.md`

<!-- v1.67: 记录服务器卡片拖拽进入态提示动画增强。 -->
##### v1.67（2026-06-26）

状态：服务器卡片长按进入拖拽状态的提示动画已增强。本次为小变更，只调整服务器管理页拖拽视觉反馈，不改变拖拽排序算法、实时预览排序、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或导航契约。

已完成范围：

- 拖拽态卡片缩放幅度从 `1.03f` 提高到 `1.08f`，长按进入拖拽状态时反馈更明显。
- 列表视图和网格视图的服务器卡片均接入同一缩放动画；两种图标展示方式继续共用 `ServerCardItem`，因此提示动画一致。
- 拖拽中的位移跟随、跨目标中心实时预览重排、拖拽结束只提交最终顺序的行为保持不变。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑；缩放幅度和 spring 动画仅属于 UI 呈现参数。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.66: 记录列表视图拖拽可见范围修复。 -->
##### v1.66（2026-06-26）

状态：列表视图拖拽卡片移出已有卡片覆盖范围后不可见的问题已修复。本次为小变更，只调整服务器管理页列表视图承载区域尺寸，不改变拖拽排序提交时机、`ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或网格视图行为。

已完成范围：

- 列表视图 `LazyColumn` 改为填满服务器管理页剩余内容区域，避免服务器数量较少时列表只包住已有卡片高度。
- 拖拽卡片继续使用既有图层位移和实时预览排序逻辑；移动到当前页面空白区域时不再被列表自身边界裁剪为不可见。
- 网格视图原本已填满承载区域，本次未调整网格分支。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.65: 记录服务器卡片拖拽视觉反馈与实时预览重排。 -->
##### v1.65（2026-06-26）

状态：服务器卡片进入拖拽态后已增加轻微放大提示，拖拽过程中已改为本地实时预览重排。本次为小变更，只调整服务器管理页拖拽视觉和拖拽中预览排序，不改变 `ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包缓存语义或导航契约。

已完成范围：

- 拖拽态卡片使用图层位移跟随指针，并将卡片轻微放大，提示用户已进入拖拽状态。
- 拖拽中以卡片视觉中心判断是否跨过目标卡片中心；跨过后立即更新本地 `orderedServers`，让列表 / 网格中的其他卡片实时让位。
- 拖拽取消时恢复拖拽前本地顺序；拖拽结束时只提交最终顺序并执行一次 `onServerOrderChanged`，避免拖动过程中反复写设置存储。
- 列表视图按 y 轴中心判断重排；网格视图按 y 轴和同一行 x 轴中心判断重排，继续共享同一服务器顺序。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- Stage Plan：`docs/stages/stage-8-ui-navigation-plan.md`

<!-- v1.64: 记录服务器卡片长按拖拽排序与顺序持久化。 -->
##### v1.64（2026-06-26）

状态：服务器管理页服务器卡片已支持长按拖拽排序，并将排序结果持久化到服务器列表存储顺序。本次为小变更，只调整服务器管理页排序交互、`ServerRepository` 服务器列表顺序写回能力和相关测试，不改变服务器 profile 字段、图标包缓存语义、`IconManagementRoute(mode)` 或导航契约。

已完成范围：

- 服务器管理页列表布局和网格布局均接入长按拖拽：拖动中的卡片跟随指针偏移，松手后按最近目标卡片调整顺序。
- 左侧图标模式和背景图标模式共用同一个 `ServerCardItem`，因此两种图标展示方式均具备同一拖拽排序能力。
- `ServerRepository` 新增 `reorderServers(serverIds)`；`RealServerRepository` 按给定 server id 顺序重写 `emby.servers` 记录顺序，`servers()` 下一次读取即返回用户排序后的顺序。
- `FakeServerRepository` 与 server-management 测试 stub 同步实现排序契约。
- `ServerManagementStateHolder.reorderServers` 在拖拽提交后立即更新 UI 顺序，并在持久化失败时按 `AppLanguageSettings.lockedDisplayLanguage` 分支显示失败提示、恢复当前持久化顺序对应的 UI 状态。
- 新增 `ServerManagementStateHolderTest.reorderServersUpdatesUiAndPersistsOrder` 和 `RealServerRepositoryTest.reorderServersPersistsListOrder` 覆盖状态更新与真实存储顺序恢复。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:data:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server repository contract：`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/ServerRepository.kt`
- real server repository：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/server/RealServerRepository.kt`
- server state holder：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolder.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- tests：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolderTest.kt`、`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/server/RealServerRepositoryTest.kt`

<!-- v1.63: 记录服务器卡片图标展示方式菜单合并与持久化。 -->
##### v1.63（2026-06-26）

状态：服务器管理页图标展示方式菜单已合并为单项反向切换，显示模式已持久化。本次为小变更，只调整服务器管理页 UI 偏好和 app-shell 注入，不改变 `ServerProfile.customIcon`、图标包缓存契约、`IconManagementRoute(mode)` 或导航契约。

已完成范围：

- 服务器管理页右上角菜单移除“左侧 / 背景”两个并列图标展示项，改为单个反向切换项：当前为左侧图标时显示“切换为背景图标”，当前为背景图标时显示“切换为左侧图标”。
- 新增文案继续按 `AppLanguageSettings.lockedDisplayLanguage` 分支提供，避免新增用户可见文本硬编码为单一语言。
- `AppShell` 通过已注入的 `SettingsStore` 保存背景图标布尔状态，并向长期持有的 `ServerManagementStateHolder` 注入图标展示方式读写函数。
- `ServerManagementStateHolder` 初次加载时通过注入函数读取该状态；未保存过时沿用既有左侧图标默认模式，且不新增 `server-management` feature 到 `platform:api` 的直接依赖。
- 新增 `ServerManagementStateHolderTest.iconPresentationIsPersistedAndRestored` 覆盖切换后重建 holder 能恢复背景图标模式。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:feature:server-management:allTests :shared:app-shell:allTests
  .\gradlew.bat :shared:feature:server-management:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：均 `BUILD SUCCESSFUL`。

证据：

- server state holder：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolder.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`
- server state holder test：`shared/feature/server-management/src/commonTest/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolderTest.kt`
- app-shell：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

<!-- v1.61: 记录服务器图标设置刷新修复与左侧图标居中。 -->
##### v1.61（2026-06-25）

状态：服务器自定义图标设置后偶发不显示的问题已修复，左侧图标模式已改为按卡片 y 轴居中。该变更为小修复，不改变 `ServerProfile.customIcon`、`IconPackRepository.setServerIcon`、图标包缓存语义或导航契约。

问题与根因：

- 用户在图标管理页为服务器选择图标后，图标仓储已写入服务器自定义图标，但 app-shell 的 `onDone` 只执行 `nav.goBack()`。
- 服务器管理页的 `ServerManagementStateHolder` 被 app-shell 长期持有，返回时不会自动重新读取服务器列表，因此页面可能继续显示选择前的旧 `servers` 状态，看起来像“设置后无效”。

已完成范围：

- 新增 `handleServerIconSelectionDone(refreshServerManagement, goBack)`，图标选择成功后先刷新 `ServerManagementStateHolder`，再返回上一页。
- 新增 `ServerManagementStateHolder.refreshAfterExternalChange()`，复用既有 `load()` 读取服务器列表，并保留当前列表 / 图标展示 UI 模式。
- 新增 `ServerIconSelectionCompletionTest`，先验证旧行为只触发 `back` 会失败，再验证修复后调用顺序为 `refresh` -> `back`。
- 左侧图标模式下服务器卡片行改为 y 轴居中对齐，并保留 72dp 最小高度，使图标位于卡片视觉中线。
- 本次未新增无依据的固定超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑。

验证：

- 红测：`.\gradlew.bat :shared:app-shell:allTests`，`ServerIconSelectionCompletionTest.iconSelectionRefreshesServerManagementBeforeReturning` 失败，实际只执行 `back`。
- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:app-shell:allTests
  .\gradlew.bat :shared:feature:server-management:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
- 结果：修复后均 `BUILD SUCCESSFUL`。

证据：

- app-shell：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- app-shell test：`shared/app-shell/src/commonTest/kotlin/me/paxton/yanamix/appshell/ServerIconSelectionCompletionTest.kt`
- server state holder：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementStateHolder.kt`
- server screen：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt`

### 5.7 P6：Stage 8 follow-ups 落地

任务：

- 收藏状态：
  - 在 domain 中建模通用收藏状态。
  - 在 datasource-api 中增加用户数据写入能力，Emby 实现核对 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`。
  - 在 data 层提供 facade，Details 通过 facade 读写收藏。
  - feature 不出现 `if (emby)`。
- 弱设备播放性能 gating：
  - 先定义评估信息来源，例如平台形态、播放器能力、媒体编码/分辨率/HDR、实际播放错误或诊断事件。
  - 不在无证据时加入固定 HEVC/4K 阈值或强制转码规则。
  - 如需要 gating 策略，先形成 ADR，说明触发条件、目的、影响范围和可调整方式。

完成标准：

- `docs/stage-follow-ups.md` 中 Stage 8 对应事项只有在实现、测试、文档完成后才能标记为完成。
- 收藏失败能向 UI 暴露真实错误。
- 性能 gating 若未进入实现，应保留为设计结论或后续 follow-up，不伪装成已完成。

### 5.8 P-T：主题系统改造

<!-- v1.98: 新增主题系统改造任务段，见 ADR-0031。 -->
本段为 Stage 8 追加的主题系统改造任务，完整分层决策、平台抽象边界、设置持久化方案与新依赖选型见 ADR-0031。当前有效方案：

#### 5.8.1 范围与目标

引入四类主题能力：

1. **基础主题模式切换**：浅色 / 深色 / 自动（跟随系统）。
2. **智能化与个性化色彩**：动态色彩（系统强调色 / Android 壁纸主题色）+ 12 组预设调色板（动态色彩备用方案）。
3. **场景视觉增强**：播放页始终深色（沉浸式）；详情页基于封面取色的动态主题。
4. **硬件与节能优化**：高对比度深色（AMOLED 纯黑）。

#### 5.8.2 现状基线

- `shared/ui/foundation/theme/YanamixTheme.kt:15` 仅硬编码 `DarkColorScheme`，无浅色 / 动态色 / 调色板 / Shape。
- `shared/app-shell/.../App.kt:133` 零参数调用 `YanamixTheme`，主题状态不流入。
- `feature/settings` 的 `SettingsStateHolder.kt:33` 读 `"dark_theme"`，`toggleTheme()`（L48）只改内存、不持久化、无视觉；`SettingsScreen.kt:61-80` 开关副标题为「当前仅支持深色主题」。
- `PlatformServices.kt:12-21` 无系统外观 / 颜色抽象。
- `DetailsScreen.kt:312` `DetailsHeroBackdrop` 用固定 `MaterialTheme.colorScheme.background`，无取色。
- `PlayerRoute.kt` 无主题覆盖。
- `libs.versions.toml` 无 `material-color-utilities` / `androidx-palette`。
- `SettingsStore` 接口只有 suspend read/write，无监听。

#### 5.8.3 架构落点

```
shared/platform/api          + SystemAppearanceProvider（系统深浅 / 强调色抽象）
shared/platform/android      + AndroidSystemAppearanceProvider（UiModeManager + dynamicColorScheme）
shared/platform/desktop      + DesktopSystemAppearanceProvider（Windows 注册表 AccentColor；Linux 不实现）
shared/ui/foundation         + YanamixTheme 薄壳重构（单 ColorScheme 参数）+ resolveColorScheme 纯函数 + ThemeMode / ThemePalette 模型 + Shapes
shared/data                  + SettingsRepository（方案 A：内部 MutableStateFlow 缓存，不改 SettingsStore 契约）
shared/app-shell             + 主题状态组合 + 注入 YanamixTheme
shared/feature/settings      + 外观设置 UI（模式 / 动态色 / 调色板 / AMOLED / 详情页取色开关）
shared/feature/details       + 封面取色动态主题（CoverColorExtractor 接口 + 平台 actual）
shared/feature/player        + 播放页强制深色覆盖（局部 YananixTheme 包裹）
```

#### 5.8.4 关键决策

- **`YanamixTheme` 为薄壳**：只接收一个已解析好的 `ColorScheme`，不内聚优先级链 / light/dark 判定 / AMOLED 派生。所有解析由调用方经 `resolveColorScheme` 纯函数（`ui/foundation`，`(mode, systemInDark, seed, amoled) -> ColorScheme`）完成。理由：原三参数优先级链在场景覆盖调用点冗余，且把 light/dark 判定分散到 app-shell 与 `YanamixTheme` 两处；薄壳让解析逻辑集中为纯函数可单测。
- **`SystemAppearanceProvider` 用 `StateFlow`**：`isSystemInDarkTheme: StateFlow<Boolean>`（系统深浅总有确切值，无「无值」中间态）、`systemAccentColor: StateFlow<Color?>`（`null` 表示读不到）。与 `SettingsRepository` 方案 A 的 `StateFlow` 模型对齐，避免 app-shell 处理「首次值未到」中间态的无依据防御性编程。
- **`SettingsStore` 响应式升级采用方案 A**：`SettingsRepository` 内部 `MutableStateFlow` 缓存值，启动时一次性读取填入，写入时先 `writeString` 持久化再同步更新 flow。不改 `platform/api` 的 `SettingsStore` 接口。依据：当前所有设置写入都走 `feature/settings` 单一入口，不存在绕过 Repository 的场景；若未来引入多进程 / 外部同步再升级为 `observe` Flow 契约（届时补 ADR 修订）。
- **桌面端系统强调色只做 Windows**：读注册表 `HKCU\Software\Microsoft\Windows\DWM\AccentColor`，读不到返回 `null` 回退调色板。Linux 不实现（返回 `null` / 默认浅色）。
- **详情页取色**：commonMain 定义 `CoverColorExtractor` 接口，Android actual 用 `androidx-palette`（androidMain only），Desktop actual 用 material-color-utilities 的 `Quantizer` 自实现。开关 `detailDynamicThemeEnabled` 持久化，开启时提取封面主色作为 `seed` 经 `resolveColorScheme` 生成 `ColorScheme`，通过薄壳 `YanamixTheme(colorScheme=...)` 应用到详情页子树，退出自动恢复全局主题。
- **播放页深色**：`PlayerRoute.kt` 一处局部 `YanamixTheme(colorScheme = darkColorScheme())` 包裹，零新增抽象。
- **旧键迁移**：`dark_theme`（Boolean）废弃，`SettingsRepository` 初始化时迁移为 `theme_mode`；`dark_theme=true`→`dark`，`false`→`light`，首次升级默认 `auto`；迁移后不删除旧键以保留回滚能力。

#### 5.8.5 新增设置键

| key | 取值 | 说明 |
|---|---|---|
| `theme_mode` | `light` / `dark` / `auto` | 主题模式 |
| `dynamic_color_enabled` | `true` / `false` | 动态色彩开关 |
| `selected_palette` | `ThemePalette.name` | 预设调色板 |
| `amoled_black` | `true` / `false` | AMOLED 纯黑开关（仅 Dark 生效） |
| `detail_dynamic_theme_enabled` | `true` / `false` | 详情页封面取色开关 |

key 常量集中在 `SettingsRepository` 管理。所有新增用户可见文本（模式名、调色板名、开关标题 / 副标题、AMOLED 说明、详情页取色开关）经 `AppDisplayLanguage` 分支提供，不硬编码单一语言。

#### 5.8.6 新增依赖

- `material-kolor`（MaterialKolor，commonMain，KMP 友好，material-color-utilities 官方封装，见 ADR-0031 v1.2）：种子色 → tonal 色板 → ColorScheme 生成（P-T2 已经 `dynamicColorScheme` 接入 `resolveColorScheme`）；Desktop 封面取色 `Quantizer` 待 P-T6 评估复用 MaterialKolor 内置量化器或另选。
- `androidx-palette`（`androidMain` only）：Android 封面取色。commonMain / desktopMain 不依赖。

`libs.versions.toml` 与相关模块 `build.gradle.kts` 同步。

#### 5.8.7 实施分期

| 期 | 内容 | 依赖 | 新增依赖 |
|---|---|---|---|
| P-T1 | `ThemeMode` 三模式 + 浅色 ColorScheme + `SystemAppearanceProvider` 深浅检测 + `SettingsRepository` + Settings UI 三选一 + 旧键迁移 | 无 | 无 |
| P-T2 | 预设调色板 12 组 + MaterialKolor 依赖 | P-T1 | `material-kolor`（MaterialKolor，material-color-utilities 的 KMP 封装） |
| P-T3 | 动态色彩（Android `dynamicColorScheme` + Windows 强调色） | P-T2 | 无（复用 material3） |
| P-T4 | AMOLED 纯黑开关 | P-T1 | 无 |
| P-T5 | 播放页强制深色（一处 Composable 包裹） | P-T1 | 无 |
| P-T6 | 详情页封面取色动态主题 + `androidx-palette` 依赖 | P-T3 | `androidx-palette` |
| P-T7 | Shape 系统 + 主题相关文档同步 | 全程 | 无 |

P-T4、P-T5 可与 P-T1 并行。

#### 5.8.8 完成标准

- `PlatformServices` 新增 `systemAppearanceProvider` 字段，Android / Desktop / fake-preview 三套实现就位；`feature` 不直接依赖 `SystemAppearanceProvider`，通过 `app-shell` 组合注入。
- `SettingsRepository` 在 `shared/data` 落地，`feature/settings` 的 `SettingsStateHolder` 改依赖 `SettingsRepository`；旧 `dark_theme` 键迁移逻辑覆盖测试。
- `YanamixTheme` 多参数签名就位，`App.kt`、`PlayerRoute`、`DetailsScreen` 调用点更新。
- 浅色 / 深色 / 自动三模式在 Android 与 Windows desktop 实测可切换且持久化。
- 动态色彩在 Android 12+ 与 Windows desktop 实测可读取系统强调色；不支持时回退调色板。
- 12 组预设调色板在 Settings UI 可选且生效。
- AMOLED 纯黑开关在 Dark 模式下把 `background`/`surface` 改为 `Color.Black`，Light 模式下无效。
- 播放页无论全局模式均强制深色；退出播放页恢复全局主题。
- 详情页封面取色开关开启时按封面主色生成 ColorScheme 并应用到详情页子树；关闭时沿用全局主题；退出详情页恢复全局主题。
- 不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。
- 本段不引入固定超时、长度截断、条数上限、重试上限、降级或静默回退逻辑；`amoledBlack` 与 `detailDynamicThemeEnabled` 为用户显式开关。

## 6. 验证计划

文档与静态检查：

- `rg "import androidx.compose.material3.(Button|Card|Surface|IconButton|TextButton|Switch|RadioButton|AlertDialog|NavigationBar|NavigationBarItem)" shared\app-shell shared\feature shared\video-player\video-player-ui`
- `rg "\.clickable\s*\{" shared\app-shell shared\feature shared\video-player\video-player-ui`
- `rg "LazyRow|LazyColumn|LazyVerticalGrid|LazyHorizontalGrid" shared\feature shared\video-player\video-player-ui`
- 核对 `docs/architecture/01-navigation-map.md` 与实际路由契约一致。
- 核对 `docs/architecture/03-adaptive-ui.md` 与 `shared/ui/adaptive` 实现一致。

构建与测试使用 Windows 侧 Gradle wrapper：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:ui:foundation:allTests :shared:ui:adaptive:allTests :shared:app-shell:allTests :shared:feature:library:allTests :shared:feature:details:allTests :shared:feature:settings:allTests
```

人工冒烟：

- Android mobile：启动、切换四个顶层目的地、Library -> Details -> Player -> Back。
- Desktop：调整窗口宽度，确认 bottom navigation / rail / side layout 切换稳定。
- Android TV 入口：确认 `InputMode.Remote` / `LocalIsTv` 注入和 TV layout 分支可观测；不把完整遥控器体验作为本阶段验收。

## 7. 完成标准

- Stage 8 相关文档存在且互相一致：本计划、adaptive UI 文档、必要 ADR、必要导航地图更新。
- Material3 可交互组件和 clickable 行为已通过 Yanamix wrapper 收口。
- 核心页面完成 UI 和信息架构重构，compact / tablet / desktop 至少有合理布局；TV 有布局扩展点。
- 业务 feature 不按平台拆目录，不直接依赖平台 API。
- 收藏状态 follow-up 已完成或明确记录未完成原因与后续阶段。
- 弱设备播放性能 gating 已完成评估；若新增任何 gating 限制，必须有 ADR、注释、测试和风险说明。
- 阶段 7 下载/离线功能未被混入本阶段。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-06 | v1.117 | 收藏页卡片样式对齐搜索页（中变更，见 ADR-0037 _Amendment 2026-07-06_）：除「集」标签外的电影/剧集/演员/季四个标签，卡片样式由原「海报 2:3 ⇄ 背景 16:9 双态工具栏切换、统一 `posterWidth=140.dp`」改为与搜索页完全一致的四种样式（列表 List / 媒体卡片 PosterGrid 2:3 `132.dp` / 背景横版 BackdropCards 16:9 `280.dp` / 横幅 BannerCards 4:1 `360.dp`），切换方式改为工具栏 `ViewAgenda` 图标打开底部弹窗单选列表（`YanamixSelectionRow`，同搜索页 `DisplaySheet`）；演员标签同套四种样式（横版/横幅下头像 Banner 缺失回退 Backdrop→Thumbnail→Primary）。「集」标签仍不显示样式切换入口、固定 16:9 集卡片版式，但集卡宽度由 `140.dp` 放大 70% 至 `238.dp`。持久化保留每标签独立键 `favorites.<tab>.displayStyle`（电影/剧集/演员/季各自独立存储，刻意不采用搜索页单一全局键），存储值改用四态枚举 `poster_grid`/`list`/`backdrop_cards`/`banner_cards`。新增用户可见文本（列表/媒体卡片/背景横版卡片/横幅卡片）经 `AppDisplayLanguage` 分支提供 | 用户要求收藏页媒体卡片样式除集以外均与搜索页选择、尺寸、逻辑相同；经 `/grilling` 逐条确认：采用全套四种样式含列表、底部弹窗单选、完全采用搜索页 132/280/360.dp 尺寸、演员套用全套、集不参与切换但集卡放大 70%、持久化按电影/剧集/演员/季分开存储；属中变更（改页面卡片呈现与样式持久化取值，不改 route/顶层目的地/模块边界/数据契约），已在 ADR-0037 追加 _Amendment 2026-07-06_ 并保留原双态方案为 Superseded |
| 2026-07-06 | v1.116 | 新增收藏页（侧边栏第 5 个顶层目的地，中变更，见 ADR-0037）：`AppRoute.Favorites`（无参，读当前激活 Server）+ `NavTab.Favorites`（`forTopLevelRoute` 登记、`setActiveServer` 换服务器时随 Library/Search `clearToRoot`）+ app-shell `NavId.Favorites`/`appNavigationItems`（Main 段，Library 之下）/`navRouteFor`/`favoritesHolder`（构造同 `searchHolder`）/`entry<AppRoute.Favorites>`（缺服务器回退 `MissingServerContent`）/`backLabel=null`；**不进竖屏底部导航**（不入 `compactNavigationItems`）。数据侧新增可选能力：`MediaDatasource.favorites(session, query)` + `MediaRepository.favorites(query)`（均默认 `Unsupported`），返回 `SearchResult`（承载 Person）；Emby 实现打 `GET /Users/{UserId}/Items?Filters=IsFavorite&Recursive=true`，`IncludeItemTypes` 按标签取自 `mediaTypes`（Movie/Series/Season/Episode），演员标签走 `MediaQuery.favoritePeople=true` 分支发 `IncludeItemTypes=Person` 经 `toPersonSearchItem` 映射；`RealMediaRepository`/`CachingMediaRepository` 均直通不缓存（同 `searchResults`）。新增 `shared/feature/favorites` 模块（注册进 `settings.gradle.kts`）：顶部 `YanamixSegmentedControl` 切电影/剧集/演员/集/季五标签，每标签筛选按钮（演员标签始终保留即使无维度）、除集外每标签卡片样式按钮（无排序按钮），卡片样式按标签持久化（`favorites.<tab>.displayStyle`），筛选选项从已加载结果本地聚合（去「仅收藏」开关），进入只加载当前标签、其余标签按需加载并在本次访问内缓存。卡片：电影/剧集用媒体库海报卡（2:3），季用详情页 `SeasonCard`（图 `fillMaxWidth`），演员用详情页 `CreditCard`（图改 `fillMaxWidth`，点击进 `PersonDetails`），集用详情页 `EpisodeCard`（16:9，主标题=剧名、副标题=季集号+集标题+其他信息，点击进 `Details(mediaRef=seriesRef, playbackTargetRef=episodeRef)`），全部用同一 `YanamixMediaGrid(minCellWidth = posterWidth)` 保证统一卡宽。新增用户可见文本经 `AppDisplayLanguage` 分支提供 | 用户要求为侧边栏加入收藏页顶层目的地（遵守当前激活 Server，顶部五标签选择器，除集外每标签提供与搜索相同的筛选与卡片样式按钮、集只显示筛选按钮，电影/剧集用媒体库卡片、季用详情页季卡、演员用详情页演员卡、集用详情页集卡）；经 `/grilling` 逐条确认（集卡主标题改剧名+副标题、演员标签保留筛选按钮）；属中变更（新增顶层目的地 + 数据源列收藏能力，不改既有 route/模块边界），已新建 ADR-0037 并同步导航地图与自适应 UI 文档 |
| 2026-07-05 | v1.115 | §5.8 推荐页数据源改用个性化推荐端点（中变更，见 ADR-0036）：`EmbyDatasource.latest()` 主路径由旧的「`/Items/Latest` 两步最新入库」改为一步请求 `/Users/{UserId}/Suggestions`（个性化推荐，依用户观看历史返回「因为你看了…/相似」条目，且支持 `Fields` 一步返回完整元数据），新增端点 `EmbyEndpoint.userSuggestions(userId)` 与查询参数 `toEmbySuggestionsQueryParameters()`（字段集对齐 `latestDetailQueryParameters` + `IncludeItemTypes`/`Limit`/`EnableUserData`/`EnableImages`）；仅当 Suggestions「成功但为空」（新用户/无观看历史）时回退到旧两步最新入库流程（抽取为私有 `latestByRecentlyAdded()`，`/Items/Latest` 取 ID → `/Items?Ids=` 拉完整字段），Suggestions 请求失败（网络/鉴权/非 2xx）直接返回失败、不静默回退。`MediaDatasource.latest` 方法名与签名不变，domain/repository/caching/UI 与 ADR-0035 归属过滤链路全部不受影响；补 `EmbyDatasourceAuthTest` 三用例（有结果走 Suggestions 不打 Latest / 空回退两步且轻量步不带日期字段 / 失败不回退） | 用户要求推荐页改用个性化推荐端点；经 AskUserQuestion 确认主端点 `/Users/{UserId}/Suggestions`、空结果回退 `/Items/Latest`；属中变更（datasource 语义与请求形态变更，不新增 route/顶层目的地/模块边界，方法契约不变），已新建 ADR-0036 |
| 2026-07-05 | v1.114 | 返回按钮浮层下沉到 NavDisplay 条目内部消除进场错位（中变更，见 ADR-0022 修订注记）：根因是返回浮层此前作为 `YanamixNavigationScaffold` 的 `content()` 兄弟节点渲染在 NavDisplay 之上，其显隐由 `backLabel` 驱动、`currentRoute` 一变为可返回路由即就地 `fadeIn`，而页面本体经 NavDisplay `transitionSpec` 从右横向滑入——两者不在同一动画子树，按钮瞬间定位淡入、页面还在滑，造成进场突兀。改法：`ui/foundation` 新增页面级 `PageBackAction`（返回浮层 + 自带返回顶部避让，横竖屏统一），在 `App.kt` 里包裹全部 7 个可返回条目（Details/PersonDetails/LibraryBrowse/MediaList/AppearanceSettings/Diagnostics/IconManagement），使返回浮层天然处于 NavDisplay 滑动子树内，随页面 push/pop 横向滑动、Android 预测式返回手势自动跟手；壳层 `PortraitNavigationAction` 收敛为仅在根页（`backLabel==null`）显示汉堡、push 到子页时 `fadeOut` 交接；横屏分支移除旧返回浮层与其顶部避让，`content` 只下发基础 `contentTopInset`。呈现位置与 ADR-0022 约束（不进侧边栏、避开 ADR-0020 桌面标题拖拽带、页面标题不与浮层重合）及既有避让数值全部不变 | 用户经 `/grilling` 反馈「进入存在返回按钮的页面时会先在播放切换动画时立刻出现返回按钮再侧移进入页面，十分突兀」，逐条确认：返回随页面一起横向滑入/滑出、横竖屏行为一致、覆盖所有带返回按钮的页面、根页汉堡 push 时淡出交接；属中变更（返回浮层呈现宿主由壳层下沉到条目内，route/顶层目的地/导航栈/模块边界不变），已就地补 ADR-0022 修订注记 |
| 2026-07-05 | v1.113 | （合并自 `media-info-markbutton` 分支；原分支版本号 v1.108，因与本分支 v1.108(Nav3) 冲突而在合并时顺延为 v1.113）§5.5 P4 Details 剧集选择与选轨加载交互校准：集卡第一次点击只选中并切换简介/播放按钮/选轨器，再次点击已选中集才进入播放器；无继续观看目标时集列表默认无选中态但预览第一季第一集，点击季切回季简介并预览该季继续观看集或第一集；选中集卡增加 primary 边框；简介/播放按钮/选轨器使用快速淡入淡出；选轨/播放信息请求抽取通用 RetrySpec 并退避重试，达到上限后页面不显示错误文案但保留错误状态并显示不可用态 | 用户 grilling 确认详情页集卡防误触播放、季/集层级简介、Material3 加载态、不可用态和媒体库图片退避参数共用需求；变更限于 `shared/ui/foundation` 与 `shared/feature/details`，不改 route / domain / datasource 契约 |
| 2026-07-05 | v1.112 | （合并自 `media-info-markbutton` 分支；原分支版本号 v1.107，因与本分支 v1.107(per-tab 回退栈) 冲突而在合并时顺延为 v1.112）§5.5 P4 Details 操作行 UI 精修（小变更）：(a) logo 下方按钮行（`DetailsHeroBackdrop.logoActions`）新增「标记已看」按钮 `MarkWatchedButton`，接既有 `MediaUserDataUseCase.markWatched`/`markUnwatched`（经 `DetailsRoute`→`DetailsStateHolder` 新增 `mediaUserDataUseCase` 参数注入），作用于 `playbackTargetRef`（影片自身或当前选中集，与播放按钮同集语义），按钮态由 `DetailsUiState.Content.currentTargetWatched` 派生（优先 `localTargetWatchedOverride` 乐观覆盖，否则集级/详情主对象 `watchedState`），写回失败显式 `watchedError` 不伪造成功；换集/换季重置 override。(b) 版本/音轨/字幕三分离选轨器（旧 `SourceSelector`+`TrackSelector`×2）合并为单个三分胶囊 `TrackSegmentedPicker`（圆角胶囊 + `VerticalDivider` 分段，竖屏/横屏堆叠 `fillWidth` 均分、横屏内联按内容宽），任一段无数据（sources 空 / audio 空 / subtitles 空）隐藏该段、全空则整胶囊不渲染；删除旧 `SourceSelector`/`TrackSelector`/`LandscapeTrackSelectors`。新增文本（按钮无障碍描述、watchedError）经 `AppDisplayLanguage` 分支提供（与 `toCreditCategoryLabel` 同构）。补 `DetailsStateHolderTest` 两用例覆盖标记/取消标记作用于目标集 | 用户要求「媒体详情页 logo 下方按钮行加入标记已看按钮」「三个分离的选轨器改为一个三分胶囊按钮，任一轨道无数据则不显示该部分」；AskUserQuestion 确认胶囊为 segmented 单控件、标记已看作用于播放按钮对应显示的集；属小变更（仅 Details feature 内 UI 增量与既有 use case 接线，不新增 route / 不改模块边界 / 不改 `MediaDetail`/`MediaUserDataUseCase` 契约 / 不改 `AppRoute` 导航参数） |
| 2026-07-05 | v1.111 | 归属机制由「仅剧集」泛化为「任意条目」并补继续观看两层过渡动画（中变更，见 ADR-0035 v1.1）：(a) **修复「隐藏媒体库时电影未隐藏」缺陷**——根因是把 `MediaItem.libraryId`(=`parentId`) 当电影所属顶层库直接采信，但真实 Emby 电影 `parentId` 可能指向子文件夹/合集节点或缺失，与剧集同属不可靠；改为统一判定规则：条目自身 `libraryId` ∈ 本服务器已知顶层库集合才直接采信（平库，零请求），否则（含 `null`）与剧集一样经 Ancestors 归属解析，`LibraryStateHolder` 新增 `knownLibraryIds` 与 `itemLibraryById`、`resolveAttribution(latest + watchHistory)` 覆盖推荐与继续观看；(b) 归属表/领域方法由剧集专用改条目通用：`SeriesLibraryAttribution.sq`→`ItemLibraryAttribution.sq`（列 `series_id`→`item_id`、键 `serverId+itemId`）、`MediaRepository.resolveSeriesLibraryId`/`cacheSeriesLibraryAttribution`→`resolveItemLibraryId`/`cacheItemLibraryAttribution`，同步 `CachingMediaRepository`/`CacheCleaner`/`CacheSchemaMaintenance`/`LibraryBrowserStateHolder`；(c) **继续观看显隐补两层 `animateItem` 过渡**——`LazyColumn` 内「标题+行」合并为单个稳定 `key("watch-history")` 的 `Column` 带块级 `animateItem`（整块淡入淡出），内层 `LazyRow` 每张卡片再带卡片级 `animateItem`（部分过滤时逐卡位移/淡变，行不硬切） | 用户报告「管理媒体库弹窗隐藏某媒体库时 1.电影没有隐藏 2.继续观看 rail 内容显隐要有过渡动画」；经 `/grilling` 逐条确认：电影与剧集共用同一 Ancestors 归属机制、仅在 `libraryId` 非已知顶层库（含 null）时解析（稳态零请求）、就地泛化重命名未提交的剧集专用表/方法、继续观看两层动画；属中变更（沿用 ADR-0035 数据流不新增 route/顶层目的地/导航契约），已就地修订 ADR-0035 至 v1.1 |
| 2026-07-03 | v1.106 | §5.8 P-T8 取色时机改「视觉主导页」+ 滑动 / 过渡减速（小变更）：(a) 推荐区取色切换判定从「松手吸附后稳定 `currentIndex`、不在拖拽跟手中插值」改为「视觉主导页」——新增纯函数 `recommendationPagerDominantIndexDelta(dragOffsetPx, pageWidthPx)`（相邻页在推荐区可见宽度过半即主导，阈值 `pageWidthPx/2`，含手动拖动跟手实时判定），`RecommendationPager` 取色链从 `LaunchedEffect(items, currentIndex)` 改订阅 `colorIndex = shiftIndex(currentIndex, dominantDelta)`、`onPrimaryImageLoaded` 门控改按主导页实时快照判定；(b) 推荐区吸附 / 翻页滑动动画 `RecommendationSettleDurationMillis` 180ms→260ms；(c) 整张色板过渡 `SceneThemeTransitionMillis` 300ms→480ms 并与图片 crossfade（`ImageTransitionSpec.crossfadeMillis`=300ms，保持不变）解耦。补 `LibraryRecommendationPagerDragTest` 两用例覆盖半屏阈值离散切换 | 用户要求「将推荐页面切换改色的时机改为图片滑动到过了推荐区域一半时切换，含手动拖动也是；同时减缓一点滑动动画速度和全局主题色切换时的过渡速度」；见 ADR-0031 §4.3 v1.10（旧切换判定标 Superseded）；属小变更（反转 §4.3 一条取色切换判定子决策 + 两个 UI 呈现时长常量，`onSceneSeedChange` 签名 / 模块边界 / 取色契约不变） |
| 2026-07-03 | v1.105 | §5.8 场景种子上报悬置修复（小变更）：`LibraryRoute`/`DetailsRoute` 场景种子上报从 `SideEffect { onSceneSeedChange(...) }` 改为 `LaunchedEffect(coverSeed, dynamicThemeEnabled) { onSceneSeedChange(...) }`。根因（v1.9 补正）：`coverSeed` 在 `onCurrentPagePrimaryLoaded`/`onCoverImageLoaded` 回调内的 `scope.launch{}` 协程里被裸写——这是对 `MutableState` 在 Compose recompose phase 之外的写，仅标记失效、需等下次 Route 重组才同步；`SideEffect` 依赖外层 Route recompose 才执行。首屏 state `Loading→Content` 高频重组时 `SideEffect` 被反复捎带、首张取色顺带上报（故首张生效）；翻页/换媒体后界面稳定、state 不再变、Route 不再重组 → `SideEffect` 不再执行 → 新 `coverSeed` 悬置、上报不到 app-shell、`sceneSeed` 停在旧色 → 翻页不换色。`LaunchedEffect(key)` 在 key 变化时确定性重启并执行，直接订阅 `coverSeed`，不依赖外层是否重组。v1.104 的 `key(media.ref)` 修正的是内存命中分支 `LaunchedEffect(url)` 不重启导致新页不回调取色的下游问题（必要但不足）；v1.105 修正的是协程内裸写 `MutableState` + `SideEffect` 依赖外层重组的上游悬置问题，两者叠加才完整恢复翻页换色。上报用 `Color` 值类型结构相等，不会因 `resolveColorScheme` 每次返回新实例触发重组循环 | 用户经第二轮 `/grilling` 反馈 v1.104 修复 + 重新构建后「媒体库推荐区域翻页仍然没有进行主题色调整」；PaxGRILL 诊断日志证实 `coverSeed` 翻页后已更新到新色但 `SideEffect REPORT`/`onSceneSeedChange UPDATING` 行消失、`sceneSeed` 停在首张色；见 ADR-0031 v1.9；属小变更（仅改场景种子上报机制，签名 / 模块边界 / §4.3 取色契约 / null 语义不变） |
| 2026-07-03 | v1.104 | §5.8 P-T8 翻页取色失效修复（小变更）：`RecommendationPager` 三层 `RecommendationPageLayer`（prev/current/next）调用点从无 `key` 的 positional 调用改为 `key(media.ref)` 显式 rezoned。根因：预加载链把新页图写入内存缓存后，翻页让新页移入 current 槽位走 `AsyncMediaImage` 内存命中分支（`remember(url){ memoryCache.get }` + `LaunchedEffect(url){ onImageLoaded(cached.image) }`），但 Compose positional 复用语义下该槽位未被以新 url 重新挂载，`LaunchedEffect(url)` 不重启，新页不回调取色；`LaunchedEffect(items,currentIndex)` 补救路径取 `loadedPrimaryByIndex[currentIndex]` 为空（预加载 `RecommendationPageImagePreloader` 不写该注册表）。结果仅首张图（首次未命中加载 `onSuccess` 直接触发取色）生效。`key(media.ref)` 让换页=换节点，内存命中分支同步直接渲染无加载闪烁；与 `LazyList key(item.id)` 同属既定 Compose 模式 | 用户经 `/grilling` 反馈「推荐页面翻页时更换动态主题色功能未生效」——开了开关仅首张图生效后续不换；见 ADR-0031 v1.8；属小变更（仅改 `RecommendationPager` 内部组合语义，签名 / 模块边界 / §4.3 取色契约不变） |
| 2026-07-03 | v1.103 | §5.8 场景色生命周期修正（小变更）：修正 v1.6/v1.102 `LaunchedEffect(currentRoute){ sceneSeed=null }`（换路由清空）+ `effectiveScheme = if (sceneSeed != null) animatedScheme else globalScheme`（条件跳变）在场景页间切换 / 新场景页加载期造成的闪回全局调色板与闪切。改为：`sceneSeed` 持有「最近一次成功取色」种子，仅离开场景动态上下文（当前路由非 `Library`/`Details`，或对应动态主题开关关）时由 `LaunchedEffect(currentRoute, currentSceneDynamicEnabled)` 清空；`onSceneSeedChange` 仅非空 seed 更新（场景页回传 null=加载中/取色失败不清空，保留上一成功种子作加载态底色）；`effectiveScheme` 始终取 `animateColorSchemeAsState(sceneTarget)`（离开场景页也由动画从场景色平滑过渡到 globalScheme）。`LibraryRoute`/`DetailsRoute` 文档注释同步更新 null 语义 | 用户反馈三点：动态主题色不随推荐页翻页切换、主题色切换需过渡而非闪切、媒体库进入详情页加载态不应恢复应用主题色两动态主题页间在图片出现后过渡切换；保留逻辑依据为用户显式需求且不改变正常成功路径非隐藏兜底；见 ADR-0031 v1.7；属小变更（在 v1.6 作用域内修正场景色生命周期与缓动语义，`onSceneSeedChange` 签名不变仅 null 语义调整，模块边界不变） |
| 2026-07-03 | v1.102 | §5.8 主题系统 P-T6/P-T8 作用域扩展（中变更）：场景动态主题 `YanamixTheme` 包裹从 `LibraryRoute`/`DetailsRoute` 子树上提到 app-shell 导航壳层级。两 Route 移除 `themeMode`/`systemInDark`/`amoled`/`globalSeed` 参数与自包 `YanamixTheme`/`resolveColorScheme`/`animateColorSchemeAsState`，新增 `onSceneSeedChange: (Color?) -> Unit` 经 `SideEffect` 回传场景种子色（null=未启用/取色未成功）；`AppShell` 新增 `sceneSeed` state + `LaunchedEffect(currentRoute){ sceneSeed = null }`（换路由重置防残留），统一 `resolveColorScheme`+`animateColorSchemeAsState` 派生 `effectiveScheme`，用 `YanamixTheme(effectiveScheme)` 包裹整棵 `YanamixNavigationScaffold`——侧边栏（Rail/Side）/ 底部栏（Bottom）/ 竖屏展开抽屉 + 内容区全部跟随场景动态色，调色板在该页完全不生效；`windowOverlay` 保留在 `YanamixTheme` 外（继承全局主题）。回传用 seed（`Color` 结构相等）而非 ColorScheme 避免 app-shell 无限重组 | 用户要求「动态主题色的应用范围包含该页面所有组件和此时的侧边栏，即调色板完全不在此时生效」；AskUserQuestion 确认「全部导航壳跟随」（代价：竖屏滑推荐页底部栏逐页换色，用户接受）；见 ADR-0031 v1.6；属中变更（主题应用边界从 Route 子树扩到 Route 子树+导航壳，已同步更新 ADR-0031 §4.2/§4.3 原文 v1.6 标注） |
| 2026-07-03 | v1.101 | §5.8 主题系统 P-T3 + P-T7 落地：P-T3 平台强调色读取（Android `WallpaperColors.getPrimaryColor()` 取壁纸主色作种子，API 31+/S 守卫，`addOnColorsChangedListener` 跟随壁纸；Windows JNA 读 `HKCU\Software\Microsoft\Windows\DWM\AccentColor` BGR→RGB 重排为 packed ARGB Long，值 `-1`(0xFFFFFFFF) 视为 DWM「未启用强调色」平台客观标志返回 null、Linux 返回 null），`systemAccentColor == null` 时系统强调色开关直接置灰（`YanamixSwitchRow(enabled=systemAccentAvailable)`），`dynamicColorEnabled=true` 时调色板网格整体置灰但保留选中态显示；外观设置调色板段上方新增「主题色」段标题 + 系统强调色开关（i18n 简中+英文），经 `AppearanceStateHolder`（6 路异构流嵌套 combine Triple 合并）/`AppearanceRoute`(`systemAccentAvailable`)/`SettingsStateHolder`/`SettingsUiState.Content`/`AppearanceStrings` 全链路接 `SettingsRepository.setDynamicColorEnabled`，app-shell `App` 下钻 `systemAccentAvailable = systemAccentArgb != null`。P-T7：新增 `Shapes.kt` 定义 `YanamixShapes: Shapes` 把 Material3 Shapes 各级圆角映射到 `Dimens` corner radius tokens，`YanamixTheme` 的 `MaterialTheme` 加 `shapes = YanamixShapes` | P-T3/P-T7 实现；见 ADR-0031 v1.5；DWM AccentColor `-1` 为 Windows 平台客观标志非拍脑袋截断；属小变更（实现细节落地，契约 / 模块边界 / §2.6 互斥语义不变） |
| 2026-07-02 | v1.100 | §5.8 主题系统 P-T2 落地：预设调色板 12 组依赖由占位 `material-color-utilities` 改为用户确认的 MaterialKolor `com.materialkolor:material-kolor` 2.1.1（material-color-utilities 的 KMP 官方封装）；`resolveColorScheme` 经 `dynamicColorScheme(seedColor, isDark, isAmoled=false)` 真正消费 `seed` 生成 tonal 色板（AMOLED 仍由末步统一置黑）；`AppearanceScreen` 新增「主题色 / 调色板」段 12 色块选中高亮网格接 `SettingsRepository.selectPalette`（§2.6 互斥 setter，选调色板即关系统强调色）；Settings 主页入口摘要按 §2.5「模式与色源始终显示」追加「色源」= 调色板名 | P-T2 实现；见 ADR-0031 v1.2；属小变更（实现细节与依赖坐标澄清，能力 / 契约 / 模块边界不变） |
| 2026-07-02 | v1.99 | 主题系统改造修订到 v1.1：追加媒体库动态主题（`libraryDynamicThemeEnabled`）跟随 `RecommendationPager` 当前页 primary backdrop 取色、作用于 `LibraryRoute` 子树、翻页 300ms `animateColorAsState` 过渡、取色失败保留上次种子；Level 2 色源明确为**双字段互斥**（`dynamicColorEnabled` + `selectedPalette`）语义与 UI 互斥禁用规则；`systemAccentColor == null` 时系统强调色开关直接置灰不可点；AMOLED 优先于场景动态主题（Dark + AMOLED 强制 `background`/`surface = Black`，种子色只影响着色层）；外观设置从内联段落改为独立子页面 `AppearanceSettingsRoute`（push 路由），Settings 主页顶部只放一个入口 row + 动态摘要副标题，子页面按三段式排布（主题模式 / 主题色 / 动态主题 / 深色模式）；`SettingsRepository` 字段表补 `library_dynamic_theme_enabled` 与全部默认值列；i18n 文案清单补齐 | 用户强调"浅色 / 深色是一切主题的大前提"三层认知模型，并要求媒体库动态主题作为独立场景覆盖能力；外观子页面入口便于未来扩展字体 / 密度 / Shape 等外观相关项；见 ADR-0031 v1.1 与导航地图 2026-07-02 修订 |
| 2026-07-01 | v1.98 | 新增 §5.8 P-T 主题系统改造任务段：基础模式切换（浅色 / 深色 / 自动）+ 动态色彩 / 12 组预设调色板 + 播放页强制深色 + 详情页封面取色动态主题 + AMOLED 纯黑；分层落点含 `SystemAppearanceProvider` 平台抽象、`SettingsRepository`（方案 A 内部 StateFlow 缓存不改 SettingsStore 契约）、`YanamixTheme` 多参数重构；新依赖 `material-color-utilities` + `androidx-palette`；桌面强调色只做 Windows，Linux 不实现 | 用户要求引入完整主题系统（四类能力）；属中变更，见 ADR-0031；`SettingsStore` 响应式升级用方案 A（用户确认），桌面强调色范围用户确认只做 Windows |
| 2026-07-01 | v1.97 | 修正 v1.96 卡片高亮与图片放大实现：底色层改为容器自身 `animateColorAsState(surface→focusHighlight)` 填满整个卡片（非外扩底板）；`focusHighlight` 从 `primaryContainer` 改为 `surfaceVariant`（灰色）；间隙从 `spacingXS` 加大到新增 token `cardHighlightPadding`=10dp；图片放大幅度从 1.08f 降为 1.06f；修复 `LocalCardHighlighted` 在 content lambda 外读取导致永远 false 的根因；修复 `graphicsLayer` 在 `clip` 之后导致放大被裁回的 modifier 顺序问题；搜索页海报/横版/横幅三种卡片标题副标题移入卡片内部；新增迁移 MediaRow / CategoryRail / EpisodeCard / CreditCard / SeasonCard；季卡片移除选中态图片边框、尺寸对齐演职人员卡片 | 用户实跑反馈：图片放大被裁切不可见、高亮应为整卡背景灰色非边框、间隙不够大、搜索三种样式标题应为卡片内部标题、媒体库分类行/详情页卡片遗漏；见 v1.97 执行留痕 |
| 2026-07-01 | v1.96 | 含图片卡片新增悬停/焦点/按压高亮底板（与卡片本体留 `spacingXS` 间隙，`focusHighlight` 主题语义色淡入）与图片略微放大（`graphicsLayer` 1.08f `spring()` 动画）；新增 `YanamixHighlightableCard` 组件 + `LocalCardHighlighted` CompositionLocal + `ColorScheme.focusHighlight` 扩展属性接入点 + `MediaPoster.imageScale` 参数；迁移 SearchPosterCard / SearchLandscapeCard / SearchResultRow / WatchHistoryLandscapeCard / PosterActionCard 五类卡片，排除推荐区轮播 | 用户要求所有含图片卡片在悬停/焦点时高亮与卡片本体存在间隙且图片略微放大；该变更新增 foundation 组件与主题接入点，不新增 route、不改变导航流程、不改变数据流契约 |
| 2026-06-28 | v1.94 | 媒体库顶部推荐页图片加载改为当前显示页优先，当前页主视觉图成功后按推荐顺序逐页预加载后续页面；相邻拖拽层未放开前不抢先请求图片 | 用户要求推荐页面优先加载当前显示内容，当前页面加载完成时自动顺序加载后续推荐页面内容 |
| 2026-06-27 | v1.93 | 修订媒体库分类内容行与搜索结果年份字段策略：Browse/Search 请求 `PremiereDate,EndDate`，开始年份按 `ProductionYear ?: PremiereDate.year` 映射，Latest/Resume 不为该副标题规则请求日期字段；搜索媒体副标题显示年份跨度 | 用户反馈部分媒体卡片缺年份、部分跨度不正确，并要求推荐轮播/继续观看不请求年份日期信息、搜索结果也显示年份跨度；见 ADR-0028、ADR-0029 |
| 2026-06-27 | v1.92 | 修订媒体库分类内容行 Series 卡片年份规则：缺少 `EndDate` 时显示 `开始年份-至今`，并同步 ADR-0029 与 Emby 协议文档 | 用户确认 Series 结束年份仍使用 `EndDate`，但 `EndDate` 不存在时应填充“至今” |
| 2026-06-26 | v1.91 | 媒体库分类内容行媒体卡片副标题统一为类型与年份范围，跨年份使用 `ProductionYear-EndDate.year` 展示，并同步 domain / datasource / 缓存字段 | 用户要求 Library 页面除推荐、媒体库分类卡片、继续观看卡片外，剩余分类内媒体卡片副标题改为 `类型 · 年份`，跨年份按跨年份显示；见 ADR-0029 |
| 2026-06-26 | v1.90 | 搜索筛选“类型”改为从 Emby `/Genres` 按服务器全库读取，并让搜索结果携带 `Genres` 供客户端过滤；废弃 `/ItemTypes` 作为筛选类型来源 | 用户再次确认筛选“类型”应从整个服务器所有媒体库的类型获取，当前 `/ItemTypes` 实现导致选框无数据且语义不符 |
| 2026-06-26 | v1.89 | 修正搜索筛选项已选标签容器、年份年代筛选，以及 Emby `/ItemTypes` 映射、标签分页和 `/Years` 非年份值过滤 | 用户反馈筛选选项和已选标签应在同一容器、年份应提供年代筛选，且年份出现 `1`、标签未全量拉取、类型为空不符合服务器内容 |
| 2026-06-26 | v1.88 | 搜索筛选项改为服务器级读取，类型/标签/年份/官方分级行点击后进入二级多选窗口，选择完成后在行下方展示已选标签 | 用户要求年份、标签、类型、分级选项内容直接以服务器为单位获取，并要求点击选项后弹窗多选 |
| 2026-06-26 | v1.87 | 搜索建议气泡云每行改为居中排列，并使用 `spacingS` 稍微拉开 x/y 间距 | 用户反馈气泡云当前左对齐过于规整，x/y 轴间距需要稍微拉大 |
| 2026-06-26 | v1.86 | 搜索范围电影 / 剧集 / 演员从勾选框行改为靠左排列的状态按钮，选中高亮、未选中不高亮，并取消三等分占满整行 | 用户要求范围选项不要做勾选框，不要均分一行宽度 |
| 2026-06-26 | v1.85 | 搜索建议气泡从固定列懒网格改为紧凑流式布局，文本单行显示，气泡宽度随文本变化且 x/y 方向不保留网格列空隙 | 用户反馈气泡应只按文本改变宽度、不换行或改变高度，当前固定网格空隙过大 |
| 2026-06-26 | v1.84 | 搜索页未输入建议的 Latest 回退显式请求 100 条预取批量，并把建议气泡展示改为 `LazyVerticalGrid` 按视口懒组合 | 用户反馈建议内容过少，建议一次获取较多内容后根据屏幕可见数量动态加载；Emby 省略 `Limit` 时会使用服务端较小默认值 |
| 2026-06-26 | v1.83 | 修复搜索页未输入状态不显示搜索建议：当 `/Search/Hints` 成功返回空建议时，使用服务器最近 Movie / Series 标题作为建议文本 | 用户强调需要的是未输入状态搜索结果区域的搜索建议，不是搜索框输入联想；真实 Emby 对空 `SearchTerm` 返回 `[]` 会导致无可展示建议 |
| 2026-06-26 | v1.82 | 修复 Emby `/Search/Hints` 返回原始数组 `[]` 时搜索页进入失败，搜索建议解析兼容对象包装和原始数组响应 | 用户反馈进入搜索页面报错；真实服务器返回数组形态，而既有 datasource 只按 `SearchHintResult` 对象包装解码 |
| 2026-06-26 | v1.81 | 搜索页空输入时展示服务器接口返回的文本搜索建议气泡网格，并点击建议触发既有搜索 | 用户要求未输入搜索词时在搜索结果区域展示服务器获取的只含文本搜索建议；该变更影响搜索数据契约和 Emby `/Search/Hints` 调用，见 ADR-0028 修订 |
| 2026-06-26 | v1.80 | 搜索页媒体卡片、背景横版卡片和横幅卡片的主副标题从卡片内部移到卡片下方，并居中显示 | 用户要求三种卡片都不要在卡片内显示主副标题，而是在卡片下方居中显示；该变更只影响搜索页结果卡片视觉 |
| 2026-06-26 | v1.79 | 搜索页背景横版卡片和横幅卡片改为网格卡片布局，并为剧集搜索结果卡片右上角显示 Emby `ChildCount` 映射得到的总集数 | 用户要求背景图横版卡片和横幅卡片均为网格卡片布局，并要求剧集搜索结果显示包含所有季的集数；该变更影响 domain `MediaItem` additive 字段与 Emby 映射，见 ADR-0028 修订 |
| 2026-06-26 | v1.78 | 搜索页移除显式搜索按钮，输入框通过键盘 Search / Done 完成提交触发既有搜索动作；`YanamixTextField` 透出键盘动作参数 | 用户要求不需要搜索按钮，输入完成直接触发搜索；该变更只影响搜索页交互与 foundation wrapper additive 参数 |
| 2026-06-26 | v1.77 | 搜索页新增电影 / 剧集 / 演员搜索范围、人物结果、客户端筛选/排序、四种结果展示样式和展示样式持久化 | 用户要求搜索页面提供搜索选项、筛选底部弹窗、排序底部弹窗和展示样式底部弹窗；该变更影响搜索数据契约、Emby `/Persons` 协议与页面状态，见 ADR-0028 |
| 2026-06-26 | v1.76 | 媒体库横向媒体行、继续观看行和媒体库分类行的图片加载改为按当前窗口可见项顺序触发，窗口尺寸或可见项变化时继续追加新可见图片 | 用户要求媒体库页面加载图片的顺序逻辑和图标管理页面的图标图片加载逻辑一样，跟随窗口修改加载顺序 |
| 2026-06-26 | v1.75 | 服务器未设置自定义图标时按类型显示应用内置默认图标，当前覆盖 Emby；图标管理网格 key 补充列表位置以区分同包完全重复图标项 | 用户要求未设置图标时按服务器类型显示本地默认图标且与图标包文件/缓存区分；同时反馈为服务器设置图标时同包重复 Emby 图标触发 LazyGrid duplicate key 崩溃 |
| 2026-06-26 | v1.74 | 媒体库顶部推荐区域拖拽切换改为实时跟手，拖拽中同步位移当前页和相邻页，并覆盖拖拽位移计算测试 | 用户要求媒体库页面顶部推荐区域的拖拽切换功能能完全跟手；原实现只累计拖拽距离并在松手超过阈值后用 `AnimatedContent` 切页，拖拽过程中页面不随指针移动 |
| 2026-06-26 | v1.73 | 继续观看 episode 进入同一剧集详情页并指定目标集，详情页播放按钮、进度和选轨跟随该集；同步调整继续观看卡片剩余时长和标题样式 | 用户要求继续观看入口与普通媒体卡片进入同一媒体详情页，播放按钮和选轨对应继续观看集，同时要求剩余时长文本放大、背景跟随主题、主副标题居中；见 ADR-0027 与 ADR-0023 修订 |
| 2026-06-26 | v1.72 | 继续观看卡片改用媒体详情页集的横版卡片形态，并将剩余时长显示到横图右下角 | 用户要求剩余时长在卡片右下角显示，展示卡片改用媒体详情页的集横版卡片；该变更只调整继续观看行 UI 呈现，不改数据契约 |
| 2026-06-26 | v1.71 | 媒体库分类行下方新增服务器继续观看行，卡片展示观看进度、剩余时长和 episode 剧名/季集号信息 | 用户要求媒体库页面在分类展示行下方、媒体库类型展示上方增加从服务器获取的观看记录行；该变更影响 domain / datasource / data / feature 展示契约，见 ADR-0027 |
| 2026-06-26 | v1.70 | 优化服务器卡片拖拽重排判定，减少其他卡片抖动和大偏移需求 | 用户反馈服务器管理页卡片拖拽不顺手，拖拽时其他卡片会反复抖动或需要很大偏移才使其他卡片位移；根因为重排判定依赖动画中的实时 bounds 且需跨过目标卡片中心，本次改为基于拖拽开始时稳定槽位快照选择最近槽位 |
| 2026-06-26 | v1.69 | 修复图标管理页同名图标 LazyGrid key 冲突 | 用户反馈添加图标包后若两个图标包存在同名图标会触发 `Key "Emby" was already used`；根因为图标网格 item key 只使用图标名，本次改为包含图标包 id、图标名和远程图片 URL |
| 2026-06-26 | v1.68 | 修复服务器卡片拖拽松手归位闪现，改为回归动画 | 用户反馈拖拽松手时归位不应闪现，而应有回归动画过程；该变更只调整服务器管理页拖拽释放视觉反馈，不改变排序或持久化契约 |
| 2026-06-26 | v1.67 | 增强服务器卡片长按进入拖拽态的提示动画 | 用户反馈长按进入拖拽状态的提示动画还应更明显；该变更只调整服务器管理页拖拽视觉反馈，不改变排序或持久化契约 |
| 2026-06-26 | v1.66 | 修复列表视图拖拽卡片移出已有卡片覆盖范围后不可见 | 用户反馈列表视图拖动重排时卡片只能在已有卡片覆盖范围内可见；根因为列表容器未填满剩余页面导致拖拽图层被自身边界裁剪 |
| 2026-06-26 | v1.65 | 服务器卡片拖拽态增加轻微放大提示，并在拖拽过程中实时预览重排 | 用户要求进入拖拽时卡片略微放大，拖拽过程中实时调整卡片位置；该变更只影响服务器管理页拖拽视觉和本地预览排序 |
| 2026-06-26 | v1.64 | 服务器管理页服务器卡片在两种图标展示方式下支持长按拖拽排序，并持久化服务器顺序 | 用户要求服务器卡片两种显示模式均可长按拖拽调整顺序；该变更只影响服务器管理页排序交互和服务器列表持久化顺序 |
| 2026-06-26 | v1.63 | 服务器管理页图标展示方式菜单合并为单项反向切换，并要求持久化显示模式 | 用户要求右上角菜单不要同时显示两种图标展示选项，且应用重启后保留上次选择；该变更只影响服务器管理页 UI 偏好 |
| 2026-06-25 | v1.62 | 服务器卡片背景图标模式改为右下角贴边显示 | 用户要求背景模式在右下角显示，且图标紧贴卡片边缘不能留有空隙；本次只调整服务器管理页卡片视觉，见 v1.62 执行留痕 |
| 2026-06-25 | v1.61 | 修复服务器图标选择后服务器管理页未刷新导致图标偶发不显示，并将左侧图标模式改为卡片 y 轴居中 | 用户反馈设置服务器图标后概率无效、左侧图标需垂直居中；根因为 app-shell 选择完成后只返回未刷新长期持有的服务器管理状态；见 v1.61 执行留痕 |
| 2026-06-25 | v1.60 | 服务器管理页右上角选项新增服务器卡片图标展示方式切换：左侧直接显示与左下角水印式背景显示 | 用户要求为已配置自定义图标的服务器卡片提供两种展示方式，并从服务器页面右上角选项切换；见 v1.60 执行留痕 |
| 2026-06-25 | v1.56 | 新增服务器图标管理页面计划：图标包导入/更新/删除、本地图标缓存、服务器卡片自定义图标入口与 `IconManagementRoute(mode)` push 路由 | 用户要求服务器管理页和服务器卡片提供图标管理/选择能力；该能力影响导航契约、服务器 profile 与 data 缓存，见 ADR-0026 与导航地图 2026-06-25 记录 |
| 2026-06-25 | v1.58 | 修订图标管理标签页与图标缓存语义：浏览器式固定宽度横向滚动标签，导入/更新只等待 JSON 元数据，图标按可视区顺序本地缓存 | 用户要求标签页不使用按钮样式、标签过多可横向滚动，并要求 JSON 获取完成后立即布局卡片且图标按实时窗口定位顺序优先加载；见 ADR-0026 修订与 v1.58 执行留痕 |
| 2026-06-25 | v1.57 | 校准图标管理页面交互（导入仅从右上角菜单、搜索过滤图标包内图标）并修复 GitHub 文件页链接导入无效 | 用户反馈导入功能无效且页面内不应有独立导入按钮、搜索应过滤图标而非图标包；见 v1.57 执行留痕 |
| 2026-06-22 | v1.55 | 修复 `AppNavigationState.goBack()` 使用 `removeLast()` 在 Android runtime 触发崩溃的问题 | 用户提供 logcat 证明页面内返回和系统返回均崩在 `goBack()`；Android 字节码中 `removeLast()` 解析为 `java/util/List.removeLast()`，改为 `removeAt(lastIndex)` 并用字节码检查验证 |
| 2026-06-22 | v1.54 | 修复 Android 系统返回键未接入 app-shell 返回栈导致返回崩溃/异常退出的问题 | 用户反馈 Android 端任意页面点击返回按钮应用崩溃；通过 app 入口注入 `BackHandler`，由 `AppNavigationState` 统一消费 push 页面返回，见 `docs/fix-reports/stage-8-android-system-back.md` |
| 2026-06-22 | v1.53 | 修正媒体库分类浏览页卡片与返回布局：全部/下钻仅显示电影和剧集，类型/文件夹卡片复用媒体库竖向卡片并使用服务器图片，删除页面内自建返回按钮 | 用户实跑反馈全部、类型、文件夹及下钻页面需与媒体库页面卡片和返回入口保持一致 |
| 2026-06-22 | v1.52 | 记录媒体库分类浏览页与媒体列表页实现落地、验证结果、feature 依赖边界扫描和 CachedGenre 兼容表创建维护 | v1.51 只完成计划校准；本轮已按 ADR-0025 完成代码实现并补充执行留痕 |
| 2026-06-22 | v1.51 | 新增媒体库分类浏览页（全部/类型/文件夹三 tab）与媒体列表页计划，经 grilling + 实跑校准定稿：`Genre` 无 itemCount、`MediaQuery.recursive` 三态、`MediaListFilter` 在 domain 装引用、新模块 `feature:library-browser` 砍 `:shared:data` 依赖、`Filters=IsFolder`/`IncludeItemTypes=Folder` 实跑排除（folder 列表改客户端 `type==Folder` 过滤） | 见 ADR-0025；点击媒体库卡片进入浏览页，点类型/文件夹卡片进入媒体列表页，单层下钻 |
| 2026-06-20 | v1.48 | 设置页预留应用语言设置并锁定简体中文，演职人员类别标签改为按当前应用展示语言格式化 | 用户要求演职人员内容信息按应用展示语言显示，并要求应用语言选项目前点击无效、锁定简体中文；见 ADR-0023 |
| 2026-06-21 | v1.50 | 媒体库分类栏缩略图卡片、设置页缓存清理功能、详情页字幕轨道语言摘要副标题、`YanamixDropdownMenuItem` subtitle 支持 | Library CategoryRail 改为带库图片的卡片式布局，Settings 新增清理缓存入口与确认弹窗，Details 字幕选择器显示语言代码摘要；涉及 domain / datasource / data / app-shell / foundation / feature 跨层 |
| 2026-06-21 | v1.49 | 新增演职人员详情页：`shared:feature:person-details` 模块、`PersonDetailsRoute`、`AppRoute.PersonDetails`、Emby 人物详情与参演作品读取、详情页 CreditCard 可点击跳转 | 见 ADR-0024、`PLAN.md`；人物页独立路由与状态，不并入 `feature/details` |
| 2026-06-20 | v1.47 | 详情页在“季”下方新增演职人员卡片，并补充 `MediaDetail.credits` / Emby `People` 映射链路 | 用户要求媒体详情页“季”的下方增加演职人员卡片；字段流影响 domain / datasource / data fake / feature，见 ADR-0023 与 `docs/protocols/01-emby.md` |
| 2026-06-20 | v1.46 | 详情页四项体验修复：hero Logo 明暗自动选择 + 尺寸自适应、播放按钮进度可见且消除胶囊/圆角叠加、新增 Source（版本）选择器替代永不显示的视频轨选择器、简介上移至操作行下方并支持 ModalBottomSheet 全文 | 见 §5.5 P4 v1.46、根 `PLAN.md`、ADR-0023 与 `docs/fix-reports/stage-8-details-four-experience-fixes.md` |
| 2026-06-20 | v1.45 | 补登详情页布局重构与轨道选择持久化全栈实现的执行留痕（§5.5 P4 Details 新增 v1.45 实现留痕块） | 实现提交 `24a0add` 落地了 v1.44 计划（domain / datasource / data / resolver / video-player 契约 / feature 全栈），但仅新增了根 `PLAN.md` 与一行 `stage-follow-ups.md`，未按 `PLAN.md` 第 93 行要求在阶段计划补执行留痕；本条补齐实现落地与验证留痕，ADR-0023 / CONTEXT.md 已于 v1.44 建立 |
| 2026-06-20 | v1.44 | 详情页布局重构与轨道选择持久化计划经 grilling 校准，新增 ADR-0023、根 CONTEXT.md，并登记 stage-follow-ups | 见 ADR-0023 与 `PLAN.md`；grilling 澄清了轨道选择回写模型、`TrackChangeOrigin` 公共契约、mpv ordinal 反向映射边界、`ResolvePlaybackTargetUseCase` 独立拆分等 7 项架构决策 |
| 2026-06-19 | v1.43 | Compose Multiplatform plugin 由 1.11.0 升级到 1.11.1，消除"runtime dependencies' versions don't match with plugin version"告警 | JB compose plugin 1.11.0 的 BOM 将运行时库约束到 1.11.1（patch），导致 plugin 1.11.0 与库 1.11.1 不匹配告警；升级 plugin 到 1.11.1 使二者对齐；属小变更 |
| 2026-06-19 | v1.42 | 消除构建期 Skiko 版本兼容告警：material-icons 由 `androidx.compose.material:material-icons-*:1.7.6` 改为 `org.jetbrains.compose.material:material-icons-*:1.7.3`（JB 坐标，由 compose BOM 对齐到 1.11.x，不再传递拉入旧 `androidx.compose.ui:ui-*-desktop:1.6.0` + skiko 0.7.7）；coil 由 3.0.4 升级到 3.5.0（其 skiko 约束由 0.8.4 升至 0.144.6，与 Compose Multiplatform 1.11.0 对齐） | 既有依赖告警长期未处理；属小变更，不改 route/导航契约/模块边界，仅调整 version catalog 坐标与版本 |
| 2026-06-19 | v1.41 | Details hero 布局重排：hero 高度 35%→55%，海报/名称/元数据/简介预览上移叠加到 hero 下边缘，渐变遮罩加强，播放/收藏按钮保留在 hero 下方，完整简介保留在下方独立区 | 用户要求将海报、名称、简介放到顶部媒体展示图片靠下边缘并适当加宽该图片展示部分；属于 P4 范围内小变更，不改 route/导航契约/模块边界 |
| 2026-06-18 | v1.39 | 修正 desktop window chrome 的 app/shared 边界，移出 app 中非必要 UI 代码 | 用户要求 app 只作为应用入口、UI 使用 shared 自适应 UI；此前 v1.24-v1.38 将窗口控制按钮视觉留在 `app/desktop`，现改为 shared 承载可视 UI、app 仅保留窗口创建与 Win32/JNA 适配，见 ADR-0020 修订 |
| 2026-06-17 | v1.38 | 横屏页面返回入口移出左侧栏、改为内容区左上角浮层，并固化“未经指定不向横屏侧边栏新增任何按钮” | 用户要求横屏 UI 拥有返回按钮的页面不得把返回按钮加入侧边栏，且之后除非指定任何按钮不准加入侧边栏；横屏原仅靠侧栏返回项返回，故同时新增内容区左上角返回浮层，见 ADR-0022 |
| 2026-06-17 | v1.37 | 修复添加 / 编辑服务器弹窗聚焦切换时的高度抖动，弹窗尺寸只随增删备选线路变化 | 多轮排查后定位根因为 Material 浮动标签上浮 / 下沉动画（叠加必填提示文本）使输入框测量高度在动画期间变化；按用户决定保留浮动标签并新增 `Modifier.lockGrownHeight()` 锁定字段高度只增不减。曾尝试的“聚焦关闭自动滚动”方案经用户复核确认非根因、已回退恢复默认 `BringIntoViewRequester` |
| 2026-06-17 | v1.36 | 修复添加服务器弹窗输入框聚焦时的细微抖动 | 用户反馈添加服务器窗口每个输入框拿到焦点时整个弹窗会轻微抖动；稳定 Dialog 文本区域与表单输入行宽度测量 |
| 2026-06-17 | v1.35 | 补充服务器弹窗端口默认值、连接成功绿色提示和服务器列表编辑选项 | 用户要求 http/https 地址默认填充端口并可覆盖、测试连接成功提示为绿色、服务器列表通过选项菜单提供编辑入口 |
| 2026-06-17 | v1.34 | 移除服务器管理页独立测试连接按钮，并将登录/连接/账号密码失败反馈收回到添加服务器弹窗内 | 用户要求不需要测试连接按钮，登录时直接判断连接与线路账号密码是否正确，不在服务器管理页面显示连接测试信息 |
| 2026-06-17 | v1.33 | 修正添加服务器弹窗必填字段范围和触发式错误展示 | 用户明确只有写明“选填”的字段才可选；其余字段初始不标红，失焦后或点击登录后才展示缺失必填错误 |
| 2026-06-17 | v1.32 | 添加服务器弹窗改为结构化表单，并扩展服务器连接线路 domain/data 契约 | 用户要求添加 Emby 服务器弹窗支持服务器名称、地址/端口、路径、账号密码和可增删的备选线路；备选线路不能只停留在 UI state，见 ADR-0021 |
| 2026-06-17 | v1.31 | 服务器管理页 state holder 提升到 app-shell 长期持有，短加载延迟显示加载指示器，并将标题高度对齐媒体库页 | 用户要求切换服务器管理页时短加载不显示“加载中”以避免屏闪，并统一竖屏 UI 下服务器管理页和媒体库页页面标题高度 |
| 2026-06-17 | v1.30 | Android edge-to-edge 竖屏内容避让改为状态栏 + 顶部间距 + 半个悬浮按钮高度，桌面竖屏保持完整按钮高度避让 | 用户截图指出 v1.29 后 Android 页面标题与左上角展开按钮间隙仍过大，且桌面端竖屏无此问题；v1.29 的完整按钮高度避让仍过于保守 |
| 2026-06-17 | v1.29 | 收紧 Android 竖屏内容顶部安全空间，减少页面内容与展开悬浮栏之间的间隙 | 用户反馈 Android 竖屏 UI 页面内容和展开悬浮栏之间间隙过大；定位为 `portraitContentPadding` 额外底部间距导致页面内容整体下推 |
| 2026-06-17 | v1.28 | 修复 desktop 控制按钮矩形未可靠发布到 Win32 命中状态，解决按钮继续被判为标题区的问题 | 用户反馈 v1.27 后仍不可点击且无悬停；定位为 `SideEffect` 不保证在 `onGloballyPositioned` 更新按钮 bounds 后重跑，窗口过程可能持续读取空按钮矩形 |
| 2026-06-17 | v1.27 | 修复 desktop 控制按钮命中坐标系原点错位（按接收消息窗口而非固定父窗口换算），解决按钮不可点击 / 无悬停 | 用户反馈 v1.26 后按钮仍不可点击且无悬停高亮，提示排查渲染层级；定位为子渲染窗口偏移导致命中点与 boundsInWindow 原点错位 |
| 2026-06-17 | v1.26 | 修复 desktop 控制按钮在横竖屏不可点击（高 DPI 坐标换算），并将竖屏侧边栏展开改为覆盖整个纵轴（含底部导航栏） | 用户反馈 v1.25 后控制按钮不可点击、竖屏侧边栏应覆盖底部导航栏 |
| 2026-06-17 | v1.25 | 修复 v1.24 desktop 窗口拖拽 / 边缘缩放失效、补齐最小化 / 最大化悬停高亮、为内容预留窗口控制顶部安全区、竖屏侧边栏展开加浅灰遮罩并让出底部导航栏 | 用户 Windows 实跑反馈窗口拖拽 / 缩放不可用、控制按钮悬停缺失、内容与控制组件重合、竖屏侧边栏缺遮罩；沿用 ADR-0020 窗口框架决策修复运行期行为 |
| 2026-06-16 | v1.24 | 重构 desktop 窗口控制为保留系统窗口框架 + JNA 窗口过程接管，替代 v1.9–v1.11 的 undecorated + 透明拖拽方案 | 用户要求参考 Animeko 隐藏标题栏 / 应用内窗口控制 / 系统窗口动画的实现方法落地；恢复系统级窗口动画、Aero Snap、阴影与原生缩放，见 ADR-0020 |
| 2026-06-16 | v1.23 | 补充竖屏侧边栏拖动过程中的位置跟随 | 用户要求拖动过程中侧边栏要跟随 |
| 2026-06-16 | v1.22 | 细化竖屏侧边栏拖动关闭为松手时按最后一段方向判定，并移除外部点击关闭层的点击反馈 | 用户要求拖动关闭可长按保持，按最后一段拖动方向决定关闭或保持开启，且点击非侧边栏区域关闭不要焦点高亮和点击动画 |
| 2026-06-16 | v1.21 | 补充侧边栏中段入口取消垂直居中，并为竖屏展开侧边栏增加点击外部关闭与左滑关闭 | 用户要求侧边栏中段图标取消居中，竖屏 UI 展开侧边栏可点击非侧边栏区域收起并可向左滑动关闭 |
| 2026-06-16 | v1.20 | 修正横屏侧边栏图标同步动画为固定端点插值，替代 v1.19 的当前宽度端点方案 | 用户指出展开 / 收起时图标应只在收起态按钮中心与展开态位置之间略微左右移动，当前写法会导致左右弹跳 |
| 2026-06-16 | v1.19 | 补充横屏侧边栏图标随展开 / 收起宽度动画同步移动 | 用户建议收起侧边栏时图标同步移动到按钮居中位置，打开侧边栏时也同步移动 |
| 2026-06-16 | v1.18 | 将横屏侧边栏收起态图标调整为按钮内居中，替代 v1.17 的起点对齐方案 | 用户要求侧边栏图标位于按钮居中 |
| 2026-06-16 | v1.17 | 补充横屏侧边栏收起时横排标签随宽度缩小逐步收入，并稳定收起态图标对齐 | 用户要求横屏 UI 收起动画也要做横排文本的逐渐收入，同时修复收起时图标会弹跳一下的问题 |
| 2026-06-16 | v1.16 | 将横屏侧边栏展开标签改为横排裁剪式逐步露出，替代 v1.15 的延后显示方案 | 用户要求横屏 UI 侧边栏展开的文本动画保持横排文字，并随着侧边栏宽度扩大逐渐伸出完整文本 |
| 2026-06-16 | v1.15 | 补充竖屏页面标题避让浮层按钮，并延后横屏侧边栏完整标签显示到宽度过渡完成后 | 用户要求任意页面竖屏 UI 标题不能与侧边栏展开按钮重合，并修复横屏侧边栏展开瞬间文本从竖排到横排切换 |
| 2026-06-16 | v1.14 | 补充竖屏悬浮导航按钮与侧边栏融合，并为竖屏 / 横屏侧边栏展开收起添加过渡动画 | 用户要求竖屏 UI 侧边栏展开按钮悬浮显示在左上角，展开侧边栏时和侧边栏融合，并为竖屏 UI 和横屏 UI 侧边栏展开收起添加过渡动画 |
| 2026-06-16 | v1.13 | 修正竖屏 Android 导航呈现：取消顶部标题栏，侧边栏展开改为定宽面板而非全屏覆盖 | 用户要求竖屏 UI 安卓端侧边栏不能展开时覆盖全屏，并取消竖屏 UI 安卓端标题栏 |
| 2026-06-16 | v1.12 | 补充 Android 方向切换时保持 Activity / Compose 内容树，只更新 adaptive 布局 | 用户要求 Android 端屏幕方向切换时不重新加载内容，只更新布局 |
| 2026-06-16 | v1.11 | 补充 desktop 顶部透明窗口拖拽区 | 用户确认标题与控制组件效果正确后要求增加窗口可拖拽区域；该变更只影响 desktop 窗口壳 |
| 2026-06-16 | v1.10 | 修正 desktop 窗口控制呈现：移除顶部标题栏占位，改为右上角系统图标字体控制覆盖层 | 用户指出顶部显眼类标题栏不需要，侧边栏和页面区域应直接覆盖完整 y 轴，并要求控制组件使用系统风格 |
| 2026-06-16 | v1.9 | 补充 desktop 自绘标题栏与应用内窗口控制任务，并记录实现结果 | 用户要求调研 Animeko Windows 端隐藏系统标题栏并将控制组件嵌入应用 UI 的做法后应用到本项目；该变更属于 desktop 导航 shell 视觉壳，不改变导航契约 |
| 2026-06-15 | v1.8 | 修正 P3 横屏侧边栏收起 / 展开实现记录，移除把 `NavigationRail` 作为独立侧栏组件的表述 | 用户指出收起侧边栏行为被误实现为错误布局；P3 要求是同一个左侧栏展开显示标签、收起仅显示图标，内容区保留在右侧 |
| 2026-06-15 | v1.7 | 补充 P3 横屏侧边栏顶部展开 / 收起按钮实现记录 | 用户指出 P3 交付遗漏侧边栏展开按钮；该修正补齐 `03-adaptive-ui.md` 的横屏侧边栏顶部固定展开按钮要求：展开完整侧边栏，收起后侧边栏仅显示图标 |
| 2026-06-15 | v1.6 | 记录 P3 导航 shell 重构实现结果、缓存禁用占位、统一返回入口和验证证据 | P3 已将 app-shell 裸导航组件收口到 foundation wrapper，并保持 ADR-0006 自有导航状态与导航地图 route 契约不变 |
| 2026-06-15 | v1.5 | 记录 P2 adaptive 输入模式与形态模型实现结果、入口注入策略与验证证据 | P2 已补齐 InputMode、UiFormFactor、LocalIsTv 等 adaptive 契约；导航 shell 视觉重构继续按 P3 执行 |
| 2026-06-15 | v1.4 | 记录 P1 Material3 foundation wrapper 完整化实现结果、验证证据与后续调用点迁移边界 | P1 已补齐 foundation wrapper API；业务页面调用收口仍按 P3/P4/P5 迁移清单继续，避免把后续页面重构静默并入 P1 |
| 2026-06-15 | v1.3 | 明确 Stage 8 adaptive UI 调整/重构以现有导航契约为基线，并补充对应阶段范围 | 用户补充当前阶段意图：在现有导航基础上调整/重构自适应 UI，计划需把该约束作为当前有效依据 |
| 2026-06-15 | v1.2 | 记录 P0 文档与契约校准结果，并引用迁移清单文档 | P0 已完成 adaptive UI 文档校准、wrapper 命名决策、裸 UI 使用点扫描与导航契约范围确认 |
| 2026-06-14 | v1.1 | 同步 Stage 8 基线，引用已补齐的 adaptive UI 文档 | `docs/architecture/03-adaptive-ui.md` 已补充竖屏/横屏与输入尺寸策略，避免计划仍描述文档缺失 |
| 2026-06-14 | v1.0 | 新增阶段 8 Material3 UI 与导航体验重构计划 | 用户要求阶段 8 大幅优化 UI 和导航，并在计划中融入组件封装、输入模式开关、TV 后续适配扩展点；同时暂时忽略阶段 6 已忽略任务与阶段 7 功能 |
| 2026-06-29 | v1.95 | 新增图片加载与动画策略：统一 crossfade 动画、窗口外预加载、推荐页专属策略、失败退避重试、Coil 内存缓存命中绕过子组合直接渲染 | 用户要求统一图片加载体验且已加载内容不反复进加载态；延续 v1.76/v1.94，方案 C 查 Coil 内存缓存命中用 `AsyncImagePainter`+`Image(painter)` 绕过 `SubcomposeAsyncImage` 子组合闪烁；见 ADR-0030 与 `docs/research/image-loading-strategy-grilling.md` |
