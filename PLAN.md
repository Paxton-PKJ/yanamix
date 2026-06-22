# 媒体库分类浏览页（全部 / 类型 / 文件夹）

## Context

当前媒体库首页（`LibraryScreen`）顶部的 `CategoryRail` 只展示各媒体库的卡片（库名 + 缩略图），**卡片不可点击**，无法进入某个媒体库的内部浏览。用户要求：点击媒体库卡片后打开新页面，顶部三按钮组（全部 / 类型 / 文件夹）分别展示该库的媒体卡片、分类（类型）卡片、文件夹卡片；点击分类卡片或文件夹卡片再打开一个新页面，仅展示对应分类/文件夹下的媒体卡片。

这是 Stage 8 范围内的**中变更**：新增两条路由与跳转、新增 domain / datasource / data 契约字段（genre / folder 浏览），按 AGENTS.md 必须先登记导航地图、补 ADR、再写屏代码。

### 已确认的关键事实（经 grilling + 实跑校准）

- Emby 协议文档 `docs/protocols/01-emby.md` §B 把「分类浏览：类型 / 工作室 / 人物（候选 `/Genres`）」列为 S8+ **未勾选**可选项 —— **类型 = Genres**。经 SDK 核对：`getGenres()`（`api.ts:32453`）返回 `QueryResult<BaseItemDto>`，`/Genres` 端点（`openapi_v3.json:7877`）接受 `ParentId`/`UserId`/`IncludeItemTypes`/`Fields`/`StartIndex`/`Limit`/`Recursive`，summary 原文 "Gets all genres from a given item, folder, or the entire library"——按 `ParentId={libraryId}` 取库内类型列表可行。
- `GenreIds` 是 `/Users/{UserId}/Items` 的合法过滤参数（`api.ts:427`，`ApiBaseItemsRequest.GenreIds?: string`）——genre 下钻用 `GenreIds={genreId}` 过滤媒体成立。
- **`BaseItemDto` 无 `ItemCounts` 字段**：`BaseItemDto`（`api.ts:1491-1539`）只有 `LocalTrailerCount`/`RecursiveItemCount`/`ChildCount`/`SeasonCount`/`SpecialFeatureCount`；per-type 的 `ItemCounts` 接口（`MovieCount`/`SeriesCount`/`EpisodeCount`…，`api.ts:4947`）**不在** `BaseItemDto` 上。故 `Genre` 不带 `itemCount`（详见设计决策 5）。类型卡片图片使用 `/Genres` 返回的 `ImageTags` 映射。
- **实跑排除 `Filters=IsFolder`（A'）与 `IncludeItemTypes=Folder`（A）作为文件夹列表取数方式**（nyamedia / emby.bangumi.ca，Emby 4.8.0.62）：
  - `ParentId={tvshows库}&Filters=IsFolder&Recursive=false` 返回 45 个 `Type=Series`（剧集，`IsFolder=true`），**不是子文件夹**——`IsFolder` 是布尔位，返回所有 folder-like 项（Series/Season/CollectionFolder/Genre/Studio/Tag）。
  - `ParentId={playlists库}&Filters=IsFolder` 返回 1299 个 `Type=Genre/Studio/Tag`，同样非子文件夹。
  - 根查询 `/Items?Filters=IsFolder`（无 ParentId）返回顶层库 `CollectionFolder` 是巧合（根级本就是库）。
  - `IncludeItemTypes=Folder` SDK 无正式枚举、运行期未验证，且有静默空结果风险。
  - mapper（`EmbyMediaMapper.kt:188-195`）：`Folder/CollectionFolder/UserView`→`MediaType.Folder`，`Series`→`Series`，`Genre/Studio/Tag`→`Unknown`。故文件夹列表走「非递归 browse + 客户端过滤 `type==MediaType.Folder`」（设计决策 2 / 步骤 2）。
- `EmbyDatasource.toEmbyItemQueryParameters()`（EmbyDatasource.kt:605-619）在 `libraryId != null` 时**强制 `Recursive=true`**（行 608）—— 文件夹列表需要 `Recursive=false`，故 `MediaQuery` 需要可控的 recursive 开关。
- `toIncludeItemTypes()`（EmbyDatasource.kt:655-666）对 `MediaType.Folder` 返回 `null` —— **保持不变**（文件夹列表不靠 `IncludeItemTypes`，改在 StateHolder 客户端过滤 `type==Folder`）。
- `CachingMediaRepository.browse()` 缓存键 `"browse:{server}:{libraryId}"`（CachingMediaRepository.kt:74）会跨 tab/筛选维度冲突 —— 必须扩展键维度。
- 现有路由：`AppRoute.Library` 是无参 `data object`；`Details`/`PersonDetails` 是 push 路由，路由 composable 内部 `remember` 创建 StateHolder（App.kt:380-402）—— 新页面照此模式。全屏页（`Library`/`Details`/`PersonDetails`）在 App.kt:338-341 加 `Modifier.fillMaxSize()`；`backLabel()` 在 App.kt:572-583 给 push 路由自定义返回标签。
- i18n：新文本走 `AppLanguageSettings.lockedDisplayLanguage`（当前锁定简体中文），模式见 DetailsScreen.kt:653-654 `String.toCreditCategoryLabel(appDisplayLanguage)`。
- 最高 ADR 编号 = 0024 → 新 ADR = **0025**。

### 设计决策（已拍板，经 grilling 校准）

1. **类型 = Genres**。分类卡片 = 类型卡片。点击类型卡片 → 该类型下的媒体。理由：协议文档 `/Genres` 已经 SDK + 实跑核对为可用分类浏览端点；媒体库类型已固定（电影库只有电影），若「类型」指 MediaType 则毫无意义。
2. **文件夹 = 媒体库的直接子文件夹**（`Type==CollectionFolder/UserView/Folder`、映射到 domain `MediaType.Folder` 的 `MediaItem`）。取数方式：`browse(libraryId, recursive=false)` 拿库的直接子项，在 StateHolder **客户端过滤 `type==MediaType.Folder`**。**不走 `Filters=IsFolder` 或 `IncludeItemTypes=Folder`**（均经实跑排除，见关键事实）。点击文件夹卡片 → 该文件夹下的媒体（递归，`libraryId=folderId`，复用 `ParentId` 语义——接受把 folderId 当 `LibraryId` 传的类型权衡，见决策 5b）。
3. **分类/文件夹下钻为单层** → 只展示媒体卡片，不递归子文件夹导航。
4. **新增两条 push 路由**：`LibraryBrowse(libraryId, libraryName)` + `MediaList(serverId, libraryId, title, filter)`。不进入导航栏。
5. **复用 `MediaItem` 表示文件夹**（type=Folder 已存在），不新增 Folder domain 模型；只新增 `Genre` 模型。
   - 5a. **`Genre` 不带 `itemCount`**：`BaseItemDto` 无 `ItemCounts` 字段，唯一可用的单一计数 `RecursiveItemCount` 是否被 Emby 给 `/Genres` 填充属运行期未知。类型卡片主标题只显示类型名，图片使用服务器返回的 `ImageTags`；日后实跑确认 `RecursiveItemCount` 填充再作 additive 字段补回。
   - 5b. **文件夹下钻把 `folderId` 当 `MediaQuery.libraryId` 传**（复用 `ParentId` 语义）：因 `MediaId`/`LibraryId` 都是 `value class(String)`，运行时对 Emby 有效；接受此类型权衡以最小化 datasource 改动（替代方案 `parentId: MediaId?` 被否决，见 grilling Q1=A）。
6. **新增独立 feature 模块** `shared:feature:library-browser`（承载两个页面 + StateHolder + UiState），不并入 `feature/library`，避免首页逻辑膨胀（与 ADR-0024 拆 `person-details` 一致）。模块 `build.gradle.kts` **只依赖 `:shared:domain` + `:shared:ui:foundation`/`adaptive`**，`MediaRepository` 从 app-shell 构造参数注入（与 `PersonDetailsRoute` 一致）；**不依赖 `:shared:data`**（person-details 现有 `implementation(projects.shared.data)` 是 ADR-0024 遗留冗余、源码未用，不照抄）。
7. **`MediaListFilter` 定义在 domain 层，只装引用**（遵守导航地图 line 37「不传整个 model」）：`sealed interface MediaListFilter { data class Genre(val genreRef: GenreRef); data class Folder(val folderRef: MediaRef) }`。`title: String` 作为 `MediaList` 路由参数单独传（对齐 `PersonRef` 带显示字符串的先例）。`LibraryBrowse` 同理带 `libraryId + libraryName`，不传整个 `LibrarySummary`。

## 实现步骤

### 1. Domain 层（additive）

`shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/`

- 新增 `Genre.kt`：`data class Genre(val id: GenreId, val serverId: ServerId, val libraryId: LibraryId, val name: String, val images: List<MediaImage>)` —— **无 `itemCount`**（`BaseItemDto` 无 `ItemCounts`，`RecursiveItemCount` 是否被 `/Genres` 填充属运行期未知，省略以避免不可靠字段，见决策 5a）；新增 `value class GenreId(val value: String)`。
- 新增 `GenreRef.kt`：`data class GenreRef(val serverId: ServerId, val genreId: GenreId, val name: String)` —— 给 `MediaListFilter.Genre` 装的轻量引用（对齐 `PersonRef`「带显示字符串」先例）。
- `MediaQuery.kt`：新增 `genreId: GenreId? = null`、`recursive: Boolean? = null`。`recursive` 为三态：`null` = 沿用现有「libraryId 非空则递归」语义（精确保当前行为，显式 `Boolean` 会改变无 libraryId 的 browse 测试桩行为，有回归风险）；`true`/`false` 强制。**EmbyDatasource 里必须加一行注释说明「null = 从 libraryId 派生」**。文件夹下钻把 `libraryId` 设为 folderId（复用 `ParentId` 语义，类型权衡见决策 5b）。
- `MediaRepository.kt`：新增 `suspend fun genres(query: GenreQuery): DomainResult<List<Genre>>`；`GenreQuery(serverId, libraryId, cachePolicy)`。`browse()` 签名不变（通过新字段表达 genre/recursive 过滤）。
- 新增 `MediaListFilter.kt`（domain）：`sealed interface MediaListFilter { data class Genre(val genreRef: GenreRef); data class Folder(val folderRef: MediaRef) }`（路由参数用 domain 引用，遵守导航地图 line 37）。

### 2. Datasource 层

`datasource/datasource-api/.../MediaDatasource.kt`
- 新增 `suspend fun genres(session, query: GenreQuery): DatasourceResult<List<Genre>>`。

`datasource/emby/.../http/EmbyEndpoint.kt`
- 新增 `fun genres() = path("Genres")`。**已核对**：`getGenres()`（`api.ts:32453`）返回 `QueryResult<BaseItemDto>`，`/Genres`（`openapi_v3.json:7877`）接受 `ParentId`/`UserId`/`IncludeItemTypes`/`Fields`/`StartIndex`/`Limit`/`Recursive`/`EnableImages`。在 `docs/protocols/01-emby.md` §B 勾选并记录权威来源。

`datasource/emby/.../EmbyDatasource.kt`
- 实现 `genres()`：`GET /Genres?UserId=...&ParentId={libraryId}&EnableImages=true&Fields=PrimaryImageAspectRatio,ImageTags`，返回 `QueryResult<BaseItemDto>`，mapper 取 `Name`/`Id`（**不取 `ItemCounts`——`BaseItemDto` 无此字段**）。
- `toEmbyItemQueryParameters()`：行 608 强制递归改为三态：`recursive?.let { add(EmbyQueryParameter("Recursive", it.toString())) } ?: libraryId?.let { add(EmbyQueryParameter("Recursive", "true")) }`（null 时保留现有「libraryId 非空则递归」语义）；**加注释说明「null = 从 libraryId 派生」**。`genreId?.let { add(EmbyQueryParameter("GenreIds", it.value)) }`（query 名 `GenreIds` 已核实 `api.ts:427`）。
- `toIncludeItemTypes()`：**保持不变**（`MediaType.Folder → null`）。文件夹列表不靠 `IncludeItemTypes`/`Filters=IsFolder`（均经实跑排除，见关键事实），改在 StateHolder 客户端过滤 `type==MediaType.Folder`（见步骤 5）。
- mapper：`EmbyMediaMapper` 增 `toGenre()`（`Name`/`Id`/serverId/libraryId/images，不取 `ItemCounts`）；现有 `MediaItem` 映射已覆盖 Folder 类型（`Folder/CollectionFolder/UserView`→`MediaType.Folder`，`EmbyMediaMapper.kt:194`）。

### 3. Data 层

`shared/data/.../media/CachingMediaRepository.kt`
- 实现 `genres()`：缓存键 `"genres:{server}:{libraryId}"`，沿用 stale-while-revalidate（`cacheMaxAgeMs = 12h`，与 `libraries`/`browse` 一致，`CachingMediaRepository.kt:41`）。
- **缓存原则（泛化 ADR-0024）**：列表/目录读（`libraries`/`latest`/`browse`/`genres`）缓存 12h SWR；单条详情读（`details`/`personDetails`）不缓存（新鲜度优先，ADR-0024 已对 `personDetails` 确立此原则）。`genres` 是库级目录数据（缓慢变化），归缓存侧。
- **修复 browse 缓存键冲突**：`"browse:{server}:{libraryId}:{genreId}:{mediaTypes}:{recursive}:{sortField}:{sortDir}:{offset}:{limit}"`（CachingMediaRepository.kt:74）。这会让首页 15 条查询与「全部」tab 的全量查询落不同键，不再互相覆盖。属正确性修复，首次加载后旧键自然失效，无数据丢失。
- `RealMediaRepository`、`FakeMediaRepository`（`shared/data/.../fake/FakeRepositories.kt`）补 `genres()` 空实现 + 假数据，供预览/测试。

### 4. 导航与 app-shell

`shared/app-shell/.../route/AppRoute.kt`
- 新增 `data class LibraryBrowse(val libraryId: LibraryId, val libraryName: String) : AppRoute`（**不传整个 `LibrarySummary`**——遵守导航地图 line 37「不传整个 model」，带 id+显示名对齐 `PersonRef` 先例；库图片不在浏览页标题需求里，日后需要再 additive 加 `LibraryRef` 带图）。
- 新增 `data class MediaList(val serverId: ServerId, val libraryId: LibraryId, val title: String, val filter: MediaListFilter) : AppRoute`。`MediaListFilter` 定义在 **domain**（步骤 1），只装引用：`Genre(genreRef: GenreRef)` / `Folder(folderRef: MediaRef)`；**无 `All`**（MediaList 总带 filter，「全部」是 LibraryBrowse 的 tab，不进 MediaList）。注意 `folderRef.serverId` 与 `serverId` 参数语义重复，保持一致即可（可加断言/文档）。

`shared/app-shell/.../App.kt`
- `when(currentRoute)`：加 `LibraryBrowse` / `MediaList` 两个分支，照 `Details` 模式 —— composable 内 `remember(libraryId) { LibraryBrowserStateHolder(mediaRepo, libraryId, libraryName, appScope) }`，注入 `mediaRepo`，回调 `onMediaClick`/`onGenreClick`/`onFolderClick`/`onBack`。
- 全屏修饰列表（App.kt:338-341）加这两个路由。
- `backLabel()`（App.kt:572-583）加返回标签（如「返回媒体库」）。
- 不动 `appNavigationItems()`/`navRouteFor`（非导航栏目的地）。

`shared/feature/library/.../LibraryScreen.kt`
- `CategoryRail`（行 506-552）卡片包 `YanamixActionSurface(onClick = { onLibraryClick(library) })`；`LibraryScreen` 新增 `onLibraryClick: (LibrarySummary) -> Unit` 回调，经 `LibraryContent` 透传。App.kt:352-366 接线 `onLibraryClick = { lib -> nav.navigateTo(AppRoute.LibraryBrowse(lib.id, lib.name)) }`。

### 5. Feature 模块 `shared:feature:library-browser`

新增模块（参考 `feature/person-details` 结构），`build.gradle.kts` 依赖**只** `:shared:domain` + `:shared:ui:foundation` + `:shared:ui:adaptive` + compose；**不依赖 `:shared:data`**（`MediaRepository` 从 app-shell 构造参数注入，与 `PersonDetailsRoute` 一致；person-details 现有 `implementation(projects.shared.data)` 是 ADR-0024 遗留冗余，登记到 stage-followups 修正，不照抄）。

- `LibraryBrowserRoute(libraryId, libraryName, mediaRepo, onMediaClick, onGenreClick, onFolderClick, onBack, contentPadding)`。
- `LibraryBrowserStateHolder(mediaRepo, libraryId, libraryName, scope)`：加载三个 tab 的数据 —— 全部（`browse(libraryId, recursive=true)`）、类型（`genres(GenreQuery(libraryId))`）、文件夹（`browse(libraryId, recursive=false)` 拿直接子项，**StateHolder 客户端过滤 `type==MediaType.Folder`**；datasource 零改动）。tab 切换按需懒加载。
- `LibraryBrowserUiState`：`Loading/Empty/Error/Content(allItems, genres, folders, selectedTab)`。
- `LibraryBrowserScreen`：顶部 `YanamixSegmentedControl(options=[全部,类型,文件夹], selected=tab, label={i18n})`；下方按 tab 渲染：
  - 全部：`YanamixMediaGrid` + `MediaPoster`（`YanamixActionSurface` 包裹，onClick→onMediaClick）。
  - 类型：类型卡片网格（`YanamixActionSurface` + 类型名；**无 itemCount**，见决策 5a），onClick→`onGenreClick(genreRef)`。
  - 文件夹：文件夹卡片网格（服务器图片 + 主标题文件夹名；**无子项数**，`MediaItem` 无 childCount 字段，与类型卡片一致保持简洁），onClick→`onFolderClick(folderRef)`。空态显式提示。
- `MediaListRoute/MediaListScreen/MediaListStateHolder`：按 `MediaListFilter` 调 `browse`（`Genre`→`genreId`+`libraryId` recursive=true；`Folder`→`libraryId=folderRef.mediaId` recursive=true），`YanamixMediaGrid`+`MediaPoster`，onClick→onMediaClick。

### 6. i18n

`shared/feature/library-browser` 内复用 DetailsScreen.kt:653-654 模式：`when (AppLanguageSettings.lockedDisplayLanguage) { SimplifiedChinese -> ... }`。新增文本：`全部` / `类型` / `文件夹`、页面标题（库名）、空态（「该媒体库暂无类型」「暂无文件夹」）、加载/错误。所有文本经此单一入口，不硬编码。

### 7. 文档（中变更，必须同步）

- **新增 `docs/adr/0025-stage-8-library-browser.md`**（参考 ADR-0024 结构）：记录两条新路由（`LibraryBrowse(libraryId, libraryName)` / `MediaList(serverId, libraryId, title, filter: MediaListFilter)`）、`Genre` domain 模型（**无 itemCount**）、`GenreRef`、`MediaQuery.recursive`（三态，null=从 libraryId 派生）、`MediaQuery.genreId`、`MediaListFilter` 在 domain 装引用（`Genre(genreRef)` / `Folder(folderRef)`）、`/Genres` endpoint（SDK + 实跑核实）、`Filters=IsFolder` 与 `IncludeItemTypes=Folder` 实跑排除（folder 列表走非递归 browse + 客户端 `type==Folder` 过滤）、browse 缓存键扩展、genres 缓存原则（列表/目录读 12h SWR、单条详情不缓存，泛化 ADR-0024）、新模块依赖边界（砍 `:shared:data`，`MediaRepository` 注入）。
- **更新 `docs/architecture/01-navigation-map.md`**：§2 表加两行（媒体库浏览页 `LibraryBrowseRoute(libraryId, libraryName)`、媒体列表页 `MediaListRoute(serverId, libraryId, title, filter: MediaListFilter)`）；§3 边表加 Library→LibraryBrowse、LibraryBrowse→MediaList（点类型/文件夹）、LibraryBrowse→Details（点媒体）、MediaList→Details 四条跳转 + 返回边（无 MediaList→MediaList 自递归，单层下钻）；底部变更记录加一行（2026-06-22，登记 LibraryBrowse / MediaList 路由，引用 ADR-0025）。
- **更新 `docs/stages/stage-8-ui-navigation-plan.md`**：Revision History 加 v1.51 行（引用 ADR-0025）；§5.5 P4 加计划校准块（记录本次 grilling + 实跑校准范围，实现完成后补执行留痕）。
- **更新 `docs/protocols/01-emby.md`**：§B 勾选「分类浏览 类型」并记录 `/Genres` 权威来源（`getGenres` `api.ts:32453`、`openapi_v3.json:7877`）+ `GenreIds`（`api.ts:427`）；**记录 `Filters=IsFolder` / `IncludeItemTypes=Folder` 实跑排除结论**（folder 列表改客户端过滤）；Revision History 加 v1.11。
- **更新 `docs/stage-follow-ups.md`**：登记 person-details 模块 `build.gradle.kts` 的 `implementation(projects.shared.data)` 冗余依赖（源码未用，ADR-0024 遗留），后续修正。

## 验证

1. **SDK + 实跑核对（已完成于 grilling 阶段）**：`/Genres` 端点（`api.ts:32453` / `openapi_v3.json:7877`）接受 `UserId`/`ParentId`/`Fields` 等；`GenreIds` query 名已核实（`api.ts:427`）；`Filters=IsFolder` 经 nyamedia 实跑排除（返回 Series/Genre/Studio/Tag 等非子文件夹项）；`IncludeItemTypes=Folder` 无 SDK 枚举、未验证。结论：folder 列表走客户端过滤。协议文档已据实勾选并记录排除结论。
2. **Windows Gradle**（AGENTS.md：Git Bash 用 `MSYS_NO_PATHCONV=1 ... ./gradlew.bat`，`JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`）：
   ```bash
   MSYS_NO_PATHCONV=1 JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" ./gradlew.bat :shared:domain:allTests :datasource:emby:allTests :shared:data:allTests :shared:feature:library-browser:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin
   ```
3. **边界扫描**：`rg "if \(emby\)" shared/feature/library-browser` 应无匹配；确认新 feature 不直接依赖 datasource 实现或平台 API；`rg "projects.shared.data" shared/feature/library-browser/build.gradle.kts` 应无匹配（不依赖 data 层）。
4. **文档一致性**：核对导航地图 §2/§3 与 `AppRoute` 一致；`git diff --check` 无空白错误。
5. **运行期实跑**（Windows desktop / Android）：媒体库卡片可点击进入浏览页；三 tab 切换正常；点类型/文件夹卡片进入媒体列表页；媒体卡片可进入详情；返回恢复原位置。若无法跑 GUI，明确说明未做运行期验证。
6. 不新增无依据超时/截断/上限；类型/文件夹 tab 为空时显式空态，不伪装成功。

## 风险

- ~~Emby `/Genres` 端点形态需 SDK 核对~~ → **已核对 + 实跑确认**（电影库通常有类型；某些库可能无类型 → 类型 tab 空态）。
- 「文件夹」tab 对扁平电影库可能为空（库直接含电影、无子文件夹）→ 显式空态即可，不造假数据（实跑确认 tvshows 库直接子项是 Series，过滤 type==Folder 后为空，属真实空态）。
- browse 缓存键扩展会改变首页既有缓存键格式 → 首次加载缓存未命中，无数据丢失。
- ~~需在实现前确认 Emby 是否接受 `IncludeItemTypes=Folder`~~ → **已实跑排除**：`Filters=IsFolder` 返回非子文件夹项（Series/Genre/Studio/Tag），`IncludeItemTypes=Folder` 未验证有静默空风险；两者均不采用，folder 列表走非递归 browse + 客户端 `type==MediaType.Folder` 过滤。
