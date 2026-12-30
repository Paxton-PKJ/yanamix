# MediaMP 集成说明（Windows mpv Render API 后端）

> 以下为早期集成记录。现行后端、制品来源和升级兼容规则见[统一播放器后端决定](../adr/822701f8-ee64-44fa-8934-ef0e9ee45cbb-mediamp-platform-players.md)。本文中的版本、双后端切换和外部 DLL 操作已退役。

本文档记录 Yanamix 接入 MediaMP（`org.openani.mediamp`）mpv Render API 后端的完整方式：依赖接入、
初始化流程、渲染与主窗口的绑定关系、生命周期管理、UI 状态映射、平台选择机制、升级步骤与已知问题。

## 1. 依赖接入方式

- **来源**：Maven Central 官方发布物（不使用 composite build，不复制 MediaMP 源码）。
- **版本**：`0.3.0`，集中管理于 `gradle/libs.versions.toml`：

  ```toml
  [versions]
  mediamp = "0.3.0"

  [libraries]
  mediamp-api = { module = "org.openani.mediamp:mediamp-api", version.ref = "mediamp" }
  mediamp-mpv = { module = "org.openani.mediamp:mediamp-mpv", version.ref = "mediamp" }
  mediamp-mpv-runtime-windows-x64 = { module = "org.openani.mediamp:mediamp-mpv-runtime-windows-x64", version.ref = "mediamp" }
  ```

- **依赖落点**（遵守 `docs/01-initial-project-structure.md` 边界条款：MediaMP import 只出现在
  `video-player-backend-mediamp` 模块）：
  - `shared/video-player/video-player-backend-mediamp`：`desktopMain` 依赖 `mediamp-api` + `mediamp-mpv`。
  - `app/desktop`：`runtimeOnly(mediamp-mpv-runtime-windows-x64)`（native DLL 运行时 jar）。
- **许可**：`mediamp-api`/`mediamp-mpv`/runtime jar 的 POM 声明均为 **GPLv3**（源码文件头为 Apache-2.0，
  以 POM 分发声明为准）。runtime jar 含 GPL 全量 FFmpeg/libmpv 构建产物。分发 Yanamix 时需按 GPLv3
  合规处理（当前阶段为本机开发运行，不阻塞）。

## 2. MediaMP 版本 / 提交

- Maven Central `org.openani.mediamp:*:0.3.0`（2026-08-09 发布）。0.3.0 相对 0.2.0 是**破坏性**升级：
  播放状态模型重构（上游 playback-state v2）+ 官方 runtime 解码白名单大幅放宽，详见 ADR-0047。
- 本地参考 checkout：`D:\code\mediamp`。**注意该 checkout 的 `version.name` 为 `0.3.1-dev`，领先于
  已发布的 0.3.0**；判断「已发布版本实际支持什么」时以制品为准，不以该源码树为准（runtime 的完整
  FFmpeg configure 命令行内嵌在 `avcodec-*.dll` 中，可直接读出）。
- 构建基线：Kotlin 2.3.10 / CMP 1.10.1 / coroutines 1.10.2 / JNA 5.13。Yanamix 侧为 Kotlin 2.3.21 /
  CMP 1.11.1（Skiko 0.144.6）/ coroutines 1.11.0 / JNA 5.15，向上兼容；已验证 Skiko 0.144.6 中
  MediaMP 反射依赖的 `Direct3DRedrawer.device`、`contextHandler`、`ContextHandler.context` 字段与
  native `DirectXDevice` 9 槽结构布局全部保持不变。
- 0.3.0 起 `mediamp-mpv-desktop` 的 POM 直接依赖 `kotlinx-coroutines-swing`，因此 `Dispatchers.Main`
  在桌面 JVM 上解析为 Swing EDT——这是 v2 状态机的默认确认线程（见 §5）。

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
- **换集**：原地 `load()`（ADR-0029），player/surface/全屏状态不重建。0.3.0 起起播位置与播放意图
  都作为 `setMediaData(playWhenReady, startPositionMillis)` 的参数随 open 原生下发（无帧 0 闪现），
  适配器不再手写 mpv `start` 选项、也不再在 load 后补一次 resume。
- **进出播放页**：`DesktopComposeCanvasPlayerContent` 卸载时 `BindPlayerSurfaceRequest` 的
  `onDispose` unbind surface；`MpvMediampPlayerSurface` 的 `DisposableEffect` 释放 surface ring
  （native 渲染线程降为 drain 模式）。再次进入重新 bind——多次进出无泄漏。
- **释放**：`PlayerRoute` dispose 时 `release()` → 适配器在 `Dispatchers.IO` 调 `mediamp.close()`。
  0.3.0 起 `close()` 提交 Released 后把 native 拆除交给自己的后台线程（上游 spec §4，避免 mpv 事件
  线程 join 卡住 UI 线程），且可从任意线程调用、幂等。释放后任何操作显式失败（InvalidState），不静默成功。
- **退出响应与详情刷新**：退出操作先清 route、立即启动 Compose 滑出动画；session close 与 player release
  仍在 `NonCancellable finally` 完成，不让服务端 stop/report IO 阻塞 UI。下层详情 Holder 收到播放进度 dirty
  后保留现有 Content 做后台重读，不再闪回整页 Loading。见 ADR-0003 / 对应 fix report。
- **线程模型**：MediaMP 0.3.0 起把状态机固定在构造时给定的 `mainDispatcher`（桌面默认
  `Dispatchers.Main` = Swing EDT）并**强制校验**：`play/pause/stopPlayback/seekTo` 与
  `PlaybackSpeed.set` 必须在该线程调用，否则抛 `IllegalStateException`；`setMediaData` 与 `close`
  允许任意线程。适配器用 `onMachineThread { }` 统一把宿主命令切过去，因此该约束**不外泄到
  `video-player-api` 与宿主**。`release` 的阻塞 native 拆除仍切 IO 线程；MediaMP 流观察在适配器
  `Default` 域，UI 经 SharedFlow（replay=32）收敛。Native mpv 事件线程只回调 MediaMP 内部监听器，
  不进入 Yanamix 代码。
  - **测试环境例外**：无窗口进程中 AWT 会在事件队列空闲时终止 EventDispatchThread、下次派发再新建，
    线程身份改变会让上述校验失败。因此 desktopTest 经 `windowsMediampTestFactory()` 传入独占单线程
    调度器（MediaMP spec §4 明确支持该构造参数覆盖），生产路径仍用默认 `Dispatchers.Main`。

## 6. 播放器 UI 状态与 MediaMP 状态的映射关系

MediaMP 0.3.0（playback-state v2）的状态是 `PlayerState(mediaStatus, playWhenReady, isBuffering)`
三正交轴的原子快照，Yanamix 的 `PlayerState` 是单枚举，映射如下：

| MediaMP `mediaStatus`（+ 轴） | Yanamix `PlayerState` | 说明 |
|---|---|---|
| `Idle` | `Idle` | 装载窗口内不直译（见下方注） |
| `Opening` | `Loading` | `setMediaData` 进行中 |
| `Ready` + `isBuffering` | `Buffering` | 缓冲是正交轴，暂停时也可表达 |
| `Ready` + `playWhenReady` | `Playing` | |
| `Ready` + 非上述 | `Paused` | |
| `Ended` | `Completed` + `PlaybackCompleted` 事件 | 仅自然播完；事件来自 `PlaybackEvent.MediaEnded` |
| `Error` | `Error` + `ErrorOccurred` | 错误原因来自 `PlaybackException.code/message` |
| `Released` | `Released` | |
| （`stopPlayback()` 命令路径） | `Stopped` | v2 的 stop 回到 `Idle`，Stopped 由命令路径直接给出 |

> 装载窗口注：v2 换集会先经 `Idle` 再进 `Opening`，直译会让 UI 在换集瞬间闪一次「未装载」。适配器用
> `loadInProgress` 标志在装载期间屏蔽这两个状态的直译，统一由命令路径给出 `Loading` → 终态。

事件映射：
- `currentPositionMillis` → `PositionChanged`（装载期间不外发；duration 取 `mediaProperties.value`，
  **0.3.0 起 `durationMillis` 为 `Long?`**，未定型时回退 `PlayerMedia.duration`）。
- 本次装载的首个位置事件 → `FirstFrameRendered`（MediaMP 占用 native 事件监听/渲染回调两个单槽，
  playback-restart 不可直接订阅；time-pos 只在真实解码后推送，最多晚一帧）+ 外挂字幕 `sub-add`
  注入锚点（per-file 命令须在 file-loaded 后执行）。
- `PlaybackEvent.SeekCompleted` → `SeekCompleted`（0.3.0 起由上游原生事件转发，**不再轮询 mpv
  `seeking` 属性**）。
- `PlaybackEvent.MediaEnded` → `PlaybackCompleted`；`PlaybackEvent.ErrorOccurred` → `ErrorOccurred`；
  `PlaybackEvent.ExternalPlayWhenReadyChanged` → 同步适配器的播放意图（避免下次原地换集按陈旧意图续播）。
- `PlaybackSpeed.valueFlow` → `SpeedChanged`；`state.isBuffering` → `BufferingChanged`
  （0.3.0 起 `Buffering.isBuffering` feature 已废弃并转发到该轴，适配器直接消费 state）。
  `cache-speed` 以 1s 周期持续采样（MediaMP 占用事件监听单槽，属性变更事件无法送达适配器），因此启用
  缓冲速度显示时在非缓冲态也保留常驻速率。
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
2. **确认是否为破坏性升级**：读上游 `docs/playback-state-v2.md` 一类的 normative 规范与已发布制品，
   不要只看能否编译——上游会保留 deprecated API，**语义变化可以在编译通过的情况下静默生效**
   （0.2.0→0.3.0 即如此：`stopPlayback` 的派生状态由 FINISHED 变为 CREATED）。
3. 核对 Yanamix 当前 CMP 对应的 Skiko 版本与新 MediaMP 的反射/布局兼容性（重点：
   `Direct3DRedrawer.device`/`contextHandler` 字段、native `DirectXDevice` 结构——MediaMP 侧有
   双槽一致 + QueryInterface 校验，不匹配时视频黑屏并落日志，不崩溃）。
4. **核对 runtime 解码能力是否变化**：以已发布制品为准（`avcodec-*.dll` 内嵌完整 FFmpeg configure
   命令行，`strings` 可读；`avformat-*.dll` 可查 demuxer long name），据此同步
   `mediampWindowsCapabilities()`。`MediampRuntimeDecoderMatrixTest` 会用真实加载的 libmpv
   （`decoder-list` / `demuxer-lavf-list`）核对申报与实际一致——**能力放宽必须先有 runtime 支持**，
   否则 Emby 会 direct play 后静默解码失败。
5. 跑 `:shared:video-player:video-player-backend-mediamp:allTests`（含真实 native 冒烟 +
   lavfi 合成源播放回路 + runtime 解码矩阵）与 `:datasource:emby:allTests`（能力→DeviceProfile 链）。
6. 真机验证一次进出播放页 / 换集 / 全屏 / resize；若能力申报有变，另需验证对应编码的 direct play。

## 10. 已知兼容性问题与限制

- **~~runtime 解码器裁剪~~（已废弃 / Superseded，MediaMP 0.3.0 起不再成立）**：0.2.0 的官方 FFmpeg
  构建为白名单裁剪版，音频仅 aac/opus/mp3/flac，无 ac3/eac3/dts，实测 eac3 direct play
  「Failed to initialize a decoder for codec 'eac3'」无声，只能靠如实申报让服务端转码规避。
  **0.3.0 起该限制解除**：runtime 升级到 FFmpeg 8（avcodec-62），已启用 ac3/eac3/dca(DTS)/truehd/
  vorbis/alac 音频、mpeg2video/vc1 视频与 avi/asf/rm 容器，`mediampWindowsCapabilities()` 已相应放宽
  （见 ADR-0047）。**真机已验证 E-AC-3 音轨正常播放（2026-08-10）**，即原先无声的那一项；其余新增
  申报编码的 direct play 逐项验收见 `docs/stage-follow-ups.md`。**flv demuxer 仍未启用**，故不申报
  Flv；RM/RMVB 虽被 runtime 支持，但 Yanamix 能力枚举暂无对应项。原根因分析与验收矩阵见
  [`research-report-windows-codec-container-capability.md`](research-report-windows-codec-container-capability.md)
  （其 §3.3 能力放宽次序约束与 §7 验收矩阵继续有效，结论性章节已随 0.3.0 失效）。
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
