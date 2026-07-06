# Stage Follow-ups

本文件用于记录开发过程中发现的、需要在后续阶段补充处理的事项。

## Stage 1

## Stage 2

## Stage 3

## Stage 4

- [x] 在 Stage 4 补充：评估并设计 desktop 端系统级安全存储接入，例如 OS keychain / credential manager 或等价平台能力。原因：Stage 3 的 `DesktopSecureStorage` 只按既有契约提供基础本地文件实现，系统级安全存储涉及平台契约与依赖选型，不阻塞当前阶段目标。完成：见 ADR-0011；desktop token / secure storage 已改为 Windows Credential Manager 或 Linux Secret Service。
- [x] 在 Stage 4 补充：扩展 `NetworkMonitor` 对真实网络链路的诊断能力，并评估是否需要 Flow 动态网络状态契约。原因：Stage 3 当前契约只有 `currentState`，真实 Emby HTTP 接入后才有明确调用方和诊断需求。完成：见 ADR-0011；`NetworkMonitor` 已增加 `StateFlow<NetworkState>`，Diagnostics 订阅动态网络状态。

## Stage 5

- [x] 在 Stage 5 补充：结合播放会话与 UserData 写入策略，评估是否需要把收藏状态纳入 domain 通用模型或独立用户数据模型。原因：Stage 4.4 已读取到 Emby `IsFavorite`，但当前 domain 只有 watched / resume 承载字段，收藏写入与同步不属于本阶段目标。完成：见 ADR-0012；收藏状态不进入 Stage 5 domain / datasource-api 契约，延期到 Stage 8 独立处理。
- [x] 在 Stage 5 补充：验证 `DatasourcePlayback -> PlayerMedia` 的 resolver 边界，并用 fake player 完成真实 Emby item 的播放准备流程。原因：Stage 4.7 只验证 Emby PlaybackInfo datasource 契约，不验证 PlayerMedia 转换、播放 session、进度上报或 resume/watched 写入。完成：见 Stage 5 plan v1.6 与 v1.11；resolver 已覆盖 PlayerMedia 转换，PlayerRoute 已接入真实 PlaybackUseCase prepare 与 fake player started/progress/completed 事件桥测试。

## Stage 6

- [x] 在 Stage 6 补充：接入 mpv 真实播放器后端时验证 `PlayerCapabilities` 能力适配、真实播放、音轨/字幕/清晰度选择效果、surface 生命周期、HTTP headers、HLS/转码流和播放进度回传。原因：Stage 4.7 不验证真实后端是否能播放 PlaybackInfo 返回的 URL，真实播放器正确性属于 Stage 6 验收范围。
- [x] 在 Stage 6 补充：接入 mpv 真实播放器后端时验证 mpv 事件流符合 Stage 5 服务端请求频率策略，并补齐 seek、pause、`IsPaused`、buffering、错误事件等真实后端事件到 reporter 字段的映射。原因：ADR-0013 已在 Stage 5 建立播放 progress 中央限频，Stage 6 仍需验证真实播放器事件语义不会绕过该策略。
- [x] 在 Stage 6 补充：先完成 libmpv 原生接入 spike，验证 Android 真机与至少一端 desktop 的首帧渲染、direct/HLS、headers、线程模型、HLS seek、native packaging 与 license gate。原因：公共 surface / capability / event 契约必须建立在真实 libmpv 约束上，见 ADR-0016。
- [ ] 在 Stage 6 补充：让 Android mpv OSD 文本（播放统计数据层 / 文本字幕）真正渲染。原因：播放统计数据层（ADR-0026）通过 libmpv `osd-msg1` 渲染，桌面端正常；当前 `Paxton-PKJ/libmpv` Android 构建的 libass 无可用 font provider（设备日志 `can't find selected font provider`），即使设置 `sub-fonts-dir` 指向 `/system/fonts` 仍无法选字。需要 native 构建侧确认 libass 字体 provider / 字体捆绑（如随 APK 捆绑 `subfont.ttf` 并经 app 可写目录加载）。按钮与命令链已接通，见 `docs/fix-reports/stage-6-mpv-stats-overlay.md`。
- [ ] 在 Stage 6 补充：真机 / 真实多显示器验证播放器全屏（ADR-0027 v2 方案二 / v3 进入序列 / v4 白框遮黑）。桌面端方案二（canvas + overlay 独立 reparent 全屏）需在多显示器、混合 DPI（主 100% + 副 150%）下验证：canvas reparent 后铺满目标显示器无白边/黑边；overlay 精确覆盖同一区域；退出后 canvas 回到 Compose 容器、尺寸和位置正确；Alt+Tab 切走再回来 Z-order 正确；Win+D 后恢复正常；连接/断开外接显示器自动退出全屏。v3（见 `docs/fix-reports/stage-6-fullscreen-enter-no-flash-no-white.md`）补充验证：进入全屏无「先左上后铺满」中间帧；视频加载中进入全屏无白屏（黑底）、首帧到达后正常显示。v4（同一 fix-report v4 追加）补充验证：加载中进全屏左上**无残留白框**（mpv d3d11 swapchain 绑定尺寸，已用 overlay 加载态遮黑修复），首帧后遮黑揭开正常显示；播放中途 Buffering 不误黑屏。原因：方案二设计已完成但尚未实现，真实 reparent/DPI/多窗口行为需真机验证。
- [ ] 在 Stage 6 补充：真机 mpv 验证轨道选择 id 统一与双向同步（ADR-0028）。验证：进入播放器外部（详情页）选轨优先加载且播放器选轨器高亮一致；播放器内切轨后详情页选轨器同步修改；切轨后列表高亮正确；选轨生效（含非纯数字 datasource id 不再失效）；外挂字幕走 sub-add 仍可选中。原因：id 空间统一与 `observe` 反向同步的单测已覆盖映射/事件逻辑，但真实 mpv 轨道编号与渲染需真机确认。
- [ ] 在 Stage 6 补充：真机验证播放器内集导航与集名标签（ADR-0029）。验证：剧集 overlay 显示「上一集/下一集」按钮且首集/末集对应按钮置灰不循环；电影隐藏这对按钮；进度条左上方显示 `SxxExx · 集名`（电影仅标题）；点击换集原地重载并按历史位置续播；连看多集后按返回直接回到详情页（非逐集回退）；Episode 进入播放器多一次 series detail 请求、Movie 不变。原因：集上下文装配与标签格式的单测已覆盖，但 overlay 渲染、换集重载时序与导航返回栈需真机确认。
- [ ] 在 Stage 6 补充：播放器选集抽屉的 TV / 遥控器焦点导航。原因：本次新增的右侧选集抽屉（PlaylistPlay 入口 → 覆盖视口的 Popup，季分组列表 + 当前集高亮 + 打开时自动滚动定位）按设计共识本阶段先只做指针/触摸交互，DPAD 焦点进入抽屉、集条目焦点遍历、焦点记忆到当前集、抽屉外遮罩与列表的焦点边界等遥控器体验留待 TV 深化阶段处理。切集回调与列表渲染本身平台无关，已在 desktop/android 编译验证。
- [ ] 在 Stage 6 补充：真机 / 真实多显示器验证播放器全屏（ADR-0027 v2）……全屏期间触发主窗口 resize（如 WM_DPICHANGED、系统缩放变更），确认 null layout + WM_WINDOWPOSCHANGING 拦截器有效阻止 AWT 把 canvas 移到错误位置。原因：AWT layoutContainer / Compose SwingPanel 同步 / JDK DPI reposition 多条路径可能尝试 SetWindowPos canvas。
- [ ] 在 Stage 6 补充：Android 真机验证全屏沉浸式与方向锁（ADR-0027 v2）。移动端验证进入全屏后系统栏隐藏 + 锁横屏、退出后系统栏恢复 + 方向恢复 `UNSPECIFIED`；TV 验证进入播放器即自动全屏、沉浸式隐藏系统栏、不锁横屏，返回键直接退播放器。原因：`applyFullscreen` 已编译通过，沉浸式 / 方向 / 返回键时序需真机复测。

- [ ] 在 Stage 6 补充：修复 `DanmakuHostStateTest.rolling_danmaku_entersOnDifferentTracks` 的确定性。原因：该测试假设两条同 `playTimeMs` 的滚动弹幕必分到不同轨道，但错峰偏移（±1000ms）可能使二者有效入场时间相差超过前一条的轨道占用时长（blockingDurationMs≈600ms），第二条便复用同一轨道，断言 `tracks.size==2` 概率性失败。该测试自 commit 43080b8（`setHostSize` 增加 `density` 参数）起未随之更新、一直无法编译，本次「已装载 N 条弹幕」提示横幅任务补齐了 `density=1f` 调用参数后暴露；提示横幅功能本身不涉及轨道分配。需重写该用例：改用错峰后必然分轨的输入（如显式拉开 playTime 或断言"不重叠"而非"轨道数=2"）。
- [ ] 在 Stage 6 补充：Android 真机验证移动端播放器 overlay 触摸手势（ADR-0037 / fix-report `stage-6-mobile-player-touch-gestures.md`）。验证：水平拖动满屏宽 ≈ 整片时长、向右快进/向左快退、抬指跳到目标且中央 seek 预览 HUD 显示「目标/总时长 + 带符号增量」，总时长未知时不响应；左半屏竖滑向上增亮/向下变暗且**右**半屏显亮度条、退出播放器后亮度恢复跟随系统（会话内不持久化）；右半屏竖滑向上/向下调音量且**左**半屏显音量条、系统音量 HUD 不弹出（`setStreamVolume flag=0`）；主轴锁向手感（斜向起手 `|dx|≈|dy|` 归类、越 touchSlop 前轻触仍作点按唤醒、先水平后竖直抖动不误切轴）；展开选集/弹幕面板时手势整层让位、面板滚动正常；硬件音量键与音量手势并存无冲突。原因：三个纯映射函数（`seekTargetMillis` / `verticalAdjustFraction` / `formatSignedClock`）已单测覆盖、androidMain 与 commonMain 均编译通过，但手势手感、主轴锁向阈值、窗口亮度/系统音量真实副作用与会话恢复需真机确认；必要时据手感微调 slop 主轴判定阈值。

- [ ] 在 Stage 6 补充：Android 真机 + 桌面验证「交互与界面选项」子页与 overlay 联动（ADR-0038 / fix-report `stage-6-player-interaction-and-overlay-options.md`）。验证：设置子页三组开关（滑动手势：亮度/音量/进度；overlay 显示项：缓冲速度/系统时间/剩余电量/logo；长按倍速：主开关 + 倍率滑条 + 长按滑动调速开关）改动即时持久化并即时反映到播放器 overlay；缓冲速度指示接入真实 mpv `cache-speed`（真机弱网/边下边播时随缓冲变化显示 B/s·KB/s·MB/s，缓冲结束归零，本地文件不显示或恒低）；系统时间随时钟每分钟刷新；剩余电量随充放电变化（Android `ACTION_BATTERY_CHANGED`，桌面无能力应隐藏）；长按加速真机手感（长按阈值触发倍速、松手复原、长按中水平滑动按 `longPressAdjustedMultiplier` 全量程调速并夹到 [1.0, 5.0]、HUD 显示 `formatSpeedMultiplier`）；桌面/TV（非 `InputProfile.Touch`）不显示滑动手势与长按倍速这类「安卓独占」设置项。原因：纯函数 `longPressAdjustedMultiplier` / `formatSpeedMultiplier` / `formatDownloadRate` 已单测覆盖，两端引擎 `cache-speed` 接入与全链路 UI 均编译通过，但真实缓冲速率、电量广播、系统时间刷新、长按手感与平台档位隐藏需真机/桌面确认。

## Stage 7

- [ ] 在 Stage 7 补充：为 `AppFileSystem` 增加大文件流式读写契约，避免下载视频或压缩包等大文件通过 `readBytes()` / `writeBytes()` 一次性进入 JVM 堆内存。原因：Stage 7 下载、离线与后台执行会引入大文件读写场景，当前 Stage 3 只实现既有基础文件契约。

## Stage 8

- [x] 在 Stage 8 补充：实现收藏状态的通用建模、展示与写入能力，并核对 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`。原因：ADR-0012 已评估 `IsFavorite` 不属于 Stage 5 播放业务层交付范围，收藏会影响 domain、Details 动作和 datasource user-data 写入契约，应作为独立功能处理。完成：见 Stage 8 plan v1.40。
- [ ] 在 Stage 8 补充：评估弱设备播放性能 gating，例如按设备/平台档位决定高负载 HEVC 10bit / 4K 内容是否请求转码。原因：Stage 6 P0 的 DeviceProfile 按”能 decode”声明，硬解失败由 mpv 运行时回退处理；性能策略需要设备档位、体验阈值和可观测指标，不适合作为 Stage 6 P0 前置条件。
- [ ] 在 Stage 8 补充：轨道选择持久化的 TV 焦点体验。原因：详情页轨道选择器在 Stage 8 只建立 wrapper 与 layout 扩展点，DPAD 焦点记忆、focusGroup 边界等完整遥控器体验留给后续 TV 深化阶段。见 ADR-0023。
- [ ] 在 Stage 8 补充：轨道选择持久化 key 从 `serverId + mediaId` 迁移到 `serverId + externalIds`。原因：`mediaId` 来自 Emby `Item.Id`，服务器重扫可能失效；episode 级 `externalIds` 当前不映射且 Emby 常缺失，迁移需先补 episode ProviderIds 映射与回退策略。见 ADR-0023 Assumptions。
- [ ] 在 Stage 8 补充：修复 `DataModuleTest.realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided` 陈旧断言。原因：`dataRealServerModule` 早已将 `MediaRepository` 绑定从 `RealMediaRepository` 改为 `CachingMediaRepository`（依赖 `PlatformServices` 构造 `YanamixCache` SQLDelight driver），但该测试仍只注入 Fake 支撑依赖且断言 `RealMediaRepository`，导致 `NoDefinitionFoundException: PlatformServices`。该失败在本计划改动前的干净 HEAD 即存在（已用 git stash 验证），与详情页布局/轨道选择无关；修复需补 commonTest 侧可用的 Fake `PlatformServices` 与 cache driver，属独立测试基建工作。
- [ ] 在 Stage 8 补充：移除 `feature:person-details` 模块 `build.gradle.kts` 中冗余的 `implementation(projects.shared.data)` 依赖。原因：该模块源码未使用 data 层类型（`MediaRepository` 从 app-shell 构造参数注入，与 `PersonDetailsRoute` 一致），是 ADR-0024 落地时遗留的构建配置冗余；`feature:library-browser` 已按 `01-initial-project-structure.md` 依赖图正确不依赖 data（见 ADR-0025），person-details 应同步修正以保持 feature 模块依赖边界一致。

## Stage 9

## Stage 10

## 弹幕

- [x] 在弹幕 D5 补充：实现弹幕源凭证配置 UI，让用户能在设置中填入弹弹play AppId/AppSecret 并持久化到 `TokenStore`。原因：D2 已让 `DandanplayProvider` 进入 DI 并接入 `AppLogger`，但 D5 设置 UI 尚未完成，用户目前没有 UI 入口配置弹弹play 凭证；凭证为空时弹弹play API 会拒绝搜索/拉取弹幕（日志会暴露「AppId 未配置」警告，但用户无填写入口）。完成：D5 设置页「弹幕」分区已实现弹幕源登录对话框，AppId/AppSecret 写入 `TokenStore`（key `dandanplay.appId` / `dandanplay.appSecret`）。
- [ ] 在弹幕 D7 补充：实现 `DanmakuSpan.Emoji` 图片渲染（Coil3 异步加载 + `inlineContent` / `drawImage`）。原因：D6 已让 DanmakuHost 消费 `richContent` 并支持 Unicode emoji 文本直绘，但 `DanmakuSpan.Emoji` 的图片 id 当前无 URL 映射源——唯一 provider 弹弹play 不产生有意义的 emoji 图片 id；待接入含表情图片集的源（如 B 站）时再补 emoji id→图片 URL 映射与异步图片渲染。

## 待分配阶段

- [ ] 在待分配阶段补充：恢复 Linux libmpv native runtime sourcing、surface binding 决策、packaging 与真实播放验证。原因：Stage 6 当前按 ADR-0018 暂不提供 Linux runtime，也不做 Linux 测试，但 Linux 仍是长期目标平台。
- [ ] 在待分配阶段补充：实现 Emby 服务器备选线路的手动切换 / 自动故障切换和诊断展示。原因：Stage 8 当前只完成添加服务器弹窗、登录请求和持久化契约，媒体读取与播放链路仍使用主线路；线路切换需要单独定义 data/datasource 网络策略、错误分类和可观测信息。
- [ ] 在待分配阶段复查：进出播放器视频区一帧白闪（Compose Desktop heavyweight interop 洞清屏色）。原因：进入切入 / 退出切走的瞬间，SwingPanel（mpv `--wid` heavyweight Canvas）的 interop hole 在 peer 挂载/卸载的单帧露出 Skiko GPU 合成清屏白。已用视觉诊断逐层证伪：Canvas peer 背景（红诊断不变红）、SwingPanel interop background（绿诊断中间仍白）、SkiaLayer AWT 背景（设黑无效）、顶层 Window 背景（页面边缘为黑、白只在洞矩形内）、Compose 层背景（都填不进洞）。白锁定在 Skiko GPU 层 interop 洞清屏，所有应用层（AWT/Compose）入口都够不着；无进出动画。继续深挖 Skiko 内部反射改清屏色风险高、跨版本极脆弱、回报低（仅消除一帧、不影响功能），暂记为已知限制。待 Compose Multiplatform 升级（当前 1.11.1）后复查是否提供 interop 洞背景/清屏色公开 API，或改为 SwingPanel 常驻复用（不随页面进出创建/销毁）规避切换帧挖洞。见 `docs/fix-reports/stage-6-fullscreen-enter-no-flash-no-white.md`。
