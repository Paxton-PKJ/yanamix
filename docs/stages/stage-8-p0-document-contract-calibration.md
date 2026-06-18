# Yanamix Stage 8 P0：文档与契约校准

本文记录 Stage 8 P0 的交付结果：adaptive UI 文档校准、wrapper 命名决策、裸 UI 使用点迁移清单，以及导航契约变更范围。

## 1. 校准范围

本轮已按项目规则读取固定文档：

- `AGENTS.md`
- `docs/01-initial-project-structure.md`
- `docs/02-development-order.md`
- `docs/stages/stage-8-ui-navigation-plan.md`
- `docs/stage-follow-ups.md`

任务相关文档：

- `docs/architecture/03-adaptive-ui.md`
- `docs/architecture/01-navigation-map.md`
- `docs/adr/0006-navigation-state.md`
- `docs/adr/0007-feature-state-holder.md`
- `docs/adr/0012-stage-5-playback-reporting-and-player-media-contract.md`

结论：

- `docs/architecture/03-adaptive-ui.md` 已存在，并被 Stage 8 plan 引用。
- 当前 P0 不改变 `docs/01-initial-project-structure.md` 的模块边界。
- 当前 P0 不改变已接受 ADR 的导航状态、feature state holder 或播放 UserData 边界。
- `docs/stages/changes/` 下没有 Stage 8 change proposal；本轮不需要新增大变更提案。

## 2. Adaptive UI 契约校准

`docs/architecture/03-adaptive-ui.md` 是 Stage 8 adaptive UI 的当前架构依据。本轮将窗口宽度模型命名校准为当前代码已有的 `WindowSizeClass`，并补齐 Stage 8 目标 CompositionLocal 契约。

当前代码基线：

| 现有代码 | 文件 | P0 结论 |
|---|---|---|
| `WindowSizeClass` | `shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/WindowSizeClass.kt` | 继续作为可用宽度断点模型。 |
| `LayoutProfile` | `shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/LayoutProfile.kt` | 继续表达 `SinglePane` / `DualPane` / `Grid` 页面布局，不替代 TV / form factor 判断。 |
| `InputProfile` | `shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/InputProfile.kt` | 语义等价于 Stage 8 文档中的 `InputMode`；P2 可迁移命名，但需保留兼容入口或一次性更新调用点。 |
| `LocalWindowSizeClass` / `LocalLayoutProfile` / `LocalInputProfile` | `shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/AdaptiveScaffold.kt` | P2 在此基础上补 `LocalInputMode`、`LocalAdaptiveLayoutSize`、`LocalUiFormFactor`、`LocalIsTv`、`LocalOrientationUi` 或等价入口。 |

新增模型边界：

- `UiFormFactor.Tv` / `LocalIsTv` 不得由 `WindowSizeClass.Expanded` 或 `LayoutProfile.Grid` 推断；TV 是 app 入口注入的运行形态。
- `LocalIsTv` 是 `LocalUiFormFactor.current == Tv` 的派生便捷入口，不是独立状态源。
- `InputMode` 决定点击目标、焦点预留和控制差异；`AdaptiveLayoutSize` 决定信息密度和导航布局档位，两者允许发散。
- feature、video-player-ui 与 app-shell 只能读取 adaptive local，不直接读取平台 API 判断形态。

ADR 判断：

- P0 只校准文档与目标契约，不修改代码 API，不替换现有 `InputProfile` / `LocalInputProfile`，因此当前不新增 ADR。
- P2 若采用破坏性重命名或改变 app-shell / feature 读取 adaptive 状态的职责边界，应先新增 ADR；若采用兼容别名或一次性无歧义迁移，可按 Stage Plan 小变更记录。

## 3. Wrapper 命名决策

决策：Stage 8 继续使用 `Yanamix*` 命名，不迁移到 `App*`。

理由：

- `shared/ui/foundation` 已存在 `YanamixTheme`、`YanamixButton`、`YanamixCard`、`MediaPoster`、三态组件等封装。
- 沿用现有命名不会引发公共 API 迁移，也不会扩大 Stage 8 P1 的改动面。
- `Yanamix*` 明确属于产品设计系统，不与 app-shell 入口层混淆。

ADR 判断：

- 本轮没有 wrapper 命名迁移，也没有公共 API 破坏性替换，因此不新增 ADR。
- 后续若决定把 `Yanamix*` 迁移成其他命名，属于公共 UI API 迁移，应先新增 ADR 并更新 Stage Plan。

导入边界：

- feature、app-shell、video-player-ui 的业务交互控件必须走 `shared/ui/foundation`、`shared/ui/adaptive`、`shared/ui/mediaselect` 或更高层 wrapper。
- 必须迁移的直接使用包括 `Button`、`IconButton`、`TextButton`、`Switch`、`RadioButton`、`AlertDialog`、`OutlinedTextField`、`Slider`、`Surface`、`NavigationBar`、`NavigationBarItem`、业务 `.clickable {}`、媒体横排和业务列表 Lazy 组件。
- `Text`、`MaterialTheme`、`HorizontalDivider`、`CircularProgressIndicator` 等纯展示导入可暂时保留；若后续 foundation 提供统一展示 wrapper，再按对应阶段迁移。
- `Row`、`Column`、`Box` 等基础布局仍允许在 feature 内使用。

## 4. 裸 UI 迁移清单

扫描命令：

```powershell
rg -n "import androidx\.compose\.material3\.(Button|Card|Surface|IconButton|TextButton|Switch|RadioButton|AlertDialog|NavigationBar|NavigationBarItem|OutlinedTextField|Slider)" shared\app-shell shared\feature shared\video-player\video-player-ui
rg -n "\.clickable\s*(\{|\()" shared\app-shell shared\feature shared\video-player\video-player-ui
rg -n "LazyRow|LazyColumn|LazyVerticalGrid|LazyHorizontalGrid" shared\feature shared\video-player\video-player-ui
```

Material3 交互与容器：

- [x] P3：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt:8`、`:9` 的 `NavigationBar` / `NavigationBarItem` 迁移到 `YanamixNavigationScaffold` 或等价导航 wrapper。完成：见 Stage 8 plan v1.6。
- [x] P4：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt:15` 的 `OutlinedTextField` 迁移到 `YanamixTextField` 或等价 wrapper。完成：见 Stage 8 plan v1.40。
- [ ] P5：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt:14`、`:15`、`:17`、`:19` 的 `AlertDialog` / `Button` / `OutlinedTextField` / `TextButton` 迁移到统一 dialog、button、text field wrapper。
- [ ] P5：`shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/SettingsScreen.kt:13`、`:16`、`:17`、`:19` 的 `AlertDialog` / `RadioButton` / `Switch` / `TextButton` 迁移到统一 settings、selection、dialog wrapper。
- [ ] P5：`shared/video-player/video-player-ui/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/ui/PlayerUiPlaceholder.kt:19`、`:20` 的 `Slider` / `Surface` 迁移到播放器控制和 surface wrapper。

业务 `.clickable`：

- [x] P4：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt:97` 的媒体 poster 点击迁移到 `YanamixActionSurface`、media card 或 media rail wrapper。完成：见 Stage 8 plan v1.40。
- [x] P4：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt:228` 的搜索结果行点击迁移到 list row / action surface wrapper。完成：见 Stage 8 plan v1.40。
- [ ] P5：`shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/SettingsScreen.kt:100`、`:146`、`:204` 的诊断入口、语言偏好行和语言选项行迁移到 settings row / selection row wrapper。

业务 Lazy 列表与横排：

- [x] P4：`shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/LibraryScreen.kt:48`、`:92` 的 `LazyColumn` / `LazyRow` 迁移到 `YanamixList` / `YanamixMediaRail` 或等价 wrapper。完成：见 Stage 8 plan v1.40。
- [x] P4：`shared/feature/search/src/commonMain/kotlin/me/paxton/yanamix/feature/search/SearchRoute.kt:211` 的 `LazyColumn` 迁移到搜索结果 list wrapper。完成：见 Stage 8 plan v1.40。
- [ ] P5：`shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerManagementScreen.kt:109` 的 `LazyColumn` 迁移到服务器列表 wrapper。

## 5. 导航契约范围

当前 `AppRoute` 仍为：

- `Splash`
- `ServerManagement`
- `Library`
- `Search`
- `Settings`
- `Details(mediaRef: MediaRef)`
- `Player(mediaRef: MediaRef, resume: Boolean = false)`
- `Diagnostics`

P0 结论：

- Stage 8 当前只做导航视觉壳和 adaptive 呈现方式校准，不修改 route key、route 参数、顶层目的地语义或 app 级 active server 状态。
- `docs/architecture/01-navigation-map.md` 已登记“缓存”为预留顶层 slot，但当前无 route；P3 可显示显式不可用占位，不能新增 `AppRoute.Cache` 或触发导航。
- 若后续把缓存升级为正式 route，必须先更新 `docs/architecture/01-navigation-map.md` 并按变更影响判断是否需要 ADR。
- 当前 P0 不需要新增导航 ADR；ADR-0006 的 app-shell 自有导航状态继续有效。

## 6. P0 完成判定

- [x] adaptive UI 架构文档存在，并被 Stage 8 plan 引用。
- [x] adaptive UI 文档已补齐 Stage 8 P0 的 CompositionLocal 目标契约。
- [x] wrapper 命名决策明确：沿用 `Yanamix*`。
- [x] 裸 Material3、业务 `.clickable` 与业务 Lazy 使用点已形成迁移清单。
- [x] Stage 8 route 变更范围明确：当前只改视觉壳，不静默修改导航契约。
