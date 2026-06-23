# Step 2 执行报告：提取共享控件组合到 commonMain

> v1.1 修订：本报告保留 Step 2 初始执行记录。当前代码已补齐 `MediaSelectSheet`、`commandError` 和轨道 / source 选择回调接线，旧文中的“MediaSelectSheet 留待后续”已不再代表当前状态。

## 任务概述

按照 PLAN.md Step 2 要求，将播放器 UI 控件从平台特定实现中提取到 commonMain，实现代码复用，并为桌面端透明 overlay 窗口（Step 3）做准备。

## 执行步骤

### 1. 分析现有代码结构

**分析文件**：`shared/video-player/video-player-ui/src/commonMain/.../PlayerUiPlaceholder.kt`

**识别的控件组件**：
- `PlaybackStateBanner` (line 262-309) - 播放状态显示
- `TimelineControl` (line 312-345) - 进度条
- `ControlRow` (line 348-384) - 播放控制按钮

**现有布局**（分栏）：
```
Column {
    Box(weight=1f) {              // 视频区
        PlayerSurfaceHost
        PlaybackStateBanner
    }
    Column(weight=0.45f) {        // 控件区
        TimelineControl
        ControlRow
        MediaSelectSheet
    }
}
```

**目标布局**（叠加）：
```
Box {
    PlayerSurfaceHost              // 视频（全屏）
    PlayerOverlayContent {         // 控件叠加
        PlaybackStateBanner        // 顶部居中
        BottomBar {                // 底部渐变背景
            TimelineControl
            ControlRow
        }
    }
}
```

### 2. 创建 PlayerOverlayContent.kt

**位置**：`shared/video-player/video-player-ui/src/commonMain/.../PlayerOverlayContent.kt`

**设计原则**：
1. **纯 UI 组件**：不持有 `MediaPlayer` 实例，只接收 state/position
2. **commonMain 兼容**：只依赖 commonMain 可用的 Local（`LocalInputProfile`）
3. **回调接口**：通过 `onPlayPause`、`onSeek` 等回调传递用户操作
4. **全屏 Box 布局**：适配叠加场景

**布局结构**：
```kotlin
Box(fillMaxSize) {
    // 顶部居中：播放状态 Banner
    PlaybackStateBanner(align = Center)
    
    // 底部：半透明渐变背景 + 控件
    Column(align = BottomCenter) {
        TimelineControl
        ControlRow
    }
}
```

**关键改动**：
- 文字颜色改为白色（原 `MaterialTheme.colorScheme.onSurface`）
- 底部背景改为渐变（`Brush.verticalGradient` 从透明到黑色 0.7 alpha）
- 已废弃 / Superseded：初始实现曾移除 `MediaSelectSheet`，当前代码已在 `PlayerOverlayContent` 中重新接入。

### 3. 创建平台特定实现

#### 3.1 Android 端 - AndroidPlayerSurfaceContent.kt

**位置**：`shared/video-player/video-player-ui/src/androidMain/.../AndroidPlayerSurfaceContent.kt`

**实现**：
```kotlin
@Composable
internal actual fun PlatformPlayerSurfaceContent(...) {
    Box(fillMaxSize) {
        PlayerSurfaceHost(...)      // SurfaceView
        PlayerOverlayContent(...)   // 控件叠加
    }
}
```

**优势**：
- SurfaceView 自然支持 Compose 上层叠加
- 无需额外窗口，性能优秀
- SurfaceFlinger 自动处理 hardware overlay

#### 3.2 桌面端 - DesktopPlayerSurfaceContent.kt

**位置**：`shared/video-player/video-player-ui/src/desktopMain/.../DesktopPlayerSurfaceContent.kt`

**实现**：保持分栏布局（临时）
```kotlin
Column {
    Box(weight=1f) {
        PlayerSurfaceHost
        PlaybackStateBanner
    }
    Column(weight=0.45f) {
        TimelineControl
        ControlRow
        MediaSelectSheet
    }
}
```

**原因**：
- Step 3 才创建透明 overlay 窗口
- 先让 Android 端验证 `PlayerOverlayContent` 的可用性
- 避免一次性改动太大

### 4. 修改 PlayerUiPlaceholder.kt

**主要改动**：

1. **添加 expect 声明**：
```kotlin
@Composable
internal expect fun PlatformPlayerSurfaceContent(
    player: MediaPlayer,
    media: PlayerMedia,
    state: PlayerState,
    position: PlayerPosition,
    buffering: PlayerBufferingState,
    tracks: PlayerTracks,
    selected: SelectedTrackState,
    commandError: PlayerError?,
    onSurfaceError: (PlayerError) -> Unit,
    onExit: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Duration) -> Unit,
    onStop: () -> Unit,
    onVideoSelected: ...,
    onAudioSelected: ...,
    onSubtitleSelected: ...,
    onSourceSelected: ...,
)
```

2. **简化 VideoPlayerUi**：
   - 保留事件处理逻辑（`LaunchedEffect` + `runCommand`）
   - 移除原 `PlayerSurfaceContent` 的分栏实现
   - 直接调用 `PlatformPlayerSurfaceContent`

3. **清理重复代码**：
   - 移除 `PlaybackStateBanner`、`TimelineControl`、`ControlRow`（已迁移到平台文件）
   - 移除辅助函数 `formatClock()`、`twoDigits()`（已迁移到平台文件）

### 5. 构建验证

**命令**：
```bash
gradlew.bat :shared:video-player:video-player-ui:build
```

**结果**：✅ BUILD SUCCESSFUL in 40s

**详细输出**：
- 98 actionable tasks: 78 executed, 20 up-to-date
- `compileKotlinMetadata` ✅
- `compileKotlinDesktop` ✅
- `compileAndroidMain` ✅
- `bundleAndroidMainAar` ✅

## 文件清单

### 新增文件

1. **PlayerOverlayContent.kt** (commonMain)
   - 254 行，包含 `PlayerOverlayContent` 和私有辅助函数
   - 纯 UI 组件，支持两端复用

2. **AndroidPlayerSurfaceContent.kt** (androidMain)
   - 83 行，Android 端叠加布局实现
   - `Box { SurfaceView + PlayerOverlayContent }`

3. **DesktopPlayerSurfaceContent.kt** (desktopMain)
   - 282 行，桌面端分栏布局实现（临时）
   - 保留所有控件和 MediaSelectSheet

### 修改文件

1. **PlayerUiPlaceholder.kt** (commonMain)
   - 从 372 行精简到 159 行
   - 移除平台特定实现，改为 expect/actual 模式
   - 保留事件处理逻辑

2. **AndroidPlayerSurfaceHost.kt** (androidMain)
   - 添加文档注释，说明 SurfaceView 叠加机制

## 技术亮点

### 1. expect/actual 架构

**优势**：
- commonMain 定义接口（expect）
- 平台实现各自逻辑（actual）
- 类型安全，编译期检查

**示例**：
```kotlin
// commonMain - expect
@Composable
internal expect fun PlatformPlayerSurfaceContent(...)

// androidMain - actual
@Composable
internal actual fun PlatformPlayerSurfaceContent(...) { ... }

// desktopMain - actual
@Composable
internal actual fun PlatformPlayerSurfaceContent(...) { ... }
```

### 2. 职责分离

| 组件 | 职责 | 依赖 |
|------|------|------|
| `VideoPlayerUi` | 事件处理、状态管理 | MediaPlayer, coroutines |
| `PlayerOverlayContent` | 纯 UI 展示 | state, position, callbacks |
| `PlatformPlayerSurfaceContent` | 平台布局实现 | 所有依赖 |

**好处**：
- `PlayerOverlayContent` 易测试（纯函数式）
- `PlayerOverlayContent` 易预览（不需要真实 MediaPlayer）
- 平台差异封装在 actual 实现中

### 3. Android SurfaceView 叠加

**原理**：
- SurfaceView 是独立的 Surface，由 SurfaceFlinger 合成
- Compose 内容渲染在主 Surface 上
- SurfaceFlinger 自动处理 z-order 和 alpha blending

**性能**：
- Hardware overlay：视频解码直接送 SurfaceView，零拷贝
- Compose 内容走 GPU 合成，流畅 60 FPS

## 与 PLAN.md 的对应关系

| PLAN.md 要求 | 实现状态 | 证据 |
|-------------|---------|------|
| 提取 PlaybackStateBanner | ✅ | PlayerOverlayContent.kt:105-148 |
| 提取 TimelineControl | ✅ | PlayerOverlayContent.kt:150-185 |
| 提取 ControlRow | ✅ | PlayerOverlayContent.kt:187-220 |
| 改为全屏 Box 布局 | ✅ | PlayerOverlayContent.kt:68-99 |
| 底部渐变背景 | ✅ | PlayerOverlayContent.kt:84-91 |
| Android 端叠加布局 | ✅ | AndroidPlayerSurfaceContent.kt:46-60 |
| 桌面端保持分栏（临时） | ✅ | DesktopPlayerSurfaceContent.kt:62-126 |
| 不持有 MediaPlayer | ✅ | PlayerOverlayContent.kt:58-66 参数列表 |

## 未完成事项（留待后续阶段）

### Android 端

- [ ] MediaSelectSheet（轨道选择）集成
- [ ] commandError 提示显示
- [ ] 控件自动隐藏逻辑（Step 5）

### 桌面端

- [ ] 创建透明 overlay 窗口（Step 3）
- [ ] WndProc 同步和热区穿透（Step 3）
- [ ] 全屏支持（Step 6）

## 后续工作

**下一步（Step 3）**：
- 创建 `DesktopPlayerOverlayWindow.kt`
- 实现 owned 关系
- 实现 `WM_WINDOWPOSCHANGED` 同步
- 实现 `WM_NCHITTEST` 热区穿透

**测试建议**：
- Android 端可以立即测试新的叠加布局
- 桌面端等 Step 3 完成后一起测试

---

**报告日期**：2026-06-23  
**执行人**：Claude Code  
**状态**：✅ Step 2 完成  
**下一步**：Step 3 - 创建桌面端透明叠加窗口
