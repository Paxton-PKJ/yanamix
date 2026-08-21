# ADR-0031: Stage 8 主题系统改造

## Status

Accepted

## Context

用户要求为 Yanamix 引入完整主题系统，覆盖四类能力：

1. **基础主题模式切换**：浅色 / 深色 / 自动（跟随系统）。**浅色 / 深色是一切主题的大前提**——所有色源与场景动态主题都在选定的深浅基础方案上叠加。
2. **智能化与个性化色彩**：调色板 与 系统强调色 **互斥二选一**（同一时刻只有一个生效）。用户选调色板 → 从 12 组预设中挑一个种子色；用户选系统强调色 → 使用 Android 壁纸主题色 / Windows DWM 强调色。系统不支持强调色的设备（Android 12 以下 / Linux / Windows 读不到）：系统强调色开关**直接置灰不可点**，用户根本没法开这个开关，语义上不存在"开着但实际用调色板"的隐藏兜底。
3. **场景动态主题（可选覆盖）**：两个独立并列的场景开关，**启用后按该页顶部大图动态切换该页调色板主题**：
   - **媒体库动态主题** `libraryDynamicThemeEnabled`：跟随媒体库首页顶部 `RecommendationPager` 当前页的 primary backdrop 取色，作用于 `LibraryRoute` 子树。
   - **详情页动态主题** `detailDynamicThemeEnabled`：跟随详情页封面取色，作用于 `DetailsRoute` 子树。
   两个开关**独立**、**并列**、与 Level 2 的色源选择**独立并存**（Level 3 只覆盖对应子树的种子色；未启用动态主题的页面继续用 Level 2 的全局色源）。
4. **场景强制覆盖**：播放页始终深色（沉浸式播放，不受全局模式与场景动态主题影响）。
5. **硬件与节能优化**：高对比度深色主题（AMOLED 纯黑，纯黑像素不发光省电）。**AMOLED 优先于场景动态主题**——Dark + AMOLED 开启时，无论媒体库/详情页动态主题是否启用，子树 `background`/`surface` 强制为 `Color.Black`；种子色只影响 `primary`/`secondary`/`tertiary`/`primaryContainer` 等着色层。

### 现状

- `shared/ui/foundation/theme/YanamixTheme.kt:15` 只有一套硬编码 `DarkColorScheme`，无浅色方案、无动态颜色、无调色板、无 Shape 系统。
- `shared/app-shell/.../App.kt:133` 以零参数调用 `YanamixTheme`，主题状态不流入；`isSystemInDarkTheme()` 已导入但未使用。
- `shared/feature/settings`：
  - `SettingsUiState.kt:7` 有 `isDarkTheme: Boolean` 字段。
  - `SettingsStateHolder.kt:33` 读取 `"dark_theme"` 键，`toggleTheme()`（L48）只改内存态、不持久化、无视觉效果。
  - `SettingsScreen.kt:61-80` 有「深色主题」开关，副标题为「当前仅支持深色主题」。
- `shared/platform/api/.../PlatformServices.kt:12-21` 无系统外观 / 颜色抽象。
- `shared/platform/android` / `shared/platform/desktop` 无 `UiModeManager` / `DynamicColors` / 系统强调色读取。
- `shared/feature/details/.../DetailsScreen.kt:312` `DetailsHeroBackdrop` 用固定 `MaterialTheme.colorScheme.background` 做渐变，无封面取色。
- `shared/feature/player/PlayerRoute.kt` 无主题覆盖逻辑，继承外层 `YanamixTheme`。
- `gradle/libs.versions.toml` 未声明 `material-color-utilities`、`androidx-palette` 或任何取色库。
- `SettingsStore` 接口（`shared/platform/api/.../storage/SettingsStore.kt:3`）只有 suspend `readString/writeString/readBoolean/writeBoolean`，无响应式监听。

### 约束

- 遵循 `01-initial-project-structure.md` 依赖方向：`ui/foundation` 不依赖 feature/data；`platform/api` 不依赖 feature/ui；`feature/*` 不依赖 datasource implementation；`app-shell` 组合层依赖 feature 与 UI 模块。
- 所有新增用户可见文本必须经 `AppDisplayLanguage` 分支提供（AGENTS.md i18n 要求），不硬编码单一语言。
- 禁止无依据的防御性编程（AGENTS.md）：本 ADR 新增的限制类参数只有 AMOLED 开关（受 `ThemeMode == Dark` 约束，属用户显式选择，非隐藏兜底）与详情页取色开关（用户显式开启），不引入固定超时、截断、重试上限。
- 主题系统作为 Stage 8 追加项（用户确认）。
- `SettingsStore` 响应式升级采用**方案 A**（用户确认）：`SettingsRepository` 内部 `MutableStateFlow` 缓存，不动 `platform/api` 的 `SettingsStore` 接口契约。
- 桌面端系统强调色**只做 Windows**（用户确认），Linux 不考虑；Windows 读取注册表 `HKCU\Software\Microsoft\Windows\DWM\AccentColor`，读不到时返回 `null`，此时 Settings UI 中「系统强调色」开关直接置灰不可点。
- v1.1 追加：**媒体库动态主题**为独立场景覆盖能力，与详情页动态主题平级；两者种子色源均来自"该页顶部大图"——媒体库为 `RecommendationPager` 当前页 primary backdrop，详情页为封面。
- v1.1 追加：Level 2 色源采用**双字段互斥**模型（`dynamicColorEnabled: Boolean` + `selectedPalette: ThemePalette`），互斥语义见 §3.6。
- v1.1 追加：外观设置改为 **Settings 子页面**（`AppearanceSettingsRoute`），入口位于 Settings 主页顶部。

## Decision

### 1. 分层落点

```
shared/platform/api          + SystemAppearanceProvider（系统深浅 / 强调色抽象）
shared/platform/android      + AndroidSystemAppearanceProvider（UiModeManager + dynamicColorScheme）
shared/platform/desktop      + DesktopSystemAppearanceProvider（Windows 注册表 AccentColor）
shared/ui/foundation         + YanamixTheme 重构 + ThemeMode / ThemePalette / DynamicColor 模型 + Shapes
shared/data                  + SettingsRepository（响应式设置流，方案 A）
shared/app-shell             + 主题状态组合 + 注入 YanamixTheme
shared/feature/settings      + 外观设置 UI（模式 / 动态色 / 调色板 / AMOLED / 场景开关）
shared/feature/details       + 封面取色动态主题
shared/feature/player        + 播放页强制深色覆盖
```

### 2. 基础主题模式切换

#### 2.1 模型（`ui/foundation/theme/ThemeMode.kt`，新增）

```kotlin
enum class ThemeMode { Light, Dark, Auto }
```

#### 2.2 ColorScheme

- 在 `Color.kt` 现有深色常量基础上补齐浅色对应项，构建 `LightColorScheme` 与 `DarkColorScheme` 两套 `ColorScheme`。
- `Auto` 模式由 `SystemAppearanceProvider.isSystemInDarkTheme` 决定运行时取哪套。

#### 2.3 `YanamixTheme` 重构（`YanamixTheme.kt`）

`YanamixTheme` 改为**薄壳**，只接收一个已解析好的 `ColorScheme`：

```kotlin
@Composable
fun YanamixTheme(
    colorScheme: ColorScheme,
    content: @Composable () -> Unit,
)
```

不内聚优先级链、不内聚 light/dark 判定、不内聚 AMOLED 派生。所有解析由调用方经 `resolveColorScheme` 纯函数（见 §3.2）完成后传入。理由：原三参数优先级链（`colorSchemeOverride > dynamicColorScheme > base`）在场景覆盖调用点冗余（播放页 `mode=Dark` 已使 base 为 `darkColorScheme()`，`colorSchemeOverride=darkColorScheme()` 与 base 相同，优先级链不购买能力），且把 light/dark 判定分散到 app-shell 与 `YanamixTheme` 两处。薄壳让 `YanamixTheme` 回归「主题入口」而非「主题解析器」，解析逻辑集中为纯函数可单测。

场景覆盖（播放页强制深色、详情页封面取色）通过在子树再包一层 `YanamixTheme` 传不同 `ColorScheme` 实现，退出子树自然恢复全局主题。

#### 2.4 app-shell 组合

`App.kt` 收集 `SettingsRepository` 主题偏好流与 `SystemAppearanceProvider.isSystemInDarkTheme`，调用 `resolveColorScheme(mode, systemInDark, seed, amoled)` 纯函数解析出全局 `ColorScheme`，传入 `YanamixTheme`。`seed` 来源：`dynamicColorEnabled && systemAccentColor != null` 时用 `systemAccentColor`，否则用 `selectedPalette.seed`。`isSystemInDarkTheme()` 正式启用。

#### 2.5 Settings UI（v1.1 改为子页面结构）

**已废弃 / Superseded**（v1.0）：`feature/settings` 将现有「深色主题」开关替换为三选一（浅色 / 深色 / 自动）分段选择器，内联在 SettingsScreen 内。

**当前有效方案**（v1.1）：外观相关的六项设置改为独立子页面 `AppearanceSettingsRoute`，Settings 主页顶部只放一个入口 row。

**Settings 主页入口**：
- 位置：`SettingsScreen` 顶部，一个 `SettingsRow`，标题「外观」，副标题按当前配置动态拼接摘要，例：`自动 · 系统强调色 · 媒体库动态主题`。
- 副标题拼接规则（纯函数，可单测）：`{模式} · {色源} [ · 媒体库动态] [ · 详情页动态] [ · AMOLED]`，只显示已启用的场景覆盖 / AMOLED；模式与色源始终显示。
- 点击进入 `AppearanceSettingsRoute` push 页面，返回自动出栈。

**子页面结构**（Q9 三段式）：
```
外观 (AppearanceScreen 顶栏标题)
├─ 主题模式         [分段控件: 浅色 | 深色 | 自动]
│
├─ 主题色 (段落标题)
│   ├─ 系统强调色    [开关]  (systemAccentColor == null 时置灰 + 小字"当前系统不支持")
│   └─ 调色板       [12 色块网格] (dynamicColorEnabled=true 时置灰但仍显示选中项)
│
├─ 动态主题 (段落标题)
│   ├─ 媒体库动态主题  [开关] + 副标题"根据推荐大图切换媒体库主题色"
│   └─ 详情页动态主题  [开关] + 副标题"根据封面切换详情页主题色"
│
└─ 深色模式 (段落标题)
    └─ AMOLED 纯黑背景 [开关] + 副标题"纯黑像素不发光，仅深色模式生效"
```

**分组理由**：三段对应用户三层认知——先决定亮/暗（Level 1）→ 再决定"用什么颜色"（Level 2）→ 最后可选"某些页面要不要跟随内容"（Level 3）+ 硬件优化（AMOLED）。AMOLED 在 Light 模式下**不隐藏**，只在副标题写"仅深色模式生效"，避免条件隐藏带来的"切到深色时突然多出一个开关"的困惑。

**文件落点**：
- `shared/feature/settings/../appearance/AppearanceRoute.kt`（路由入口）
- `shared/feature/settings/../appearance/AppearanceScreen.kt`（UI 主体）
- `shared/feature/settings/../appearance/AppearanceStateHolder.kt`（依赖 `SettingsRepository` 的 StateFlow）

**导航契约**：新增 `AppearanceSettingsRoute` push 页面，归属 `feature/settings` 模块内部子路由，**不新增顶层目的地**。与 ADR-0006 导航状态边界一致——`app-shell` 在 push 栈中打开该页面，返回自动出栈。同步更新 `docs/architecture/01-navigation-map.md`（属中变更）。

**所有文案走 `AppDisplayLanguage` 分支**（i18n 要求，见 §7）。

#### 2.6 双字段互斥语义（v1.1 新增）

Level 2 色源保留双字段 `dynamicColorEnabled: Boolean` + `selectedPalette: ThemePalette`，但同一时刻只有一个生效，UI 层面互斥禁用：

- **系统强调色开关开启时**：调色板 12 色块网格**整体置灰、不可点**，但依然显示当前选中项，让用户看到"我关掉动态色后会回到哪个调色板"。
- **用户点某个调色板时**：自动 `dynamicColorEnabled = false` + 写入 `selectedPalette = 点中的那个`。一次点击表达完整意图，不需要用户先关开关再点调色板。
- **用户开系统强调色开关时**：**保留 `selectedPalette` 的当前值不清空**，方便用户来回切换时不丢失调色板选择。
- **`systemAccentColor == null` 时**：系统强调色开关直接置灰不可点（disabled），旁边小字提示"当前系统不支持"。此时 `dynamicColorEnabled` 的持久化值不修改（用户可能是从支持的设备切来），只在 UI 层面禁用；渲染时 `seed` 推导自然落回 `selectedPalette`。用户回到支持的设备后开关自动恢复可用。

**seed 推导逻辑**（app-shell 组合层）：

```kotlin
seed = when {
    dynamicColorEnabled && systemAccentColor != null -> systemAccentColor
    else -> selectedPalette.seed
}
```

不再有"两字段都关"的中间态；语义与用户"系统强调色 / 调色板 二选一"的心智模型 1:1 对应。

### 3. 智能化与个性化色彩

#### 3.1 动态色彩

**平台抽象**（`platform/api/appearance/SystemAppearanceProvider.kt`，新增）：

```kotlin
interface SystemAppearanceProvider {
    val isSystemInDarkTheme: StateFlow<Boolean>     // 系统深浅模式，总有确切值，无「无值」中间态
    val systemAccentColor: StateFlow<Color?>        // null = 不支持 / 未开启 / 读取失败
}
```

`isSystemInDarkTheme` 用 `StateFlow` 而非 `Flow`：系统深浅模式总有确切当前值，不存在「无值」态，`StateFlow` 与 `SettingsRepository` 方案 A 的 `StateFlow` 模型对齐，避免 app-shell 组合时处理「首次值未到」的中间态（无依据防御性编程）。`systemAccentColor` 用 `StateFlow<Color?>`，初始值可为 `null`（强调色确实存在「读不到」态，`null` 表达合理）。

- **Android 实现**（`platform/android/appearance/AndroidSystemAppearanceProvider.kt`）：
  - `isSystemInDarkTheme`：`Configuration.UI_MODE_NIGHT_YES` 判定，通过 `Context.resources.configuration` + `Flow` 跟随配置变化。
  - `systemAccentColor`：Android 12+ 用 `dynamicColorScheme()` 派生种子色（依赖已在 material3 内）；Android 12 以下返回 `null`，上层回退调色板。
- **Desktop 实现**（`platform/desktop/appearance/DesktopSystemAppearanceProvider.kt`）：
  - `isSystemInDarkTheme`：Windows 读注册表 `HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize\AppsUseLightTheme`（0 = 深色）。
  - `systemAccentColor`：Windows 读 `HKCU\Software\Microsoft\Windows\DWM\AccentColor`（ABGR），读不到返回 `null`。Linux 不实现（返回 `null` / 默认浅色）。

**`PlatformServices` 接口**（`PlatformServices.kt`）新增字段：

```kotlin
val systemAppearanceProvider: SystemAppearanceProvider
```

`AndroidPlatformModule` / `DesktopPlatformModule` 补绑定。

**Settings 开关**：`dynamicColorEnabled: Boolean` 持久化到 `SettingsStore`。开启且 `systemAccentColor != null` 时，`app-shell` 用 material-color-utilities 从种子色生成完整 `ColorScheme` 传入 `dynamicColorScheme`；关闭或 `null` 时回退调色板 / 默认。

**Level 2 色源二选一互斥语义（v1.1）**：`dynamicColorEnabled` 与 `selectedPalette` 保留为独立双字段，但 UI 与生效逻辑互斥：

- **同一时刻只有一个生效**。UI 上是两块可点区域（"系统强调色"开关 + "调色板"12 色块），点其中一块自动禁用另一块。
- **`dynamicColorEnabled = true`**：调色板网格整体置灰、不可点，但依然显示当前选中项（让用户看到"关掉动态色后会回到哪个调色板"）。
- **点某个调色板**：自动 `dynamicColorEnabled = false` + 写入 `selectedPalette = 点中的那个`（一次点击表达完整意图，用户不需要先关开关再点调色板）。
- **开 `dynamicColorEnabled`**：保留 `selectedPalette` 当前值不清空，方便来回切换时不丢失调色板选择。
- **`systemAccentColor == null` 时的处理**：直接**禁用"系统强调色"开关**（UI 层面置灰不可点），旁边显示小字"当前系统不支持"（文案走 `AppDisplayLanguage`）。不做"开着但实际用调色板"的隐藏兜底——`dynamicColorEnabled = true` 永远意味着"真的在用系统强调色"。用户在支持的设备上开过、切到不支持的设备（罕见，例如同账号换设备）：启动时**不修改**持久化的 `dynamicColorEnabled` 值，只在 UI 层面置灰；渲染时因为 `systemAccentColor` 是 `null`，`seed` 推导自然落回 `selectedPalette`；回到支持的设备开关自动恢复可用。
- **`resolveColorScheme` seed 推导**（app-shell 组合层）：
  ```kotlin
  val seed: Color? = when {
      dynamicColorEnabled && systemAccentColor != null -> systemAccentColor
      else -> selectedPalette.seed
  }
  ```
  纯函数签名不动，只是 app-shell 组合层从"两字段推导 seed"变成显式两分支——不再有"两字段都关"的中间态（`selectedPalette` 始终有值）。

#### 3.2 预设调色板

**模型**（`ui/foundation/theme/ThemePalette.kt`，新增）：

```kotlin
enum class ThemePalette(val seed: Color) {
    Blue(Color(0xFF3B82F6)),
    Purple(Color(0xFF8B5CF6)),
    Green(Color(0xFF22C55E)),
    // ... 共 12 组
}
```

每组存种子色，运行时经 `resolveColorScheme` 纯函数用 material-color-utilities 的 `TonalPalette` 生成完整 tonal 色板，组装成 `ColorScheme`。仅当 `dynamicColorEnabled = false` 或 `systemAccentColor == null` 时生效。

#### 3.3 `resolveColorScheme` 纯函数（`ui/foundation/theme/ResolveColorScheme.kt`，新增）

```kotlin
fun resolveColorScheme(
    mode: ThemeMode,
    systemInDark: Boolean,
    seed: Color?,        // null = 不用种子色，用基础 Light/Dark ColorScheme
    amoled: Boolean,     // 仅最终 Dark 生效
): ColorScheme
```

职责链：`mode + systemInDark` 选 Light/Dark 基础方案 → `seed != null` 时经 material-color-utilities 生成 tonal 色板覆盖基础方案 → `amoled && 最终为 Dark` 时把 `background`/`surface` 派生为 `Color.Black`。纯函数、无副作用、可单测。放 `ui/foundation`（设计 token → `ColorScheme` 的纯映射属于设计系统职责，不依赖 data/feature）。调用方（app-shell 全局解析、场景覆盖）负责收集输入流并调用此函数。`feature/settings` 未来若加主题预览也直接复用，不绕 app-shell。

#### 3.4 预设调色板 UI

**Settings UI**：底部 12 色块网格，选中态高亮，持久化 `selectedPalette`。该 UI 在动态色彩开关关闭或系统强调色不可用时为生效主路径。

#### 3.5 新依赖（`libs.versions.toml`）

> **v1.2（2026-07-02）**：占位坐标 `com.material-color:material-color-utilities` 由 **MaterialKolor**（material-color-utilities 的 KMP 官方封装，用户确认选型）取代；能力等价（种子色 → tonal 色板 → `ColorScheme`），见 Revision History。原始 `com.material-color:material-color-utilities` 无 commonMain KMP 发布物，故选官方封装。

```toml
[versions]
materialKolor = "2.1.1"

[libraries]
material-kolor = { module = "com.materialkolor:material-kolor", version.ref = "materialKolor" }
```

`MaterialKolor` 封装 material-color-utilities 的 `TonalPalette` / `dynamicColorScheme`，KMP 友好、commonMain 可用。`resolveColorScheme` 经 `dynamicColorScheme(seedColor, isDark, isAmoled = false)` 从种子色生成完整 `ColorScheme`（`isAmoled` 传 `false`，AMOLED 仍由 §5 末步 `.copy(background/surface = Black)` 统一派生，精确保持「仅 background/surface 置黑」语义）。封面取色所需的 `androidx-palette` 见 §4.2。

### 4. 场景视觉增强

#### 4.1 播放页始终深色

**落点**：`feature/player/PlayerRoute.kt`。在 `VideoPlayerUi` 外层包一层薄壳 `YanamixTheme`：

```kotlin
YanamixTheme(
    colorScheme = darkColorScheme(),   // 强制深色，无视全局
) {
    VideoPlayerUi(...)
}
```

零新增抽象，仅一处 Composable 包裹；退出播放页自然恢复全局主题。若 AMOLED 开关全局生效且用户期望播放页也纯黑，可传 `resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = null, amoled = true)` 派生纯黑方案——是否让播放页跟随 AMOLED 开关见 §5 决策。

> **v1.11（2026-07-14）强调色跟随调色板（中变更，覆盖上文「`darkColorScheme()` 无视全局」）**：用户反馈「播放器页面的颜色没有遵守主题」。原实现 `YanamixTheme(colorScheme = DarkColorScheme)` 传品牌基础深色（seed=null），使播放器 overlay 中从 `MaterialTheme.colorScheme` 取的着色（进度条 Slider primary、菜单选中高亮、错误文案色 error 等）恒为品牌固定色，不随外观页所选调色板/系统强调色变化。改为：宿主 `AppShell` 经 `playerColorScheme = resolveColorScheme(ThemeMode.Dark, systemInDark = true, seed = globalSeed, amoled = false)` 派生深色方案后经新增 `PlayerRoute(colorScheme = ...)` 形参下发；`PlayerRoute` 用该方案包裹 `VideoPlayerUi`。**保持不变的核心意图**：(a) 始终深色——`isDark` 恒 `true`，不受全局 `themeMode` 影响；(b) 不受场景动态主题影响——用 `globalSeed`（调色板 / 系统强调色，§2.6 色源）而非 `sceneSeed`（封面 / 推荐图取色）；(c) 沉浸式表面明度不变——`amoled = false`，播放页表面不置纯黑。**新增的唯一能力**：强调色（primary/secondary/tertiary 及其容器、error 等着色层）经 material-color-utilities 从 `globalSeed` 派生，故遵守调色板。overlay 中硬编码的 `Color.White`/`Color.Black`（顶栏 / 控件文字、手势 HUD、渐变遮罩底）属叠加在视频上的沉浸式前景，与主题着色无关，保持不变。`PlayerRoute.colorScheme` 默认 `DarkColorScheme`（seed=null），宿主未下发时退化为品牌基础深色，行为与本次改动前一致（零回归）。属中变更：主题应用边界从「播放页无视全局色源」调整为「播放页深色 + 跟随全局调色板色源」，影响本节表述与 §4.1 落点。见 Revision History v1.11。

#### 4.2 条目详情页动态主题（封面取色）

**落点**：`feature/details/DetailsScreen.kt`，扩展现有 `DetailsHeroBackdrop`（L312）。

**取色方案**：

> **v1.3（2026-07-03）实现细节偏离**：P-T6/P-T8 落地时，`CoverColorExtractor.extract` 入参由 `ImageBitmap` 改为 `coil3.Image`——统一从 `(image as coil3.BitmapImage).bitmap` 取平台位图（Android 得 `android.graphics.Bitmap`、desktop 得 Skia `Bitmap`），消除两端取位图的分歧；Android actual 仍用 `androidx.palette`，desktop actual 改用 MaterialKolor `QuantizerCelebi`+`Score`（v1.2 已切 MaterialKolor，desktop 直接复用其量化能力，不另引入平台库）。能力 / 契约（返回 `Color?`、失败由调用方保留上次种子）不变。见 Revision History v1.3。

- 新增 commonMain 接口 `CoverColorExtractor`：

  ```kotlin
  interface CoverColorExtractor {
      suspend fun extract(imageBitmap: ImageBitmap): Color?
  }
  ```
- Android actual：用 `androidx.palette`（新增依赖）从封面 Bitmap 提取主色 / 主导色。
- Desktop actual：用 material-color-utilities 的 `Quantizer` 在 JVM 侧自实现（`ImageBitmap → PixelArray → Quantizer → Color`），不引入平台专属库。
- 或更简洁：用 Coil 3 的图片加载结果 `ImageBitmap` 直接喂给上述 extractor，复用已有 Coil 加载链路，不重复请求。

**开关**：`detailDynamicThemeEnabled: Boolean` 持久化。开启时详情页加载封面后提取主色 `Color` → 经 `resolveColorScheme(mode, systemInDark, seed = coverColor, amoled)` 生成详情页子树 `ColorScheme` → 通过 `YanamixTheme(colorScheme = ...)` 应用到详情页子树。关闭时沿用全局 `ColorScheme`。作用域仅详情页子树，退出详情页自动恢复全局主题（局部覆盖天然满足）。

> **v1.6（2026-07-03）作用域扩展（中变更）**：场景动态主题的 `YanamixTheme` 包裹从 `DetailsRoute` 子树上提到 app-shell 导航壳层级。`DetailsRoute` 不再自包 `YanamixTheme`，改为经 `onSceneSeedChange: (Color?) -> Unit` 回传封面种子色（null=未启用/取色未成功）给 `AppShell`；`AppShell` 用 `YanamixTheme(effectiveScheme)` 包裹整棵 `YanamixNavigationScaffold`，使**侧边栏（Rail/Side）/ 底部栏（Bottom）/ 竖屏展开抽屉 + 详情页内容区**全部跟随封面动态主题色，调色板（Level 2 全局色源）在该页完全不生效。场景 seed=null 时回退全局方案。换路由时 `LaunchedEffect(currentRoute) { sceneSeed = null }` 重置，避免离开场景页后导航壳残留上一页封面色。回传用 seed（`Color` 值类型结构相等）而非已解析 `ColorScheme`——`resolveColorScheme` 每次返回新实例，回传 ColorScheme 会触发 app-shell 无限重组。见 Revision History v1.6。

**新增依赖**（`libs.versions.toml`）：

```toml
[libraries]
androidx-palette = { module = "androidx.palette:palette-ktx", version = "..." }
```

仅在 `shared/platform/android` 或 `shared/feature/details` 的 `androidMain` 使用；commonMain 与 desktopMain 不依赖 `androidx-palette`。

**默认值**：`detailDynamicThemeEnabled` 默认 `false`（opt-in 增强），与媒体库动态主题保持对称，见 §6。

#### 4.3 媒体库动态主题（v1.1 新增）

> **v1.12（2026-08-19）顶层 tab fade 期间延迟全色板目标提交（中变更）**：保留 v1.7 的 `sceneSeed` 生命周期、v1.9 的确定性上报、v1.10 的 480ms 全字段动画与视觉主导页取色规则不变；仅在 app-shell 的**顶层标签** `Transition<NavTab?>` running 期间，冻结传给 `animateColorSchemeAsState` 的已提交主题解析目标。Library/Details 仍可按原规则上报并更新最新 seed，加载中/取色失败仍保留最近成功 seed；transition 真正 idle、来源页退出后，app-shell 只把当时最新的主题目标提交给 480ms 动画，中间目标不补播。同一 tab 内推荐主导页换色、详情封面取色和设置变化在顶层 transition idle 时仍立即启动既有主题动画；NavDisplay 栈内 push/pop 不受门控。该错峰避免全色板逐帧 CompositionLocal 更新同时作用于顶层 fade 的两棵 live 页面树，不修改 300ms/480ms 时长、48 字段插值、毛玻璃或用户开关，也不新增 delay、超时、轮询或 fallback。导航侧同一 Transition 约束见 ADR-0033 v1.6。

> **v1.7（2026-07-03）场景色生命周期（小变更）**：修正 v1.6「换路由 `sceneSeed` 重置为 null」在场景页间切换 / 新场景页加载期导致的两个问题：(a) 媒体库→详情页切换时 `LaunchedEffect(currentRoute){ sceneSeed=null }` 立即清空，导航壳在新详情页封面图加载期间闪回全局调色板；(b) `effectiveScheme = if (sceneSeed != null) animatedScheme else globalScheme` 在 null↔非 null 边界直接跳至 globalScheme，造成闪切而非过渡。改为：`sceneSeed` 持有「最近一次成功取色」种子，**仅当离开场景动态上下文**（当前路由非 `Library`/`Details`，或对应动态主题开关关）时由 `LaunchedEffect(currentRoute, currentSceneDynamicEnabled)` 清空；场景页回传 null（加载中 / 取色失败）**不清空**，保留上一成功种子作加载态底色。`onSceneSeedChange` 仅在收到非空 seed 时更新。`effectiveScheme` 始终取 `animateColorSchemeAsState(sceneTarget)`——离开场景页时也由动画从场景色平滑过渡到 globalScheme，不再用 `if (sceneSeed != null)` 条件切换。结果：媒体库翻页逐页缓动换色；媒体库→详情页加载期间保留媒体库场景色，详情页封面图出现后过渡到封面色；离开场景页过渡回全局调色板。依据：用户显式要求「进行主题色切换时需要有过渡而非闪切」「媒体库进入详情页加载态不恢复应用主题色，两个动态主题页间在图片出现后过渡切换」。非隐藏兜底——保留逻辑的依据是用户显式需求且不改变正常成功路径。见 Revision History v1.7。

**落点**：`feature/library/LibraryRoute.kt`。在 `LibraryScreen` 外层包一层薄壳 `YanamixTheme`，以当前 `RecommendationPager` 页的 primary backdrop 提取色作为种子色。

**取色源**：
- 种子色来自 `RecommendationPager` **当前页的 primary backdrop**（Emby `Backdrop` 或 `Primary`），**不是** logo。logo 通常为透明背景单/双色品牌 PNG，取色不稳定；primary backdrop 是当前页全屏主视觉，取色语义与详情页封面取色一致。
- 复用 §4.2 的 `CoverColorExtractor` 接口对推荐大图的 `ImageBitmap` 调 `extract`；不新增取色接口。

**作用范围**：
- 作用于**整个 `LibraryRoute` 子树**：顶部推荐区、媒体库分类卡片、继续观看行、各媒体库分类内容行，以及媒体库范围内派生的所有组件（按钮、卡片、副标题等）。
- **不**扩散到从媒体库点进去的详情页、播放页、搜索页、服务器管理页、设置页。详情页有自己的动态主题开关；播放页强制深色（§4.1）；其他页面沿用全局主题。
- 顶层导航侧栏/底栏属于 app-shell 全局主题，不受媒体库动态主题影响。作用域仅"当前显示的媒体库路由内容"。

> **v1.6（2026-07-03）作用域扩展（中变更，覆盖上文「顶层导航侧栏/底栏不受影响」）**：经用户确认「动态主题色的应用范围包含该页面所有组件和此时的侧边栏，即调色板完全不在此时生效」，场景动态主题的 `YanamixTheme` 包裹从 `LibraryRoute` 子树上提到 app-shell 导航壳层级。`LibraryRoute` 不再自包 `YanamixTheme`，改为经 `onSceneSeedChange: (Color?) -> Unit` 回传当前页 primary backdrop 种子色（null=未启用/取色未成功）给 `AppShell`；`AppShell` 用 `YanamixTheme(effectiveScheme)` 包裹整棵 `YanamixNavigationScaffold`，使**侧边栏（Rail/Side）/ 底部栏（Bottom）/ 竖屏展开抽屉 + 媒体库内容区**全部跟随推荐图动态主题色，调色板（Level 2 全局色源）在该页完全不生效。代价（用户接受）：竖屏滑动推荐页时底部导航栏会逐页换色（沉浸感强但略跳）。场景 seed=null 时回退全局方案；换路由 `sceneSeed` 重置为 null。回传用 seed 而非 ColorScheme，避免无限重组（同 §4.2 v1.6）。见 Revision History v1.6。

**翻页切换时机与过渡**：
- ~~切换判定用**当前页 index**（`RecommendationPager` 松手吸附后稳定的 page 值），**不在拖拽跟手过程中实时插值切换**——v1.74 明确推荐区拖拽实时跟手，若同时插值 A→B 调色板会让整个媒体库色调随手指抖动，视觉噪声过大。~~ **（v1.10 覆盖，见下方 v1.10 blockquote）现行**：切换判定用**视觉主导页**——拖拽 / 吸附时相邻页在推荐区可见宽度过半（`|dragOffsetPx| >= pageWidthPx/2`，纯函数 `recommendationPagerDominantIndexDelta`）即成为主导页，**含手动拖动跟手实时判定**；图片滑过推荐区一半即换色。越过半屏才**离散**切一次（每次拖拽最多切一档、非连续插值），色板本身再由 `animateColorSchemeAsState` 缓动，故不随手指抖动——原 v1.74 担忧由此化解。
- 新页 primary backdrop **加载成功后**（Coil 内存缓存命中，与 v1.95 动画判定同源）立即触发取色 → 生成新 `ColorScheme` → 用 Compose `animateColorAsState` 对 ColorScheme **全部字段**做缓动过渡（`animateColorSchemeAsState`）。过渡时长 **v1.10 起为 `SceneThemeTransitionMillis` = 480ms**（原 300ms 与 `ImageTransitionSpec.crossfadeMillis` 对齐；v1.10 应用户「减缓全局主题色切换过渡速度」要求上调，并与图片 crossfade 解耦）。
  - **v1.8 补正**：上述「内存缓存命中即触发取色」依赖 `RecommendationPager` 三层页槽 `RecommendationPageLayer` 以 `key(media.ref)` 显式 rezoned。无 `key` 时 Compose positional 复用语义下，新页移入 current 槽位后 `AsyncMediaImage` 内存命中分支的 `LaunchedEffect(url){ onImageLoaded(cached.image) }` 不按新 url 重新挂载，新页不回调取色（仅首张因首次未命中走 `onSuccess` 直接触发取色而生效）。`key(media.ref)` 让换页=换节点重新挂载，内存命中分支同步直接渲染（`Image`+`asPainter`）无加载闪烁。
  - **v1.9 补正」：`key(media.ref)` 修复 `onImageLoaded` 回调后仍不换色——根因在场景种子上报链：`coverSeed` 在 `onCurrentPagePrimaryLoaded` 的 `scope.launch{} CoverColorExtractor.extract` 协程里被裸写（对 `MutableState` 在 Compose recompose phase 之外的写，仅标记失效、需等下次 Route 重组才同步），而 v1.6 起上报用 `SideEffect { onSceneSeedChange(...) }`，`SideEffect` 依赖外层 Route recompose 才执行。首屏 `state` 从 Loading→Content 高频重组时 `SideEffect` 被反复捎带执行、首张取色被顺带上报（故首张生效）；翻页后界面稳定、`state` 不再变、Route 不再重组，`SideEffect` 不再执行，翻页取色成功后 `coverSeed` 新值悬置、上报不到 app-shell，`sceneSeed` 停在首张色 → 翻页不换色。修复：`LibraryRoute`/`DetailsRoute` 上报改用 `LaunchedEffect(coverSeed, dynamicThemeEnabled){ onSceneSeedChange(...) }`——`LaunchedEffect(key)` 在 key 变化时确定性重启并执行、直接订阅 `coverSeed`，不依赖外层是否重组，翻页/换媒体取色成功后 `coverSeed` 变化 → effect 重启 → 确定性上报新色 → app-shell `sceneSeed` 更新 → 换色。`DetailsRoute` 同构根因一并修。经 `PaxGRILL` 临时日志定位（日志已移除）。属小变更：仅改上报机制（`SideEffect`→`LaunchedEffect`），不改 `onSceneSeedChange: (Color?) -> Unit` 签名 / null 语义 / 模块边界 / §4.3 取色契约。
> **v1.10（2026-07-03）取色时机改「视觉主导页」+ 过渡减速（小变更，覆盖上文切换判定与 300ms 过渡时长）**：应用户「将推荐页面切换改色的时机改为图片滑动到过了推荐区域一半时切换，含手动拖动也是；同时减缓一点滑动动画速度和全局主题色切换时的过渡速度」要求。变更三点：(a) **取色切换判定**从 ~~当前页 index（松手吸附后稳定值）、不在拖拽跟手中插值~~ 改为**视觉主导页**——相邻页在推荐区可见宽度过半即主导（纯函数 `recommendationPagerDominantIndexDelta(dragOffsetPx, pageWidthPx)`，阈值 `pageWidthPx/2`），**含手动拖动跟手实时判定**；取色链从 `LaunchedEffect(items, currentIndex)` 改为订阅 `colorIndex = shiftIndex(currentIndex, dominantDelta)`，`onPrimaryImageLoaded` 门控同步改按主导页快照判定。(b) **推荐区吸附 / 翻页滑动动画**时长 `RecommendationSettleDurationMillis` 从 180ms 上调至 260ms。(c) **整张色板过渡**时长 `SceneThemeTransitionMillis` 从 300ms（原与 `ImageTransitionSpec.crossfadeMillis` 对齐）上调至 480ms 并与图片 crossfade 解耦。原 v1.74 / v1.9 决策「不在拖拽跟手中插值以免色调随手指抖动」的担忧由「越过半屏才**离散**切一次（主导页是离散量、每次拖拽最多切一档）+ 色板 `animateColorSchemeAsState` 缓动」化解，非连续插值。三者均属纯 UI 呈现参数，非隐藏兜底 / 硬编码超时、不改变正常成功路径。见 Revision History v1.10。

- **图未加载完成时不切换**：翻到尚未预加载完成的页 → 等图加载结束（成功或失败）再决定：成功 → 用新种子；失败（`FailedImageRegistry` 3 次退避后放弃）→ 保留上一次成功种子色，不切换。
- **单页取色失败**：`CoverColorExtractor.extract` 返回 `null` → 保留上一次成功种子色；**不回退全局主题**（避免翻页时局部闪回全局调色板造成的色感跳变）。
- **首次进入媒体库**：`RecommendationPager` 首页 backdrop 加载完成前，若 app-shell 已持有上一场景色（见 v1.7）则沿用之，否则用**全局主题**（Level 2 决定的调色板 or 系统强调色）；首图加载成功后再淡入到动态调色板。**不缓存冷启动种子色**——收益不明显且引入额外复杂度。

**开关**：`libraryDynamicThemeEnabled: Boolean` 持久化到 `SettingsRepository`。开启时按上述规则派生媒体库子树 `ColorScheme` 并通过 `YanamixTheme(colorScheme = ...)` 应用；关闭时沿用全局 `ColorScheme`。默认 `false`（opt-in 增强，与详情页动态主题对称）。

**不新增依赖**：复用 `material-color-utilities`（`resolveColorScheme` 生成 tonal 色板）+ `androidx-palette`（Android 侧取色实现）。

**限制类参数**：整张色板过渡时长 `SceneThemeTransitionMillis`（v1.10 起 480ms，原 300ms）、推荐区吸附 / 滑动时长 `RecommendationSettleDurationMillis`（v1.10 起 260ms，原 180ms）均为集中常量，注释写明依据（用户「减缓过渡 / 滑动速度」要求）、不暴露为用户设置、不改变正常成功路径。「滑过推荐区一半即换色」的半屏阈值 `pageWidthPx/2` 是用户显式定义的切换点、非防御性截断。翻页取色失败保留上次种子色属于**用户显式开启动态主题后的自然行为**，非隐藏兜底：如果所有可预见的推荐图都取色失败（罕见），媒体库退化为"首次成功种子色"直到用户关闭动态主题或翻到可取色的页；不静默切回全局主题避免闪烁。

### 5. 高对比度深色（AMOLED）

- 独立开关 `amoledBlack: Boolean`，仅 `ThemeMode == Dark`（或 `Auto + systemInDark`）时生效。
- `AmoledDarkColorScheme` = `DarkColorScheme` 派生，`background`/`surface` 改为 `Color.Black`，其余保持。
- `YanamixTheme` 在 Dark 生效时按开关选 `AmoledDarkColorScheme`。
- Settings UI 在深色相关区域加「高对比度深色（AMOLED 省电）」开关，文案走 `AppDisplayLanguage`。

### 6. 设置持久化与响应式流（方案 A）

`SettingsStore` 接口**不改**。在 `shared/data` 新增 `SettingsRepository`：

```kotlin
class SettingsRepository(private val store: SettingsStore) {
    private val _themeMode = MutableStateFlow(ThemeMode.Auto)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()
    // dynamicColorEnabled / selectedPalette / amoledBlack / detailDynamicThemeEnabled 同理

    suspend fun setThemeMode(mode: ThemeMode) {
        store.writeString("theme_mode", mode.name.lowercase())
        _themeMode.value = mode
    }
    // 其余 setter 同理
}
```

启动时一次性 `readString` 读全部键填入对应 StateFlow；写入时先 `writeString` 持久化再同步更新 flow。本方案不在 `SettingsStore` 加 `observe` 契约，因为当前所有设置写入都走 `feature/settings` 单一入口，不存在绕过 Repository 的场景（依据：`SettingsStateHolder` 是现有唯一写入点）。若未来引入多进程 / 外部同步，再升级为 `observe` Flow 契约。

**新增键**（key 常量集中在 `SettingsRepository` 管理，v1.1 补 `library_dynamic_theme_enabled` 与默认值列）：

| key | 取值 | 默认值 | 说明 |
|---|---|---|---|
| `theme_mode` | `light` / `dark` / `auto` | `auto` | 主题模式 |
| `dynamic_color_enabled` | `true` / `false` | `false` | Level 2 色源：系统强调色开关（与 `selected_palette` 互斥，见 §2.6） |
| `selected_palette` | `ThemePalette.name` | `Blue` | Level 2 色源：预设调色板（与 `dynamic_color_enabled` 互斥） |
| `amoled_black` | `true` / `false` | `false` | AMOLED 纯黑开关（仅 Dark 生效，优先于场景动态主题） |
| `library_dynamic_theme_enabled` | `true` / `false` | `false` | v1.1 新增：媒体库动态主题开关，跟随推荐大图取色 |
| `detail_dynamic_theme_enabled` | `true` / `false` | `false` | 详情页动态主题开关，跟随封面取色 |

**默认值原则**：所有场景动态主题（`library_dynamic_theme_enabled` / `detail_dynamic_theme_enabled`）与 AMOLED 均默认关闭，属 opt-in 增强；模式默认 `auto` 跟随系统。首次进入应用不给"应用主题为什么变了"的意外感。

**旧键迁移**：`dark_theme`（Boolean）废弃。`SettingsRepository` 初始化时做一次迁移：`dark_theme=true` → `theme_mode=dark`，`false` → `theme_mode=light`；首次升级（`theme_mode` 不存在且 `dark_theme` 存在）默认 `theme_mode=auto`。迁移完成后不删除 `dark_theme`，避免回滚丢失原偏好。

### 7. i18n 要求

所有新增用户可见文本必须经 `AppDisplayLanguage` 分支提供，集中走 `composeResources` 或现有 `AppLanguageSettings.lockedDisplayLanguage` 分支，不硬编码单一语言。

**v1.1 文案清单**（简中示例；其他语言待多语言解锁时补齐）：

- Settings 主页入口 row：`外观` / 副标题（动态拼接摘要，规则见 §2.5）
- 外观子页面顶栏标题：`外观`
- 主题模式段：`主题模式` / `浅色` / `深色` / `自动`
- 主题色段：段落标题 `主题色` / `使用系统强调色` / 副标题 `跟随系统或壁纸的强调色` / 不支持提示 `当前系统不支持` / `调色板`
- 动态主题段：段落标题 `动态主题` / `媒体库动态主题` / 副标题 `根据推荐大图切换媒体库主题色` / `详情页动态主题` / 副标题 `根据封面切换详情页主题色`
- 深色模式段：段落标题 `深色模式` / `AMOLED 纯黑背景` / 副标题 `纯黑像素不发光，仅深色模式生效`

## Consequences

- `PlatformServices` 契约新增 `systemAppearanceProvider` 字段，属中变更；`AndroidPlatformModule` / `DesktopPlatformModule` 需补绑定，fake / preview 平台装配也需补 noop 实现。
- `shared/data` 新增 `SettingsRepository`，`feature/settings` 的 `SettingsStateHolder` 改为依赖 `SettingsRepository` 而非直接调 `SettingsStore`。
- `YanamixTheme` 签名从零参数变为多参数，所有调用点（`App.kt:133`、`PlayerRoute`、`DetailsScreen`、v1.1 追加 `LibraryRoute`）需更新。
- 新增两个依赖：`material-color-utilities`（commonMain）、`androidx-palette`（androidMain only）。`libs.versions.toml` 与相关模块 `build.gradle.kts` 需同步。
- `feature/details` 新增封面取色能力，涉及平台 actual 实现（`CoverColorExtractor`）。
- **v1.1 追加**：`feature/library` 新增媒体库子树主题包裹，复用 `CoverColorExtractor` 对 `RecommendationPager` 当前页 primary backdrop 取色；不新增取色接口，不新增依赖。
- **v1.1 追加**：`feature/settings` 新增 `AppearanceSettingsRoute` push 子页面，属中变更——同步更新 `docs/architecture/01-navigation-map.md`。**不新增顶层目的地**，与 ADR-0006 导航状态边界一致。
- `feature/player` 仅加一处局部主题包裹，不新增抽象。
- 不新增顶层目的地、不改变 ADR-0006 导航状态边界、不改变媒体数据来源或导航契约。
- 本 ADR 不引入固定超时、长度截断、条数上限、重试上限、降级或静默回退逻辑；`amoledBlack`、`detailDynamicThemeEnabled`、`libraryDynamicThemeEnabled` 均为用户显式开关，非隐藏兜底。
- **AMOLED 优先于场景动态主题**（v1.1 显式记录）：Dark + `amoledBlack=true` 时，媒体库/详情页动态主题只影响 `primary`/`secondary`/`tertiary`/`primaryContainer` 等着色层，不影响 `background`/`surface`（强制纯黑）。理由：AMOLED 是用户显式的省电诉求，优先级高于视觉个性化；场景动态主题的价值主要在着色层，AMOLED 下依然完整保留。实现上依赖 `resolveColorScheme` 现有执行顺序（seed 生成 tonal 色板 → amoled 覆盖 background/surface），amoled 在最后一步天然优先，无需改动执行顺序。
- `SettingsStore` 接口不变，方案 A 的响应式能力集中在 `SettingsRepository`；若未来出现绕过 Repository 的写入场景，需升级为 `observe` Flow 契约（届时按中变更流程补 ADR 修订）。

## Superseded

- 旧 `dark_theme`（Boolean）设置键与 `SettingsStateHolder.toggleTheme()` 内存态切换逻辑废弃，由 `SettingsRepository.themeMode` + 持久化写入取代。旧键数据按 §6 迁移规则保留可回滚。

## 实施分期

| 期 | 内容 | 依赖 | 新增依赖 |
|---|---|---|---|
| P-T1 | `ThemeMode` 三模式 + 浅色 ColorScheme + `SystemAppearanceProvider` 深浅检测 + `SettingsRepository` + Settings UI 三选一 + 旧键迁移 | 无 | 无 |
| P-T2 | 预设调色板 12 组 + `material-color-utilities` 依赖 | P-T1 | `material-color-utilities` |
| P-T3 | 动态色彩（Android `dynamicColorScheme` + Windows 强调色） | P-T2 | 无（复用 material3） |
| P-T4 | AMOLED 纯黑开关 | P-T1 | 无 |
| P-T5 | 播放页强制深色（一处 Composable 包裹） | P-T1 | 无 |
| P-T6 | 详情页封面取色动态主题 + `androidx-palette` 依赖 | P-T3 | `androidx-palette` |
| P-T7 | Shape 系统 + 主题相关文档同步 | 全程 | 无 |
| P-T8 | v1.1 新增：媒体库动态主题（`RecommendationPager` 当前页 primary backdrop 取色 + 300ms `animateColorAsState` 过渡） | P-T6 | 无（复用 §4.2 依赖） |
| P-T9 | v1.1 新增：外观 Settings 子页面 `AppearanceSettingsRoute` + 主页入口 row 动态摘要副标题 | P-T1 | 无 |

P-T4、P-T5 可与 P-T1 并行，成本极低。P-T8 依赖 `CoverColorExtractor` 落地（P-T6），P-T9 可在 P-T1 完成后独立进行。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-21 | v1.13 | 页面文本可读性判定输入收窄（中变更，见 ADR-0050）：媒体库 / 详情页在毛玻璃开启时，文本明暗与对比度判定不再取 `MaterialTheme.colorScheme.background`，改取导航壳按真实绘制顺序合成出的「模糊背景图平均色 + 用户可调遮罩」实际背景色，并按 WCAG 2.1 AA（4.5:1）决定是否换到纯黑 / 纯白。毛玻璃关闭时所有入口原样返回主题色，即本 ADR 改动前行为。`resolveColorScheme` / 场景 seed 生命周期 / 480ms 全字段动画 / v1.12 的 tab transition 门控 / AMOLED 优先级 / 全部设置键均不变；新增的两个动画量以 `State` 持有并经 `derivedStateOf` 求阶跃结果，不引入逐帧 CompositionLocal 更新 | 用户反馈「亮色模式出现黑背景 / 暗色模式出现亮背景导致页面文本不可见」。根因是主题色板与真实页面背景在毛玻璃下解耦（本 ADR 只定义色板，毛玻璃背景由导航壳另行合成），而两页可读性判定一直沿用色板 `background`。属中变更：修改本 ADR「文本前景色由主题明暗派生」这一隐含契约，影响 ui/foundation 公开 API 与两个 feature 的取色落点 |
| 2026-08-19 | v1.12 | 顶层 tab fade 期间延迟全色板动画目标提交（中变更）：sceneSeed 继续按 v1.7/v1.9 规则更新与保留，但 app-shell 在同一顶层 Transition running 时冻结已提交主题解析目标，真正 idle 后只提交最新目标；同 tab 换图/封面、NavDisplay push/pop、480ms/48 字段动画、毛玻璃和开关不变 | Windows Desktop 归档性能调查确认 480ms 全色板逐帧 CompositionLocal 更新与 300ms 双 live 页面树 fade 形成乘法成本；用真实 Transition 状态错峰可保留全部视觉节奏，见 ADR-0033 v1.6 |
| 2026-07-14 | v1.11 | §4.1 播放页强调色跟随调色板（中变更）：播放页 `YanamixTheme` 传入的 `ColorScheme` 由固定 `DarkColorScheme`（品牌基础深色，seed=null）改为 `resolveColorScheme(ThemeMode.Dark, systemInDark=true, seed=globalSeed, amoled=false)`——始终深色沉浸底不变（isDark 固定 true，不受全局 themeMode / 场景 sceneSeed 影响），但 primary/secondary/tertiary 等着色层由用户调色板 / 系统强调色种子（`globalSeed`，与全局同色源见 §2.6）派生，使播放器 overlay 中进度条、菜单选中高亮、错误色等 `MaterialTheme.colorScheme` 着色遵守调色板。落点：`App.kt` `AppShell` 新增 `playerColorScheme` 派生并经 `PlayerRoute(colorScheme=...)` 新增形参下发；`PlayerRoute` 新增 `colorScheme: ColorScheme = DarkColorScheme` 形参（默认值保持向后兼容，宿主未下发时行为与历史一致）。overlay 前景硬编码 `Color.White`/`Color.Black`（顶栏 / 控件文字 / 手势 HUD / 渐变底衬）不变——属叠加在视频上的沉浸式设计，与主题色无关。amoled=false：保持既有沉浸深色表面（非纯黑），仅新增「强调色跟随调色板」，不改播放页表面明度。无新增硬限制 / 截断 / 超时 | 用户要求「播放器页面的颜色当前没有遵守主题，修复」。原 §4.1「强制深色，无视全局」使播放页强调色不跟随用户调色板。属中变更：修改主题系统契约 ADR-0031 的播放页场景着色边界（从「完全无视全局」收窄为「仅深色明度无视全局，强调色跟随全局色源」），影响 §4.1 落点与 app-shell 主题组合职责；保留「播放页始终深色、不受场景动态主题影响」核心意图。旧「强制深色无视全局」按 AGENTS.md 标记 Superseded 保留 |
| 2026-07-03 | v1.10 | §4.3 P-T8 取色时机改「视觉主导页」+ 滑动 / 过渡减速（小变更）：(a) 推荐区取色切换判定从「当前页 index（松手吸附后稳定值）、不在拖拽跟手中插值」改为「视觉主导页」——新增纯函数 `recommendationPagerDominantIndexDelta(dragOffsetPx, pageWidthPx)`（相邻页在推荐区可见宽度过半即主导，阈值 `pageWidthPx/2`，含手动拖动跟手实时判定），`RecommendationPager` 取色链从 `LaunchedEffect(items, currentIndex)` 改为订阅 `colorIndex = shiftIndex(currentIndex, dominantDelta)`、`onPrimaryImageLoaded` 门控同步改按主导页实时快照判定；(b) 推荐区吸附 / 翻页滑动动画 `RecommendationSettleDurationMillis` 180ms→260ms；(c) 整张色板过渡 `SceneThemeTransitionMillis` 300ms→480ms 并与 `ImageTransitionSpec.crossfadeMillis` 解耦。补 `LibraryRecommendationPagerDragTest` 两用例覆盖半屏阈值离散切换；同步更新 §4.3 原文（旧切换判定标 Superseded + v1.10 blockquote）、`LibraryRoute`/`App.kt`/`AnimateColorScheme.kt` 注释。原「不在跟手中插值以免色调随手指抖动」担忧由「越过半屏才离散切一档（主导页是离散量、每次拖拽最多切一档）+ 色板 `animateColorSchemeAsState` 缓动」化解。无新增硬限制 / 截断 / 超时 | 用户要求「将推荐页面切换改色的时机改为图片滑动到过了推荐区域一半时切换，含手动拖动也是；同时减缓一点滑动动画速度和全局主题色切换时的过渡速度」。属小变更：反转 §4.3 一条子决策（取色切换判定）+ 两个 UI 呈现时长常量调整，不改 `onSceneSeedChange: (Color?) -> Unit` 签名 / 模块边界 / 取色契约；旧决策按 AGENTS.md 标记 Superseded 保留 |
| 2026-07-03 | v1.9 | §4.2 / §4.3 场景种子上报悬置修复（小变更）：`LibraryRoute`/`DetailsRoute` 的场景种子上报由 `SideEffect { onSceneSeedChange(if (dynamicThemeEnabled) coverSeed else null) }` 改为 `LaunchedEffect(coverSeed, dynamicThemeEnabled) { onSceneSeedChange(if (dynamicThemeEnabled) coverSeed else null) }`。根因：`coverSeed` 在 `onCurrentPagePrimaryLoaded`/`onCoverImageLoaded` 的 `scope.launch{} CoverColorExtractor.extract` 协程里被裸写（对 `MutableState` 在 Compose recompose phase 之外的写，仅标记失效、需等下次 Route 重组才同步）；`SideEffect` 依赖外层 Route recompose 才执行——首屏 `state` Loading→Content 高频重组时 `SideEffect` 被反复捎带、首张取色顺带上报（故首张生效），翻页/换媒体后界面稳定、`state` 不再变、Route 不再重组，`SideEffect` 不再执行，取色成功后 `coverSeed` 新值悬置、上报不到 app-shell，`sceneSeed` 停在首张/旧封面色 → v1.8 `key` 修复 `onImageLoaded` 回调后翻页/换媒体仍不换色。`LaunchedEffect(key)` 在 key 变化时确定性重启并执行、直接订阅 `coverSeed`，不依赖外层是否重组，取色成功后 `coverSeed` 变化 → effect 重启 → 确定性上报新色 → app-shell `sceneSeed` 更新 → 换色。`DetailsRoute` 同构根因一并修。经 `PaxGRILL` 临时日志定位（日志已移除，不构成埋雷式逻辑）。属小变更：仅改上报机制，不改 `onSceneSeedChange: (Color?) -> Unit` 签名 / null 语义（v1.7）/ 模块边界 / §4.2/§4.3 取色契约；无新增硬限制 / 截断 / 超时 | 用户反馈经第二轮 `/grilling` 定位「媒体库推荐区域翻页仍然没有进行主题色调整」——v1.8 `key(media.ref)` 修复 `onImageLoaded` 回调链后重新构建仍不换色。经诊断日志确认取色→换色链 `[A]-[J]` 中 `coverSeed` 在翻页后确更新为新页色，但 `SideEffect REPORT` 与 `onSceneSeedChange UPDATING` 行在翻页后消失，断点确定为 `[F]`（`SideEffect` 上报依赖外层 recompose）→ `[G]`（app-shell `sceneSeed` 不更新）。属小变更 |
| 2026-07-03 | v1.8 | §4.3 P-T8 翻页取色失效修复（小变更）：`RecommendationPager` 三层 `RecommendationPageLayer` 调用点（prev/current/next）由无 `key` 的 positional 调用改为 `key(media.ref)` 显式 rezoned。根因：预加载链把新页图写入内存缓存后，翻页让新页移入 current 槽位，`AsyncMediaImage` 走内存命中分支（`remember(url){ memoryCache.get }` + `LaunchedEffect(url){ onImageLoaded(cached.image) }`）。在 Compose positional 复用语义下该槽位未被以新 url 重新挂载，`LaunchedEffect(url)` 未按预期重启，新页不回调 `onImageLoaded` → 不取色 → 不换色；而 `LaunchedEffect(items,currentIndex)` 补救路径取 `loadedPrimaryByIndex[currentIndex]` 为空（预加载 `RecommendationPageImagePreloader` 不写该注册表），致仅首张图（首次未命中加载触发 `onSuccess` 直接触发取色）生效。`key(media.ref)` 让「换页=换节点」强制 remount，内存命中分支重新执行 `LaunchedEffect(url)` 回调取色；内存命中分支同步直接渲染（`Image`+`asPainter`），remount 无加载闪烁。无新增硬限制 / 截断 / 超时 | 用户反馈经 `/grilling` 定位「推荐页面翻页时更换动态主题色功能未生效」——开了开关仅首张图生效后续不换。属小变更：仅改 `RecommendationPager` 内部组合语义，不改签名 / 模块边界 / §4.3 取色契约；与 `LazyList` 用 `key(item.id)` 让 item remount 同属既定 Compose 模式 |
| 2026-07-03 | v1.7 | §4.2 / §4.3 场景色生命周期修正（小变更）：v1.6 的 `LaunchedEffect(currentRoute){ sceneSeed=null }`（换路由清空）+ `effectiveScheme = if (sceneSeed != null) animatedScheme else globalScheme`（条件跳变）在场景页间切换 / 新场景页加载期造成两个问题——(a) 媒体库→详情页切换时立即清空，导航壳在详情页封面图加载期间闪回全局调色板；(b) null↔非 null 边界直接跳至 globalScheme 造成闪切。修正：`sceneSeed` 持有「最近一次成功取色」种子，仅在离开场景动态上下文（当前路由非 `Library`/`Details`，或对应动态主题开关关）时由 `LaunchedEffect(currentRoute, currentSceneDynamicEnabled)` 清空；`onSceneSeedChange` 仅非空 seed 更新（场景页回传 null=加载中/取色失败不清空，保留上一成功种子作加载态底色）；`effectiveScheme` 始终取 `animateColorSchemeAsState(sceneTarget)`（离开场景页也由动画从场景色平滑过渡到 globalScheme）。更新 `LibraryRoute`/`DetailsRoute` 文档注释与 `App.kt` 场景色块 | 用户反馈三点：(1) 动态主题色不随推荐页翻页切换只有一个色；(2) 主题色切换需过渡而非闪切；(3) 媒体库进入详情页加载态不应恢复应用主题色，两动态主题页间在图片出现后过渡切换。保留逻辑依据为用户显式需求且不改变正常成功路径，非隐藏兜底。属小变更：在 v1.6 作用域内修正场景色生命周期与缓动语义，不改模块边界 / 接口签名（`onSceneSeedChange: (Color?) -> Unit` 签名不变，仅 null 语义调整）；已同步更新 §4.3 原文 v1.7 标注与 Stage Plan §5.8 Revision History |
| 2026-07-03 | v1.6 | §4.2 / §4.3 作用域扩展（中变更）：场景动态主题（P-T6 详情页封面取色 / P-T8 媒体库推荐图取色）的 `YanamixTheme` 包裹从 Route 子树上提到 app-shell 导航壳层级。`LibraryRoute`/`DetailsRoute` 不再自包 `YanamixTheme`（移除 `themeMode`/`systemInDark`/`amoled`/`globalSeed` 参数与 `resolveColorScheme`/`animateColorSchemeAsState` 调用），改为新增 `onSceneSeedChange: (Color?) -> Unit` 参数经 `SideEffect` 回传场景种子色（null=未启用/取色未成功）；`AppShell` 新增 `var sceneSeed by remember { mutableStateOf<Color?>(null) }` + `LaunchedEffect(currentRoute) { sceneSeed = null }`（换路由重置，避免离开场景页后导航壳残留上一页封面色），统一 `resolveColorScheme` + `animateColorSchemeAsState` 派生缓动 `effectiveScheme`，用 `YanamixTheme(effectiveScheme)` 包裹整棵 `YanamixNavigationScaffold`——侧边栏（Rail/Side）/ 底部栏（Bottom）/ 竖屏展开抽屉 + 内容区全部跟随场景动态主题色，调色板（Level 2 全局色源）在该页完全不生效；`windowOverlay` 保留在 `YanamixTheme` 之外（继承全局主题，非场景色）。回传用 seed（`Color` 值类型结构相等）而非已解析 `ColorScheme`——`resolveColorScheme` 每次返回新实例，回传 ColorScheme 会触发 app-shell 无限重组 | 用户要求「动态主题色的应用范围包含该页面所有组件和此时的侧边栏，即调色板完全不在此时生效」；经 AskUserQuestion 确认「全部导航壳跟随」（Rail/Side 侧边栏 + Bottom 底部导航 + 竖屏展开抽屉均跟随动态色，调色板完全不出现；代价：竖屏滑动推荐页底部栏逐页换色，沉浸但略跳，用户接受）。属中变更：主题应用边界从「Route 子树」扩到「Route 子树 + 导航壳」，影响 §4.2/§4.3 作用域表述与 app-shell 主题组合职责，已同步更新 §4.2/§4.3 原文 v1.6 标注与 Stage Plan §5.8 Revision History |
| 2026-07-03 | v1.5 | 落地 §1/§3.1/§3.6/§5.8 P-T3 + §1/§5.8 P-T7：P-T3 平台强调色读取（Android `WallpaperColors.getPrimaryColor()` 取壁纸主色作种子，API 31+/S 守卫，`addOnColorsChangedListener` 跟随壁纸变化；Windows JNA 读 `HKCU\Software\Microsoft\Windows\DWM\AccentColor` REG_DWORD BGR→RGB 重排为 packed ARGB Long，值 `-1`(0xFFFFFFFF) 视为 DWM「未启用强调色」平台客观标志返回 null、Linux 返回 null），`systemAccentColor == null` 时 Settings UI 系统强调色开关直接置灰不可点（`YanamixSwitchRow(enabled=systemAccentAvailable)`），`dynamicColorEnabled=true` 时调色板网格整体置灰不可点但保留选中态显示；外观设置 `AppearanceScreen` 调色板段上方新增「主题色」段标题 + 系统强调色开关（i18n 简中+英文），经 `AppearanceStateHolder`（6 路异构流嵌套 combine Triple 合并，规避 vararg reified 交集类型推断）/`AppearanceRoute`(`systemAccentAvailable` 参数)/`SettingsStateHolder`/`SettingsUiState.Content`/`AppearanceStrings` 全链路接 `SettingsRepository.setDynamicColorEnabled`，app-shell `App` 下钻 `systemAccentAvailable = systemAccentArgb != null`（`ResolvedYanamixTheme` 已按 `dynamicColorEnabled && systemAccentArgb != null` 选系强调色作全局种子）。P-T7：新增 `shared/ui/foundation/.../theme/Shapes.kt` 定义 `YanamixShapes: Shapes`，把 Material3 Shapes 各级圆角映射到 `Dimens` corner radius tokens（extraSmall/small=cornerRadiusS、medium=cornerRadiusM、large=cornerRadiusL、extraLarge=cornerRadiusXL），`YanamixTheme` 的 `MaterialTheme` 调用加 `shapes = YanamixShapes` | P-T3/P-T7 落地：P-T3 此前只到 repository 字段与 app-shell 种子推导，缺系统强调色开关 UI 与平台强调色读取全链路；本次补齐使 §2.6 互斥置灰语义真正生效（开关置灰、调色板网格置灰但保留选中态）。DWM AccentColor `-1`(0xFFFFFFFF) 为 Windows 平台「未启用强调色」客观标志值（非拍脑袋截断），代码注释已说明；Android `getColorHint()` Java API 不存在（实为 `getPrimaryColor()`/`getColorHints()`），改用 `getPrimaryColor()` 取壁纸主色。P-T7 让 `MaterialTheme.shapes.*` 与 `RoundedCornerShape(cornerRadius*)` 圆角统一由 Dimens 单一 token 驱动。属小变更（实现细节落地，契约 / 模块边界 / §2.6 互斥语义不变） |
| 2026-07-03 | v1.4 | 补齐 §1 分层落点「外观设置 UI（场景开关）」：`AppearanceScreen` AMOLED 段后追加「动态主题」段，含「媒体库封面取色」「详情页封面取色」两路独立 `YanamixSwitchRow` 并列开关（默认关，opt-in），经 `AppearanceStateHolder`（combine 两流 + 两 setter）/`SettingsStateHolder`（两 collector）/`SettingsUiState.Content`（两字段）/`AppearanceStrings`（i18n 简中 + 英文两分支，`entrySummary` 按开启态追加片段）全链路接 `SettingsRepository.setLibraryDynamicThemeEnabled`/`setDetailDynamicThemeEnabled` | 补 v1.3 遗漏：v1.3 只下钻 Route 侧消费两开关，外观设置开关 UI 此前被 TODO 延后，默认 `false` 下两路动态主题功能不可达；本次补齐使功能真正可由用户开启；属小变更（仅补齐 §1 已规划设置 UI 落点，契约 / 模块边界不变） |
| 2026-07-03 | v1.3 | §4.2 / §4.3 落地 P-T6 / P-T8：`CoverColorExtractor` 签名由 `expect suspend fun extract(image: ImageBitmap): Color?` 调整为 `expect suspend fun extract(image: coil3.Image): Color?`——Android actual 经 `(image as coil3.BitmapImage).bitmap` 直送 `androidx.palette`，desktop actual 经 `(image as coil3.BitmapImage).bitmap.asComposeImageBitmap().toAwtImage()` 送 MaterialKolor `QuantizerCelebi`+`Score`；`AsyncMediaImage` 新增 `onImageLoaded: (Image) -> Unit` 回调（内存命中与 SubcomposeAsyncImage onSuccess 两路径同源触发）；P-T8 翻页取色用 `RecommendationPager` 内 `loadedPrimaryByIndex` 注册表 + 松手吸附后稳定 `currentIndex` 触发（不在拖拽跟手中实时插值），全色板 300ms 缓动由新增 `animateColorSchemeAsState`（逐字段 `animateColorAsState` + `ColorScheme.copy` 全 46 字段插值，`durationMillis` 沿用 `ImageTransitionSpec.crossfadeMillis`）实现；app-shell `AppShell` 下钻主题上下文到 `LibraryRoute`/`DetailsRoute` | P-T6/P-T8 实现：取色入参改为 `coil3.Image` 消除平台分歧（Android `BitmapImage` 包 `android.graphics.Bitmap`、desktop 包 Skia `Bitmap`，统一从 `coil3.BitmapImage.bitmap` 取平台位图），能力 / 契约（返回 `Color?`、失败由调用方保留上次种子）不变；300ms 为对齐 `crossfadeMillis` 常量、非新增硬限制；属小变更（实现细节，§4.2/§4.3 契约 / 模块边界不变） |
| 2026-07-02 | v1.2 | §3.5 依赖占位坐标 `com.material-color:material-color-utilities` 替换为 MaterialKolor `com.materialkolor:material-kolor` 2.1.1（material-color-utilities 的 KMP 官方封装，能力等价）；`resolveColorScheme` 经 `dynamicColorScheme(seedColor, isDark, isAmoled = false)` 真正消费 `seed` 生成 tonal 色板，AMOLED 仍由末步 `.copy(background/surface = Black)` 统一派生 | P-T2 落地：原始 material-color-utilities 无 commonMain KMP 发布物，用户确认改用官方 KMP 封装 MaterialKolor；属小变更（实现细节，能力 / 契约 / 模块边界不变） |
| 2026-07-02 | v1.1 | 追加媒体库动态主题、外观 Settings 子页面、Level 2 双字段互斥语义、AMOLED 优先级说明、`libraryDynamicThemeEnabled` 字段与默认值列 | 用户要求强调"浅色/深色是一切主题大前提，在此基础上可选调色板/系统强调色，启用媒体库/详情页动态主题时按顶部大图动态切换该页调色板"；grilling 决策：媒体库动态主题种子源为 `RecommendationPager` 当前页 primary backdrop、作用整个 `LibraryRoute` 子树、翻页松手吸附后触发 300ms 缓动过渡、图未加载完成/取色失败保留上次种子色、不缓存冷启动种子；Level 2 保留双字段但互斥、`systemAccentColor == null` 时开关直接置灰不可点；AMOLED 优先级高于场景动态主题；外观改为 Settings 子页面 `AppearanceSettingsRoute` + 主页入口 row 动态摘要 |
| 2026-07-01 | v1.0 | 新增主题系统改造 ADR | 用户要求引入基础模式切换、动态色彩 / 调色板、播放页与详情页场景增强、AMOLED 纯黑；中变更记录分层决策、平台抽象边界、方案 A 设置持久化、新依赖选型与实施分期 |
