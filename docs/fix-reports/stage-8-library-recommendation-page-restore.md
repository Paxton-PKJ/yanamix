# Stage 8 Library Recommendation Page Restore Fix Report

## Problem

媒体库页面顶部推荐轮播停在某一页后，进入其他页面（切顶层标签）或子页面（详情、分区浏览）再返回媒体库，
轮播会重新从第 1 页开始，而不是停在离开时那一页。

## Root Cause

推荐区页码是三层结构：

1. `RecommendationPager` 内部 `currentIndex`（`remember`，挂载期间的权威值）；
2. `LibraryContent` 中提升到 `LazyColumn` 外的 `recommendationPageIndex` / `recommendationPageMediaId`
   （连同整页毛玻璃图源索引 `pageBackdropDominantIndex`），经 `initialIndex` 回灌 Pager；
3. `LibraryRoute` 的 `currentIndex`（仅记录，取色不走它）。

第 2 层原本用普通 `remember`。它只解决了「hero 被竖向滚出可视区、`LazyColumn` 回收 item 再滚回」的场景——
那时页面所在条目仍在组合内。但切标签或 push 子页时，媒体库所在 `NavEntry` 整棵子树会离开组合，
普通 `remember` 随之丢弃，返回时 `recommendationPageIndex` 重新初始化为 0，`initialIndex` 回灌 0，
于是必然回到第 1 页。

壳层本就为这类「界面位置」备好了保存通道，本页只是没有接上：

- `NavDisplay` 内建 `SaveableStateHolder`（默认状态保存装饰器）保存栈内条目的可保存状态；
- `App.kt` 的 `tabSaveableStateHolder` 按标签保存离屏子树的 `rememberSaveable`（ADR-0033 D2，
  `AppNavigationState` KDoc 亦记为「数据 + 界面位置全保留、返回不重载」）。

同页的 `LazyColumn` 竖向滚动位置之所以能保留，正是因为 `rememberLazyListState` 自身就是 saveable；
推荐页码没走这条路，才成了唯一被重置的界面位置。

## Fix

`LibraryScreen.kt` 的 `LibraryContent` 把三个「界面位置」状态从 `remember` 换成 `rememberSaveable`：

- `recommendationPageIndex`：返回时恢复页码，`initialIndex` 回灌恢复值而不是 0。
- `recommendationPageMediaId`：与页码成对保存。返回后 `LaunchedEffect(latestItems)` 会按它在新列表里重定位
  （ADR-0035 既有逻辑）；若只保存页码而不保存 mediaId，这条重定位会因查不到标识而把页码打回 0，等于没修。
- `pageBackdropDominantIndex`：整页毛玻璃图源索引。Pager 重新进入组合后其 `LaunchedEffect(dominantIndex)`
  会重新上报主导页，但那是首帧之后；一并保存可避免返回瞬间闪一帧第 1 页的毛玻璃底。

`RecommendationPager.initialIndex` 的 KDoc 同步补上第二种恢复场景（条目离开组合再返回）。

除此之外没有引入任何新的限制、截断、超时、重试上限或兜底分支；页码恢复走的是既有 `initialIndex` +
mediaId 重定位链路，正常路径未改。

## Verification

- 新增 `shared/feature/library/src/desktopTest/.../LibraryRecommendationPageRestoreDesktopTest.kt`：
  用 `rememberSaveableStateHolder` + 条目开关复现壳层机制（媒体库整棵子树真的离开组合再进入），
  跳到第 2 页 → 离开 → 返回，断言回调页码与页面实际呈现的条目都仍是第 2 页。
  - 反向验证：把两处状态临时改回 `remember` 后该测试失败，报 `expected:<[1]> but was:<[0]>`，
    与用户报告的现象一致；改回 `rememberSaveable` 后通过。
  - 未使用 `StateRestorationTester.emulateSaveAndRestore()`：CMP 1.11.1 的 skiko/桌面实现是 `TODO()`，
    调用即抛 `NotImplementedError`（`StateRestorationTester.skiko.kt:21`）。
- 为此在 `shared/feature/library/build.gradle.kts` 新增 `desktopTest` 依赖
  （`compose.desktop.currentOs` + `ui-test-junit4`），与 `shared/feature/icon-management` 既有写法一致。
- 已运行 `.\gradlew.bat :shared:feature:library:desktopTest --rerun-tasks`，结果通过。
- 已运行 `.\gradlew.bat :shared:feature:library:allTests :shared:feature:library:compileAndroidMain
  :shared:app-shell:compileKotlinDesktop`，结果通过。
- 已运行 `.\gradlew.bat :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin
  :app:android-tv:compileDebugKotlin`，结果通过。

## Risk

`rememberSaveable` 在 Android 端要求值可进 Bundle。这里存的是 `Int` 与 `String?`，且 `mutableIntStateOf` /
`mutableStateOf` 在 Android 上分别是 `ParcelableSnapshotMutableIntState` / `ParcelableSnapshotMutableState`
（已确认存在于 `androidx.compose.runtime:runtime-android`），故不存在「不可保存」异常。

顺带效果：Android 配置变更 / 进程重建后页码也会恢复。但那种场景下 `LibraryStateHolder` 会随组合一起重建、
推荐列表重新加载，恢复的页码由 mediaId 重定位收敛——命中则跟随该条目的新索引，未命中回到第 1 页，
与 ADR-0035 既有语义一致。

`RecommendationPager` 内部的在途过渡、图片加载台账仍是 `remember`，返回时重置。这是有意的：
过渡进度与加载状态不是「界面位置」，恢复它们没有意义，图片本身由 Coil 缓存兜住。
