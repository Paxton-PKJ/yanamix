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

## 〇、术语与用户主诉（**先读这一节，本轮曾因读错它而走偏**）

| 用户说法 | 代码中的路由 | 本文档用词 |
|---|---|---|
| **媒体库详情页面** | `AppRoute.LibraryBrowse` | 分区浏览 |
| **媒体详情页面** | `AppRoute.Details` | 媒体详情 |

两者**不是同一个页面**。用户主诉原文（2026-08-23 真机实测）：

> 在大窗口状态下，进入**媒体库详情**页面仍然有明显进入动画掉帧，从媒体库详情回到媒体库页面
> 也有明显掉帧但比进入好一点，在小窗口状态下均较为流畅。

⇒ **主诉路径是「媒体库 → 分区浏览」**，不是「媒体库 → 媒体详情」。
本轮中期一度把主诉读成后者，据此排出的优先级表结论相反（把 P1 判为「非主力」），
已于 2026-08-24 更正。**排序前务必先确认路径映射。**

三条主观描述与实测的对应（全部吻合，可作为口径自检）：
「进入最差」→ 媒体库→分区浏览 47.55ms / 100% 掉帧；
「返回稍好」→ 分区浏览→媒体库 10.6–12.6ms；
「小窗口流畅」→ 成本随窗口面积单调增长。

### 〇之二、用户 2×2 单变量（2026-08-24）——**本轮归因的最终依据，优先于本文档其余全部推断**

用户在真机大窗口、主诉路径（媒体库 → 分区浏览）上，对「**毛玻璃页面背景**」与「**媒体库封面取色**」
两个外观设置开关做了完整 2×2：

| 档 | 毛玻璃背景 | 封面取色 | 现象 | 落在哪个缺陷 |
|---|---|---|---|---|
| ① | 关 | 关 | **流畅** | 都没有 |
| ② | **开** | 关 | **启动时明显卡顿**，后续动画较流畅 | 只有 **C** |
| ③ | 开 | 开 | 启动卡顿 **+ 动画全程掉帧** | C **和** B |
| ④ | 关 | **开** | **动画全程掉帧**，启动无明显卡顿 | 只有 **B** |

两个因子各自只打中一个缺陷，正交且互不干扰。由此确定：

- **B（动画期持续掉帧）的源头是「封面取色」**，与模糊层无关（档④ 已关掉全部模糊仍全程掉帧）。
- **C（启动前单次长帧）的源头是「毛玻璃背景」**，与取色无关（档② 已关掉取色仍启动卡顿）。
- **两层模糊叠加不是主因**（用户原话）。此前 §六 把「两个整页 blur 层共存」列为最高优先级 P1，
  是在**没有把取色纳入变量**的情况下得出的——七档 blur 实验全程都开着取色，故 A 档的 47.55ms
  实际是「取色导致的逐帧整树重组」× 「模糊层」的合成结果，被整体记在了模糊头上。
  该归因已于 2026-08-24 更正，见 §四「缺陷 B-2」与 §六。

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
| **缺陷 B-2：主题门控的登记空档**（ADR-0033 v1.8） | 登记表经 `DisposableEffect` 晚一帧；离开场景页时 `sceneSeed = null` 不等数据，恰落在该空档 ⇒ 480ms 全色板动画抢跑并贯穿整段滑动 ⇒ 每帧整树重组 ⇒ 整窗 blur 每帧重跑卷积 | 单测复现→转绿；**真机四档验收待做**（详见下方专节） |

**通用规则（务必遵守）**：**导航壳里逐帧动画值绝不在组合期读**。连续量一律带 `State` 进绘制期
（`drawBehind` / `graphicsLayer` block），阶跃量经 `derivedStateOf`。

### 缺陷 B-2：主题门控的「登记空档」——**主诉路径动画期掉帧的真正主因**（ADR-0033 v1.8）

由 §〇之二 档④ 定位。链条（全部经代码核实，非推断）：

1. 开启「媒体库封面取色」⇒ `LibraryRoute` 提取推荐图主色 ⇒ `sceneSeed` 非空。
2. 点击进入分区浏览 ⇒ `App.kt` 的
   `LaunchedEffect(currentRoute, currentSceneDynamicEnabled) { sceneSeed = null }` 在**路由变化那一帧末**
   清空种子（**不等数据 / 图片 / 取色**）⇒ 下一帧主题目标从封面色变为全局色。
3. 而 `PageTransitionRegistry` 经 `DisposableEffect` 登记、**比组合晚一帧**，此刻 `running` 仍为 `false`
   ⇒ 协调器把它当 idle ⇒ **抢先提交新目标**⇒ `animateColorSchemeAsState` 的 47 路
   `animateColorAsState` 起跑 480ms。
4. 门控随后才生效，但动画**已在飞**，冻结目标对它无效 ⇒ 动画贯穿整段滑动。
5. 每帧写 47 个色板字段 ⇒ M3 `MaterialTheme` 就地 `updateColorSchemeFrom`（字段均为 `mutableStateOf`）
   ⇒ **每个读色组件每帧重组**：整棵壳层 + 过渡期两棵 live 页面树。
6. 其中 `NavigationFrostedBackdrop` 在组合期读 `MaterialTheme.colorScheme.background`
   （`YanamixNavigationScaffold.kt:894`），它正压在整窗 blur 层之上 ⇒ **该层每帧被置脏 ⇒ 2560×1392
   全分辨率卷积每帧重跑**。

逐帧对齐（N = 路由变化帧）：

| 帧 | 事件 | `running` | 协调器 |
|---|---|---|---|
| N | 路由变；目标页本帧不组合（§三 2） | false | 目标未变 |
| N 末 | `LaunchedEffect` 清空 `sceneSeed` | false | — |
| **N+1** | 目标变为全局色 | **仍 false**（登记未生效） | ❌ **提交，480ms 动画起跑** |
| N+1 末 | 条目登记 | true | 门控生效，但已晚 |

**这解释了此前解释不了的两件事**：

- 「**阈值/交互效应**」（关掉任意一层 blur 即回收几乎全部收益，而非按面积叠加）：不是阈值效应，
  是**乘法**——`逐帧整树失效 × 全分辨率模糊`。静态模糊层只需重合成、很便宜；一旦其内容被每帧置脏，
  卷积就每帧重跑。去掉任一乘数都会塌下来。
- 「**blur 半径无关**」（48↔24dp 全在噪声内）：成本由全分辨率读写带宽支配，与核宽无关。

**修法**：`PageTransitionRegistry` 增设 `registrationEpoch`（每次登记/注销真正应用时自增）；
协调器 `targetFor` 增收 `route` + `registrationEpoch`，判据改为「**路由变化后 epoch 须先变过一次，
`transitionRunning` 才算权威**」。不引入帧计数/超时，且不会永久冻结（即便某次路由变化没有过渡，
新条目仍会组合并应用其 `Register`，epoch 照样自增）。

**回归测试**：`StackTransitionThemeFreezeDesktopTest.leavingASceneRouteDoesNotCommitTheGlobalTargetBeforeTheSlideRegisters`
——先在修复前跑出失败（复现），再修复转绿。注意既有两例只覆盖「新种子在滑动期到来」方向，
其辅助函数 `enterTransitionRunning` 的文档「生产上无此风险」正是本缺陷的错误前提，已一并更正。

**待验收**：真机大窗口重跑 §〇之二 四档。**预期档③ 退化为档②**（启动仍卡、动画期转流畅）。
若不成立，说明还有第二个逐帧失效源，须重新定位而非叠加修补。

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

### 按用户主诉排序（2026-08-24 更正版）

同窗口 2560×1392、165Hz、地板：动画 6.04ms / 启动前 2.3ms。**这张表是后续优先级的唯一依据。**

| 路径 | 动画 p50 | 高出地板 | 掉帧率 | 帧/段 | 启动前长帧 |
|---|---|---|---|---|---|
| **媒体库→分区浏览（主诉，最差）** | **47.55** | **+41.5** | **100%** | **10.5** | **63.9**（全场最大） |
| 分区浏览→媒体库（主诉，次差） | 10.60–12.62 | +4.6–6.6 | 79–90% | 28–39 | 27.9–33.5 |
| 媒体库→媒体详情（用户未抱怨） | 7.12 | +1.1 | 29% | 56 | 28.9 |
| 媒体详情→媒体库（用户未抱怨） | 8.75–10.40 | +2.7–4.4 | 47–88% | 33–45 | 40.0–47.8 |
| 全纯色地板 | 6.04 | 0 | 2% | 47 | 2.3 |

主诉那条路**叠着两个独立问题**，两个都得压下去才可能流畅：

> **⚠️ 2026-08-24 更正**：下表的优先级排序**已作废**，它是在「未把封面取色纳入变量」的前提下排出的。
> 用户 2×2 单变量（§〇之二）证明动画期掉帧的主因是**主题门控的登记空档**（缺陷 B-2，已修，见 §四），
> 而非 P1「两层 blur 共存」。下表仅保留作历史记录与量级参考。**新的待办排序见本节末「更正后的待办」。**

| 优先级 | 问题 | 量级 | 已知有效手段 |
|---|---|---|---|
| **1** | 媒体库→分区浏览的**动画期** | 高出地板 41.5 ms | **P1**（47.55 → 16.31ms，−66%）——目前唯一实测有效的可发布改法 |
| **2** | 媒体库→分区浏览的**启动前长帧** | **63.9 ms**（详情路径的 2.2 倍） | 无。属缺陷 C；五个 blur 档位与 P1 全部无效（63.9 → 63.6） |
| 3 | 分区浏览→媒体库 | 动画 +4.6–6.6 ms、启动前 27.9–33.5 ms | P2（该页自绘）+ C |
| 4 | 媒体详情两向 | 动画期已接近地板（+1.1 ms） | 无事可做；其可感知停顿属 C |

即便 P1 完整保留，主诉路径仍会有约 16ms/帧的动画期 + 约 64ms 的启动停顿。

### 更正后的待办（2026-08-24，以 §〇之二 为依据）

| 优先级 | 问题 | 依据 | 手段 |
|---|---|---|---|
| **1** | **验收 B-2 修复** | 档③ 应退化为档② | 真机大窗口重跑四档；不成立则说明还有第二个逐帧失效源 |
| **2** | **缺陷 C（启动前单次长帧）＝ 毛玻璃背景** | 档② 关掉取色后仍「启动明显卡顿」，且档① 关掉毛玻璃即流畅 ⇒ **C 的因子是毛玻璃层，不是页面内容量** | 未定。注意这与旧 P3 的结论冲突：旧结论说「blur 对 C 无效」（五档无方向性趋势），但那五档**都开着毛玻璃**，只改半径——半径与「层是否存在」是两件事，需重测 |
| 3 | 分区浏览页自身绘制（旧 P2） | 档① 已流畅 ⇒ 该项在关掉两个开关后不构成可感知问题；仅在预算紧张时才值得动 | 卡片级 `Offscreen` 单变量 |
| ~~4~~ | ~~P1 两层 blur 共存~~ | **已降为非问题**：其 47.55ms 的主体来自 B-2 的乘数。B-2 修好后需重测才知还剩多少 | 暂不重启（见下） |

### P1 · 两个整页级 blur 层在一帧内共存 —— 已实施后回退；**2026-08-24 降级为「暂不重启」**

> **降级理由（2026-08-24）**：用户 2×2 单变量（§〇之二）证明动画期掉帧的主因是缺陷 B-2 而非本项。
> 本项此前测到的 47.55 → 16.31ms 收益，其中绝大部分实际来自「不再每帧重跑卷积」这一乘数被削弱，
> 而不是「少了一层模糊」。B-2 已修，**必须先重测**才知道两层共存还剩多少成本。
> 在此之前不重启本项——它带来过真实的 UI 缺陷，而其收益尚未在新基线上重新证明。
> 此前登记的前置条件「补记 v1.5 的 UI 现象」随之**不再阻塞**（用户已用更好的实验绕过了它）。

- 实施：`66439b4c`（毛玻璃态下海报兜底跳过自绘模糊，ADR-0050 v1.5）
- 回退：`715708c0` / ADR-0050 v1.6 —— **仅因引入 UI 缺陷**（用户真机确认，具体现象待补记）。
- **回退理由中曾列的另两条已作废**（它们基于把主诉读成媒体详情路径的错误前提）：
  「收益不足以达标」与「对主诉路径毫无改善」——实际上它正是主诉路径上**唯一**测出实质改善的改法。

**仍然有效的事实认定**：

- 两层整页模糊是**意外叠加而非设计**，模糊的是同一张图同一个 URL；hero 兜底模糊比整窗毛玻璃
  早一个多月落地（`1e98f1df` vs `467a60d0`）。详见
  `stage-8-transition-fillrate-investigation.md` §六之二。
- 成本是**阈值/交互效应而非叠加**：A 47.55 / D(整窗0) 9.57 / E(面板0) 10.71 / C(两层0) 10.31；
  关掉任意一层即回收几乎全部收益（按面积叠加本应落在 ~21 / ~26ms）。
- **数据相关、间歇性**：只在当前推荐条目缺 Backdrop+Thumbnail 时出现（探针 `分支=` 字段可确认）。

**重启时的首选变体**：**保持 hero 不透明 + 降分辨率模糊**，而不是跳过整层。依据是一条反常观测：
P1（16.31ms）反而不如实验档位 D/E（~10ms），推测 D/E 保留的不透明海报**遮挡了整窗模糊层**，
而 P1 跳过后 hero 透明、整窗层必须完整合成。若成立，该变体既能拿到更好的数字，
**又不会有「透出整窗层导致变暗变平」这类视觉退化——用户遇到的 UI 缺陷很可能正是这一类**。
前置：① 单变量验证「遮挡」机制；② 补记 v1.5 到底出现了哪些 UI 现象。

另：这条路**独有**的整窗 `alpha<1` 离屏层（枚举表 #2，分区浏览不在毛玻璃场景集合内 ⇒ 图源置空
⇒ 220ms 全窗淡出）P1 完全没碰，它同样构成「两层整窗离屏共存」，是第三个候选。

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
  > **⚠️ 2026-08-24 修正**：这句只能说明「**改半径**对 C 无效」。那五档**都开着毛玻璃**，
  > 而用户档①↔档② 的对比（关/开毛玻璃、都关取色）显示 C 的有无正是由毛玻璃层的**存在**决定的。
  > 「半径」与「层是否存在」是两个变量，此处曾混为一谈。C 的因子须按 §六「更正后的待办」重测。
- 档位 G 附带发现：push 侧目标页已是纯色时启动前长帧仍有 26.3ms
  ⇒ **该帧成本并非只来自目标页**，来源页首次被光栅化进其动画图层也占一部分。
- **媒体库↔媒体详情路径的动画期本就贴地板**（C 档 6.33 vs 地板 6.04）
  ⇒ 该路径的可感知停顿**全部**来自 C。但注意：**用户并未抱怨这条路**（见 §〇 术语）。
- **C 在主诉路径（媒体库→分区浏览）上是 63.9ms，全场最大**，是媒体详情路径 28.9ms 的 2.2 倍。
  故 C 不只是「详情路径的唯一残留问题」，它同时是主诉路径上的第二层问题。
- 用户曾圈定「1–3 完成后才重开 C」。是否重开待用户决定。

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
