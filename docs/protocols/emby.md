# Emby 协议接入指引

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["protocols/emby"],"sources":["docs/history/legacy/adr/0069-list-membership-local-derivation.md","docs/development/data/local-membership.md"]} -->

> 阅读边界（2026-10-02）：本文保留分版本协议核对与历史实施记录；`S4/S5/S6/S8` 是建设期标识，不是现行开发顺序或范围门禁。勾选只说明当时记录的核对/交付，未勾选不证明当前没有实现。当前认证见 [服务器认证](../architecture/server-authentication.md)，同步与用户态见 [本地成员契约](../development/data/local-membership.md)，图片见 [图片规范](../development/ui/image-loading.md)。本次按 `2e92a2f8` 校准 §E.1；其他端点、播放条款与历史数字没有因此获得当前版本的全面验收。

> 本文是一份**协议索引**，不是 API 全文。它的目的：给实现者（人或 AI agent）一份
> 「权威来源 + 阶段 4 端点清单 + 必须核对项 + fixtures 约定」，
> 防止凭记忆生成端点 / 字段——尤其是把 Emby 和 Jellyfin 混淆。
>
> **铁律：本文里所有以「候选」标注的端点路径、参数、字段，都必须先在第 1 节权威来源核对后再写进代码。**
> 核对完打勾并记录权威来源位置。本文不替代 spec，只是带你快速定位到 spec 的对应位置。
> 本文中S4表示Stage 4建议实现的api调用

---

## 0. 版本绑定（先填这里）

| 项                   | 值        |
| ---------------------- | ----------- |
| 参照的 emby SDK 版本 | 4.9.5.0   |
| 本文最近一次核对日期 | 2026.5.31 |
| Stage 4.1 核对状态 | 已完成 |

> Emby 的 SDK / REST 文档随服务器版本自动更新，端点与字段会随版本变化。
> 任何来自**其他版本**的描述（包括本文残留的候选值、训练数据里的记忆、Jellyfin 的经验）都必须重新核对。

---

## 1. 权威来源

2026-10-04来源位置修订：本机SDK已授权归档至`docs/history/vendor/emby-sdk/`，下文旧路径保留当时核对记录；当前定位、旧注释别名和clone不可用边界见[外部资料索引（归档索引）](../history/archive.md#source-5ccf385a9e8feb49eb7748dca318eb5bbaeefc57)。接口内容与原版本证据不因移动改变。

1. **Emby SDK 本地包**：docs/external/emby-sdk
   含离线文档 + 6 种以上语言的 REST client 源码。

  - Stage 4.1 已确认最终本地参考目录为 `docs/external/emby-sdk`。
  - `docs/protocol/emby-sdk` 不是当前仓库中的有效协议来源路径；后续文档与实现计划统一以 `docs/external/emby-sdk` 为准。

   - 我们**不**用它的 client 代码当依赖（Yanamix 手写 Ktor + 自己的 DTO/mapper）。
   - 它的强类型 client（如 TS / Java / C# 版）可作**交叉校验**：拿不准字段名时翻一份对照。

> 实现规则：**端点路径、查询参数、请求/响应 schema 一律以来源 1 为准；字段名拿不准时用来源 1 强类型 client 交叉确认。**

### 1.1 Stage 4.1 核对记录

本节是阶段 4.1 的完成记录。后续 4.2+ 每个写进代码的 endpoint、query 参数、request/response 字段，都应能回到下表或同目录 SDK 文件继续追溯。

| 能力 | Stage 4 使用结论 | 本地来源 |
| --- | --- | --- |
| SDK 版本与路径 | 使用 `docs/external/emby-sdk`，版本 `4.9.5.0 Release`；SDK 仅作离线参考，不作为 runtime 依赖。 | `docs/external/emby-sdk/Version.txt` |
| 认证 header | `Authorization` 与 `X-Emby-Authorization` 都被 SDK 描述为可用 header 名；登录接口的生成客户端参数名为 `X_Emby_Authorization`，实际发送 `X-Emby-Authorization`；schema 为 `Emby UserId="...", Client="...", Device="...", DeviceId="...", Version="...", Token="..."`。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `postUsersAuthenticatebyname`；`Documentation/index.json` Authentication |
| 登录 | `POST /Users/AuthenticateByName`；body 为 `Username` + `Pw`；返回 `AccessToken`、`User`、`SessionInfo`。后续请求优先用 `X-Emby-Token` header 携带 token，不把 token 放 URL query。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Users/AuthenticateByName` 与 `AuthenticateUserByName`；`SampleCode/RestApi/TypeScript/api.ts` 的 `AuthenticateUserByName` / `AuthenticationAuthenticationResult` |
| 系统信息 | `GET /System/Info` 返回 `SystemInfo`。`GET /System/Info/Public` 返回 `PublicSystemInfo`，但 SDK 4.9.5.0 的 OpenAPI 与 HTML reference 仍标注 `Requires authentication as user`；阶段 4 实现连接测试前不能把“匿名可用”写死为假设，需要实测或显式处理 401。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/System/Info`、`/System/Info/Public`；`Documentation/reference/RestAPI/SystemService/getSystemInfoPublic.html` |
| 登出 | `POST /Sessions/Logout`，要求 user authentication，成功为空响应。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Sessions/Logout`；`SampleCode/RestApi/TypeScript/api.ts` 的 SessionsService |
| 用户视图 | `GET /Users/{UserId}/Views`；`UserId` 为 path 参数，`IncludeExternalContent` 在 OpenAPI 中为 required query boolean；返回 `QueryResult<BaseItemDto>`。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Users/{UserId}/Views` |
| Items / browse / search | `GET /Users/{UserId}/Items`；Stage 4 主要 query 为 `ParentId`、`IncludeItemTypes`、`Recursive`、`SearchTerm`、`SortBy`、`Fields`、`StartIndex`、`Limit`、`Ids`、`EnableUserData`、`EnableImages`、`ImageTypeLimit`、`EnableImageTypes`；返回 `QueryResult<BaseItemDto>`，分页字段为 `Items` 与 `TotalRecordCount`。Stage 8 媒体库分类内容行和搜索结果媒体卡片读取 `BaseItemDto.ProductionYear ?: BaseItemDto.PremiereDate.year` 作为开始年份，读取 `BaseItemDto.EndDate.year` 作为结束年份；Series 缺少 `EndDate` 时 UI 显示 `开始年份-至今`。Browse / Items 与搜索结果请求的 `Fields` 需包含 `PremiereDate,EndDate`；Latest 推荐轮播和 Resume 继续观看不为该副标题规则请求日期字段。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Users/{UserId}/Items`、`QueryResult_BaseItemDto`；`SampleCode/RestApi/TypeScript/api.ts` 的 `getUsersByUseridItems`、`BaseItemDto.ProductionYear` / `PremiereDate` / `EndDate` |
| Continue Watching / Resume | `GET /Users/{UserId}/Items/Resume`；Stage 8 媒体库继续观看行使用 `IncludeItemTypes=Movie,Episode`、`Recursive=true`、`EnableUserData=true`、`EnableImages=true`、`EnableImageTypes=Primary,Backdrop,Logo,Thumb`、`Fields=Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags`；返回 `QueryResult<BaseItemDto>`。Episode 展示依赖 `BaseItemDto.SeriesName`、`ParentIndexNumber`、`IndexNumber` 和 `Name`；同页详情导航依赖 episode 的 `SeriesId` 作为所属剧集 ref。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Users/{UserId}/Items/Resume`、`BaseItemDto.SeriesName` / `SeriesId` / `ParentIndexNumber` / `IndexNumber`；`SampleCode/RestApi/TypeScript/api.ts` 的 `BaseItemDto.SeriesName` |
| Search filter options | Stage 8 搜索筛选项以服务器为单位读取：筛选“类型”使用 `GET /Genres` 表示服务器全库媒体类型/Genre；标签、年份、官方分级使用 `GET /Tags`、`GET /Years`、`GET /OfficialRatings`。这些端点携带 `UserId`、`Recursive=true`、`IncludeItemTypes=Movie,Series`，按 `TotalRecordCount` 使用 `StartIndex` 分页拉取全部选项；`/Years` 只接受四位生产年份文本。已废弃 / Superseded：使用 `/ItemTypes` 作为筛选“类型”来源。搜索结果请求携带 `Fields=...,Genres,Tags,PremiereDate,EndDate`，将 `BaseItemDto.Genres` 映射到 `MediaItem.genres` 用于客户端类型筛选，并将 `PremiereDate` / `EndDate` 映射为媒体副标题年份跨度。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `getGenres`、`getTags`、`getYears`、`getOfficialRatings`；[搜索体验 ADR-0028](../adr/0028-stage-8-search-results-experience.md) |
| 单条详情 | `GET /Users/{UserId}/Items/{Id}` 返回 `BaseItemDto`；SDK 4.9.5.0 的该方法不暴露 `Fields` query。若 Stage 4 详情需要强制指定 `ProviderIds`、`Overview`、`People` 等字段，优先用 `GET /Users/{UserId}/Items?Ids=...&Fields=...&EnableUserData=true` 复核，不在代码中猜测 detail endpoint 的额外 query。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Users/{UserId}/Items/{Id}`；`SampleCode/RestApi/TypeScript/api.ts` 的 `getUsersByUseridItemsById` |
| 季 / 集 | `GET /Shows/{Id}/Seasons` 与 `GET /Shows/{Id}/Episodes`；二者支持 `UserId`、`Fields`、`EnableUserData` 等查询参数；Episodes 额外支持 `Season` / `SeasonId`。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Shows/{Id}/Seasons`、`/Shows/{Id}/Episodes`；`SampleCode/RestApi/TypeScript/api.ts` 的 TvShowsService |
| 图片 | 媒体项图片使用 `GET /Items/{Id}/Images/{Type}` 或 `GET /Items/{Id}/Images/{Type}/{Index}`；可带 `MaxWidth`、`MaxHeight`、`Width`、`Height`、`Quality`、`Tag` 等 query。Stage 4 只生成图片 URL，不把 token 放入 UI 文案。 | `Documentation/Download/openapi_v2_noversion.json` 的 image paths；`Documentation/index.json` Images |
| UserData 读取 | `BaseItemDto.UserData` / `UserItemDataDto` 字段包括 `PlaybackPositionTicks`、`PlayCount`、`IsFavorite`、`LastPlayedDate`、`Played`、`PlayedPercentage`。Stage 4 只读并映射通用 resume / watched；写入留到 Stage 5。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `BaseItemDto`、`UserItemDataDto` |
| Search favorite filter | Stage 8 搜索页收藏筛选读取 `BaseItemDto.UserData.IsFavorite` 并映射到 domain `MediaItem.isFavorite`；筛选仍在当前搜索结果集上客户端执行，不额外请求收藏列表。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `UserItemDataDto.IsFavorite`；[搜索体验 ADR-0028](../adr/0028-stage-8-search-results-experience.md) |
| ticks | Emby ticks 为 100ns；OpenAPI 对 `StartTimeTicks` 标注 `1ms = 10000 ticks`。Stage 4 mapper 必须转换到 domain 的 `Duration` / 毫秒语义，不让 ticks 泄漏到上层。 | `Documentation/Download/openapi_v2_noversion.json` 的 video stream parameters；`SampleCode/RestApi/TypeScript/api.ts` 的 `RunTimeTicks` / `PlaybackPositionTicks` 字段 |
| PlaybackInfo | Stage 4 优先 `POST /Items/{Id}/PlaybackInfo`，body 为 `PlaybackInfoRequest`；也存在 `GET /Items/{Id}/PlaybackInfo?UserId=...` 可用于核对。Response 为 `PlaybackInfoResponse`，含 `MediaSources`、`PlaySessionId`、`ErrorCode`。 | `Documentation/Download/openapi_v2_noversion.json` 的 `/Items/{Id}/PlaybackInfo`；`SampleCode/RestApi/TypeScript/api.ts` 的 `PlaybackInfoRequest` / `PlaybackInfoResponse` |
| PlaybackInfo 媒体源字段 | `MediaSourceInfo` 中与 Stage 4 映射相关的字段包括 `Id`、`Path`、`Protocol`、`Container`、`RunTimeTicks`、`SupportsDirectPlay`、`SupportsDirectStream`、`SupportsTranscoding`、`MediaStreams`、`DirectStreamUrl`、`AddApiKeyToDirectStreamUrl`、`TranscodingUrl`、`RequiredHttpHeaders`。优先使用返回 URL，不手拼播放流地址。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `MediaSourceInfo` / `MediaStream` |
| Stage 5 播放会话上报 | `POST /Sessions/Playing`、`POST /Sessions/Playing/Progress`、`POST /Sessions/Playing/Stopped` 均要求 user authentication，body 分别为 `PlaybackStartInfo`、`PlaybackProgressInfo`、`PlaybackStopInfo`；Stage 5 最小通用字段为 `ItemId`、`PlaySessionId`、`MediaSourceId`、`PositionTicks`，可用时携带 `RunTimeTicks`。Stage 6.5.7 已将 pause 事件映射到 progress body 的 `IsPaused`。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `postSessionsPlaying`、`postSessionsPlayingProgress`、`postSessionsPlayingStopped` 与 `PlaybackStartInfo` / `PlaybackProgressInfo` / `PlaybackStopInfo` |
| Stage 5 手动已播/未播 | 手动标记已看使用 `POST /Users/{UserId}/PlayedItems/{Id}`；手动标记未看使用 `DELETE /Users/{UserId}/PlayedItems/{Id}`。SDK 还生成 `POST /Users/{UserId}/PlayedItems/{Id}/Delete` 兼容方法，但 Stage 5 采用 REST 语义更直接的 DELETE 路径。自然播放完成不调用 PlayedItems。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `postUsersByUseridPlayeditemsById`、`deleteUsersByUseridPlayeditemsById`、`postUsersByUseridPlayeditemsByIdDelete` |
| Stage 5 收藏状态决策 | `IsFavorite` 维持 Stage 4 已读取但未映射/未写入状态；收藏/取消收藏 endpoint 已在 SDK 中可定位为 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`，但不进入 Stage 5 domain 或 datasource-api 契约。收藏功能延期到 Stage 8 独立处理。 | `SampleCode/RestApi/TypeScript/api.ts` 的 `postUsersByUseridFavoriteitemsById`、`deleteUsersByUseridFavoriteitemsById`；ADR-0012 |

---

## 2. 能力域索引

下面每项给出「候选端点 / 约定」作为**查找起点**。写进代码前去第 1 节核对，核对完勾选。

### A. 连接与认证

- [x] 〔S4〕认证头格式：`Authorization` 与 `X-Emby-Authorization` 均被 SDK 描述为可用 header 名；登录接口生成客户端实际发送 `X-Emby-Authorization`；header schema 为 `Emby UserId="...", Client="...", Device="...", DeviceId="...", Version="...", Token="..."`。登录后 token 优先放 `X-Emby-Token` header，避免 query 泄漏。⚠️ Emby↔Jellyfin 此处最易混。
- [x] 〔S4〕认证头：

  - 已核对 `Authorization` 与 `X-Emby-Authorization` 在 SDK 4.9.5.0 中的可用性。
  - 已核对 header schema：`Emby UserId="...", Client="...", Device="...", DeviceId="...", Version="...", Token="..."`。
  - 登录返回的 `AccessToken` 后续优先按官方文档使用 `X-Emby-Token` header。
- [x] 〔S4〕登录：`POST /Users/AuthenticateByName`

  - body 字段：`Username` + `Pw`，不要写成 `password`。
  - 返回：`AccessToken` / `User` / `SessionInfo`。
  - 后续请求：通过 `X-Emby-Token` header 携带 token。
- [x] 〔S4〕公共系统信息：`GET /System/Info/Public`。SDK 4.9.5.0 声明该端点返回 `PublicSystemInfo`，但同时标注 `Requires authentication as user`；连接测试实现前需要实测或显式处理 401，不能把“无需鉴权”作为已确认事实。
- [x] 〔S4〕鉴权后系统信息：`GET /System/Info`。
- [x] 〔S4〕登出 / 会话失效：`POST /Sessions/Logout`。
- [ ] 〔S8+〕上报客户端能力（候选：`POST /Sessions/Capabilities/Full`）→ 可选。

### B. 媒体浏览

- [x] 〔S4〕用户的库 / 视图：`GET /Users/{UserId}/Views`，`IncludeExternalContent` 在 OpenAPI 中为 required query boolean，返回 `QueryResult<BaseItemDto>`。
- [x] 〔S4〕库内条目：`GET /Users/{UserId}/Items`，Stage 4 主要参数为 `ParentId` / `IncludeItemTypes` / `Recursive` / `SortBy` / `Fields` / `StartIndex` / `Limit` / `EnableUserData` / `EnableImages` / `ImageTypeLimit` / `EnableImageTypes`；返回 `Items` 与 `TotalRecordCount`。
- [x] 〔S4〕季 / 集：`GET /Shows/{Id}/Seasons`、`GET /Shows/{Id}/Episodes`，带 `UserId` / `Fields` / `EnableUserData`；Episodes 可带 `Season` / `SeasonId`。
- [x] 〔S8〕首页行：最近添加（`/Users/{UserId}/Items/Latest`）。SDK 4.9.5.0 TypeScript client 方法 `getUsersByUseridItemsLatest`，描述为 "Gets latest media"，参数：`UserId`(path, required)、`Limit`、`ParentId`、`Fields`、`IncludeItemTypes`、`MediaTypes`、`IsFolder`、`IsPlayed`、`GroupItems`、`EnableImages`、`ImageTypeLimit`、`EnableImageTypes`、`EnableUserData`；HTTP 返回 `QueryResult<BaseItemDto>`（SDK client 侧解包为 `Array<BaseItemDto>`）。Stage 8 媒体库顶端推荐轮播使用此端点，携带 `ParentId`(libraryId)、`IncludeItemTypes`、`Limit`、`EnableUserData`、`EnableImages`、`Fields`。
- [x] 〔S8〕分类浏览：类型 = Genres（已核实 + 实跑）。`GET /Genres`（`getGenres` `api.ts:32453`，返回 `QueryResult<BaseItemDto>`；端点 `openapi_v3.json:7877`，summary "Gets all genres from a given item, folder, or the entire library"），接受 `ParentId`/`UserId`/`IncludeItemTypes`/`Fields`/`StartIndex`/`Limit`/`Recursive`/`EnableImages`。按 `ParentId={libraryId}` 取库内类型列表，mapper 取 `Name`/`Id`（**不取 `ItemCounts`——`BaseItemDto` 无此字段**，`api.ts:1491-1539` 只有 `RecursiveItemCount`/`ChildCount`）。类型下钻过滤媒体用 `GenreIds={genreId}`（`ApiBaseItemsRequest.GenreIds?: string`，`api.ts:427`）。**实跑排除 `Filters=IsFolder` 与 `IncludeItemTypes=Folder` 作为文件夹列表取数方式**（nyamedia / Emby 4.8.0.62）：`ParentId={tvshows库}&Filters=IsFolder` 返回 `Type=Series`（45 项），`ParentId={playlists库}` 返回 `Type=Genre/Studio/Tag`（1299 项）——`IsFolder` 是布尔位，返回所有 folder-like 项（Series/Season/CollectionFolder/Genre/Studio/Tag），不是子文件夹；`IncludeItemTypes=Folder` 无 SDK 枚举、未验证有静默空风险。文件夹列表改走非递归 `browse` + 客户端过滤 `type==MediaType.Folder`。见 ADR-0025。
- [ ] 〔S8+〕分类浏览：工作室 / 人物（候选：`/Studios`、`/Persons`）→ 可选。`/Persons/{Name}` 与 `PersonIds` 参演作品查询已用于演职人员详情页（见 v1.10 / ADR-0024）。

### C. 搜索

- [x] 〔S4〕搜索：使用 `GET /Users/{UserId}/Items?SearchTerm=...&IncludeItemTypes=...&Recursive=true`。
- [x] 〔S8〕搜索人物：使用 `GET /Persons?SearchTerm=...&UserId=...` 返回独立人物结果；Stage 8 搜索页的电影 / 剧集仍走 Items 搜索，演员范围开启时追加 Persons 搜索。人物结果使用 `Id`、`Name`、`Overview`、`ImageTags.Primary` 映射为 domain 搜索人物结果，点击进入既有 `PersonDetailsRoute`。搜索页筛选使用 Items 返回的 `Tags` 与 `OfficialRating`，展示样式横幅卡片使用 `ImageTags.Banner`；剧集卡片右上角总集数使用 Items 返回的 `ChildCount` 映射为 `MediaItem.episodeCount`，不为角标追加 `/Shows/{Id}/Episodes` 请求。来源：`docs/external/emby-sdk/SampleCode/RestApi/TypeScript/api.ts` 的 `PersonsServiceApi.getPersons`。
- [x] 〔S8〕搜索建议：用户未输入搜索词时优先使用 `GET /Search/Hints?SearchTerm=&UserId=...` 获取服务器搜索建议；响应可为 `SearchHintResult.SearchHints[]` 对象包装或原始 `SearchHint[]` 数组，建议文本优先取 `MatchedTerm`，缺失时取 `Name`。真实 Emby 可对空 `SearchTerm` 成功返回 `[]`，此时使用 `GET /Users/{UserId}/Items/Latest?IncludeItemTypes=Movie,Series&Limit=100` 的 Movie / Series 标题作为未输入状态建议文本。搜索页不使用该端点返回的图片或类型信息。
- [x] 〔S8〕搜索筛选项：类型、标签、年份、官方分级不再从当前结果集派生。类型使用 `GET /Genres` 从整个服务器所有媒体库读取 Genre；标签、年份、官方分级使用 `GET /Tags`、`GET /Years`、`GET /OfficialRatings`。这些请求携带 `UserId`、`Recursive=true`、`IncludeItemTypes=Movie,Series`，并按 `TotalRecordCount` 用 `StartIndex` 分页拉取全部选项。年份只接受四位生产年份文本，兼容响应中的 `1` 这类非年份数字不进入 UI 筛选项。搜索结果 Items 请求携带 `Fields=...,Genres,Tags,PremiereDate,EndDate`，收藏筛选读取 Items 搜索结果的 `UserData.IsFavorite`，媒体副标题年份跨度读取 `ProductionYear ?: PremiereDate.year` 与 `EndDate.year`。已废弃 / Superseded：使用 `/ItemTypes` 映射 Movie / Series 作为筛选“类型”来源。

### D. 详情与元数据

- [x] 〔S4〕单条详情：`GET /Users/{UserId}/Items/{Id}` 返回 `BaseItemDto`。SDK 4.9.5.0 的 direct detail 方法不暴露 `Fields` query；如需强制拉取 `ProviderIds`、`Overview`、`People` 等，使用 `GET /Users/{UserId}/Items?Ids=...&Fields=...&EnableUserData=true` 复核，不猜测 detail endpoint 参数。
- [x] 〔S8〕详情演职人员：为读取 `People`，详情实现使用 `GET /Users/{UserId}/Items?Ids={Id}&Fields=Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,People&EnableUserData=true&EnableImages=true&EnableImageTypes=...` 获取单条 `BaseItemDto`，再映射 `People[].Name / Role / Type / PrimaryImageTag` 到 domain `MediaCredit`。
- [x] 〔S4〕外部 ID：domain `MediaDetail.externalIds` ↔ Emby `ProviderIds`，注意 key 映射（Tmdb / Tvdb / Imdb），保持通用键、**不**用 datasource 专有字段名。
- [x] 〔S4〕图片 URL：`/Items/{Id}/Images/{Type}` 与 `/Items/{Id}/Images/{Type}/{Index}`；可带 `Tag`、`MaxWidth`、`MaxHeight`、`Width`、`Height`、`Quality` 等参数。
- [x] 〔S6 / v1.24〕**进度条悬停预览缩略图（BifService，已实测）**：索引 `GET /Items/{Id}/ThumbnailSet?Width={int}`（`Width` 为**必填** query），返回 `RokuMetadata.Api.ThumbnailSetInfo` = `{ AspectRatio: double?, Thumbnails: [{ PositionTicks: int64, ImageTag: string }] }`；取单帧 `GET /Items/{Id}/Images/Thumbnail/{index}?Tag={ImageTag}&MaxWidth=...`，`index` 为 `Thumbnails` 数组下标（官方 `ThumbnailInfo` 不含序号字段，对比 `ChapterInfo` 明确带 `ChapterIndex`）。
  - ⚠️ **不是** Jellyfin 的 Trickplay：SDK 4.9.5.0 全库检索 `trickplay` 0 命中。
  - ⚠️ `ImageType.Thumbnail` 与 `Thumb` 是**不同**枚举值：`Thumb` 是单张横版海报，`Thumbnail` 挂在 ThumbnailSet 子系统上。SDK 对 `Thumbnail` 的描述为空，该归属由实测错误文案确证（见下）。
  - `Tag` 只是强缓存标识、**不是选择器**（官方 `doc/restapi/Images.html`），缺失时省略仍可取图；token 不进 URL（沿用 [图片策略 ADR-0030](../adr/0030-stage-8-image-loading-animation-strategy.md)，由图片加载层以 header 注入）。
  - **支持性判定（实测口径）**：未生成预览时 `/ThumbnailSet` 返回 **200 + `Thumbnails: []` + `AspectRatio: null`**（不是 404），故只能按列表长度判断；`/Images/Thumbnail/{i}` 未生成时返回 `404 "Thumbnail set not found."`，区别于 `Thumb`/`Screenshot` 的 `404 "does not have an image of type X"` 与非法类型的 `400`。
  - `Width` 语义是「挑选服务端已生成的哪个宽度档」，不是请求缩放：帧集在扫描期按库设置离线生成（`LibraryOptions.SaveLocalThumbnailSets` / `ThumbnailImagesIntervalSeconds`，plugin API `Video.GetThumbnailSetInfos(..., maxWidth, enableStrictWidthRequirement)`）。
  - `GET /Videos/{Id}/index.bif?Width={int}` 为 Roku BIF 打包形态（同源帧集），实测返回真实 BIF：magic `89 42 49 46 0d 0a 1a 0a`，header 含 `imageCount`(offset 12) 与 `timestampMultiplier` ms(offset 16)，索引以 `0xFFFFFFFF` 结束；无帧时仅 72 字节、`imageCount=0`。当前实现走 ThumbnailSet + 逐帧取图，不解析 BIF（无需自研二进制解析，且逐帧取图天然复用既有图片缓存层）。
  - **章节图不能替代**：实测某 102.9min 影片 `Chapters` 48 条但 `ImageTag` 0/48，且间隔 min 0.1s / max 613s / avg 131s——章节是稀疏场景标记，不是等距采样帧，无法用于"任意位置画面预览"。
  - 实测环境：10 台真实服务器（4.8.0.0 / 4.8.0.62 / 4.9.3.0 / 4.9.5.0），端点均返回 200，但**均未生成**预览帧 → 客户端必须把"无缩略图"当常态优雅降级（只显示时间）。
  - 来源：`docs/external/emby-sdk/Resources/OpenApi/openapi_v3.json` 的 `/Items/{Id}/ThumbnailSet`、`/Videos/{Id}/index.bif`、`RokuMetadata.Api.ThumbnailSetInfo`；`SampleCode/RestApi/TypeScript/api.ts:19703` `getItemsByIdThumbnailset`；`Documentation/reference/pluginapi/MediaBrowser.Controller.Entities.ThumbnailSetInfo.html`。
- [ ] 〔S8+〕相似 / 推荐（候选：`/Items/{Id}/Similar`）→ 可选。

### E. 用户数据与状态

- [x] 〔S4 读 / S5 写〕条目上的 UserData：已核对 `PlaybackPositionTicks`、`Played`、`PlayCount`、`IsFavorite`、`PlayedPercentage`、`LastPlayedDate` 等字段。Stage 4 只读并映射通用 resume / watched；写入、同步、阈值和上报留到 Stage 5。
- [x] 〔S8〕媒体库继续观看：`GET /Users/{UserId}/Items/Resume` 返回 `QueryResult<BaseItemDto>`，支持 `IncludeItemTypes`、`Recursive`、`Limit`、`EnableUserData`、图片字段等 query。Stage 8 使用 Movie/Episode 作为继续观看行数据源；Episode 卡片展示读取 `SeriesName`、`ParentIndexNumber`、`IndexNumber` 与 `Name`，同页详情导航读取 `SeriesId`。
- [x] 〔S8〕媒体库分类内容行卡片副标题：`BaseItemDto.ProductionYear ?: BaseItemDto.PremiereDate.year` 作为开始年份，`BaseItemDto.EndDate.year` 作为结束年份来源；当二者年份不同，Library 分类内容行媒体卡片展示年份范围；Series 缺少 `EndDate` 时 UI 显示 `开始年份-至今`。相关 Browse / Items 请求 `Fields` 补充 `PremiereDate,EndDate`；Latest 推荐轮播与 Resume 继续观看不为该规则请求日期字段。
- [x] 〔S5〕手动标记已播 / 未播：`POST /Users/{UserId}/PlayedItems/{Id}` 标记已看，`DELETE /Users/{UserId}/PlayedItems/{Id}` 标记未看。SDK 还生成 `POST /Users/{UserId}/PlayedItems/{Id}/Delete`，Stage 5 采用 DELETE 路径。该路径只用于用户显式“标记已看 / 未看”，不作为自然播放完成后的自动 watched 写入。
- [ ] 〔S8+〕收藏 / 取消（候选：`POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`）→ Stage 5 已核对 SDK 可定位该能力，但 ADR-0012 决定不进入 Stage 5 domain / datasource-api 契约，延期到 Stage 8 独立处理。

### E.1 用户活动清单与响应 Date（当前边界）

- 当前成员同步调用 Resume 与媒体收藏两份完整清单（分别分页），再做必要的集详情/剧集补取；不是按库或全库枚举，也不再发 metadata/user 两轴增量请求。`MinDateLastSaved*` 已从当前 MediaQuery 和 Emby 参数拼装中删除；这是客户端策略退役，不等于 Emby 协议没有该能力。依据为 [ADR-0069 §4.10 / v1.37](../history/legacy/adr/0069-list-membership-local-derivation.md)。
- Emby 的 `watchHistory` / `favorites` 仍通过 `sendWithServerDate` 传递各自响应的 HTTP Date；普通 `send` 不维护全局服务器时钟，不为 Date 另发探针。媒体收藏与人物收藏是不同请求/映射语义，不能用人物清单代替同步媒体候选。
- 同步器仍拒绝缺少有效 Date 的清单响应；HTTP 层对缺失或无法解析的 Date 返回空元数据，不伪造本机时间。各页及两份清单的 serverDate 取最早，清单完成时的本机 receivedAt 取较晚者供对账守卫；不要混淆服务端 Date 与本机响应到达时刻。
- 当前仍保存 `serverDate−1s` 的单列水位值，但其作用是非空就绪标记，不驱动增量查询。旧“双轴重叠窗口/推进增量”解释不再适用；本次不修改既有计算、不新增时间限制，也不因为已无增量就擅自删除 Date 校验。
- 对账事务、pending overlay 保护、清单外本机声明保留与缓存生命周期统一归 [本地成员契约](../development/data/local-membership.md)，不在协议索引复制第二套 SQL 规则。

源码证据：`EmbyDatasource.watchHistory/favorites`、`EmbyHttpClient.sendWithServerDate/serverDateOrNull`、`CachingMediaRepository.pullActivityLists/fetchMembershipItems`。已读取 `EmbyDatasourceAuthTest.userActivityQueriesExposeTheirOwnResponseDate`：该测试用两次 MockEngine 响应断言各自 Date 与无额外探针，只证明其测试目标，不覆盖完整分页、业务对账或真机。本批未重新运行该测试、未访问真实 Emby/SDK 服务。

#### E.1.1 历史原文（v1.25，增量/双轴解释已被取代）

以下两段完整保留原说明，用于追溯当时的测试和设计，不作为当前增量同步实现要求；其中独立响应 Date 的传递约束仍如上保留。

P5 复用既有 `/Users/{UserId}/Items/Resume` 和 `Items?Filters=IsFavorite` 建立有界用户活动基线，
显式带 Movie/Series/Episode、分页参数与 EnableTotalRecordCount。两个方法与 browse 一样从各自
实际响应读取 Date；普通 HTTP send 不建立全局时间状态，也不额外请求时钟探针。日期只供同步
编排使用，普通页面读取不会提交水位线。

用户增量仍通过 Items 的 MinDateLastSavedForUser；缺失集详情用既有 Ids 批量请求，只给涉及的
Series 补完整季集。对应端点/参数沿用本文件已核对的 SDK 4.9.5.0 路径；协议级 Date 传递测试
为 EmbyDatasourceAuthTest.userActivityQueriesExposeTheirOwnResponseDate。事务与覆盖版本归
ADR-0069 §4.4，不在 datasource 层借用其它响应推进水位线。

### F. 播放协商（PlaybackInfo）

> 当前协商与会话规则归 [播放契约](../architecture/playback.md)。下列记录保留 endpoint/字段来源及旧验证范围；固有轨道缓存不能替代本次会话 URL/PlaySessionId。能力声明取当前后端，不据旧 mpv 矩阵推断 MediaMP 或其他平台已支持。

- [x] 〔S4〕播放信息

  - 优先实现 `POST /Items/{Id}/PlaybackInfo`，body 使用 `PlaybackInfoRequest`，可携带 `UserId`、`DeviceProfile`、直连/直流/转码开关、轨道索引、`MediaSourceId`、`CurrentPlaySessionId` 等。
  - 官方也存在 `GET /Items/{Id}/PlaybackInfo?UserId=...`，可用于简单核对，但阶段 4 以 POST 为准。
- [x] 〔S4〕返回的 `MediaSources` / `MediaStreams`：`PlaybackInfoResponse` 包含 `MediaSources`、`PlaySessionId`、`ErrorCode`；`MediaSourceInfo` 包含 `Id`、`Path`、`Protocol`、`Container`、`RunTimeTicks`、`SupportsDirectPlay`、`SupportsDirectStream`、`SupportsTranscoding`、`MediaStreams`、`DirectStreamUrl`、`AddApiKeyToDirectStreamUrl`、`TranscodingUrl`、`RequiredHttpHeaders` 等。具体轨道字段继续以 `MediaStream` 生成类型与真实 fixture 交叉确认。
- [x] 〔S6 / v1.8〕视频轨展示标题：PlaybackInfo 视频 `MediaStream.DisplayTitle` 映射到 `DatasourceVideoTrack.displayName`，再由 resolver 透传到 `PlayerVideoTrack.displayName`。播放器控制组件的视频轨列表优先显示该字段；字段缺失时才回退到分辨率或轨道 ID。
- [x] 〔S6.3 / v1.6〕`DeviceProfile`：决定服务器是否/如何转码。其内容由 `shared:data` 传入的 datasource-neutral `DatasourcePlaybackProfile` 映射而来，**不**在 datasource 里硬编码 mpv 能力。Stage 6.3 已实现 `DatasourcePlaybackProfile -> Emby DeviceProfile`，覆盖 `DirectPlayProfiles`、`TranscodingProfiles`、`CodecProfiles`、`SubtitleProfiles` delivery method；PGS 按 profile 显式映射为 `Embed` 或 `Encode`，音频 decode 声明包含 AAC / MP3 / AC3 / EAC3 / DTS / FLAC / Opus / Vorbis / ALAC / TrueHD，不把“不做 passthrough”误写成“不能 decode”。视频编码声明表示“能 decode”，HEVC 8/10bit 通过 `VideoBitDepth <= 8/10` 条件表达，不把硬解是否成功作为 PlaybackInfo 前置门槛。弱设备性能 gating 若要做，需后续独立建模。实现证据：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyDeviceProfileMapper.kt`。
- [x] 〔S6.3 / v1.7〕`MaxStreamingBitrate`：官方 `PlaybackInfoRequest` 将该字段声明为 `integer (int64)` / `long?`。Stage 6 生产请求将其设置为 `Long.MAX_VALUE` 并同步写入 query/body，语义是“Yanamix/mpv 不施加客户端 streaming bitrate ceiling”。这样避免字段缺失时 Emby 使用服务端默认 streaming bitrate，导致 4K / 高码率片源被压成 9.6Mbps H.264/AAC 转码流，进而让内封 PGS 不再进入 mpv 字幕管线。该值不是产品清晰度限制；若未来要按设备性能或网络状态限制码率，必须另行建模为可观测、可配置的播放策略。

### G. 播放流地址

> ⚠️ **优先使用 PlaybackInfo 返回的** **`MediaSources`** **里给出的 URL（如** **`TranscodingUrl`**  **/**  **`DirectStreamUrl`**  **/**  **`Path`** **），不要凭记忆手拼**——手拼流地址是幻觉高发区。

- [ ] 〔S6〕直链 / 直接 stream（候选：`/Videos/{Id}/stream`，带容器/容器扩展名与参数）→ 核对，优先用 PlaybackInfo 返回值。
- [ ] 〔S6〕HLS 转码（候选：`/Videos/{Id}/master.m3u8`，带 `MediaSourceId`、`DeviceId`、`PlaySessionId` 等）→ 核对，优先用返回的 `TranscodingUrl`。转码流 seek 需要单独验证：若 mpv 本地 seek 不能覆盖目标位置，应重新用 `startTimeTicks` 或等价参数协商新的 `TranscodingUrl`。
- [ ] 〔S6〕音频流（候选：`/Audio/{Id}/...`）→ 按需核对。
- [x] 〔S6.3〕字幕投递：优先使用 PlaybackInfo `MediaStream.DeliveryUrl`，不在 mpv backend 手拼字幕 endpoint；`datasource/emby` 已映射为 `DatasourceSubtitleTrack.url`，resolver 原样传递到 `PlayerSubtitleTrack.url`。若后续真实服务器不返回 `DeliveryUrl`，再按本节候选路径核对 `/Videos/{Id}/{MediaSourceId}/Subtitles/{Index}/Stream.{ext}`，不得静默猜测。
- [x] 〔S6.3 endpoint 核对〕结束转码会话 / 释放资源：官方 C# client `ApiClient.StopTranscodingProcesses` 使用 `DELETE /Videos/ActiveEncodings`，query 携带 `DeviceId` 与可选 `PlaySessionId`。Stage 6.3 仅完成 endpoint 核对并记录；显式 DELETE 调用暂不接入现有 `reportStop`，原因是 Emby `Sessions/Playing/Stopped` 可能已释放转码，且当前尚无 mpv backend stop/release 触发点来验证顺序和幂等性。该调用顺序仍保留在 Stage 6.7 / 5.7 后续验证门禁。

### H. 播放会话上报

> 2026-10-02 当前路径校准：start/stop 仍经 reporter；生产 progress 先通过中央 policy 后进入本地 PendingOperation 队列，接纳成功不等于服务端成功。暂停/seek 的 checkpoint 已存在；start 请求当前未发送 RunTimeTicks，progress/stop 发送可选值。自然完成不额外写 PlayedItems 的边界保留。下面的 Stage 5/6 描述仅作演进记录，详细规则与未决转码释放见播放专题，不再据“立即上报”承诺立即 HTTP 完成。

> 与 `shared/playback/playback-session` 对接；进度上报要**节流**，不要每帧/每秒猛发。

- [x] 〔S5〕开始播放：`POST /Sessions/Playing`，body 为 `PlaybackStartInfo`。Stage 5 最小字段为 `ItemId`、`PlaySessionId`、`MediaSourceId`、`PositionTicks`，可用时携带 `RunTimeTicks`。
- [x] 〔S5 / S6.5.7〕进度上报：`POST /Sessions/Playing/Progress`，body 为 `PlaybackProgressInfo`。Stage 5 最小字段为 `ItemId`、`PlaySessionId`、`MediaSourceId`、`PositionTicks`，可用时携带 `RunTimeTicks`。Stage 6.5.7 已补充 `IsPaused`：`PlayerEvent.StateChanged(..., Paused)` 与 `PlayerEvent.PauseCheckpoint` 经 `PlaybackUseCase.reportProgress(..., isPaused = true)` 进入 datasource reporter，普通 periodic progress 和 seek checkpoint 为 `false`。Stage 5 通过 `PlaybackReportingPolicy` 将 periodic progress 默认限制为至少间隔 10 秒，pause checkpoint 可立即上报一次最新位置。
- [x] 〔S5〕停止播放：`POST /Sessions/Playing/Stopped`，body 为 `PlaybackStopInfo`，含最终 `PositionTicks`，resume position 经此回传。
- [x] 〔S5〕自然播放完成 / 退出播放的 watched 与 resume 判定边界：只通过 `Sessions/Playing/Stopped` 带最终 `PositionTicks` 交给 Emby 服务端按自身规则处理；不要在同一次自然完成事件中额外调用 `PlayedItems`，避免客户端阈值与服务端规则冲突。
- [x] 〔S5〕Stage 5 已按 ADR-0013 固定服务端 progress 回传策略：播放器事件仍是触发源，但 periodic progress 必须经过 playback-session 中央限频，默认 10 秒一次；start / stop / completed 作为生命周期关键事件立即上报，不受 progress 限频影响。Stage 6 只补充真实播放器事件语义验证与 seek / `IsPaused` 字段映射。

### H.1 服务端请求频率原则

> 下表是 Stage 5 当时的频率结论，不是当前全应用请求策略总表。“未来阶段”“Stage Plan”及 fake player 条件仅为历史范围；不恢复阶段门禁，也不能从旧表推导当前不存在后台同步。当前请求资格/取消归 [请求生命周期](../development/data/request-cache-lifecycle.md)，同步归 [本地成员契约](../development/data/local-membership.md)。播放上报频率及释放顺序仍需后续专题逐项校准，本批不改变或重新验收。

| 能力 | 触发条件 | 自动周期请求 | Stage 5 频率结论 |
| --- | --- | --- | --- |
| 认证 / 登出 / 连接测试 | 用户显式登录、登出或测试连接 | 否 | 不做周期请求；失败显式暴露，不静默重试 |
| 媒体库 / 搜索 / 详情 | 用户进入页面、切换库、输入搜索、打开详情 | 否 | 不做自动轮询；分页和条数限制只按对应 Stage Plan 已记录的产品需求或协议分页执行 |
| PlaybackInfo | 用户进入播放页并 prepare 指定可播放 item | 否 | 每次 prepare 请求一次；不因 fake player 事件重复协商 |
| 播放 start | 播放器进入 Playing 的 started 事件 | 否 | 立即上报一次；prepare 成功不触发 start |
| 播放 progress | 播放中周期性 position 事件 | 是 | 由 `PlaybackReportingPolicy` 中央限频，默认至少间隔 10 秒；10 秒内只更新本地最后位置 |
| pause checkpoint | 播放器进入 Paused 状态 | 否 | 可立即上报一次 progress，记录暂停位置 |
| 播放 stop / completed | 播放停止、退出或自然完成 | 否 | 立即走 `Sessions/Playing/Stopped` 上报最终 position |
| 手动 watched / unwatched | 用户显式标记已看 / 未看 | 否 | 立即走 PlayedItems；不属于 progress 周期节流 |
| 后续后台同步 / 轮询 | 未来阶段另行定义 | 待定 | 必须先在对应 Stage Plan / ADR 写明频率依据和测试方式 |

### I. 下载与离线

> ⚠️ Emby 的 Sync/部分下载能力可能受 **Emby Premiere** 限制；务必结合第 0 节版权/订阅状态核对。

- [ ] 〔S7〕直接下载原文件（候选：`GET /Items/{Id}/Download`）→ 核对鉴权与是否受限。
- [ ] 〔S7〕Sync API（候选：`/Sync/Items`、`/Sync/JobItems` 等）→ 复杂且版本/订阅敏感，按需核对；能用直接下载满足离线就优先简单方案。
- [ ] 〔S7〕离线 resume/watched：断网时记本地，恢复后通过 H 区上报（与 WebDAV 的 local history reporter 思路一致）。

---

## 3. 全局约定与已知坑（贯穿所有阶段）

- [x] **时间单位 ticks**：Emby 用 ticks；已核对 `1ms = 10000 ticks`，即 `1 秒 = 10,000,000 ticks`、`1 tick = 100ns`。`RunTimeTicks` / `PlaybackPositionTicks` / `PositionTicks` 必须在 mapper 内转换，**在 domain 内统一成毫秒 /**  **`Duration`**，不让 ticks 漏到上层。
- [ ] **错误响应结构**与各端点 HTTP 状态码语义（认证失败、找不到、转码相关）。
  - 当前客户端映射（2026-11-04，[决定](../adr/fda442c3-d651-4b68-ad56-19b9aa094fe0-queue-user-scope-blocking-and-permission-errors.md)）：401 → `AuthenticationFailed`/`InvalidSession`（领域 `Unauthorized`，待同步队列按用户阻塞）；403 → `PermissionDenied`（领域 `PermissionDenied`，只让该操作失败，不要求重新登录）；404 → `ResponseFailure(404)`，data 层映射为领域 `NotFound`；其余 4xx/未知为不可重试 `ResponseFailure`，5xx 可退避重试。真实服务器各端点的 403/404 语义未逐项核对，本条仍未勾选。2026-11-06 在 Emby 4.10.2 上实测（分支 2 work record 的 `evidence/real-emby-4.10.2/`）：收藏/已看写入对当前用户不可见的条目仍返回 200，对不存在的条目返回 500；403 只见于管理类端点，404 只见于读取条目详情。
  - 客户端标识：`DeviceId` 按安装生成并持久化于普通设置 `emby.deviceId`（不再所有安装共用 `yanamix-device`），`Version` 取应用版本 `yanamix-app`。旧版本升级后 DeviceId 一次性改变。2026-11-06 在 Emby 4.10.2 上实测：已有 token 不因 DeviceId 改变而失效，应用升级后无需重新登录；认证响应总带 `SessionInfo.Id`，且与 token 不同。其他服务器版本未验证。
- [ ] **分页**：`StartIndex` + `Limit`，返回 `TotalRecordCount`（核对实际字段名）。
- [ ] **PlaySessionId / DeviceId 一致性**：协商(F)、流地址(G)、会话上报(H)、结束转码(G) 之间要串同一组标识，核对来源与传递。
- [ ] **边界（架构铁律）** ：以上所有 DTO **只允许存在于** **`datasource/emby`** **内部**，不得泄漏到 `feature` / `playback` / `video-player`；能力差异统一经 `DatasourceCapabilities` 暴露，UI/feature 不得出现 `if (emby)`；流地址优先用服务端返回值而非手拼。

---

## 4. Fixtures 约定（跑通各阶段时顺手留，不必抓包）

每接通一个能力域，就把其真实响应存成 fixture，供 mapper 单测、resolver fixtures、session 上报测试复用——等于零额外成本。

- 用 `curl` 即可，无需 Wireshark/代理嗅探：

bash

```bash
  curl -H "X-Emby-Authorization: <核对后的头>" \
       -H "X-Emby-Token: <token>" \
       "<server>/Users/<userId>/Items?IncludeItemTypes=Movie&Recursive=true&Limit=20" \
       > items_movies.json
```

- 建议目录：`datasource/emby/src/commonTest/resources/fixtures/emby/`
- 命名：`<能力>_<场景>.json`，例如`auth_success.json`、`system_info_public.json`、`views.json`、`items_movies.json`、`search_inception.json`、`item_detail_series.json`、`episodes_s1.json`、`playbackinfo_directplay.json`、`playbackinfo_transcode.json`、`sessions_playing.json`、`sessions_progress.json`、`download_item.json`
- **脱敏**：抹掉真实 token、密码、用户名、服务器地址；内部 Id 可保留或替换占位。

  如响应里包含本地文件路径、公网域名、内网 IP、真实媒体文件名，可按需替换。
- 每份 fixture 顶部（或同名 `.md`）记一行：来自哪个 Emby 版本 + 抓取日期。

---

## 5. 边界与非本文范围

- **非 Emby 数据源**（Jellyfin / WebDAV / 其他）走各自的协议文档；它们可复用本文的 HTTP/mapper/playback 经验，但差异通过 `DatasourceCapabilities` 与各自 datasource policy 处理，**不**写进本文。
- 不在此定义 SQLDelight schema、UI 行为、播放器后端实现——本文只管 Emby 协议的读取与调用。
- 受 Emby Premiere 限制的能力（部分 Sync 等）需在第 0 节标明订阅状态后再核对可用性。

---

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-10-02 | 文档治理校准 | §E.1 明确完整清单同步、Date 传递与单列就绪水位；v1.25 两段原文就地标为历史；标明全篇阶段标识和 §H.1 历史范围 | ADR-0069 §4.10/v1.37 已退役增量请求，旧协议正文未同步；保留旧证据且不把局部校准当作全篇验收 |
| 2026-09-08 | v1.25 | 记录既有继续观看/媒体收藏响应的显式 Date 传递及 P5 有界初始化用途，公共签名不变 | 首次用户水位线不能借用 metadata 时间；真实 MockEngine 响应已证明原活动方法丢失 Date，见 ADR-0069 §4.4 与判据 3 报告 |
| 2026-08-16 | v1.24 | 勾选 §D「进度条悬停预览缩略图」，记录 `/Items/{Id}/ThumbnailSet` + `/Items/{Id}/Images/Thumbnail/{index}` 契约、`Width` 挑档语义、BIF header 结构，以及「200+空列表」与 `404 "Thumbnail set not found."` 两种不支持信号 | 实现播放器进度条悬停预览；SDK 对 `ImageType.Thumbnail` 描述为空、无 client 样例，故对 10 台真实服务器实测确证归属与判定口径；同时排除 Trickplay（非 Emby）与章节图（稀疏、无 ImageTag）两条错误路径 |
| 2026-06-27 | v1.23 | 修订媒体库和搜索年份字段策略：Browse/Search 请求 `PremiereDate,EndDate`，开始年份按 `ProductionYear ?: PremiereDate.year` 映射，Latest/Resume 不为副标题规则请求日期字段 | 用户反馈部分媒体卡片缺年份、搜索结果也要显示年份跨度，且推荐轮播/继续观看不需要请求日期信息 |
| 2026-06-27 | v1.22 | 记录媒体库分类内容行 Series 卡片缺少 `EndDate` 时显示 `开始年份-至今` | 用户确认 Series 结束年份仍使用 `EndDate`，但 `EndDate` 不存在时应填充“至今”；见 [媒体年份 ADR-0029](../adr/0029-stage-8-library-media-subtitle-year-range.md) 修订 |
| 2026-06-26 | v1.21 | 记录媒体库分类内容行卡片跨年份展示使用 `BaseItemDto.ProductionYear` 与 `EndDate`，并要求列表请求 `Fields` 包含 `EndDate` | 用户要求 Library 页面分类内容行媒体卡片副标题显示类型与年份，跨年份按跨年份显示；见 [媒体年份 ADR-0029](../adr/0029-stage-8-library-media-subtitle-year-range.md) |
| 2026-06-26 | v1.20 | 搜索筛选“类型”改用 `/Genres` 按服务器全库读取，搜索结果请求补 `Genres` 字段用于客户端过滤，并废弃 `/ItemTypes` 方案 | 用户确认筛选类型应来自整个服务器所有媒体库的类型，当前 `/ItemTypes` 实现语义错误且选框无数据 |
| 2026-06-26 | v1.19 | 修正搜索筛选项协议记录：`/ItemTypes` 不携带 `IncludeItemTypes` 且优先按 `Id` 映射，标签/年份/分级按 `TotalRecordCount` 分页，年份只接受四位生产年份 | 用户反馈类型为空、标签未按服务器全量拉取、年份出现异常数字 `1` |
| 2026-06-26 | v1.18 | 记录 Stage 8 搜索筛选项使用 `/ItemTypes`、`/Tags`、`/Years`、`/OfficialRatings` 按服务器读取，并记录搜索收藏筛选读取 `UserData.IsFavorite` | 用户要求年份、标签、类型、分级选项内容直接以服务器为单位获取，搜索筛选新增收藏状态 |
| 2026-06-26 | v1.17 | 记录空搜索建议的 Latest 回退显式携带 `Limit=100` | 用户反馈建议内容过少；省略 `Limit` 会使用 Emby 服务端较小默认返回量 |
| 2026-06-26 | v1.16 | 记录 `/Search/Hints` 对空搜索词返回空数组时，使用 `/Users/{UserId}/Items/Latest` 的 Movie / Series 标题作为未输入状态搜索建议 | 用户反馈搜索页不显示建议，并强调需要的是未开始输入时搜索结果区域的建议 |
| 2026-06-26 | v1.15 | 补充 `/Search/Hints` 可返回原始 `SearchHint[]` 数组，`[]` 为成功空建议响应 | 用户反馈进入搜索页时报 `Expected start of the object '{', but had '['`；真实 Emby 服务返回数组形态 |
| 2026-06-26 | v1.14 | 记录 Stage 8 搜索页空输入建议使用 `/Search/Hints?SearchTerm=&UserId=...`，并从 `SearchHints[].MatchedTerm` / `Name` 映射文本建议 | 用户要求未输入搜索词时展示服务器接口获取的文本搜索建议；见 [搜索体验 ADR-0028](../adr/0028-stage-8-search-results-experience.md) 修订 |
| 2026-06-26 | v1.13 | 记录 Stage 8 搜索页剧集总集数角标使用 Items 返回的 `ChildCount` 映射到 `MediaItem.episodeCount` | 用户要求剧集搜索结果在卡片右上角显示包含所有季的集数；见 [搜索体验 ADR-0028](../adr/0028-stage-8-search-results-experience.md) 修订 |
| 2026-06-26 | v1.12 | 记录 Stage 8 搜索页人物搜索 `/Persons`、Items 搜索筛选字段 `Tags` / `OfficialRating` 与 Banner 图片使用 | 用户要求搜索页支持演员搜索、筛选标签/官方分级和横幅卡片展示；见 [搜索体验 ADR-0028](../adr/0028-stage-8-search-results-experience.md) |
| 2026-06-09 | v1.1 | 更新 Stage 6 `DeviceProfile` 与转码会话释放待办，使其指向 mpv 后端能力映射和 Stage 6 核对 | 阶段六默认真实后端已改为 mpv；PlaybackInfo 协商必须由后端能力驱动，见 ADR-0014、ADR-0015 |
| 2026-06-09 | v1.2 | 补充 DeviceProfile 易错点、HLS/transcode seek 与转码释放顺序核对 | 见 ADR-0016；PGS delivery、音频 decode、TranscodingProfiles/CodecProfiles、HLS seek 和 ActiveEncodings 顺序会直接影响多余转码与播放正确性 |
| 2026-06-09 | v1.3 | 明确 DeviceProfile 编码声明按 decode 能力建模，硬解成功与否不作为 PlaybackInfo 前置门槛 | 避免把“硬解能力可观测”误解为运行时 probe 后保守转码；弱设备性能 gating 不属于 Stage 6 P0，见 ADR-0015 / ADR-0016 |
| 2026-06-10 | v1.4 | 记录 Stage 6.3 DeviceProfile mapper、字幕 `DeliveryUrl` 映射与 ActiveEncodings endpoint 核对结论 | 5.3 已落地 PlaybackInfo body 的 DeviceProfile 协商；外挂字幕 URL 需要公共轨道字段承载；显式转码释放 DELETE 需等待 mpv stop/release 路径验证顺序和幂等性 |
| 2026-06-10 | v1.5 | 补充 Stage 6.5.7 `PlaybackProgressInfo.IsPaused` 映射结论 | mpv paused 事件需要进入 Emby progress 上报字段，同时仍经过 playback-session 中央限频与 checkpoint 策略 |
| 2026-06-11 | v1.6 | 明确 DeviceProfile 音频 decode 声明包含 ALAC / TrueHD | Stage 6.2 能力矩阵已区分 decode 与 passthrough；生产 mpv profile 需避免因宽音频能力漏报导致 Emby 不必要转码 |
| 2026-06-12 | v1.7 | 记录 PlaybackInfo `MaxStreamingBitrate=Long.MAX_VALUE` 的协议依据与风险 | 用户复测仍显示 9.6Mbps H.264/AAC 转码且无字幕轨；省略该字段会让 Emby 可能套用服务端默认 streaming bitrate，阻断直连/直流与 mpv 原生 PGS 渲染 |
| 2026-06-14 | v1.8 | 记录视频轨 `DisplayTitle` 展示字段映射 | 用户要求播放器控制组件的视频轨列表显示 Emby `DisplayTitle`，且单视频轨也要展示；见 ADR-0019 |
| 2026-06-20 | v1.9 | 记录 Stage 8 详情演职人员 `People` 字段读取路径 | 详情页新增演职人员卡片；按既有协议约束使用 `Items?Ids=...&Fields=People`，不猜测 `/Items/{Id}` 的 `Fields` query |
| 2026-06-21 | v1.10 | 记录 Stage 8 演职人员详情页使用的 `/Persons/{Name}` 与 `PersonIds` 参演作品查询 | 见 ADR-0024；人物详情 `GET /Persons/{Name}?UserId=...`，参演作品 `GET /Users/{UserId}/Items?PersonIds=...&IncludeItemTypes=Movie,Series` |
| 2026-06-22 | v1.11 | 勾选 §B「分类浏览 类型 = Genres」，记录 `/Genres` 端点（`api.ts:32453` / `openapi_v3.json:7877`）、`GenreIds` query（`api.ts:427`）、`BaseItemDto` 无 `ItemCounts` 字段，以及实跑排除 `Filters=IsFolder` / `IncludeItemTypes=Folder` 的结论（folder 列表改客户端过滤） | 见 ADR-0025；`IsFolder` 是布尔位返回所有 folder-like 项（Series/Genre/Studio/Tag），不是子文件夹 |
