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
