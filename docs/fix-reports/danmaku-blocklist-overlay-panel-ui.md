# Fix Report: overlay 屏蔽词管理 UI 改版（入口行 + 管理弹窗）

- 日期：2026-07-03
- 关联：ADR-0036（§4 入口形态变更）、`danmaku-blocklist-overlay-panel.md`（功能本体）
- 需求：原屏蔽词卡区域改为显示规则条数 + 打开屏蔽词面板的入口；在面板内做屏蔽词添加与查看/删除

## 问题

v1.15 上线后，overlay 屏蔽词卡直接把列表（每条：模式 + 类型副标题 + 启停开关 + 删除）+ 「添加屏蔽词」按钮 + 独立添加弹窗全铺在卡片内。屏蔽词一多就撑高整个弹幕设置面板、把后面的「时间轴」卡顶下去、底部锚定的 Popup 重定位抖动；且「卡内列表 + 独立添加弹窗」两层交互割裂。

## 改动

`DanmakuControlPanel.kt`（纯 UI 重组，不改回调签名、不改注入链路、不改数据流）：

- **屏蔽词卡精简为入口行** `BlocklistSummaryRow`：左文案 `N 条规则 · M 条生效`（空态 `未设置屏蔽词`），右 `Icons.Filled.Edit` 图标按钮（`YanamixIconButton`，`contentDescription` = 「管理屏蔽词」）打开管理弹窗。卡片本身不再铺列表，保持轻量、不占纵向高度。`GROUP_CARD_COUNT` 维持 8（卡数未变）。
- **新增 `BlocklistManageDialog`**：复刻 `ManualSelectionDialog` 外壳（overlay `Popup(focusable=true)` + `CenterInViewportPositionProvider` + `scaleIn/fadeIn` 弹性入场 / `scaleOut/fadeOut` 退场 + `MutableTransitionState` 保活 + 半透 `Surface(alpha=DIALOG_SURFACE_ALPHA)`），宽度 `widthIn(min=320, max=420)`。内部：
  - 头部：标题 `屏蔽词管理`（`titleLarge`）+ 关闭图标按钮。
  - 列表区：`LazyColumn(heightIn(max=300))`，每项复用 `BlocklistRow`（模式 + 关键词/正则副标题 + 启停 `Switch` + 删除图标）；空态给一句引导「暂无屏蔽词，在下方添加」。
  - 底部内联添加表单：`YanamixTextField` + `YanamixSwitchRow`(作为正则表达式) + 即时校验提示（正则非法/重复，互斥优先正则非法）+ 单个「添加」`YanamixButton`（校验通过才启用）。添加成功后清空输入、不关面板（方便连续添加、可看新条目）。
- **删除** 旧 `BlocklistSection`（卡内列表+添加按钮）与独立 `AddBlocklistDialog`（添加表单已并入管理弹窗底部，避免两层 Popup 嵌套）。
- `BlocklistRow` 保留（列表项复用）。
- 打开屏蔽词管理弹窗时，与手动选集弹窗同口径**收起弹幕设置卡片组**：`cardsExpandTarget = panelExpandTarget && !showManualDialog && !showBlocklistDialog`。两弹窗互斥（任一打开即收起卡片 → 另一入口随卡片滑出不可见，不会并发），不额外加显式互斥锁。

## 决策要点（`/grilling` 确认）

- 入口形态：单独一行计数 + 编辑图标（非整行 clickable，热区在图标）。
- 计数口径：总数 + 生效数（生效数对用户更有意义，渲染层只过滤 enabled）。
- 空态：仍可点开面板添加（编辑图标在空态也启用）。
- 面板形态：overlay `Popup`（非就地展开），复刻手动选集弹窗。
- 添加：面板内内联（非第二层弹窗），即时校验，添加后清空不关面板，新条目默认启用。
- 删除：直接执行，不二次确认（低危可逆）。
- 文案 i18n：全部经 `localizedAppText(simplifiedChinese=, english=)`；按钮「管理屏蔽词」/ 面板标题「屏蔽词管理」略区分（动作 vs 名词，沿用手动选集惯例）。

## Limits / Guards

- 未新增任何超时 / 长度上限 / 条数上限 / 重试上限 / 截断逻辑。
- `heightIn(max=300.dp)` 是列表区滚动高度上限：依据=屏蔽词可能多条、需限高防撑爆面板、与手动选集结果区 320 体量相当；超出滚动，不截断数据。

## 测试与验证

- `:shared:feature:player:compileKotlinDesktop`（--rerun-tasks）：BUILD SUCCESSFUL。
- `:shared:feature:player:compileAndroidMain`：BUILD SUCCESSFUL。
- 真机冒烟（待用户复测）：屏蔽词卡显示计数行、点编辑图标弹管理弹窗、列表启停/删除即时刷新、底部内联添加校验+添加、打开弹窗时设置卡收起。
