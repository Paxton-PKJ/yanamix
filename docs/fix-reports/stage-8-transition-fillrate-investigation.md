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

### 结论

1. **48dp → 24dp 几乎无变化**（三条路径动画 p50 变化都在 ±10% 内且方向不一致），
   **0dp 则大幅好转**：
   - 媒体库→分区浏览：动画 p50 **47.55 → 44.75 → 10.31 ms**，帧/段 **10 → 11 → 34**
     （300ms 动画在 120Hz 下满打满算 36 帧，A/B 档只跑出 10–11 帧 = 丢了三分之二）。
   - 详情→媒体库：**10.40 → 7.26 ms**，超预算占比 **88% → 30%**。
   - 媒体库→详情：本就在预算内，**7.12 → 6.57 → 6.33**，超预算 36% → 22%。

   **成本不在卷积半径，而在「那层整窗离屏 + RenderEffect pass」本身的存在。** 24dp 时离屏缓冲依旧是
   整窗 2560×1392、只是核变小，成本几乎不变；0dp 时该层被整条摘掉，成本才塌下来。这与 Skia 对大 sigma
   采用降采样的实现相符：两个半径都先降采样再卷积，开销由全分辨率的读写带宽支配，而非核宽。

2. **媒体库↔分区浏览远差于媒体库↔详情**（A 档 47.55 vs 7.12 ms/帧），且这条路正好是唯一会触发
   §二 表中 **#2 整窗 `alpha<1` 离屏层**的路径（分区浏览不在毛玻璃场景集合内 ⇒ 图源置空 ⇒ 220ms 全窗
   alpha 淡出），它套在一个**已经在做整窗 blur 的层**外面。枚举时的预测与实测吻合：
   嵌套两层整窗离屏是这条路径的成本来源。

3. **「媒体库→详情掉帧」的主观感受主要来自缺陷 C，不是动画期。** 该路径动画 p50 三档都在 6.3–7.1 ms、
   在 8.33 ms 预算之内；真正的停顿是**动画启动前那一次 29–45 ms 的长帧（3.5–5.4 帧）**。
   而且它**不随 blur 改善，反而略有变差**（28.9 → 36.8 → 45.0 ms，n=5–7、方差大，暂按「未改善」看待）。
   也就是说：把 blur 优化到底，这条路径的主观观感也不会有多大变化——那属缺陷 C 的范围。

4. **分区浏览→媒体库未随 0dp 改善**（10.60 → 11.79 ms，超预算 89%）。与「详情→媒体库」在 0dp 下的
   7.26 ms 形成对比，说明这条返回路径还有另一项与 blur 无关的成本，尚未定位。

5. 混淆项已排除一部分但非全部：分区浏览在过渡期同时在拉网格数据，A 档无法区分填充率与数据加载；
   但 0dp 下同一操作、同一网络条件降到 10.31 ms，**说明 A/B 档那 45 ms 主要不是数据加载**。

### 尚未回答，需要下一步单变量

- blur 的成本落在**哪一层**：整窗 `shell-backdrop-blur`（3.56 Mpx）还是面板 `library-hero-blur`（2.94 Mpx）？
  需要把 `BlurExperiment` 从「一个全局半径」拆成**按站点覆盖**，各自单独置 0。
- 「分区浏览→媒体库」在 0dp 下仍 89% 超预算的那一项是什么？（下一步 `solidContent` 可区分
  整页 layer/compositor 成本与页面 raster 成本。）

## 七、注意事项

- 归档 08-19 曾测得「blur 48dp→0 仅改善 2.1%–9.5% 且不稳定，blur 不是主因」。那次的前提是
  **主题全色板动画与毛玻璃 alpha 的逐帧整页重组都还在**，blur 被更大的成本掩盖；
  且那次只改了导航壳一处 blur（#1），没有动 #4。两者都已改变，故必须重测，不能沿用旧结论。
- 实验结论落定后，**必须删除** `BlurExperiment`、`ContentExperiment`、`PageTransitionFrameProbe`
  与 `app/desktop/build.gradle.kts` 里的两条透传，并把 `RecommendationBackdropBlurDp` /
  `PersonDetailsPhotoBlurDp` 的处理方式一并定稿（保留常量或还原内联）。
