## ADR 0007: 阶段 2 feature 状态采用 StateHolder + StateFlow

- 状态: 已接受
- 日期: 2026-05-25
- 相关: `docs/stage-2-ui-shell-fakeloop-plan.md`、`docs/01-initial-project-structure.md`

### 背景

阶段 2 需要建立 server-management、library、search、details、player、settings、diagnostics 七个最小 feature 页面，并用 fake repository / fake player 驱动 loading、error、empty 和正常态。项目目标平台包含 Android、desktop 与后续 TV，feature 与 UI 不按平台拆。

状态持有需要满足：commonMain 可用、可测试、以 `StateFlow` 暴露 UI state、不把 Android lifecycle 或具体导航库泄漏进 feature 公共契约。

### 决策

阶段 2 的 feature 状态采用普通 Kotlin `StateHolder` + `StateFlow<UiState>`：

- 每个 feature 定义自己的 `UiState` 与 `StateHolder`，状态公开为只读 `StateFlow`。
- 状态持有者依赖 domain repository、`shared/data` facade、`MediaPlayer` / `PlaybackUseCase` 等抽象，不依赖平台实现、datasource 实现或播放器后端。
- Composable route 负责创建/持有对应 `StateHolder`，把 UI 事件转成状态持有者方法调用。
- 状态持有者使用传入的 coroutine scope 或内部明确生命周期入口；释放由 route / app-shell 负责，不在 feature 内读取平台 lifecycle。
- loading、error、empty、data 都显式进入 `UiState`，错误不伪造成空数据。

### 否决的替代方案

1. **直接使用 AndroidX/KMP ViewModel 作为 feature 公共契约**：生态成熟，但会把 lifecycle 方案提前绑定到所有 feature；阶段 2 只需要可测试的 commonMain 状态流。否决，后续可在不改 UI state 的前提下包一层 ViewModel。
2. **在 Composable 内直接管理所有业务状态**：实现快，但测试困难，也容易让页面重组逻辑与业务加载逻辑混杂。否决。
3. **让 repository 直接暴露页面状态**：会把 UI 三态和导航事件下沉到 data 层，破坏 feature 边界。否决。

### 后果

正面:

- feature 状态完全在 commonMain，可直接单元测试。
- UI 只消费 `UiState`，fake data 与后续真实 data 可通过同一接口替换。
- 不提前绑定 Android lifecycle、具体导航库或 DI 框架。

负面/风险:

- route / app-shell 需要明确管理 StateHolder 生命周期。
- 相比成熟 ViewModel，需要自行约定事件收集与释放方式。

缓解: StateHolder 命名、生命周期入口和 `UiState` 三态结构在阶段 2 保持一致；若后续引入 KMP ViewModel，优先让 ViewModel 包装现有 StateHolder，而不是重写 feature 状态模型。