# MediaMP 集成说明（Windows mpv Render API 后端）

本文档记录 Yanamix 接入 MediaMP（`org.openani.mediamp`）mpv Render API 后端的完整方式：依赖接入、
初始化流程、渲染与主窗口的绑定关系、生命周期管理、UI 状态映射、平台选择机制、升级步骤与已知问题。

## 1. 依赖接入方式

- **来源**：Maven Central 官方发布物（不使用 composite build，不复制 MediaMP 源码）。
- **版本**：`0.2.0`，集中管理于 `gradle/libs.versions.toml`：

  ```toml
  [versions]
  mediamp = "0.2.0"

  [libraries]
  mediamp-api = { module = "org.openani.mediamp:mediamp-api", version.ref = "mediamp" }
  mediamp-mpv = { module = "org.openani.mediamp:mediamp-mpv", version.ref = "mediamp" }
  mediamp-mpv-runtime-windows-x64 = { module = "org.openani.mediamp:mediamp-mpv-runtime-windows-x64", version.ref = "mediamp" }
  ```

- **依赖落点**（遵守 `docs/01-initial-project-structure.md` 边界条款：MediaMP import 只出现在
  `video-player-backend-mediamp` 模块）：
  - `shared/video-player/video-player-backend-mediamp`：`desktopMain` 依赖 `mediamp-api` + `mediamp-mpv`。
  - `app/desktop`：`runtimeOnly(mediamp-mpv-runtime-windows-x64)`（native DLL 运行时 jar）。
- **对照校验**：发布 sources jar 与本地参考源码 `D:\code\mediamp`（`version.name=0.1.13-local-2` 过渡
  worktree）经逐文件 diff **完全一致**，故直接采用官方发布物；MediaMP 源码零修改（`mediamp-required-changes.md`
  无需创建）。
- **许可**：`mediamp-api`/`mediamp-mpv`/runtime jar 的 POM 声明均为 **GPLv3**（源码文件头为 Apache-2.0，
  以 POM 分发声明为准）。runtime jar 含 GPL 全量 FFmpeg/libmpv 构建产物。分发 Yanamix 时需按 GPLv3
  合规处理（当前阶段为本机开发运行，不阻塞）。

## 2. MediaMP 版本 / 提交

- Maven Central `org.openani.mediamp:*:0.2.0`（2026-04 后发布，含 Windows D3D11 surface-ring 渲染路径）。
- 本地参考 checkout：`D:\code\mediamp`（无 .git，内容与 0.2.0 sources 逐字节一致）。
- 构建基线：Kotlin 2.3.10 / CMP 1.10.1 / coroutines 1.10.2 / JNA 5.13。Yanamix 侧为 Kotlin 2.3.21 /
  CMP 1.11.1（Skiko 0.144.6）/ coroutines 1.11.0 / JNA 5.15，向上兼容；已验证 Skiko 0.144.6 中
  MediaMP 反射依赖的 `Direct3DRedrawer.device`、`contextHandler`、`ContextHandler.context` 字段与
  native `DirectXDevice` 9 槽结构布局全部保持不变。

## 3. 初始化流程

1. `app/desktop/main.kt`（后端选择唯一装配点）按 `-Dyanamix.player.backend`（默认 `mediamp`）装配
   `mediampPlayerBackendModule()`（Koin，绑定 `MediaPlayerFactory`）。
2. `WindowsMediampMediaPlayerFactory.createPlayer()`（`Dispatchers.IO`）：
   - 一次性安装 `MPVHandle.setLogHandler` 日志桥（mpv/JNI/mediamp Kotlin 三源统一到
     `System.err` 的 `[Yanamix mediamp]` 前缀；V/DEBUG/TRACE 级别不输出——仅冗长度过滤）。
   - 构造 `MpvMediampPlayer(context=Any(), EmptyCoroutineContext)`。首个实例创建时 MediaMP 的
     `LibraryLoader` 走**零配置路径**：从 classpath 的 runtime jar（`mpv-natives-windows-x64.txt`
     清单）解包全部 DLL 到临时目录并 `System.load`（`SetDllDirectoryW` 保证依赖解析）。
   - MediaMP 内部完成 `mpv_create` + 选项配置（`vo=libmpv`、`ao=wasapi`、`hwdec=auto`、HDR→SDR
     tone-mapping 等）+ `mpv_initialize` + D3D11 render context 创建（native 渲染线程启动）。
3. 适配器 `DesktopMediampMediaPlayer` 包装 `MpvMediampPlayer`，实现 Yanamix `MediaPlayer` 接口。

## 4. Render API 与主窗口的绑定方式

- **渲染管线**（MediaMP 内部，`render_d3d11.cpp` + `MpvSurfaceRing`）：native 渲染线程驱动 libmpv
  D3D11 Render API，把视频帧写入三缓冲共享纹理环（NT shared handle）；每个纹理同时在 Skiko 的
  D3D12 设备上打开为 `ID3D12Resource`。Compose 端 `MpvMediampPlayerSurface` Composable 经反射读取
  当前窗口 SkiaLayer 的 `Direct3DRedrawer`（设备指针 + DirectContext），将最新帧包装为 Skia GPU
  纹理图像，直接 `nativeCanvas.drawImageRect` 画进 Compose 场景——零 CPU 拷贝，视频就是主窗口
  Compose 树内的普通 draw call。
- **Yanamix 侧绑定**：`MediampVideoSurface(player, modifier)`（backend-mediamp 模块的公开
  Composable）由 `main.kt` 经 `playerVideoSurface` 参数注入 `YanamixApp` → `AppShell` →
  `PlayerRoute` → `VideoPlayerUi` → `PlatformPlayerSurfaceContent`（与 danmakuContent 同一注入模式，
  `video-player-ui` 保持零后端依赖）。
- **surface 协议**：desktop `PlatformPlayerSurfaceContent` 检测
  `capabilities.surfaceCapabilities.renderPaths` 含 `ComposeCanvas` 且注入非空时，走
  `DesktopComposeCanvasPlayerContent`：进入组合即以标记 surface
  `DesktopComposeCanvasPlayerSurface`（api 模块 desktopMain 新增）执行 `bindSurface` → 触发既有
  `SurfaceChanged → autoplay` 链；离开组合 unbind。视频画布的真实渲染绑定由
  `MpvMediampPlayerSurface` 自身的组合生命周期完成（`DisposableEffect` 创建/释放 surface ring）。
- **窗口尺寸 / DPI / resize**：`MpvMediampPlayerSurface` 内部以物理像素跟踪画布尺寸。Windows 手动拖边
  的 `WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE` 期间，Yanamix 暂时卸载 MediaMP GPU surface ring、由播放器
  既有黑底承接，结束后重新挂载；播放/音频不停。该事件门控避免 D3D11 shared texture 与 Skiko D3D12
  swapchain 在每个边框帧同时重配，不含固定 settle 超时。
- **全屏 / 最小化**：MediaMP 使用主窗口专用 `WindowsComposeFullscreenController` 做非独占无边框铺满：
  保存完整 `WINDOWPLACEMENT`/style，以 `SetWindowPos` 铺满当前显示器，退出原样恢复（含 Maximized）。
  不再使用 `WindowPlacement.Fullscreen/Floating`，也不复用 mpv child Canvas reparent 控制器。最小化/恢复
  仍由窗口系统与 Skiko 自然处理。

## 5. 生命周期管理

- **创建**：`PlayerRoute` 的 `LaunchedEffect(Unit)` 调 `playerFactory.createPlayer()`（一次）。
- **换集**：原地 `load()`（ADR-0029），player/surface/全屏状态不重建。适配器把
  `startPosition` 折入 mpv `start` 选项（loadfile 前写入，无帧 0 闪现），装载后按 `desiredPlaying`
  意图自动续播。
- **进出播放页**：`DesktopComposeCanvasPlayerContent` 卸载时 `BindPlayerSurfaceRequest` 的
  `onDispose` unbind surface；`MpvMediampPlayerSurface` 的 `DisposableEffect` 释放 surface ring
  （native 渲染线程降为 drain 模式）。再次进入重新 bind——多次进出无泄漏。
- **释放**：`PlayerRoute` dispose 时 `release()` → 适配器在 `Dispatchers.IO` 调 `mediamp.close()`
  （`stop` + `mpv_terminate_destroy` + native handle 释放，AtomicLong claim 保证只释放一次），
  随后取消适配器协程域。释放后任何操作显式失败（InvalidState），不静默成功。
- **退出响应与详情刷新**：退出操作先清 route、立即启动 Compose 滑出动画；session close 与 player release
  仍在 `NonCancellable finally` 完成，不让服务端 stop/report IO 阻塞 UI。下层详情 Holder 收到播放进度 dirty
  后保留现有 Content 做后台重读，不再闪回整页 Loading。见 ADR-0003 / 对应 fix report。
- **线程模型**：命令走宿主主线程协程（MediaMP 桌面端要求单线程调用，满足）；`release` 的阻塞
  native 拆除切 IO 线程；MediaMP 流观察在适配器 `Default` 域，UI 经 SharedFlow（replay=32）收敛。
  Native mpv 事件线程只回调 MediaMP 内部监听器，不进入 Yanamix 代码。

## 6. 播放器 UI 状态与 MediaMP 状态的映射关系

| MediaMP `PlaybackState` | Yanamix `PlayerState` | 说明 |
|---|---|---|
| `CREATED` | `Idle` | 初始态 |
| （`setMediaData` 完成） | `Loading` → `Ready` | 适配器命令路径主动发出 |
| `PLAYING` | `Playing` | |
| `PAUSED` | `Paused` | |
| `PAUSED_BUFFERING` | `Buffering` | `Buffering` feature 同步发 `BufferingChanged` |
| `FINISHED`（stop 请求中） | `Stopped` | 适配器 `stopRequested` 标志区分 |
| `FINISHED`（自然 EOF） | `Completed` + `PlaybackCompleted` 事件 | |
| `FINISHED`（装载中） | 不外发 | `setMediaData` 内部换源产物 |
| `ERROR` | `Error` + `ErrorOccurred` | |
| `DESTROYED` | `Released` | |

事件映射：
- `currentPositionMillis` → `PositionChanged`（本次 load 的 loadfile 已下发后才转发；duration 取
  `mediaProperties`，未定型时回退 `PlayerMedia.duration`）。
- 本 epoch 首个位置事件 → `FirstFrameRendered`（MediaMP 占用 native 事件监听/渲染回调两个单槽，
  playback-restart 不可直接订阅；time-pos 只在真实解码后推送，最多晚一帧）+ 外挂字幕 `sub-add`
  注入锚点（per-file 命令须在 file-loaded 后执行）。
- `PlaybackSpeed.valueFlow` → `SpeedChanged`；`Buffering.isBuffering` 与 mpv `seeking` → `BufferingChanged`。
  `cache-speed` 以 1s 周期持续采样（MediaMP 占用事件监听单槽，属性变更事件无法送达适配器），因此启用
  缓冲速度显示时在非缓冲态也保留常驻速率；seek 监视没有固定失败超时，按 generation 随新 seek/load/release 失效。
- 轨道/清晰度：沿用 datasource id 纪律（ADR-0023）——UI/事件边界全程 datasource id，mpv 序数仅在
  `aid/vid/sid` 写入点换算（数字 id 按流索引排序得 1-based 序数）。轨道快照来自 Emby 的
  `PlayerMedia`（与 backend-mpv 相同的信息源），不读 MediaMP 的 `MediaMetadata`（其 track 列表
  基于 mpv track-list，id 体系不同）。
- 统计层：`toggleStatsOverlay` 经 `MPVHandle` 写 `osd-msg1` 模板 + `osd-font-size`（复用
  backend-mpv 的 Lua-free 方案；MediaMP runtime 同样 `-Dlua=disabled`）。

## 7. 平台选择机制（其他平台如何接入）

- `mediampPlayerBackendModule()`（commonMain）经 `platformMediampMediaPlayerFactory()` expect/actual
  解析平台工厂：
  - `desktopMain` actual：Windows → `WindowsMediampMediaPlayerFactory`；其余桌面 OS → 占位工厂
    （capabilities 全关、操作显式报错）。
  - `androidMain` actual：占位工厂（Android 维持 mpv 后端）。
- **新平台接入步骤**（公共架构不变）：
  1. 在对应 actual 分支返回真实工厂（macOS/Linux 可直接复用 `MpvMediampPlayer`——MediaMP 已有
     Metal/GLX 渲染路径）。
  2. `app/<platform>` 增加对应 runtime 依赖（如 `mediamp-mpv-runtime-macos-arm64`）。
  3. 平台入口注入 `MediampVideoSurface` 与后端 module（桌面已就绪，仅 Windows 判断需放宽）。

## 8. 后端切换（新旧共存）

### 8.1 应用内切换（主入口）

- 桌面「设置 → 播放器」子页提供后端单选（MediaMP / mpv），默认 MediaMP；选择持久化于
  `SettingsStore` 键 `player.backend`（`RealPlayerBackendSettingsRepository`）。
- **生效语义：下次进入播放页时生效**，不热替换正在播放的实例。原因：播放器实例本就在进入播放页时
  由 `PlayerRoute` 的 `LaunchedEffect(Unit)` 创建；`SettingsDrivenMediaPlayerFactory`（`app/desktop`
  装配的委托工厂）在每次 `createPlayer()` 读取当前设置并委托对应后端工厂。子页文案已明示该语义。
- 装配要点（`app/desktop/main.kt`）：
  - 委托工厂持有 mediamp + mpv 两个真实工厂；`createPlayer()` 按持久化设置（或调试覆盖）委托，
    并经 `onBackendActivated` 回写「当前活跃后端」供全屏策略/诊断分流。
  - `capabilities`（Emby 协商 profile 来源）在**首个播放器创建前**跟随设置；创建后固定为最近一次
    创建所用后端，直到下次 `createPlayer` 重读——保证换集（同一实例 prepare+load）的协商 profile 与
    正在使用的后端一致。
  - `MediampVideoSurface` 恒注入：桌面播放器 UI 按 `player.capabilities.renderPaths` 分流，mediamp
    （ComposeCanvas）才调用它、mpv（DesktopChildWindow）走 `--wid` + Overlay 路径不调用它。
  - 全屏按活跃后端分流：mediamp 使用主窗口非独占无边框控制器，mpv 维持
    `Win32PlayerFullscreenController` 的 child Canvas + overlay reparent 路径。
- 该子页仅桌面注册入口（Android/TV 后端固定，主页整行隐藏）。

### 8.2 调试覆盖（逃生口）

- `-Dyanamix.player.backend=mpv|mediamp`（run 任务经 `-P` 透传）显式指定时**优先于应用内设置**，
  用于快速定位；未指定（默认）走应用内设置。
- 启动日志 `[Yanamix] player backend override = ...` 播报是否存在覆盖。
- 旧后端 `video-player-backend-mpv` 代码零修改，编译、测试、运行路径完整保留。
- 两套 libmpv DLL（MediaMP runtime jar 解包版 / Paxton-PKJ zip 解包版）互不冲突：单次进程只初始化
  被选后端的 native 库。

## 9. 升级 MediaMP 版本的步骤

1. 改 `gradle/libs.versions.toml` 的 `mediamp` 版本号。
2. 核对 Yanamix 当前 CMP 对应的 Skiko 版本与新 MediaMP 的反射/布局兼容性（重点：
   `Direct3DRedrawer.device`/`contextHandler` 字段、native `DirectXDevice` 结构——MediaMP 侧有
   双槽一致 + QueryInterface 校验，不匹配时视频黑屏并落日志，不崩溃）。
3. 跑 `:shared:video-player:video-player-backend-mediamp:desktopTest`（含真实 native 冒烟 +
   lavfi 合成源播放回路）。
4. 真机验证一次进出播放页 / 换集 / 全屏 / resize。

## 10. 已知兼容性问题与限制

- **runtime 解码器裁剪**：MediaMP 官方 FFmpeg 构建为白名单裁剪版（`--disable-everything` 起点）。
  音频仅 aac/opus/mp3/flac，无 **ac3/eac3/dts**；视频无 mpeg2/vc1；容器无 avi/flv/asf。
  `mediampWindowsCapabilities()` 已如实申报 → Emby 对这些编码自动转码（实测 eac3 direct play
  会「Failed to initialize a decoder for codec 'eac3'」无声，申报后由服务端转码规避）。根因、
  自构建 runtime 方案、FFmpeg component 清单与验收矩阵见
  [`research-report-windows-codec-container-capability.md`](research-report-windows-codec-container-capability.md)。
- **Skiko Direct3D flush 崩溃（一次性观察）**：一次真机会话中长时间播放 + 连续窗口 resize 后出现
  `Direct3DContextHandler_flush` `EXCEPTION_ILLEGAL_INSTRUCTION`（Skiko 0.144.6 native 层，多显卡
  环境：NVIDIA + 3 个虚拟显示适配器）。后续会话未复现。若再现，排查方向：虚拟显卡（Zako/OrayIdd/
  GameViewer）干扰 D3D12 设备选择；可用 `skiko.gpu.priority` 或禁用虚拟适配器对照。记录于
  stage-follow-ups 待长测观察。
- **交互 resize 可见门控**：为避免上述 GPU/context 重配卡死，Windows 手动拖边期间 MediaMP 视频画布
  暂时显示黑底，音频与播放继续；释放鼠标后由系统退出消息立即重新挂载。背景、测试与风险见
  `fix-report-fullscreen-window-and-resize.md`。
- **弹幕/首帧门控信号**：`FirstFrameRendered` 以本次装载首个 time-pos 近似（见 §6），比真实首帧
  最多晚一帧，对弹幕时钟与 UI 门控无可感知影响。
- **`seek` 在 READY 态**（尚未 loadfile）折入 `start` 选项而非真 seek——与装载路径同一无闪帧机制。

## 11. 相关文件

- 后端模块：`shared/video-player/video-player-backend-mediamp/`
- api 增量：`PlayerSurfaceHost.DesktopComposeCanvas` / `PlayerRenderPath.ComposeCanvas` /
  `DesktopComposeCanvasPlayerSurface`（`video-player-api`）
- UI 分流：`video-player-ui` desktopMain `DesktopPlayerSurfaceContent.kt`
  （`DesktopComposeCanvasPlayerContent` / `DesktopChildWindowPlayerContent`）
- 注入链：`main.kt` → `YanamixApp(playerVideoSurface)` → `AppShell` → `PlayerRoute(videoSurface)` →
  `VideoPlayerUi(videoSurface)` → `PlatformPlayerSurfaceContent(videoSurface)`
- 装配：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`、`app/desktop/build.gradle.kts`
- MediaMP 嵌入视口 Popup 坐标 ADR：`docs/mediamp-mpv/adr-0001-overlay-popup-window-origin.md`
- Popup / 倍速轮盘修复报告：`docs/mediamp-mpv/fix-report-overlay-popup-and-speed-wheel.md`
- 换集首帧 / seek 缓冲 / 常驻速率修复报告：`docs/mediamp-mpv/fix-report-playback-state-and-buffering.md`
- MediaMP 主窗口全屏 ADR：`docs/mediamp-mpv/adr-0002-compose-window-fullscreen-and-resize.md`
- 全屏 / 窗口恢复 / resize 修复报告：`docs/mediamp-mpv/fix-report-fullscreen-window-and-resize.md`
- 播放器退出 / 详情刷新 ADR：`docs/mediamp-mpv/adr-0003-player-exit-and-details-refresh.md`
- 播放器退出 / 详情刷新修复报告：`docs/mediamp-mpv/fix-report-player-exit-and-details-refresh.md`
