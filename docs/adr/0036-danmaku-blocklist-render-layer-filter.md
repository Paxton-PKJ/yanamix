# ADR-0036: 弹幕屏蔽词——渲染层谓词过滤 + overlay 面板管理入口

- 状态：已接受
- 日期：2026-07-03
- 关联：ADR-0031（编排归属 + 依赖图）、ADR-0033（渲染重写 + 即时生效 config）、
  ADR-0035（字体/粗体注入范式，本 ADR 沿用同一「上层编译谓词、注入 danmaku-ui」范式）、
  `docs/fix-reports/danmaku-blocklist-overlay-panel.md`

## 背景

用户要求：**支持从 overlay 弹幕面板（D6）中增加/管理弹幕屏蔽词**。

在此之前，屏蔽词只能在设置页（D5）管理，且过滤发生在 **data 层**（`RealDanmakuUseCase.applyFilters`
在 `resolve` 时按 `BlocklistEntry` 过滤掉命中弹幕再返回给渲染层）。这带来两个问题：

1. **不即时**：改屏蔽词后必须重新 `resolve`（重拉/重排整集弹幕）才生效——与 AGENTS「设置对已显示弹幕即时生效、
   不重排」的既有约束（见 [[danmaku-settings-immediate-no-relayout]]）相悖。
2. **入口单一**：D6 面板此前不做屏蔽词管理，用户在播放中想临时屏蔽某关键词必须退出到设置页。

## 决策

### 1. 过滤职责从 data 层移到渲染层（谓词注入）

- **移除** `RealDanmakuUseCase.applyFilters` 中的 blocklist 过滤块；`resolve` 此后返回**完整**弹幕集，
  只保留类型开关（allowTop/Bottom/Rolling）过滤与去重。`countDanmaku` 亦不再扣除 blocklist 命中数
  （数量表示「该集实际弹幕量」，与屏蔽词无关）。
- 过滤改由 `danmaku-ui` 的 `DanmakuHostState` 在**发射时**执行：`emitNewDanmaku` 在 `isLocationAllowed`
  之后、`allocate` 之前判 `blockPredicate(d)`，命中则 `nextIndex++` 跳过不发射（不占轨道净空）。
- **依赖边界**：`danmaku-ui` 不依赖 `data`（ADR-0031 依赖图），不能识别 `BlocklistEntry`。故沿用
  ADR-0035 字体注入范式——上层 `feature/player` 把 `List<BlocklistEntry>` 编译成
  `blockPredicate: (Danmaku) -> Boolean` 注入。`danmaku-ui` 只认这个纯函数谓词，保持 data-free。

### 2. 谓词编译口径（feature/player）

- 只有 `enabled` 的条目参与匹配。
- 关键词（`isRegex=false`）：对**原始 `danmaku.text`** 做 `contains(pattern, ignoreCase = true)`。
  匹配原始文本而非渲染后文本（繁简转换等属渲染变换，屏蔽词按用户输入的原串匹配语义更直观）。
- 正则（`isRegex=true`）：`runCatching { Regex(pattern) }.getOrNull()?.containsMatchIn(text)`。
  非法模式经 `runCatching` 归为 null（该条不参与匹配，**不抛异常、不误伤其它弹幕**）。
- 谓词编译与注入发生在 `rememberPlayerDanmakuController` 的**父组合作用域**，用
  `LaunchedEffect(blocklist) { danmakuState.setBlockPredicate(编译谓词) }`：`blocklist` 作 LaunchedEffect 的 key
  在父作用域被直接读取 → 订阅本（同）composition 作用域；`blocklist` 变更 → LaunchedEffect 重启 → 重编谓词 →
  `setBlockPredicate`（内对已显示集合 `removeAll` 命中项即时消失，`emitNewDanmaku` 后续用新谓词跳过）。
- **修订（v1，2026-07-03）**：初版把谓词编译放在 `danmakuContent` lambda 内 `remember(blocklist)`、经
  `DanmakuHost` 的 `blockPredicate` 参数注入。实测「播放中添加屏蔽词即时/后续屏蔽均不生效」。根因：`danmakuContent`
  lambda 实际在 overlay 的**独立 composition**（桌面 overlay HWND / Android surface）内 `invoke`，`blocklist` 是
  `collectAsState`，跨 composition 订阅不可靠——字体/粗体之所以生效是靠**同 composition 内**的
  `danmakuState.config`（`mutableStateOf`）驱动 lambda 重组，并不能证明 `blocklist` 跨 composition 订阅成立。
  故改为父作用域 `LaunchedEffect(blocklist)` 直接 `setBlockPredicate`（`setBlockPredicate` 是普通函数、非 composable，
  可在 LaunchedEffect 内调用，不像 `rememberFontFamilyFromFile` 必须在 composable 作用域）。同时移除 `DanmakuHost`
  的 `blockPredicate` 参数与对应 `LaunchedEffect`，避免其用默认 `{ false }` 覆盖父作用域注入的真实谓词。
  `setBlockPredicate` 由 `internal` 改 `public`（跨模块 `feature/player` 调用）。

### 3. 即时生效语义（新增词消失、删词不回补）

- `setBlockPredicate` 注入新谓词后立即对**已显示**集合 `visibleDanmaku.removeAll { predicate(it.danmaku) }`：
  **新增**屏蔽词时，屏上已命中的弹幕立即消失。
- **删除**屏蔽词只影响**后续发射**：`emitNewDanmaku` 用单调游标 `nextIndex`，已越过的弹幕不回补
  （与滚动弹幕「错过即错过」的时间轴语义一致，无追溯重排）。删词后，该词的弹幕在**再次进入发射窗口**时
  不再被谓词命中即恢复显示。
- 幸存弹幕保持原轨道，**不重排、不跳位**（满足即时生效约束的「不重排」半边）。

### 4. 管理入口：D5 / D6 共享同一持久化源

- D6 面板新增「屏蔽词」分组卡（`GroupCard` index 6，位于「类型」与「时间轴」之间；`GROUP_CARD_COUNT` 7→8）：
  列出已有条目（可启停/删除）+「添加屏蔽词」按钮触发 overlay 内 `Popup` 添加弹窗（与手动选集弹窗同口径，
  不用平台 `Dialog` 逃逸 overlay airspace）。添加弹窗含关键词/正则输入 + 正则开关 + 校验（空 / 重复 /
  正则非法，通过才启用「添加」）。
- 增删改均写回 `DanmakuSettingsRepository.setBlocklist`——与 D5 设置页**共享同一持久化源**，
  `observeBlocklist` 驱动两处 UI 与渲染层谓词同步。
- **§4 修订（v1，2026-07-03，UI 改版，见 `danmaku-blocklist-overlay-panel-ui.md`）**：D6 屏蔽词卡从「卡内列表 +
  独立添加弹窗」改为「卡内入口行 + 管理弹窗」。卡片只承载一行 `BlocklistSummaryRow`——显示 `N 条规则 · M 条生效`
  （空态「未设置屏蔽词」）+ 编辑图标按钮；点按钮弹 `BlocklistManageDialog`（复刻 `ManualSelectionDialog` 外壳的
  overlay `Popup`），内含限高滚动列表（启停/删除）+ 底部内联添加表单（输入框 + 正则开关 + 即时校验 + 添加按钮，
  添加后清空不关面板）。删除低危不二次确认。打开弹窗时同口径收起设置卡片组。决策（渲染层过滤职责 / 注入路径 / D5-D6
  共享持久化）不变，仅 D6 入口 UI 形态变更。`GROUP_CARD_COUNT` 维持 8。

## 影响

- **模块**：`shared/data`（`RealDanmakuUseCase` 移除 blocklist 过滤；测试契约变更）、
  `shared/danmaku/danmaku-ui`（`DanmakuHostState` + `DanmakuHost` 新增 `blockPredicate`）、
  `shared/feature/player`（`PlayerDanmakuEffect` 观察 blocklist + 编译谓词 + 增删改回调；
  `DanmakuControlPanel` 新增屏蔽词卡与添加弹窗）。
- **接口契约**：`DanmakuUseCase.resolve` 返回集不再预过滤 blocklist（渲染层负责）；`countDanmaku` 不扣除
  blocklist。`DanmakuHost` 新增可选 `blockPredicate` 参数（默认 `{ false }`，向后兼容）。
- **测试**：`DanmakuUseCaseTest.resolve_filtersBlockedKeywords` 改为验证 `resolve` 不再过滤
  （返回完整集），过滤责任下移到渲染层。
- **文档**：本 ADR + `docs/fix-reports/danmaku-blocklist-overlay-panel.md`。

## 备选与取舍

- **保留 data 层过滤 + 每次改词重 resolve**：被否。重 resolve 会重拉/重排整集，违背即时生效约束，
  且播放中重排导致弹幕跳位。
- **在 data 层做「不重排的即时过滤」**：data 层不持有渲染态（visibleDanmaku/轨道），无法只移除屏上命中项，
  职责错位。渲染态归 `danmaku-ui`，过滤放这里才能做到 removeAll 即时且不重排。
- **匹配渲染后文本（含繁简转换）**：被否。屏蔽词按用户输入原串匹配更符合直觉；繁简转换是显示层变换，
  不应改变屏蔽语义。
