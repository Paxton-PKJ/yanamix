# ADR-0025: Stage 8 媒体库分类浏览页（全部 / 类型 / 文件夹）

## Status

Accepted

## Context

媒体库首页（`LibraryScreen`）顶部的 `CategoryRail` 只展示各媒体库卡片（库名 + 缩略图），卡片不可点击，无法进入某个媒体库的内部浏览。用户要求：点击媒体库卡片后打开新页面，顶部三按钮组（全部 / 类型 / 文件夹）分别展示该库的媒体卡片、类型（Genres）卡片、文件夹卡片；点击分类卡片或文件夹卡片再打开一个新页面，仅展示对应分类/文件夹下的媒体卡片。

2026-06-22 修订：三类浏览卡片需复用媒体库页面一致的竖向 `MediaPoster` 卡片与悬停/点击行为；全部页与类型/文件夹下钻媒体列表均只展示电影和剧集；类型与文件夹卡片图片从服务器返回的图片字段映射，不使用本地图标卡片。

属 Stage 8 范围内的中变更：新增两条 push 路由与跳转、新增 domain / datasource / data 契约字段（genre / folder 浏览）。本 ADR 经 grilling + 实跑校准定稿，记录实跑排除 `Filters=IsFolder` / `IncludeItemTypes=Folder` 的关键结论。

## Decision

### 1. Domain（additive）

- 新增 `Genre(id: GenreId, serverId: ServerId, libraryId: LibraryId, name: String, images: List<MediaImage>)` —— **无 `itemCount`**：`BaseItemDto`（`api.ts:1491-1539`）无 `ItemCounts` 字段，唯一可用的单一计数 `RecursiveItemCount` 是否被 `/Genres` 填充属运行期未知，省略以避免不可靠字段。类型卡片主标题只显示类型名，图片使用服务器返回的 `ImageTags` 映射。
- 新增 `value class GenreId(val value: String)`、`data class GenreRef(serverId, genreId, name)`（给 `MediaListFilter.Genre` 装的轻量引用，对齐 `PersonRef`「带显示字符串」先例）。
- `MediaQuery` 新增 `genreId: GenreId? = null`、`recursive: Boolean? = null`。`recursive` 为三态：`null` = 沿用现有「libraryId 非空则递归」语义（精确保当前行为；显式非空 `Boolean` 会改变无 libraryId 的 browse 测试桩行为，有回归风险）；`true`/`false` 强制。EmbyDatasource 须加注释说明「null = 从 libraryId 派生」。
- `MediaRepository` 新增 `suspend fun genres(query: GenreQuery): DomainResult<List<Genre>>`；`GenreQuery(serverId, libraryId, cachePolicy)`。
- 新增 `sealed interface MediaListFilter`（domain）：`data class Genre(val genreRef: GenreRef)`、`data class Folder(val folderRef: MediaRef)`。**无 `All`**（MediaList 总带 filter，「全部」是 LibraryBrowse 的 tab）。

### 2. Datasource

- `MediaDatasource.genres(session, query)` 新增；Emby `EmbyEndpoint.genres() = path("Genres")`。已核对：`getGenres()`（`api.ts:32453`）返回 `QueryResult<BaseItemDto>`，`/Genres`（`openapi_v3.json:7877`）接受 `ParentId`/`UserId`/`IncludeItemTypes`/`Fields`/`StartIndex`/`Limit`/`Recursive`/`EnableImages`。
- `genres()` 实现：`GET /Genres?UserId=...&ParentId={libraryId}&EnableImages=true&Fields=PrimaryImageAspectRatio,ImageTags`；mapper `toGenre()` 取 `Name`/`Id`/`ImageTags`（**不取 `ItemCounts`**）。
- `toEmbyItemQueryParameters()` 行 608 强制递归改为三态：`recursive?.let { Recursive=it } ?: libraryId?.let { Recursive="true" }`；`genreId?.let { GenreIds=it.value }`（query 名 `GenreIds` 已核实 `api.ts:427`）。
- `toIncludeItemTypes()` **保持不变**（`MediaType.Folder → null`）。

### 3. 文件夹列表取数（实跑校准，关键）

经实跑（nyamedia / emby.bangumi.ca，Emby 4.8.0.62）排除两种取法：

- **`Filters=IsFolder` 排除**：库级 `ParentId={tvshows库}&Filters=IsFolder&Recursive=false` 返回 45 个 `Type=Series`（剧集，`IsFolder=true`）；`ParentId={playlists库}` 返回 1299 个 `Type=Genre/Studio/Tag`。`IsFolder` 是布尔位，返回所有 folder-like 项（Series/Season/CollectionFolder/Genre/Studio/Tag），**不是**「子文件夹」。根查询（无 ParentId）返回顶层库 `CollectionFolder` 是巧合。
- **`IncludeItemTypes=Folder` 排除**：SDK 无正式枚举、运行期未验证，且有静默空结果风险（违反 AGENTS.md 显式原则）。

结论：文件夹列表走 `browse(libraryId, recursive=false)` 拿库的直接子项，在 `LibraryBrowserStateHolder` **客户端过滤 `type==MediaType.Folder`**（mapper `EmbyMediaMapper.kt:188-195`：`Folder/CollectionFolder/UserView`→`Folder`，`Series`→`Series`，`Genre/Studio/Tag`→`Unknown`）。datasource 零改动。

### 4. Data

- `CachingMediaRepository.genres()` 缓存键 `genres:{server}:{libraryId}`，SWR 12h（`cacheMaxAgeMs`，与 `libraries`/`browse` 一致）。
- `Genre.images` 复用既有 `CachedMediaImage` 缓存表，以 `genre_id` 作为 image owner id 保存服务端图片 URL；不新增额外图片表。
- **缓存原则（泛化 ADR-0024）**：列表/目录读（`libraries`/`latest`/`browse`/`genres`）缓存 12h SWR；单条详情读（`details`/`personDetails`）不缓存。`genres` 归缓存侧（库级目录数据，缓慢变化）。
- **修复 browse 缓存键冲突**（`CachingMediaRepository.kt:74`）：扩展为 `browse:{server}:{libraryId}:{genreId}:{mediaTypes}:{recursive}:{sortField}:{sortDir}:{offset}:{limit}`，使首页 15 条查询与「全部」tab 全量查询落不同键。属正确性修复，旧键自然失效，无数据丢失。
- `RealMediaRepository` / `FakeMediaRepository` 补 `genres()` 空实现 + 假数据。

### 5. Navigation

- 新增 `data class LibraryBrowse(val libraryId: LibraryId, val libraryName: String) : AppRoute`（**不传整个 `LibrarySummary`**——遵守导航地图 line 37「不传整个 model」）。
- 新增 `data class MediaList(val serverId: ServerId, val libraryId: LibraryId, val title: String, val filter: MediaListFilter) : AppRoute`（`MediaListFilter` 在 domain 装引用）。
- 跳转：Library→LibraryBrowse、LibraryBrowse→MediaList（点类型/文件夹）、LibraryBrowse→Details（点媒体）、MediaList→Details；**无 MediaList→MediaList 自递归**（单层下钻，设计决策 3）。不进导航栏。
- `App.kt` 全屏列表（338-341）加两路由；`backLabel()`（572-583）加返回标签；Library 接线 `onLibraryClick = { lib -> nav.navigateTo(AppRoute.LibraryBrowse(lib.id, lib.name)) }`。

### 6. Feature 模块 `shared:feature:library-browser`

新建模块（参考 `feature/person-details` 结构），承载 `LibraryBrowserRoute` + `MediaListRoute` 两页 + StateHolder + UiState。`build.gradle.kts` 依赖**只** `:shared:domain` + `:shared:ui:foundation`/`adaptive` + compose；**不依赖 `:shared:data`**（`MediaRepository` 从 app-shell 构造参数注入，与 `PersonDetailsRoute` 一致）。

- `LibraryBrowserStateHolder` 加载三 tab：全部（`browse(libraryId, recursive=true, mediaTypes=Movie/Series)`）、类型（`genres(GenreQuery(libraryId))`）、文件夹（`browse(libraryId, recursive=false)` + 客户端过滤 `type==MediaType.Folder`）。
- `MediaListStateHolder` 的类型/文件夹下钻也只请求 `Movie` / `Series`，与媒体库首页内容类型保持一致。
- 全部、类型、文件夹及下钻媒体列表的卡片均复用媒体库页面一致的 `YanamixActionSurface` + `MediaPoster` 竖向卡片；类型卡片主标题只显示类型名，文件夹卡片主标题只显示文件夹名，二者图片均来自服务器图片字段。页面不自建返回按钮，统一使用 app-shell 的左箭头返回入口。

### 7. i18n

新文本走 `AppLanguageSettings.lockedDisplayLanguage`（模式见 `DetailsScreen.kt:653-654` `toCreditCategoryLabel`）：`全部` / `类型` / `文件夹`、页面标题（库名）、空态（「该媒体库暂无类型」「暂无文件夹」）、加载/错误。

## Consequences

- 两条新路由进入导航栈，支持返回恢复原位置。
- `Genre` 不带 `itemCount`：类型 tab 卡片无计数；日后实跑确认 Emby 填充 `RecursiveItemCount` 再作 additive 字段补回，无破坏性。
- 文件夹下钻把 folderId 当 `MediaQuery.libraryId` 传（复用 `ParentId` 语义）：`MediaId`/`LibraryId` 都是 `value class(String)`，运行时对 Emby 有效；接受此类型权衡以最小化 datasource 改动（替代 `parentId: MediaId?` 被否决，见 grilling Q1=A）。
- browse 缓存键扩展改变首页既有缓存键格式 → 首次加载缓存未命中，无数据丢失。
- `Filters=IsFolder` / `IncludeItemTypes=Folder` 实跑排除结论记入协议文档 §B，供后续维护者参考，避免重复踩坑。
- person-details 模块 `build.gradle.kts` 的 `implementation(projects.shared.data)` 冗余依赖（ADR-0024 遗留、源码未用）登记到 `stage-follow-ups.md` 后续修正；library-browser 不照抄。
