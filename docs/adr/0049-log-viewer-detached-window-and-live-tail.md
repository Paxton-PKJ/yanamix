# ADR 0049: 日志查看器弹出为独立窗口 + 日志实时追加

- 状态: 已接受
- 日期: 2026-08-18
- 相关: ADR-0048（日志标签体系）、ADR-0020（桌面窗口职责边界）、ADR-0041（可见性边界）、ADR-0033（Nav3 导航）、`docs/stages/stage-8-ui-navigation-plan.md`、`docs/architecture/01-navigation-map.md`

## 背景

用户要求：桌面端日志查看器可弹出为独立窗口，使**应用运行时能边操作边实时查看日志**。

现状（ADR-0048 落地后）阻碍此需求的两点：

1. **不是实时。** `LogViewerStateHolder` 用 `AUTO_REFRESH_INTERVAL_MS = 2_000L` 轮询，每轮 `readRecentLogs(maxCount = 2000)` 全量重读 + `buildLogTree` 全树重建。`LogStorage` 只有 suspend 拉取式接口，没有任何可订阅的变更通道，故「实时」在数据侧无从实现。
2. **只有主窗口内的路由页。** 日志查看器是 `AppRoute.LogViewer` 子页（`App.kt` `entry<AppRoute.LogViewer>`），与被观察的操作**互斥**——要看日志就得离开正在操作的页面，恰好使「边操作边看」不可能。

有利条件：

- `shared/feature/log-viewer` 是纯 `commonMain`，依赖只有 `platform.api` + `ui.foundation` + Compose，**不碰 Koin、navigation3、app-shell**；`LogViewerStateHolder` 是普通类，构造参数仅 `LogStorage` + `CoroutineScope`。页面本体原样即可在任意 Compose 窗口内渲染。
- 第二窗口已有既有范式：`DesktopPlayerOverlayWindow.kt` 在主窗口组合树内 compose 了第二个 `Window`。因其长在同一棵组合树上，**自动继承 Koin 容器、主题与 CompositionLocal**——该窗口内 `AsyncLogoImage` 能正常加载图片（依赖只在 `App.kt` 提供过的 `LocalImageLoader`）即为实证。
- `YanamixApp` 的形参本身就是「窗口级副作用」的既有抽象槽位（`windowOverlay` / `onPlayerFullscreenChanged` 等），符合 ADR-0020「`app/desktop` 不把 desktop window API 泄漏到 feature」。

## 决策

### 1. 数据侧：`LogStorage` 增加变更订阅流，查看器改为实时追加

`LogStorage` 新增 `val changes: Flow<Unit>`，`InMemoryLogStorage` 在 `append` / `clearAllLogs` 后发射。

- **发信号而非发条目**：查看器渲染的是由全量条目派生的两级树，单条增量无法局部更新——一条新日志可能并入既有操作节点并改变其状态码/来源汇总（`finalHttpStatus` 取最晚状态码、`imageSourceSummary` 为全节点计数），也可能新开节点。发信号、由消费方按自身筛选条件重读，语义最简单，也不会与 `readRecentLogs` 的筛选/上限口径分叉。
- **「订阅即得一次」写进契约**（`replay = 1` + 构造时预置一条）。消费方总需要一次「补上订阅之前已有内容」的全量读取；若让消费方自己在订阅前先读一次，「读完」与「订阅上」之间就存在窗口，期间写入的日志所发的信号会因当时尚无订阅者而丢失——那条日志要等下一条无关日志到来才显现，空闲应用上可能就是永远不显现。把首次信号并入本流即从根上消除该窗口，消费方只需 `collect` 一处逻辑。
  - 注：本项是评审阶段修正的。初版让消费方「先读、后 collect」，被新增测试 `catchUpReadHappensAfterSubscribing` 抓出；改用 `onStart { emit(Unit) }` 仍不成立（`onStart` 在上游订阅建立之前发射），最终把语义下沉到存储侧才真正消除。
- **写日志路径永不阻塞**：`onBufferOverflow = DROP_OLDEST` + `tryEmit`。日志写入不能因「无人消费得够快」而挂住——绝大多数时间没人在看日志查看器。丢弃的只是重复的「该刷新了」提示，条目本身已在 buffer 内。
- 发射在 `mutex` 之外：订阅者收到信号会立刻回来 `readRecentLogs`（同一把锁），锁外发射语义更干净。

`LogViewerStateHolder` 的轮询循环改为订阅 `logStorage.changes`，门控条件（`autoRefreshEnabled && visible`）与 `collectLatest` 结构保持不变。

- **读取 + 建树移出 UI 线程**：新增私有 `readContent(filterLevel)` 作为 `load` / `refreshSilently` / `filterByLevel` 的唯一实现，内部 `withContext(workDispatcher)`（默认 `Dispatchers.Default`）。Holder 的作用域派生自壳层 `rememberCoroutineScope()`，其 dispatcher 在桌面即 AWT EDT；而每次刷新都要拷贝 2000 条、两级分组、逐节点排序聚合并重建整个 `LogNode` 图，改为实时追加后这件事最快每 150ms 一次（旧轮询 2 秒一次）。若留在 UI 线程，恰好把「置顶看日志 + 操作主窗口」这个核心场景做成主窗口掉帧——而主窗口操作本身正是日志的来源。`workDispatcher` 可注入，供测试用 `runTest` 的调度器控制完成时机。
- **非 Content 态走 `load()` 而非 `refreshSilently()`**：后者在非 Content 态直接 return，若只调它，一次早期加载失败会把查看器永久钉在错误页上——独立窗口复用长生命周期 Holder，用户连关窗重开都救不回来。

**新增节流常量 `REFRESH_COALESCE_WINDOW_MS = 150L`**（按 AGENTS.md「新增长度/超时/上限」要求单独说明）：

- 触发条件：每次处理完一个变更信号后等待该时长，期间的信号由 SharedFlow 合并为一条。
- 目的与依据：每次刷新都是「重读全量 + 全树重建」，而一次页面加载会并发数十个图片请求 → 上百条日志在数百毫秒内涌入，逐条重建纯属浪费。
- 影响范围：仅决定刷新快慢。不丢日志、不截断内容、不让任何操作失败。**新日志可见延迟上限从旧轮询的 2000ms 降到 150ms**；但须同时看到另一面——重建频率上限被抬高约 13 倍，这正是上面「移出 UI 线程」成为必要配套的原因。

### 1b. 贴顶跟随：列表在顶端时新日志必须继续贴顶

新日志插入列表**头部**（`buildLogTree` 按时间倒序，最新在前），而 `LazyColumn` 以 key 锚定「当前首个可见项」——插到它前面的内容把它往下推，视口相对那条旧项不动。结果是列表自己往下滚、新日志被顶到视口上方（实测**压根不进入组合、完全看不见**），与「实时追加」的语义正相反：用户明明停在顶端，却看不到最新的日志。

做法：`LazyColumn` 持有 `rememberLazyListState()`，顶端节点 key 变化时若 `followTop` 为真则 `scrollToItem(0)`。

- **`followTop` 只在用户滚动停下时重新判定**，不能直接读当前的 `firstVisibleItemIndex`：插入头部会先把该索引从 0 顶到 1（锚定旧项），等 effect 跑到时已读不出「原本贴顶」这个事实——这是本次第一版实现的真实失败原因，被测试抓出。改以「滚动结束时是否停在顶端」（`isScrollInProgress` 转 false 的时刻）为准，插入引起的索引位移（非用户滚动）便不会误清该标志。
- **用户向下翻看历史时不打断他**：`followTop` 为假则不滚。这既是日志/聊天类列表的通行行为，也避免「翻历史时每来一条日志就被弹回顶部」——那比原 bug 更难用。
- 用 `scrollToItem` 而非 `animateScrollToItem`：日志可能密集到达，逐次动画会持续抖动。
- 列表项 key 从内联 lambda 提取为顶层 `logNodeKey(node)`：贴顶判定与列表本身必须同一口径，否则会出现「换了顶但不滚」或反之。

### 2. 交互模型：可弹出 / 可收回（detach），桌面独占

```
【桌面端】
设置页 → 日志查看器 → 主窗口内日志页（顶栏首位有「弹出为独立窗口」按钮）
  ↓ 点弹出
主窗口退回设置页 + 独立日志窗口开启
  ↓ 此时再点设置页「日志查看器」
聚焦已有独立窗口（不开页面、不开第二个窗口）
  ↓ 关闭独立窗口 =「收回」
下次从设置进入 → 又是主窗口内页面

【移动 / TV】无弹出按钮，永远是主窗口内路由页面
```

- **弹出后主窗口退回设置页**（`nav.goBack()`）：同一份日志同时在两处渲染没有意义，且页面留在栈里会让「再点设置入口」的语义变含混。
- **关闭窗口不自动跳回日志页**：用户关窗的意图是「看完了」，而非「把它放回主窗口继续看」。
- **按能力显隐**：平台不提供独立窗口能力时（Android / TV）弹出按钮整体不显示，镜像 `SettingsScreen.onNavigateToPlayerBackend` 的既有口径。
- **导航契约不变**：`AppRoute.LogViewer` 仍是三端通用的子页路由，没有平台分叉。ADR-0006 曾把「多窗口」列为自有导航模型的风险点——本方案把独立窗口置于导航模型**之外**（不入任何标签栈、不是路由），故该风险未被触发。

### 3. 职责切分：状态留在 common，开窗留在平台

新增契约 `shared/app-shell/.../DetachedLogWindow.kt`：

```kotlin
typealias DetachedWindowRenderer = @Composable (DetachedWindowSpec) -> Unit

class DetachedWindowSpec(
    val title: String,
    val alwaysOnTop: Boolean,
    val focusRequest: Int,
    val onCloseRequest: () -> Unit,
    val content: @Composable () -> Unit,
)
```

- **状态（是否弹出、标题、置顶、聚焦请求）由 app-shell 持有**，平台侧是纯渲染器。「单实例」由此天然成立——app-shell 最多渲染一个，平台无需维护窗口注册表，也不会出现两处状态不一致。这是本决策相对「命令式 show/dismiss/isOpen 注册表」方案的关键取舍。
- `focusRequest` 用**自增计数**而非布尔量：聚焦是一次性动作而非状态，布尔量需要复位、且会漏掉连续两次请求。
- `DetachedWindowSpec` 用 **`data class`**：平台渲染器以它为参数，若无 `equals` 则参数比较退化为引用相等，而调用方每次重组都新建实例 → 渲染器永不可跳过 → 第二个窗口的整棵内容树跟着主窗口的重组频率（含主题过渡动画的每一帧，`animateColorSchemeAsState` 会让 `AppShell` 按帧重组 480ms）重建。调用点另用 `remember` 记忆该实例。
- 窗口创建实现在 `app/desktop/.../window/DesktopDetachedWindow.kt`（遵守 ADR-0020）；页面内容实现在 `shared/feature/log-viewer/.../DetachedLogViewerContent.kt`（feature 层不接触任何 desktop window API）。
- **Holder 惰性创建 + `SupervisorJob` 隔离**：仅在真正弹出过窗口后才建（其 `init` 会立刻读 2000 条 + 建树并启动常驻协程，无条件创建会让从未打开日志窗口的用户白付这份代价），且作用域必须自带 `SupervisorJob(parent)`——直接复用 `appScope` 的 Job 会让此 Holder 内任一协程失败顺着 `appScope` 取消**所有**页面 Holder，把局部故障放大成「界面正常但点什么都不再加载」的僵尸应用。与 `entryHolder` 同口径。
- **调用点放在图片 `CompositionLocalProvider` 之内**：日志查看器今天不渲染图片，但该契约是通用的，下一个放进独立窗口的页面若拿到默认 `LocalImageLoader = null` / 未认证的 identity resolver，会静默降级成图片不显示或 401，且其请求日志丢失页面归属。

### 4. 独立窗口的具体行为

- **默认置顶，窗口内可切换**（标题行的图钉按钮）。默认置顶是核心诉求所决定的：不置顶会被主窗口盖住，等于没弹出。用 Compose `Window(alwaysOnTop = ...)` 参数（即映射到 AWT `setAlwaysOnTop`），**不需要 JNA**。
- **记住尺寸与位置**：复用 `DesktopWindowGeometryStore`，该 store 本次泛化为按 key 前缀分区（主窗口沿用无前缀的历史键名，保持既有配置文件可读；日志窗口用 `logViewer.` 前缀，额外记录位置）。防抖 400ms 落盘，**并在离开组合时（`DisposableEffect.onDispose`）落一次**——`onCloseRequest` 那条路径故意不落盘（关窗必然紧接着 dispose，两处都写等于每次正常关窗都自造一次并发写）。`onDispose` 是唯一落盘点，覆盖三条退出路径：点本窗口的 X、主窗口 `exitApplication`（直接拆掉 application 作用域、连带 dispose 本窗口而不经过 `onCloseRequest`）、以及「收回」。
  - **`onDispose` 里必须同步写盘**：Compose 的 `application {}` 在 `awaitApplication` 返回后紧接着调 `System.exit(0)`，异步写盘跑在守护线程上会稳定输掉这场竞速（实测 6 次运行 0 次写成功）；`NonCancellable` 只防协程取消、防不了 JVM 退出。几行 properties 文件，同步写代价可忽略。
  - **只记浮动态几何**：最大化时 Compose 会把最大化后的实际位置写进 `position`，Windows 上那是负坐标（如 `-8,-8`，源于不可见的缩放边框）。存下它，下次会以非最大化尺寸摆到 `(-8,-8)`、一角落在屏幕外，而 store 刻意不做越界钳制。故 `placement != Floating` 时跳过。
  - 尺寸与位置合并为单次 `saveGeometry`/`loadGeometry`（分两次调用即两轮完整的整文件读改写）。`writeProperties` 与 `readProperties` **共用一把 `synchronized` 锁**：本文件现在有多个写入方（主窗口在 EDT、日志窗口有防抖与 dispose 两个触发点），而 `file.outputStream()` 会先截断——无锁时另一方可能读到空/残缺文件、`Properties.load` 照样成功但少了键，随后把自己那份写回，结果是另一个窗口的几何被静默抹掉（不抛异常，故 `onFailure` 也不会有提示）。
- **随主窗口关闭一同关闭**：窗口生命周期即该 Composable 的组合生命周期（它长在主窗口组合树内），主窗口退出即离开组合、窗口随之销毁，无需额外挂钩。
- **保留系统标题栏**（与主窗口的自定义标题栏不同）：日志窗口是工具窗口，系统标题栏即可提供原生拖拽/缩放/最大化，无须接管 WindowProc。
- **聚焦前先解除最小化**：`toFront()` / `requestFocus()` 对已最小化的窗口无效（实测状态仍为 `ICONIFIED`、屏幕上毫无反应）。而此时主窗口内的日志页已出栈、设置页入口又改为「聚焦已有窗口」，若聚焦不生效，用户除了去任务栏找就再没有回到日志的入口。故先置 `windowState.isMinimized = false`。
- **独立 Holder**：弹出时主窗口的日志页条目已出栈、其 `entryHolder` 已释放，故独立窗口自建 Holder（挂在 `appScope` 子作用域 + `SupervisorJob` + 显式并入 `pageScopeContextElement("LogViewer")`，与 `entryHolder` 对其它页的处理一致，见 ADR-0048 决策 15）。因此暂停/筛选状态与主窗口内页面互不影响。
- **弹出时显式停掉主窗口 Holder 的订阅**：不能只靠 `LaunchedEffect(currentRoute)` 门控——`goBack()` 弹出本条目后，那个 effect 就在被弹出的组合内、随之取消而不会以新路由重跑，`_visible` 会留在 true；而 `disposeEntry` 为保住 pop 动画又延迟 400ms 才取消其作用域。期间两个 Holder 各持一份订阅、各自重读 2000 条重建整棵树。故 `onDetachToWindow` 里先 `holder.setVisible(false)` 再弹出。
- **窗口内容用 `weight(1f)` 而非 `fillMaxSize()`**：`Column` 对非加权子项按**传入的**最大高度测量而非剩余高度，用 `fillMaxSize()` 会让内容区索要整窗高度而它起始于标题行 + 分隔线之下（约 65dp），列表底部被顶到窗口之外——最后几行看不到也滚不出来，窗口越矮（下限 320dp）占比越大。
- **可见性边界**：独立窗口存在期间即为可见，与主窗口 `currentRoute` **无关**。这是必须的——若沿用主窗口路由门控，主窗口离开日志页会连带停掉独立窗口的实时刷新，恰好破坏「边操作边看」。
- **自补 `AdaptiveScaffold`**：adaptive local（`LocalWindowSizeClass` 等）由 `AdaptiveScaffold` 按承载它的窗口宽度算出，独立窗口须自行套一层才能得到自身尺寸类，否则会沿用主窗口的值。主题同理自补一层 `YanamixTheme(globalScheme)`——用全局方案而非场景方案，日志窗口不应跟随媒体库/详情页的封面取色。

## 后果

正面:

- 「边操作应用边实时看日志」成立：日志窗口置顶浮于主窗口之上，主窗口任意导航/播放期间其内容持续实时追加。
- 日志可见延迟从最长 2000ms 降到 150ms，且**顺带消除**了原先「无论有无新日志，每 2 秒重读 2000 条 + 重建整棵树」的常态开销——现在只在真有新日志时重建。主窗口内的日志页一并受益。
- 平台边界未被破坏：feature 与 app-shell 无一行 desktop window API；新增窗口代码全部在 `app/desktop`。
- Android / TV 零影响：`detachedWindowRenderer` 默认 null，弹出入口不显示，其余行为与改动前一致。

成本 / 取舍:

- `LogStorage` 接口新增成员，任何未来实现都必须提供 `changes`（当前唯一实现 `InMemoryLogStorage` 已提供）。
- 独立窗口与主窗口内页面持有**两个** Holder，故两处的暂停/筛选状态各自独立。这是 detach 模型的直接后果（弹出时主窗口条目已出栈），非缺陷；但用户若期望「弹出后沿用刚才的筛选」会不符预期。
- 独立窗口位置记住后不校验是否落在当前显示器范围内。显示器拓扑可能在两次运行间变化，但把「记住的位置」静默改掉会让用户以为设置没生效；越界窗口由用户拖回，与系统对其它应用的行为一致。
- 日志窗口用全局主题方案，不跟随场景动态主题；与主窗口内日志页（其在导航壳内、会跟随场景色）存在细微视觉差异。

## 未纳入本轮

- **日志导出 / 落盘**仍未实现（`docs/stage-follow-ups.md` 待分配阶段既有条目）。本决策只解决「运行时可见」，不解决「打包运行后可留存/可分享」。
- **按域 / 层筛选**仍未实现（同上，既有条目）。独立窗口沿用现有的仅按等级筛选。
- 未把独立窗口能力泛化给其它页面。契约（`DetachedWindowSpec`）本身与日志无关、可复用，但当前只有日志查看器一个消费方，不为假想需求预留注册表。
- 未做「窗口内导出/复制选中日志」等窗口独有能力。

## 验证

- 单测（共 12 项新增，全部通过）：
  - `InMemoryLogStorageChangesTest`（5 项）——订阅即得一次（全新存储、零变更也必须收到一条）、追加发**新**信号、清空发**新**信号、无订阅者时写入不阻塞不丢日志、密集写入 200 条全部保留且信号数严格少于写入数（合并生效）。
  - `LogViewerLiveTailTest`（5 项）——补发全量发生在订阅之后、收到信号即刷新且新日志入树、暂停/不可见即断开订阅且恢复后重新订阅、清空不自己重读也不闪 Loading、首次加载失败后能被后续变更救回 Content。
  - `LogViewerTopStickDesktopTest`（2 项，Compose UI 测试）——列表在顶端时新日志出现在顶端；用户已向下翻看历史时新日志**不**把他拽回顶端。
- **变异验证**（这批测试都是被自己的变异测试逼出来的，务必保留这条记录）：
  - 初版 `InMemoryLogStorageChangesTest` 是**空测**——把 `append` / `clearAllLogs` 两处 `notifyChanged()` **全部删掉**，5 个用例仍全绿。根因是 `replay = 1` 让 `changes.first()` 从缓存立即返回、在 append 发生之前就完成。已改为「先消掉订阅时那条 replay 信号，再断言增量」，重跑变异确认两个用例会红。
  - 同类问题也出现在 clear 用例上：初版断言「不出现 Loading 态」，但测试注入同一个调度器使 `withContext` 走不切换的快路径，Loading 窗口内订阅者根本没机会被唤醒 → 新旧实现都观察不到 Loading，测试不可判别。已改为断言「clearLogs 自身零次读取」，并实测确认旧实现下会红。
  - 「订阅即得一次」契约同样经变异确认：删掉 `.apply { tryEmit(Unit) }` 后 `subscribingAloneYieldsOneSignalOnFreshStorage` 会红。
  - 贴顶跟随的两个用例互为约束，经变异确认：把 `if (followTop)` 去掉改成无条件 `scrollToItem(0)`，第一个用例仍通过、第二个用例变红——证明后者确实在防「翻历史被弹回顶部」这个更糟的退化。第一个用例也曾在修复前真实抓出「新日志完全不进入组合」（`assertExists` 找不到节点）。
- 既有单测无回归：`BuildLogTreeTest` 22 项、`LogTracePropagationTest` 9 项、`LogPageScopePropagationTest` 6 项、`PlatformApiContractTest` 3 项全部通过（合计 52/52）。
  - 注：`:shared:ui:foundation:desktopTest` 的 `ResolveColorSchemeTest` 4 项失败为**既有失败**，已 stash 本次改动后在未改动代码上复跑确认同样 4 项失败，与本次无关。
- 编译：desktop 与 Android 两目标的 `platform:api` / `feature:log-viewer` / `app-shell` 均通过；`:app:desktop:compileKotlin` 通过。
- 实机：`:app:desktop:run` 四轮启动运行正常（真实 Emby 播放 + 弹幕装载 + 图片加载），运行期无异常。其中一轮 `window-geometry.properties` 记录到 `logViewer.widthDp=720 / heightDp=912 / xDp=2830 / yDp=204`，证明独立窗口确已开启、被拖到副屏、缩放并持久化几何。
- **未经实机目视核对的细项**（已记入 `docs/stage-follow-ups.md`）：置顶开关的实际遮挡表现、与主窗口播放全屏的 z-order 交互、解除最小化 + `toFront()` 在 Windows 焦点策略下是否稳定取焦、关主窗口时的连带关闭与进程退出（含 `onDispose` 同步落盘是否真的赶在 `System.exit` 之前）、最大化后再关窗时几何是否确实未被最大化坐标污染、高频日志下贴顶跟随的观感（是否有可感知抖动）与 CPU。这些需要人工点击与目视，无人值守下无法完成。
