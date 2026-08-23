# Stage 8 调查：过渡期离屏缓冲枚举与 blur 单变量实验（缺陷 ④）

- 日期：2026-08-23
- 分支：`ui-quickfixes`
- 状态：**调查中，未做任何正式优化**。本轮只加实验开关与探针，不改 blur 视觉、不改 Nav3、不重开 C。

## 一、为什么转向填充率

真机实测（用户执行，修完缺陷 A / 图片去子组合之后）：

| 窗口 | 媒体库 → 详情 | 详情 → 媒体库 |
|---|---|---|
| **大窗口** | 明显掉帧 | 明显掉帧，但比进入好一点 |
| **小窗口** | 较为流畅 | 较为流畅 |

「同一套组合、同一套动画，只有像素面积变了，结果一个卡一个不卡」——这排除了与面积无关的成因
（组合次数、状态失效、协程调度），指向**每帧的绘制 / 合成工作量与像素面积成正比**。

这与本轮已有的计数结论一致而非矛盾：`PageTransitionFrameCostProbeTest` 已实测过渡期页面树
composition / measure / draw 计数为 0（见 `stage-8-transition-frame-work.md`），所以剩下的只能是
「同一份内容被反复 raster / 合成」这类不体现在计数上的成本。

「返回比进入好一点」也吻合：进入时**详情页是首次建立**（含首次分配其整页离屏缓冲），
返回时详情页离场、媒体库虽然重新组合但其整页离屏缓冲的尺寸与上次相同。

## 二、过渡期会产生离屏缓冲的整页级 graphicsLayer 枚举

判据（Compose 语义）：`CompositingStrategy.Auto` 下，**alpha < 1**、设了 **RenderEffect**
（`Modifier.blur` ⇒ `BlurEffect`）或 colorFilter 时才会把子树先渲染到离屏缓冲；
`CompositingStrategy.Offscreen` 则**无条件**离屏。纯 `translationX/Y`、`scale`、`clip` 不产生离屏缓冲。

下表只列**整页 / 整窗量级**的层。卡片级 `Offscreen`（`MediaPoster`、`ContinueWatchingCard`
及 details/search/favorites/library-browser 各处圆角裁切）另见 §三。

| # | 位置 | 触发原因 | 像素尺寸 | 过渡期是否活跃 |
|---|---|---|---|---|
| 1 | `YanamixNavigationScaffold` → `NavigationFrostedBackdrop` 内的 `AsyncMediaImage` | `Modifier.blur(blurDp)` ⇒ **BlurEffect**，默认 48dp | **整窗** W×H（另有 `scale=1.08` 放大，采样面积再增 ~17%） | **是**，媒体库与详情都开毛玻璃 |
| 2 | 同上，`NavigationFrostedBackdrop` 的外层 `graphicsLayer { alpha = frostedAlpha }` | alpha < 1 ⇒ 离屏 | 整窗 W×H | **仅**进出毛玻璃的 220ms（媒体库↔详情两侧都开毛玻璃 ⇒ alpha 恒为 1 ⇒ **不触发**；媒体库↔分区浏览才触发） |
| 3 | 同上，`Crossfade` 的两个子层 | 换图期间两子层 alpha < 1 ⇒ 各一个离屏 | 各整窗 W×H | 仅背景换图期间；ADR-0033 v1.7 已把换图推迟到过渡结束 ⇒ 过渡期**不触发** |
| 4 | `LibraryScreen` → `RecommendationBackdropImage` | `Modifier.blur(32dp)` ⇒ **BlurEffect** | **整个内容面板**（hero 高度 = `maxHeight`，见 `LibraryScreen` 的 `val heroHeight = maxHeight`） | **是** |
| 5 | `LibraryScreen` → `recommendationHeroBottomFadeModifier()` | 显式 `CompositingStrategy.Offscreen`（DstIn 纵向 mask） | 整个内容面板 | **是**，且与 #4 叠加（嵌套两层整页离屏） |
| 6 | `DetailsScreen` → `detailsHeroBottomFadeModifier()` | 显式 `CompositingStrategy.Offscreen` | hero = 内容面板高度 × 0.55 | **是**（仅毛玻璃态挂） |
| 7 | `DetailsScreen` 的 `.graphicsLayer { compositingStrategy = Offscreen }`（657 行附近） | 显式 Offscreen | 待实测 | 是 |
| 8 | `PersonDetailsScreen` | `Modifier.blur(48dp)` | 人物页头区 | 不在本轮 Library↔Details 路径上 |

**关键观察**：媒体库 → 详情的一次 push，过渡期同时存在的整页级离屏缓冲至少是
**#1（整窗 blur）+ #4（面板 blur）+ #5（面板 Offscreen）+ #6（hero Offscreen）**，
其中 #4 与 #5 是嵌套叠加。而 blur 是 RenderEffect，**每次合成都要重跑卷积**——
滑动期间父层每帧被平移、每帧重新合成，卷积就每帧重跑一次。这条链的成本严格与像素面积成正比。

**三处 blur 半径是独立的硬编码 / 设置项**，因此「只调一个」不构成单变量：

| 位置 | 原取值 | 提取后的常量 |
|---|---|---|
| 导航壳整窗背景 | 用户设置 `frostedBackdropBlurDp`（8–96，默认 48） | 沿用设置项 |
| 媒体库推荐 hero | 调用点内联字面量 32dp | `RecommendationBackdropBlurDp` |
| 人物页头区 | 调用点内联字面量 48dp | `PersonDetailsPhotoBlurDp` |

## 三、卡片级 `CompositingStrategy.Offscreen`（数量随可见卡片数增长）

`MediaPoster`、`ContinueWatchingCard` 及 `DetailsScreen`（4 处）、`LibraryBrowserScreen`、
`SearchRoute`、`FavoritesRoute` 各 1 处。用途都是「圆角以带抗锯齿的 alpha 蒙版合成」。
单个尺寸小，但**数量随窗口面积增长**（大窗口一屏能放下更多卡片），故其总面积同样与窗口面积近似成正比。
本轮不动它们，只记录为候选。

## 四、实验装置（临时，用完必须删除）

| 文件 | 作用 |
|---|---|
| `shared/ui/foundation/.../experiment/BlurExperiment.kt` | 统一覆盖三处 blur 半径；半径 0 时**完全不挂** `Modifier.blur`（而非 `blur(0.dp)`，后者仍留一个带 clip 的 layer）；登记离屏 layer 实测像素尺寸 |
| `shared/ui/foundation/.../experiment/ContentExperiment.kt` | 第 3 步用：以等尺寸纯色替换页面内容 |
| `shared/app-shell/.../navigation/PageTransitionFrameProbe.kt` | 过渡期真实帧间隔采样（`withFrameNanos`），过渡结束时经应用内日志（tag `TransitionFrameProbe`）打印 p50/p95/p99/worst + 逐帧 + 档位 + 离屏 layer 尺寸 |
| `app/desktop/build.gradle.kts` | 把 `-P` 属性透传为系统属性（沿用既有 `yanamix.player.backend` 的写法） |

设计约束的落实：

- **单变量**：只动 blur 半径。Scene、`transitionSpec`/`popTransitionSpec`、alpha 动画、clip 形状、
  页面内容、窗口尺寸全部不变。
- **零生产影响**：两个开关缺省 `null`/`false`，不设属性时行为与这些文件不存在时完全一致；
  探针在实验关闭时**不启动协程**。
- **不猜阈值**：采样协程的终止条件是真实 `Transition` 状态（`LaunchedEffect` key 变化即取消），
  未引入任何超时、帧数上限或轮询。
- **口径**：采样窗口严格等于 `PageTransitionRegistry.running` 为真的区间，即
  transition `[fraction > 0, settled]`，**不含**点击到动画启动那一次长帧（属缺陷 C）。
  `withFrameNanos` 相邻差值是**真实帧间隔**，掉帧直接表现为刷新周期的整数倍。

## 五、执行步骤

大窗口下，每档跑「媒体库 → 详情 → 返回」各重复 5 次以上，读**终端 stdout** 里 `[TransitionFrameProbe]`
开头的行（应用内日志查看器 tag `TransitionFrameProbe` 也有同样内容，但 `LogStorage` 是
`InMemoryLogStorage`、不落盘，只能人工翻看，故实验以 stdout 为准）：

```
# 档位 A（生产默认量级）
.\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=48"

# 档位 B
.\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=24"

# 档位 C（彻底去掉离屏 blur 层）
.\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=0"
```

> **PowerShell 必须给 `-P` 参数加引号**。裸写 `-Pyanamix.experiment.blurDp=0` 会被 PowerShell 在第一个
> `.` 处拆成 `-Pyanamix` 与 `.experiment.blurDp=0` 两个参数，Gradle 于是报
> `Task '.experiment.blurDp=0' not found`。既有的 `-Pyanamix.player.backend=mpv` 同理。

同时对小窗口重复一遍，用于验证「面积相关」这一前提本身。

### 分支判定（照用户约定）

- **blur=0 后基本流畅** ⇒ 成因锁定在 blur 链（#1 / #4），继续定位是整窗层还是面板层：
  可分别只把其中一处置 0（届时需要把 `BlurExperiment` 拆成按站点覆盖）。
- **blur=0 仍卡** ⇒ 加 `"-Pyanamix.experiment.solidContent=true"` 再跑一轮，区分：
  - 换纯色后流畅 ⇒ 成本在**页面 raster**（图片纹理采样、文本、卡片离屏层 §三）。
  - 换纯色后仍卡 ⇒ 成本在**整页 layer / compositor 本身**（大尺寸离屏缓冲的分配与合成、
    两棵整页 layer 同时参与合成），与页面画什么无关。

## 六、结果记录

窗口固定 **2560×1392**（最大化），显示器约 120Hz ⇒ 帧预算 **8.33 ms**。每档「媒体库→详情→返回」重复 5 轮以上。
离屏 layer 实测尺寸（该窗口下，三档一致）：
`shell-backdrop-blur=2560x1392`（3.56 Mpx，另有 `scale 1.08²` ⇒ 采样约 4.16 Mpx）、
`library-hero-blur=2504x1176`（2.94 Mpx）、`library-hero-bottom-fade=2504x1176`、
`details-hero-bottom-fade=2504x766`（1.92 Mpx）。
即媒体库→详情过渡期整页级离屏合计 **≈ 11.4 Mpx / 帧**，是窗口面积的 3.2 倍。

| 路径 | 档位 | n | 启动前长帧(中位) | 动画 p50 | p95 | worst | 超预算占比 | 帧/段 |
|---|---|---|---|---|---|---|---|---|
| 媒体库→详情 | A 48dp | 7 | 28.9 ms | **7.12** | 36.65 | 171.95 | 36% | 56 |
| 媒体库→详情 | B 24dp | 5 | 36.8 ms | **6.57** | 36.62 | 174.61 | 28% | 50 |
| 媒体库→详情 | C 0dp | 5 | 45.0 ms | **6.33** | 27.83 | 171.74 | 22% | 59 |
| 详情→媒体库 | B 24dp | 5 | 40.0 ms | **10.40** | 27.13 | 88.33 | 88% | 33 |
| 详情→媒体库 | C 0dp | 5 | 47.8 ms | **7.26** | 15.93 | 30.70 | 30% | 52 |
| 媒体库→分区浏览 | A 48dp | 6 | 63.9 ms | **47.55** | 112.11 | 197.07 | 100% | 10 |
| 媒体库→分区浏览 | B 24dp | 5 | 61.0 ms | **44.75** | 96.58 | 176.02 | 100% | 11 |
| 媒体库→分区浏览 | C 0dp | 5 | 67.9 ms | **10.31** | 30.90 | 214.90 | 94% | 34 |
| 分区浏览→媒体库 | B 24dp | 5 | 27.9 ms | **10.60** | 19.74 | 44.20 | 90% | 39 |
| 分区浏览→媒体库 | C 0dp | 5 | 34.6 ms | **11.79** | 21.66 | 32.66 | 89% | 35 |
| →媒体库(混) | A 48dp | 13 | 30.2 ms | **9.57** | 23.63 | 90.48 | 72% | 37 |

（A 档的路由标签因一处 bug 打成目标页重复两次，故「→媒体库」在 A 档是详情/分区浏览两个来源的混合桶，
无法归因；B/C 两档已修，可按来源分开。测量口径未受影响。bug 原因：`PageTransitionRegistry` 经
`DisposableEffect` 登记比组合晚一帧，「running 为假时记下当前路由」在路由已变的那一帧仍会执行、当场覆盖来源页。）

### 逐站点与纯色地板（档位 D / E / F）

| 档位 | 整窗 blur | 媒体库面板 blur | 页面内容 |
|---|---|---|---|
| A | 48dp | 32dp | 真实 |
| B | 24dp | 24dp | 真实 |
| C | **0** | **0** | 真实 |
| D | **0** | 32dp | 真实 |
| E | 48dp | **0** | 真实 |
| F | 48dp（实际未组合） | 32dp（实际未组合） | **全部换纯色** |

| 路径 | 档位(整窗/面板) | n | 启动前长帧 | 动画 p50 | p95 | worst | 掉帧率* | 帧/段 |
|---|---|---|---|---|---|---|---|---|
| 媒体库→详情 | A 48/32 | 7 | 28.9 ms | **7.12** | 36.65 | 171.95 | 29% | 56 |
| 媒体库→详情 | B 24/24 | 5 | 36.8 ms | **6.57** | 36.62 | 174.61 | 26% | 50 |
| 媒体库→详情 | C 0/0 | 5 | 45.0 ms | **6.33** | 27.83 | 171.74 | 18% | 59 |
| 媒体库→详情 | D 0/32 | 5 | 37.5 ms | **6.83** | 29.34 | 172.16 | 26% | 54 |
| 媒体库→详情 | E 48/0 | 5 | 42.9 ms | **10.13** | 40.46 | 185.94 | 57% | 40 |
| 详情→媒体库 | B 24/24 | 5 | 40.0 ms | **10.40** | 27.13 | 88.33 | 75% | 33 |
| 详情→媒体库 | C 0/0 | 5 | 47.8 ms | **7.26** | 15.93 | 30.70 | 22% | 52 |
| 详情→媒体库 | D 0/32 | 5 | 49.2 ms | **9.49** | 16.45 | 35.23 | 57% | 37 |
| 详情→媒体库 | E 48/0 | 5 | 47.3 ms | **8.64** | 20.91 | 36.67 | 46% | 32 |
| 媒体库→分区浏览 | A 48/32 | 6 | 63.9 ms | **47.55** | 112.11 | 197.07 | 100% | 10 |
| 媒体库→分区浏览 | B 24/24 | 5 | 61.0 ms | **44.75** | 96.58 | 176.02 | 100% | 11 |
| 媒体库→分区浏览 | C 0/0 | 5 | 67.9 ms | **10.31** | 30.90 | 214.90 | 82% | 34 |
| 媒体库→分区浏览 | D 0/32 | 6 | 56.5 ms | **9.57** | 31.09 | 184.33 | 63% | 39 |
| 媒体库→分区浏览 | E 48/0 | 5 | 59.9 ms | **10.71** | 66.05 | 192.52 | 77% | 31 |
| 分区浏览→媒体库 | B 24/24 | 5 | 27.9 ms | **10.60** | 19.74 | 44.20 | 80% | 39 |
| 分区浏览→媒体库 | C 0/0 | 5 | 34.6 ms | **11.79** | 21.66 | 32.66 | 82% | 35 |
| 分区浏览→媒体库 | D 0/32 | 6 | 28.6 ms | **9.73** | 17.82 | 27.96 | 71% | 42 |
| 分区浏览→媒体库 | E 48/0 | 5 | 34.5 ms | **11.08** | 21.38 | 40.84 | 81% | 37 |
| **全纯色地板** | 48/32(未组合) | 6 | **2.3 ms** | **6.04** | 6.88 | 11.91 | 2% | 47 |

*掉帧率 = 间隔 > 1.5x 刷新周期(9.09ms) 的帧占比，即真正丢了至少一帧。

### 结论

**⚠️ 刷新率更正：显示器是 165Hz（6.06ms），不是我先前按 p50 推的 120Hz。**
判据是 F 档地板的间隔直方图：282 帧里 **172 帧精确落在 6.0ms**，两侧仅 5.5 / 6.5 的小尾巴。
先前所有「超预算占比」都是按 8.33ms 算的、偏宽松，上表已改为按 **掉帧率**（间隔 > 1.5× 刷新周期
= 9.09ms，即真正丢掉至少一帧）重算。相对比较不受影响。

1. **半径无关，层的存在才相关**（A vs B）：48→24 在四条路径上的变化都在噪声内。
   24dp 时离屏缓冲依旧是整窗 2560×1392、只是核变小；成本几乎不变。与 Skia 对大 sigma 先降采样
   再卷积的实现相符——开销由全分辨率读写带宽支配，不由核宽支配。
   **因此「降低 blur 半径」不是可行方向：牺牲视觉换不到帧。**

2. **媒体库→分区浏览的 47ms 是「两层整页 blur 同时存在」的交互效应，不是任一层单独的成本**
   （A/B/C/D/E = 47.55 / 44.75 / 10.31 / **9.57** / **10.71**）。
   关掉**任意一层**都能回收几乎全部收益。若成本按面积叠加，去掉整窗层（3.56 Mpx，占两层 55%）
   应落在 ~21ms、去掉面板层应落在 ~26ms，**实测两者都是 ~10ms**。
   这是阈值 / 交互效应，最可能是 GPU 显存带宽或 Skia 离屏 surface 缓存被两个数 Mpx 的
   RenderEffect 层同时占用而越界。
   **修复方向由此变得便宜：不必两层都去掉、也不必降半径，只需保证过渡期一帧内不同时存在两个
   整页级 blur 层**（例如过渡期把其中一层降级为静态位图，或让两者互斥）。
   （中途只看 D 档时曾误判为「整窗那层是全部来源」，E 档出来才暴露是交互效应；记录在此以免重犯。）

3. **F 档地板给出了绝对参照**：全部页面内容换纯色后
   **启动前长帧 2.3ms、动画 p50 6.04ms（= 恰好一个刷新周期）、掉帧率 2%**。
   即导航过渡机制本身（Nav3 + AnimatedContent + 壳层）几乎零成本。
   注意 F 档的两个 blur 层**实际并未组合**：毛玻璃图源由页面上报，页面换纯色后无人上报
   ⇒ 整窗背景层根本不存在（日志 `离屏layer=（未登记）` 即证据）。故 F 是「导航机制地板」，
   **不能**用来区分「页面 raster」与「页面自身离屏层」——要分开还需保留内容、只关页面内 Offscreen 的一档。

4. **缺陷 C 的成因已定位到页面内容**：启动前长帧在真实内容下是 **29–68ms**，纯色地板下是 **2.3ms**。
   也就是说该长帧的 **~93% 是目标页首次组合 / 布局 / 首绘**，与导航机制无关。
   而它在五个 blur 档位间没有任何方向性趋势（28.9 / 36.8 / 45.0 / 37.5 / 42.9ms，方差大于差异）
   ⇒ **blur 优化对缺陷 C 无效**。

5. **「媒体库→详情」的动画期本来就贴着地板**（C 档 6.33ms vs 地板 6.04ms）。
   这条路径的可感知停顿全部来自第 4 条那一次长帧。**blur 优化在这条路上收益极小。**

6. **「分区浏览→媒体库」是唯一 blur 完全无关的路径**：五档动画 p50 9.7–11.8ms、掉帧率 71–82%，
   相对地板高出 3.7–5.7ms，且无任何随 blur 变化的趋势。成因未定位。
   下一步应按路由做纯色实验（`solidContent=LibraryBrowse` 等，保持来源页可点）。

### 装置的一处设计缺陷（已修）

`ContentExperiment` 首版把**所有**路由的内容都换成纯色，结果整个应用只剩纯色块、**点不进任何页面**，
该档无法按计划操作（实测确认）。已改为**按路由指定**（逗号分隔的 `AppRoute` 子类 `simpleName`，
或 `all`），只换目标页、来源页保持真实可点。上表 F 档的数据来自首版那次被中断的运行——
虽然操作不成，却意外给出了最有价值的那条「导航机制地板」。

## 七、注意事项

- 归档 08-19 曾测得「blur 48dp→0 仅改善 2.1%–9.5% 且不稳定，blur 不是主因」。那次的前提是
  **主题全色板动画与毛玻璃 alpha 的逐帧整页重组都还在**，blur 被更大的成本掩盖；
  且那次只改了导航壳一处 blur（#1），没有动 #4。两者都已改变，故必须重测，不能沿用旧结论。
- 实验结论落定后，**必须删除** `BlurExperiment`、`ContentExperiment`、`PageTransitionFrameProbe`
  与 `app/desktop/build.gradle.kts` 里的两条透传，并把 `RecommendationBackdropBlurDp` /
  `PersonDetailsPhotoBlurDp` 的处理方式一并定稿（保留常量或还原内联）。
