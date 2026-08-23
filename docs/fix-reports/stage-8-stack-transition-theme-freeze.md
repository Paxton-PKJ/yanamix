# Stage 8 栈内页面过渡掉帧修复报告

## Problem

媒体库页面 → 媒体详情页、媒体库 → 媒体库分区浏览等**栈内页面切换**时，切换动画不流畅、掉帧。

## Root Cause

这不是一个新问题，而是一次**已确诊问题的遗漏路径**。

2026-08-19 的归档调查（`.trellis/tasks/archive/2026-08/08-19-glass-dynamic-theme-navigation-jank/`）
已在 Windows 11 真窗口上用四组合复跑、单变量干预与 JFR 交叉验证出主因：

> **480ms 全色板逐帧动画 × 过渡期两棵 live 页面树，形成乘法成本。**
>
> - `animateColorSchemeAsState` 每帧对 48 个颜色字段插值并合成新 `ColorScheme`。
> - 该 scheme 经 `YanamixTheme` 包住整棵导航壳；Material3 用 **`staticCompositionLocalOf`** 下发，
>   值一变即让其下**整棵子树**失效，而非仅读取者。
> - 页面过渡期来源页与目标页两棵树同时存活，于是两棵大量消费 `MaterialTheme.colorScheme` 的树
>   逐帧一起重组 / 重绘。
>
> 单变量证据：只把主题过渡从 480ms 改成 0ms，四个方向 / 进程的 p50 改善 6.4%–21.9%（H1，最稳定项）；
> 只去掉页面过渡，改善 5.7%–18.5%（H2）。而只把 blur 从 48dp 改为 0 仅 2.1%–9.5% 且不稳定（H3，排除为主因）。

当时的修复（ADR-0033 v1.6）引入 `TabTransitionThemeTargetCoordinator`，在过渡 running 期间冻结主题目标。
但其适用范围写死为**平级顶层 tab fade**，ADR 原文明确排除：

> 「该规则只作用于平级顶层 tab fade；同一 tab 内推荐图/封面 seed 变化及 **NavDisplay 栈内 push/pop** 仍沿用原语义。」

而 ADR-0033 §4 同时写明：

> 「同一标签栈内 push / pop = `NavDisplay` 内建 `transitionSpec` / `popTransitionSpec` 横向滑动，
> **过渡期来源页 + 目标页同时出图**。」

两页同时出图 → H1×H2 的乘法机制对栈内滑动**同样成立**，只是当时未纳入门控范围。媒体库 → 详情、
媒体库 → 分区浏览正是栈内 push，故一直没被 v1.6 覆盖。

触发时机确凿：
- 进详情：详情封面取色成功 → `sceneSeed` 变化 → 480ms 全色板动画，与 300ms 滑动重叠。
- 进分区浏览：`LibraryBrowse` 不在场景路由集合内，`App.kt` 在路由一变就把 `sceneSeed` 清空
  （`if (!currentSceneDynamicEnabled) sceneSeed = null`）→ 立刻起 480ms 动画回全局色板，与滑动完全重叠。
- 返回媒体库：媒体库 hero 图命中内存缓存、取色很快，同样落在 pop 滑动期内。

补充说明：`graphicsLayer` 平移一棵**静态**子树本身是 GPU 廉价操作。真正贵的是子树每帧失效，
而失效正来自上述全色板动画。这也是为什么 H3（blur 半径）不是主因。

## Fix

把 v1.6 的门控从「顶层标签 fade」扩展到「一切页面过渡」，复用上一提交已引入的 `PageTransitionRegistry`：

- `App.kt` 主题目标门控：`transitionRunning = tabTransitionRunning || pageTransitions.running`。
- 该登记表已同时收集：顶层标签淡入淡出（app-shell 登记 `tabTransitionRunning`）与栈内 push/pop 横向滑动
  （各条目在 `entryProvider` 包装内读 Nav3 的 `LocalNavAnimatedContentScope.transition` 就地登记——
  壳层拿不到 `NavDisplay` 内部那个 `Transition`）。
- 协调器更名 `TabTransitionThemeTargetCoordinator` → `PageTransitionThemeTargetCoordinator`，**逻辑一行未改**，
  只是名字不再谎称「只管标签」。

### 为什么仍显式或上 `tabTransitionRunning`

登记表经 `DisposableEffect` 生效，比读到它的那次组合**晚一帧**。标签互切时目标色与切换同帧变化
（`activeTab` 一变，`currentSceneDynamicEnabled` 随之变化并清 `sceneSeed`），差这一帧就会先提交新目标、
动画照跑，门控失效。栈内滑动无此风险：新页要等数据 + 图片 + 取色才上报 seed，早已过了首帧。
故顶层那一路保留直读，栈内那一路只靠登记表。

## Added Branch

- 触发条件：任一页面过渡（顶层标签 fade / 栈内 push/pop 滑动）running。
- 目的：让 480ms 全色板动画与「两棵 live 页面树」错峰，消除已实测的乘法成本。
- 影响范围：仅「何时把最新场景主题目标交给既有 480ms 动画」。480ms 时长、色板内容、`sceneSeed`
  上报与 latest-wins、ADR-0031 的加载态 / 取色失败保留规则、毛玻璃与全部功能开关都不变。
- 正常路径：过渡 idle 时目标变化仍立即提交（如同一页内推荐区翻页换封面色），与此前完全一致。
- 中间目标不排队、不补播：过渡期内 seed 连变只提交结束时的最新值。

## No Added Limit

未新增任何超时、上限、截断、重试限制或降级。门控的开始与结束条件全部来自真实 `Transition` 的
running / idle，没有 delay、轮询或计时推测。

## Verification

- 新增 `shared/app-shell/src/desktopTest/.../StackTransitionThemeFreezeDesktopTest.kt`（2 例）：
  用真实 `NavDisplay` + 与 `App.kt` 同构的条目包装驱动一次栈内 push，断言
  - 滑动进行中上报新种子 → 主题目标保持不变；滑动结束后才提交；
  - 滑动期内种子连变两次 → 只提交最后一个，不补播中间目标。
  - 测试显式断言前置条件「滑动已开始且登记已生效」，避免因帧数猜错而静默地什么都没测。
  - 反向验证：把门控条件改成恒 false（即 v1.6 对栈内滑动的行为），两例立即失败
    （`expected:<[library-seed]> but was:<[library-seed, details-seed]>`）。
- `PageTransitionThemeTargetCoordinatorTest`（4 例，随更名迁移）仍全绿。
- 已运行 `.\gradlew.bat --continue :shared:app-shell:allTests :shared:ui:foundation:desktopTest
  :shared:feature:library:allTests :shared:feature:details:allTests` 与三端 app 编译：
  编译全部通过；测试失败仅剩两处**既有失败**（本次未触碰其生产代码）：
  - `ResolveColorSchemeTest` 4 例；
  - `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh` 1 例。
- **未做真机帧率复测**：归档调查的四组合探针（真实 `ComposeWindow` + JFR + 拉丁方）在收尾时已随临时
  probe 一并删除，本次未重建。本修复的机制正确性由上述测试锁住，**实际流畅度需你在真机目视确认**。

### 测试覆盖边界

新测试验证的是「登记表 + 协调器」这对 seam 接起来的行为，它**不验证 `App.kt` 确实把两者接上了**
（那需要组合整个 `App()`）。App.kt 那一行的正确性靠代码评审与真机验收。

## 顺带修正的一处错误记录

我的记忆里记着 2026-08-02 在 `fix/navigation-back-loading-flash` 分支做过三项启动期掉帧修复：
Coil 内存缓存改 96 MiB 固定上限、`run` 加 `-XX:+UseG1GC -XX:MaxGCPauseMillis=8`、桌面端改淡入淡出。

用 `git log -S` 在**全部 ref** 上搜索 `MaxGCPauseMillis` / `96L * 1024` / `useSlide`，结果均为空——
这三项**从未提交进任何分支**。当前 `App.kt` 仍是 `maxSizePercent(imagePlatformContext, 0.25)`，
`app/desktop/build.gradle.kts` 的 `JavaExec` 无 GC 参数，`NavDisplay` 仍无条件横向滑动。该记忆已按此更正。

## 尚未处理的次级项（按杠杆排序）

本次按「先只做主题门控、再实测」的决定，只改了主因。以下经本次代码审计发现、**未改动**，留待有帧数据后再定：

1. `TopAddedPaddingValues`（`YanamixNavigationScaffold.kt`）是普通 class 且**没有 `equals`**，
   按身份比较 → 每次重组都是新实例 → 页面 content lambda 永远无法被 Compose 跳过。加个 `equals`
   即可让整页可跳过，无 UX 影响。
2. `LocalNavigationFrosted` 是 `staticCompositionLocalOf`，却持有**每帧变化的 `alpha`**；`frostedAlpha`
   还在 scaffold 顶层被读取。进出毛玻璃的 220ms 期间会让整棵壳 + 两棵页面树逐帧重组。改为持有
   `State<Float>`（与同文件的 `FrostedPageBackground` 已有做法一致）即可。
3. `recommendationHeroBottomFadeModifier` / `detailsHeroBottomFadeModifier` 在 `drawWithContent` 里
   **每帧新建 `Brush`**，且叠了 `CompositingStrategy.Offscreen`（离屏缓冲区约等于 hero 尺寸）。
   同文件的 `RecommendationHeroEdgeGradient` / `DetailsHeroEdgeGradient` 已经是正确写法
   （`drawWithCache` 缓存 brush），照抄即可。
4. `MediaPoster` / `ContinueWatchingCard` / 详情页四种卡片 / `LibraryBrowserScreen` 网格单元
   **无条件**开 `CompositingStrategy.Offscreen`，即便 `imageScale == 1f` 静止态也开。一屏几十个
   独立 GPU render target。改为仅在缩放动画进行中开启。
5. 记忆里那三项未落地的修复（Coil 缓存上限、G1 参数、桌面端改淡入淡出）。后两项分别是开发期参数与
   产品 UX 决策，需你拍板。
