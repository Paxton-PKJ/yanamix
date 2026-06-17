# Stage 8 Desktop Embedded Title Bar Report

## Background

用户要求调研 `D:\code\animeko-5.3.1` Windows 端隐藏系统原生标题栏并将控制组件嵌入应用 UI 的做法，并应用到 Yanamix 当前 `new-ui` 分支。

## Animeko Findings

- `app/desktop/src/main/kotlin/window/WindowFrame.kt` 按平台分派窗口框架；Windows 走 `WindowsWindowFrame`。
- `WindowsWindowFrame.kt` 在 Compose 层绘制 caption button row，并通过 title bar / caption button insets 把应用内容与标题栏区域协调起来。
- `WindowsWindowProc.kt` 与 `WindowsWindowUtils.kt` 通过 DWM、`WM_NCCALCSIZE`、`WM_NCHITTEST`、窗口样式和 SkiaLayer hit-test 保留原生窗口拖拽、边缘 resize、caption button hit-test 和系统菜单等行为。
- Animeko 的核心设计是“内容延伸到标题栏区域 + Compose 绘制窗口控制 + Windows hit-test 还给系统处理窗口行为”。本次没有复制 Animeko 的 AGPL 代码。

## Yanamix Decision

Yanamix 当前目标是先完成 Windows desktop 应用内窗口控制，不引入完整 Win32/JNA 窗口过程接管。因此本次采用 Compose Desktop 原生能力，并按用户反馈移除顶部整条类标题栏：

- `Window(undecorated = true)` 隐藏系统原生标题栏。
- `app/desktop` 内在右上角叠加最小化、最大化 / 还原、关闭按钮，按钮使用 Windows 系统图标字体字形与 caption hover 行为，不再复用 Yanamix / Material 图标按钮外观。
- `app/desktop` 内在顶部叠加透明拖拽区，通过 Compose pointer drag 移动 AWT 窗口；当前 Compose Desktop 版本未提供可用的 `WindowDraggableArea` API。拖拽位置按按下时的鼠标屏幕坐标与窗口坐标计算，避免窗口移动后 Compose 局部坐标变化导致抽动和跟随偏差。
- `shared/app-shell` 只暴露可选 `windowOverlay` 覆盖层槽位，不再为标题栏预留高度，feature 不接触 desktop window API。
- 侧边栏与页面内容从 y=0 开始铺满窗口；desktop 横向侧栏布局保留 `Scaffold` 容器背景，但不再向 `Scaffold` 传入 `TopAppBar`，push 页返回入口移入侧栏自身。

## Changed Files

- `app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- `app/desktop/build.gradle.kts`
- `shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- `shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- `docs/stages/stage-8-ui-navigation-plan.md`

## Verification

- `.\gradlew.bat :app:desktop:compileKotlin` passed with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- `.\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests` passed with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- After adding the transparent drag area, `.\gradlew.bat :app:desktop:compileKotlin` passed again with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- After switching drag movement from local pointer deltas to absolute screen-position deltas, `.\gradlew.bat :app:desktop:compileKotlin` passed again with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- Gradle reported the existing Skiko dependency version compatibility warning from Coil / Compose desktop classpaths; it did not fail the build.

## Risks

- 当前实现不接管 Win32 `WM_NCHITTEST`，因此没有复制 Animeko 的原生边缘 resize、系统菜单和 DWM caption 颜色同步能力。
- 移除顶部拖拽条后，当前窗口拖拽能力不再由一条可见标题栏承担；如后续需要“无可见标题栏但仍有原生拖拽 / resize / 系统菜单”，应单独评估 Windows native hit-test 接管。
- 若后续需要更接近 Windows 原生窗口行为，应单独评估是否引入 JNA / Win32 窗口过程接管，并按 Stage Plan 变更规则记录 ADR 或变更提案。

## Guardrail Audit

本次未新增固定超时、长度上限、条数上限、重试上限、截断逻辑、静默降级或隐藏回退逻辑。

---

## Update 2026-06-16：保留系统窗口框架 + JNA 窗口过程接管（v1.24，见 ADR-0020）

### Background

上文（initial）方案采用 `undecorated = true` + Compose 透明拖拽，Risks 中已记录其丢失系统窗口动画、阴影、Aero Snap、原生缩放与系统菜单，并把“引入 JNA / Win32 窗口过程接管”列为后续单独评估项。用户要求参考 Animeko 的 customize-but-keep-system-frame 方法落地，并选择“完整原生 + 几何命中”实现范围。

### Decision

- desktop 入口改回标准（非 undecorated）窗口，保留 `WS_CAPTION | WS_THICKFRAME`，由 DWM 继续提供系统窗口动画、Aero Snap、阴影与原生边缘缩放。
- 通过 JNA `SetWindowLongPtr(GWL_WNDPROC)` 接管窗口过程：
  - `WM_NCCALCSIZE` 返回 0 隐藏标题栏（最大化时按 `SM_CXFRAME + SM_CXPADDEDBORDER` 内缩）。
  - `WM_NCHITTEST` 按几何返回缩放边框 / 标题区命中码（DPI 感知）。
  - `DwmExtendFrameIntoClientArea(-1,-1,-1,-1)` 恢复阴影，`SetWindowPos(SWP_FRAMECHANGED)` 使框架立即生效。
- 子渲染窗口装命中测试窗口过程：客户区 HTCLIENT 交给 Compose，标题区 / 缩放边框 HTTRANSPARENT 透传回父窗口；子窗口用纯 Win32 `EnumChildWindows` 定位（不依赖 Skiko API），无子窗口时父过程独立工作。
- 几何命中：控制按钮 Compose `boundsInWindow` 上报为客户区保持可点击；左上角导航控件按竖屏（约 56dp）/ 横屏（220dp）固定让位。
- 未复制 Animeko 的 AGPL 代码；为原创实现。未引入 Animeko 的 Compose 内部反射命中（避免对 Compose 1.11 内部实现的版本敏感依赖）。

### Changed Files

- `gradle/libs.versions.toml`（新增 `jna-platform`）
- `app/desktop/build.gradle.kts`（依赖 `jna` + `jna-platform`）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`（标准窗口 + 安装窗口过程 + 控制按钮上报 bounds）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsNativeApi.kt`（新增：ExtendedUser32 / Dwmapi / Win32 常量）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsCaptionHitState.kt`（新增：命中结果枚举 + 标题几何状态）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`（新增：父 / 子窗口过程安装、卸载、命中计算）
- `docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`（新增）
- `docs/stages/stage-8-ui-navigation-plan.md`（P3 任务说明 + v1.24 执行留痕 + Revision History）

### Verification

- `.\gradlew.bat :app:desktop:compileKotlin` 通过（Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`，`BUILD SUCCESSFUL in 48s`）。
- JNA platform 关键 API 签名已对 jna-platform 实物核对：`SetWindowLongPtr(HWND,int,Pointer):Pointer`、`CallWindowProc(Pointer,...)`、`GetWindowPlacement(...):BOOL`、`EnumChildWindows`、`GetClientRect`、`SetWindowPos`、`WinUser.WindowProc` / `WNDENUMPROC` 签名、`WINDOWPLACEMENT.showCmd`、`RECT` / `POINT` 字段与构造器；`ScreenToClient` / `GetDpiForWindow` / `GetSystemMetricsForDpi` 不在基础 `User32` 中，已在 `ExtendedUser32` 声明。
- **运行期窗口行为未在本环境验证**：本次实现环境无 GUI，只能编译、不能观察窗口。需在 Windows 11 实跑确认下列清单。

### Runtime Validation Checklist（需在 Windows 实跑）

- 标题栏隐藏，内容铺满窗口，顶部 1px 边框线 / 阴影正常。
- 最小化 / 最大化 / 还原有系统动画；拖到屏幕边缘触发 Aero Snap；双击标题区最大化 / 还原。
- 窗口四边 / 四角可原生缩放（非最大化时）。
- 标题区空白可拖拽移动窗口；右上角控制按钮可点击且 hover 反馈正常。
- 左上角导航控件（竖屏浮层按钮 / 横屏侧栏顶部展开 / 返回控件）不被拖拽区吞没、可点击。
- 高 DPI（如 150%）下拖拽区与按钮命中对齐正确。
- 标题区右键弹出系统菜单（保留 `WS_SYSMENU`）。

### Risks / Follow-ups

- 标题可拖拽区让位区与 `YanamixNavigationScaffold` 控件尺寸存在文档化耦合，导航控件尺寸变化需同步 `app/desktop` 让位常量。
- 未实现 Win11 最大化按钮悬停 snap 布局浮层（控制按钮判为 HTCLIENT 以保证点击稳健）；如需可作为后续 follow-up（需 HTMAXBUTTON + 非客户区消息转发）。
- 未做 Windows 10 (<22000) 背景擦除 workaround 与 DWM 标题栏配色同步；目标为 Windows 11。
- 高 DPI 下 `boundsInWindow`（物理像素）与 `ScreenToClient`（物理像素）一致性为本方案前提，需实测确认。

### Guardrail Audit（本次）

- 未新增固定超时、长度上限、条数上限、重试上限、截断逻辑。
- 唯一“回退”为窗口过程安装失败时回退系统标准标题栏：已显式 `System.err` 打印错误与堆栈，窗口仍可见可用，属可观测行为，非静默吞异常或伪造成功。
- 最大化时按 `SM_CXFRAME + SM_CXPADDEDBORDER` 内缩客户区，是 Windows 最大化窗口客观存在的边框外扩约束（否则内容被裁出屏幕），非无依据硬编码。

---

## Update 2026-06-17：修复 v1.24 运行期窗口控制问题（stage plan v1.25）

### Background

v1.24 的 JNA 窗口过程接管仅在实现环境编译验证，未做 Windows 实跑。用户在 Windows 实跑后反馈四类问题：

1. 窗口拖拽区不可用（标题区空白无法拖动窗口）。
2. 鼠标边缘拖动缩放不可用。
3. 窗口控制组件只有关闭按钮有红色悬停高亮，最小化 / 最大化（还原）无悬停反馈。
4. 两种 UI（横屏侧栏 / 竖屏底部导航）内容与右上角窗口控制组件重合。
5. 竖屏侧边栏展开时未让出底部导航栏、缺少非侧边栏区域遮罩。

### Root Cause

- 拖拽 / 缩放失效（点 1、2）：v1.24 在 `WindowsCustomTitleBar.init` 一次性 `findRenderChild` 并安装子窗口命中过程。Compose / Skiko 在 Windows 上用一个填满客户区的重量级子窗口承载渲染并接收鼠标，该子窗口可能在窗口首帧之后才创建。安装时机早于子窗口创建时 `findRenderChild` 找不到目标，子窗口以默认过程把标题区 / 缩放边框命中返回 `HTCLIENT` 独吞鼠标，父窗口过程的 `WM_NCHITTEST`（HTCAPTION / 缩放边框命中）从未被触发，标题拖拽与原生边缘缩放全部失效。父窗口 `WM_NCCALCSIZE` 仍生效（标题栏已隐藏），故现象为“标题栏隐藏、控制按钮可见，但拖拽 / 缩放不可用”。

### Decision / Fix

- 点 1、2：`WindowsCustomTitleBar` 新增 `ensureChildProc()`，把子窗口命中过程改为延迟安装，在 `init` 与父窗口稳定收到的 `WM_WINDOWPOSCHANGED`（新增 `Win32.WM_WINDOWPOSCHANGED = 0x0047`）中重复尝试，直到成功安装一次为止；单一渲染窗口（无子窗口）时父窗口过程独立工作不受影响。该“重复尝试”有明确根因（子窗口延迟创建）、幂等、只安装一次，非无依据重试上限。
- 点 3：`DesktopCaptionButton` 的最小化 / 最大化悬停背景改用 `MaterialTheme.colorScheme.onSurface` 半透明叠加（`alpha = 0.12f`，跟随主题反色），移除原 `Color(0x1A000000)` 固定 10% 黑；关闭按钮保留红色悬停。
- 点 4：新增 `YanamixApp.windowContentTopPadding`（`Dp`）→ `AppShell` → `YanamixNavigationScaffold.contentTopInset` 注入链。desktop 入口传入 `DesktopCaptionButtonHeight`（32dp）。横屏侧栏内容 padding（`PaddingValues(start = overlap, top = contentTopInset)`）与竖屏内容 padding（无浮层导航按钮时追加 `contentTopInset`）均为右上角窗口控制组件让出顶部安全区；竖屏存在浮层导航按钮时已有更大顶部预留，无需叠加。
- 点 5：`YanamixNavigationScaffold` 竖屏 `Bottom` 布局中，展开侧边栏与遮罩按 `padding.calculateBottomPadding()`（底部导航栏高度）收底，停在底部导航栏上方；非侧边栏覆盖区域加浅灰色遮罩 `PortraitNavigationScrimColor = Color.Black.copy(alpha = 0.2f)`，遮罩沿用 pointer input 点击收起，不显示焦点高亮 / ripple / 点击动画。

### Changed Files

- `app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`（悬停色主题化、移除固定悬停常量、注入 `windowContentTopPadding`）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`（`ensureChildProc()` 延迟安装、`WM_WINDOWPOSCHANGED` 补装）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsNativeApi.kt`（新增 `WM_WINDOWPOSCHANGED`）
- `shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`（`windowContentTopPadding` 透传）
- `shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`（`contentTopInset`、竖屏侧边栏让位底部导航 + 浅灰遮罩）
- `docs/stages/stage-8-ui-navigation-plan.md`（P3 任务说明 + v1.25 执行留痕 + Revision History）

### Verification

- `.\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`（Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`）。
- **运行期窗口行为需在 Windows 实跑确认**（本环境只能编译）：标题区空白可拖拽移动窗口；非最大化时四边 / 四角可原生缩放；最小化 / 最大化按钮悬停灰色高亮、关闭红色高亮；横屏 / 竖屏内容不与右上角控制组件重合；竖屏侧边栏展开停在底部导航栏上方、非侧边栏区域浅灰遮罩、点击 / 左滑收起。

### Risks / Follow-ups

- 点 1、2 的修复基于“Compose / Skiko 渲染子窗口在首帧后创建、且 `WM_WINDOWPOSCHANGED` 期间已就绪”的推断根因；若 Windows 实跑仍不可用，需进一步排查子窗口标识（`findRenderChild` 取最大客户区子窗口）或 `SetWindowLongPtr` 子类化是否被 Skiko 覆盖。
- 内容顶部 inset 与窗口控制按钮高度（`DesktopCaptionButtonHeight`）耦合；按钮高度调整需同步预期内容让位效果。

### Guardrail Audit（本次）

- 未新增固定超时、长度上限、条数上限、截断逻辑、静默降级或隐藏回退。
- 子窗口命中过程“重复安装直到成功一次”为幂等一次性安装，根因明确（子窗口延迟创建），非无依据重试上限。

---

## Update 2026-06-17（round 2）：控制按钮不可点击 + 竖屏侧边栏覆盖底部导航（stage plan v1.26）

### Background

v1.25 修复后用户继续反馈：(1) 窗口控制按钮在横屏 / 竖屏均不可点击；(2) 竖屏侧边栏展开应覆盖底部导航栏（侧边栏高度覆盖整个应用纵轴），推翻 v1.25“停在底部导航栏上方”的理解。

### Root Cause

- 点 1：v1.25 把渲染子窗口命中过程可靠安装后，子窗口开始把标题区 / 缩放边框命中透传回父窗口，窗口控制按钮能否点击改为依赖窗口过程把按钮区域判为客户区。`computeHitResult` 用 `ScreenToClient` 得到客户区**物理**像素坐标，却直接与 Compose `boundsInWindow` 上报的按钮几何比较；高 DPI 缩放下二者不在同一坐标空间（ADR-0020 已把“二者是否同为物理像素”列为未实测假设），按钮被误判为标题区（`HTCAPTION`）透传给系统变成拖拽，无法点击。
- 点 2：v1.25 把展开侧边栏与遮罩放在 `Scaffold` 内容槽内并按底部导航高度收底；Material3 `Scaffold` 的 `bottomBar` 绘制在内容之上，因此侧边栏无法覆盖底部导航栏，且与用户实际期望（覆盖整个纵轴）相反。

### Fix

- 点 1：desktop 覆盖层根 `Box` 经 `onGloballyPositioned` 上报 Compose 覆盖层尺寸到 `WindowsCaptionHitState.sceneWidthPx/sceneHeightPx`；`computeHitResult` 对标题 / 按钮命中按 `物理客户区尺寸 / Compose 覆盖层尺寸` 实测比例把物理坐标换算回 Compose 像素再与 `captionHeightPx` / `leftInsetPx` / `buttonRects` 比较；缩放边框命中仍用物理坐标与系统度量。尺寸未上报（为 0）时按 1:1 处理（等价无缩放），为明确定义行为。该实测比例方案无需假设 Compose 与 Win32 坐标是否同为物理像素，自动适配任意 DPI 缩放。
- 点 2：`YanamixNavigationScaffold` 竖屏 `Bottom` 布局改为 `Box { Scaffold{...}; 遮罩; 侧边栏 }` 结构，把展开侧边栏与遮罩移到 `Scaffold` 之上整窗渲染，铺满整个纵轴、覆盖底部导航栏；移除 v1.25 的底部导航让位 inset。遮罩浅灰、无 ripple 点击 / 拖动收起保持不变。

### Changed Files

- `app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`（覆盖层上报 Compose 根尺寸）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsCaptionHitState.kt`（新增 `sceneWidthPx` / `sceneHeightPx`）
- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`（命中坐标按实测比例换算到 Compose 空间）
- `shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`（竖屏侧边栏与遮罩整窗覆盖底部导航栏）
- `docs/stages/stage-8-ui-navigation-plan.md`、`docs/architecture/03-adaptive-ui.md`（v1.26 / v1.16 记录）

### Verification

- `.\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests :app:desktop:compileKotlin`（Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`）。
- **运行期需在 Windows 实跑确认**：横屏 / 竖屏（含 125% / 150% 高 DPI）下控制按钮可点击且 hover 正常、标题区可拖拽、边缘可缩放；竖屏侧边栏展开覆盖底部导航栏、非侧边栏区域浅灰遮罩、点击 / 左滑收起。

### Risks / Follow-ups

- 实测比例换算依赖 Compose 覆盖层根尺寸已上报；首帧上报前的极早期命中按 1:1 处理（高 DPI 下可能短暂偏差），覆盖层布局完成后即恢复准确。
- 若 Windows 实跑控制按钮仍不可点击，需进一步确认覆盖层根尺寸是否等于物理客户区映射，以及 `ScreenToClient` 是否在子窗口命中链路中以父窗口为基准（当前统一以 `parentHandle` 换算）。

### Guardrail Audit（本次）

- 未新增固定超时、长度上限、条数上限、重试上限、截断逻辑、静默降级或隐藏回退。
- 坐标换算在尺寸未上报时按 1:1 处理为明确定义、可观测行为，非伪造成功或静默兜底。

---

## Update 2026-06-17（round 3）：控制按钮命中坐标系原点错位（stage plan v1.27）

### Background

v1.26（实测比例换算）后用户仍反馈：窗口控制按钮无法点击、也无法触发悬停高亮，横屏 / 竖屏均如此，并提示排查是否被透明组件覆盖等渲染层级问题。

### Investigation

- 渲染层级排查：app-shell 中 `windowOverlay` 在 `YanamixNavigationScaffold` 之后调用，处于最上层；`DesktopWindowOverlay` 内仅三个控制按钮（`clickable`）注册指针输入，其余 `fillMaxSize` 空白区域无指针修饰、不消费事件，不会遮挡。确认 **Compose 侧不存在覆盖按钮的透明组件**。
- 关键现象：悬停与点击**同时**失效。悬停是纯 Compose 指针事件；若按钮像素被系统判为非客户区（标题区），系统只发 `WM_NCMOUSEMOVE`，Compose 收不到 `WM_MOUSEMOVE`，于是 hover 与 click 一起失效。指向“按钮像素被命中测试判为标题区”。

### Root Cause

`computeHitResult` 被父窗口过程（`FrameWindowProc`）与子渲染窗口过程（`HitTestWindowProc`）共用，却始终用 `ScreenToClient(parentHandle)` 换算命中点。而 Compose `boundsInWindow`（按钮矩形）与覆盖层尺寸都相对**渲染根窗口（Skiko 子渲染窗口）客户区原点**上报。当子渲染窗口相对父窗口客户区存在偏移（AWT 在 `WM_NCCALCSIZE` 接管后内容面板仍可能内缩 / 下移）时，按钮矩形（子窗口原点）与命中点（父窗口原点）整体错位，按钮落入标题区判定 → 既不可点击也无悬停。v1.26 的实测比例只修了**尺度**，没修**原点**。

### Fix

`computeHitResult(lParam, target: HWND)` 改为按**实际接收 `WM_NCHITTEST` 的窗口**换算：父窗口过程传父窗口、子渲染窗口过程传子窗口（各自回调的 `hwnd`），`ScreenToClient(target)` 与 `GetClientRect(target)` 都用该窗口，使命中点与 `boundsInWindow` 共享原点；缩放边框按该窗口客户区尺寸判定；DPI 实测比例换算保留。`clientSize(handle)` / `hitResizeBorder(x, y, size)` 相应参数化。

### Changed Files

- `app/desktop/src/main/kotlin/me/paxton/yanamix/window/WindowsWindowProcedure.kt`（命中坐标按接收消息窗口换算原点；`computeHitResult` / `clientSize` / `hitResizeBorder` 参数化；父 / 子过程各传自身 `hwnd`）
- `docs/stages/stage-8-ui-navigation-plan.md`（v1.27 记录）

### Verification

- `.\gradlew.bat :app:desktop:compileKotlin :shared:ui:foundation:allTests :shared:app-shell:allTests`（Windows JBR）。
- **运行期需在 Windows 实跑确认**：横屏 / 竖屏（含 125% / 150% 高 DPI）控制按钮可点击且悬停高亮正常、标题区可拖拽、边缘可缩放。

### Risks / Follow-ups

- 若实跑仍异常，下一步在窗口过程内分别打印父 / 子窗口 `GetClientRect`、命中点换算前后坐标与 `boundsInWindow` 上报值，定位是否仍有未知偏移或子窗口识别错误（`findRenderChild` 取最大客户区子窗口）。

### Guardrail Audit（本次）

- 未新增固定超时、长度上限、条数上限、重试上限、截断逻辑、静默降级或隐藏回退；改动仅修正坐标系原点。

---

## Update 2026-06-17（round 4）：按钮 bounds 未可靠发布到 Win32 命中状态（stage plan v1.28）

### Background

v1.27 后用户继续实测反馈：窗口控制按钮仍无法点击、悬停仍没有高亮。当前 Git 改动已经确认 `windowOverlay` 位于最上层，且窗口过程坐标换算已按接收消息窗口处理；因此继续观察 Compose 覆盖层到 Win32 命中状态的数据发布链路。

### Root Cause

`DesktopWindowOverlay` 原先使用 `mutableStateMapOf` 收集三个窗口控制按钮的 `boundsInWindow()`，再通过：

```kotlin
SideEffect { hitState.buttonRects = buttonRects.values.toList() }
```

发布到 `WindowsCaptionHitState`。但按钮 bounds 是由 `onGloballyPositioned` 在布局阶段写入 map 的，`SideEffect` 只在 composition 成功后运行；map 的写入并不保证触发这个 `SideEffect` 再次执行。若初次 SideEffect 发生在按钮 bounds 写入前，`hitState.buttonRects` 会持续为空。

按钮矩形为空时，窗口过程无法把右上角按钮区域判为 `HTCLIENT`，顶部控制按钮像素继续落入 `HTCAPTION` 标题区；系统只发送非客户区鼠标消息，Compose 收不到 `WM_MOUSEMOVE` / click，因此 hover 与 click 同时失效。

### Fix

- `buttonRects` 改为普通 `mutableMapOf`，避免把它当作需要驱动 Compose 重组的 UI state。
- 每个按钮的 `onBoundsChanged` 收到新矩形后立即更新本地 map，并同步写入 `hitState.buttonRects`。
- 保留 `captionHeightPx`、`leftInsetPx`、`sceneWidthPx` / `sceneHeightPx` 的现有发布方式；本轮只修复按钮矩形发布时机。

### Changed Files

- `app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`（按钮 bounds 直接发布到 `WindowsCaptionHitState`）
- `docs/stages/stage-8-ui-navigation-plan.md`（v1.28 记录）
- `docs/fix-reports/stage-8-desktop-embedded-titlebar.md`（本记录）

### Verification

- `.\gradlew.bat :app:desktop:compileKotlin :shared:ui:foundation:allTests :shared:app-shell:allTests`（Windows JBR）。
- **运行期需在 Windows 实跑确认**：横屏 / 竖屏控制按钮可点击且悬停高亮正常；标题区拖拽、边缘缩放继续可用。

### Risks / Follow-ups

- 若实跑仍异常，下一步应在窗口过程内临时输出 `hitState.buttonRects`、`captionHeightPx`、换算后的 `composeX/composeY` 与命中结果，确认是数据发布为空、坐标仍偏移，还是实际子渲染窗口未被正确子类化。

### Guardrail Audit（本次）

- 未新增固定超时、长度上限、条数上限、重试上限、截断逻辑、静默降级或隐藏回退；改动仅修正按钮几何数据发布时机。
