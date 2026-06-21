# 演职人员详情页计划

## Summary

为媒体详情页演职人员卡片增加点击跳转：进入新的演职人员详情页，使用人物照片作为背景，展示人物简介、参与电影、参与剧集，以及 TMDB / IMDb 外部链接。数据来源采用用户确认的 **Emby 优先**：简介、作品列表和外部 ID 都从当前 Emby 会话读取；不新增 TMDB API 或密钥。

执行时直接覆盖根目录 `PLAN.md`，不保留旧内容。

## Key Changes

- 新增 domain 契约：`PersonId`、`PersonRef(serverId, personId, name)`、`PersonDetail(ref, name, overview, images, externalIds, movies, series)`；`MediaCredit` 增加可空 `personRef`，已有构造保持兼容。`personId` 用于稳定寻址与作品查询，`name` 用于 Emby `/Persons/{Name}` 人物详情接口。`PersonDetail.externalIds` 复用现有 `ExternalIdSource`，因为这里表达的是外部 provider 来源，不新增人物专用 provider 枚举。`movies` 与 `series` 直接使用 `List<MediaItem>`，不新增人物页专用媒体条目包装。
- 新增数据接口：`MediaDatasource.personDetails(session, personRef)` 与 `MediaRepository.personDetails(personRef)`；`RealMediaRepository`、`CachingMediaRepository`、fake repository 同步实现。
- 本次不为 `PersonDetail` 新增 SQLDelight 缓存表或迁移；`CachingMediaRepository.personDetails` 与 `RealMediaRepository.personDetails` 一样直接读取当前 datasource。该决策只影响人物详情数据缓存，不影响现有 Coil 图片内存/磁盘缓存。
- Emby 实现：
  - 人物详情：`GET /Persons/{Name}?UserId={UserId}`，按返回的 `BaseItemDto` 映射 `Overview`、`ProviderIds`、`ImageTags` 等人物字段。
  - 参演作品：`GET /Users/{UserId}/Items?Recursive=true&PersonIds={personId}&IncludeItemTypes=Movie,Series&EnableUserData=true&EnableImages=true&EnableImageTypes=...&Fields=Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags`
  - 按 `Movie` / `Series` 拆分为电影和剧集列表，列表顺序跟随 Emby 返回顺序，不在客户端按年份、名称或热度重排；不新增固定条数上限、超时、截断或静默兜底。
- 新增 `shared:feature:person-details` 模块，提供 `PersonDetailsRoute`、state holder 和 screen；注册到 `settings.gradle.kts` 与 `shared:app-shell`。该页面有独立路由、状态和数据契约，后续也可能从搜索或分类入口复用，因此不并入 `feature/details`。
- `PersonDetailsStateHolder` 将人物详情与参演作品视为同一个页面加载事务；加载中显示一个整页加载态，不为简介、电影、剧集、外链分别做局部骨架屏。任一请求失败即进入错误态并通过现有 `ErrorState(message, onRetry)` 展示真实错误，用户点击重试时重新拉取人物详情与参演作品两类页面数据，不做自动重试、重试次数上限或静默部分成功。
- 导航新增 `AppRoute.PersonDetails(personRef)`，`PersonRef` 以可序列化路由参数携带 `serverId`、`personId`、`name`，不传运行时对象引用，以支持导航栈恢复；`name` 只是 Emby 人物详情接口所需参数，不作为唯一身份。详情页 `CreditCard` 使用 `YanamixCard(onClick = ...)` 跳转；无完整 `personRef` 的卡片保留姓名、角色和照片展示，使用 `YanamixCard(onClick = null)`，不额外显示不可点击文案，也不伪造跳转。`PersonDetailsRoute` 只携带人物身份，不携带当前媒体中的角色或演职类别；角色是媒体详情页局部语义，不作为人物页标题、副标题或路由参数。
- 人物页视觉：顶部使用人物 Primary 图片全宽背景，叠加渐变与姓名；没有人物 Primary 图片时使用主题背景/占位，不回退到来源媒体 backdrop，因为人物页不携带来源媒体且同一人物页面应保持稳定。下方展示简介、电影横排、剧集横排、TMDB / IMDb 链接按钮；简介为空时隐藏简介区，不显示“暂无简介”占位。电影/剧集条目复用现有媒体卡片组件、媒体导航语义和图片加载链路，点击后按 `MediaItem.ref` 进入 `DetailsRoute`；同一海报 URL 可继续命中 app-shell 单例 Coil `ImageLoader` 的内存/磁盘缓存。电影或剧集单个分区为空时隐藏该分区；两者都为空时在作品区显示“暂无参与作品”。链接由 `externalIds` 生成：TMDB `https://www.themoviedb.org/person/{id}`，IMDb `https://www.imdb.com/name/{id}/`；缺失某个 provider ID 时隐藏对应按钮，两者都缺失时隐藏整个外部链接区，不显示“暂无外部链接”占位。
- 从人物页点击作品进入 `DetailsRoute` 后，返回人物页时保持原滚动位置；实现优先沿用现有页面的 `rememberSaveable` / list state 模式，不新增持久化存储。
- 外部链接使用 Compose `LocalUriHandler.openUri`，不新增 `PlatformServices.externalLinkOpener`；打开失败时在页面显式展示错误信息，不伪装成功。
- 文档同步：新增 ADR-0024，更新 `docs/architecture/01-navigation-map.md`、`docs/stages/stage-8-ui-navigation-plan.md` Revision History、`docs/protocols/01-emby.md`；如 `docs/current-status.md` 不存在则不新增。

## Out of Scope

- 人物详情页本次不接入最近访问或浏览历史，不改动历史模型、历史入口展示或历史清理策略。

## Test Plan

- Domain / datasource contract tests：覆盖 `MediaCredit.personRef`、`PersonDetail`、`MediaDatasource.personDetails`。
- Emby tests：验证 People 映射出 `PersonRef`；验证人物详情请求参数、作品请求参数、ProviderIds 到 TMDB / IMDb 映射、电影/剧集拆分。
- Data tests：验证 repository 正确读取 session、透传 success、显式映射 failure。
- Feature tests：验证人物页 loading/content/error，外部链接 URL 生成，点击演职人员卡片触发 `PersonDetails` 路由。
- App-shell tests：验证 `PersonDetails` push 入栈、返回来源、back label。
- Gradle 验证使用 Windows Java 与 `gradlew.bat`：
  `.\gradlew.bat :shared:domain:allTests :datasource:datasource-api:allTests :datasource:emby:allTests :shared:data:allTests :shared:feature:details:allTests :shared:feature:person-details:allTests :shared:app-shell:allTests`

## Assumptions

- 人物简介、作品列表和外部 ID 均来自 Emby；TMDB / IMDb 只作为外部链接目标，不调用外部 API。
- Emby 返回的 People 缺少 `Id` 或 `Name` 时无法同时满足人物详情与参演作品查询，因此该卡片只展示不可点击状态。
- 作品列表不新增人为数量限制；如后续需要分页或上限，必须先补需求依据、注释、测试和风险说明。
- 本阶段没有离线人物详情需求，因此不新增人物详情数据缓存；后续如要离线人物页，再单独设计缓存 schema、迁移与失效策略。
- 新增人物页属于导航契约与 datasource/repository 契约变更，按中变更处理：需要 ADR 与导航地图同步。

## Commit Message

`feat: 新增演职人员详情页计划`

- 覆盖根目录 `PLAN.md` 为演职人员详情页实施计划
- 规划 Person domain / datasource / repository 契约
- 规划 Emby 人物详情与参演作品读取链路
- 规划详情页演职人员卡片跳转、人物页 UI 和外部链接
- 规划 ADR、导航地图、Stage 8 plan 与协议文档同步
- 规划相关单元测试与 Gradle 验证任务
