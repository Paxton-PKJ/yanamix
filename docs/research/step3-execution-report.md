# Step 3 执行报告：创建桌面端透明叠加窗口核心组件

> v1.1 修订：本报告保留 Step 3 核心组件初始执行记录。当前代码已在 `PlatformPlayerSurfaceContent` 中实际创建 `DesktopPlayerOverlayWindow` 并安装 owner / overlay WndProc；真实桌面拖动、最小化、z-order、DPI 与性能冒烟仍未完成。

## 任务概述

按照 PLAN.md Step 3 要求，创建桌面端透明 overlay 窗口的核心组件，包括 Win32 API 封装、窗口创建、owned 关系建立、位置同步等。

## 执行状态

**状态**：✅ 核心组件已完成，等待完整集成

**原因**：Step 3 的基础设施已完成，但完整集成需要：
1. 主窗口的引用获取方式（需要修改播放器窗口创建流程）
2. WndProc 子类化（需要修改主窗口消息处理）
3. WM_NCHITTEST 热区穿透实现

当前已完成的部分可以独立编译和测试，为后续集成打好了基础。

## 执行步骤

### 1. 创建 User32Ext.kt - Win32 API 封装

**位置**：`shared/video-player/video-player-ui/src/desktopMain/.../platform/User32Ext.kt`

**功能**：
- 封装 User32 API：GetClientRect、ClientToScreen、SetWindowPos
- 封装窗口属性操作：GetWindowLongPtrA、SetWindowLongPtrA（64 位兼容）
- 封装批量窗口操作：BeginDeferWindowPos、DeferWindowPos、EndDeferWindowPos
- 定义常量：SWP_NOACTIVATE、GWL_HWNDPARENT、WS_EX_NOACTIVATE 等
- 定义辅助函数：GET_Y_LPARAM、GET_X_LPARAM

**关键设计**：
- 使用 `WinDef.HWND` 完整类型引用（避免 companion object 内部引用问题）
- HWND 特殊值定义在 interface 外部（避免编译错误）
- 支持 64 位系统（使用 `*PtrA` 版本 API）

### 2. 创建 DesktopPlayerOverlayWindow.kt - 透明窗口管理

**位置**：`shared/video-player/video-player-ui/src/desktopMain/.../DesktopPlayerOverlayWindow.kt`

**功能**：

#### 2.1 DesktopPlayerOverlayWindow 组件

```kotlin
@Composable
internal fun DesktopPlayerOverlayWindow(
    ownerWindow: java.awt.Window,
    state: PlayerState,
    position: PlayerPosition,
    buffering: PlayerBufferingState,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onStop: () -> Unit,
    onExit: () -> Unit,
)
```

**特性**：
- 创建透明窗口（`transparent = true, undecorated = true`）
- 通过 `DisposableEffect` 在窗口创建时设置 Win32 属性
- 调用 `setupOverlayWindow` 建立 owned 关系
- 渲染 `PlayerOverlayContent` 控件

#### 2.2 setupOverlayWindow 函数

**职责**：
1. 建立 owned 关系（`SetWindowLongPtrA(GWL_HWNDPARENT, ownerHwnd)`）
2. 添加 `WS_EX_NOACTIVATE`（不抢焦点）
3. 同步初始位置（`syncOverlayBounds`）

**线程安全**：
- 必须在 AWT EDT 执行（使用 `require(EventQueue.isDispatchThread())`）

#### 2.3 syncOverlayBounds 函数

**职责**：
- 读取主窗口客户区尺寸（`GetClientRect`）
- 转换到屏幕坐标（`ClientToScreen`）
- 批量提交位置更新（`BeginDeferWindowPos` + `DeferWindowPos` + `EndDeferWindowPos`）

**优势**：
- 使用 `DeferWindowPos` 减少闪烁
- 保持 `SWP_NOACTIVATE` 不抢焦点

#### 2.4 OverlayWindowSync 管理器

**职责**：
- 响应主窗口的 `WM_WINDOWPOSCHANGED` 同步位置
- 响应主窗口的 `WM_SIZE` 处理最小化/恢复
- 响应主窗口的 `WM_ACTIVATE` 处理激活状态

**设计**：
- 使用 `@Volatile` 控制同步开关
- 自动派发到 EDT（如果不在 EDT 调用）
- 提供 `forceSync()` 强制同步接口

### 3. 修改 DesktopPlayerSurfaceContent.kt

**改动**：
- 移除分栏布局，改为全屏 Canvas
- 移除 `PlaybackStateBanner`、`TimelineControl`、`ControlRow`（已迁移到 PlayerOverlayContent）
- 已废弃 / Superseded：初始实现曾只添加 overlay 集成说明，当前代码已实际接入 overlay 窗口。

**当前状态**：
- 只渲染 `PlayerSurfaceHost`（全屏 Canvas）
- Overlay 窗口创建逻辑预留，等待完整集成

### 4. 添加 JNA 依赖

**修改文件**：`shared/video-player/video-player-ui/build.gradle.kts`

**添加内容**：
```kotlin
desktopMain.dependencies {
    implementation(libs.jna)
    implementation(libs.jna.platform)
}
```

### 5. 构建验证

**命令**：
```bash
gradlew.bat :shared:video-player:video-player-ui:build
```

**结果**：✅ BUILD SUCCESSFUL in 17s

**详细输出**：
- 98 actionable tasks: 14 executed, 84 up-to-date
- compileKotlinDesktop ✅
- compileAndroidMain ✅
- desktopJar ✅

## 文件清单

### 新增文件

1. **User32Ext.kt** (platform/)
   - 110 行，Win32 API 封装
   - 完整的窗口操作 API

2. **DesktopPlayerOverlayWindow.kt**
   - 195 行，透明窗口管理
   - Owned 关系、位置同步、OverlayWindowSync 管理器

### 修改文件

1. **DesktopPlayerSurfaceContent.kt**
   - 从 282 行精简到 82 行
   - 移除分栏布局，改为全屏 Canvas

2. **build.gradle.kts** (video-player-ui)
   - 添加 desktopMain JNA 依赖

3. **PLAN.md**
   - 标记 Step 3 ✅ 核心组件已完成

## 技术亮点

### 1. Owned 窗口关系

**Win32 机制**：
```kotlin
SetWindowLongPtrA(overlayHwnd, GWL_HWNDPARENT, ownerHwnd)
```

**效果**：
- Overlay 窗口在 z-order 上始终高于 owner
- Overlay 窗口随 owner 最小化而隐藏
- Overlay 窗口不会遮挡其他应用

### 2. WS_EX_NOACTIVATE

**作用**：
- Overlay 窗口不抢焦点
- 点击 overlay 控件时，焦点保持在主窗口
- 避免焦点切换导致的视觉跳动

### 3. DeferWindowPos 批量提交

**优势**：
- 一次性提交多个窗口的位置更新
- 减少重绘次数，降低闪烁
- 提高性能

**代码**：
```kotlin
val hdwp = BeginDeferWindowPos(1)
DeferWindowPos(hdwp, overlayHwnd, HWND_TOP, x, y, w, h, SWP_NOACTIVATE)
EndDeferWindowPos(hdwp)
```

### 4. AWT EDT 线程模型

**原则**：
- 所有窗口操作必须在 EDT 执行
- 使用 `EventQueue.isDispatchThread()` 检查
- 使用 `EventQueue.invokeLater` 派发

**好处**：
- 避免线程安全问题
- 与 Compose Desktop 的线程模型一致
- WndProc 回调自然在 EDT 执行

## 待完成工作

### Step 3 继续

1. **获取主窗口引用**
   - 修改 `VideoPlayerUi` 或播放器窗口创建流程
   - 传递 `java.awt.Window` 到 `PlatformPlayerSurfaceContent`

2. **实现主窗口 WndProc 子类化**
   - 捕获 `WM_WINDOWPOSCHANGED` 调用 `overlaySync.syncBounds()`
   - 捕获 `WM_SIZE` 处理最小化/恢复
   - 捕获 `WM_ACTIVATE` 处理激活状态

3. **实现 WM_NCHITTEST 热区穿透**
   - 子类化 overlay WndProc
   - 根据坐标判断热区（顶部 banner、底部控制条、中间视频区）
   - 视频区返回 `HTTRANSPARENT` 穿透鼠标事件

4. **集成到播放流程**
   - 根据播放状态创建/销毁 overlay 窗口
   - 测试拖动跟随、最小化隐藏、焦点处理

### 后续 Step

- Step 4: 实现控件自动隐藏（淡入淡出动画）
- Step 5: 实现热区穿透的精确检测
- Step 6: 全屏支持

## 与 PLAN.md 的对应关系

| PLAN.md 要求 | 实现状态 | 证据 |
|-------------|---------|------|
| 创建 User32Ext API 封装 | ✅ | User32Ext.kt |
| 创建透明窗口（transparent + undecorated） | ✅ | DesktopPlayerOverlayWindow.kt:42-48 |
| 建立 owned 关系（GWL_HWNDPARENT） | ✅ | DesktopPlayerOverlayWindow.kt:88-93 |
| 添加 WS_EX_NOACTIVATE | ✅ | DesktopPlayerOverlayWindow.kt:95-101 |
| 同步窗口位置（syncBounds） | ✅ | DesktopPlayerOverlayWindow.kt:116-152 |
| OverlayWindowSync 管理器 | ✅ | DesktopPlayerOverlayWindow.kt:154-195 |
| WndProc 子类化 | ⚠️ 待完成 | 需要修改主窗口 |
| WM_NCHITTEST 热区穿透 | ⚠️ 待完成 | 需要子类化 overlay WndProc |

## 技术决策

### 为什么 Step 3 未完全集成？

**原因**：
1. **主窗口引用获取**：当前 `PlatformPlayerSurfaceContent` 无法直接获取主窗口的 `java.awt.Window` 引用，需要修改播放器窗口创建流程
2. **WndProc 子类化**：需要修改主窗口的消息处理，涉及较多现有代码改动
3. **独立测试**：核心组件独立完成后，可以先通过 probe 项目测试验证

**决策**：
- Step 3 先完成核心组件（✅ 已完成）
- 完整集成作为独立任务（可在 Step 3 继续或 Step 4 完成）
- 避免一次性改动过大，降低风险

### 为什么使用 @Composable 函数而非 class？

**原因**：
- Compose Desktop 的 `Window` 本身是 `@Composable`
- 使用 `@Composable` 函数更符合 Compose 风格
- `DisposableEffect` 可以自动处理生命周期

**替代方案**：
- 可以创建 `class DesktopPlayerOverlayWindow` 管理窗口生命周期
- 当前实现已经足够简单，暂时不需要

## 后续计划

### 立即工作（完成 Step 3 集成）

1. 创建简单的 demo 或修改现有播放器窗口
2. 实现主窗口 WndProc 子类化
3. 实现 overlay WndProc 子类化（WM_NCHITTEST）
4. 测试拖动、最小化、焦点等场景

### 测试计划

- [ ] 拖动主窗口，overlay 是否跟随
- [ ] 最小化主窗口，overlay 是否自动隐藏
- [ ] 点击 overlay 控件，焦点是否保持在主窗口
- [ ] 点击视频区域，事件是否穿透到主窗口
- [ ] 切换到其他应用，overlay 是否正确处理 z-order

---

**报告日期**：2026-06-23  
**执行人**：Claude Code  
**状态**：✅ Step 3 核心组件完成，等待完整集成  
**下一步**：完成 Step 3 集成 或 开始 Step 4
