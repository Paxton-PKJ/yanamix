# ADR-0036: Stage 8 Recommendation Page Uses Emby Personalized Suggestions Endpoint with Recently-Added Fallback

## Status

**Superseded（2026-07-20）** —— 由 Stage Change Proposal
`docs/stages/changes/stage-8-recommendation-local-synthesis-from-watch-history.md` 取代：
媒体库推荐区不再以端点 `latest()`（`/Users/{UserId}/Suggestions` + `/Items/Latest` 回退）为数据源。
推荐改为**本地推算 + 随机精选**：有继续观看记录时由继续观看所属媒体库分类与命中题材按亲和度推算，
无继续观看时从本地未屏蔽媒体库随机精选，均在「真加载」时定稿、屏蔽切换只过滤剔除不重算。

`MediaDatasource.latest()` / `EmbyDatasource.latest()` 数据源能力本身保留（其他模块若用不受影响），
但 `LibraryStateHolder` 内不再调用 `MediaRepository.latest()`。下方原 Accepted 内容作为历史保留，
不再代表当前推荐数据流；后续如需恢复端点推荐请新建 ADR 并标注本 ADR 为其前序。

Accepted

Refines the recommendation data source (`latest`) introduced by earlier Stage 8 work and
consumed by the recommendation pager described in [ADR-0031](0031-stage-8-theme-system.md) /
[ADR-0035](0035-stage-8-library-category-apply-on-dismiss-and-continue-watching-filter.md).

## Context

The library page's recommendation carousel (`RecommendationPager`) is fed by the datasource
capability `MediaDatasource.latest(session, query)`. Until this change, `latest()` on the Emby
datasource implemented a **two-step recently-added** flow:

1. `GET /Users/{UserId}/Items/Latest` — lightweight, returns a bare `BaseItemDto[]` array with
   only ids/names (no full metadata), used purely to obtain the id list.
2. `GET /Users/{UserId}/Items?Ids=...` — hydrates those ids into full metadata.

That flow surfaces the **newest-added** items, not **personalized recommendations**. Emby exposes
a dedicated personalized endpoint, `GET /Users/{UserId}/Suggestions`, which returns items derived
from the user's watch history ("because you watched…", similar, etc.) as a flat
`QueryResult<BaseItemDto>` (object-shaped, `{ "Items": [...] }`), and — unlike `/Items/Latest` —
supports `Fields`, so it returns full metadata in a single request.

The user asked to switch the recommendation page's data source to the personalized recommendation
endpoint. Via AskUserQuestion the following was confirmed:

- **Primary endpoint**: `/Users/{UserId}/Suggestions`.
- **Empty-result behavior**: when personalized suggestions come back empty (typical for a new user
  with no watch history), **fall back to `/Items/Latest`** (recently-added) so the home
  recommendation area is never blank.

This changes the **semantics** of `latest()` (personalized-first instead of recently-added) and its
request shape (a new primary endpoint + object-shaped response), but adds no route, no top-level
destination, no module-boundary change, and keeps the `MediaDatasource.latest` method name and
signature unchanged (the domain / repository / caching / UI layers just forward it, so no contract
above the datasource moves). It is therefore a Stage Plan **medium change**.

### Endpoint choice

- `/Users/{UserId}/Suggestions` (chosen): flat `QueryResult<BaseItemDto>`, supports
  `IncludeItemTypes` / `Limit` / `Fields`. Its flat shape matches the hero-carousel data model
  (`PagedResult<MediaItem>`) with no restructuring, verified against the vendored Emby SDK docs.
- `/Movies/Recommendations` (rejected): returns a **grouped** `RecommendationDto[]` and is
  **movies-only**. It would force a shape conversion and exclude series, mismatching the mixed
  Movie/Series carousel. Rejected.

## Decision

### `latest()` becomes personalized-first with a recently-added fallback

`EmbyDatasource.latest()` is rewritten to:

1. **Primary path.** `GET /Users/{UserId}/Suggestions` for the personalized id list, then hydrate
   those ids via `GET /Items?Ids=` (`hydrateLatestDetails()`, sharing `latestDetailQueryParameters`'
   full `Fields` set). See v1.4 below: the Suggestions endpoint **ignores `Fields`** and returns only
   base fields, so its response is used **only for the id list** and full metadata is fetched in the
   hydration step. Mapped `MediaItem`s converged by `query.mediaTypes`; if non-empty → returned.
2. **Fallback path — success-but-empty only.** When Suggestions **succeeds but returns zero items**
   (typical: new user / no watch history), fall back to the existing two-step recently-added flow,
   `latestByRecentlyAdded()` (`/Items/Latest` ids → `hydrateLatestDetails()`); both paths now share
   the same hydration step.
3. **Failure → no fallback.** When the Suggestions request **fails** (network / auth / non-2xx
   status), the failure is returned directly. The fallback is **not** triggered on failure —
   silently retrying a different endpoint on error would mask the real problem, violating the
   AGENTS.md error-handling principle (do not disguise a real error as "normal, no data").

### Fallback trigger is strictly "success且空"

The single bounded behavior introduced here is the fallback. Its trigger condition is **exactly**
`Suggestions succeeded AND returned an empty item list` — nothing else. This is justified by the
user's explicit requirement (empty personalized suggestions must be backfilled with recently-added
so the recommendation area is never blank), it does not alter the normal success path (non-empty
suggestions return as-is), and it does not swallow any error (failures propagate). Per AGENTS.md,
this rationale is recorded in code comments (`EmbyDatasource.latest()`), here, and in the task's
fix report.

## Consequences

- `EmbyDatasource.latest()` issues **2 requests** in the common (personalized, non-empty) case
  (Suggestions for the id list, then `/Items?Ids=` to hydrate full metadata — see v1.4), and
  1 + 2 requests in the new-user empty case (Suggestions, then Latest ids, then detail).
- New endpoint helper `EmbyEndpoint.userSuggestions(userId)` = `Users/{UserId}/Suggestions`.
- New query-parameter helper `MediaQuery.toEmbySuggestionsQueryParameters()`, mirroring the detail
  field set plus `IncludeItemTypes` / `Limit`.
- The recently-added two-step logic is preserved intact, moved into a private
  `latestByRecentlyAdded()` used only as the empty fallback.
- `EmbyDatasource.latest()` 在映射后按调用方 `query.mediaTypes` 做客户端类型收敛（主路径
  Suggestions 与空回退 `latestByRecentlyAdded()` 两处一致）。依据 ADR-0025：部分 Emby 服务器
  即便请求带 `IncludeItemTypes=Movie,Series&Recursive=true`，条目端点仍返回库视图文件夹
  （CollectionFolder/UserView）、合集（BoxSet）等非请求类型；这些经 `toMediaItem` 映射为
  `MediaType.Folder/Collection/Unknown` 后成为推荐轮播里「打不开详情页」的奇怪条目。客户端收敛
  只是兑现调用方早已传入的类型契约，不截断合法内容（`mediaTypes` 为空时不过滤），并与 browse
  查询构造器已有的 `query.mediaTypes.isEmpty() || ...` 客户端过滤约定一致。
- `CachingMediaRepository.latest()` 的缓存键带数据源语义版本段（当前 `latest:v4:{serverId}`）。
  端点语义在本 ADR 每次变更后，旧键会让旧语义写入的缓存条目在 12h 有效期内被新代码原样命中
  （且从不发网络请求），使变更在既有服务器上「不生效」——v2 解决 `/Items/Latest`→`/Suggestions`
  端点切换失效，v3 解决「客户端类型收敛」上线前写入的未过滤缓存继续显示奇怪条目，v4 解决
  「Suggestions 只回裸条目」上线前写入的缺评分/分级/题材缓存继续显示（见 v1.4）。后续再变更
  `latest()` 数据源语义时递增该版本段。这是唯一对缓存层的改动，其余上层（`MediaDatasource.latest`
  / `MediaRepository` / `LibraryStateHolder` / `RecommendationPager`）不变；ADR-0035 的分类归属
  过滤继续作用于 `latest()` 返回的结果。
- No fixed timeout, size cap, retry cap, or silent downgrade is introduced. The one bounded
  behavior — the empty-only fallback — is documented above and does not truncate or fail legitimate
  content.
- No new user-visible text is added by this change (data source only); the i18n rule is
  unaffected.

## Verification

- `EmbyDatasourceAuthTest` covers: (1) Suggestions with results → takes the Suggestions ids, then
  hydrates via `/Items?Ids=` (asserting `CommunityRating`/`OfficialRating`/`Genres` map through),
  and does not hit `/Items/Latest`; the Suggestions request carries `Recursive=true` and
  `IncludeItemTypes` (v1.4); (2) Suggestions empty → falls back to the two-step recently-added flow,
  and its lightweight ids step still omits date fields; (3) Suggestions request failure (500) →
  returns failure without hitting `/Items/Latest`; (4) Suggestions returns mixed types
  (Movie/Series + CollectionFolder/BoxSet), hydrated the same way → `latest()` keeps only the
  requested `query.mediaTypes`, dropping the folder/collection nodes client-side (v1.3, v1.4).
- Gradle verification uses Windows `gradlew.bat` with the Android Studio JBR.

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-05 | v1.0 | 初版：推荐页数据源 `latest()` 主路径改用 `/Users/{UserId}/Suggestions` 个性化推荐端点（一步返回完整元数据），仅在「成功但为空」时回退到旧的 `/Items/Latest` 两步最新入库流程，请求失败直接返回失败不回退 | 用户要求推荐页改用个性化推荐端点；经 AskUserQuestion 确认主端点 `/Users/{UserId}/Suggestions`、空结果回退 `/Items/Latest` |
| 2026-07-06 | v1.1 | 补齐 `toEmbySuggestionsQueryParameters()` 的 `Recursive`（显式 `recursive` 优先，缺省默认 `true`），与 `toEmbyResumeQueryParameters()` 保持一致 | 与 browse/resume 查询构造器对齐，使条目端点跨库层级按 `IncludeItemTypes` 收敛；补充 `EmbyDatasourceAuthTest` 断言 Suggestions 请求携带 `Recursive=true`。**注：本条最初把推荐页「奇怪条目」直接归因于缺 `Recursive`，该归因不准确，见 v1.2 更正** |
| 2026-07-07 | v1.2 | 更正 v1.1 根因，并将 `CachingMediaRepository.latest()` 缓存键改为带数据源语义版本段（`latest:v2:{serverId}`） | 实机复现：新增服务器带 `Recursive=true` 时 Suggestions 返回全为正确类型（od.emby.fan 15 条全 Series，无文件夹/未知类型），说明端点在带 `Recursive` 时正常按类型收敛，`Recursive` 缺失不是「奇怪条目」的根因。现有服务器的真正根因是缓存污染：`latest()` 旧缓存键 `latest:{serverId}` 不含端点/参数维度，ADR-0036 将数据源从 `/Items/Latest` 切到 `/Users/{UserId}/Suggestions` 后，旧端点在 12h 有效期内写入的缓存条目被新代码原样命中返回（且从不发网络请求），导致端点切换在既有服务器上「不生效」、旧数据里的库视图文件夹等节点继续出现。加语义版本段使端点变更时旧缓存自然失效。**注：本条据 od.emby.fan 单台干净结果断言「端点带 Recursive 会正确按类型收敛」，属过度泛化，见 v1.3 更正** |
| 2026-07-07 | v1.3 | 在 `EmbyDatasource.latest()` 主路径与 `latestByRecentlyAdded()` 回退路径均加客户端类型收敛（映射后按 `query.mediaTypes` 过滤），并将缓存键递增到 `latest:v3:{serverId}` | 更正 v1.2 过度泛化：清缓存后 emby.bangumi.ca 仍复现「奇怪字段」，且日志证实 Suggestions 已真正发出网络请求（v2 缓存键已生效）、带 `Recursive=true&IncludeItemTypes=Movie,Series`，`raw=15 mapped=15` 全部显示——但 `toMediaItem` 从不按类型丢弃，Folder/BoxSet/Person 也会全部映射为卡片。说明该端点带 `Recursive` 时**并不总是**遵守 `IncludeItemTypes`（emby.bangumi.ca 是反例，印证 ADR-0025 实跑结论：Emby 的 `IncludeItemTypes` 运行时不可靠）；od.emby.fan 恰好干净只是巧合，不能推翻平台不可靠性。团队对该平台限制的既定处理方式即客户端处理，故按 ADR-0025 约定在客户端按调用方已传入的 `query.mediaTypes` 收敛（兑现类型契约，非无依据新限制；与 browse 查询构造器的既有客户端过滤一致）。语义变更后旧 v2 缓存（未收敛）仍会命中，故递增到 v3 |
| 2026-07-07 | v1.4 | 更正 v1.0 起「Suggestions 一步返回完整元数据」的核心假设：`latest()` 主路径改为「Suggestions 只取 Id → `/Items?Ids=` 两步补全完整元数据」，客户端类型收敛移至补全响应；`detailQueryParameters`、`seriesChildQueryParameters` 的 `Fields` 补 `CommunityRating,OfficialRating`；缓存键递增到 `latest:v4:{serverId}`。新增共享补全 helper `hydrateLatestDetails()`，主路径与 `latestByRecentlyAdded()` 回退共用 | 用户实机复现（多台服务器）：推荐轮播只显示年份+类型，评分/分级/题材（genre）全缺。年份/类型是 Emby 基础字段（无条件返回），评分/分级/genre 是 `Fields` 门控字段——三个门控字段全缺、两个基础字段都在，证明 `/Users/{UserId}/Suggestions` 端点**忽略请求里的 `Fields`**，只回裸条目，推翻 v1.0「该端点 supports Fields 一步返回完整元数据」的假设（当时仅验证返回条数/类型，未验证字段完整性）。故不再直接用 Suggestions 结果喂轮播，只取其 Id 走已验证认 `Fields` 的 `/Items?Ids=`（`latestDetailQueryParameters` 已带门控字段）补全。同一现象在详情页独立存在：`detailQueryParameters` 缺 `CommunityRating,OfficialRating`，补上即修复。缓存层：v3 缓存存的是 Suggestions 裸条目（缺评分/分级），12h 内命中会让修复「不生效」，故递增到 v4 |
| 2026-07-20 | v2.0 | **Status → Superseded**：`LibraryStateHolder` 不再调用 `MediaRepository.latest()`；推荐区改为本地推算（有继续观看时）+ 确定性伪随机精选（无继续观看时）的定稿池，屏蔽只过滤剔除不重算。`MediaDatasource.latest()` / `EmbyDatasource.latest()` 数据源能力本身保留，其他模块若用不受影响 | 见 Stage Change Proposal `docs/stages/changes/stage-8-recommendation-local-synthesis-from-watch-history.md`；推荐侧补述见 ADR-0035 v1.2 |
