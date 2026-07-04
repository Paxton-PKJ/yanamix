## ADR 0006: 阶段 2 导航采用 app-shell 自有导航状态

- 状态: 已接受（决策第 4 条「顶层不互相堆后退栈」自 2026-07-03 起被 ADR-0032 Superseded）
- 日期: 2026-05-25
- 相关: `docs/architecture/01-navigation-map.md`、`docs/stage-2-ui-shell-fakeloop-plan.md`、`docs/adr/0032-stage-8-per-tab-backstack-and-page-transitions.md`（部分 Superseds 本 ADR）、`docs/adr/0033-stage-8-navigation3-adoption.md`（兑现「路由契约稳定后替换导航库」迁移条款）

### 背景

阶段 2 需要用假数据打通 Splash、四个顶层目的地、Details、Player、Diagnostics 的最小链路。当前导航契约较小且已在 `docs/architecture/01-navigation-map.md` 固定：顶层 tab 不堆栈，详情/播放/诊断为 push，Details / Player 入参使用 `MediaRef`。

此时过早引入 Compose Navigation Multiplatform、Decompose、Voyager 等导航库，会把库选型、生命周期和多栈策略提前绑定到所有 feature；但阶段 2 的核心目标只是验证 app-shell、feature route 与 fake data 闭环。

### 决策

阶段 2 采用 `shared/app-shell` 自有的轻量导航状态：

- 路由用 Yanamix 自有的 sealed route / data class 表达，参数只使用 domain 类型或原始值；Details / Player 使用 `MediaRef`。
- app-shell 持有根导航状态：Splash 判定、当前顶层目的地、push 栈、当前激活 Server。
- ~~四个顶层目的地（ServerManagement / Library / Search / Settings）按 tab 语义切换，不互相堆后退栈。~~ **（Superseded by ADR-0032，2026-07-03）** 自 ADR-0032 起改为**各顶层标签各自保留独立回退栈**：切标签不再清空回退栈、返回时数据 + 界面位置全保留；页面切换新增过渡动画（标签互切淡入淡出、栈内 push/pop 横向滑动）。详见 `docs/adr/0032-stage-8-per-tab-backstack-and-page-transitions.md`。
- Details / Player / Diagnostics 作为 push 目的地，返回到来源。
- feature 只暴露 route 入口 Composable 与回调，不直接依赖具体导航库。

### 否决的替代方案

1. **阶段 2 直接引入 Compose Navigation Multiplatform**：能减少自写导航代码，但会把库 API 提前扩散到 app-shell 与 feature。阶段 2 的导航需求很小，收益不足。否决，后续可在路由契约稳定后替换。**（2026-07-04 更新：该「路由契约稳定后替换」迁移条款已由 ADR-0033 兑现——Stage 8 将导航实现替换为 Navigation 3 Compose Multiplatform；库耦合仅限 app-shell 壳层，feature 公开入口不变。）**
2. **阶段 2 直接引入 Decompose / Voyager**：适合更复杂的生命周期和多栈场景，但当前主链路不需要这些能力。否决，避免提前设计过重。
3. **让各 feature 自行导航**：会破坏 `app-shell` 作为根导航和组合层的边界。否决。

### 后果

正面:

- 阶段 2 无需新增导航库依赖，能更快完成假数据闭环。
- 路由契约保持 Yanamix 自有类型，后续替换导航库时 feature 改动面小。
- `MediaRef` 作为 Details / Player 入参的导航契约能直接落地。

负面/风险:

- app-shell 需要维护一份轻量 back stack 和 tab 状态。
- 若后续出现深链、多窗口、多 back stack、复杂生命周期需求，自有导航状态可能需要替换为成熟导航库。

缓解: route 类型、feature 入口与导航回调保持库无关；未来若引入导航库，优先只替换 app-shell 内部实现，不改 feature 的公开入口。