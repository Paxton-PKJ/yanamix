# Stage 8 Favorites Hidden Library Filter

## Background

当前分支遗漏了历史修复 `c03e037b` 的媒体库可见性过滤：服务器媒体库管理中关闭某个顶层库后，普通收藏和聚合收藏仍直接展示该库条目。当前分支已有聚合历史过滤，但 `RealAggregateContentUseCase.favoritesOnServer` 与 `FavoritesStateHolder` 仍消费未过滤结果。

本修复回填既有 Stage 8 与聚合规范，不改变页面职责、导航、收藏标签、筛选、展示样式或数据源接口。

## Root Cause

- 聚合收藏初始 fan-out 与 `favoritesPartition` retry 共用的 `favoritesOnServer` 没有调用媒体库分类过滤。
- 普通收藏 Holder 没有注入 `LibraryCategoryPreferenceRepository`，加载与刷新路径均无法读取隐藏库集合。
- 分类偏好成功写入后没有跨页面数据变更事件，常驻收藏 Holder 在离页返回时不会重读。

## Changes

- 将聚合搜索、收藏、继续观看统一接入 `RealAggregateContentUseCase` 内的可靠顶层库过滤。
- 非 Episode 仅直接信任已知顶层库 id；Episode 始终使用 `seriesRef`；同一请求中的相同归属 ref 只解析一次。
- `Success(null)` 保留条目；偏好、库清单或归属解析失败显式降级目标服务器分区。
- 普通收藏使用相同规则过滤媒体结果并保留 Person；首次失败进入 Error，Content 刷新失败保留旧内容并维持可重试状态。
- 新增服务器级 `LibraryCategoryPreferenceChanged` 事件；偏好写入成功后发布，失败不发布。普通与聚合收藏在事件到达时只标脏，并在下一次 `onVisible()` 重读。
- 更新 app-shell 注入、密封事件消费者和回归测试。

## Limits And Risk

- 没有新增超时、条数上限、重试预算、截断、降级回退或用户可见文本。
- 无隐藏媒体库时原样返回列表且不触发归属解析。
- 本修复不整笔 cherry-pick 历史提交，避免覆盖当前分支后续的渐进分区、retry、缓存和 UI 改动。

## Verification

- 精确 data/favorites 回归测试：通过。
- `:shared:data:desktopTest :shared:feature:favorites:desktopTest :shared:feature:aggregate-history:desktopTest :shared:feature:details:desktopTest :shared:feature:library:desktopTest --rerun-tasks`：收藏相关与 feature 测试通过；data 全量并发运行中的两条既有 `CachingMediaRepositoryTest` 首次波动失败，隔离重跑均通过。
- `:shared:data:compileAndroidMain :shared:feature:favorites:compileAndroidMain :shared:feature:aggregate-history:compileAndroidMain :shared:feature:details:compileAndroidMain :shared:feature:library:compileAndroidMain :shared:app-shell:compileAndroidMain`：通过。
- `git diff --check`：通过。

## Evidence

- Task: `D:\code\Yanamix\.trellis\tasks\08-19-favorites-hidden-library-filter`
- Aggregate filter: `shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/aggregation/RealAggregateContentUseCase.kt`
- Single-server favorites: `shared/feature/favorites/src/commonMain/kotlin/me/paxton/yanamix/feature/favorites/FavoritesRoute.kt`
- Preference event: `shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/repository/DataChangeBus.kt`
- Tests: `shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/aggregation/AggregateContinueWatchingBlocklistTest.kt`, `shared/feature/favorites/src/commonTest/kotlin/me/paxton/yanamix/feature/favorites/FavoritesStateTest.kt`
