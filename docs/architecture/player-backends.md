# 播放器后端、渲染与版本契约

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["architecture/player-backends"],"sources":["docs/mediamp-mpv/mediamp-integration.md","docs/adr/0047-mediamp-0-3-0-state-v2-and-capability-widening.md","docs/mediamp-mpv/adr-0001-overlay-popup-window-origin.md","docs/mediamp-mpv/adr-0002-compose-window-fullscreen-and-resize.md","docs/mediamp-mpv/adr-0003-player-exit-and-details-refresh.md","docs/architecture/playback.md","docs/architecture/modules.md","docs/adr/cb38c635-62a3-4062-97c3-bcde345b065a-mediamp-0-5-1-windows-upgrade.md","docs/adr/b715d8c3-bf24-47cb-97b8-c07098493c16-windows-mediamp-screenshot-page-lock.md","docs/adr/78bff6cf-bdcb-49f0-a8b5-cd06210406b2-mediamp-windows-screenshot-direct-save-and-side-actions.md","docs/adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md"]} -->

本页承接旧MediaMP集成及相关决定的现行条款，旧条款以`7ee5d30b`及B4校准为基础；2026-10-09在升级分支按[0.5.1决定](../adr/cb38c635-62a3-4062-97c3-bcde345b065a-mediamp-0-5-1-windows-upgrade.md)更新版本、surface、选项、网络速率、截图与页面锁定，2026-10-11再按[截图直存与右侧入口决定](../adr/78bff6cf-bdcb-49f0-a8b5-cd06210406b2-mediamp-windows-screenshot-direct-save-and-side-actions.md)更新截图保存、入口布局与统计抑制互斥。业务prepare/load/session上报归[播放契约](playback.md)，模块依赖归[模块架构](modules.md)，Popup坐标归[弹窗](../development/ui/dialogs.md)。原实验和未决保留为历史来源，本次证据范围见[交付复审（归档索引）](../history/archive.md#source-bd70c776e9aea148ada8995be0ebe82a8b1bdb70)。

> 当前资料入口（2026-10-12）：本页引用的外部证据已收敛，逐项源/目的路由与缺失见 [外部资料归并收敛记录（归档索引）](../history/archive.md#source-fc3e638734802b67f536436e1dde415714ac46ca) 与 [restoration-manifest.json（归档索引）](../history/archive.md#source-bb183caa0987beb178a70be89e1d6e4d53014f47)：一般证据入工作树 `docs/work/8e4a6fcc-0fd0-4083-8f4e-a9bedc1eb70a-external-materials-consolidation/evidence/artifacts/`（Git 收录、随 clone；逐文件 SHA 见 evidence 根 [SHA256SUMS.txt（归档索引）](../history/archive.md#source-7a5e1f760461b1afef9587f82d9fe30a7bf97c17)），编辑前原件/旧包入 `<旧备份根>/mediamp-external-materials-8e4a6fcc-…/retained/`（外部副本仅作恢复，不是本分支阅读入口）。文中历史 T6/T7/T8/T9 绝对路径按原样保留为 provenance，不全局替换。
>
> 终局归档（2026-10-12，阶段一）：上述外部编辑前原件/旧包现亦已原字节封存进 [evidence/external-root-closure/（归档索引）](../history/archive.md#source-0c8499ecb84f6cc6dd7267a1c71f838bf8462615)（ZIP + 逐成员 SHA + 逐文件处置清单）；`<旧证据根>` 已不存在，`<旧备份根>` 仅余待用户处置的私有原件（**后续状态**：阶段三后三者均已不存在，私有/治理原件封存于工作树内 Git 忽略本地归档，见 [文档治理原件根终局闭环记录（归档索引）](../history/archive.md#source-1c936abf0920a3dba44c68ed16d1476a9d79bb8f)）。历史绝对路径仅作 provenance，不再是任何证据的必需读取入口。

## 后端选择与能力归属

- [统一播放器后端决定](../adr/822701f8-ee64-44fa-8934-ef0e9ee45cbb-mediamp-platform-players.md)取代 2026-12-29 退役准备期的双后端契约。Windows 只装配 MediaMP mpv Render API 和主窗口 Compose 画布。旧 `player.backend` 不再读取或改写，`yanamix.player.backend` 覆盖、外部 DLL 和子窗口路径均已移除。
- 桌面 `SettingsDrivenMediaPlayerFactory` 每次创建播放器时读取缓存与引擎设置。原地换集保留播放器、surface 和全屏实例，协商能力与实际后端一致。Android 手机和 TV 共用 MediaMP ExoPlayer 工厂，其他桌面平台仍明确报告不可用。
- MediaMP实现import与适配落在`video-player-backend-mediamp`；公共API与UI不依赖上游句柄/实现，app入口注入后端module和`MediampVideoSurface`。不同surface路径不能通过同一个宿主类型假装同一原生生命周期。

## 版本、制品与许可

2027-01-01 的 [Windows x64 Nightly 专项审查第 5 节](../work/fe4e281a-de2c-40cd-af3f-d8e7bebc07f4-windows-nightly-review/record.md)补充了 [MediaMP 逐制品许可声明](https://github.com/open-ani/mediamp/blob/v0.5.1/README.md#license)、DLL 来源、独立源码附件和动态替换测试，更新了下方旧分发审查的缺件状态。每次 Windows Nightly 须按实际依赖清单获得分发批准，其他渠道不继承。

- 声明及本次解析版本为Maven Central `org.openani.mediamp:*:0.5.1`，由catalog管理；backend的desktopMain依赖api/mpv，desktop app装配Windows x64 runtimeOnly，不使用聚合/Linux runtime。CMP1.12.0、Skiko0.150.1、AGP9.1.1、compileSdk37、Gradle9.3.1已在本分支构建；外部源码checkout不作为clone运行依赖。
- 0.2→0.3为状态模型和runtime能力破坏性升级，不以deprecated API仍能编译证明语义兼容。升级必须核已发布制品及对应上游normative playback-state，明确状态、事件、线程与能力差异。
- 0.5.1 api/mpv/native-loader的POM声明Apache-2.0，Windows x64 runtime声明Apache-2.0 + LGPL-2.1-or-later；0.3/0.4的GPL声明只属旧制品。经典mpv是另一来源。实际包JAR/DLL与两套FFmpeg许可函数已核，完整许可/版权、精确源码与替换材料仍缺件，见[分发审查（归档索引）](../history/archive.md#source-ee6e8bba90910080234e7d673eb90dae7116780d)；不能据POM或文件名宣布整个包通过分发验收。
- 核Skiko/CMP版本与MediaMP反射字段/DirectX结构布局，来源中曾验证的`Direct3DRedrawer.device`、`contextHandler`、native布局只是当时证据；升级不能假定所有版本始终兼容。
- 能力放宽必须先有实际runtime支持，再同步`mediampWindowsCapabilities`及Emby DeviceProfile。现有runtime矩阵只固定八decoder、两demuxer及flv检查，非Windows分支可直接不执行；测试存在或旧codec报告不证明全部能力、真实媒体或跨平台已验。
- 改版本/后端时按实际差异验证state、runtime矩阵、surface/窗口/退出及相应编码direct play。旧运行命令不是目录整理的执行步骤，不为归档重跑native或设备测试。

## 创建、渲染与线程

- Windows工厂在IO创建上游并由runtime loader从选定classpath制品解包加载native库；适配器包装为Yanamix公共MediaPlayer。后端日志桥与实际制品来源须可观测，不从另一工作树猜取不同版本native产物。
- Windows MediaMP 通过 Render API 交给 Skiko/ComposeCanvas。既有本机验证覆盖 D3D11 解码、Skia D3D12 surface 与独立 OpenGL/WGL readback，不能外推到所有 GPU、零拷贝或稳定帧率。
- ComposeCanvas分支要求实际capabilities.renderPaths及注入surface；组合内bind marker surface，离开时unbind；真实GPU ring由上游surface组合生命周期管理。API/UI不暴露native句柄。
- 当前MediaMP resize期间GPU surface保持挂载，`shouldRenderMediampVideoSurface`对两种标志都返回true；旧卸载ring/黑底门控已被后续实现替代。helper断言不证明ring始终复用、每次MOVE重配次数、GPU不卡顿或全部DPI行为。
- Windows 全屏由主窗口控制器负责，退出时恢复原窗口 placement/style。最小化、多显示器和焦点行为仍需平台证据。旧子窗口和透明覆盖层的历史经验仅适用于移除前的实现。
- 上游0.3状态机使用构造时mainDispatcher，桌面默认Swing EDT；play/pause/stop/seek及倍速命令必须切入其状态机线程。适配器内部转发线程，不把该线程约束外泄为公共API调用方必须在EDT。
- 上游文档允许setMediaData/close跨线程，native拆除可后台进行；这不是Yanamix所有操作、异常路径、幂等或零泄漏的运行证明。release路径的native工作走IO，适配器流观察与UI事件消费分别管理；native回调不得阻塞网络上报。
- 0.5.1 Windows首次setMediaData会在Opening等待实际surface，不能在load成功后才挂surface。无窗口测试仅用于创建/属性/刻意取消；装载回归使用公开ComposeWindow与MediampVideoSurface。专用单线程dispatcher仍可用于native测试，生产遵守实际mainDispatcher。真实PlayerRoute卸载取消及两实例释放已在受控业务依赖下验证，不推广到全部错误/网络上报路径。

## 状态、事件与轨道

MediaMP三轴`mediaStatus/playWhenReady/isBuffering`折叠为公共枚举，不能把单轴当真实呈现证明：

| 上游状态 | 公共状态/事件 |
|---|---|
| Idle | Idle；装载窗口不直译成闪回未装载 |
| Opening | Loading |
| Ready且buffering | Buffering，暂停期间也可表达 |
| Ready且playWhenReady | Playing |
| Ready其余 | Paused |
| Ended | Completed；自然完成事件来自MediaEnded |
| Error | Error与明确异常原因 |
| Released | Released |
| stop命令路径 | Stopped；不与自然完成混同 |

- 装载期间由命令路径维护Loading及终态，位置事件在该窗口不外发。duration尚未定型时按既有媒体duration表示缺失/回退，不把nullable数据伪成已知零。
- `FirstFrameRendered`是load窗口后首个position发射近似，并跳首次重放，不是真实present回调。旧“最多晚一帧/无感影响”未在本次测量；起播暂停、相等位置、迟到样本、真实字幕HTTP完成均不能据调用顺序保证。
- SeekCompleted由上游PlaybackEvent转发，不恢复0.2的seeking轮询/generation monitor。buffering读state轴；速率来自NetworkStats，UNKNOWN_SPEED→null，0保留0。每次成功load后订阅，下一Loading/stop/release前取消旧订阅并同步清空；release在上游close前清空，以覆盖异步Released。保留state触发及1s缓存区间/磁盘用量采样，不再直接轮询cache-speed。
- MediaEnded/Error/ExternalPlayWhenReadyChanged及倍速事件分别处理；外部播放意图变更须同步，以免下一次原地换集使用陈旧意图。
- 公共UI/事件使用datasource轨道ID；mpv序数只在aid/vid/sid写入边界换算。轨道信息来自PlayerMedia/Emby固有字段，不直接用上游mpv track-list ID替换，也不把会话URI/header/token缓存进固有轨道。
- 首帧信号后注入外挂字幕是既有顺序，不证明任意HTTP字幕已加载。sub-add 被拒发 `ActionFailed`（2026-11-04 前返回值被忽略、不留痕）。stats沿既有无Lua方案，关闭/字号等局部参数及敏感名称/URI日志边界归[日志规范](../development/logging.md)，不泛化为所有native日志已脱敏。
- MediaMP `transitionTo` 在 `stateMutex` 下完成「读旧值 → 写新值 → 发 StateChanged」：命令路径与 Default 调度器上的状态观察协程都调用它。锁序 `commandMutex → bufferingMutex → stateMutex`，本锁内不取其它锁。

## 动作失败语义

2026-11-04 按[决定 d3cb0e70](../adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md)对 mpv 公共层与 MediaMP 统一：

- **动作级**：选轨（音/字幕/视频）、外挂字幕、统计层开关、倍速、seek，以及它们和换源的前置校验（未装载、轨道/源不存在、能力不支持）。失败只返回 `PlayerResult.Failure`，不切 `PlayerState.Error`，不发 `ErrorOccurred`；UI 用命令错误提示呈现，视频不被错误页替换。截图与统计抑制原本就是这一语义。
- **异步动作失败**：引擎在 file-loaded 等异步路径发现的同类失败（mpv 引擎事件 `Error` 的 operation 属动作级；MediaMP 首帧后 sub-add 被拒）发 `PlayerEvent.ActionFailed`，公共状态不变；bridge 不上报，route 不据此作废自动续播资格。
- **致命**：装载与初始化、换源进入重载之后、play/pause/stop、surface 绑定、释放，仍为 `Error` + `ErrorOccurred`。`ErrorOccurred` 只用于致命失败，消费者可据此替换视频、作废续播。

## mpv 公共层事件模型

`MpvMediaPlayer`（Android 与经典 Windows 共用；2026-11-04 用户裁定经典 Windows `--wid` 路径及其 overlay 不再维护，本节改动只为 Android 而做、未在经典路径单独验证）：

- 引擎事件只有一个收集点：构造时在注入的 dispatcher（默认 Default，离开 native 回调线程）订阅 `MpvEngine.events`，经无状态的 `MpvEventAdapter.map(event, currentState)` 映射一次，在 `stateMutex` 下写一次状态并发进唯一事件流。route 桥、VideoPlayerUi、弹幕等收集者只读该流，不再各自映射、各自写状态。
- 事件流 replay=32；replay 是历史通知，晚订阅者拿到旧 StateChanged 不改写状态。释放后迟到的引擎事件不改写 Released。
- 公共命令经 `commandMutex` 串行；load 清空并重建装载请求的挂起窗口内，seek/选轨排队，不读到半装载状态。锁序 `commandMutex → stateMutex`。
- 事件发射不挂起（tryEmit 到 extraBufferCapacity 取最大值的 SharedFlow）：命令持锁时会发事件，UI 收集者在回调里会调用 play() 等同一把锁，挂起式发射可能成环。代价是不再背压上游：缓冲随最慢收集者消费释放，原冷流会把 route 桥的网络上报延迟传回 native 事件循环。

## Android ExoPlayer 输出

Android 使用 Application 上下文，在主线程创建 MediaMP ExoPlayer。注入的 PlayerView 管理画面，控制层和弹幕沿用公共 UI。按设备解码器与 Media3 的容器、字幕和交付能力生成 DeviceProfile，显式引入 HLS。加载时传递起播位置、请求头与外挂字幕，选轨保留数据源身份。首帧由 Media3 渲染回调确认，并核对当前加载代际与媒体时间线。

## 已退役的 Android mpv 输出

以下约束仅描述移除前的 JNI 实现，供核对历史行为。

- 每次文件装载完成后的首次 `playback-restart` 发出一次 `FirstFrameRendered`，包括暂停起播。跳转和缓冲恢复不重复发出。它是引擎信号，不能证明 SurfaceFlinger 已经显示该帧。
- JNI 将没有数据的属性报告为 `MPV_FORMAT_NONE`。缺失的进度、暂停、缓冲与倍速不触发伪造的状态变化，缺失的时长与下载速率清为未知。有效的 0 和 false 仍可传递。
- SurfaceHolder 销毁时同步停用窗口输出。解绑按 `force-window=no`、`vo=null`、`wid=0` 操作，确认成功才释放 JNI 全局引用。失败返回错误并保留引用以便重试或在播放器终止后释放。重新绑定使用独立代际，恢复原先配置的输出选项。

## 退出、设置与增强

- 创建由PlayerRoute拥有；原地load把起播位置和播放意图交给0.5.1的setMediaData，不恢复旧适配器load后补resume/start选项。实际surface、route和session的释放仍按[播放契约](playback.md)分别核验。
- Windows 退出时保留 route 到动画真正 idle，分别核对暂停、末帧与 surface 存活。Android 的 PlayerView 退出时立即卸载，不沿用 Windows 的画布留帧策略。
- finally的NonCancellable只保护明确清理区间。当前close后release为顺序调用；上游异常可阻止后续release，不声称所有Throwable均完整恢复或后台native必已排空。
- MediaMP release 顺序（2026-11-04 起，替代原「先close再restore增强再取消scope」）：停速率订阅并清空 → 统计 OSD 关闭门 → `cancelAndJoin` 全部观察协程（缓冲采样、视频诊断、mediaProperties 收集都会读 handle；它们不取 commandMutex，join 不死锁）→ `cancelAndJoin` 增强命令域 → 状态机线程上 restore 增强属性（被拒的 shader 移除记 stderr 告警，不跳过 close）→ IO 线程 `close()` → 发 Released 一次。`close()` 之后不再访问 handle。由 `MediampReleaseOrderTest` 守护（无 surface；带素材的增强运行时用例本机 skip，未覆盖已挂 shader 时的 restore）。
- 颜色必需项当前只有gpu-dumb-mode=no；PGS显式blend-subtitles=video。工厂通过configureOptions在上游默认之后、initialize之前依次写color/PGS/cache/用户有效选项。必需项Boolean失败延迟至构造返回后close并报错；custom拒绝沿用Warning，后续合法项继续。上游构造中的Throwable关闭句柄路径已核，不能推广成整个factory取消或所有清理失败零泄漏。
- 自定义选项编辑器保存原文本，backend抽取跳过无效非空行，保留值内等号、有效重复键顺序；严格parser测试不证明编辑链也拒绝非法行。MediaMP构造后仅重放上游再次覆盖的save-position-on-quit/force-window/idle/keep-open四个用户键，保序保重复，其余键不重复。配置不热应用，设置并发/回滚仍待证据。
- Anime4K的requested与effective/applied分开；已知正视频/viewport且短边缩放比大于1才生效，Performance一shader、Quality六shader来自本模块classpath。仍取video-params/w,h编码尺寸：上游显示尺寸接线因SAR回退与旋转反例撤回。实际普通媒体/音频/Quality属性回归已运行；属性append/remove不是完整事务，切音频瞬时旧尺寸和失败/异步/restore边界保留，不宣布真实画质或零失败恢复。

## 截图（Windows MediaMP）

- 截图是**可选能力** `PlayerScreenshotSupport.captureScreenshot()`（video-player-api），不进 `MediaPlayer` 必实现集合：经典 mpv 与 Android 当前后端都没有该语义，放进必实现集合只会得到必然失败的桩。调用方以 `player as?` 加上平台保存器双重门控。
- 结果 `PlayerScreenshot(pngBytes,width,height)` 的宽高取自**实际解码出的图**，不是媒体元数据里可能滞后的 `video-params/w,h`（SAR 未生效、旋转或刚换源时两者不同），调用方不得据元数据反推或缩放。该数据类的 `pngBytes` 是数组，按内容比较须用 `contentEquals`（需要内容哈希时用 `contentHashCode`），不能用 `==` 断言两张图内容相同。
- 上游 `Screenshots.takeScreenshot(fileName)` 返回 `Unit` 且**丢弃**底层 `Boolean`（0.5.1 已核字节码），所以适配器不把「调用返回」当成功：每次用一个新建的临时 PNG，调用后校验 PNG 签名、ImageIO 可解码与正尺寸，`finally` 删除本次临时文件，取消原样传播。三种静默失败（没写文件 / 0 字节 / 损坏）都落为局部失败，不会伪装成成功。临时文件的**创建、使用与删除收在同一个 `withContext(Dispatchers.IO)` 作用域**：否则创建可能已完成、引用尚未交回时就被取消，外层 `finally` 看不到它而遗留孤儿文件。上游 native 抛出的普通运行时异常转局部失败；`CancellationException` 与 VM 级 `Error` 继续上抛，不被吞。清理失败（`delete=false` 且文件仍在）显式记一条 stderr 告警，不静默忽略。
- `captureScreenshot` 与 load/stop/release 共用 `commandMutex`，不与换集或释放交错；失败**不**走 `fail()`（那会把公共状态切到 `PlayerState.Error` 并发 ErrorOccurred、打断正在播放的画面），也不改动播放状态。无活动媒体、无视频轨、已释放、运行时无该 feature 分别给出局部 `InvalidState`/`UnsupportedOperation`。
- 桌面保存：**不再询问位置、不弹「另存为」**（AWT 对话框流程连同其生命周期状态机已删除，无其他消费者）。截图**直接**写入 `<系统「图片」Known Folder>/Yanamix/<建议文件名>`。目录经 JNA `Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Pictures)` 解析，尊重用户图片目录重定向 / OneDrive Known Folder Move，**不**退回 `user.home/Pictures` / `Downloads` 等猜测路径；`jna-platform` 只进 `feature:player` desktopMain，不进 commonMain。解析/建目录/写文件都在 `Dispatchers.IO` 且点击时懒解析；解析失败（如 `Win32Exception`）、建目录失败 → 局部失败，取消透传，VM `Error` 不吞。先写**同目录**临时文件，写完按取消边界 `ensureActive` 后提交。**不覆盖**：提交前显式预检目标存在即局部失败，且提交用 `Files.move` **不带任何选项**（`REPLACE_EXISTING`/`ATOMIC_MOVE` 均不传）。该提交的「不覆盖 + 一次发布」依据是**本构建实际运行 JDK 的 Windows 默认 provider 上已核验的实现**（逐字节反汇编 `java.base` `sun.nio.fs.WindowsFileCopy.move`：对文件、非原子路径落到 `MoveFileEx(src, dst, 0)`，flags=0 不含 `MOVEFILE_REPLACE_EXISTING` 也不含 `MOVEFILE_COPY_ALLOWED`；跨卷复制回退仅在错误 17 `ERROR_NOT_SAME_DEVICE` 触发，临时文件与目标同目录恒不触发；目标已存在则在 move 调用前即抛 `FileAlreadyExistsException`）**加上**本机真实并发用例——**不是** `Files.move` 的跨 provider 规格保证，也不声称「同一文件系统 rename 必定原子」。刻意**不**用 `ATOMIC_MOVE`（在该 provider 上它反而用 flags=1=`MOVEFILE_REPLACE_EXISTING`，允许替换，与「不覆盖」冲突）。并发发布同名目标只有一个成功（已由真实并发用例验证）。不追加扩展名；清理失败（`delete=false` 且文件仍在）显式记 stderr 告警。保存在 feature:player；Android actual 返回 `null` 表达「无此能力」，不给必然失败的桩。
- 截图与锁定入口位于播放器**右侧中部**（`Alignment.CenterEnd` 纵向列，锁定在上、截图在下），各为一颗**独立圆角矩形**按钮；共用 `PlayerSideActionButton` / `PlayerSideActionColumn`（`video-player-ui` 的 `PlayerSideActions.kt`）。**高亮形状＝按钮形状**：底衬、ripple、hover/focus 高亮由按钮自身 Material3 `IconButton` 的**显式 `RoundedCornerShape(cornerRadiusM)`** 裁切，而非默认圆形 `IconButton` 的圆高亮（该默认 `CircleShape` 会把高亮裁成圆，外层圆角矩形 clip 对已内切的圆无效——T8 修复）；`YanamixIconButton` 的全局默认不变。底栏不再重复呈现这两个入口。入口存在性由后端能力 + 平台保存器 + 当前媒体有视频轨（截图）/ 宿主给出回调（锁定）门控；动作进行中、换集窗口、**锁定前置（抑制 native 统计在途）**与已锁定时截图入口**可见但禁用**。整列同 overlay 自动隐藏的 `visibilityState`、跟随 `overlayAlpha` 淡入淡出；锁定时整棵 overlay 不组合（整列不组合）。本轮不新增截图热键。动作生命周期（忙态 / 在途 job / 局部提示 / 换集与卸载取消 / 旧轮次迟到结果隔离）收在可测试的 `PlayerScreenshotActionController`；失败提示只显示应用自定义的本地化文案，后端/平台可能为英文的原始 message 按类别记进日志，不拼进用户提示。
- **字幕与 OSD 的实测结论**：项目设 `blend-subtitles=video`，上游 `renderFramePixels` 是「重新渲染当前帧」而非裸帧复制，故源码不能单独证明含不含字幕。受控实验（合成 testsrc2 + 外挂纯绿大字 SRT；暂停固定同一帧后开/关字幕轨各截一次）在默认 D3D 与显式 OpenGL 两条路径上都测得带字幕帧的绿色像素显著多于关字幕帧，即**外挂字幕会进入导出图**。该实验发起过一次 seek 到 2s，但 mpv 的落点**不等于**请求位置（实测 seek 完成事件报告 landed≈1.166s，导出帧内嵌时间码 `00:00:01.167` 与该落点一致）——因此只宣称「同一暂停帧下字幕 on/off 的像素差」，**不**宣称请求的 2s 已生效、也不把导出帧当作「seek 到的那一帧」。同批样本未见应用控件或 mpv OSD（统计层未开启）。这是本机单一驱动/GPU 上的实测，不外推到所有字幕形式与设备，也不作为画质证明。
- 截图运行用例在 app 之外**不建**独立图形夹具：它复用公开 `MediampVideoSurface` + 真 `ComposeWindow`（与 `WindowsMediampPlaybackLoopTest` 同一装配），断言 PNG 可解码、**尺寸等于合成源 640×360**、画面非纯色、截图前后播放状态不变。窗口刻意取**不同于 640×360** 的尺寸（且宽高比不同），使「导出恰为 640×360」排除「截到被 letterbox 的 surface」；首帧/seek 等按**新事件边界**同步（触发前先订阅，且只接受发起之后到达的事件，不按位置过滤、不靠 replay 命中旧事件）；**实际** Skiko 渲染器必须可读（取不到即断言失败），显式请求时还必须等于请求值。

## 全页锁定与统计抑制（Windows MediaMP）

- 全页锁定是**页面会话**状态 `PlayerPageLockState`（video-player-ui）。由 app-shell 持有唯一实例并下发给 `PlayerRoute`，播放器 UI 各层只读它：原地换集与窗口/全屏切换**保留**锁态（不以 `mediaRef` 等媒体身份作 `remember` key，否则每次换集都会悄悄解锁），完全退出播放页复位、重进默认解锁。
- 锁定后 `PlayerOverlayContent`**整棵不组合**：顶栏（logo/退出）、常驻信息簇（时钟/缓冲速率/电量）、进度与图标控件条、常驻倍速列、手势 HUD、缓冲/加载提示，以及其中全部 Popup / 下拉菜单都不再渲染；锁前展开的菜单随之卸载，解锁后以默认（收起）状态重建。Anime4K 入口挂在 surface 内容**之外**（`VideoPlayerUi` 的独立兄弟节点），故单独按锁态门控。锁定时工具栏全部入口（含锁定入口自身）都不组合。
- 解除按钮由 `PlayerRoute` 在 `error / player / loading` 三分支**之外**渲染，因此加载失败或播放失败都不会夺走解除路径；三分支本身由 `PlayerPageBody` 按锁态门控：未锁定保持「错误优先」（错误页替换播放器，历史语义不变）；**已锁定且已有视频实例时走同一视频调用点**，错误页与加载页**根本不组合**、也不夺走画面（`VideoPlayerUi` 内部随 `playerState == Error` 显示的错误页同样不呈现），故锁定不重建、不重绑 surface；无视频时锁态只留黑底。业务状态仍保留在 route / player 状态里，解锁后按最新值重现。锁定层用全屏透明遮罩吞掉全部指针事件（保证「锁定后唯一应用操作是解除」不依赖「下面恰好没有响应者」），解除按钮主动请求焦点并**成对消费 Enter/Space：按下不解除、松开才解除一次**（避免解锁后同一按键的 KeyUp 落到底层按钮）。**解除按钮＝锁定按钮的一体两态**：走**同一** `PlayerSideActionColumn` 的上槽（下槽用等高 `Spacer` 保位），窗口态 / 全屏态 / 窄窗下与锁定按钮落在**同一矩形**，只换图标（`Icons.Filled.LockOpen`）与语义（「解除锁定 / Unlock」）；并随鼠标静止**自动隐藏**（复用 overlay 的 `OverlayAutoHideDelay` 3 秒 + `OverlayFadeDuration` 300ms，**不另拍超时**）：入锁先可见，任何真实指针活动（进入/移动/按下/抬起/滚动）立即唤醒并复位倒计时，静止即便悬停在按钮上也隐藏。透明遮罩**始终保留**并吞掉一切非解除指针事件（隐藏 ≠ 解锁、不放行底层）；隐藏时按钮**不组合**，故隐藏态首个点击/触摸只把它**唤醒**、不同次解除或误触视频。视频 surface 与 native 字幕照常播放，锁定不改变其组合调用点、不 rebind / recreate / load。
- 键盘与焦点在 App 根由 `playerPageLockKeyGate`（app-shell）隔离：锁定态消费一切普通应用键（含 Tab/Shift+Tab）；仅在**无 Alt 且解除按钮确实持有焦点**时把 Enter/Space 放行给真实的解除处理器（焦点被底层 `requestFocus()` 抢走时一律消费，避免这些键激活底层控件）；Tab 消费并把焦点**请求回**解除按钮；**只放行 Alt+F4**（OS 级窗口关闭），不放行 Alt+普通应用键。挂在根上的 **preview** 阶段，无论焦点落在底层页面还是锁层都能截住（锁层内部挂 key 监听挡不住焦点在别处时的冒泡）。自动隐藏后解除按钮不在组合树、`isUnlockFocused` 随之清零，根门控在隐藏态照旧消费 Enter/Space（**不穿透、不误解锁**）；`PlayerPageLockState.requestUnlockFocus` 先经锁层登记的**显现回调**把按钮带回（置可见 + 复位倒计时 + 标记待聚焦），锁层在按钮重新组合后经 `FocusRequester` 落焦点——**故 Tab 退路不因自动隐藏失效**（隐藏态按 Tab 会先把解除按钮找回并聚焦）。
- 锁定不改变 OS 窗口 placement，也不强制系统全屏；OS 层关闭（Alt+F4 / 任务栏）保留。app-shell 侧由 `playerPageShellChrome`（app-shell）统一决定：锁定时导航骨架、桌面窗口标题栏（含让位空白）、snackbar、窗口态返回浮层、login / sync 等应用弹窗**一律不呈现**，导航壳顶部内嵌（`contentTopInset`）归零；业务状态收集（同步队列、登录、服务器列表等）不受影响，锁定只门控**呈现**。客户区几何由 `PlayerOverlayChromeLayout`（app-shell，App.kt 实际消费）落地：锁定时不预留内容区 padding 与窗口态返回避让，画面铺满客户区；解锁恢复，且只改修饰符取值、不换 PlayerRoute 组合 slot。系统返回在锁定时仍注册（消费事件）但动作是空操作——既不退出播放也不解锁；sync sheet 在锁定时被显式收起，避免解锁后自行弹回。
- 弹幕在锁定时**继续绘制**，弹幕 composable、控制器、时钟推进与数据集合保持挂载；沿用用户原有 `enabled` 设置，不因锁定强制开启、关闭、重新匹配或重新请求。2026-10-11 用户明确要求保留弹幕层，替代此前只跳过弹幕绘制的约定；控制面板仍隐藏，锁定层继续隔离输入。见截图与侧边操作 ADR 的 T9 修订。
- native 统计 OSD 由后端直接画在画面上，不受 Compose 子树卸载影响，故单列一个可选能力 `PlayerStatsOverlayVisibilitySupport.setStatsOverlaySuppressed(Boolean)`（video-player-api），**仅 Windows MediaMP 实现**（经典 mpv / Android 无该语义，不给桩）。抑制**只改 `osd-msg1` 正文**、**保留**用户请求的可见性；解除按该请求位重写正文；**字号（`osd-font-size`）与字幕属性在整个锁定切换中都不动**（字号是用户设置）。失败为**局部** `PlayerResult.Failure`，不走会把公共状态切到 `Error` 的 `fail()`；`toggleStatsOverlay` 的失败 2026-11-04 起同样是局部失败（原「与历史一致走 fail()」被[动作失败语义](#动作失败语义)替代）。**并发实现**：抑制/恢复用**独立的 `statsOverlayMutex`**（不与 `load`/`capture` 共用 `commandMutex`）——`load` 在 MediaMP 0.5 Windows 首次 open 期间一直持 `commandMutex`（缓冲/加载窗口≈到首帧），若共用锁则「缓冲中点锁定」要等首帧才生效（本轮修复的缺陷）。`toggleStatsOverlay` 仍持 `commandMutex` 再取 `statsOverlayMutex`，唯一锁序 `commandMutex → statsOverlayMutex`，绝不反向。`release` 在调用 `mediamp.close()` **之前**经同一锁立起显式关闭位（「close 开始后不能再写 handle」，不只依赖异步 `state == Released`）；门关闭前已进入的写先完成，之后一律拒绝。
- 锁定前置由 `PlayerPageLockController`（feature:player）串起，顺序是契约的一部分：先取消在途截图（`PlayerScreenshotActionController.cancelActive`，杜绝锁定后晚弹保存对话框）→ **抑制成功才置锁**，且在锁态发布前**再取消一次**在途截图（等待窗口内入口曾短暂可用）；抑制失败**不置锁**并给局部本地化提示（否则会把用户锁在仍显示统计、且无常规退出路径的页面）。解除方向相反：**先**把锁态置假（UI 立即可用），再恢复 native 统计，恢复失败仅给局部提示、不困住用户。所有 native 动作在同一串行边界下执行、以最新意图编号拒绝迟到结果写锁/提示；退出（`isExiting`）与释放（`dispose`）取消在途任务，退出动画期间晚返回的抑制不得再置锁；若退出动画被重入中止、同一 route 槽位重新活跃（`isExiting` 回到 false），`onActive` 显式恢复活跃并 epoch 隔离旧任务，使页面可再次锁定（否则 exiting 永久为真会拒绝一切后续锁定）。恢复只写回**被抑制的那台** player，避免换 player / 退出后旧任务写到新实例。截图点击的**执行期门控**由 `PlayerPageLockController.canStartScreenshot()` 读**实时值**（锁定中或锁定前置在途即拒绝），不用可能落后的重组快照，并在置锁前再取消一次在途截图。普通 `Exception` 转局部提示，取消与 VM 级 `Error` 透传。
- 证据边界：Windows 定向与完整轮、`app:desktop:createDistributable`、经典 `compileKotlinDesktop` 已跑；native 统计抑制以**回读真实 `osd-msg1` / `osd-font-size` / `sid`** 验证（抑制清正文、解除按原请求恢复，字号与字幕不变）；锁定时错误页 / 加载页 / overlay / Anime4K 不组合、当时的弹幕像素消失但 composable 不卸载（此绘制期望已由 T9 用户要求替代为保留弹幕）、壳层几何铺满客户区、键门控与焦点隔离，均由生产组件的离屏渲染 / 真实按键注入守住。真实 Emby / 正式 profile 与本机之外的驱动未测，见人工验收清单。
- 2026-10-11 反馈轮补充证据：**缓冲中（在途 load、无 surface 停在 Opening）点锁定的抑制**以「红→绿 + 回读真实 `osd-msg1`/`osd-font-size`/`sid`」守住（`MediampLockDuringLoadSuppressionTest` 4 项 + `MediampStatsOverlaySuppressionTest` 3 项，另 `PlayerPageLockControllerTest` 18 项回归）；**入口布局**以生产 `PlayerOverlayContent` 在窗口宽/窄两尺寸真渲染的几何/点击/禁用/锁定不存在断言守住（`PlayerSideActionsColumnTest` 5 项），并落盘渲染 PNG 供目视；**截图直存**以实际保存器 + 注入受控目录守住「只写 `<root>/Yanamix/*.png`、自动建目录、解析/建目录失败转局部失败、不覆盖（含并发只一个成功）、取消清临时文件」（`DesktopPlayerScreenshotSaverTest` 17 项），真实 Known Folder 只做只读解析记录。以上为**新包**自动化证据；用户 A–F 人工反馈来自**旧构建**且依赖（Material3 1.12.0-alpha03）修复属其他会话，不构成本轮新包验收；B4（HDR）与 E 组仍未测。原「锁定时不自动续播」已按用户反馈补齐为**自然播完自动续到同剧下一集**（见 [自动续播决定](../adr/928e8f54-e731-40d2-aa91-cd4abc010560-mediamp-episode-auto-next.md)）：由 `PlayerRoute` 采集协程在 `PlaybackCompleted` 上报成功后经 `PlayerAutoNextController` 走与手动切集同一 `onPlayEpisode` 入口原地换集，不读锁态、保留锁态/全屏/播放器实例；红→绿证据见 `PlayerRouteAutoNextTest`（未接线 4 项正向失败 / 接线 11/0/0/0）。
- 2026-10-11 审查修订轮（T6）证据：自动续播新增**终止态/失败按身份作废**——采集器在 `Stopped/Error/Released`/`ErrorOccurred` 到达时于 `bridge.onEvent` 之前、及完成上报返回 `Failure` 时，经 `PlayerAutoNextController.invalidateSession(identity)` 作废**本会话**续播资格（`Completed` 不作废），闭合「上报失败后重复完成仍导航」与「stop/error 后迟到完成重启续播」，且不误伤此后新建的会话。`PlayerRouteAutoNextTest` 增 3 项行为用例（锁定态保留 video 组合）**红→绿**，接线后 `PlayerRouteAutoNextTest` **14/0/0/0**、`PlayerAutoNextControllerTest` **8/0/0/0**。本轮 Windows 玩家相关模块回归（`--rerun-tasks --no-build-cache --continue`）合计 **414/1/0/13**：唯一失败 `MediampInitializationOptionsTest.postInitializeOverwrittenKeysFollowUserOrder`（`force-window` 回读，`expected:<yes> but was:<no>`）——**历史已有同名失败**（人工清单 F 组「已知未决」记录在更早轮次即已观察），**本轮再次发生**；与本轮改动是否因果**未确定**（测试未改、改动 hunk 不含初始化选项路径**不能排除**间接时序影响），**未修**；旧失败与本轮失败**分别保留**各自日志/XML，不以重跑赌绿。最终测试包、包内 runtime 版本与冻结源码清单见 [final-delivery.md（归档索引）](../history/archive.md#source-913c2614e20f1e629fdf2a081304c6dd5cd53f49)。
- 2026-10-11 反馈轮（T8）证据：入口**高亮形状**以生产 `PlayerSideActionButton` hover 后**灰底像素角区探针**判定「高亮填到圆角矩形的角区、且直角最角点未被填」守住（`PlayerSideActionsColumnTest.hoverHighlightIsClippedToTheRoundedRectangleNotACircle`）；同一判据作用在**修前**的「外层圆角 clip + 默认圆形 IconButton」结构上**不成立**（临时负对照打印 `PROBE_CIRCLE_CORNER_FILLED=false`，PNG `highlight-{before,after}-hover.png`），证明判据能区分圆与圆角矩形。**解除＝锁定同矩形**以锁定按钮与解除按钮在 1280×720 与 640×360 下 `getUnclippedBoundsInRoot()` **精确相等**守住（`PlayerSideActionsColumnTest.lockEntryAndUnlockEntryOccupyTheExactSameRectangle`）。**自动隐藏与唤醒**以生产 `PlayerPageLockOverlay` + Compose test clock 确定性推进 3 秒/300ms 守住：入锁可见 → 静止隐藏 → 鼠标移动立即重现、移动复位倒计时、隐藏态首个点击只唤醒不解锁、`requestUnlockFocus` 显现并聚焦、隐藏遮罩吞点击不穿透底层（`PlayerPageLockAutoHideTest` 5 项）。解锁按钮的定位在 `feature:player` / `app-shell` 用例里改用 `contentDescription`（不再用可见文字，Tooltip 的 `Text` 不得冒充按钮；`PlayerRouteAutoNextTest`、`PlayerPageLockFrameTest`、`PlayerPageLockKeyGateTest` 同步）。模块回归（`--rerun-tasks --no-daemon`）`video-player-ui:desktopTest` **138/0/0/0**、`feature:player:desktopTest` **116/0/0/0**、`app-shell:desktopTest` **86/0/0/0**（合计 **340/0/0/0**）。本轮**未**打包、**未**自启应用；真机观感（按钮高亮/解除一体化/自动隐藏唤醒）见人工清单 N1/N2。上一（T7）包的用户交回（1a/b/c、2a/c/d、3a、4a/b、5a 通过；2b/4c/4d/4e 人工跳过；B4/E 未测）已按原文登记在人工清单。
- 2026-10-12 `force-window` 回读归因收敛（替代上文 T6 条目「因果未定」在本问题上的适用性，原失败原文保留）：`MediampInitializationOptionsTest.postInitializeOverwrittenKeysFollowUserOrder` 的 `force-window` 失败**已定位**——mpv 0.41 在**无 surface 且 `vo=libmpv`** 时 VO 初始化失败（`playloop.c` VO 失败路径 + `vo_libmpv.c` 缺 render context），mpv 可能把 `force-window` 改回 `no`；MediaMP 先建 player 后挂 surface，构造后重放的四键中**仅 `force-window`** 有证据被该视频输出（VO）失败处理重置（其余三键无被该路径改写的证据）。据此刻意**只改该测试**：前置 `vo=null` 隔离副作用，四项断言与用户重复键原顺序不变；**生产默认 `vo` 与重放集合不变**（`DesktopMediampPlatform.kt` 哈希 `8897895d…`）。证据：绿 **6/0/0/0**；单键负对照（临时从生产重放集合移除 `force-window`）复现 `expected:<yes> but was:<no>` 后按字节还原、复绿。**不**据此宣称 `WindowsMediampPlaybackLoopTest` 的 `Paused` 时序观察已修复（仍未决）；本机 lavfi 限定，不外推 HDR/Emby/Android。

## 缓存预算、范围与证据

- 以下缓存设置只由Windows MediaMP消费，不外推classic。既有默认前向120s/128MiB、后向64MiB和donate-buffer=no继续按实际装配理解；磁盘模式中的MiB是packet metadata预算，不是payload文件硬容量。
- 可seek范围来自整体seekable-ranges，可多段，null与空数组不同；file-cache-bytes仅表示物理文件占用。应用不自造区间合并/淘汰，metadata prune可能令旧字节不可seek，不能由文件存在推导可回访。
- 既有保护目标是文件达到用户上限或可用空间≤5GiB时关闭本媒体磁盘缓存，保留文件并转后续内存，不删/截断。成功关闭后本媒体不自动重开，新load重置；本页没有新增数值限制。
- 当前先置cutoff标志再写no，拒绝只Warning，文件可继续增长且本媒体不自动再尝试；新load开启拒绝同样仅Warning。生产usableSpace仅接受正数，真零盘/异常与未知区分未完全落实，旧“约一秒增量”不是调度/JNI失败下硬上界。
- 合成参数回读与允许空ranges的lavfi例不证明HTTP多岛。cutoff支持显式本地fixture或外部URL，缺条件为JUnit skip；本次本地节流模式确认截止时仍有剩余响应，再验证播放、后续内存和文件增长。多岛实测回访仍有新请求，不能承诺零回源；低盘、属性失败、全部字幕/编码及分发材料未决继续保留。
