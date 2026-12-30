# Appearance Selection Guidelines

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/appearance-selection"]} -->

来源：旧 `.trellis/spec/frontend/appearance-selection-guidelines.md`，SHA-256 `c4f1c0f981146f81ce4f3e527f530822539697aa03186d60a87c0a3e2333545f`；原件保留只读，逐文件映射见迁移工作记录。迁移仅整理已有约束，不代表重新执行了文中业务测试。

## 1. Scope / Trigger

- 适用于外观子页面的 `ThemeMode` 与 `ThemePalette` 可视化选择器。
- 当文字分段控件或单色 swatch 无法表达选项视觉差异时，使用本规范。
- UI 可参考外部信息结构，但预览构图、颜色与圆角必须由 Yanamix 主题系统生成，不复制外部资产。

## 2. Signatures

调用侧保持既有状态回调：

```kotlin
onThemeModeSelected: (ThemeMode) -> Unit
onPaletteSelected: (ThemePalette) -> Unit
```

预览色通过既有主题解析函数生成：

```kotlin
resolveColorScheme(
    mode: ThemeMode,
    systemInDark: Boolean,
    seed: Color?,
    amoled: Boolean,
): ColorScheme
```

## 3. Contracts

- Light/Dark 预览使用相同简化界面结构和不同 ColorScheme，差异来自主题而非两套无关插画。
- 主题模式预览必须直接使用真实主题解析结果 `resolveColorScheme(...)` 得到的语义色（`primary/primaryContainer/secondaryContainer/tertiaryContainer/surface` 等），使预览尽量贴近应用实际渲染效果；不得改用色样的插值四色去"美化"预览。预览与调色板色样是两套刻意不同的东西：预览=所见即所得的真实 tonal 色板（含 `tertiaryContainer` 旋转色相），色样=保持 12 色相可辨的种子色明暗示意，二者不应互相迁就。
- Auto 同时展示浅色与深色；Yanamix 当前采用左右分区，不使用参考图斜切构图。
- 三张模式卡等宽并使用 `selectableGroup + Role.RadioButton`；完整卡片为点击目标。
- 调色板使用圆角矩形 2×2 色样，选中边框包围完整色样。
- 色样以种子色向白色、黑色插值形成四个明暗色面，必须优先保留 12 个种子色的色相辨识度；不要只使用容易趋同的浅色容器色。
- 主题模式与调色板按钮必须在 `selectable` 之前应用圆角裁切，使 Desktop 悬停与按压状态保持圆角矩形，不出现直角状态层。
- 系统强调色开启时调色板卡 `enabled=false` 且整体 0.38 alpha，仍显示保存的回退选择。
- 不改变枚举、持久化字段、互斥逻辑或平台强调色数据流。

### 预览输入与当前主题分开

2026-10-03在`f48c85a3`裁定07-14六材料，定向核对AppearanceScreen：Light/Dark预览由保存selectedPalette.seedColor派生，固定amoled=false及显式深浅输入；Auto左右同示两套预览，不消费当前系统深浅、系统强调色或sceneSeed。因此“真实resolveColorScheme语义色”不等于整个应用此刻有效主题的逐像素复刻。

系统强调色开关的可操作性按systemAccentAvailable，调色板enabled却按保存的!dynamicColorEnabled；保存为true而系统能力暂不可用时，渲染可回退调色板但卡仍禁用，不据此称必可编辑。clip-before-selectable、RadioButton整卡语义、620dp布局约束和76dp色样是现有呈现约定，不变更枚举/存储/回调或添加新尺寸限制。

原implement全勾选且称宽窄Desktop/构建通过，task仍in_progress/空commit；只保存其各时点，不补业务完成，也不把780px窗口等同任意Compose dp或字体缩放验收。本批未操作实际外观设置，关联全局主题/持久化规则见[主题专题](theme.md)。

## 4. Validation & Error Matrix

| 条件 | 预期 |
|---|---|
| 选择 Light / Dark / Auto | 既有回调触发，整页主题与选中卡同步更新 |
| 选择调色板 | 既有互斥 setter 触发，圆角矩形色样边框与勾选同步，页面种子色同步 |
| 系统强调色开启 | 色板不可点击、降透明度、回退选择仍可见 |
| 宽窗口 | 模式卡区域限制最大宽度并居中，不被拉成超大面板 |
| 窄窗口 | 三张模式卡保持一行，色板 FlowRow 自然换行且不溢出 |
| Auto 只显示单一主题 | 失败：无法表达跟随系统的双态含义 |

## 5. Good / Base / Bad Cases

- Good：代码绘制简化 UI 预览；Auto 左右双主题；色板用种子色明暗层次保持各色相一眼可辨。
- Base：状态、回调、字符串和设置项顺序保持原样，仅替换视觉选择器。
- Bad：复制参考图位图/斜切插画；硬编码每个 palette 的四个展示色；新增另一套主题状态。

## 6. Tests Required

- `:shared:ui:foundation:check` 与 `:shared:feature:settings:check`。
- Desktop 与 Android 编译。
- Desktop Run 切换 Light、Dark、Auto 与至少两种调色板。
- 在宽窗口和约 780px 窄窗口检查卡片边框、标签、选中标记和 FlowRow 换行。
- 断言系统强调色开关、AMOLED 与场景动态主题开关行为无变化。

## 7. Wrong vs Correct

### Wrong

```kotlin
// 只使用若干趋同的浅色容器色，12 个种子色会聚类成少数几种观感。
listOf(scheme.primaryContainer, scheme.secondaryContainer, scheme.tertiaryContainer)
```

### Correct

```kotlin
PaletteCard(
    colors = listOf(
        lerp(palette.seedColor, Color.White, 0.42f),
        lerp(palette.seedColor, Color.White, 0.12f),
        lerp(palette.seedColor, Color.Black, 0.12f),
        lerp(palette.seedColor, Color.Black, 0.34f),
    ),
)
```
