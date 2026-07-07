# ADR-0028: Stage 8 Search Results Experience

## Status

Accepted

## Context

Stage 8 已把搜索页从占位页推进到可扫描结果页。当前新需求要求搜索页提供搜索范围选项、结果筛选、排序和多种展示样式，并支持演员作为独立人物结果进入既有人物详情页。

该变更影响 `shared:domain` 搜索返回模型、`datasource-api` 搜索契约、Emby 协议调用、`shared:data` repository 转发、`feature:search` 页面状态和 app-shell 导航回调，属于 Stage Plan 中变更。

2026-06-26 追加需求要求：用户未输入搜索词时，搜索结果区域展示由服务器接口获取的搜索建议，建议以只显示文本的不等大气泡网格呈现。

2026-06-26 追加反馈：搜索页未输入建议内容过少。空 `/Search/Hints` 后回退到 `/Users/{UserId}/Items/Latest` 若省略 `Limit`，会落入 Emby 服务端较小默认返回量。

2026-06-26 追加反馈：固定列懒网格会让只含文本的建议气泡产生过大空隙；气泡应只按文本改变宽度，文本不换行、不改变高度，气泡在 x/y 方向紧贴排列。

2026-06-26 追加反馈：搜索范围的电影 / 剧集 / 演员不应使用勾选框，也不应三等分占满整行；范围选项应靠左排列，只在选中时高亮。

2026-06-26 追加反馈：搜索建议气泡云当前左对齐过于规整，x/y 间距也需要稍微拉大；气泡云每行应按居中对齐排布。

2026-06-26 追加需求：年份、标签、类型、分级筛选项内容直接以服务器为单位获取；点击这些筛选行后再弹出多选窗口，选择完成后在对应选项下方以标签文本形式展示已选项目。

2026-06-26 追加反馈：筛选选项和选择后的标签应处于同一个容器；年份筛选需要在年份列表上方展示按已有年份归并出的年代项；Emby `/Years` 返回了非年份数字 `1`，标签未全量拉取，类型为空但服务器实际有类型内容。

2026-06-26 追加确认：筛选“类型”不是 Movie / Series / Actor 这种搜索范围或媒体对象类型，而是从整个服务器所有媒体库获取的媒体类型/Genre；当前 `/ItemTypes` 方案语义错误，导致类型选框没有用户验证过的服务器类型数据。

2026-06-27 追加需求：搜索结果中的媒体卡片也要显示年份，并且 Series 等跨年份内容需要显示年份跨度。搜索结果不应只显示单个 `ProductionYear`，否则缺少 `ProductionYear` 但有 `PremiereDate` 的条目会没有年份，且有 `EndDate` 的剧集无法展示跨度。

## Decision

搜索页采用以下方案：

- 搜索范围为电影、剧集、演员三项；默认电影和剧集开启，演员关闭；至少保留一个范围开启。范围选项使用靠左排列的状态按钮，选中时高亮，未选中时不高亮；不使用勾选框，也不按三等分占满一整行。
- 电影 / 剧集继续通过 `GET /Users/{UserId}/Items?SearchTerm=...&IncludeItemTypes=Movie,Series&Recursive=true` 查询。
- 演员搜索通过 `GET /Persons?SearchTerm=...&UserId=...` 查询，返回独立人物结果。
- 搜索结果模型扩展为 union：媒体结果与人物结果。人物结果点击进入既有 `AppRoute.PersonDetails`，不新增页面或顶层目的地。
- 搜索范围变化重新请求服务器；结果类型、标签、年份、官方分级、收藏状态、播放状态筛选，以及排序和展示样式均在当前结果集上客户端处理。
- 筛选项内容按服务器获取，不再从当前搜索结果集派生。已废弃 / Superseded：筛选“类型”使用 `GET /ItemTypes` 并映射 Movie / Series。当前有效方案：筛选“类型”表示服务器全库媒体类型/Genre，Emby 使用 `GET /Genres` 携带 `UserId`、`Recursive=true`、`IncludeItemTypes=Movie,Series` 按服务器读取，并按 `TotalRecordCount` 使用 `StartIndex` 分页拉取全部 Genre。`GET /Tags`、`GET /Years`、`GET /OfficialRatings` 同样携带 `UserId`、`Recursive=true`、`IncludeItemTypes=Movie,Series` 并按 `TotalRecordCount` 分页。
- `/Years` 只接受四位生产年份文本；兼容响应中的 `1` 不是可展示生产年份，过滤掉而不是进入年份筛选。
- 搜索结果请求携带 `Fields=Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate`，`BaseItemDto.Genres` 映射到 `MediaItem.genres`，客户端按选中的 Genre 过滤媒体结果；`ProductionYear` 缺失时从 `PremiereDate` 映射开始年份，`EndDate` 映射结束年份；人物结果在选择 Genre 时不匹配该条件。
- 筛选底部弹窗采用主筛选页 + 二级多选窗口：类型、标签、年份、官方分级四行点击后打开多选窗口；用户勾选完成并确认后，已选项以文本标签显示在对应筛选行同一容器内。年份多选窗口在具体年份列表上方展示年代项，年代由服务器返回的已有年份归并得到，例如存在 1967 时展示 `1960s`，重复年代合并。播放状态保留单选下拉，收藏筛选保留开关。
- 排序支持相关性、标题、年份、播放状态。相关性保留 Emby 返回顺序；标题和年份支持升序 / 降序；播放状态固定为继续观看、未观看、已观看。
- 展示样式支持现有列表、媒体库海报卡片、背景横版卡片、横幅长卡片。横幅长卡片使用 Emby Banner 图片；缺 Banner 时以卡片占位展示标题，不用其他图片伪装为横幅。
- 搜索结果媒体副标题显示媒体类型、年份信息和官方分级；年份信息按 `ProductionYear ?: PremiereDate.year` 与 `EndDate.year` 组成，Series 有开始年份但缺少结束年份时显示 `开始年份-至今`，`至今` 通过 `AppDisplayLanguage` 分支提供。
- 背景横版卡片和横幅长卡片都使用网格卡片布局，不使用列表布局；卡片列数通过 adaptive grid 的最小单元宽度控制，保证窄屏一列、宽屏按可用宽度增加列数。
- 剧集搜索结果在卡片右上角显示总集数。数据来源使用 Emby Items 返回的 `BaseItemDto.ChildCount`，映射到 domain `MediaItem.episodeCount`；不为角标额外请求详情或集列表。
- 用户未输入搜索词时，搜索页通过 `MediaRepository.searchSuggestions(SearchSuggestionQuery)` 获取当前服务器搜索建议；Emby 实现优先使用 `GET /Search/Hints?SearchTerm=&UserId=...`，服务端响应可为 `SearchHintResult.SearchHints[]` 对象包装或原始 `SearchHint[]` 数组，建议文本从 `MatchedTerm` / `Name` 映射。若该端点成功但返回空建议，则使用 `GET /Users/{UserId}/Items/Latest?IncludeItemTypes=Movie,Series&Limit=100` 的 Movie / Series 标题作为未输入状态建议文本。
- 搜索建议只在搜索结果区域展示文本气泡，不展示图片、类型或副标题；点击建议文本后填入搜索框并触发既有搜索结果请求。
- 搜索建议气泡使用流式布局展示；气泡文本单行显示、不换行，气泡宽度由文本内容和既有内边距决定，气泡之间使用既有设计间距 `spacingS` 稍微拉开 x/y 距离，并且每行按居中对齐排布。固定列懒网格方案已废弃 / Superseded，因为它会让短文本气泡占用固定列宽并形成过大空白；零间距左对齐方案已废弃 / Superseded，因为它让气泡云视觉过于规整。
- 展示样式持久化到 `SettingsStore`；搜索范围、筛选和排序不持久化。
- 新增 UI 文案通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。

## Consequences

- `MediaItem` 需要携带 `contentRating`、`genres`、`tags` 和 `episodeCount`，用于搜索结果筛选与剧集卡片角标；已有构造路径通过默认值保持兼容。
- `MediaItem` 需要携带 `isFavorite`，用于搜索页收藏筛选；已有构造路径通过默认值保持兼容。
- `MediaImageKind` 需要补充 `Banner`，Emby mapper 需要把 `ImageTags["Banner"]` 映射为横幅图。
- `MediaRepository` 与 `MediaDatasource` 保留原 `search()` 媒体搜索方法，同时新增 `searchResults()`，避免一次性破坏既有调用方。
- `MediaRepository` 与 `MediaDatasource` 新增 `searchSuggestions()`，不支持的数据源默认显式返回 `Unsupported`，上层展示真实错误，不伪装为空建议。
- `MediaRepository` 与 `MediaDatasource` 新增 `searchFilterOptions()`，不支持的数据源默认显式返回 `Unsupported`；`shared:data` 只转发，不缓存筛选项。
- `datasource:emby` 在媒体与人物同时请求时不返回静默部分成功；任一请求失败即暴露失败。
- 该变更不改变 `Search` 顶层 destination，不新增 route，不改变 ADR-0006 app-shell 自有导航状态边界。

## Verification

- domain / datasource-api 契约测试覆盖默认 `searchResults()` 映射。
- Emby datasource 测试覆盖 `/Persons` 请求参数和媒体 + 人物组合结果。
- search feature 测试覆盖至少一个搜索范围、筛选、排序和展示样式持久化。
- Emby datasource 测试覆盖 `/Search/Hints` 空 `SearchTerm` 请求、对象包装响应文本映射、原始数组响应，以及空 hints 后使用 `/Users/{UserId}/Items/Latest` 标题生成未输入状态建议；search feature 测试覆盖建议初始化加载与点击建议触发搜索。
- Emby datasource 测试覆盖 Latest 回退请求携带 `Limit=100`；人工验证搜索页空输入建议在不同窗口尺寸下按文本气泡流式排列，气泡每行居中且 x/y 间距轻量分隔。
- Emby datasource 测试覆盖 `/Genres`、`/Tags`、`/Years`、`/OfficialRatings` 请求参数和映射，包含 `/Genres` 按 `TotalRecordCount` 分页、搜索结果请求携带并映射 `Genres`、`PremiereDate`、`EndDate`、`/Tags` 按 `TotalRecordCount` 分页、`/Years` 过滤非四位年份值；search feature 测试覆盖服务器筛选项映射、Genre 类型筛选、年份年代筛选、收藏筛选和搜索媒体年份跨度显示。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-27 | v1.1 | 搜索结果媒体卡片补充年份跨度显示，并要求 Items 搜索请求 `PremiereDate,EndDate` | 用户要求搜索结果媒体卡片也显示年份且需要显示跨度；只依赖 `ProductionYear` 会导致部分条目缺年份 |
| 2026-06-26 | v1.0 | 新增搜索范围、筛选、排序、展示样式、人物结果与搜索建议体验决策 | Stage 8 搜索结果体验增强 |
- Gradle 验证目标包含 `:shared:domain:allTests`、`:datasource:datasource-api:allTests`、`:datasource:emby:allTests`、`:shared:data:allTests`、`:shared:feature:search:allTests`。
