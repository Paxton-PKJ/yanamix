# ADR 0020: Stage 8 Windows 自定义标题栏（保留系统窗口框架 + JNA 窗口过程接管）

- 状态: 已接受
- 日期: 2026-06-16
- 相关: `docs/stages/stage-8-ui-navigation-plan.md`（5.4 P3）、`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`、`docs/architecture/03-adaptive-ui.md`

## 背景

Stage 8 P3 早期实现把 desktop 窗口改为 `Window(undecorated = true)`，再用 Compose 自绘最小化/最大化/关闭按钮与透明拖拽区（`MouseInfo` + `window.setLocation`）。该方案在 `docs/fix-reports/stage-8-desktop-embedded-titlebar.md` 的 Risks 中已记录其缺陷：去掉系统窗口框架后**丢失系统级窗口动画**（最小化/最大化/还原过渡、Aero Snap、贴靠布局）、窗口阴影、以及原生边缘缩放与系统菜单，并明确把“无可见标题栏但保留原生拖拽/缩放/系统菜单/动画”列为需要单独评估的后续项（引入 JNA / Win32 窗口过程接管，并按 Stage Plan 变更规则记录 ADR）。

用户要求参考 Animeko（Compose Multiplatform 桌面应用）“隐藏标题栏 + 应用内窗口控制 + 保留系统窗口动画”的实现方法，在本项目落地。Animeko 的核心是 **customize-but-keep-system-frame**：不使用无边框窗口，保留标准窗口样式（`WS_CAPTION | WS_THICKFRAME`），让 DWM 继续负责动画/阴影/Snap，再通过自定义 `WindowProc` 在消息层把标题栏“画没”并把命中交回系统。

约束与现状：

- 本项目 Compose Multiplatform 1.11.0、Skiko 0.144.6。Animeko 的完整方案含一段基于 Compose 内部 API 的反射命中测试（源码标注“for compose 1.8”），用于让“标题栏空白处可拖拽、任意控件可点击”共存；该反射对 Compose 版本敏感。
- 本项目 `shared/platform/desktop` 已用 JNA（`net.java.dev.jna:jna` 5.15.0）调用 Win32（Windows Credential Manager），具备 JNA 范式与依赖基础。
- 不复制 Animeko 的 AGPL 代码；仅参考其公开记录的 Win32 调用思路，自行实现。

## 决策

按用户选择的“完整原生 + 几何命中”方案实现。平台窗口职责限定在 `app/desktop`（桌面入口的窗口创建/初始化、JNA / Win32 窗口过程接管、窗口状态回调适配）；可视窗口控制 UI 属于 shared 层，由 app-shell 既有 `windowOverlay` 槽位组合 `shared/ui/foundation` 组件实现。`app/desktop` 不保留非必要 Compose 视觉实现，不把 desktop window API 泄漏到 feature。

窗口框架与窗口过程：

- desktop 入口改回**标准（非 undecorated）窗口**，保留 `WS_CAPTION | WS_THICKFRAME`，使 DWM 继续提供最小化/最大化/还原动画、Aero Snap、贴靠布局、阴影与原生边缘缩放。
- 通过 JNA `SetWindowLongPtr(GWL_WNDPROC)` 为父窗口安装自定义 `WindowProc`：
  - `WM_NCCALCSIZE`（wParam≠0）返回 0：客户区铺满整窗，系统标题栏与边框不再绘制，标题栏视觉消失；最大化时按 `SM_CXFRAME + SM_CXPADDEDBORDER` 内缩，避免内容被裁出屏幕。
  - `WM_NCHITTEST`：按几何把窗口边缘判为 `HTLEFT/HTTOP/...` 缩放边框（DPI 感知）、顶部空白判为 `HTCAPTION` 标题区，交回系统处理缩放/拖拽/Aero Snap/双击最大化。
  - 安装后调用 `DwmExtendFrameIntoClientArea(margins = -1,-1,-1,-1)` 恢复系统阴影，并 `SetWindowPos(SWP_FRAMECHANGED)` 使新框架立即生效。
- Compose 内容由填满客户区的重量级子渲染窗口承载并接收鼠标，故给该子窗口安装只做命中测试的 `WindowProc`：客户区返回 `HTCLIENT` 交给 Compose；标题区/缩放边框返回 `HTTRANSPARENT` 透传回父窗口由系统接管。子窗口用纯 Win32 `EnumChildWindows` 取客户区面积最大者定位，**不依赖 Skiko `SkiaLayer` 具体 API**；若渲染模型为单一窗口（无子窗口），父窗口过程独立工作。

命中策略（几何命中，不读取 Compose 内部命中信息）：

- 标题可拖拽区 = 顶部固定高度（对齐控制按钮行高）、且水平位于左侧让位区右侧、且不落在窗口控制按钮矩形内的区域。
- 窗口控制按钮（最小化/最大化/还原/关闭）的可视实现由 `shared/ui/foundation` 的窗口控制组件承载，并经 `shared/app-shell` 的 desktop window chrome overlay 放入 `windowOverlay` 右上角；组件通过 `onGloballyPositioned { boundsInWindow() }` 上报矩形，`app/desktop` 只负责把这些矩形映射到 `WindowsCaptionHitState`，使按钮区域判为客户区、保持可点击（点击回调适配到 `WindowState`，触发原生最小化/最大化动画）。
- 左上角导航控件通过**固定让位区**避让：竖屏让位浮层导航按钮宽度（约 56dp），横屏让位左侧栏展开宽度（220dp，覆盖侧栏顶部整宽展开/收起控件）。让位区取值在 `shared/app-shell` 用注释/命名标注其对应的 `YanamixNavigationScaffold` 控件尺寸来源，`app/desktop` 只消费换算后的命中几何。

依赖：

- version catalog 新增 `jna-platform`（与 `jna` 同版本 5.15.0），`app/desktop` 依赖 `jna` 与 `jna-platform`，用于 `com.sun.jna.platform.win32` 的 `User32` / `WinUser` / `WinDef` 绑定；项目自有 `ExtendedUser32` 仅补充 `GetDpiForWindow`、`GetSystemMetricsForDpi`、`ScreenToClient` 等 platform 未导出的函数，并自定义 `Dwmapi`。窗口控制的 Material / hover / glyph 视觉依赖由 shared UI 模块承载，`app/desktop` 不再直接依赖 Compose Material3 / foundation 视觉组件。

不纳入本次范围（明确取舍）：

- 不引入 Animeko 基于 Compose 内部 API 的反射命中测试；改用几何命中，避免对 Compose 1.11 内部实现的版本敏感依赖。
- 不实现 Windows 11 最大化按钮悬停 snap 布局浮层（需把按钮判为 `HTMAXBUTTON` 并转发非客户区消息到 Compose，转发链路脆弱）；控制按钮统一判为 `HTCLIENT`，点击稳健。拖拽触发的 Aero Snap 不受影响。
- 不接管系统菜单代码：保留 `WS_SYSMENU`，标题区右键由系统默认在 `HTCAPTION` 上弹出系统菜单。
- 不实现 Windows 10 (<22000) 背景擦除 workaround 与 DWM 标题栏配色同步；目标为 Windows 11。

## 后果

正面:

- 恢复系统级窗口动画（最小化/最大化/还原过渡、Aero Snap、贴靠）、窗口阴影与原生边缘/边角缩放，同时保持标题栏隐藏与应用内自绘窗口控制。
- 命中判定只用公开 Win32 + Compose `boundsInWindow`，不依赖 Compose/Skiko 内部 API，跨 Compose 小版本更稳健。
- 平台边界更清晰：`app/desktop` 只保留窗口创建、JNA / Win32 接管、窗口状态回调与命中状态适配；可视窗口 chrome 在 `shared/app-shell` 与 `shared/ui/foundation` 内实现；feature 不接触 desktop window API。

成本 / 取舍:

- 标题可拖拽区为左上角导航控件“固定让位”，与 `YanamixNavigationScaffold` 控件尺寸存在文档化耦合；导航控件尺寸变化时需同步该让位区常量。
- 标题可拖拽区（顶部固定高度、让位区右侧）内的 Compose 内容不可点击（被系统判为标题拖拽），与标准标题栏行为一致；页面已有顶部安全留白，影响有限。
- 缺少 Windows 11 最大化按钮悬停 snap 浮层与右键自定义系统菜单接管（系统默认菜单仍可用）；如需可作为后续 follow-up。
- 新增 `jna-platform` 依赖（与既有 `jna` 同版本）。
- 高 DPI 下拖拽区/按钮命中依赖 `boundsInWindow` 物理像素与 `ScreenToClient` 物理像素一致的假设，需在真实多 DPI 环境验证。

## 验证

- `:app:desktop:compileKotlin` 通过（Windows JBR）：新增 JNA 窗口过程接管代码与 main.kt 改写可编译。
- 运行期验证需在 Windows 实跑（本次实现环境无 GUI，无法观察窗口行为），重点确认：标题栏隐藏、最小化/最大化/还原动画、Aero Snap、阴影、边缘缩放、标题区拖拽、控制按钮可点击、左上角导航控件不被拖拽区吞没、高 DPI 下命中对齐。

## 后续修订

- 2026-06-17（stage plan v1.25）：Windows 实跑发现标题区拖拽与原生边缘缩放不可用。根因为渲染子窗口在窗口首帧之后才创建，初始一次性 `findRenderChild` 找不到目标，子窗口以默认过程把命中返回 `HTCLIENT` 独吞鼠标。修复保持本 ADR 的窗口框架与命中策略决策不变，仅把子窗口命中过程改为延迟安装（`ensureChildProc()` 在 `init` 与父窗口 `WM_WINDOWPOSCHANGED` 中重复尝试，直到成功安装一次）。详见 `docs/fix-reports/stage-8-desktop-embedded-titlebar.md` 的 2026-06-17 更新。
- 2026-06-17（stage plan v1.38，见 ADR-0022）：横屏页面返回入口移出左侧栏、改为内容区左上角浮层。本 ADR 决策中“横屏让位区覆盖侧栏顶部整宽展开 / **返回**控件”一句中的“返回”已不再适用：侧栏顶部现仅保留整宽**展开 / 收起**控件，`LandscapeNavReservedWidth = 220dp` 让位区因该控件仍然有效、数值不变。新的横屏返回浮层锚定在 `contentTopInset`（标题栏高度）之下、落在标题拖拽带以外，位于让位区右侧的内容区内，无需额外让位。`app/desktop/main.kt` 让位区注释已同步更新。
- 2026-06-18（stage plan v1.39）：修正窗口 chrome 的 app/shared 边界。原先“控制按钮视觉与几何上报均在 `app/desktop`”的实现过宽，不符合 `docs/01-initial-project-structure.md` 中 `app/*` 只作为平台入口的优先约束。现改为：`shared/ui/foundation` 承载窗口控制按钮视觉与 bounds 上报组件，`shared/app-shell` 承载 desktop window chrome overlay 与 adaptive 让位几何，`app/desktop` 仅创建窗口、安装 JNA/Win32 窗口过程、把 shared 上报的几何映射给 `WindowsCaptionHitState`，并提供最小化 / 最大化 / 关闭回调。
