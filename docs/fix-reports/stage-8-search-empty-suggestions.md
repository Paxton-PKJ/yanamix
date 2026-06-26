# Stage 8 Search Empty Suggestions Fix Report

## Problem

进入搜索页后不再崩溃，但未输入搜索词时仍不显示搜索建议。

后续反馈：搜索建议可见后内容数量偏少。

## Root Cause

Emby `/Search/Hints?SearchTerm=&UserId=...` 对空 `SearchTerm` 可以成功返回原始空数组 `[]`。v1.82 仅修复了数组响应解析崩溃，并把 `[]` 映射为空建议列表，导致搜索页进入 `Idle` 空态文本，而不是展示建议气泡。

内容数量偏少的原因：空 hints 后回退到 `/Users/{UserId}/Items/Latest` 时未显式携带 `Limit`。Emby 对 Latest 省略 `Limit` 会使用服务端较小默认返回量，导致桌面或大屏可展示的建议数量不足。

气泡空隙过大的原因：v1.84 使用 `LazyVerticalGrid(GridCells.Adaptive(minSize = 128.dp))` 展示文本建议，短文本气泡仍占用固定列宽，产生与“宽度只随文本变化”相反的网格空白。

气泡云过于规整的原因：v1.85 使用零间距左对齐 `FlowRow`，虽然解决了固定列网格空白，但每行从同一 x 轴起点排列，视觉上过于整齐。

## Fix

`EmbyDatasource.searchSuggestions()` 保留 `/Search/Hints` 作为第一服务器来源。若该端点成功但返回空建议，则请求同一服务器的 `/Users/{UserId}/Items/Latest`，并取 Movie / Series 的 `Name` 作为未输入状态的建议文本。

这不是搜索框输入联想；建议仍由搜索页空输入状态展示在结果区域。

Latest 回退请求显式携带 `Limit=100`，作为未输入建议的预取批量。搜索页建议展示使用 `FlowRow`，气泡文本单行显示、不换行，气泡之间 x/y 方向不保留固定网格列空隙；当前气泡云使用 `spacingS` 轻量间距，并让每行按居中对齐排布。

## Added Branch

- 触发条件：`/Search/Hints?SearchTerm=&UserId=...` 成功返回空建议。
- 目的：满足未输入搜索词时仍展示服务器获取的搜索建议。
- 影响范围：仅 Emby datasource 的 `searchSuggestions()`。
- 正常路径：`/Search/Hints` 返回非空建议时仍直接使用 `MatchedTerm` / `Name`。
- 错误路径：`/Users/{UserId}/Items/Latest` 失败时返回真实 datasource failure，不伪装成空建议。

## Added Limit

- 触发条件：仅 `/Search/Hints?SearchTerm=&UserId=...` 成功但返回空建议，进入 `/Users/{UserId}/Items/Latest` 回退来源时触发。
- 数值：`Limit=100`。
- 目的：避免省略 `Limit` 时 Emby 使用服务端较小默认返回量，无法填充更大窗口中的建议网格。
- 影响范围：只影响未输入搜索词时的建议预取请求；不影响用户输入关键词后的搜索结果数量，不对服务器响应做客户端静默截断。
- 可调整性：代码中使用具名常量 `searchSuggestionLatestPrefetchLimit`，后续可按真实服务器表现调整或提升为配置项。

## Verification

- 新增 `searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty`，覆盖 `[]` 后读取 `/Users/{UserId}/Items/Latest` 标题的路径。
- 同一测试补充断言 Latest 请求 URL 包含 `Limit=100`。
- 已运行 `.\gradlew.bat :datasource:emby:allTests :shared:feature:search:allTests`，结果通过。
- 已运行 `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`，结果通过。
- v1.85 已重新运行 `.\gradlew.bat :shared:feature:search:allTests`，结果通过。
- v1.85 已重新运行 `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`，结果通过。
- v1.87 已重新运行 `.\gradlew.bat :shared:feature:search:allTests`，结果通过。
- v1.87 已重新运行 `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin`，结果通过。

## Risk

`/Users/{UserId}/Items/Latest` 返回的是最近媒体标题，不是 Emby 的搜索历史或热搜词。它满足“未输入时显示服务器接口获取的文本建议”，但语义是“从服务器最近内容派生的建议”。后续如果 Emby 有更明确的推荐/搜索历史接口，可替换该第二来源。

`Limit=100` 会让空 hints 回退路径一次请求更多 Latest 条目；该值只在进入搜索页未输入状态时触发，不会随滚动重复请求。若用户媒体库很大或服务器对 Latest 查询较慢，需要结合真实日志评估是否改为可配置预取量。

`FlowRow` 会一次性组合当前建议列表；当前建议预取批量为 100，属于 v1.84 已记录的受控请求批量。该取舍用于满足文本气泡按内容宽度流式排列的视觉要求。
