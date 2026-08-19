# Stage 8：顶层导航与动态主题动画重叠性能修复

## 问题

Windows Desktop 在毛玻璃与场景动态主题同时开启时，离开或切回媒体库/详情页会出现导航掉帧。归档调查通过真实窗口四组合、单变量探针和 JFR 确认主因不是 48dp blur 核本身，而是：

1. `animateColorSchemeAsState` 在 480ms 内逐帧更新 48 个颜色字段并构造新 `ColorScheme`。
2. `YanamixTheme` 用该 scheme 包裹整棵 `YanamixNavigationScaffold`。
3. 顶层 300ms `AnimatedContent` fade 同时保留来源页与目标页两棵 live `NavDisplay`。
4. 两棵大量消费 `MaterialTheme.colorScheme` 的页面树在同一时段一起重组/绘制，形成乘法成本。

归档证据：`.trellis/tasks/archive/2026-08/08-19-glass-dynamic-theme-navigation-jank/research/findings.md`。该调查任务保持归档，未重新开启或修改。

## 文档决策

本修复改变 ADR-0033 §5 的过渡期主题语义，按中变更处理：

- ADR-0033 v1.6：旧“顶层过渡期立即采用目标页 seed”规则标记 `Superseded`；改为同一 Transition running 时冻结、真正 idle 后提交最新目标。
- ADR-0031 v1.12：`sceneSeed` 生命周期、加载态/失败保留与 480ms 全字段动画不变；只延迟顶层 tab fade 期间的动画目标提交。
- Stage 8 plan/history v1.234：登记当前有效计划与修复验证范围；合并 dev 时因 v1.228-v1.233 已占用而顺延编号。

route、参数、顶层目的地、Nav3 backstack 均未改变，因此导航地图无需修改。

## 修复 seam

app-shell 现在显式持有顶层标签切换的唯一 `Transition<NavTab?>`：

- 该实例驱动既有 `tabTransition.AnimatedContent`。
- 同一实例提供 `isRunning || currentState != targetState` 真实运行信号。
- `TabTransitionThemeTargetCoordinator<T>` 在 running 时返回已提交目标；idle 时直接提交调用方当前 latest target。
- 不保存 pending 队列，因此快速连续切 tab 或期间 seed 多次变化不会补播中间主题动画。
- 主题目标保存为结构稳定的 `SceneThemeTarget(mode, systemInDark, seed, amoledBlack)`，不把每次重组新建的 `ColorScheme` 写回 Compose state。
- `animateColorSchemeAsState(sceneTarget)` 仍无条件调用，Compose hook 顺序稳定。

门控只针对平级顶层 tab fade。以下语义保持不变：

- 同一 tab 内媒体库推荐主导页换色。
- 详情封面取色变化。
- Library/Details 加载中或取色失败保留最近成功 seed。
- NavDisplay 栈内 push/pop 横向动画。
- 毛玻璃、220ms alpha、48dp 默认 blur、300ms 页面 fade、480ms 主题动画和全部用户设置。

## Test-first 过程

首个 tracer 先得到两个层次的 RED：

1. seam 不存在：测试编译失败，`Unresolved reference TabTransitionThemeTargetCoordinator`。
2. 加入直通 latest 的最小骨架：行为测试 1/1 失败，running 期预期保持 `library-scene`，实际变为 `settings-global`。

最小实现变绿后再逐项补充：

- 离开动态场景：running 冻结，idle 回全局目标。
- 切回动态场景：running 保持全局，idle 提交场景目标。
- 快速连续 tab / 期间目标再变：B/C/D 均不提交，idle 只提交 D。
- 同一 tab：transition idle 时每个目标立即提交。

精确测试最终全部通过。

## 自动化验证

### 构建与测试

- `:shared:app-shell:desktopTest --tests "*TabTransitionThemeTargetCoordinatorTest*"`：通过，4 个行为测试。
- `:shared:app-shell:compileKotlinDesktop`：通过。
- `:shared:app-shell:compileAndroidMain`：通过；仅证明 commonMain/Android 编译，不代表 Android 性能验证。
- app-shell 全测试：修复前 34 tests / 1 failure，修复后 38 tests / 1 failure；唯一失败仍为既有 `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`（`AppNavigationStateTest.kt:318`），新增 4 项全绿。
- ui-foundation 规划期基线已有 `ResolveColorSchemeTest.kt:12,27,40,47` 四个无关失败；本修复未修改 foundation 生产代码。

全部 Gradle 命令使用 Windows JBR 与 `gradlew.bat`，未使用 `./gradlew`。

### Windows 真窗口四组合

临时 app-shell desktopTest probe 直接组合生产协调器、同一 Transition、`YanamixTheme`、`animateColorSchemeAsState`、`YanamixNavigationScaffold` 和毛玻璃链；使用真实 `ComposeWindow`、1280×800dp、本地预载 2560×1600 PNG、四组合 × 离开/切回、4×4 拉丁方、两个独立 test JVM，并保存 CSV/JSON/JFR。

完整 480ms 视觉序列仍可能让双开总成本最高，因为该窗口在修复后包含“tab fade/毛玻璃阶段 + fade idle 后顺序启动的主题阶段”。该结果没有被隐藏：

| Run | 方向 | FrostedOnly | DynamicOnly | BothOn |
|---|---|---:|---:|---:|
| fixed-01 | 离开 | 6.115 | 6.098 | 6.122 |
| fixed-01 | 切回 | 6.116 | 6.082 | 6.140 |
| fixed-02 | 离开 | 6.310 | 6.171 | 6.619 |
| fixed-02 | 切回 | 6.230 | 6.081 | 6.482 |

为直接验证“双 live 树期间不再运行动画”，同一 probe 另以生产 Transition 的真实 idle 作为采样终点：

| Run | 方向 | FrostedOnly | DynamicOnly | BothOn | Both − 较慢单开 |
|---|---|---:|---:|---:|---:|
| overlap-01 | 离开 | 6.211 | 6.057 | 6.183 | -0.028 |
| overlap-01 | 切回 | 6.242 | 6.048 | 6.152 | -0.090 |
| overlap-02 | 离开 | 6.458 | 6.095 | 7.422 | +0.964 |
| overlap-02 | 切回 | 6.386 | 6.094 | 7.615 | +1.229 |

修复前归档两轮的四个观测单元全部为正（`+0.460 / +0.216 / +0.554 / +0.759ms`），即双开在两个方向、两个独立进程都稳定高于两个单开。修复后两负两正，旧稳定乘法排序不再成立；但 overlap-02 仍明显较慢，不能宣称每次运行都改善。Windows 调度、JIT、GC、毛玻璃整窗合成仍会放大单轮波动，p95/p99/超基线帧只作辅助，不设置绝对硬阈值。

原始证据位于新 Trellis 任务 `research/runs/fixed-01`、`fixed-02`、`overlap-01`、`overlap-02`。临时 probe、fixture 和测试依赖已从功能 worktree 删除。

## 限制与人工验收

- 性能调查和复测只覆盖 Windows Desktop，不能外推 Android。
- 真窗口 probe 使用确定性同型页面，不替代真实媒体库和详情页。
- 2026-08-19 用户在真实 Desktop 体验后确认“确实有优化到位”，并授权提交与收尾；真实体验验收通过。自动 probe 仍只作为机制与相对排序证据，不冒充用户操作矩阵。
- 完整视觉序列的两项功能仍顺序执行，总成本不会凭空消失；本修复只消除已经证实的重叠乘法，不关闭功能。

## 新增限制说明

本修复没有新增生产超时、长度/条数上限、重试上限、截断、降级或 fallback。唯一状态门控来自现有 Compose Transition 的真实 running/idle；没有固定 delay 或轮询。性能 probe 的 480ms settle 只复用既有主题动画时长隔离实验轮次，已随临时 probe 删除，不进入产品。
