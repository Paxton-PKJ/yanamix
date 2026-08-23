# ADR 0050: 毛玻璃页面背景下的文本对比度自适应

- 状态: 已接受
- 日期: 2026-08-21
- 相关: ADR-0031（Stage 8 主题系统，§4.2/§4.3 场景动态主题）、ADR-0030（图片加载与动画策略）、`docs/stages/stage-8-ui-navigation-plan.md` §5.8

## 背景

用户反馈：**媒体库页面与媒体详情页面在开启「毛玻璃页面背景」时，亮色模式可能出现黑背景、暗色模式可能出现亮背景，导致页面文本不可见。** 要求给页面文本加变色机制，按背景与文本的区分度决定是否变色，且仅在开启毛玻璃背景时生效。

### 现状与根因

毛玻璃开启时，媒体库 / 详情页**不自绘页面底色**（`LibraryScreen.kt:442-448`、`DetailsScreen.kt:356-362` 仅在关闭时铺 `background`）。内容区实际背景由导航壳分层合成（`YanamixNavigationScaffold.kt:464-524`，自下而上）：

1. `NavigationFrostedBackdrop`（L788-830）：不透明 `background` 底 + **铺满整窗的模糊背景图**，整层 `graphicsLayer { alpha = frostedAlpha }`。
2. Scaffold `containerColor = background @ (1 - frostedAlpha)`（L454）。
3. 内容区底色 `frostedContentPanelColor = background @ (1 - (1 - frostedContentScrimAlpha) * frostedAlpha)`（L461-463）。

即：**内容区实际背景 ≈ 用户可调遮罩 `background @ frostedContentScrimAlpha` 叠在模糊背景图之上**。`frostedContentScrimAlpha` 用户可调范围 `0.1f..0.95f`（`SettingsRepository.FrostedScrimAlphaMin/Max`），默认 `0.52f`。

而两页所有可读性判定**都只看主题的 `background`，从不看真正落在文本下方的那张模糊图**：

- `DetailsScreen.kt`：`MaterialTheme.colorScheme.background.luminance() < 0.5f` 重复出现在 L347、438、450、764、781、798、1987、2048、2085、3020、3198。
- `LibraryScreen.kt:421`：`sectionTitleColor = MaterialTheme.colorScheme.onSurface`；L1427-1429 `gradientColor = background` → `useLightLogo`。
- 透明卡（`color = Color.Transparent`）上的文本直接坐在毛玻璃背景上，却用 `onSurface` / `onSurfaceVariant`：详情 L1561/1562（集卡）、L1783/1784（章节卡）、L1880/1881（演职人员卡）、L1992/1993（季卡）等。

于是：亮色模式 + 暗色背景图 + 低遮罩时，判定仍认为「背景是亮的」，文本继续用近黑色 → 近黑字压在近黑背景上。**这是判定输入错误，不是缺少兜底。**

量化（`background` 亮色 L\*≈97 → sRGB≈0.973，`onSurface`≈#1C1B1F 相对亮度≈0.013）：

| 遮罩 | 背景图 | 合成背景相对亮度 | 主题色文本对比度 | 反极性文本对比度 |
|---|---|---|---|---|
| 0.52（默认） | 纯黑 | 0.219 | 4.27 | 3.90 |
| 0.20 | 纯黑 | 0.031 | **1.29（不可读）** | 12.9 |

可见默认遮罩下主题色仍是较优选择，**故障集中在用户把遮罩调低之后**——这也说明机制必须按真实对比度决定，而不是无条件反色。

### 已有可复用资产

- `HeroImageLuminanceAnalyzer`（`ui/foundation/image/`，expect + android/desktop actual）：从 `coil3.Image` 缩放到最长边 256px 后逐像素求平均，是本项目「跨平台读像素」的既有范式。
- `AsyncMediaImage` 已有 `onImageLoaded: (Image) -> Unit`（内存命中与 `onSuccess` 两路径同源触发，ADR-0031 v1.3）。
- `Color.luminance()`（Compose，已做 sRGB 线性化，即 WCAG 相对亮度）与 `Color.compositeOver()`（Compose，premultiplied sRGB 合成，与 GPU 同口径）。
- `SceneThemeTransitionMillis = 480`：`NavigationFrostedBackdrop` 的 `Crossfade` 与全色板动画共用节奏。

## 决策

### 1. 判定输入从「主题 background」改为「真实合成背景色」

在 `ui/foundation` 新增 `FrostedPageBackground`（`theme/FrostedPageBackground.kt`）作为唯一事实源，由导航壳提供、两页消费：

```kotlin
@Immutable
data class FrostedPageBackground(
    val backdropColor: Color?,       // 模糊背景图平均色（已缓动）；null = 尚未采样
    val frostedAlpha: Float,         // 导航壳既有 220ms 进出缓动值
    val contentScrimAlpha: Float,    // 用户可调内容区遮罩
    val sidebarScrimAlpha: Float,    // 用户可调侧边栏遮罩
    val themeBackground: Color,      // MaterialTheme.colorScheme.background
) {
    val active: Boolean
    fun contentBackground(): Color
    fun overlayBackground(baseColor: Color): Color
}
```

`contentBackground()` 按导航壳真实绘制顺序逐层 `compositeOver`，**不引入新的近似公式**：

```
l1 = backdropColor @ frostedAlpha           over themeBackground
l2 = themeBackground @ (1 - frostedAlpha)   over l1
    frostedContentPanelColor                over l2
```

`frostedAlpha = 0`（毛玻璃关闭 / 淡出完成）或 `backdropColor == null`（未采样）时该式恒等于 `themeBackground`，**故「仅在开启毛玻璃背景时生效」由公式本身保证，不靠额外分支**。

`overlayBackground(baseColor)` 在 `contentBackground()` 之上再叠 `navigationOverlaySurface`（`YanamixNavigationScaffold.kt:228-243`）的两层，供媒体库左上角服务器胶囊等内容区浮层使用。

### 2. 背景图平均色由导航壳采样

新增 `FrostedBackdropSampler`（`ui/foundation/image/`，expect + android/desktop actual）：`suspend fun averageColor(image: Image): Color?`，缩放到最长边 256px 后求 **sRGB 各通道平均**，与 `HeroImageLuminanceAnalyzer` 同缩放口径、同 `Dispatchers.Default`、同 `BitmapImage` 取位图方式。

- **求平均色而非平均亮度**：合成必须逐通道在 sRGB（gamma）空间做——这正是 GPU 的行为，也正是 `Modifier.blur` 的行为；先把图压成一个亮度标量再与遮罩混合会在中间调产生可观误差（0.52 遮罩 + 纯黑图一例：正确合成 0.219，亮度直混 0.494）。
- 按用途独立命名，沿用 `HeroImageLuminanceAnalyzer.kt:5-12` 已写明的「按用途区分分析器」约定（`CoverColorExtractor` 取主题种子、`HeroImageLuminanceAnalyzer` 判 hero 顶部按钮明暗、本采样器判毛玻璃可读性），不把新语义塞进现有 hero 分析器。

`NavigationFrostedBackdrop` 新增 `onBackdropSampled: (String, Image) -> Unit`，在既有 `Crossfade(targetState = imageUrl)` 内把**捕获的该层 url** 与图片一起上报；导航壳 `LaunchedEffect` 采样后写入状态。带 url 上报是为了让淡入中的新图样本覆盖旧图样本（latest-wins），与 ADR-0031 v1.7 的场景种子 latest-wins 同构。

采样只在毛玻璃可视（`frostedVisible`）时发生——`NavigationFrostedBackdrop` 本身就只在该条件下组合。

### 3. 变色规则：按 WCAG 对比度决定「是否变」，而非无条件反色

`readableOnPageBackground(preferred)` 的纯函数内核：

```kotlin
fun readableColorOnBackground(preferred: Color, background: Color): Color {
    val current = contrastRatio(preferred.compositeOver(background), background)
    if (current >= MinReadableContrastRatio) return preferred        // 区分度够 → 不变色
    val white = Color.White.copy(alpha = preferred.alpha)
    val black = Color.Black.copy(alpha = preferred.alpha)
    val whiteRatio = contrastRatio(white.compositeOver(background), background)
    val blackRatio = contrastRatio(black.compositeOver(background), background)
    return if (whiteRatio >= blackRatio) white else black
}
```

- `contrastRatio` 用 WCAG 2.1 定义 `(Lmax + 0.05) / (Lmin + 0.05)`，`L` 取 `Color.luminance()`。
- **`MinReadableContrastRatio = 4.5f` 是 WCAG 2.1 AA 正文对比度**，属客观外部标准，非拍脑袋阈值（AGENTS.md「新增上限」条件 2）。它只决定「是否启动变色」，不截断任何内容、不改变正常成功路径。
- **替换永不劣化，且这是可证的不变式**：纯黑（L=0）与纯白（L=1）是相对亮度的两个端点，任何 `preferred`（含半透明合成后）的亮度都落在两端之间；WCAG 对比度关于「与背景的亮度距离」单调，故 `max(白, 黑) >= preferred` 恒成立。因此**不需要**「仅当替代色更优才替换」之类的守卫——那是不可达分支。
  - 注：本项是测试阶段修正的。初版按 §背景 量化表以为「默认 0.52 遮罩 + 纯黑图」时主题近黑字（4.41）优于白字（3.90）所以不该换，据此加了一道「更优才换」守卫。该守卫被新增用例 `flipsEvenWhenNeitherPolarityReachesAaBecauseBlackAndWhiteBracketAnyPreferredColor` 抓出：那种情形下真正的对手不是白字，而是**纯黑**（4.58），仍优于近黑主题色。守卫因此既不必要、又会让「未达 AA 却不改进」成为可能，已删除。视觉上该情形是 `#1B1B1F → #000000`，肉眼几乎无差，不构成突兀反色。
- 半透明 `preferred`（如详情次要文本的 `alpha = 0.85f`）先 `compositeOver(background)` 再算对比度，反色后保留原 alpha。
- 反色目标取纯黑 / 纯白：与详情页既有口径一致（`DetailsScreen.kt:764/798/2049` 早已用 `Color.White` / `Color.Black`），且不吃封面动态染色（ADR-0031 §4.2 取色会让 `onSurfaceVariant` 随封面漂移，L789-794 已就此记录过决策）。

**极性成对色**（错误提示红、文本阴影 halo）不适用反黑白，改为按 `contentBackground().luminance() < 0.5f` 选既有的深 / 浅变体，即只把判定输入换成真实背景，保留原有配色语义。

### 4. 缓动：背景色缓动 + 前景色缓动（与顶部按钮同节奏）

`backdropColor` 在导航壳侧经 `animateColorAsState(tween(SceneThemeTransitionMillis))` 缓动，
**目标为 `sampled ?: themeBackground`**：

- 首次采样前目标即主题背景 → 合成式恒等于主题背景，行为与改动前完全一致；首样本到达时从主题背景缓动到样本色，
  恰好对应背景层「`background` 底 → 图淡入」的真实过程。
- 与 `NavigationFrostedBackdrop` 的 `Crossfade(SceneThemeTransitionMillis)` 同拍，翻页换图时背景与判定同步过渡。

> **v1.3（2026-08-21）前景色也缓动（小变更）**：以下 v1.0 的「文本色阶跃、不插值」已废弃 / Superseded。
>
> **旧决策（Superseded）**：文本色由缓动后的合成背景**阶跃**导出（黑↔白不插值），理由是插值会让文字在过渡中途
> 穿过中灰，而中途背景恰好也在中灰 → 那一刻对比度最低。
>
> **推翻依据**：用户实际观感反馈「过于生硬」，并明确要求参考详情页顶部返回 / 刷新按钮的变色过渡。
> 而那套按钮 tint 早就是 `animateColorAsState(tween(300, FastOutSlowInEasing))` 的插值方案且观感可接受——
> 即「穿过中灰」这一顾虑在真实节奏下的代价，小于阶跃变色的突兀感。原顾虑属未经观感验证的理论推断。
>
> **当前方案**：新增 `PageForegroundTransitionMillis = 300`，**由文本侧与按钮侧共用**
> （`PageBackTopBar` 的 `buttonTint` 改读该常量），使「同一页上按钮与文本同一变色节奏」由代码而非注释保证。
>
> 分两类缓动，避免引入新的滞后问题：
>
> 1. **中性黑白前景与成对色**（`neutralPageForegroundColor` / `pageForegroundPairColor`）：两端都是常量，
>    直接对结果色 `animateColorAsState`。
> 2. **主题色前景**（`readableOnPageBackground` / `readableOnOverlayBackground`）：只对「校正引入的差量」缓动。
>    `preferred` 通常是 `onSurface` 之类的主题色，会随场景动态主题的 480ms 全色板动画逐帧变化；若在其外整体套
>    一层 300ms 跟随动画，文本色会明显**滞后于同页其它元素**。故改用 0→1 进度在 `preferred` 与校正色之间插值
>    （`animateForegroundCorrection`）：稳态返回精确端点（进度 0 时就是 `preferred` 本身，主题动画直通），
>    只有判定翻转的那 300ms 才走插值。
>
> **不缓动的两处**（刻意）：明 / 暗 logo **素材变体**选择与媒体库推荐图的**预热侧**判据。前者是「换一张图」、
> 无法插值；后者必须与渲染侧结论逐帧一致，否则预热的不是渲染要用的那张。二者继续用原始布尔
> `isNeutralPageForegroundLight()`。详情页顶部按钮的 `useLightButtons: Boolean?` 协议同理保持二值，
> 缓动由其下游 `buttonTint` 承担（本来就有）。
>
> 未改动画时长 / easing 之外的任何参数，不新增 delay、超时、轮询、重试或静默回退。

### 5. 生效范围

顶部大图上的文本（详情页 hero 元信息 / 流派 / 简介，媒体库推荐区信息行 / 简介行）统一为 `bodyMedium` + `pageOverlayTextShadow()`（v1.4）——它们压在明度不定的封面上，除颜色自适应外还需要 halo 提供轮廓；halo 取前景反色且与前景共用同一判定与缓动，故不会出现「白字配白 halo」。

**纳入**：媒体库页与详情页中落在毛玻璃背景上的文本 / 随文图标——分区标题、hero logo 文本与元信息 / 流派 / 简介、透明卡（集 / 章节 / 演职人员 / 季 / 跨服务器）的标题与副标题、媒体信息栏、外部链接栏、错误提示、空态文案、内容区浮层（服务器胶囊）。

**排除**（自带不透明容器，其文本对比度由容器自身保证，反色反而会压坏）：

- `surfaceVariant` 实底：详情轨道卡（L3206-3210）、集 / 章节 / 演职人员 / 季卡内的**缩略图占位块**（L1584/1805/1905/2017）、媒体库推荐空态底（`LibraryScreen.kt:895`）。
- `surface` 实底浮层：详情 L1332、L1467-1469。
- `primary` / `primaryContainer` 按钮与角标、`Color.Black @ alpha` 的图上角标、弹窗 / 菜单 / BottomSheet。
- **侧边栏 / 底部导航栏 / 竖屏抽屉**：已有 ADR-0031 v1.1 之后的按明暗分档取色与单层 `sidebarScrimAlpha` 遮罩机制（`YanamixNavigationScaffold.kt:1366-1381`），且用户本次诉求限定为「页面文本」。列入 `docs/stage-follow-ups.md` 待分配阶段。

### 5b. 一页只能有**一套**明暗规则（顶部按钮 / logo 素材 / 圆点 / halo）

页面上有一批元素只能表达**明 / 暗二值**而非任意颜色：

- 详情页顶部返回 / 刷新按钮与同行标题（`PageBackAction` 的 `useLightButtons: Boolean?` → 白 / 黑 / `onSurface`）
- 明 / 暗两版 logo 素材的选择（`MediaImageKind.Logo` vs `LogoLight`）及其文字回退 `DetailsLogoText`
- 媒体库推荐区指示器圆点、hero 前景中性色 `onHeroColor`
- 详情页文本阴影 halo（取前景的**反色**）
- 深 / 浅成对的错误提示红（`#FFB4AB` 配深背景 / `#B3261E` 配浅背景）

**它们必须与同一背景上的页面文本得出同一个结论。** 为此在 `ui/foundation` 提供
`neutralForegroundIsLight(themePrefersLight, background)` —— 与 `readableColorOnBackground` **共用同一判据**
的二值版，并由 `FrostedPageBackgroundTest.neutralForegroundIsLightAgreesWithReadableColor` 锁定二者恒等；
Composable 入口 `isNeutralPageForegroundLight()`。

**不得再另立 `background.luminance() < 0.5f` 这套第二阈值。** 两套阈值在中间调必然分歧：亮色主题 + 默认
0.52 遮罩 + 暗背景图，合成亮度 ≈0.22 —— 亮度阈值判「深背景 → 用白」，而白字对比度仅 3.9、黑字 5.4，
对比度判据正确地保持黑字。结果就是同一背景上「按钮白、分区标题黑」，且白的那个还更难读。

原 `isPageBackgroundDark()` 已**删除**（而非留着不用）：留下两个语义近似的入口，只是等着下一次有人挑错那个。

#### hero 原图上的按钮仍用局部采样（这一条不变）

按钮在页面顶端时压在 hero 原图的**顶部区域**上。hero 由页面自己绘制、画在内容区遮罩**之上**，
`detailsHeroBottomFadeModifier` 只淡出底边——所以按钮下方既没有遮罩也没有模糊，本机制那套
「整页模糊平均色 ⊕ 遮罩」的合成在该位置不成立。

hero 与毛玻璃背景层恰好用同一个 URL（都取 `detailsPageBackdropUrl(detail)`），故二者差别纯粹是
「顶部 25% 局部采样」对「整张图平均」，前者严格更准。具体会做坏的场景：整体偏暗但顶部有亮天空的横版
backdrop——整页平均判「暗」→ 白按钮 → 白图标压在亮天空上恰好不可读；顶部区域采样判「亮」→ 黑按钮，正确。

因此 `HeroImageLuminanceAnalyzer.analyzeTopRegion` 判据保留，只在「hero 原图判不出来」时回退到
`isNeutralPageForegroundLight()`：

1. **按钮已滚出 hero 区**：此后按钮与页面文本同处一个背景，必须同色（这正是 v1.1 判断失误处——
   当时只统一了判定**输入**，却让该分支继续用亮度阈值，规则没统一）。
2. **`heroImageLuminance == null`**（图未加载完 / 无 backdrop）：hero 区透出的正是毛玻璃合成背景。
   - 其中非内容态（加载 / 错误）值得单独说明：`DetailsScreen` 会 `onPageBackdropChange(null)`，但 app-shell
     的处理**忽略 null**（加载中保留上一成功图源，ADR-0031 v1.7），故此期间毛玻璃通常仍在生效。
     原注释「上报 null，导航壳回退纯色底」与该处理不符，已一并更正。

两处回退在毛玻璃未生效时保留 `null`（主题默认 `onSurface`）语义，不把非毛玻璃页的按钮改成纯黑 / 纯白。

判定抽为纯函数 `detailsTopButtonUseLightButtons(...)`，由 `DetailsTopButtonThemeTest` 覆盖，其中
`pageForegroundBranchMirrorsPageTextExactly` 专门锁定「滚出 hero 后按钮结论 == 页面文本结论」。

### 7. 毛玻璃态下页面不再自绘第二层整页模糊（v1.5）——**已废弃 / Superseded（v1.6 回退）**

> **本节已废弃，不要照此实施。** v1.5 落地后回退，原因见 v1.6 修订记录：
> ① 引入 UI 缺陷（用户在真机上确认）；
> ② 真机收益不足以让目标路径进入帧预算（p50 47.55 → 16.31ms，仍 89% 掉帧）；
> ③ 对用户主诉的媒体库↔详情路径**完全无改善**（该路径动画期本就贴地板，停顿属缺陷 C）。
> 本节内容保留作为「已排除方案」的记录：其中的成本实测与「两层意外叠加」的事实认定仍然有效，
> 仅**结论与改法**被推翻。若重新接手这个方向，先读
> `docs/fix-reports/stage-8-page-transition-jank-ledger.md` 的 P1 小节。

以下为 v1.5 原文（仅存档）：

**问题**：媒体库推荐区在「条目无 Backdrop 也无 Thumbnail」时走竖版海报兜底分支——把 Primary 海报
拉满 hero、`blur(32dp)` 作铺底，再把清晰海报按 40% 居中叠上。而整窗毛玻璃背景按**同一优先级**取图
（`recommendationPageBackdropUrl`：Backdrop > Thumbnail > Primary），在该分支里取到的是**同一张图、
同一个 URL**。于是一帧内存在**两个整页级 `RenderEffect` 层，模糊同一张图**。

这不是设计：hero 兜底模糊（`1e98f1df`，2026-06-19）比整窗毛玻璃背景（`467a60d0`，2026-07-23）
早一个多月落地，后者引入时未回头处理前者。

**成本**（真机 2560×1392 / 165Hz，预算 6.06ms）：媒体库→分区浏览过渡的动画帧间隔
p50 **47.55ms、100% 掉帧**，300ms 动画只跑出 10 帧。而关掉**任意一层**即降到 ~10ms
（整窗关 9.57 / 面板关 10.71 / 两层都关 10.31）——**非叠加**，属阈值/交互效应。
按面积叠加本应分别落在 ~21 / ~26ms。逐站点单变量实证见
`docs/fix-reports/stage-8-transition-fillrate-investigation.md` §六、§六之二。

**决策**：毛玻璃生效时，海报兜底分支**不再自绘模糊铺底**，直接透出导航壳铺在整窗的模糊底。

判据沿用既有的 `opaquePlaceholder`（= `!frostedPageBackgroundEnabled || role == Incoming`），
不新增参数：

- **非毛玻璃态**：照旧自绘。那时它是 hero 唯一的铺底，必需。
- **毛玻璃态的入场层（`Incoming`）**：照旧自绘。入场层不透明是 ADR-0035 §四「无缝切换」不变量的前提
  （要盖住下方离场页，以及离场页视差左移在右侧露出的容器缝），**不得因本优化而破**。
- **毛玻璃态的静止页 / 离场层**：跳过。这正是导航过渡期真正参与合成的两层。

复用同一判据而非新增开关，是为了让「何时必须不透明」这一个决定只有一处来源，两处不会各自漂移。

**门控与取色的重新接线**：原先资源就绪门控（`onSuccess` / `onTerminalError` → `onPrimaryImageTerminal`）
与场景取色上报（`onImageLoaded` → `onPrimaryImageLoaded`）都挂在模糊铺底那一层上。跳过它时这两条
必须改由居中清晰海报承担，否则**门控永不放行、场景色永不上报**。两层的 `url` 与 `fullSize` 完全相同
⇒ `ImageRequestIdentity` 相同 ⇒ 共用同一内存缓存条目，不多发请求、取到的也是同一张位图。

**顺带修正本 ADR 自身的一处前提违背**：`readableOnPageBackground` 判定用的
`frosted.contentBackground()` 建模的是「整窗模糊图平均色 + 内容区遮罩」，而**不是** hero 自绘的那层
不透明铺底。故在本分支中，改动前文本实际压在满不透明的 hero 铺底上，却按「整窗图 + 0.52 遮罩」
这个系统性偏暗偏平的估计去判可读性——§1 的前提在该分支里本就不成立。改动后文本真正落在整窗合成底上，
判定与现实一致。

**已知视觉变化**（用户在方案选择时已确认接受）：该分支的 hero 铺底会
① 受内容区遮罩（默认 `frostedContentScrimAlpha = 0.52`）压暗；
② 模糊半径由 32dp 变为整窗那层的 48dp（用户可调）；
③ 裁切范围由「内容面板」变为「整窗 + `scale 1.08`」，构图略有不同。
其中 ① 的幅度随用户遮罩设置放大。

### 6. 已知近似

整页取**一个**平均色，不做分区判定。依据：默认 48dp 模糊（`frostedBackdropBlurDp` 8f..96f）+ 遮罩已使背景大幅均质化，单一平均色足以判定极性；分区判定需要按文本位置反查模糊图局部色，成本与复杂度都远高于收益。**本 ADR 不声称逐像素正确**，只声称把判定输入从「与背景无关的主题色」修正为「与背景真实相关的整页平均合成色」。若后续出现明显分区误判，再按中变更流程扩展。

## 影响

| 模块 | 变更 |
|---|---|
| `shared/ui/foundation` | 新增 `theme/FrostedPageBackground.kt`（公开 CompositionLocal + 纯函数 + Composable 读取器）、`image/FrostedBackdropSampler.kt`（expect + android/desktop actual）；`component/YanamixNavigationScaffold.kt` 采样并提供上下文 |
| `shared/feature/library` | `LibraryScreen.kt` 页面文本改经 `readableOnPageBackground` / `effectivePageBackgroundColor` |
| `shared/feature/details` | `DetailsScreen.kt` 同上；既有 11 处 `background.luminance() < 0.5f` 中属页面文本的改判真实背景，属不透明容器的保留 |
| 测试 | `ui/foundation/commonTest/theme/FrostedPageBackgroundTest.kt` 覆盖对比度公式、分层合成、变色 / 不变色 / 不劣化替换、毛玻璃关闭恒等，以及**二值版与颜色版恒等**这一不变式；`feature/details/commonTest/DetailsTopButtonThemeTest.kt` 覆盖顶部按钮判据与「滚出 hero 后与页面文本同色」（见 §5b） |

不新增 route、不改顶层目的地、不改 ADR-0006 导航状态边界、不改 `SettingsRepository` 设置键、不新增用户可见文本（故无 i18n 增项）、不改毛玻璃既有视觉参数（220ms 进出、480ms 换图、默认 48dp / 0.52 / 0.55）。

## 备选方案与不采用理由

1. **整页子树反转 `ColorScheme` 极性**（`onSurface` 与 `surface` 一起翻）：覆盖面最广且不透明容器自洽，但会把容器色、强调色、边框一起翻掉，与仍保持原极性的侧边栏割裂，且用户诉求只是文本变色。过度。
2. **只覆盖 `onSurface` / `onSurfaceVariant` 而不动容器**：不透明容器（轨道卡、空态底、`surface` 浮层）上的文本会被连带反色成同色不可读，是明确回归。
3. **抬高遮罩下限使背景永远够亮 / 够暗**：改变用户显式可调项的语义，等于用隐藏限制替用户做决定，违反 AGENTS.md「禁止无依据的硬编码限制」。
4. **给所有页面文本无条件加描边 / 阴影**：详情页已有 halo 且仍不可读（halo 只提升边缘辨识，不解决同色压同色）；且会改变两页在纯色模式下的既有观感。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-24 | v1.6 | **回退 v1.5**：§7 标记为已废弃 / Superseded，`LibraryScreen` 海报兜底分支恢复无条件自绘模糊铺底、就绪门控与取色上报恢复挂在该层上，删除 `LibraryRecommendationPosterWashDesktopTest` | 用户在真机上发现 v1.5 引入 UI 缺陷；且实测收益不足以达标（目标路径 p50 47.55 → 16.31ms，仍 89% 掉帧、帧/段 13.5 而满帧应约 49），对用户主诉的媒体库↔详情路径更是毫无改善（该路径动画期本就贴 6.04ms 地板，可感知停顿属缺陷 C，与 blur 无关）。另有一条反常观测支持另寻方向：v1.5（16.31ms）反而不如实验档位 D/E（9.57 / 10.71ms），推测因 D/E 保留了不透明海报、遮挡了整窗模糊层，而 v1.5 跳过后 hero 透明使整窗层必须完整合成。§7 的成本实测与「两层意外叠加」事实认定仍有效，仅结论与改法被推翻 |
| 2026-08-23 | v1.5 | 毛玻璃态下页面不再自绘第二层整页模糊（中变更）：媒体库推荐区海报兜底分支在 `opaquePlaceholder` 为假（= 毛玻璃生效且非入场层）时跳过 `blur(32dp)` 铺底，直接透出整窗模糊底；资源就绪门控与场景取色上报改由居中清晰海报承担；新增 `LibraryRecommendationPosterWashDesktopTest` 双向钉住 | 该分支与整窗毛玻璃按同一优先级取图，实为**同一张图被模糊两遍**，且 hero 兜底模糊比整窗毛玻璃早一个多月落地（`1e98f1df` vs `467a60d0`），属意外叠加而非设计。真机实测一帧内两个整页 RenderEffect 层共存使媒体库→分区浏览动画帧间隔 p50 达 47.55ms（165Hz 预算 6.06ms、100% 掉帧、300ms 动画只跑 10 帧），关掉任意一层即降到 ~10ms（非叠加，阈值效应）。入场层不透明为 ADR-0035 §四不变量前提，故沿用 `opaquePlaceholder` 判据予以保留。顺带使 §1 的「真实合成背景色」前提在该分支首次真正成立 |
| 2026-08-21 | v1.4 | hero 文本阴影上提为共享实现（小变更）：详情页私有的 `rememberDetailsOverlayTextShadow` 移入 `ui/foundation` 为 `pageOverlayTextShadow()`（halo 色继续经 `pageForegroundPairColor` 得出，故与前景共用同一明暗结论与缓动），详情页三处调用点改用共享实现、私有副本删除；媒体库推荐区信息行与简介行字号 `bodySmall`→`bodyMedium` 并接入同一 halo | 用户要求「媒体库顶部推荐的信息行和简介行加大字号并加入文本阴影，阴影实现参考媒体详情页」。两页顶部大图文本本属同一类元素，此前媒体库用 12sp 且无 halo，压在明度不定的封面上偏小偏糊。上提而非复制：offset / blurRadius 一旦分叉，两页观感就会漂移 |
| 2026-08-21 | v1.3 | 前景色由阶跃改为缓动（小变更）：v1.0 的「文本色阶跃、不插值」标记 Superseded；新增 `PageForegroundTransitionMillis = 300`（FastOutSlowIn）并**由文本侧与详情页顶部按钮 tint 共用**；中性黑白前景与成对色直接对结果色缓动（`neutralPageForegroundColor` / `pageForegroundPairColor`），主题色前景只对校正差量缓动（`animateForegroundCorrection`，避免 480ms 全色板动画被 300ms 跟随动画拖出滞后）；logo 素材变体与媒体库预热侧判据刻意保持阶跃 | 用户反馈变色「过于生硬」并要求参考顶部返回 / 刷新按钮的过渡动画。原「阶跃以免穿过中灰致对比度最低」是未经观感验证的理论推断，而按钮那套 300ms 插值早已在用且观感可接受，说明该代价小于阶跃的突兀感 |
| 2026-08-21 | v1.2 | 收敛为**单一**明暗规则（中变更）：新增 `neutralForegroundIsLight` / `isNeutralPageForegroundLight`（与 `readableColorOnBackground` 共用判据的二值版，测试锁定恒等），**删除** v1.0 引入的 `isPageBackgroundDark()`；顶部按钮滚出 hero 后的分支、logo 素材变体（含媒体库预热侧）、指示器圆点、文本阴影 halo、错误红成对色全部改用该单一规则；`detailsNeutralForeground` 直接由布尔驱动，不再外套 `readableOnPageBackground`（避免主 / 次文本各判一次而落到相反极性）。改写 §5b | 用户指出：hero 滚走后按钮与页面文本同处一个背景，理应同色。复核确认 v1.1 只统一了判定**输入**、未统一判定**规则**——按钮走 `luminance() < 0.5`、文本走 WCAG 对比度门控，在中间调（如亮色主题 + 0.52 遮罩 + 暗背景图，合成亮度 ≈0.22）给出相反答案：按钮白（3.9）、分区标题黑（5.4），且白的更难读。两套阈值共存本身就是缺陷源，故删掉其中一套 |
| 2026-08-21 | v1.1 | **已部分废弃 / Superseded（见 v1.2）**——「不并入」只对 hero 原图上的分支成立，滚出 hero 后的分支必须并入。追加 §5b：详情页顶部返回 / 刷新按钮**不并入**本机制（其顶部区域局部采样严格更准，并入会把「整体偏暗但顶部亮」的横图做坏），但修掉其中两处同属本轮缺陷类的判定输入错误（滚出 hero 区后的分支、hero 原图判不出来时的 `null` 回退）；判据抽为纯函数并补 `DetailsTopButtonThemeTest` | 用户提出「顶部按钮用了另一套动态变色机制，统一是否合适」。评估确认按钮物理位置下方无遮罩、无模糊，本机制的合成模型在该位置不成立，故不统一；但评估同时暴露了两处真实的判定输入错误 |
| 2026-08-21 | v1.0 | 初版：毛玻璃页面文本按 WCAG AA 对比度自适应变色 | 用户反馈亮色模式黑背景 / 暗色模式亮背景导致页面文本不可见；根因为可读性判定只看主题 `background`、不看真正落在文本下方的模糊图 + 用户可调遮罩 |
