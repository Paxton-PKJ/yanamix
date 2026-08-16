# Stage Follow-ups

本文件用于记录开发过程中发现的、需要在后续阶段补充处理的事项。

**这是待办清单，不是留痕文件。** 条目只写「要做什么 / 为什么延后 / 怎么验证」；完成后标记
`- [x]` 并把正文压到一句话 + 指向权威文档的引用（ADR / stage plan / fix-report / spike），
详细留痕与完成证据一律写在那些文档里，不在本文件展开——否则未完成事项会被淹没。

## Stage 1

## Stage 2

## Stage 3

## Stage 4

- [x] 在 Stage 4 补充：评估并设计 desktop 端系统级安全存储接入（OS keychain / credential manager 或等价平台能力）。见 ADR-0011。
- [x] 在 Stage 4 补充：扩展 `NetworkMonitor` 对真实网络链路的诊断能力，并评估 Flow 动态网络状态契约。见 ADR-0011。

## Stage 5

- [x] 在 Stage 5 补充：评估是否把收藏状态纳入 domain 通用模型或独立用户数据模型。见 ADR-0012（结论：延期到 Stage 8 独立处理）。
- [x] 在 Stage 5 补充：验证 `DatasourcePlayback -> PlayerMedia` 的 resolver 边界，并用 fake player 完成真实 Emby item 的播放准备流程。见 Stage 5 plan v1.6 / v1.11。

## Stage 6

- [x] 在 Stage 6 补充：接入 mpv 真实后端时验证 `PlayerCapabilities` 能力适配、真实播放、轨道/清晰度选择、surface 生命周期、HTTP headers、HLS/转码流与进度回传。见 Stage 6 plan。
- [x] 在 Stage 6 补充：验证 mpv 事件流符合服务端请求频率策略，并补齐 seek / pause / `IsPaused` / buffering / 错误事件到 reporter 字段的映射。见 ADR-0013、Stage 6 plan。
- [x] 在 Stage 6 补充：完成 libmpv 原生接入 spike（首帧渲染、direct/HLS、headers、线程模型、HLS seek、native packaging、license gate）。见 ADR-0016、`docs/spikes/stage-6.1-libmpv-native-render-validation.md`。
- [ ] 在 Stage 6 补充：MediaMP 0.3.0 能力放宽后的真机 direct play 验收（ADR-0047）。待逐项确认：AC-3、DTS（含 DTS-HD MA）、TrueHD、Vorbis、ALAC 音轨；MPEG-2、VC-1 视频；AVI、ASF/WMV 容器。验证方法：播放时看 Emby 服务端会话是 Direct Play 而非 Transcode，并确认音画正常。同时确认 **FLV 源仍走转码**（runtime 未启用 flv demuxer，能力未申报）。E-AC-3 已验证通过，见 ADR-0047。原因：能力申报与 runtime 实际能力的一致性已由 `MediampRuntimeDecoderMatrixTest` 自动守住，但「Emby 协商结果确实变为 direct play 且真实片源播放正常」需要真实服务端与真实片源，无人值守无法完成。
- [ ] 在 Stage 6 补充：MediaMP 0.3.0 state-v2 迁移后的真机行为回归（ADR-0047）。重点验证被重写的路径：换集时**不出现「未装载」闪烁**（`loadInProgress` 屏蔽装载窗口内的 Idle/Opening 直译）；换集后按延续的播放意图自动续播且从记忆位置起播（起播位置改由 `setMediaData(startPositionMillis)` 原生下发，不再手写 mpv `start` 选项）；seek 完成提示来自上游 `PlaybackEvent.SeekCompleted`（不再轮询 `seeking`），拖动进度条手感正常；自然播完触发自动下一集（`MediaEnded` 事件），手动 stop **不**被误判为播完；打开不存在/不可达的源时报错来自 `setMediaData` 抛出的 `PlaybackException`，UI 显示明确错误而非静默卡住。原因：合成源自动化回路已覆盖 load/play/seek/stop/换集的状态与事件序列，但真实 Emby 流的网络缓冲、真实时长与自动下一集时序需真机确认。
- [ ] 在 Stage 6 补充（低优先）：为 RM/RMVB 容器新增 `PlayerMediaContainer.Rm` 能力枚举。原因：MediaMP 0.3.0 runtime 已启用 rm demuxer，但 Yanamix 的 `PlayerPlaybackProfile` / `DatasourcePlaybackProfile` 两个公共枚举无对应项，新增需同时改动两处穷尽 `when` 映射（`PlayerPlaybackProfileMapper` / `EmbyDeviceProfileMapper`）。ADR-0047 判定该收益仅覆盖边缘容器、与升级主线无关，故本次不做。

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

- [ ] 在 Stage 6 补充：常驻倍速控件（overlay 左中部竖列）的返回键折叠与 TV / 遥控器方向键导航（grilling Q7 第三法 + Q10）。两项待办：(a)「返回键折叠展开轮盘」——需把 app-shell 的 `systemBackHandler`（LIFO 槽位）下钻到 `video-player-ui`，或在 overlay 层引入等价 BackHandler expect/actual，使展开时返回键先折叠轮盘而非退出播放器；属跨模块导航流变更（中变更，需 ADR）。(b)「Remote 方向键滚动 / OK / 返回折叠」——收起态三元素 DPAD 可达、展开态方向键上下滚动一档、OK/返回折叠；`video-player` 整层当前无按键/焦点处理代码。原因：与「选集抽屉 TV 焦点导航」同模式——先交付指针/触摸交互，遥控焦点基础设施需真机验证焦点行为，且 expect/actual 按键捕获属中变更。已落地的触摸/指针交互见 fix-report `stage-6-player-playback-speed-control.md`。

## Stage 7

- [ ] 在 Stage 7 补充：为 `AppFileSystem` 增加大文件流式读写契约，避免下载视频或压缩包等大文件通过 `readBytes()` / `writeBytes()` 一次性进入 JVM 堆内存。原因：Stage 7 下载、离线与后台执行会引入大文件读写场景，当前 Stage 3 只实现既有基础文件契约。

## Stage 8

- [ ] 在 Stage 8 补充：在真实 Android 与 TV/遥控器环境复验详情页跨服务器海报背景卡。验证：`140.dp × 210.dp` 卡片在触控窄屏横向 rail 中不被压缩；Primary 海报加载/失败时文字保持可读；Checking、失败、当前/优选右上角主题圆标与三段真实质量信息不溢出；TV 焦点使整卡在预留阴影空间内放大并显示阴影，rail 不重排且阴影不被卡片覆盖；当前服务器卡不可点击、其他服务器卡正确导航。原因：本轮已有 Desktop 800×600 真实运行基础，但没有 Android 真机或 TV 遥控器环境，不能以编译代替触控和 DPAD 视觉证据。

- [ ] 在 Stage 8 补充：人工 Desktop 与 TV/遥控器复验“聚合与优选”详细顺序交互。验证：Desktop 指针拖动八项手柄可跨行重排、拖拽结束只持久化一次、写失败恢复最后成功顺序；TV/DPAD 可聚焦每项上移/下移按钮，首项上移与末项下移禁用，返回后顺序保持。原因：本轮 Desktop 已验证八项展示、上下按钮、恢复默认、两级禁用与三预设，代码复用现有 `LibraryCategoryManager` reorderable 范式；Computer Use 通用 drag 未触发 Compose reorder，不能以手柄存在或自动化坐标拖拽代替人工/遥控器验收。

- [ ] 在 Stage 8 当前任务补充：按 ADR-0030 v1.8 / Stage Plan v1.157 完成媒体库整页图片链式预热，并在 Android/Desktop 真实运行中验证终态遍历、磁盘复用、无重复网络、handle 与内存行为。原因：v1.156 只规划单相邻 MediaRow tracer，已被用户最终“全部实际图片后台预热”目标取代。

- [x] 在 Stage 8 补充：实现收藏状态的通用建模、展示与写入能力。见 ADR-0012、Stage 8 plan v1.40。
- [ ] 在 Stage 8 补充：实现媒体库纵向 LazyColumn 的 rail 级窗口外预加载。原因：ADR-0030 图片加载策略 grilling 决定了纵向也预取紧邻视口外的下一个 rail（5c/13a），但纵向预加载需要在 LibraryContent 层追踪各 rail 的「可见卡片已尝试结束」状态并跨 rail 类型（CategoryRail / WatchHistoryRow / MediaRow）提取预加载图片 URL，状态上提与异构 rail 抽象成本较高；本轮 v1.95 先落地横向 per-rail 窗口外预加载（`railPreloadIndexes` + `RailImagePreloadLayers`）与方案 C 动画/退避，纵向预加载留待后续。
- [ ] 在 Stage 8 补充：评估弱设备播放性能 gating，例如按设备/平台档位决定高负载 HEVC 10bit / 4K 内容是否请求转码。原因：Stage 6 P0 的 DeviceProfile 按”能 decode”声明，硬解失败由 mpv 运行时回退处理；性能策略需要设备档位、体验阈值和可观测指标，不适合作为 Stage 6 P0 前置条件。
- [ ] 在 Stage 8 补充：轨道选择持久化的 TV 焦点体验。原因：详情页轨道选择器在 Stage 8 只建立 wrapper 与 layout 扩展点，DPAD 焦点记忆、focusGroup 边界等完整遥控器体验留给后续 TV 深化阶段。见 ADR-0023。
- [ ] 在 Stage 8 补充：轨道选择持久化 key 从 `serverId + mediaId` 迁移到 `serverId + externalIds`。原因：`mediaId` 来自 Emby `Item.Id`，服务器重扫可能失效；episode 级 `externalIds` 当前不映射且 Emby 常缺失，迁移需先补 episode ProviderIds 映射与回退策略。见 ADR-0023 Assumptions。
- [x] 在 Stage 8 补充：修复 `DataModuleTest.realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided` 陈旧断言（`MediaRepository` 绑定已改为 `CachingMediaRepository`）。见 `shared/data/src/commonTest/.../DataModuleTest.kt`。
- [ ] 在 Stage 8 补充：修复 `EmbyDatasourceAuthTest` 中 `latestDoesNotRequestDateFields` 与 `searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty` 两个既有失败单测。根因：`latest()` 为两步流程（Step1 `GET /Users/{id}/Items/Latest` 取 IDs → Step2 `GET /Users/{id}/Items?Ids=...` 取详情并按 `EmbyQueryResultDto`（`{"Items":[...]}` 对象结构）反序列化），而测试的单参 `datasourceWith(status, content)` 对**所有**请求返回同一份 bare-array fixture（`latestSuggestionItemsResponse` = `[{...},{...}]`）；fixture 含合法 `Id` 使 Step1 得到非空 IDs → Step2 触发 → 用 bare array 反序列化对象型 `EmbyQueryResultDto` 失败 → `latest()`/`searchSuggestions()` 返回 `Failure`，与断言 `assertIs<Success>` 冲突。该失败在 `new-ui` 与 `media-info-markbutton` **两父分支各自独立**即已存在（已用 media-info worktree 单跑复现 `tests=2 failures=2`），非 `media-info` 合并引入，故合并任务不在其范围内修复。修复方向（择一）：让 fixture 的 Step2 详情请求按 URL 分流返回 `{"Items":[...]}` 对象结构（改用双参 `datasourceWith { url -> ... }` 路由），或使 fixture 无有效 `Id` 令 Step2 不触发以匹配「latest 不请求 date fields」的原始断言意图。原因：属两父分支既有测试缺陷，与本次 `media-info-markbutton` 合并正交，按 AGENTS.md 不在合并中静默改测试。
- [ ] 在 Stage 8 补充：评估聚合搜索是否需套用「可见分类」偏好过滤（ADR-0034）。原因：单服务器搜索会按本服务器已隐藏分类剔除媒体结果（`SearchStateHolder.filterByVisibleCategories`），但聚合搜索（ADR-0042 §4）明确为「同一查询原样扇出、不去重不判同」，`AggregateSearchStateHolder` 当前不套用该过滤——可见分类是单服务器媒体库视图概念，跨服务器聚合下是否、以及如何按各分区自身偏好过滤（需对每个分区 serverId 各取一次 `LibraryCategoryPreferenceRepository.get`）留待后续阶段评估，本阶段不擅自扩展聚合链路职责。
- [ ] 在 Stage 8 补充：三端真机 / 桌面运行时验证手动刷新交互矩阵（ADR-0043 / ADR-0041 §5，fix-report `manual-refresh-three-platform.md`）。验证：触控端各内容页下拉出现 `PullToRefreshBox` 刷新指示、松手触发 `forceRefresh()`、刷新中不闪整页 Loading 且保留旧内容；桌面端页面聚焦时按 F5 触发刷新、右上角 `RefreshOverlayButton` 可点触发、刷新中图标呈进行态；TV 端菜单键触发刷新、`RefreshOverlayButton` 可 DPAD 聚焦并 OK 触发；三端刷新失败时保留旧内容仅清 `isRefreshing`（不覆盖 Error、不伪造成功）；右上角浮层不与左上角 `PageBackButton` / 服务器标识 / 竖屏悬浮导航按钮冲突、不进入横屏侧边栏（ADR-0022）；`YanamixRefreshablePage` 的 `FocusRequester` 抢焦不与页面内搜索框 / 可聚焦元素争焦。原因：本轮已完成十页 wrapper 接线与各 holder `forceRefresh()` + 三类 isRefreshing 形态的单元测试覆盖（六模块 desktopTest BUILD SUCCESSFUL），并核对三端触发均调同一 `forceRefresh()`（C3 静态一致性核对），但下拉手感、F5 / 菜单键真实键事件路由、浮层落点与 TV 焦点、抢焦冲突需真机 / 桌面 `run` 确认，本会话仅做编译 + 单测验证未做运行时验证。
- [ ] 在 Stage 8 补充：评估聚合收藏是否需下沉筛选 / 展示样式切换到聚合链路（ADR-0037 / ADR-0042 §5）。原因：单服务器收藏页支持按类型 / 标签 / 年份 / 分级 / 播放状态本地筛选（`applyFavoritesResultView`，从当前标签已加载结果本地聚合）及展示样式切换（列表 / 海报 / 背景 / 横幅，`FavoritesDisplayStyle` 各标签独立持久化），但聚合收藏（ADR-0042 §5）明确只要求「按服务器分区呈现收藏」，`AggregateFavoritesStateHolder` 当前不提供筛选 / 样式切换——筛选是单服务器已加载结果的本地聚合概念、展示样式是单服务器版式偏好，跨服务器聚合下是否、以及如何呈现（全局统一筛选 vs 各分区独立筛选、各分区各自展示样式）留待后续阶段评估，本阶段固定 2:3 海报轨（集标签 16:9 集卡）不擅自扩展聚合链路职责。
- [ ] 在 Stage 8 补充：移除 `feature:person-details` 模块 `build.gradle.kts` 中冗余的 `implementation(projects.shared.data)` 依赖。原因：该模块源码未使用 data 层类型（`MediaRepository` 从 app-shell 构造参数注入，与 `PersonDetailsRoute` 一致），是 ADR-0024 落地时遗留的构建配置冗余；`feature:library-browser` 已按 `01-initial-project-structure.md` 依赖图正确不依赖 data（见 ADR-0025），person-details 应同步修正以保持 feature 模块依赖边界一致。
- [x] 在 Stage 8 补充：完成主题系统 **P-T2**（预设调色板 12 组）。见 ADR-0031（stage-8-theme-system）v1.2。
- [x] 在 Stage 8 补充：完成主题系统 **P-T3**（系统强调色动态色）。见 ADR-0031（stage-8-theme-system）v1.5。
- [x] 在 Stage 8 补充：完成主题系统 **P-T7**（Shape 系统）。见 ADR-0031（stage-8-theme-system）v1.5。
- [x] 在 Stage 8 补充：完成主题系统 **P-T6 / P-T8**（详情页封面取色 / 媒体库推荐图取色动态主题）。见 ADR-0031（stage-8-theme-system）v1.3 / v1.6（作用域上提至导航壳）/ v1.7（场景色生命周期）/ v1.8（翻页 remount）/ v1.9（上报机制）及其 Revision History。
- [ ] 在 Stage 8 补充：评估「切换服务器时保留旧服务器内容直至新数据就绪」（ADR-0044 v1.1 §5.3 Option B）。原因：本轮切服过渡采用 Option A——`entry<AppRoute.Library>` 内容层包一层 `AnimatedContent`（以 `activeServer.id` 为 key，淡入淡出）柔化「瞬间闪回加载态」。但根因是 `libraryHolder` 以 `activeServer?.id` 为 `remember` key，切服即被重建回 Loading 态，Option A 只淡化闪烁、不消除中间 Loading 帧。Option B 需改造 Holder 生命周期：切服时保留旧 `libraryHolder` 及其已加载内容，待新服务器 `LibraryStateHolder` 拉到首屏数据后再切换、并让过渡在「旧内容 → 新内容」之间发生（而非「旧内容 → Loading → 新内容」）。涉及 `LibraryStateHolder`/`SearchStateHolder`/`FavoritesStateHolder` 的 keyed-remember 重建策略与 app-shell 持有方式，属跨模块状态生命周期改造，不阻塞本轮交付，单独评估。

- [ ] 在 Stage 8 补充：在真实 Android 与 Desktop 运行环境执行缓存/图片矩阵及 H-01–H-04（`0.dp` preload、small→large constrained quality、hero `Size.ORIGINAL` residency、512 MiB/25% capacity）。原因：自动化测试、双平台编译与 SQLDelight migration verification 均已通过，但真实运行环境仍不可用；在取得运行证据前不得调整 sizing/capacity/loader lifecycle。SQLDelight worker native loading 已在 Stage 8 v1.148 通过同版本 DLL fallback 解决；同时复验 v1.153：推荐轮播同一图片 settle 后无黑闪；预加载在目标页可见前完成时翻页无缝直显且无动画；目标页可见时仍 pending，则网络/磁盘/本地异步完成后只播放一次既有 300ms 过渡；并复验图标管理首轮并发缓存完成时无内容反复跳变。

- [ ] 在 Stage 8 补充：在真实 Android、Desktop 与 TV/遥控器环境验证服务器管理 List/Grid 卡片信息密度、长名称/状态换行、网格跨行拖拽、来源比较卡 Checking/失败/自动优选展示及焦点可读性。原因：本轮自动化测试与 Android Mobile/TV/Desktop 三端编译均通过，但当前没有真实运行截图和遥控器焦点证据；取得证据前不得调整卡片宽度或宣称视觉验收完成。

- [ ] 在 Stage 8 补充：在真实 Android 与 Desktop 运行环境验证推荐区 Hero 两段速翻页与背景优先预加载（Stage Plan v1.224 / history v1.224 / fix-report `stage-8-library-recommendation-hero-refactor.md`）。验证：翻页时离场+入场两层背景视差平移且揭示遮罩恒领先图片扫过、无整页硬切/黑闪/布局跳变；左下 Logo/信息行/简介三层错峰滑入、旧层反向滑出、无重影或切字；离屏页按 [当前bg,当前logo,下页bg,下页logo,其余bg…,其余logo…] 背景优先队列预热、活跃并发不超过 `RecommendationPreloadConcurrency=3`、命中磁盘零重复网络；Logo 加载中显示标题文本且信息行不跳动、预热命中直显无额外淡入；快速连点 / 自动轮播 vs 手动 / 加载中翻页 / 翻页中加载 / 列表刷新等竞态下最终停在最后一次用户意图、无动画堆叠。原因：本会话仅完成纯函数单测 + Desktop/Android 编译验证，动画手感、视差/遮罩速度差观感、预热时序与竞态需真机 / 桌面 `run` 确认。

- [ ] 在 Stage 8 补充：在真实 Android 与 TV/遥控器环境验证聚合搜索、收藏、历史的分区标题行在窄屏、长服务器名和 DPAD 焦点下仍按“页面刷新按钮 → 服务器名称”显示，所有终态重试图标均可聚焦，Loading/终态切换不推动标题且动画观感自然，4.dp 视觉间距不过密，Degraded 错误文本保持在标题下方。原因：本轮已由真实生产 Screen 的 Desktop Compose bounds/截图与手动时钟测试覆盖 Loading、Degraded、Success、过渡中间帧和间距，但未执行移动端窄屏和 TV 遥控器运行时视觉/焦点复验。

## Stage 9

## Stage 10

## 弹幕

- [x] 在弹幕 D5 补充：实现弹幕源凭证配置 UI（弹弹play AppId/AppSecret 持久化到 `TokenStore`）。见 `DanmakuSettingsStateHolder`、ADR-0032（dandanplay-compatible-provider）。
- [ ] 在弹幕 D7 补充：实现 `DanmakuSpan.Emoji` 图片渲染（Coil3 异步加载 + `inlineContent` / `drawImage`）。原因：D6 已让 DanmakuHost 消费 `richContent` 并支持 Unicode emoji 文本直绘，但 `DanmakuSpan.Emoji` 的图片 id 当前无 URL 映射源——唯一 provider 弹弹play 不产生有意义的 emoji 图片 id；待接入含表情图片集的源（如 B 站）时再补 emoji id→图片 URL 映射与异步图片渲染。

## 待分配阶段

- [ ] 在待分配阶段补充：**在一台真正生成了 Emby 预览帧的服务器上验收进度条悬停缩略图**。
  当前已实测的 10 台服务器（4.8.0.0 / 4.8.0.62 / 4.9.3.0 / 4.9.5.0）`/Items/{Id}/ThumbnailSet`
  全部返回 `200 + Thumbnails: []`（未生成），因此"图片确实出现且画面与悬停位置对应"这一条无法在
  无值守环境完成。需验证：图片出现在时间上方且内容对应该时间点；快速扫动不出现旧位置的图；
  同一采样帧区间内反复移动只下载一次（看 Emby Dashboard 请求数或应用日志）；Emby Dashboard 的
  会话列表**不新增播放会话**、不产生新 `PlaySessionId`。
  生成方式：Emby 服务端媒体库设置里开启缩略图/预览图生成（`SaveLocalThumbnailSets` /
  `ThumbnailImagesIntervalSeconds`），或对单条媒体触发一次元数据刷新并勾选提取缩略图。
  已完成的部分：协议形状、支持性判定口径、映射与缓存/加闩逻辑均已实测确证或单测覆盖，
  见 `docs/protocols/01-emby.md` v1.24 与 `RealSeekPreviewProviderTest`。

- [x] ~~在待分配阶段补充：磁盘缓存设为「不启用」时，进度条缓存段在片子下完前不显示~~。
  **结论已更正（2026-08-15 实测）**：该现象与磁盘缓存开关无关，根因是 `seekable-ranges` 的末端
  只能落在**已缓存的关键帧**上——当时的样片 10 秒只有 2 个关键帧（GOP 8.33 秒），故缓存到第二个
  关键帧之前 ranges 恒为 `[]`。用 GOP 2 秒的样片复测：磁盘缓存**关闭**时 ranges 从第 2 秒起即
  实时可见并持续更新，反复 seek 后也正常呈现多段孤岛。候选解法「强制 `demuxer-seekable-cache=yes`」
  经实测**无效**（ranges 反而更晚出现），已废弃。见 ADR-0048 v2.0 与
  `docs/spikes/memory-cache-pruning-and-seekable-ranges.md`。
- [ ] 在待分配阶段补充：MediaMP 提供全平台 mpv 内核后，把「设置 → 播放器 → 播放缓存」接入全部
  平台并下线自构建 mpv 后端。原因：ADR-0048 v2.0 按 mpv 原生 demuxer cache 模型重建了该缓存
  系统，本阶段仅对接 MediaMP 后端；自构建后端与设置项完全脱钩，各自沿用内置行为（桌面经典在
  `windowsMpvInitialOptions` 显式声明 512/256 MiB；**Android 不声明任何 demuxer 缓存选项，用
  mpv 上游默认值**），避免同一套设置在两个后端上表现不一致。接入时：装配处把
  `PlayerSettingsRoute(cacheRepository = ...)` 改传非 null 即全端显示该分组（UI 与状态层平台
  无关、零改动），并按 v2.0 口径下发 `cache-secs` / `demuxer-max-bytes` /
  `demuxer-max-back-bytes` / `demuxer-donate-buffer=no` / `cache-on-disk`，**不要**重新引入
  任何应用侧的缓存淘汰或容量上限逻辑。
- [ ] 在待分配阶段评估：是否实现独立的 Session Disk Cache（客户端稀疏临时文件 + 自定义容量上限）。
  原因：ADR-0048 v2.0 已确认 mpv `cache-on-disk` **无法**提供"写满即停、此前内容始终有效"的语义
  （mpv 无任何限制该文件大小的选项；且文件里仍有数据 ≠ 该位置仍可 seek，metadata 被 prune 后即
  失效），故磁盘缓存设置已改为纯开关。若产品仍需严格限容，须作为独立功能自建缓存层（HTTP →
  客户端稀疏文件 → mpv），并使用独立的设置项（如「临时播放缓存上限」），**不得**与
  `cache-on-disk` 共用概念。
- [ ] 在待分配阶段验证：ADR-0048 v2.0 缓存重构的真机播放验收。验证：真实 Emby 流下前向预读时长
  档位（30 秒~8 分钟）切换后进度条缓冲段的推进范围随之变化；高码率片源上前向容量档位先触达时
  预读时长确实小于档位值且播放不卡；回退容量档位决定"往回拖多远仍不重新下载"；磁盘缓存开关
  开启后内存占用显著下降而 seekable-ranges 不变；四项均在**下次进入播放页**时生效、不影响当前
  播放。原因：本轮已用真实 libmpv + 本地 range server 完成参数映射回读与缓存行为实测（见
  ADR-0048 v2.0「实测验证」），但真实 Emby 流的网络波动、真实码率与长时间播放的内存曲线需真机确认。
- [ ] 在待分配阶段补充：修复 `SettingsScreenDesktopTest.everySettingsHomeEntryDisplaysAUniformLeadingIcon`
  的陈旧断言。该用例硬编码 `assertEquals(10, iconBounds.size)`，而 `SettingsHomeEntry` 现有 12 项
  （新增 LogViewer / Aggregation 等时未同步）。**属既有失败，非 ADR-0048 v2.0 缓存重构引入**——
  已切回干净 HEAD 单跑复现（同样 `expected:<10> but was:<12>`）。修复方向：断言
  `SettingsHomeEntry.entries.size` 本身，或去掉数量断言只保留"每个入口图标均为 24dp"的原始意图
  （数量由枚举定义即可，再写死一遍等于每加一项都要改测试）。
- [ ] 在待分配阶段验证：临时文件缓存上限的「最低剩余磁盘空间 5 GiB」保护真机触发（ADR-0048 v2.2 /
  fix-report `player-temp-file-cache-limit.md`）。验证：在剩余空间 < 5 GiB 的真实卷上开启临时文件
  缓存模式播放，确认 `cache-on-disk` 被置 no、播放不中断、日志含四个实测值（用量/上限/剩余/保护线）。
  原因：判定逻辑已由 `DiskCacheCutoffTest` 覆盖；**「到量停止写入 + 自动转内存」已真机验收通过**
  （2026-08-15），但按**剩余空间**这一条件触发需要特意构造一块低空间卷，尚未实测。
- [ ] 在待分配阶段补充：恢复 Linux libmpv native runtime sourcing、surface binding 决策、packaging 与真实播放验证。原因：Stage 6 当前按 ADR-0018 暂不提供 Linux runtime，也不做 Linux 测试，但 Linux 仍是长期目标平台。
- [ ] 在待分配阶段补充：实现 Emby 服务器备选线路的手动切换 / 自动故障切换和诊断展示。原因：Stage 8 当前只完成添加服务器弹窗、登录请求和持久化契约，媒体读取与播放链路仍使用主线路；线路切换需要单独定义 data/datasource 网络策略、错误分类和可观测信息。
- [ ] 在待分配阶段复查：进出播放器视频区一帧白闪（Compose Desktop heavyweight interop 洞清屏色）。原因：进入切入 / 退出切走的瞬间，SwingPanel（mpv `--wid` heavyweight Canvas）的 interop hole 在 peer 挂载/卸载的单帧露出 Skiko GPU 合成清屏白。已用视觉诊断逐层证伪：Canvas peer 背景（红诊断不变红）、SwingPanel interop background（绿诊断中间仍白）、SkiaLayer AWT 背景（设黑无效）、顶层 Window 背景（页面边缘为黑、白只在洞矩形内）、Compose 层背景（都填不进洞）。白锁定在 Skiko GPU 层 interop 洞清屏，所有应用层（AWT/Compose）入口都够不着；无进出动画。继续深挖 Skiko 内部反射改清屏色风险高、跨版本极脆弱、回报低（仅消除一帧、不影响功能），暂记为已知限制。待 Compose Multiplatform 升级（当前 1.11.1）后复查是否提供 interop 洞背景/清屏色公开 API，或改为 SwingPanel 常驻复用（不随页面进出创建/销毁）规避切换帧挖洞。见 `docs/fix-reports/stage-6-fullscreen-enter-no-flash-no-white.md`。注：该问题仅存在于 mpv `--wid` 后端路径；MediaMP Compose 画布后端（feature/windows-mediamp-mpv 起为桌面默认）视频在 Compose 树内、无 interop 洞，天然无此白闪。
- [ ] 在待分配阶段观察：MediaMP 后端长时间播放 + 连续窗口 resize 后一次性观察到 Skiko 0.144.6 `Direct3DContextHandler_flush` `EXCEPTION_ILLEGAL_INSTRUCTION` 进程崩溃（多显卡环境：NVIDIA RTX 3050 Ti + Zako/OrayIdd/GameViewer 三个虚拟显示适配器）。后续会话未复现。若再现按 `docs/mediamp-mpv/mediamp-integration.md` §10 排查（虚拟显卡干扰 D3D12 设备选择；`skiko.gpu.priority` 对照）。
- [ ] 在待分配阶段补充：MediaMP 后端真机长测验收——真实 Emby 流的进出播放页多次循环（泄漏观察）、换集/换清晰度/外挂字幕/统计层/倍速/弹幕全功能过一遍、全屏进出与 DPI 切换、~~eac3/dts 源确认服务端转码路径工作~~（**已随 MediaMP 0.3.0 失效**：runtime 现已支持 eac3/dts，该验收项改为下方新增的 direct play 验收）。原因：本会话已完成合成源自动化回路测试与真机短时播放（hevc+d3d11va 硬解、D3D12 surface 渲染、弹幕装载确认），无人值守下无法完成需要人工目视/长时间的验收项。
- [ ] 在待分配阶段补充：MediaMP 后端接入 Android/macOS/Linux 平台实现（MediaMP 已具备对应渲染路径；接入步骤见 `docs/mediamp-mpv/mediamp-integration.md` §7）。原因：本阶段任务范围仅 Windows。
