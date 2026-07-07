# Fix Report: overlay 弹幕面板屏蔽词管理 + 渲染层即时过滤

- 日期：2026-07-03
- 关联：ADR-0036（本次决策）、ADR-0031（依赖边界）、ADR-0035（谓词注入范式）
- 需求：支持从 overlay 弹幕面板（D6）中增加/管理弹幕屏蔽词

## 修订 v1（2026-07-03）：即时/后续屏蔽均不生效

初版上线后用户反馈「播放中添加屏蔽词，即时屏蔽未生效，且后续弹幕屏蔽也未生效」。

- **根因**：初版把屏蔽词谓词编译放在 `danmakuContent` lambda 内 `remember(blocklist)`，经 `DanmakuHost` 的
  `blockPredicate` 参数注入。但 `danmakuContent` lambda 实际在 overlay 的**独立 composition**（桌面 overlay HWND /
  Android surface）内 `invoke`，`blocklist` 是 `collectAsState`，跨 composition 订阅不可靠——`blocklist` 变化未
  驱动 lambda 重组，谓词从不更新，`setBlockPredicate` 只在首次用空 blocklist 调过一次，故即时与后续屏蔽均失效。
  字体/粗体之所以生效是靠**同 composition 内**的 `danmakuState.config`（`mutableStateOf`）驱动 lambda 重组，
  并不能证明 `blocklist` 跨 composition 订阅成立。
- **修复**：谓词编译与注入改在 `rememberPlayerDanmakuController` 父组合作用域，用
  `LaunchedEffect(blocklist) { danmakuState.setBlockPredicate(编译谓词) }`。`blocklist` 作 LaunchedEffect key 在
  父作用域直接读取 → 订阅同 composition 作用域（可靠）；blocklist 变 → LaunchedEffect 重启 → 重编谓词 →
  `setBlockPredicate`（内 `removeAll` 命中项即时消失，`emitNewDanmaku` 后续跳过）。移除 `DanmakuHost` 的
  `blockPredicate` 参数与 `LaunchedEffect`（避免默认 `{ false }` 覆盖父作用域注入），`setBlockPredicate` 改 `public`。
- **验证**：desktop + Android 编译通过。

## 问题

屏蔽词此前：

1. 只能在设置页（D5）管理，D6 播放器内面板无入口——播放中想临时屏蔽某词须退到设置页。
2. 过滤在 **data 层**（`RealDanmakuUseCase.applyFilters` 于 `resolve` 时剔除命中弹幕）。改词必须重新
   `resolve`（重拉/重排整集）才生效，违背「设置对已显示弹幕即时生效、不重排」约束，且重排导致弹幕跳位。

## 根因

过滤职责放在 data 层，而 data 层不持有渲染态（`visibleDanmaku` / 轨道分配），无法在不重排的前提下
只移除屏上命中弹幕。要即时且不重排，过滤必须发生在持有渲染态的 `danmaku-ui`。

## 改动

### data 层（`shared/data`）

- `RealDanmakuUseCase.applyFilters`：移除 blocklist 过滤块，仅保留类型开关过滤 + 去重。`resolve` 返回完整集。
- `countDanmaku`：不再扣除 blocklist 命中数（数量 = 该集实际弹幕量）。
- `DanmakuUseCaseTest.resolve_filtersBlockedKeywords`：改为验证 `resolve` 不再过滤（返回完整集），
  过滤责任下移渲染层。

### 渲染层（`shared/danmaku/danmaku-ui`）

- `DanmakuHostState`：
  - 新增 `blockPredicate: (Danmaku) -> Boolean = { false }` 字段。
  - `setBlockPredicate(predicate)`：注入谓词，并立即 `visibleDanmaku.removeAll { predicate(it.danmaku) }`
    ——新增屏蔽词时屏上命中弹幕即时消失。
  - `emitNewDanmaku`：在 `isLocationAllowed` 之后、`allocate` 之前判 `blockPredicate(d)`，命中则
    `nextIndex++` 跳过（放 allocate 前，避免占用轨道净空影响后续排布）。
- `DanmakuHost`：新增 `blockPredicate` 参数（默认 `{ false }`），`LaunchedEffect(blockPredicate)` 下发到
  state。谓词引用变化（上层重编）时重新注入。

### 编排层（`shared/feature/player`）

- `PlayerDanmakuEffect.rememberPlayerDanmakuController`：
  - `observeBlocklist().collectAsState` 观察屏蔽词列表。
  - 父组合作用域 `LaunchedEffect(blocklist)` 编译谓词并直接 `danmakuState.setBlockPredicate(...)`：仅 `enabled`
    条目参与；关键词 `text.contains(pattern, ignoreCase=true)`；正则
    `runCatching { Regex(pattern) }.getOrNull()?.containsMatchIn(text)`（非法模式归 null 不参与、不抛异常）。
    匹配原始 `danmaku.text`。`blocklist` 作 LaunchedEffect key 在父作用域直接读取 → 订阅同 composition 作用域，
    blocklist 变更 → LaunchedEffect 重启 → 重编谓词 → setBlockPredicate（即时移除屏上命中 + 后续发射跳过）。
  - 新增 `onAddBlocklistEntry` / `onRemoveBlocklistEntry` / `onToggleBlocklistEntry`，均写回
    `settingsRepository.setBlocklist`（D5/D6 共享持久化源，`observeBlocklist` 驱动同步）。
- `DanmakuHost`（`shared/danmaku/danmaku-ui`）：**移除** `blockPredicate` 参数与对应 `LaunchedEffect`（注入改由
  父作用域 `setBlockPredicate` 直接完成）。`DanmakuHostState.setBlockPredicate` 由 `internal` 改 `public`（跨模块调用）。
- `DanmakuControlPanel`：
  - 新增「屏蔽词」`GroupCard`（index 6，「类型」与「时间轴」之间），`GROUP_CARD_COUNT` 7→8。
  - `BlocklistSection`：空态提示 / 条目列表（`BlocklistRow`：模式文本 + 关键词/正则副标题 + 启停开关 + 删除）
    +「添加屏蔽词」按钮。
  - `AddBlocklistDialog`：overlay `Popup`（focusable，居中于实测视口，与手动选集弹窗同口径），
    关键词/正则输入 + 正则开关 + 校验（空 / 重复 / 正则非法，通过才启用「添加」）。
  - 全部新增用户可见文本走 `localizedAppText(simplifiedChinese=, english=)`。

## 即时生效语义

- **新增**屏蔽词：`setBlockPredicate` 的 `removeAll` 让屏上命中弹幕立即消失。
- **删除**屏蔽词：只影响后续发射（`nextIndex` 单调游标，已越过不回补，与滚动弹幕「错过即错过」一致）；
  该词弹幕再次进入发射窗口时不再命中即恢复。
- 幸存弹幕保持原轨道，不重排、不跳位。

## 测试与验证

- `:shared:data:desktopTest --tests *DanmakuUseCaseTest*`：BUILD SUCCESSFUL。
- `:shared:feature:player:compileKotlinDesktop` + `:shared:danmaku:danmaku-ui:compileKotlinDesktop`（--rerun-tasks）：
  BUILD SUCCESSFUL（仅预存告警：`!!`、TabRow deprecation、Probe 冗余转换，非本次引入）。
- `:shared:feature:player:compileAndroidMain` + `:shared:danmaku:danmaku-ui:compileAndroidMain`：BUILD SUCCESSFUL。

## 风险与限制

- 未新增任何超时 / 长度上限 / 条数上限 / 重试上限 / 截断逻辑。
- 正则 `runCatching` 仅用于「非法模式不崩溃」，非静默兜底——非法模式在添加弹窗即被校验拦截并提示「正则表达式无效」，
  谓词侧的 `runCatching` 是二次防护（列表中历史非法模式不影响其它条），不掩盖错误。
- `resolve` 返回集变大（不再预过滤）：由渲染层发射时过滤，内存中多持有被屏蔽弹幕的原始数据，量级与整集弹幕同阶，
  无额外网络/计算放大。
