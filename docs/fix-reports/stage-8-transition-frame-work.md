# Stage 8 修复报告：页面过渡动画开始后的持续帧内工作

> **总账入口**：本轮「页面切换掉帧治理」的现状台账与全部未完成项见
> [`stage-8-page-transition-jank-ledger.md`](stage-8-page-transition-jank-ledger.md)。

- 日期：2026-08-23
- 分支：`perf/page-transition-jank`（2026-08-24 从 `ui-quickfixes` 分出，分界点 `9593f984`（含）；`ui-quickfixes` 已重置到 `ba80d9d4`。理由：本轮已远超 quickfix 范围，且树内仍有不可发布的临时实验装置，而分界点之前那 5 个真正的 quickfix 现在就能独立合入）
- 相关 ADR：ADR-0033 v1.7（栈内过渡的主题门控）、ADR-0050（毛玻璃背景可读性）、ADR-0030 v1.12（图片渲染承载）

## 一、问题拆分（本轮的口径基础）

原先把「页面切换掉帧」当成一个问题，导致用 B 的数据去证 C、又用 C 去解释 B。本轮起明确拆开：

| 编号 | 定义 | 本轮范围 |
|---|---|---|
| **B** | 过渡 `[fraction > 0, settled]` 区间内的**持续**掉帧 | ✅ 本轮目标 |
| **C** | 过渡启动**前**目标页一次性 cold measure/layout 的单次 latency | ❌ 本轮不动，见 §六 |

首要目标由「移除 destination cold composition」正式改为 **「消除 transition 已开始后的持续 UI 线程帧内工作」**。

### 为什么放弃原定的 prepare→commit 两阶段方案

对 `navigation3-ui:1.0.0-alpha05` / `navigation3-runtime:1.0.0-rc01` 反编译核对后确认：

- `backStack.add(key)` 的当帧只**构造** `NavEntry`，`AnimatedContent` 的 target 仍是旧 Scene，新页 `Content()` **不执行**。
- `LaunchedEffect(scene) { transitionState.animateTo(scene) }` 在 `animateTo` 内部挂起于
  `waitForCompositionAfterTargetStateChange()`，直到 `composedTargetState == targetState`。
- 新页 `Content()` 在**次帧**首次执行，动画首帧被这次组合**门控**在后面。

即：框架本来就是「先组合完，再启动动画」，destination 的首次 composition **已经不在动画关键路径上**，它表现为「点击后、动画开始前的一次长帧」。原方案要建的两阶段生命周期，框架已经具备等价语义。

另有两条独立证据支持放弃：Nav3 两个 jar 内**不存在**任何 precompose / prefetch / `PausableComposition` / `SubcomposeLayout` 钩子；且相位拆分显示瓶颈在 measure/layout（约 82%）而非 composition，「预先 compose」本就打不中要害。

## 二、量化口径

新增探针 `shared/app-shell/src/desktopTest/.../PageTransitionFrameCostProbeTest.kt`。

- `mainClock.autoAdvance = false`，虚拟时钟按测试节拍前进，动画帧与测量帧一一对应。
- 每帧 = `advanceTimeByFrame()` + `waitForIdle()`，计时覆盖这一对。单帧数字含义是「让这一动画帧彻底稳定所需的 UI 线程工作」，含该帧触发的主线程 effect，**不含**后台线程工作。
- 图片走测试侧 `ImageLoader`，不发网络：`failFastImageLoader`（瞬时失败）与 `succeedingImageLoader`（瞬时返回 1×1 纯色图、`dataSource = NETWORK`、禁内存/磁盘缓存）。生产组合树照常建立，帧内不混入 DNS/IO 等待。
- 计数挂在页面内容根节点上（测试侧 `Modifier.layout` / `drawWithContent`，不改生产代码）：条目内容 composable 调用次数、根节点测量次数、根节点绘制次数。
- 另采样 **Interceptor 应答的图片结果数**（加载器线程，`AtomicInteger`）与 **GC 次数/耗时**（`GarbageCollectorMXBean`）——用于判定异步级联是否真的落在窗口内，以及是否造成 GC 停顿。
- 绝对毫秒跨机器不可比（JIT / 无 GPU present 的 headless skiko）。**判读以计数与相对变化为准**，帧预算仅作参照：60Hz 16.67ms、165Hz 6.06ms。

被测组合是最重的真实场景：真 `YanamixNavigationScaffold`（毛玻璃）+ 真 `NavDisplay` + 真 `LibraryScreen`（10 页推荐 + 12 条继续观看 + 5×15 分区 rail，全部带图片 URL），push 时同步把毛玻璃图源置空（复刻 app-shell 对非毛玻璃路由的行为），使 220ms 整窗淡出压在滑动上。

## 三、缺陷 A：毛玻璃逐帧重组整页（已修）

### 根因（三个独立泄漏口，同一件事）

导航壳在**组合期**读逐帧的毛玻璃 alpha。

1. **主因**：`LocalNavigationFrosted` 是 `staticCompositionLocalOf`，却持有裸 `Float` alpha。静态 CompositionLocal 一旦换值就**无条件重组整棵子树、绕过一切 skip** —— 页面内容树因此每帧重组一次。
2. 壳函数体顶层 `val frostedAlpha by frostedAlphaState`，两个容器底色吃它 → 整个壳（含 `Scaffold` / `Row` / `BoxWithConstraints` 子组合 / 内容面板 `Surface`）每帧重组。
3. `TopAddedPaddingValues` 未实现 `equals`。`PaddingValues` 被标注 `@Stable`，Compose 用 `equals` 判参数是否变化；引用相等使页面内容 lambda **永远无法 skip**。

### 改法

- `NavigationFrostedContext` 改持 `State<Float>`，且对象由 `remember(frostedAlphaState, frostedSidebarScrimAlpha)` 稳定持有 —— 静态 local 的值跨帧同一实例，不再触发子树重组。
- 所有连续量搬进**绘制期**：`Scaffold` 容器底色、内容面板遮罩、侧边栏底色与磨砂遮罩、侧边栏选中项容器、`navigationOverlaySurface`，全部改由 `Modifier.drawBehind` 读 `State`；背景层 alpha 改在 `graphicsLayer` block 内读。
- 阶跃判定走 `derivedStateOf`（`frostedVisible`、侧边栏 `frosted`）：逐帧只重算不通知。
- `TopAddedPaddingValues` 补 `equals`/`hashCode`。

### 视觉等价性处理（值得单独记录的两处）

底色从组件参数搬到绘制期后，Material3 的 `contentColorFor(containerColor)` 拿不到原输入，故**显式复现其逐态结果**：

- `Scaffold` / 内容面板：非毛玻璃态 `containerColor` 恰为 `colorScheme.background` → `onBackground`；毛玻璃态底色带 alpha、色板无匹配项 → 回退 `LocalContentColor`。
- 侧边栏 `Surface`：同理 `onSurface` / `LocalContentColor`。
- 侧边栏 `tonalElevation` 原式 `1.dp * (1 - a)` 在 `a > 0` 时**本就不生效**（Material3 仅当 `color == colorScheme.surface` 时套抬升色，带 alpha 的底色不等于色板项），故改为 `a == 0 ? 1.dp : 0.dp`，逐态等价。
- 侧边栏底色的 `drawBehind` 必须排在磨砂 `drawBehind` **之后**：① 落在 `.clip(sidebarFrostedShape)` 内部（否则底色盖掉内容面板圆角切口）；② 画在磨砂遮罩之上（原实现中 caller modifier 的遮罩在 Surface 自身底色之下）。
- 内容面板底色必须画在 `Surface` **内部**（包一层 `Box`）：`Surface` 的 `.clip(shape)` 只作用于其内容，画在外层 modifier 上会漏出方角。

### 实测：before / after

壳层单测 `NavigationScaffoldContentRecompositionProbeTest`（220ms 毛玻璃淡入/淡出期间页面内容 composable 调用次数）：

| | before | after | 阈值 |
|---|---|---|---|
| 淡出 | 15 | **1** | 5 |
| 淡入 | 15 | **1** | 5 |

完整 transition（`PageTransitionFrameCostProbeTest`，30 帧窗口）：

**push：媒体库 → 子页（同时毛玻璃淡出）**

| 指标 | before | after |
|---|---|---|
| 页面树 composition 次数 | **31** | **5** |
| 逐帧形态 | 前 16 帧稳定 **2/帧** | 前 3 帧 1/2/2，其后**全 0** |
| 帧耗时 p50 | 28.86 ms | **11.59 ms** |
| p95 | 69.74 ms | **45.07 ms** |
| p99 | 79.80 ms | **46.33 ms** |
| worst frame | 80.74 ms | 82.41 ms |
| 根节点 measure / draw | 1 / 1 | 1 / 1 |

**pop：子页 → 媒体库（同时毛玻璃淡入）**

| 指标 | before | after |
|---|---|---|
| composition 次数 | **30** | **4** |
| p50 | 13.06 ms | 11.68 ms |
| p95 | 49.39 ms | **29.58 ms** |
| p99 | 50.57 ms | 62.59 ms |
| worst | 60.20 ms | 70.85 ms |

「2/帧」恰是**两棵 live 页面树**（离场 + 进场）各一次，且持续 16 帧 ≈ 220ms 毛玻璃淡出时长 —— 与机制完全吻合。这与归档 08-19 的「逐帧 CompositionLocal 更新 × 两棵 live 页面树」是同一类根因，只是那次查的是主题色板、这次是毛玻璃 alpha。

`measure` / `draw` 前后都是 1：横向滑动由 `graphicsLayer` 平移，图层内容不重录，本来就不产生逐帧测量/绘制 —— 印证「贵的是子树每帧失效，不是平移本身」。

## 四、缺陷 B 第 2 项：异步级联（结论为**否**）

判定标准（用户口径）：后台 coroutine / 网络 / 图片预热本身不算问题，必须证明其**结果**在动画窗口内造成 snapshot 失效、recomposition、measure/layout、draw、allocation 或 GC。

对照实验：同一 push 场景，只换 `ImageLoader`，让上百个图片请求在过渡窗口内陆续成功。

| | fail-fast（对照） | 全部成功（实验） |
|---|---|---|
| 窗口内图片结果数 | 12 | **112**（分布在第 3–18 帧，每帧 12–18 个） |
| 页面树 composition | 5 | **5** |
| 根节点 measure | 1 | **1** |
| 根节点 draw | 1 | **1** |
| GC | 0 次 / 0 ms | **0 次 / 0 ms** |
| 帧耗时 p50 | 10.5 ms | 16.32 ms |

**结论：112 个图片结果落在窗口内，未造成任何额外的页面树重组、重测或重绘失效，也未触发 GC。** 按既定判定标准，异步级联**不构成缺陷 B 的成因**。

唯一变化是壁钟 p50 上升约 6ms。它来自 `waitForIdle()` 泵完这上百个请求的主线程续体；按用户明确的口径，在拿不到帧相位工作证据的情况下**不得**把它计入过渡关键路径 —— 而这里确实拿不到。

**本探针测不到的残留**：1×1 纯色图不做真实解码，故**测不到真实位图解码的分配压力**。归档 JFR 已记录过该通道（探针期 58 次 GC pause、总 179ms、p95 7.42ms、最大 37.5ms），属既有「GC 分配压力」路径，用户此前已选择暂缓，本轮不改变该决定。

## 五、P1：`AsyncMediaImage` 迁出 `SubcomposeAsyncImage`（已实施）

### 依据

`SubcomposeAsyncImage` 引入 `SubcomposeLayout` 的唯一职责是「按布局约束解析请求尺寸」。但 ADR-0030 v1.10 起本项目所有请求固定 `size(Size.ORIGINAL)`（源已是服务端按类型限尺寸的缩略图，解码后由 Skia 在绘制期高质量缩小），该职责**不成立** —— 那层子组合纯属每张图额外的子组合与独立测量通道。

### 改法

`key(identity, retryNonce) { rememberAsyncImagePainter(request) }` + 按 `painter.state` 就地分支：

- `Success` → `Image(painter, modifier, alignment, contentScale, alpha)`（`alpha` 仍由原 `Animatable` 驱动，`PendingWhenVisible` 淡入语义不变）
- `Error` → `Box(modifier) { errorContent ?: 占位 }`
- 其余 → `Box(modifier) { loadingContent ?: 占位 }`

`onSuccess` / `onError` 副作用改由 `LaunchedEffect(painter.state)` 驱动（原为组件回调），失败计数、退避重试、terminal error 判定、`onImageLoaded` 全部保持。占位仍包一层带 `modifier` 的 `Box`：原先占位落在承载 `modifier` 的外层子组合盒子里，裸调会让靠 `modifier` 定尺寸的调用点塌成 0 尺寸。

顺带收敛了一处既有不一致：内存命中分支**一直**是裸 `Image(painter, modifier)`，与未命中分支的子组合盒子（含 `clipToBounds` 差异）行为不同。现在两条分支承载统一。

ADR-0030 已加 v1.12 修订记录，并在正文对应两处插入版本标注。

### 实测：before / after

| 场景 / 指标 | before（Subcompose） | after（无子组合） |
|---|---|---|
| **push（fail-fast）** p50 | 12.28 ms | **7.62 ms** |
| p95 | 39.73 ms | **28.56 ms** |
| p99 | 43.48 ms | **33.12 ms** |
| worst | 64.82 ms | **44.48 ms** |
| 稳定期尾帧 | 8.3–12.3 ms | **6.2–7.1 ms** |
| **push（图片全成功）** p50 | 20.09 ms | **15.66 ms** |
| p95 / worst | 40.35 / 86.1 ms | 42.52 / 96.29 ms |
| **pop** p50 | 11.27 ms | **10.67 ms** |
| p95 / worst | 23.66 / 45.45 ms | 30.04 / 56.31 ms |
| 计数（三场景） | 5 / 1 / 1 | **5 / 1 / 1**（不变） |

**判读**：fail-fast push 是噪声最低的一组，逐帧序列**每一帧都更低**，可判为真实收益（p50 −38%、worst −31%）。另两组 p50 改善但 p95/worst 落在噪声内，**单次运行不足以定论**，需多次重复才能判定。计数不变符合预期 —— 这是降本，不是去失效，因此它**不改变**缺陷 B 的结论。

## 六、剩余问题

1. **修复后过渡期仍有 28–46 ms/帧，但已不是 composition**。页面根的 composition/measure/draw 全为 0，剩余在绘制期：整窗 48dp `blur` 层 + 两棵树合成。淡出结束后立刻回落到 6–9 ms，边界干净。**headless 软件光栅化会显著夸大 blur 成本**，真机 GPU 上是一个 shader pass —— 这条必须真机确认才能定性，不据此数字动 blur。
2. **缺陷 C（worst frame）未动**，前后基本持平。它是点击后、动画启动前那一次 cold measure/layout。按约定，只有 1–3 完成后动画已稳定、而该单次 latency 仍达可感知程度时，才重启 C 的结构性优化。
3. **`movableContentOf` / `runtime-retain` 调研已完成并归档**（见 §七），本轮不据此改导航架构。
4. **未做真机验收**：60Hz / 120–165Hz、Android、多级返回栈累积、真实网络快慢/失败等验收项，本环境无法覆盖（无法常驻挂 profiler）。机制正确性已由单测钉住，真实流畅度须真机目视确认。
5. 既有审计项仍未修：两处 hero 底部渐变在 `drawWithContent` 内分配 `Brush`；卡片无条件 `CompositingStrategy.Offscreen`。
6. **既有失败测试与本轮无关**（全部已用 `git stash` 撤下本轮两个生产文件后复跑、结果一致确认）：
   - `ResolveColorSchemeTest` 4 例（`LightColorScheme.background` 期望 0.972549 实际 0.9411765）
   - `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh` 1 例
   - `CachingMediaRepositoryTest` 3 例（陈旧刷新，既有 flaky）
   - `DanmakuHostStateTest.rolling_danmaku_entersOnDifferentTracks` 1 例
   - `PlayerSettingsScreenDesktopTest` 2 例
   本轮 `allTests` 除上述 11 例外全部通过。

## 七、归档：precompose / movableContent 语义（不据此改架构）

对 `androidx.compose.runtime:runtime-desktop:1.11.2`、`org.jetbrains.compose.ui:ui-desktop:1.11.1`、`foundation-desktop:1.11.1` 反编译核对：

- **`SubcomposeLayoutState.precompose` 的成果是会被复用的**，条件是 `subcompose(slotId, content)` 必须传**同一个 lambda 实例**：`LayoutNodeSubcompositionsState.subcompose` 的判定是 `contentChanged = nodeState.content !== content`，同实例且无 invalidation 时**一行都不跑**，直接沿用已建好的 composition / slot table / LayoutNode。`LazyLayoutItemContentFactory` 缓存 lambda 正是为此。
  **更正**：本轮早先的 spike 测出「precompose 无收益」，是因为每回合都新建 lambda 字面量，命中 `contentChanged = true` 分支 —— 实验设计错误，不是 API 不复用。
- `premeasure(index, constraints)` 会真实提前 measure+layout。
- `createPausedPrecomposition` + `PausedPrecomposition.resume/apply` 可时间切片，是稳定 API（无实验注解），当前唯一使用者是 LazyLayout 预取。
- `LazyLayoutPrefetchState` **不能**在 `LazyLayout` 外使用（`prefetchHandleProvider` 为 internal，缺失时静默退化为 `DummyHandle`）。
- `movableContentOf` **保住** composition + `remember` 状态 + 节点身份（跨 composition 亦可，需同一 `Recomposer`、且移除与插入配对在同一帧内），但**保不住 measure/layout** —— 移动会 detach/attach 修饰符节点链并强制整棵子树重测。若源 `SubcomposeLayout` slot 是被 `dispose()` 而非重组掉，其中的 movable content 会被销毁而非移动。
- `runtime-retain` 保留的是**值**而不是 composition，且在桌面端默认是 no-op（`RootNodeOwner` 返回 `ForgetfulRetainedValuesStore`）。

## 八、改动清单

生产代码：

- `shared/ui/foundation/.../component/YanamixNavigationScaffold.kt`：缺陷 A 全部改动（静态 local 持 State、连续量入绘制期、阶跃量 `derivedStateOf`、`TopAddedPaddingValues.equals`、内容色显式复现）。
- `shared/ui/foundation/.../image/AsyncMediaImage.kt`：迁出 `SubcomposeAsyncImage`。

测试（探针，只打印不断言阈值，供修复前后对比）：

- `shared/app-shell/src/desktopTest/.../PageTransitionFrameCostProbeTest.kt`（新增，3 个变体）
- `shared/ui/foundation/src/desktopTest/.../NavigationScaffoldContentRecompositionProbeTest.kt`（补打印计数，保留阈值断言）

**删除**两个本轮早先写的探针，避免留下错误口径的雷：

- `DestinationPrecomposeSpikeTest`：实验设计错误（每回合新建 content lambda，必然命中 `contentChanged` 分支），其「precompose 无收益」的结论已在 §七 更正并归档。
- `LibraryScreenCompositionCostProbeTest`：口径把 `waitForIdle()` 内的异步 effect 沉降算进「组合成本」，正是本轮否定的量法；同一地面已由 `PageTransitionFrameCostProbeTest` 以正确口径覆盖。

文档：

- `docs/adr/0030-...md`：v1.12 修订 + 正文两处版本标注。
- 本报告。
