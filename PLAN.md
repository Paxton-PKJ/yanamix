## Compose Desktop mpv 播放器 UI 透明叠加 — 实施计划

> v3.1 修订：本文件前半段为旧版历史计划，已废弃 / Superseded，仅保留追溯；当前有效依据是下方“实施计划 v3”以及 v3.1 修订记录。本次修复属于小变更：纠正 Step1-5 的完成状态、补齐证据路径，并记录仍需人工验证的项目。

### 背景

桌面端 mpv 通过 JNA + `--wid` 嵌入 AWT Canvas（独立 HWND, D3D11 渲染）。Compose 内容由 SkiaLayer 渲染在主窗口的 graphics context 上，并非独立子 HWND，因此无法在同一窗口内通过 z-order 让 Compose 覆盖 mpv Canvas。方案：创建透明 owned Compose 窗口作为控件叠加层。

---

### Step 1：调研 Compose Desktop 透明窗口底层实现 ✅

**目标**：确认 `ComposeWindow(transparent = true)` 的 Win32 实现细节，评估透明叠加方案可行性。

**执行状态**：✅ 已完成核心验证

**调研方法**：实证验证（创建独立 probe 项目）

**实证验证子步骤**：

创建独立 Gradle 子项目 `experiments/transparent-overlay-probe/`，用最小 demo 实测：

- ✅ 主窗口画旋转色块（模拟 mpv D3D11 输出）
- ✅ Overlay 窗口透明 + 半透明 control bar 动画
- ✅ 通过 JNA 读取 `WS_EX_LAYERED` 标志
- ✅ 设置 Owned 关系 + `WS_EX_NOACTIVATE`

**关键发现**：

```
WS_EX_LAYERED: false
WS_EX_NOACTIVATE: true
```

**结论**：

Compose Desktop 透明窗口**不使用** `WS_EX_LAYERED` + `UpdateLayeredWindow` GDI 路径。

推测使用 **DwmExtendFrameIntoClientArea** + D3D11/OpenGL swapchain，意味着：
- ✅ Skia 走 hardware backend
- ✅ 与 mpv D3D11 混合无 DWM 降级
- ✅ 4K + 60 FPS 性能预期良好

**产出文档**：
- `docs/research/desktop-transparent-overlay-summary.md` - 调研总结
- `docs/research/desktop-transparent-overlay.md` - 详细报告（框架）
- `experiments/transparent-overlay-probe/` - Probe 项目

**Go/No-Go 决策**：✅ **GO** - 继续 Step 2

---

### Step 2：提取共享控件组合到 commonMain

**新建**：`shared/video-player/video-player-ui/src/commonMain/../ui/PlayerOverlayContent.kt`

从现有 `PlayerUiPlaceholder.kt` 的 `PlayerSurfaceContent` 提取：

- `PlaybackStateBanner`
- `TimelineControl`
- `ControlRow`
- `MediaSelectSheet` 入口

组装为 `PlayerOverlayContent` 可组合函数：

```kotlin
@Composable
fun PlayerOverlayContent(
    player: MediaPlayer,
    media: PlayerMedia,
    state: PlayerState,
    positionPosition,
    // ... callbacks ...
    modifier: Modifier = Modifier,
)
```

布局改为：全屏 Box，控件底部对齐 + 半透明渐变背景条。顶部居中保留 `PlaybackStateBanner`。

**修改**：`PlayerUiPlaceholder.kt` — 桌面端 actual 分支调用新的 `PlayerOverlayContent`；Android 端同理。

---

### Step 3：创建桌面端透明叠加窗口

**新建**：`shared/video-player/video-player-ui/src/desktopMain/.../ui/DesktopPlayerOverlayWindow.kt`

核心实现：

```kotlin
class DesktopPlayerOverlayWindow(
    private val ownerWindow: Window,
    private val overlayContent: @Composable () -> Unit,
) : AutoCloseable {
    // 1. 创建 ComposeWindow(transparent = true, undecorated = true)
    // 2. JNA: SetWindowLong(overlayHwnd, GWL_HWNDPARENT, ownerHwnd) → 建立 owner 关系
    // 3. JNA: 添加 WS_EX_NOACTIVATE（不抢焦点）
    // 4. 子类化 overlay WndProc → WM_NCHITTEST:
    //    - controlsVisible || controlsFading → HTCLIENT
    //    - else → HTTRANSPARENT（鼠标穿透）
    // 5. 渲染 PlayerOverlayContent
}
```

**窗口同步**（在主窗口 `FrameWindowProc` 中）：

```kotlin
Win32.WM_WINDOWPOSCHANGED -> {
    ensureChildProc()
    overlaySync?.syncBounds()  // DeferWindowPos 批量提交
    user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
}

Win32.WM_ENTERSIZEMOVE -> {
    overlaySync?.enterSizeMove()  // 降低 overlay 不透明度 → 弱化视觉
    user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
}

Win32.WM_EXITSIZEMOVE -> {
    overlaySync?.exitSizeMove()  // 恢复 overlay 不透明度 + 强制同步一次
    user32.CallWindowProc(previous, hwnd, uMsg, wParam, lParam)
}
```

`syncBounds()` 实现：

```kotlin
fun syncBounds() {
    val rect = RECT()
    user32.GetClientRect(ownerHwnd, rect)
    val topLeft = POINT(rect.left, rect.top)
    user32.ClientToScreen(ownerHwnd, topLeft)
    
    val hdwp = user32.BeginDeferWindowPos(1)
    user32.DeferWindowPos(hdwp, overlayHwnd, HWND_TOP,
        topLeft.x, topLeft.y, rect.right - rect.left, rect.bottom - rect.top,
        SWP_NOACTIVATE)
    user32.EndDeferWindowPos(hdwp)
}
```

---

### Step 3.5：性能验证（即刻执行）

**测试环境**：4K 显示器，mpv 播放 4K 视频

| 测试项   | 描述                                                         | 合格线    |
| ---------- | -------------------------------------------------------------- | ----------- |
| Test 3.1 | 纯 overlay 窗口（无 mpv），控件淡入淡出动画                  | ≥ 60 FPS |
| Test 3.2 | mpv 播放 4K 视频 + 静态 overlay（控件可见但无动画）          | ≥ 60 FPS |
| Test 3.3 | mpv 播放 4K 视频 + 完整动画 overlay（淡入淡出 + seek riple） | ≥ 60 FPS |

**工具**：Compose Desktop FPS counter / Windows Performance Monitor (GPU Engine%) / GPU-Z

**Performance Fallback 方案**（仅在 Test 3.3 不合格时启用）：

将控件区从透明叠加改为**视频区域外固定底部条**：

```
┌────────────────────────────┐
│                │
│      mpv 视频区域           │  ← 主窗口客户区 - 底部条高度
│                            │
├────────────────────────────┤
│ ▶ ▮ ───●────── 01:23:45 │  ← 固定控件条（Compose 渲染在主窗口，不覆盖 Canvas）
└────────────────────────────┘
```

- 不需要第二个窗口
- mpv Canvas 高度 \= 窗口客户区高度 - 控件条高度
- 控件条由 SkiaLayer 正常渲染在 Canvas 之下（AWT Component 位于 Canvas 上方的布局区域，不存在 z-order 问题）
- 缺点：视频不全屏，控件常驻可见
- 该方案作为最后保底，不作为默认路径

---

### Step 4：播放器路由全屏化 + 隐藏侧边栏 ✅

**执行状态**：✅ 已完成

**修改**：`shared/app-shell/src/commonMain/.../appshell/App.kt`

已实现：
- ✅ `showNavigation` 逻辑：`currentRoute !is AppRoute.Splash && currentRoute !is AppRoute.Player`
- ✅ `contentModifier` 添加 `is AppRoute.Player`：播放器路由使用 `Modifier.fillMaxSize()` 填满整个窗口客户区，不应用 scaffold padding
- ✅ `backLabel` 为 Player 路由设置为"退出播放"

**后续工作**（Step 5+）：
- 桌面端实际创建 `DesktopPlayerOverlayWindow`（Step 3 核心组件已完成，需集成到播放流程）
- 触发 overlay 窗口创建时机和生命周期管理
- 退出播放时清理 overlay 窗口

**说明**：
- 当前 Step 4 完成了 App Shell 层面的路由和导航隐藏
- 播放器内容通过 `PlayerRoute` → `VideoPlayerUi` → `PlatformPlayerSurfaceContent` 渲染
- 桌面端当前仍使用分栏布局（临时），透明 overlay 集成在后续步骤完成

---

### Step 5：控件自动隐藏

**文件**：`PlayerOverlayContent.kt` (commonMain)

```kotlin
enum class OverlayVisibilityState { Visible, FadingOut, Hidden }

var visibilityState by mutableStateOf(OverlayVisibilityState.Visible)

// 3秒无操作 → FadingOut → 动画完成 → Hidden
// 鼠标移动 → Visible + 重置计时器

// WndProc 读取：
// Visible || FadingOut → HTCLIENT（动画期间仍接收鼠标）
// Hidden → HTTRANSPARENT（完全穿透）
```

**鼠标闭环**：

- Visible/FadingOut：overlay 的 `WM_NCHITTEST` → `HTCLIENT`，Compose `pointerInput` 检测移动 → 重置计时
- Hidden：overlay 的 `WM_NCHITTEST` → `HTTRANSPARENT` → 主窗口收到鼠标 → 主窗口 mouse motion listener → 通知 overlay 恢复 Visible

---

### Step 6：全屏支持

**方案**：手动 borderless fullscreen

```kotlin
class DesktopFullscreenController(
    private val mainWindow: Window,
    private val overlaySync: OverlayWindowSync,
) {
    private var savedBounds: Rectangle? = null
    private var savedUndecorated: Boolean = false

    fun enterFullscreen() {
        // 1. 禁用 overlay 同步
        overlaySync.disableSync()
        
        // 2. 保存窗口状态
        savedBounds = mainWindow.bounds
        savedUndecorated = mainWindow.isUndecorated
        
        // 3. 获取当前显示器
        val monitor = MonitorFromWindow(mainHwnd, MONITOR_DEFAULTTONEAREST)
        val monitorInfo = MONITORINFO()
        GetMonitorInfo(monitor, monitorInfo)
        
        // 4. 主窗口 borderless 铺满
        mainWindow.isUndecorated = true  // 或通过 WndProc 已经无边框
        mainWindow.bounds = monitorInfo.rcMonitor.toRectangle()
        
        // 5. overlay 设HWND_TOPMOST 盖任务栏
        SetWindowPos(overlayHwnd, HWND_TOPMOST...)
        
        // 6. 过渡完成 → 恢复同步 + 强制同步一次
        overlaySync.enableSync()
        overlaySync.forceSync()
    }
    
    fun exitFullscreen() {
        overlaySync.disableSync()
        
        mainWindow.bounds = savedBounds!!
        // overlay 取消 TOPMOST
        SetWindowPos(overlayHwnd, HWND_NOTOPMOST, ...)
        
        overlaySync.enableSync()
        overlaySync.forceSync()
    }
}
```

**多显示器**：`MonitorFromWindow(mainHwnd, MONITOR_DEFAULTTONEAREST)` 确保全屏到主窗口当前所在显示器。

**过渡帧处理**：`disableSync()` 期间 overlay 不响应 `WM_WINDOWPOSCHANGED`，避免过渡中途的中间态造成闪烁。`enableSync() + forceSync()` 确保结束后 overlay 精确对齐。

---

### Step 7：Android 端适配

**修改**：`AndroidPlayerSurfaceHost.kt`

Android 端不需要第二个窗口。SurfaceView 自然支持上层 Compose 叠加（\`Box 中SurfaceView 在下，Compose 在上）：

```kotlin
Box(modifier = Modifier.fillMaxSize()) {
    AndroidView(factory = { PlayerSurfaceView(it) }, modifier = Modifier.fillMaxSize())
    PlayerOverlayContent(
        // ... params
        modifier = Modifier.fillMaxSize()
    )
}
```

控件自动隐藏逻辑共用 commonMain `PlayerOverlayContent` 实现。

---

### Step 8：验证

| #    | 验证项       | 方法                            | 判定标准                                             |
| ------ | -------------- | --------------------------------- | ------------------------------------------------------ |
| 8.1  | 拖拽跟随     | 快速拖动标题栏 200+ 像素/秒     | 肉眼无明显错位；WM\_ENTERSIZEMOVE 时 overlay 弱化 |
| 8.2  | 缩放跟随     | 四角/四边缩放                   | 控件条始终贴底，无溢出                               |
| 8.3  | 控件交互     | 播放/暂停/seek/轨道选择         | 功能正常，主窗口不闪烁（无焦点切换）                 |
| 8.4  | 自动隐藏     | 3 秒无操作 →移动鼠标           | 淡出/淡入正常，淡出过程中鼠标仍可触发恢复            |
| 8.5  | 穿透拖拽     | 控件 Hidden 时拖动视频区域      | 窗口正常移动                                         |
| 8.6  | 全屏切换     | 双击/快捷键 → 进入全屏 → 退出 | 无闪烁/错位，overlay 铺满正确显示器                  |
| 8.7  | 多显示器全屏 | 窗口移到副屏 → 全屏            | 全屏到副屏，非主屏                                   |
| 8.8  | 最小化       | Win+D / Alt+D                   | overlay 自动隐藏                                     |
| 8.9  | 切换应用     | 点击其他应用 → Alt+Tab 回来    | overlay 不遮挡其他应用，切回后恢复 z-order           |
| 8.10 | 多 DPI       | 拖到不同 DPI 显示器             | overlay缩放正确无错位                                |
| 8.11 | Android 回归 | Android 端播放器全功能          | 控件叠加正常，行为不变                               |

---

### 文件修改清单

| 文件 | 变更类型 | 说明                                                                 |
| ------ | ---------- | ---------------------------------------------------------------------- |
| `docs/research/desktop-transparent-overlaywindow.md`     | 新建     | Step 1 调研结论                                                      |
| `../video-player-ui/src/commonMain/.../PlayerOverlayContent.kt`     | 新建     | 共享控件组合 + 自动隐藏逻辑                                          |
| `../video-player-ui/src/commonMain/.../PlayerUiPlaceholder.kt`     | 修改     | 移除桌面分栏布局，改用全屏 + overlay                                 |
| `.../video-player-ui/src/desktopMain/.../DesktopPlayerOverlayWindow.kt`     | 新建     | 透明 owned 窗口管理                                                  |
| `.../video-player-ui/src/desktopMain/.../DesktopPlayerSurfaceHost.kt`     | 修改     | Canvas 填满客户区                                                    |
| `.../video-player-ui/src/desktopMain/.../DesktopFullscreenController.kt`     | 新建     | 全屏控制                                                             |
| `.../feature/player/src/commonMain/.../PlayerRoute.kt`     | 修改     | 桌面端 actual 分支                                                   |
| `shared/app-shell/src/commonMain/.../App.kt`     | 修改     | Player 路由隐藏侧边栏                                                |
| `app/desktop/../window/WindowsWindowProcedure.kt`     | 修改     | WM\_WINDOWPOSCHANGED / WM\_ENTERSIZEMOVE / WM\_EXITSIZEMOVE |
| `../video-player-ui/src/androidMain/.../AndroidPlayerSurfaceHost.kt`     | 修改     | 承载 PlayerOverlayContent                                            |

## Compose Desktop mpv 播放器 UI 透明叠加 — 实施计划 v3

> v3.1 修订：以下 v3 计划为当前有效计划。若旧版段落与本节冲突，以本节和 Revision History 为准。

### 背景

桌面端 mpv 通过 JNA + `--wid` 嵌入 AWT Canvas（独立 HWND, D3D11 渲染）。Compose 内容由 SkiaLayer 渲染在主窗口的 graphics context 上，并非独立子 HWND，因此无法在同一窗口内通过 z-order 让 Compose 覆盖 mpv Canvas。方案：创建透明 owned Compose 窗口作为控件叠加层。

### Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-23 | v3.1 | 修复 Step1-5 完成状态：Step1 改为 gate passed / compatibility smoke pending；Step2 补齐 MediaSelectSheet 与 commandError 接线；Step3 改为源码接入完成但真实桌面冒烟待验证；Step4 限定为 App Shell 路由层完成；Step5 更正 Hidden 行为与自动隐藏证据 | 审计发现旧文档把未验证内容写成完成，且 detailed research 报告仍有占位项 |

---

### Step 1：调研 Compose Desktop 透明窗口底层实现

> v3.1 修订：Step 1 只判定 Go/No-Go gate 通过，不再声明 B/C 兼容性或 4K 性能已完成。详细结论见 `docs/research/desktop-transparent-overlay.md` v1.1。

**目标**：确认 `ComposeWindow(transparent = true)` 的 Win32 实现细节，评估透明叠加方案可行性。

**调研内容**：

1. 读 `compose-multiplatform` 源码：`SkiaWindow.kt` / `ComposeWindow` / `SkiaLayerComponent` 在 `transparent = true` 时：

   - 是否设置 `WS_EX_LAYERED`？
   - 渲染路径是 `UpdateLayeredWindow`（GDI）还是 `DwmExtendFrameIntoClientArea` + D3D/OpenGL swapchain？
   - Skia 的 surface type 是 `kRaster_GrBackend` 还是 `kOpenGL_GrBackend` / `kDirect3D_GrBackend`？
2. 确认 owned + transparent 窗口的 `WS_EX_NOACTIVATE` 叠加是否影响 Skia 渲染管线。
3. **扩充：渲染路径与性能影响分析**

   - 如果 Compose transparent window 走 `UpdateLayeredWindow` + GDI Bitmap，而 mpv Canvas 走 D3D11，两个窗口的 z-order 叠加是否会触发 DWM 强制回退到 software composition？
   - 如果会回退，4K 视频播放 + 透明叠加动画的性能是否仍能达到 60 FPS？
   - 是否需要考虑强制 Skia 走 Direct3D backend 以匹配 mpv 的渲染路径？

**调研报告强制格式**（产出：`docs/research/desktop-transparent-overlay.md`）：

必须按以下三个维度给出明确结论：

**维度 A：渲染后端**

- A1 (绿)：Skia 走 D3D/OpenGL hardware，与 mpv D3D11 混合无 DWM 降级
- A2 (红)：强制 GDI raster + `UpdateLayeredWindow`
- A3 (黄)：D3D 可用但需显式配置
- 证据：源码引用或 probe 实测数据

**维度 B：Owned + transparent 稳定性**

- B1 (绿)：无已知 issue
- B2 (黄)：有 workaround 的已知 issue
- B3 (红)：blocker issue 无 workaround
- 证据：JetBrains/compose-multiplatform issues 链接

**维度 C：跨场景兼容性**

- C1 (绿)：Win10/11 + 高DPI + 多显示器无已知问题
- C2 (黄)：特定场景需 workaround
- 证据：文档或 probe 实测

**实证验证子步骤**：

如果源码阅读得不到明确结论，新建独立 Gradle 子项目 `experiments/transparent-overlay-probe/`，用最小 demo 实测：

- 主窗口画旋转 D3D 色块（模拟 mpv 输出）
- Overlay 窗口透明 + 半透明 control bar 动画
- 测量：能否看到下层 + FPS + CPU/GPU 占用
- Probe 项目独立保留，未来升级时重跑验证

**执行原则**：

- 调研报告禁止出现"看起来可能可以"、"应该没问题"这种模糊判断
- 要么有引用证据（源码 / 文档 / issue），要么用 probe 实证

**当前执行状态（v3.1）**：

- ✅ A1 gate 通过：probe 实测 `WS_EX_LAYERED=false`、`WS_EX_NOACTIVATE=true`，未触发 A2 GDI layered-window fallback。
- 🟡 B2：owned/no-activate API 路径可用，但拖动、最小化、z-order 仍需真实桌面冒烟。
- 🟡 C2：高 DPI / 多显示器仍需真实桌面冒烟。
- ✅ Step 1.5 决策：GO，继续 Step 2；兼容性冒烟保留到 Step 8。

---

### Step 1.5：渲染路径可行性评估（Go/No-Go Gate）

**决策矩阵**：

- **全绿 (A1 + B1 + C1)** ：继续 Step 2
- **部分黄 (A3 / B2 / C2)** ：锁定版本 / 记录 workaround / 增加回归测试，继续 Step 2
- **渲染后端红 (A2)** ：触发 Fallback 评估流程（见下）
- **Owned 稳定性红 (B3)** ：停止计划上报

**Fallback 评估流程（A2 分支触发时）** ：

不要直接放弃透明 overlay。按推荐顺序评估并产出对比表格（`docs/research/fallback-evaluation.md`）：

1. 缩小 overlay 覆盖区域：只覆盖控件实际区域（底部 + 顶部），中间视频区无 overlay。GDI 开销与像素数成正比，4K 全屏 → 控件区域可降 80% 开销。
2. 多个小 overlay 窗口：control bar 一个、banner 一个、中间无。同步复杂但每个 overlay 小到 GDI 开销可忽略。
3. 固定底部 bar：放弃浮动 overlay，Canvas 缩小让出底部，主窗口 Compose 渲染常驻 bar。
4. JLayeredPane + Swing：不推荐，UX 不一致、共享 UI 失效。

评估产出对比表格，暂停计划等用户拍板，不要擅自选 fallback。

**Gate 规则**：

- Step 1 调研报告 + Step 1.5 决策结论 \= go/no-go gate
- 没明确通过 gate 不进入 Step 2

---

### Step 2：提取共享控件组合到 commonMain ✅

> v3.1 修订：Step 2 已完成到当前调用链。`PlayerOverlayContent` 已接收 tracks / selected / sources / commandError 和轨道、字幕、source 选择回调；Android actual 已传入这些参数。

**目标**：从现有播放器 UI 提取控件到 commonMain，为桌面透明 overlay 和 Android 叠加布局做准备。

**执行状态**：✅ 已完成

**新建文件**：

1. `shared/video-player/video-player-ui/src/commonMain/.../PlayerOverlayContent.kt`
   - 提取 `PlaybackStateBanner`、`TimelineControl`、`ControlRow`
   - 改为全屏 Box 布局，底部渐变背景条
   - 文字改为白色，适配深色视频背景
   - 接入 `MediaSelectSheet`、`commandError` 展示和轨道 / source 选择回调

2. `shared/video-player/video-player-ui/src/androidMain/.../AndroidPlayerSurfaceContent.kt`
   - Android 端使用 `Box { SurfaceView + PlayerOverlayContent }` 叠加布局
   - SurfaceView 自然支持 Compose 上层叠加
   - 向 `PlayerOverlayContent` 传入 tracks、selected、sources、commandError 和选择回调

3. `shared/video-player/video-player-ui/src/desktopMain/.../DesktopPlayerSurfaceContent.kt`
   - 正常 desktop 路径渲染全尺寸 `PlayerSurfaceHost`，控件由 Step 3 的透明 overlay 窗口承载
   - 若暂时无法取得 desktop owner window，保留 inline controls 作为可操作路径，并在 fix report 记录触发条件和风险

**修改文件**：

1. `shared/video-player/video-player-ui/src/commonMain/.../PlayerUiPlaceholder.kt`
   - 添加 `PlatformPlayerSurfaceContent` expect 声明
   - 清理已迁移到 `PlayerOverlayContent` 的辅助函数
   - 简化为事件处理 + 平台路由

**构建验证**：✅ `:shared:video-player:video-player-ui:compileKotlinDesktop :shared:video-player:video-player-ui:compileAndroidMain :shared:video-player:video-player-ui:compileKotlinMetadata` 已通过

**职责划分**：

- `PlayerOverlayContent`：纯 UI 展示，不持有 MediaPlayer，只接收 state/position
- `PlatformPlayerSurfaceContent`：平台特定布局实现
- `VideoPlayerUi`：事件处理和状态管理

**后续工作（Step 3/8）**：

- 真实桌面播放窗口中验证 overlay 跟随、最小化、z-order、DPI 与多显示器。

---

### Step 3：创建桌面端透明叠加窗口 ✅

> v3.1 修订：Step 3 的源码接线已完成；真实桌面视觉/交互冒烟未完成，不能标记为最终验证完成。

**目标**：创建桌面端透明 overlay 窗口的核心组件，实现热区穿透。

**执行状态**：✅ 源码接线完成；🟡 真实桌面冒烟待验证

**新建文件**：

1. `shared/video-player/video-player-ui/src/desktopMain/.../platform/User32Ext.kt`
   - Win32 API 封装（User32）
   - 窗口操作、属性读写、坐标转换、CallWindowProcA
   - 常量定义：WS_EX_NOACTIVATE、WM_NCHITTEST、HTCLIENT、HTTRANSPARENT

2. `shared/video-player/video-player-ui/src/desktopMain/.../platform/WindowProc.kt`
   - WindowProc 回调接口
   - OverlayWindowProc：实现 WM_NCHITTEST 静态热区穿透
   - MainWindowProc：同步 overlay 位置（响应 WM_WINDOWPOSCHANGED 等）

3. `shared/video-player/video-player-ui/src/desktopMain/.../DesktopPlayerOverlayWindow.kt`
   - 透明 overlay 窗口创建（ComposeWindow transparent + undecorated）
   - Owned 关系建立（GWL_HWNDPARENT）
   - WS_EX_NOACTIVATE 不抢焦点
   - WndProc 子类化（热区穿透）
   - 窗口位置同步（syncOverlayBounds）
   - OverlayWindowSync 管理器

**修改文件**：

1. `shared/video-player/video-player-ui/src/desktopMain/.../DesktopPlayerSurfaceContent.kt`
   - 正常路径改为全尺寸 `PlayerSurfaceHost` + `DesktopPlayerOverlayWindow`
   - 通过 `KeyboardFocusManager.activeWindow` 与 `Window.getWindows()` 寻找 owner window
   - owner window 未找到时保留 inline controls 路径，避免播放页不可操作

2. `shared/video-player/video-player-ui/build.gradle.kts`
   - 添加 desktopMain JNA 依赖

**构建验证**：✅ BUILD SUCCESSFUL

**已实现功能**：

- ✅ User32Ext API 封装（含 CallWindowProcA）
- ✅ DesktopPlayerOverlayWindow 窗口创建和 owned 关系
- ✅ syncOverlayBounds 位置同步函数
- ✅ OverlayWindowSync 管理器框架
- ✅ OverlayWindowProc：WM_NCHITTEST 静态热区穿透
  - 顶部 banner：HTCLIENT（接收事件）
  - 底部控制条：HTCLIENT（接收事件）
  - 中间视频区：HTTRANSPARENT（穿透到主窗口）
- ✅ MainWindowProc：响应主窗口消息（WM_WINDOWPOSCHANGED、WM_SIZE、WM_ACTIVATE）
- ✅ `PlatformPlayerSurfaceContent` 实际创建 `DesktopPlayerOverlayWindow`
- ✅ 安装 owner WndProc 与 overlay WndProc，并在 dispose 时恢复 owner/overlay WndProc 与原 owner 关系
- ✅ 最小化时隐藏 overlay，恢复/激活时重新显示并强制同步位置

**待人工验证**：

- ⚠️ 快速拖动和缩放主窗口时 overlay 是否无明显错位
- ⚠️ Win+D / Alt+Tab / 切换应用时 overlay 是否隐藏与恢复正确
- ⚠️ 多 DPI / 多显示器下 overlay 是否对齐
- ⚠️ 真实 mpv 4K 播放 + overlay 动画的 FPS / GPU 占用

**说明**：

Step 3 的源码集成已完成并编译通过。剩余工作是 Step 8 中的真实桌面冒烟；不得把编译通过等同于视觉/交互验证通过。

---
- `@Volatile var disableSync: Boolean` 用于全屏过渡期间跳过同步

**代码规范**：

- 所有 `user32.*` 窗口操作调用前断言 `EventQueue.isDispatchThread()`，违反时 log warning

**mpv 事件循环线程确认**：

- 在 Step 3 实现前，先检查现有 `MpvEventAdapter` / `MpvEngine` 的事件循环线程如何将 mpv 事件（position、state、track 变化）转发到 Compose State
- 如果发现直接在 mpv 线程写 `mutableStateOf`，必须改为 `EventQueue.invokeLater { state.value = ... }` 或通过 `Flow.flowOn(Dispatchers.Main.immediate)` 派发

---

### Step 3.5：性能验证

**测试环境**：4K 显示器，mpv 播放 4K 视频

| 测试项   | 描述                                                          | 合格线    |
| ---------- | --------------------------------------------------------------- | ----------- |
| Test 3.1 | 纯 overlay 窗口（无 mpv），控件淡入淡出动画                   | ≥ 60 FPS |
| Test 3.2 | mpv 播放 4K 视频 + 静态 overlay（控件可见但无动画）           | ≥ 60 FPS |
| Test 3.3 | mpv 播放 4K 视频 + 完整动画 overlay（淡入淡出 + seek ripple） | ≥ 60 FPS |

**工具**：Compose Desktop FPS counter / Windows Performance Monitor (GPU Engine%) / GPU-Z

**结果记录**：

- 始终使用透明叠加，不做运行时降级
- 在日志中记录性能探测结果（每个测试的平均 FPS、GPU 占用）供诊断使用
- 性能数据写入 `docs/research/performance-validation.md`

---

### Step 4：播放器路由全屏化 + 隐藏侧边栏

> v3.1 修订：Step 4 本次只按 App Shell 路由层验收。导航 keep-alive、mpv handle 常驻策略未实现，也不作为 Step1-5 修复的完成项。

**执行状态**：✅ 已完成（App Shell 路由层）

**修改**：`shared/app-shell/src/commonMain/.../appshell/App.kt`

```kotlin
val showNavigation = currentRoute !is AppRoute.Splash && currentRoute !is AppRoute.Player
```

**已实现**：

- Player 路由隐藏侧边栏导航。
- Player 路由内容使用 `Modifier.fillMaxSize()`，不应用 scaffold padding。
- Player 路由 back label 使用既有“退出播放”。

**Player 路由下的主窗口 Compose 内容**：

主窗口 Compose 在 Player 路由下保留渲染能力，用于：

- Loading 状态
- Error 提示
- Buffering 提示

这些只在 mpv 未渲染输出时显示，mpv 出帧后让位（条件渲染为空）。

**Overlay 窗口职责**：

- 只承载播放控件（control bar + banner）
- 不承载状态层（loading / error / buffering）

**导航 shell 状态保持**：

导航 shell 状态保持仍是设计讨论项，当前代码未实现保留所有路由 composition 的 cache 机制；本次不把它记为已完成。

**注意**：当前项目使用自定义导航（`AppNavigationState` + `StateFlow<AppRoute>` + `when` 分支），没有 Decompose / Voyager 的内建 keep-alive 机制。`when (currentRoute)` 结构意味着切到 `AppRoute.Player` 时，其他路由的 Composable 直接不被调用，composition 状态自然销毁。

**实现建议（未实现）**：如后续需要保留所有路由的 composition，应单独设计并记录变更原因；不得在 Step 4 当前完成状态中隐含该能力。

**WindowsCustomTitleBar 处理**：

- 窗口模式保留
- 全屏隐藏（由 Step 6 的 `FullscreenController` 控制）

**mpv Canvas / handle 生命周期策略**：

当前未实现以下策略，本次 Step1-5 修复不扩大到该范围：

1. **推荐**：mpv handle 常驻，Canvas 跟随 PlayerRoute 创建销毁；销毁时 `mpv_set_option_string("wid", "0")` 解绑，不销毁 handle
2. **或者**：每次进入播放器都重新创建 handle，简单但每次有初始化延迟

如后续实现，需要在 `docs/research/` 或对应 Stage Plan 中记录选择理由。

---

### Step 5：控件自动隐藏 ✅

> v3.1 修订：Hidden 状态不再描述为“透明度归零但仍渲染”。当前代码在 Hidden 时跳过底部控件 Column；全屏 overlay Box 的 pointer input 仍存在，desktop WndProc 仍采用静态顶部/底部热区。

**执行状态**：✅ 已完成

**文件**：`PlayerOverlayContent.kt` (commonMain)

已实现功能：

1. **可见性状态枚举**（第52-56行）
   ```kotlin
   enum class OverlayVisibilityState {
       Visible,    // 完全可见
       FadingOut,  // 淡出动画中
       Hidden,     // 完全隐藏
   }
   ```

2. **自动隐藏逻辑**（第93-110行）
   - 初始状态：Visible
   - 播放中时：3秒无操作 → FadingOut（300ms动画）→ Hidden
   - 非播放状态（暂停/停止/缓冲）：始终显示控件
   - 用户交互（鼠标移动/点击）→ 立即 Visible + 重置计时器
   - 3 秒和 300ms 只用于 UI 控件显示节奏，不作为播放、加载、API 或流式输出的失败超时

3. **透明度动画**（第112-122行）
   - 使用 `animateFloatAsState` 实现平滑淡入淡出
   - 动画时长：300ms
   - 背景渐变透明度随控件透明度变化

4. **用户交互检测**（第133-148行）
   - 使用 `pointerInput` 监听鼠标移动和点击事件
   - 检测到交互时立即恢复可见状态并重置计时器

5. **控件透明度与 Hidden 行为**
   - `TimelineControl` 添加 `alpha` 参数，文字颜色应用透明度
   - `ControlRow` 添加 `alpha` 参数，并对整行 controls 应用透明度
   - `visibilityState == Hidden` 时不渲染底部控件 `Column`
   - 顶部 `PlaybackStateBanner` 和全屏 `pointerInput` 仍保留

**实现特点**：

- ✅ **简化版静态热区方案**：不依赖桌面端 WndProc 动态切换 HTCLIENT/HTTRANSPARENT
- ✅ **commonMain 共享**：Android 和桌面端共用同一套自动隐藏逻辑
- ✅ **播放状态感知**：只在播放中时自动隐藏，暂停/缓冲时始终显示
- ✅ **平滑动画**：300ms 淡入淡出动画，用户体验友好
- ✅ **交互响应**：任意鼠标移动或点击立即恢复控件显示

**后续工作**（桌面端 WndProc 集成）：

PLAN.md 原方案提到桌面端 WndProc 读取 `visibilityState` 动态切换 HTCLIENT/HTTRANSPARENT。当前实现：

- 控件 Hidden 时跳过底部控件 Column，避免继续绘制不可见 control bar
- Overlay 根 `Box` 的 `pointerInput` 仍覆盖 overlay 内容区域，收到移动/点击时恢复 Visible
- Desktop `OverlayWindowProc` 仍使用静态热区：顶部 / 底部返回 HTCLIENT，中间视频区返回 HTTRANSPARENT
- 静态热区能否满足所有真实窗口鼠标闭环，仍需 Step 8 人工验证

如需进一步优化性能（Hidden 时完全不渲染控件），可在桌面端 DesktopPlayerOverlayWindow 实现：
- 主窗口监听鼠标移动 → 鼠标进入热区时通知 overlay → 恢复 Visible
- overlay WndProc 根据 `visibilityState` 动态返回 HTCLIENT/HTTRANSPARENT

**说明**：当前实现已满足 Step 5 源码要求并通过编译验证；桌面端完整鼠标闭环仍以 Step 8 冒烟结果为准。

---

### Step 6：全屏支持

**方案**：手动 borderless fullscreen + `ITaskbarList3::MarkFullscreenWindow`

```kotlin
class DesktopFullscreenController(
    private val mainWindow: Window,
    private val overlaySync: OverlayWindowSync,
    private val taskbarList: ITaskbarList3,
) {
    private var savedBounds: Rectangle? = null
    private var savedUndecorated: Boolean = false

    fun enterFullscreen() {
        // 1. 禁用 overlay 同步
        overlaySync.disableSync()
        
        // 2. 保存窗口状态
        savedBounds = mainWindow.bounds
        savedUndecorated = mainWindow.isUndecorated
        
        // 3. 获取当前显示器
        val monitor = MonitorFromWindow(mainHwnd, MONITOR_DEFAULTTONEAREST)
        val monitorInfo = MONITORINFO()
        GetMonitorInfo(monitor, monitorInfo)
        
        // 4. 主窗口 borderless 铺满
        mainWindow.isUndecorated = true
        mainWindow.bounds = monitorInfo.rcMonitor.toRectangle()
        
        // 5. 通知 Windows Shell 进入全屏
        taskbarList.MarkFullscreenWindow(mainHwnd, true)
        
        // 6. 隐藏 WindowsCustomTitleBar（Compose 侧条件渲染）
        
        // 7. 过渡完成 → 恢复同步 + 强制同步一次
        overlaySync.enableSync()
        overlaySync.forceSync()
    }
    
    fun exitFullscreen() {
        overlaySync.disableSync()
        
        // 1. 通知 Windows Shell 退出全屏
        taskbarList.MarkFullscreenWindow(mainHwnd, false)
        
        // 2. 恢复主窗口状态
        mainWindow.bounds = savedBounds!!
        mainWindow.isUndecorated = savedUndecorated
        
        // 3. 恢复 WindowsCustomTitleBar 显示
        
        overlaySync.enableSync()
        overlaySync.forceSync()
    }
}
```

**关键设计决策**：

- **去掉 TOPMOST/NOTOPMOST**：owned 关系已保证 overlay 在 owner 之上。Owned window 在 z-order 上始终高于其 owner（Microsoft 文档保证），但不盖系统级窗口（通知、Alt+Tab、开始菜单）。
- **使用**  **`ITaskbarList3::MarkFullscreenWindow`**：Windows 官方推荐的全屏通知 API，Chromium / Firefox / 所有现代应用都用它。确保任务栏正确让位，处理多显示器配置。
- **JNA COM 调用**：

  ```kotlin
  interface ITaskbarList3 : IUnknown {
      fun MarkFullscreenWindow(hwnd: HWND, fFullscreen: Boolean): HRESULT
  }
  // 通过 CoCreateInstance(CLSID_TaskbarList, ...) 获取实例
  ```
- **Shutdown hook 兜底**：

  ```kotlin
  Runtime.getRuntime().addShutdownHook(Thread {
      taskbarList?.MarkFullscreenWindow(mainHwnd, false)
  })
  ```

**多显示器**：`MonitorFromWindow(mainHwnd, MONITOR_DEFAULTTONEAREST)` 确保全屏到主窗口当前所在显示器。

**过渡帧处理**：`disableSync()` 期间 overlay 不响应 `WM_WINDOWPOSCHANGED`，避免过渡中途的中间态造成闪烁。`enableSync() + forceSync()` 确保结束后 overlay 精确对齐。

---

### Step 7：Android 端适配

**修改**：`AndroidPlayerSurfaceHost.kt`

Android 端不需要第二个窗口。`SurfaceView` 自然支持上层 Compose 叠加：

```kotlin
Box(modifier = Modifier.fillMaxSize()) {
    AndroidView(
        factory = { context -> 
            SurfaceView(context).apply {
                // mpv 通过 --wid 嵌入
            }
        },
        modifier = Modifier.fillMaxSize()
    )
    PlayerOverlayContent(
        state = state,
        position = position,
        onCommand = onCommand,
        // ... params
        modifier = Modifier.fillMaxSize()
    )
}
```

**关键设计决策**：

- **只用**  **`SurfaceView`** **，不预留**  **`TextureView`**  **降级**：

  - Android 7 (API 24) 之后 synchronized SurfaceView positioning 稳定，是 YouTube / Twitch / ExoPlayer / Plex / Jellyfin 的标准做法
  - SurfaceFlinger 会根据上层 View 是否有内容自动决定 hardware overlay 启用与否，正确叠加
  - `TextureView` 在 4K HDR / Dolby Vision 场景下无法走 hardware overlay、HDR 元数据透传丢失、Android 14+ 已标记为 legacy，不是有效降级路径

**Android TV 后续阶段需评估问题（记录到** **`docs/stage-follow-ups.md`** **）** ：

- Tunnel mode：4K HDR / DV 播放时 MediaCodec 可能启用 tunnel mode，bypass SurfaceFlinger。Compose 叠加仍工作，但 PixelCopy 截屏拿不到视频内容（截屏黑屏）。
- HDR 切换闪屏：从 SDR 切到 HDR 时 display 重新协商，黑屏 1-2 秒，期间 control bar 仍在绘制会出现 "黑屏 + 浮动 control bar" 的尴尬画面。需要在 HDR 切换期间临时隐藏 overlay。
- Dolby Vision profile 5：需要单独的 hwdec 配置和设备能力探测，跟 SurfaceView 选型无关。

控件自动隐藏逻辑共用 commonMain `PlayerOverlayContent` 实现。

---

### Step 8：验证

| #      | 验证项                   | 方法                            | 判定标准                                                                                             |
| -------- | -------------------------- | --------------------------------- | ------------------------------------------------------------------------------------------------------ |
| 8.1    | 拖拽跟随                 | 快速拖动标题栏 200+ 像素/秒     | 肉眼无明显错位；如发现明显错位，考虑在 WM\_ENTERSIZEMOVE / WM\_EXITSIZEMOVE 中引入弱化视觉补偿 |
| 8.2    | 缩放跟随                 | 四角/四边缩放                   | 控件条始终贴底，无溢出                                                                               |
| 8.3    | 控件交互                 | 播放/暂停/seek/轨道选择         | 功能正常，主窗口不闪烁（无焦点切换）                                                                 |
| 8.4    | 自动隐藏                 | 3 秒无操作 → 移动鼠标          | 淡出/淡入正常，淡出过程中鼠标仍可触发恢复                                                            |
| 8.5    | 穿透交互                 | 控件 Hidden 时点击视频区域      | mpv 响应播放/暂停（input.conf）                                                                      |
| 8.6    | 全屏切换                 | 双击/快捷键 → 进入全屏 → 退出 | 无闪烁/错位，overlay 铺满正确显示器                                                                  |
| 8.6.1  | 全屏系统通知             | 全屏时 PowerShell 发 toast      | 通知能正常浮在前面盖过 overlay                                                                       |
| 8.6.2  | 全屏开始菜单             | 全屏时按 Win 键                 | 开始菜单能正常浮在前面                                                                               |
| 8.6.3  | 全屏 Alt+Tab             | 全屏时 Alt+Tab                  | 切换器正常显示                                                                                       |
| 8.7    | 多显示器全屏             | 窗口移到副屏 → 全屏            | 全屏到副屏，非主屏                                                                                   |
| 8.8    | 最小化                   | Win+D / Alt+D                   | overlay 自动隐藏                                                                                     |
| 8.9    | 切换应用                 | 点击其他应用 → Alt+Tab 回来    | overlay 不遮挡其他应用，切回后恢复 z-order                                                           |
| 8.10   | 多 DPI                   | 拖到不同 DPI 显示器             | overlay 缩放正确无错位                                                                               |
| 8.11   | Android 回归             | Android 端播放器全功能          | 控件叠加正常，行为不变                                                                               |
| 8.11.1 | Android SurfaceView 叠加 | Android 9/10/11/12+ 设备        | `SurfaceView` + Compose 叠加正常，控件不被视频穿透                                                                |
| 8.11.2 | Android TV 叠加          | Android TV 设备                 | 控                                                                                                   |
