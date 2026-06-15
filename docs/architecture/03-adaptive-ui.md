# Yanamix 自适应 UI 策略

本文定义 Yanamix 在 Stage 8 之后采用的自适应 UI 规则。该文档只描述 UI 形态、导航布局、输入模式和页面布局策略，不改变 datasource、domain、navigation route 或播放器后端契约。

## 1. 目标与边界

Yanamix 的 UI 不按 Android phone、tablet、desktop、TV 拆 feature 目录。平台入口只负责提供窗口、输入设备和运行形态信息，业务页面通过 `shared/ui/adaptive` 读取策略，并在屏幕层选择合适的 layout。

自适应 UI 的第一层分支是**导航形态（navigation posture）**。它由当前应用窗口的**可用宽度**为主、长宽比例与显示方向为辅共同决定，产出两种形态：

- `PortraitUi`：竖屏形态。导航栏位于底部，只使用 `touch` 与 `pointer` 两种布局档位。
- `LandscapeUi`：横屏形态。导航栏位于左侧，可使用 `touch`、`pointer`、`remote` 三种布局档位。

> **命名说明：** `PortraitUi` / `LandscapeUi` 描述的是 **UI 导航形态**，不是设备的物理方向。判定主线是"可用宽度是否跨过断点"，而非"高是否大于宽"。因此一个物理上竖向但足够宽的窗口（如平板竖屏）会进入 `LandscapeUi`。实现时严禁用 `height > width` 这类物理方向判断代替断点判定。

由于这一分支由窗口而非物理设备决定，所以：

- 桌面端窗口可自由缩放，同一台桌面设备可随窗口尺寸在竖屏形态、横屏形态以及 `touch` / `pointer` / `remote` 档位之间切换。
- 该规则天然覆盖分屏（split-screen）、多窗口和折叠屏：这些场景改变的只是可用窗口尺寸，走同一套断点逻辑，无需额外分支。
- 系统字体 / 显示缩放会改变可用内容空间，从而影响有效宽度档位；断点判定应基于缩放后的有效尺寸，而非物理像素。

典型场景只作为理解示例，不作为判定条件：

- 窄宽窗口使用竖屏形态，例如常见手机竖屏窗口。
- 宽窗口（无论物理上横向还是竖向，只要可用宽度过断点）使用横屏形态，例如手机横屏窗口、平板可用窗口、桌面宽窗口和 TV 窗口。
- 同一设备在不同窗口比例下可触发不同形态；平板、桌面或外接显示场景不应绕过断点规则。

## 2. 核心模型

| 模型 | 取值 | 职责 |
|---|---|---|
| `WindowSizeClass` | `Compact` / `Medium` / `Expanded` 或等价取值 | 由可用宽度断点产出，是选择 `OrientationUi` 的主输入。当前代码已存在同名模型；业务屏幕可读取，但不得把它当作平台类型判断。 |
| `OrientationUi` | `PortraitUi` / `LandscapeUi` | 表示当前窗口应使用竖屏形态还是横屏形态（底部导航 vs 左侧导航）。 |
| `InputMode` | `Touch` / `Pointer` / `Remote` | 表示当前主要交互模式，用于决定点击目标、信息密度、焦点预留和控制层布局。 |
| `AdaptiveLayoutSize` | `Touch` / `Pointer` / `Remote` | 表示当前 layout 密度档位，服务于 UI 密度和导航形态。默认由 `InputMode` 与 `UiFormFactor` 派生，但允许被显式覆盖，不必与真实输入设备一一绑定。 |
| `UiFormFactor` | `Handheld` / `Tablet` / `Desktop` / `Tv` 或等价取值 | 表示运行形态，用于补充平台能力、输入默认值和十英尺 UI 判断，不直接决定竖屏 / 横屏形态。 |

`InputMode` 与 `AdaptiveLayoutSize` 取值集合相同但语义不同，关系如下：

- **默认派生：** `AdaptiveLayoutSize` 默认等于 `InputMode`（`Touch`→`touch`，`Pointer`→`pointer`，`Remote`→`remote`），并受 `UiFormFactor` 约束（如 `Tv` 默认 `remote`）。
- **允许发散的典型例子：** 一台带触摸屏的笔记本在大横屏窗口下，`InputMode` 可能是 `Touch`（用户在用手指点），但产品希望以 `pointer` 档位呈现更高密度——此时 `AdaptiveLayoutSize=pointer` 而 `InputMode=Touch`。屏幕层据此既保证点击目标按触摸尺寸、又允许指针级信息密度。
- 因此屏幕层必须分别读取两者：`InputMode` 决定点击目标 / 焦点预留，`AdaptiveLayoutSize` 决定密度 / 导航形态。

Stage 8 实现时可以复用或迁移现有 `WindowSizeClass`、`LayoutProfile`、`InputProfile`，但对业务屏幕暴露的语义应稳定落在上述模型或等价模型上。

### 2.1 CompositionLocal 契约

当前代码已经暴露 `LocalWindowSizeClass`、`LocalLayoutProfile` 与 `LocalInputProfile`。Stage 8 的目标契约如下：

| Local | 来源 | 职责 |
|---|---|---|
| `LocalWindowSizeClass` | 可用宽度断点 | 暴露当前宽度档位，供诊断和少量布局选择使用。 |
| `LocalLayoutProfile` | `WindowSizeClass` 派生 | 保留现有 `SinglePane` / `DualPane` / `Grid` 页面布局语义；不得替代 `OrientationUi` 或 `UiFormFactor`。 |
| `LocalInputMode` | app 入口或 app-shell 注入 | Stage 8 推荐的输入模式命名，语义等价于当前 `LocalInputProfile`；若实现迁移命名，应保留兼容入口或一次性更新所有调用点。 |
| `LocalAdaptiveLayoutSize` | `InputMode`、`UiFormFactor` 与显式策略派生 | 决定 touch / pointer / remote 的信息密度和导航布局档位。 |
| `LocalUiFormFactor` | app 入口注入 | 表达 `Handheld` / `Tablet` / `Desktop` / `Tv` 运行形态，不直接由窗口尺寸推断。 |
| `LocalIsTv` | `LocalUiFormFactor.current == Tv` 派生 | 作为只读便捷入口，不能成为独立状态源；TV 分支必须可从 `UiFormFactor` 追溯。 |
| `LocalOrientationUi` | `WindowSizeClass` 与方向策略派生 | 表达 `PortraitUi` / `LandscapeUi` 导航形态，供 app-shell 选择底部导航或左侧导航。 |

命名迁移原则：

- `InputMode` 是 Stage 8 文档中的稳定语义名；当前 `InputProfile` 可作为兼容名继续存在，直到 P2 实现统一迁移。
- `UiFormFactor` 与 `LocalIsTv` 是新增形态语义，不得用 `WindowSizeClass.Expanded` 或 `LayoutProfile.Grid` 推断 TV。
- feature、video-player-ui 与 app-shell 只能读取 adaptive local，不能直接读取 Android `Context`、desktop window 或 app module 类型来判断形态。

## 3. 选择规则

自适应选择顺序如下：

1. **选导航形态：** 根据可用宽度断点（辅以长宽比例和显示方向）得到 `WindowSizeClass`，映射为 `PortraitUi` 或 `LandscapeUi`。可用宽度小于竖屏断点 → `PortraitUi`；达到或超过 → `LandscapeUi`。
2. **选布局档位（`AdaptiveLayoutSize`）：**
   - `PortraitUi` 内只允许 `touch` / `pointer`，按 `InputMode` 派生（指针类输入 → `pointer`，否则 `touch`）。
   - `LandscapeUi` 内允许 `touch` / `pointer` / `remote`。其中 **`remote` 不由窗口几何触发**，而由 `UiFormFactor=Tv`、`InputMode=Remote` 或显式的十英尺 UI 上下文触发；其余情况按 `InputMode` 在 `touch` / `pointer` 间派生。
3. **选页面 layout：** 屏幕层根据导航形态、布局档位和输入模式选择具体页面 layout。

断点数值与方向阈值属于 `shared/ui/adaptive` 的实现细节，但策略层提出两条硬性要求：

- **迟滞（hysteresis）：** 断点附近必须设迟滞区间或防抖，避免窗口拖到临界值时形态 / 导航位置高频抖动。进入与退出某形态的阈值不应相等。
- **形态切换状态保持：** 竖横形态或档位切换时，不得丢失用户现场——至少保持当前导航栈、列表滚动位置和正在进行的播放；焦点记忆按 §7 处理。

桌面端窗口必须支持自由缩放。桌面最小窗口尺寸锁定为"半屏竖屏手机"这一产品基线，具体平台窗口最小值由桌面入口实现映射；UI 仍只依据当前窗口尺寸和输入策略进入竖屏 / 横屏形态与 `touch` / `pointer` / `remote` 档位，不为桌面单独复制业务页面。

## 4. 导航布局

竖屏形态使用底部导航。底部导航承载高频顶层入口，并保持单手触达和低遮挡优先。竖屏底部导航栏显示服务器、媒体库、缓存（缓存按本节末尾的接入状态处理）。

> **搜索为何不在底部导航：** 底部导航席位有限，优先留给高频的内容型顶层目的地（服务器、媒体库）。搜索通过左上角展开按钮进入的完整侧边栏一跳可达，且各内容页可保留页内搜索入口。该取舍为有意为之；若后续数据表明搜索使用频次显著高于预期，再评估是否纳入底部导航并同步导航地图。

竖屏形态仍在左上角保留展开按钮。该按钮展开后展示横屏形态的完整侧边栏，不因竖屏省略搜索、服务器、媒体库、缓存、设置等全局入口。底部导航只承担竖屏下的高频入口快捷访问，不替代完整侧边栏。

横屏形态使用左侧导航。左侧导航承载当前顶层目的地和全局入口，并为后续 TV 焦点能力预留稳定的可聚焦单元。

当前导航契约仍以 `docs/architecture/01-navigation-map.md` 为准。`ServerManagement`、`Library`、`Search`、`Settings` 是已有顶层目的地；`Details`、`Player`、`Diagnostics` 仍按 push 页面处理。

**缓存入口接入状态（本阶段）：** 缓存在 Stage 8 **尚未接入为正式顶层 route**。在其 route 接入前，缓存入口在底部导航与侧边栏中**只能以占位形式出现，并显式表达"不可用 / 即将上线"状态**（如禁用态加标签），点击不得触发导航，也不得伪装为已完成功能。若 Stage 8 或后续阶段把缓存接入为正式顶层目的地，必须先同步更新导航地图和必要 ADR，再将占位升级为可用入口。

## 5. 横屏侧边栏布局

横屏侧边栏空间足够时，按钮布局按功能分区：

- 顶部固定展开按钮。
- 展开按钮下方放置搜索按钮。
- 服务器、媒体库、缓存按钮放置在侧边栏中部。
- 设置按钮固定在底部。

横屏侧边栏垂直空间不足时，按以下顺序从顶部排布，并启用**中部区域滚动**以保证所有已接入入口可达：

1. 展开。
2. 搜索。
3. 服务器。
4. 媒体库。
5. 缓存（按 §4 占位状态）。
6. 设置。

为保证全局入口不被挤掉：**展开固定在顶部、设置固定在底部**，二者不参与滚动；中部（搜索、服务器、媒体库、缓存）在空间不足时进入可滚动区。也就是说"顶部压缩"指的是中部入口的紧凑加滚动呈现，而非静默丢弃。是否显示文字标签由展开状态和空间决定，但图标、语义和可聚焦单元必须保持稳定。压缩状态下不得静默丢失已接入的导航动作；未接入 route 的缓存入口按 §4 以显式不可用占位呈现。

## 6. 页面布局策略

**导航形态（竖屏 / 横屏）只改变导航栏与侧边栏的位置形态**；对服务器、媒体库等内容页，竖横之间仅有组件尺寸 / 紧凑度差异，不复制页面。

**布局档位则会影响内容页密度，且 `remote` 允许内容页有专用变体：**

- 横屏 `touch`：左侧导航加更宽内容区，但点击目标仍按触摸交互处理，不把页面压成桌面密度。
- 横屏 `pointer`：更高密度的 grid 和更紧凑的设置列表，但业务动作仍必须经过 foundation wrapper。
- 横屏 `remote`：按 TV / 十英尺 UI 处理。它不是"手机 UI 加焦点"，而是需要更少信息密度、更大的媒体卡、更清晰的横向排，以及"一个逻辑操作对应一个可聚焦单元"。首页、媒体浏览和搜索这类页面允许拥有 remote 专用 layout 变体，但**不得复制业务状态管理和数据加载逻辑**——专用的只能是呈现层。

换言之，本节开头"只影响导航 / 侧边栏"的结论适用于 `touch` ↔ `pointer`；`remote` 会进一步改变内容呈现，这是允许且预期的。

## 7. 实现边界

- `shared/ui/adaptive` 负责模型、CompositionLocal、窗口和输入策略、**断点与迟滞判定**以及**形态切换时的状态保持约定**的统一表达。
- `shared/ui/foundation` 负责 Material3 组件封装、clickable/action surface、列表和横排 wrapper。
- `shared/app-shell` 负责根据 adaptive 策略选择底部导航、左侧导航或后续 TV shell。
- feature screen 只读取 adaptive local（`OrientationUi`、`AdaptiveLayoutSize`、`InputMode` 等）并选择 layout，不直接读取平台 API。
- TV 焦点视觉、初始焦点、焦点记忆、`focusGroup`、DPAD 特殊按键和复杂页面的 focus-as-state 兜底留给 TV 深化阶段。

## 8. 验证要求

Stage 8 实现时至少验证以下场景：

- 窄宽窗口触发竖屏形态，宽窗口（含足够宽的物理竖向窗口）触发横屏形态；手机、平板、桌面只作为测试样例，不作为判定条件。
- 断点附近反复缩放窗口时，形态 / 导航位置不出现高频抖动（迟滞生效）。
- 竖横形态或档位切换后，导航栈、列表滚动位置和正在进行的播放得到保持。
- 竖屏形态触发底部导航，底部导航显示服务器、媒体库，以及处于**显式不可用占位状态**的缓存。
- 竖屏左上角展开按钮能打开完整侧边栏，完整侧边栏不缺少横屏形态的全局入口。
- 横屏宽度触发左侧侧边栏；侧边栏空间足够时符合上中下分区，空间不足时中部入口进入紧凑加滚动且无入口被静默丢弃。
- 布局档位选择正确：`remote` 仅在 `UiFormFactor=Tv` / `InputMode=Remote` / 十英尺上下文下出现，不被窗口几何误触发；`InputMode` 与 `AdaptiveLayoutSize` 可发散的场景（如触屏笔记本大窗口）下，点击目标与信息密度分别正确。
- 桌面窗口自由缩放时，UI 能在竖屏 / 横屏形态与 `touch` / `pointer` / `remote` 档位之间正确切换。
- 诊断页面内容能展示当前导航形态、布局档位、输入模式、运行形态以及当前 `WindowSizeClass`，便于人工确认自适应判定。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-14 | v1.0 | 新增自适应 UI 策略文档 | 明确 Stage 8 采用的竖屏 UI / 横屏 UI、touch / pointer / remote、导航位置、桌面缩放和横屏侧边栏规则 |
| 2026-06-15 | v1.1 | 澄清形态判定主线（可用宽度断点）、统一缓存入口占位状态、补全档位选择规则与 `InputMode`/`AdaptiveLayoutSize` 关系、增加断点迟滞与形态切换状态保持、收紧页面布局策略表述 | 修复命名歧义与内部矛盾，使策略可直接据以实现；不改变既有架构与契约 |
| 2026-06-15 | v1.2 | 补齐 Stage 8 P0 CompositionLocal 目标契约，并将窗口宽度模型命名校准为当前代码已有的 `WindowSizeClass` | P0 需要明确 `LayoutProfile`、`InputMode`、`UiFormFactor`、`LocalIsTv` 与现有 adaptive 模型的迁移关系 |
