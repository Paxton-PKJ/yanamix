# Stage 8 Search Filter Options Fix Report

## Problem

搜索筛选弹窗中，筛选选项行和选择后的标签视觉上分属不同容器；年份筛选缺少按年代归并的选项；Emby 年份筛选项出现数字 `1`；标签没有按服务器全量拉取；类型筛选为空。

后续确认：筛选“类型”应从整个服务器所有媒体库获取 Genre，而不是 Movie / Series / Actor 搜索范围，也不是 Emby `/ItemTypes` 的媒体对象类型。

## Root Cause

筛选行只把标题行放入 `YanamixActionSurface`，已选标签 `FlowRow` 渲染在 surface 外部。

Emby `/ItemTypes` 返回的 `Name` 可能是本地化展示名，机器类型在 `Id`；旧映射只看 `Name`，因此服务器有 Movie / Series 时仍可能映射为空。

进一步定位后确认，`/ItemTypes` 即使能返回 Movie / Series，也不是用户要求的“整个服务器所有媒体库的类型”。搜索筛选“类型”应使用 `/Genres`，旧实现把搜索范围的媒体对象类型误当成了筛选类型。

`/Tags` 等筛选项端点返回 `QueryResult`，旧实现只读取第一页，未按 `TotalRecordCount` 继续用 `StartIndex` 拉取后续页。

`/Years` 的兼容响应中可能返回非生产年份文本，例如 `1`；旧实现接受任意可转整数文本，导致 `1` 进入 UI 年份筛选项。

## Fix

筛选行把标题和已选标签都放入同一个 `YanamixActionSurface` 容器。

年份多选窗口新增年代区，年代由服务器返回的四位生产年份归并得到，例如 1967 映射为 `1960s`，重复年代合并；筛选时年代和具体年份任一匹配即可保留结果。

已废弃 / Superseded：曾尝试让 Emby `/ItemTypes` 不携带 `IncludeItemTypes`，并优先按 `Items[].Id` 映射 Movie / Series。该方案只能得到媒体对象类型，不是用户要求的服务器全库 Genre。

修订：已废弃 `/ItemTypes` 作为筛选类型来源。筛选“类型”改为通过 `/Genres?UserId=...&Recursive=true&IncludeItemTypes=Movie,Series` 按服务器读取全库 Genre，并按 `TotalRecordCount` 分页。搜索结果请求补充 `Genres` 字段，映射到 `MediaItem.genres` 后在客户端执行类型筛选。

`/Years` 只接受四位生产年份文本，排除 `1` 这类非年份数字。

## Added Constraint

- 触发条件：Emby `/Years` 返回的选项名称不是四位数字。
- 目的：`/Years` 是生产年份筛选端点，非四位数字不能作为可用生产年份展示。
- 影响范围：仅影响搜索筛选项中的年份/年代选项，不影响媒体条目自身 `ProductionYear` 映射。
- 测试方式：Emby datasource 测试构造 `/Years` 返回 `"1", "1967", "2024"`，断言只保留 `2024, 1967`。
- 风险：如果某兼容服务错误地把合法生产年份表示成非四位文本，该项会被排除；当前 UI 筛选语义要求展示实际年份，需以服务端返回四位年份为准。

## Verification

- 已运行 `.\gradlew.bat :datasource:emby:allTests :shared:feature:search:allTests --rerun-tasks`，结果通过。
- `EmbyDatasourceAuthTest.searchFilterOptionsUseServerOptionEndpoints` 覆盖 `/Genres` 分页、`/Tags` 分页、`/Years` 过滤 `1`。
- `EmbyDatasourceAuthTest.searchResultsCombinesMediaAndPersonResults` 覆盖搜索请求携带 `Genres` 并映射到 `MediaItem.genres`。
- `SearchStateTest` 覆盖服务器 Genre 映射、Genre 类型筛选、年代归并与年代筛选结果。
