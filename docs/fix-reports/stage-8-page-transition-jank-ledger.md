# Stage 8 总账：页面切换掉帧治理（2026-08-23 一轮）

本文件是这一轮「页面切换动画掉帧」治理的**唯一入口与现状台账**。目的：即使对话上下文丢失，
也能从此处恢复全部口径、已证结论、已排除项与未完成项，不必重新推导。

- 分支：`ui-quickfixes`
- 相关提交：`ba80d9d4` `9593f984` `dd6525b5` `80c45b19` `9acfa1da` `e7d1cde1` `7bc3d3a2` `7c1da496`
- 明细报告：
  - `stage-8-transition-frame-work.md` —— 缺陷 A 修复 + 缺陷 B 判定 + 图片去子组合
  - `stage-8-transition-fillrate-investigation.md` —— 缺陷 ④ 填充率调查（档位 A–G）
  - `stage-8-stack-transition-theme-freeze.md` —— 主题门控扩展到栈内 push/pop
- 相关 ADR：ADR-0030 v1.12、ADR-0033 v1.7、ADR-0050

---

## 一、问题拆分（必须沿用，勿再混谈）

| 编号 | 定义 |
|---|---|
| **B** | 过渡 `[fraction > 0, settled]` 区间内的**持续**掉帧 |
| **C** | 过渡启动**前**目标页一次性 cold measure/layout 的**单次** latency |

**禁止**用 B 的数据证明 C，或用 C 解释动画期掉帧。历史上正因两者混谈而反复走错方向。

首要目标在本轮中期由「移除 destination cold composition」正式改为
**「消除 transition 已开始后的持续 UI 线程帧内工作」**（即 B）。

## 二、测量口径（复现实验必须照此）

- **显示器 165Hz ⇒ 帧预算 6.06ms**。判据：纯色地板的帧间隔直方图，282 帧中 172 帧精确落在 6.0ms。
  （曾误按 p50 推为 120Hz/8.33ms，导致早期「超预算占比」偏宽松，已全部重算。）
- **掉帧率** = 帧间隔 > 1.5× 刷新周期（9.09ms）的帧占比，即真正丢掉至少一帧。
- 真机量测走 `PageTransitionFrameProbe`：`withFrameNanos` 取真实帧时间戳，相邻差值即帧间隔。
  采样窗口严格等于 `PageTransitionRegistry.running` 区间（= B），**不含**启动前那一帧（= C）。
- 启动前长帧（C）单独量：**两次 `withFrameNanos` 之间**。理由见下方「已知机制」第 2 条。
- 单测量测走 `PageTransitionFrameCostProbeTest`：counters（composition / measure / draw）为主证据，
  绝对毫秒不可跨机器比较（headless 软件光栅化会显著夸大 blur 成本）。
- **`waitForIdle()` 会把异步 effect 沉降算进来**，不得据此宣称「组合成本」——本轮早期正因此误判过一次。

## 三、已知机制（反编译核实，不必重查）

1. **Nav3 无任何 precompose / prefetch / PausableComposition / SubcomposeLayout 钩子**
   （`navigation3-ui:1.0.0-alpha05` + `navigation3-runtime:1.0.0-rc01` 两个 jar 全文核对）。
2. **框架本就「先组合完再启动动画」**：`backStack` 变更当帧只构造 `NavEntry`，目标页不组合；
   目标页在**次帧**首次组合，而 `animateTo` 挂起在 `waitForCompositionAfterTargetStateChange()`
   等它完成，动画首帧随后才跑。故目标页首次 composition **不在动画关键路径上**，
   它表现为点击后、动画启动前的一次长帧。
   → 由此 `withFrameNanos` 帧回调在**一帧开头**触发，量 C 必须量「帧 N+1 起点 → 帧 N+2 起点」。
3. **pop 时被揭示的前一页是全新组合**（`SinglePaneScene` 下被覆盖的条目完全不在组合中，
   仅 `rememberSaveable` 经 `SaveableStateProvider(contentKey)` 回来）。
4. **`SubcomposeLayoutState.precompose` 的成果会被复用**，前提是 `subcompose` 传**同一个 lambda 实例**
   （判定是 `contentChanged = nodeState.content !== content`）。本轮早先 spike 测出「无收益」是
   **实验设计错误**（每回合新建 lambda 字面量），已更正归档。
5. **`movableContentOf` 保住 composition + remember + 节点身份，但保不住 measure/layout**
   （移动会 detach/attach 修饰符节点链并强制重测）；跨 composition 可用但需同一 `Recomposer`
   且移除与插入配对在同一帧内。
6. **`runtime-retain` 保留的是值不是 composition，且桌面端默认 no-op**
   （`RootNodeOwner` 返回 `ForgetfulRetainedValuesStore`）。
7. **Compose 离屏缓冲判据**：`CompositingStrategy.Auto` 下仅 alpha<1 / RenderEffect / colorFilter
   才离屏；显式 `Offscreen` 无条件离屏；纯 `translation`/`scale`/`clip` **不**离屏。

## 四、已修复（有 before/after 数据）

| 项 | 根因 | 效果 |
|---|---|---|
| 主题全色板动画门控扩展到栈内 push/pop（`dd6525b5`） | ADR-0033 v1.6 只门控顶层标签，栈内滑动期同样两棵 live 树 | 见 ADR-0033 v1.7 |
| **缺陷 A：毛玻璃逐帧重组整页**（`80c45b19`） | `LocalNavigationFrosted` 是 `staticCompositionLocalOf` 却持裸 `Float` alpha ⇒ 无条件重组整棵子树、绕过一切 skip；壳层顶层裸读 `frostedAlpha`；`TopAddedPaddingValues` 缺 `equals` | push 过渡 30 帧窗口内页面树 composition **31 → 5**；帧壁钟 p50 **28.86 → 11.59ms**；壳层单测 **15 → 1** |
| `AsyncMediaImage` 迁出 `SubcomposeAsyncImage`（`80c45b19`，ADR-0030 v1.12） | 那层子组合唯一职责是按约束解析请求尺寸，而所有请求固定 `Size.ORIGINAL`，职责不成立 | push（fail-fast）p50 **12.28 → 7.62ms**、worst **64.82 → 44.48ms**，逐帧全线更低 |

**通用规则（务必遵守）**：**导航壳里逐帧动画值绝不在组合期读**。连续量一律带 `State` 进绘制期
（`drawBehind` / `graphicsLayer` block），阶跃量经 `derivedStateOf`。

## 五、已排除（不要再回头查）

| 假设 | 排除依据 |
|---|---|
| 原定 P0「prepare→commit 两阶段 / SubcomposeLayout precompose」 | Nav3 无钩子；且框架本就先组合再动画（§三 1–2） |
| 降低 blur 半径 | 48↔24dp 四条路径变化全在噪声内且方向不一致；成本由全分辨率读写带宽支配、不由核宽支配 |
| 异步图片级联造成动画期帧内工作 | 让 112 个图片结果落在过渡窗口内，页面树 composition/measure/draw 与对照组完全一致（5/1/1）、GC 0 次 |
| 整页 layer / compositor 的固有成本 | 纯色地板：启动前 2.3ms、动画 p50 6.04ms（恰一个刷新周期）、掉帧率 2% |
| 「两棵整页 layer 同时参与合成」本身超预算 | 同上；档位 G 把分区浏览换纯色后即贴住地板 |

## 六、已定位但未修（当前待办的全部）

窗口 2560×1392、165Hz、预算 6.06ms。完整档位表见 `stage-8-transition-fillrate-investigation.md` §六。

### P1 · 两个整页级 blur 层在一帧内共存 —— **已实施（`66439b4c`），有效但未达标**

修复：毛玻璃生效时海报兜底分支跳过自绘模糊铺底（ADR-0050 v1.5）。

**真机验证**（2560×1392，与档位 A 同尺寸；探针已记录 `hero图源=Primary兜底 hero海报兜底=已跳过`，
**确认优化被触发**，排除了「优化未生效」这一解释）：

| 路径 | 指标 | A 修复前 | P1 修复后 |
|---|---|---|---|
| 媒体库→分区浏览 | n | 6 | 10 |
| | 动画 p50 | **47.55 ms** | **16.31 ms**（−66%） |
| | p95 | 112.11 | 80.90 |
| | 掉帧率 | 100% | **89%** |
| | 帧/段 | 10.5 | 13.5 |
| | 启动前长帧 | 63.9 | 63.6 |
| 媒体库→详情 | 动画 p50 | 7.12 | 6.57 |
| | p95 / worst | 36.65 / 171.95 | **21.22 / 84.03** |
| | 掉帧率 | 29% | 27% |
| 详情→媒体库 | 动画 p50 | （A 桶混合，无可比基线） | 8.75，掉帧率 47% |
| 分区浏览→媒体库 | 动画 p50 | 同上 | 12.62，掉帧率 79% |

**判读**：

- **P1 是真实且可观的收益**（目标路径 p50 −66%），但**没有达标**：仍是 6.06ms 预算的 2.7 倍、
  掉帧率 89%、帧/段 13.5（满帧应约 49）。**该路径尚未修好，只是不那么糟。**
- **P1 反而不如档位 D/E 的 ~9.6–10.7ms。** 差异的机制推测（未验证）：D/E 只是把 blur 半径置 0，
  `RecommendationBackdropImage` **仍在画那张不透明海报**，因而遮挡了整窗模糊层的大部分；
  而 P1 是整层跳过，hero 区变透明，整窗模糊层必须**完整合成并透过来**。
  若此推测成立，则「保持 hero 不透明」本身有价值，**降分辨率模糊**（原方案一）会优于跳过：
  既保住遮挡、又降卷积成本。这需要一轮单变量验证，未做。

### P1 残留 · 媒体库→分区浏览仍 16.31ms / 89% 掉帧

原始定位（仍然成立，作为背景）：关掉**任意一层**整页 blur 即回收几乎全部收益——
A 47.55 / D(整窗0) 9.57 / E(面板0) 10.71 / C(两层0) 10.31，**非叠加**（按面积叠加应落在 ~21 / ~26ms），
属阈值/交互效应（疑 GPU 显存带宽或 Skia 离屏 surface 缓存被两个数 Mpx 的 RenderEffect 层同时占用而越界）。
两层是意外叠加而非设计，且模糊的是同一张图同一个 URL，详见
`stage-8-transition-fillrate-investigation.md` §六之二。

**P1 已消除其中一层，但该路径仍未达标。** 下一步候选（按优先级）：

1. **改为降分辨率模糊而非整层跳过**（原方案一）。依据是上表那条推测：D/E 保留了不透明海报、
   遮挡了整窗模糊层，成本才低到 ~10ms；P1 跳过后 hero 透明，整窗模糊层要完整合成。
   降分辨率既保住遮挡、又降卷积成本。**需先做单变量验证证实「遮挡」这一机制**，
   否则是在猜测上施工。
2. 查这条路独有的**整窗 `alpha<1` 离屏层**（枚举表 #2，仅媒体库↔分区浏览触发：分区浏览不在
   毛玻璃场景集合内 ⇒ 图源置空 ⇒ 220ms 全窗淡出）。它与整窗 blur 层同样构成「两层整窗离屏共存」，
   P1 并未触及。
3. P2（该页自身绘制）与本项叠加，两者都压下去才可能进预算。

### P2 · 分区浏览页自身绘制成本

- 现象：blur 全关后，媒体库→分区浏览仍 10.31ms（掉帧率 82%）、分区浏览→媒体库 11.79ms（82%）。
- 档位 G 归因：把分区浏览换纯色后降到 **6.09ms / 6%** 与 **7.51ms / 20%**，贴住地板 6.04ms。
  ⇒ 残留 4–6ms 是**该页自身绘制**（网格图片纹理采样、文本、页内卡片级 `Offscreen`）。
- 头号嫌疑：卡片级 `CompositingStrategy.Offscreen` 共 9 处（`MediaPoster`、`ContinueWatchingCard`、
  `DetailsScreen`×4、`LibraryBrowserScreen`、`SearchRoute`、`FavoritesRoute`），
  用途都是「圆角以带抗锯齿的 alpha 蒙版合成」，**数量随窗口面积增长**。
- **下一步应先加单变量验证**（把卡片圆角从 `Offscreen` 改成 `clip` 再测一轮），确认后再动。

### P3 · 缺陷 C（启动前单次长帧）

- 现象：真实内容下 **24–68ms**（4–11 帧一次性丢掉）；纯色地板 **2.3ms**。
  ⇒ 约**九成是目标页首次组合 / 布局 / 首绘**，与导航机制无关。
- 在五个 blur 档位间无方向性趋势（28.9 / 36.8 / 45.0 / 37.5 / 42.9ms，方差大于差异）
  ⇒ **blur 优化对 C 无效**。
- 档位 G 附带发现：push 侧目标页已是纯色时启动前长帧仍有 26.3ms
  ⇒ **该帧成本并非只来自目标页**，来源页首次被光栅化进其动画图层也占一部分。
- **媒体库↔详情路径的动画期本就贴地板**（C 档 6.33 vs 地板 6.04）
  ⇒ 该路径的可感知停顿**全部**来自 C。这是媒体库↔详情上唯一剩下的可感知缺陷。
- 用户曾圈定「1–3 完成后才重开 C」。1–3 已完成。是否重开待用户决定。

### 其它未修审计项

- 两处 hero 底部渐变在 `drawWithContent` 内分配 `Brush`（`LibraryScreen` / `DetailsScreen`）。
- 「GC 分配压力」路径（Coil 内存缓存 `maxSizePercent(0.25)`，归档 JFR 录到 58 次 GC pause、
  最大 37.5ms）；用户此前选择暂缓，本轮未改变该决定。

## 七、临时实验装置（**用完必须删除**）

| 文件 / 位置 | 作用 |
|---|---|
| `shared/ui/foundation/.../experiment/BlurExperiment.kt` | 按站点覆盖三处 blur 半径（`shell` / `libraryHero` / `personPhoto`）；半径 0 时**完全不挂** `Modifier.blur`；登记离屏 layer 实测像素尺寸 |
| `shared/ui/foundation/.../experiment/ContentExperiment.kt` | 按路由把页面内容换成等尺寸纯色 |
| `shared/app-shell/.../navigation/PageTransitionFrameProbe.kt` | 真机帧间隔 + 启动前长帧 + 窗口尺寸 + 离屏 layer 尺寸，打日志与 stdout |
| `app/desktop/build.gradle.kts` | 5 条 `-P` → 系统属性透传 |
| `LibraryScreen.RecommendationBackdropBlurDp` / `PersonDetailsScreen.PersonDetailsPhotoBlurDp` | 原调用点内联字面量，为实验提取为常量；清理时决定保留或还原 |
| `App.kt` 内纯色占位分支（含「整面点击即返回」） | 见下方坑 3 |

全部开关缺省不生效；未设属性时行为与这些文件不存在时完全一致，探针不启动协程。

### 用法

```
.\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=0"
.\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp.shell=0"
.\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp.libraryHero=0"
.\gradlew.bat :app:desktop:run "-Pyanamix.experiment.solidContent=LibraryBrowse"
```

### 三个已踩过的坑（勿重犯）

1. **PowerShell 必须给 `-P` 参数加引号**。裸写会在第一个 `.` 处被拆成 `-Pyanamix` 与
   `.experiment.blurDp=0`，Gradle 报 `Task '.experiment.blurDp=0' not found`。既有
   `-Pyanamix.player.backend` 同理。
2. **`LogStorage` 是 `InMemoryLogStorage`、不落盘**，应用内日志查看器只能人工翻看。
   故探针同时 `println`，实验以 stdout 为准。
3. **纯色占位必须自带返回入口**。`PageBackAction` 就在页面内容里（ADR-0022 把返回下沉到
   各 NavDisplay 条目内），换纯色会连带换掉返回按钮；而点侧边栏同一标签只切活动指针、
   **不清栈**（`AppNavigationState.navigateTo` 明确「不清任何栈」），栈顶那页会无路可退。
   现用「整面点击即返回」，避免引入额外 raster、不破坏「等尺寸纯色」前提。
   （首版把**所有**路由都换纯色，导致应用只剩纯色块、点不进任何页面，该档无法操作。）

## 八、既有失败测试（与本轮无关，已逐一 stash 复跑确认）

`ResolveColorSchemeTest` 4 例、`AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh` 1 例、
`CachingMediaRepositoryTest` 3 例（既有 flaky）、`DanmakuHostStateTest.rolling_danmaku_entersOnDifferentTracks` 1 例、
`PlayerSettingsScreenDesktopTest` 2 例。合计 11 例，`allTests` 除此之外全部通过。

## 九、未做的验收

真机 60Hz / 120Hz、Android、多级返回栈累积、真实网络快慢与失败、TV 遥控器焦点均未覆盖
（本环境无法常驻挂 profiler）。机制正确性已由单测钉住，真实流畅度须真机目视确认。
本轮真机数据全部来自单台 165Hz Windows 桌面、单一 Emby 服务器（期间该服务器图片请求大量 504 /
socket timeout，属噪声来源）。
