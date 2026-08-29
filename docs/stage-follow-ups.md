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

- [x] 在 Stage 6 补充：修复 `DanmakuHostStateTest.rolling_danmaku_entersOnDifferentTracks` 的确定性。已改为相同文本（相同确定性错峰）+ 100ms 原始入场差，严格验证占用时间内必须分轨；见 `docs/fix-reports/danmaku-render-frame-pacing.md`。
- [ ] 在 Stage 6 补充：Android 真机验证移动端播放器 overlay 触摸手势（ADR-0037 / fix-report `stage-6-mobile-player-touch-gestures.md`）。验证：水平拖动满屏宽 ≈ 整片时长、向右快进/向左快退、抬指跳到目标且中央 seek 预览 HUD 显示「目标/总时长 + 带符号增量」，总时长未知时不响应；左半屏竖滑向上增亮/向下变暗且**右**半屏显亮度条、退出播放器后亮度恢复跟随系统（会话内不持久化）；右半屏竖滑向上/向下调音量且**左**半屏显音量条、系统音量 HUD 不弹出（`setStreamVolume flag=0`）；主轴锁向手感（斜向起手 `|dx|≈|dy|` 归类、越 touchSlop 前轻触仍作点按唤醒、先水平后竖直抖动不误切轴）；展开选集/弹幕面板时手势整层让位、面板滚动正常；硬件音量键与音量手势并存无冲突。原因：三个纯映射函数（`seekTargetMillis` / `verticalAdjustFraction` / `formatSignedClock`）已单测覆盖、androidMain 与 commonMain 均编译通过，但手势手感、主轴锁向阈值、窗口亮度/系统音量真实副作用与会话恢复需真机确认；必要时据手感微调 slop 主轴判定阈值。

- [ ] 在 Stage 6 补充：Android 真机 + 桌面验证「交互与界面选项」子页与 overlay 联动（ADR-0038 / fix-report `stage-6-player-interaction-and-overlay-options.md`）。验证：设置子页三组开关（滑动手势：亮度/音量/进度；overlay 显示项：缓冲速度/系统时间/剩余电量/logo；长按倍速：主开关 + 倍率滑条 + 长按滑动调速开关）改动即时持久化并即时反映到播放器 overlay；缓冲速度指示接入真实 mpv `cache-speed`（真机弱网/边下边播时随缓冲变化显示 B/s·KB/s·MB/s，缓冲结束归零，本地文件不显示或恒低）；系统时间随时钟每分钟刷新；剩余电量随充放电变化（Android `ACTION_BATTERY_CHANGED`，桌面无能力应隐藏）；长按加速真机手感（长按阈值触发倍速、松手复原、长按中水平滑动按 `longPressAdjustedMultiplier` 全量程调速并夹到 [1.0, 5.0]、HUD 显示 `formatSpeedMultiplier`）；桌面/TV（非 `InputProfile.Touch`）不显示滑动手势与长按倍速这类「安卓独占」设置项。原因：纯函数 `longPressAdjustedMultiplier` / `formatSpeedMultiplier` / `formatDownloadRate` 已单测覆盖，两端引擎 `cache-speed` 接入与全链路 UI 均编译通过，但真实缓冲速率、电量广播、系统时间刷新、长按手感与平台档位隐藏需真机/桌面确认。

- [ ] 在 Stage 6 补充：常驻倍速控件（overlay 左中部竖列）的返回键折叠与 TV / 遥控器方向键导航（grilling Q7 第三法 + Q10）。两项待办：(a)「返回键折叠展开轮盘」——需把 app-shell 的 `systemBackHandler`（LIFO 槽位）下钻到 `video-player-ui`，或在 overlay 层引入等价 BackHandler expect/actual，使展开时返回键先折叠轮盘而非退出播放器；属跨模块导航流变更（中变更，需 ADR）。(b)「Remote 方向键滚动 / OK / 返回折叠」——收起态三元素 DPAD 可达、展开态方向键上下滚动一档、OK/返回折叠；`video-player` 整层当前无按键/焦点处理代码。原因：与「选集抽屉 TV 焦点导航」同模式——先交付指针/触摸交互，遥控焦点基础设施需真机验证焦点行为，且 expect/actual 按键捕获属中变更。已落地的触摸/指针交互见 fix-report `stage-6-player-playback-speed-control.md`。

## Stage 7

- [ ] 在 Stage 7 补充：为 `AppFileSystem` 增加大文件流式读写契约，避免下载视频或压缩包等大文件通过 `readBytes()` / `writeBytes()` 一次性进入 JVM 堆内存。原因：Stage 7 下载、离线与后台执行会引入大文件读写场景，当前 Stage 3 只实现既有基础文件契约。

## Stage 8

- [x] 在 Stage 8 补充：媒体库首次进入已完成结构化并发读取并保持最终原子提交；原“无隐藏分类跳过 attribution”经变异验证会破坏本地隐藏过滤，已标记 Superseded。见 `docs/stages/changes/stage-8-library-first-entry-loading-optimization.md` v1.2；若仍需“首帧立即有内容”，另立首屏状态模型大变更。
- [x] 在 Stage 8 补充：修复媒体库结构化并发触发的 `Media repository storage failure`。根因是不同 cache identity 共用单一 SQLDelight/JDBC driver 时事务重叠；`CachingMediaRepository` 已串行化写临界区且保留网络并发。见 `docs/fix-reports/stage-8-library-storage-concurrency-failure.md`。

- [x] 在 Stage 8 补充：缓存 MISS/SWR/ForceRefresh 统一同 identity single-flight，并以 generation + SessionSnapshot 阻止乱序与跨账号提交。见 ADR-0060、Stage Plan v1.247。
- [x] 在 Stage 8 补充：完成媒体聚合根、媒体子资源和独立用户状态重构。v1.263 已完成普通资料 source contribution/canonical 投影、来源退休回退与旧共享根定向失效；v1.255-v1.261 已完成用户状态、图片、播放轨道 ownership。季集/演员/章节继续由 `CachedMediaDetail` 整体快照拥有，独立生命周期另立需求。见 ADR-0057、ADR-0061、cache redesign change proposal。
- [x] 在 Stage 8 补充：将 watched/resume/favorite 从媒体资料行拆至 `CachedMediaUserState`。见 Stage Plan v1.250；图片、播放轨道与普通资料 ownership 已在 v1.255-v1.263 完成。
- [x] 在 Stage 8 补充：完成缓存结构化生命周期与事件观测。v1.259 已完成刷新事件 Server→User 精确过滤；v1.264 补齐 endpoint retirement、reference-safe GC 与 session rejection intent 日志和直接测试。`MutableSharedFlow(DROP_OLDEST)` 不暴露被覆盖旧元素，精确 dropped-count 明确不伪造；若未来必须提供该指标，需另立显式可计数队列设计。见 ADR-0061。
- [x] 在 Stage 8 补充：提供 user-scope 缓存清理并让生产刷新事件携带 user identity。endpoint family/version 退休与完整可证明观测已在 v1.264 补齐。
- [x] 在 Stage 8 补充：将 `CachedGenre` 绑定精确 `cache_key`，纳入版本退休和快照完整性。见 Stage Plan v1.251。

- [x] 在 Stage 8 补充：媒体库页 `load()` 失败语义已完成并由 ADR-0062 收口。当前失败分区保留上一轮 items 并标记 `Degraded`；只要任一分区仍有本轮或旧内容就保持内容态并显式提示，只有冷加载且所有分区均无可保留内容时才进入整页 `Error`。旧“全部分区失败仍为整页 Error”的无条件表述已废弃 / Superseded。
- [x] 在 Stage 8 补充：媒体详情页进入加载态。**已于 2026-08-25 完成（ADR-0053）**：走候选路径 (b)，新增窄接口 `CachedMediaSummarySource` 按 media_id 直取条目摘要，首屏先画摘要态、`details()` 到达后原子替换。原判断「本地无任何缓存」不成立——摘要行一直在 `CachedMediaItem` 里，缺的只是读入口。
- [x] 在 Stage 8 补充：`CacheMappers.toDomain` 的损坏 `type` / `kind` 不再默认 `Unknown` / `Primary`，媒体、媒体库、题材完整快照统一判 `Corrupt`。见 Stage Plan v1.262、ADR-0061。
- [ ] 在 Stage 8 补充：分区浏览页首次进入某个库仍必然缓存 MISS + 真联网。原因：根媒体库页 rail 的 `browse`（`sort=CreatedAt/Desc, limit=15`）与分区页的 `browse`（无 sort、全量）语义不同，缓存键天然不同、无法「对齐」（调研报告 §八之三）。真正的修法是「条目仓库 + 客户端排序/截取」（提案选项 b），需单独立项，勿与 cache-first 混做。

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
- [ ] 在 Stage 8 补充：三端真机 / 桌面运行时验证手动刷新交互矩阵（ADR-0043 / ADR-0041 §5，媒体库补充见 ADR-0062，fix-report `manual-refresh-three-platform.md`）。验证：触控端各内容页下拉出现 `PullToRefreshBox` 刷新指示、松手触发 `forceRefresh()`、刷新中不闪整页 Loading 且保留旧内容；桌面端页面聚焦时按 F5 触发刷新、右上角 `RefreshOverlayButton` 可点触发、刷新中图标呈进行态；TV 端菜单键触发刷新、`RefreshOverlayButton` 可 DPAD 聚焦并 OK 触发；三端刷新失败时不覆盖整页 Error、不伪造成功，保留旧内容并清 `isRefreshing`，其中媒体库页按 ADR-0062 进入带可见错误胶囊的 `Partial`，其它页面沿用各自既定错误呈现；右上角浮层不与左上角 `PageBackButton` / 服务器标识 / 竖屏悬浮导航按钮冲突、不进入横屏侧边栏（ADR-0022）；`YanamixRefreshablePage` 的 `FocusRequester` 抢焦不与页面内搜索框 / 可聚焦元素争焦。原因：本轮已完成十页 wrapper 接线与各 holder `forceRefresh()` + 三类 isRefreshing 形态的单元测试覆盖（六模块 desktopTest BUILD SUCCESSFUL），并核对三端触发均调同一 `forceRefresh()`（C3 静态一致性核对），但下拉手感、F5 / 菜单键真实键事件路由、浮层落点与 TV 焦点、抢焦冲突需真机 / 桌面 `run` 确认，本会话仅做编译 + 单测验证未做运行时验证。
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

- [x] 在 Stage 8 补充（**最高优先级**）：真机大窗口验收 ADR-0033 v1.8「主题门控登记空档」修复。**已验收通过（2026-08-24）**，用户真机主观判定：「在数据已预热完成的情况下，动画启动卡顿，启动后动画没有明显掉帧」——即档③ 退化为档②，与预期一字不差。**B（动画期持续掉帧）结案。** 遥测侧：进入方向动画 p50 47.55 → 13.95ms、帧/段 10.5 → 25。注意遥测只支撑「灾难性区间消失」这一量级结论，不支撑四档排序（三条局限见台账）。

- [ ] 在 Stage 8 补充（**当前最高优先级**：主诉路径上唯一还能感知的缺陷）：治理 C1+C2 两个连续长帧。**C 的定义已修订**（台账 §一之二）：不是一个长帧而是两个——`点击 → [C1 启动前帧 36–55ms：目标页首次组合/布局] → [C2 动画第 1 帧 52–86ms：目标页首次绘制] → 其后各帧贴预算`，合计 90–140ms。判据：进入方向 19 段里 18 段的最差帧就是动画第 1 帧；四档 C2 均值 51.87（都关）/54.25/61.03/86.10ms。**C2 此前从未单独量过**，且它作为 35 个样本里的一个离群值被动画期分布指标掩盖（中位数几乎不动、掉帧率只 +1/35）——这正是「B 指标看起来快达标而用户仍觉卡」的原因。两者的驱动因素都是**目标页真实内容**（档① 模糊全关时 C2 仍 51.87ms；归档档位 G 换纯色后 C1 塌到 2.3ms），不是模糊层、不是导航机制。前置：先给探针把 C2 单列，再做单变量。**已完成的分解（台账 §一之三/一之四）**：C1 ≈ 来源页 21ms + 目标页 32ms + 机制 2ms（**两页都要付**，纯色地板 2.3ms 说明导航机制自身几乎不占）；C2 ≈ 目标页首绘，其中卡片级离屏层 28ms + 图片像素 38ms **大致相加、无单一主因**（合计占可去掉总量的 84%）。**下一步已定（用户 2026-08-24）**：只做「缩放态才离屏」——`MediaPoster` 与 `LibraryBrowserScreen` 改为 `compositingStrategy = if (imageScale != 1f) Offscreen else Auto`，依据是该处注释自陈其存在理由只为「消除**缩放**图层内圆角抗锯齿丢失」，而整窗网格里同时只有一张卡片处于缩放态；静止态圆角走普通 clip、视觉不变。前置：① 目视确认静止态圆角无可见劣化；② 按中变更补 ADR。图片那 38ms 暂不动（偏离 ADR-0030/0045 的 `Size.ORIGINAL` 锐利度决策可能发糊，或需改变页面出现方式），留待另行决定；C1 暂无手段。

- [ ] ~~在 Stage 8 补充（**最高优先级**：命中用户主诉路径）：治理媒体库→**分区浏览**过渡的动画期掉帧——两个整页级 blur 层共存~~ **2026-08-24 降级为「暂不重启」**：用户 2×2 单变量证明动画期掉帧主因是主题门控登记空档（见上两条），本项此前测到的 47.55 → 16.31ms 收益，绝大部分实际来自「不再每帧重跑卷积」这一乘数被削弱，而非「少了一层模糊」。B-2 已修，**须先在新基线上重测**才知两层共存还剩多少成本；在此之前不重启（它曾引入真实 UI 缺陷，而收益尚未在新基线上重新证明）。此前登记的前置条件「补记 v1.5 的 UI 现象」随之不再阻塞。原始记录（含两层模糊属意外叠加、`1e98f1df` 早于 `467a60d0`、关掉任意一层即回收到约 10ms 等仍然有效的事实认定）保留于台账 §六 P1 小节。

- [ ] 在 Stage 8 补充：这条路独有的整窗 `alpha<1` 离屏层（台账枚举表 #2）尚未触碰。原因：分区浏览不在毛玻璃场景集合内 ⇒ 图源置空 ⇒ 220ms 全窗淡出，同样构成「两层整窗离屏共存」。同样须在 B-2 修复后的新基线上重测才知是否仍是问题。

- [ ] 在 Stage 8 补充：治理分区浏览页自身绘制成本（P2）。真机实测：blur 全关后媒体库→分区浏览仍 10.31ms（掉帧率 82%）、分区浏览→媒体库 11.79ms（82%）；把该页换成等尺寸纯色后降到 6.09ms/6% 与 7.51ms/20%，贴住 6.04ms 地板 ⇒ 残留 4–6ms 是该页自身绘制。头号嫌疑是卡片级 `CompositingStrategy.Offscreen`（共 9 处：`MediaPoster`、`ContinueWatchingCard`、`DetailsScreen`×4、`LibraryBrowserScreen`、`SearchRoute`、`FavoritesRoute`，用途均为「圆角以带抗锯齿 alpha 蒙版合成」，数量随窗口面积增长）。**下一步应先加单变量验证**（卡片圆角从 `Offscreen` 改为 `clip` 再测一轮）确认后再动。原因：同上，本轮只做调查不做优化。

- [ ] 在 Stage 8 补充：决定是否重开缺陷 C（过渡启动前的单次长帧）。真机实测：真实内容下 24–68ms（4–11 帧一次性丢掉），纯色地板 2.3ms ⇒ 约九成是目标页首次组合/布局/首绘；在五个 blur 档位间无方向性趋势 ⇒ blur 优化对 C 无效。**媒体库↔详情路径的动画期本就贴地板（6.33 vs 6.04），该路径可感知停顿全部来自 C**，是这条路上唯一剩下的可感知缺陷。附带发现：目标页已换纯色时启动前长帧仍有 26.3ms ⇒ 该帧成本并非只来自目标页，来源页首次被光栅化进其动画图层也占一部分。原因：用户曾圈定「1–3 完成后才重开 C」，1–3 已完成，是否重开待用户决定。

- [x] 在 Stage 8 补充：把「卡片级离屏合成仅缩放态」（ADR-0030 v1.13）推广到其余 6 处同形站点——详情页季集/演员/章节卡（`DetailsScreen.kt`）、`FavoritesRoute.kt`、`SearchRoute.kt`。**已于 2026-08-24 完成（ADR-0030 v1.14）**，全仓 9 处门控齐全。暂缓时的两个理由均已解除：静止态圆角已由用户真机目视确认无劣化（6 处与已落地三处是同一渲染形状/圆角/半径），且方向不可能为负。**排除**无 `imageScale` 的两处独立 `Offscreen`（`DetailsScreen.kt:661`、`LibraryScreen.kt:1531`）：那是 hero 底部渐变的 alpha 蒙版合成，功能必需。新增 6 处所在路径（媒体详情/收藏/搜索）未做前后测量，机制同源且方向确定；若需数字可各跑一轮。

- [x] 在 Stage 8 补充：**目视确认**「卡片级离屏合成仅缩放态」后静止态圆角无可见劣化。**已于 2026-08-24 由用户真机确认正常**。收益：启动停顿 141.3 → 88.7ms（−37%）。

- [ ] 在 Stage 8 补充：**删除临时性能实验装置**。清单：`shared/ui/foundation/.../experiment/BlurExperiment.kt`、`.../experiment/ContentExperiment.kt`、`.../experiment/CardRenderExperiment.kt`（调用点只剩 `AsyncMediaImage.kt` 两处：`imagesDisabled` 早返回与 `filterQuality` 覆盖——变量 `posterOffscreen` 已转正并从 9 处产品调用点摘除，见 ADR-0030 v1.13/v1.14）、`shared/app-shell/.../navigation/PageTransitionFrameProbe.kt`（含 `App.kt` 为其新增的 `mediaImageQuality` 的 `collectAsState`）、`app/desktop/build.gradle.kts` 里 7 条 `-P` 透传、`App.kt` 内的纯色占位分支（含「整面点击即返回」），并决定 `RecommendationBackdropBlurDp` / `PersonDetailsPhotoBlurDp` 两个提取常量是保留还是还原为调用点内联。原因：这些是缺陷 ④ / C2 单变量实验的临时装置（缺省全部不生效、生产行为不变）。用户 2026-08-24 明确「临时实验装置待完整解决后删」，而 C1 仍未开工、C2 剩余项仍可能重开，故暂留。

- [ ] 在 Stage 8 补充：修掉两处 hero 底部渐变在 `drawWithContent` 内分配 `Brush`（`LibraryScreen.recommendationHeroBottomFadeModifier` / `DetailsScreen.detailsHeroBottomFadeModifier`）。原因：本轮审计发现，属逐帧分配，但未实测其帧内占比，不在缺陷 B/④ 的已证路径上，故未纳入本轮修复。

## Stage 9

## Stage 10

## 弹幕

- [x] 在弹幕 D5 补充：实现弹幕源凭证配置 UI（弹弹play AppId/AppSecret 持久化到 `TokenStore`）。见 `DanmakuSettingsStateHolder`、ADR-0032（dandanplay-compatible-provider）。
- [ ] 在弹幕 D7 补充：实现 `DanmakuSpan.Emoji` 图片渲染（Coil3 异步加载 + `inlineContent` / `drawImage`）。原因：D6 已让 DanmakuHost 消费 `richContent` 并支持 Unicode emoji 文本直绘，但 `DanmakuSpan.Emoji` 的图片 id 当前无 URL 映射源——唯一 provider 弹弹play 不产生有意义的 emoji 图片 id；待接入含表情图片集的源（如 B 站）时再补 emoji id→图片 URL 映射与异步图片渲染。

## 待分配阶段

- [ ] 在待分配阶段补充：统一设计全应用的本地优先用户操作同步策略。目标是收藏、观看状态等修改先写本地数据库并立即驱动 UI，再将操作写入持久化待同步队列，由后台与服务端收敛；需定义幂等键、顺序与合并、离线重试、账号/服务器隔离、冲突解决、失败可观测性和队列生命周期。原因：当前 Season watched 任务继续采用“服务端写成功后重读真值”，用户已将本地优先策略明确列为后续重要优化，不应在单功能内提前新增重复状态或临时队列。

- [x] 在 Stage 8 补充：**真机实测 ADR-0051（仓储读写离开主线程）对 C1/C2 的影响**。已于 2026-08-24 用同一次坐下的单变量 A/B 完成（临时开关 `StorageDispatcherExperiment`，两轮 `毛玻璃=开 媒体库取色=开 图片档位=Low` 一致）：**C1 mean 39.59 → 30.46（−23%）、median 39.44 → 28.57（−28%）、末 6 样本 −12ms；C2 不变（只比高峰簇 55.49 vs 57.58 = 噪声）；稳态 p50 无回归**。证据 `build/probe-run9a-mainthread.log` / `build/probe-run9b-io.log`，明细见 ADR-0051 Verification 与台账 §一之三 补记。
- [ ] 在 Stage 8 补充：给 `PageTransitionFrameProbe` 注记加 **`库=` / `条目数=`** 两栏。原因：run9 的 C2 两轮都呈双峰（低峰是条目很少的库），导致两轮 C2 均值不可直接比较——这是「样本必须自带标注」同一教训的**第四次**（前三次：三个外观开关、hero 图源分支、图片档位）。C1 不受影响（单峰）。下次要动 C2 之前必须先补这两栏。
- [x] 在 Stage 8 补充：**媒体库页 `load()` 的失败语义**（cache-first 提案 Phase 2 / 原 ③ 折入项）。2026-08-26 建立 `Partial` 后，ADR-0062 于 2026-08-28 继续收口：失败分区保留上一轮 items、以 `Degraded` 表达并提供局部定位/重试；已有任一内容时继续保持内容态，只有冷加载且全部无内容才整页 `Error`。不新增超时、重试上限或截断。
- [x] 在 Stage 8 补充：**媒体详情页的加载态**。**已于 2026-08-25 完成（ADR-0053）**：选了候选 (b)。否决 (a) 的两条硬理由——App.kt 里 15 处调用点全是 `onMediaClick = { ref -> … }`，要改 8 个 feature 模块的公开回调签名；且摘要进 data class 就参与 `equals`/`hashCode`（本条当初记下的那个雷）。(b) 的「升格需动 ADR-0045 §3」这个担心**没有成立**：只加了读路径，reference-safe cleanup 一字未改，行被清掉时接口返回 `NotFound`、页面退回加载态。
- [ ] 在 Stage 8 或后续补充：**搜索结果里的集应否也走 `Details(seriesRef, episodeRef)`**。现状：所有会出现集的入口都专门有 `onEpisodeClick` / `onWatchHistoryClick` 映射到剧集页（收藏页含 Episodes 页签 `FavoritesRoute.kt:395`、聚合收藏、聚合历史、媒体库继续观看、分区浏览继续观看），**唯独搜索没有类型分支**——`SearchRoute.kt:1878-1881` 的 `SearchResult.open` 直接 `onMediaClick(item.ref)`，聚合搜索同构。而搜索确实会返回集（`SearchRoute.kt:422` 专门为 `MediaType.Episode` 解析库归属）。原因：用户明确表示「按我的设计本身不存在 episode 类型详情页」，但代码里这条路可达且 `DetailsPlaybackTarget.kt:54` / `DetailsStateHolder.kt:631,695,709` 的 Episode 分支不是死代码 ⇒ 属导航一致性问题，不属 cache-first 范围，需单独定夺。
- [ ] 在 Stage 8 或后续补充：**集型详情页 hero logo 的一次换图**（ADR-0053 已知未覆盖 2）。详情请求带 `ParentLogoImageTag`（`EmbyDatasource.kt:1363`）、九处列表请求都不带，故父级（剧集）logo 只在详情路径可得 ⇒ 摘要态 hero 显示标题文字、详情到达后换成 logo 图。**不动取色也不动毛玻璃**（那两个都取 backdrop）。原因：本轮按用户判断记为已知项；修它要给所有列表请求加字段（每个列表响应变大）且缓存行内容变化还需递增缓存键，代价与收益不成比例。
- [x] 在 Stage 8 或后续补充：**收藏页 / 聚合收藏页 / 聚合历史页的进页面加载态**。**已于 2026-08-25 完成（ADR-0054）**：`favorites` 的**媒体路径**接进 `cachedLoad(maxAgeMs = 0)`（与 `watchHistory` 同口径），推翻 ADR-0037 §2 关于媒体收藏的不缓存决策；聚合历史页本来就有缓存（ADR-0052），缺的只是 `CachedContentRefreshed` 接线与 `CachePolicy` 通道。当初担心的「四个页签各自建键」不是障碍——键本就按 `mediaTypes` 派生，各页签天然是不同快照。**演员页签仍未覆盖**（见下方新条目）。
- [x] 在 Stage 8 或后续补充：**演员收藏页签的进页面加载态**（ADR-0054 已知未覆盖 1）。**已于 2026-08-26 完成（ADR-0059）**：新建 `CachedPersonList`（按 cache_key 存整份 `List<PersonSearchItem>` blob）+ `CachedPersonDetail`（按 person_id 存整份 `PersonDetail`，含参演电影/剧集）。当初判断「要新建表 + 手写迁移 + 映射，代价与收益不成比例」**部分不成立**：本仓没有 `.sqm` 迁移文件，新表只需 `CREATE TABLE IF NOT EXISTS`（`CacheSchemaMaintenance`），没有旧行要迁移；映射照抄 ADR-0056/0057 的 blob 范式即可。当初「应与人物详情页缓存一并设计」这条判断**成立**，本轮正是一并做的。
- [x] 在 Stage 8 或后续补充：**四份详情页 ADR 的真机验收**。**已于 2026-08-26 由用户确认完成**——用户说明：本分支每次提交的修改都做过真机验收，ADR-0055（跨服判同改手动）、ADR-0056（详情整份入缓存）、ADR-0057（选轨文件固有属性入缓存）、ADR-0058（选轨字段所有权）四项均已在真机走过。此前 ADR 正文里「未做（落地于无人值守时段）」「待用户人工测试」的措辞仅反映写 ADR 当时的状态，不代表最终未验。
- [x] 在 Stage 8 或后续补充：**ADR-0054 三页（收藏 / 聚合收藏 / 聚合历史）的真机验收**。**已于 2026-08-26 由用户确认完成**，同上。
- [x] ~~在 Stage 8 或后续补充：**搜索页 / 聚合搜索页的进页面加载态**（ADR-0054 已知未覆盖 3）~~ —— **决定不做（2026-08-26，用户决策）**：搜索页与聚合搜索页**不做缓存**。理由：`searchResults` 的查询身份含任意关键词，缓存命中率低，且用户对搜索结果的新鲜度预期强于列表页；为它单建一套关键词快照淘汰策略（当前 `deleteUnreferencedByScope` 只按引用清理，关键词快照会无限增长）代价与收益不成比例。⇒ 「进页面即显缓存」这条线**在搜索一线明确收口，不再列为欠账**。
- [ ] 在 Stage 8 或后续补充：**对齐 `watchHistory` 与 `browse` 的 Emby Fields**（ADR-0054 已知未覆盖 4）。`toEmbyResumeQueryParameters`（`EmbyDatasource.kt:1530`）的 Fields 比 `toEmbyItemQueryParameters`（`:1455`）少 `CommunityRating` / `CriticRating` / `OfficialRating` / `ChildCount` / `RecursiveItemCount`；而 `CachedMediaItem` 的行按主键在所有快照间共享 ⇒ 一次继续观看刷新会把 browse 填好的这几项抹成 null。当前无假状态（这三项在继续观看卡上不显示，详情页摘要态缺了也只是少一行、随后被真详情补上），故不阻塞；修它要对齐 Fields（每个 resume 响应变大）并再递增一次缓存键。**同类风险普遍存在于所有写 `CachedMediaItem` 的端点**，根治方向是「写入侧只覆盖本次真的取到的字段」，那是独立决策。
- [ ] 在 Stage 8 或后续补充：**收藏页失败语义**（ADR-0054 已知未覆盖 5）。单服务器收藏在核心收藏结果已取得、隐藏库上下文或条目归属解析失败时仍整标签 `Error`；需在不泄露隐藏库内容的前提下表达“已确认可见子集 + 局部错误”。聚合收藏页 / 聚合历史页已修复分区 Loading/Degraded 时保留既有 items，但仍需补齐外层异常在已有 Content 后的保留测试与脏重读语义。
- [ ] 在 Stage 8 或后续补充：**详情页失败语义**。缓存摘要或完整详情已命中时回源失败会保留内容；但无缓存时，Emby 主体成功而 seasons/episodes 子请求失败仍会在 datasource 全有/全无契约下整页 `Error`。需要先在 datasource/repository 边界表达 partial detail，不能用空列表伪装“没有内容”。
- [x] 在 Stage 8 或后续补充：**详情页选轨胶囊 / 媒体信息栏的进页面加载态**（ADR-0056 已知未覆盖 1）。**已于 2026-08-26 完成（ADR-0057）**：新表 `CachedPlaybackTracks` 只存 `MediaSources[].MediaStreams` 里的**文件固有属性**，`resolvePlayback()` 成功即写、`cachedPlaybackTracks()` 零网络读。ADR-0056 当时列的约束 ①「缓存键必须带 DeviceProfile 指纹」**被绕开而非满足**：既然 `delivery` / `SupportsDirectPlay` / `TranscodingReasons` 本就不是文件属性，直接**不存**它们即可，于是键里也不需要 profile 指纹。约束 ②「session 字段不入库」按原意落地——`uri` / `requiredHttpHeaders` / `PlaySessionId` / 字幕 `url` / `selectedTracks` 在**写入侧**就被丢掉，磁盘上从不存在。
- [ ] 在 Stage 8 或后续补充：**把「清空选轨轴」收敛成一个具名函数**（ADR-0058 已知未覆盖 2）。`selectSeason` / `selectEpisode` 各自在 `copy(...)` 里手写清空那七个字段（`tracks` / `sources` / `cachedSources` / `selectedTracks` / `persistedTrackSelection` / `trackPreviewState` / `tracksError`），与 `projectContent` 的「不继承」分支表达同一件事。两处各写一遍必然渐渐走偏——本轮 ADR-0057 新增 `cachedSources` 时就差点漏掉这两个调用点。原因：纯重构，无行为变化，不阻塞当前修复。做的话应连同「把选轨字段从 `Content` 拆成独立 `StateFlow`」（ADR-0058 备选 2）一并评估，那个方案能让互相覆盖在结构上不可能。
- [ ] 在 Stage 8 或后续补充：**电影 / 单集在摘要态也提前发起选轨**（ADR-0056 已知未覆盖，本轮仍未做）。详情缓存命中时播放目标首帧即定、选轨随之提前一个往返；但**详情缓存未命中、只有摘要**时仍等 `details()`。ADR-0053 「摘要没有集列表所以定不了播放目标」这条**只对剧集成立**——`commitCachedSummary` 明明已经知道电影 / 单集的目标就是它自己。原因：本轮范围是让缓存态有内容可画，「摘要态提前选轨」是另一条独立收益，需单独验证它不会在剧集路径上误触发。
- [ ] 在 Stage 8 或后续补充：**补 ADR-0057 缺失的 holder 级与 UI 级测试**（ADR-0057 已知未覆盖 1）。本轮只有 store 级 `PlaybackTracksCacheStoreTest`（8 例）；「缓存命中 ⇒ 选轨胶囊首帧就有内容」（holder 级）与「缓存态三段可看不可点」（UI 级）没有测试，靠编译期类型与人工核对。ADR-0055 / ADR-0056 两项都有 holder 级测试，本项是明确缺口。
- [ ] 在 Stage 8 或后续补充：**评估跨服判同的两条「刻意不做」项是否需要重启**（ADR-0055 已知未覆盖 1、2）。① 不提供「总是自动查找」设置项——把老行为放回来属无依据的可配置化，若后续有人要那是独立需求；② 不做「查过就记住、下次进同一部直接自动查」——需跨 holder 的持久意图存储 + 淘汰策略，收益仅限「反复进同一部详情页且每次都看这一栏」这条窄路径。另有一条前置条件已记在 ADR-0055 备选 1：**若将来引入了视口上报能力，懒加载方案值得重新评估**。
- [ ] 在 Stage 8 或后续补充：**人物详情页的失败语义**（ADR-0059 已知未覆盖 2）。缓存命中后回源失败已保留内容（provenance 机制）；缓存未命中 + 网络失败时没有任何已取得的人物内容，进入整页 `Error` 仍是诚实语义。若未来要展示主体已取得但参演作品部分失败，需先拆分 `personDetails()` 的数据契约，不能把缺失作品伪装为空列表。
- [x] 在 Stage 8 或后续补充：**ADR-0059（人物入缓存）的真机验收**。**已于 2026-08-26 由用户确认通过**：① 第二次进入同一人物详情页整页首帧可见（头像/姓名/简介/外链/参演电影 rail/参演剧集 rail），不闪转圈；② 收藏页与聚合收藏页「演员」页签第二次进入不转圈；③ 停在演员页签上时后台刷新完成后就地更新；④ 退出该服务器再重登，人物详情页回到「首次进入」表现（缓存已清）；⑤ 首次进入某个人物仍转圈，属预期。
- [ ] 在 Stage 8 或后续补充：**收敛 `PersonSearchItem.name` 与 `ref.name` 的冗余**（ADR-0059 已知未覆盖 5）。两者在映射时填的是同一个 `displayName`（`EmbyMediaMapper.toPersonSearchItem` 两处），缓存 payload 里也都存了——因为 `PersonRef` 的构造要求 `name`。收敛它属 domain 层重构（`PersonRef` 的 `name` 究竟是身份还是展示字段），不阻塞当前功能。


- [ ] 在 Stage 8 补充：评估「**条目仓库 + 客户端排序/截取**」以让首页 rail 与分区浏览页共用同一份整库快照。原因：`stage-8-page-entry-loading-state-investigation.md` §八之三 已证明两处 `browse` 的查询参数在产品语义上就该不同（首页每库最新 15 条 vs 整库全部），**缓存键无法对齐**，故「首次进入任何库分区必然 MISS + 真联网」这一事实用改键的办法解决不了。真正的根治是让整库快照成为唯一事实源、首页 rail 从它派生，但这推翻 ADR-0045 §1「canonical endpoint key 由 endpoint semantic version、scope 和 repository 接受的全部 query/filter/sort/pagination 参数组成」的现行快照模型，属独立大变更，须单独立项。**不要用「根页预取分区页那条查询」代替**——那等于为用户可能永不打开的页面拉整个媒体库，违反 AGENTS.md「禁止无依据的保护/预备逻辑」。
- [ ] 在 Stage 8 补充：`AppNavigationState` 的 **400ms 释放竞态**。原因：`AppRoute` 是 data class、`entryHolders` 以值相等为键；pop 后 400ms 内再次 push 同一路由值时，`entryHolder`（`AppNavigationState.kt:127-130`）会返回那个正排队等 cancel 的旧 Holder，随后 `delay(400)` 到期把它的作用域取消 ⇒ 屏上的新条目持着已死作用域。`disposeEntry`（`:142-144`）没有「该键是否已被重新占用」的校验。同类问题已在 ADR-0049（`:110`）被另一种办法绕过。未实测复现。修它须一并更正既有失败测试 `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`（它编码的是 `db313377` 之前的旧契约）。
- [x] 在 Stage 8 补充：`LibraryStateHolder` 缺 `loadGeneration` / `loadJob` 请求归属。**已于 2026-08-25 随 ADR-0052 同轮完成**：`LibraryStateHolder.kt:105-124` 已有 `loadJob` / `loadGeneration`，`startLoad` 自增代号并取消上一个 job，`load` 把代号透传到每个提交点（`:178` / `:197` / `:216` / `:229` / `:308-312` 的 `isCurrent()`）。本条原文「全文无 generation 或 job 取消（grep 零命中）」已过时。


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
- [ ] 在待分配阶段修复：`CachingMediaRepositoryTest` 陈旧刷新类测试的既有 flaky（`staleConsumersShareOneBackgroundRefreshPerCacheKey`、`staleHitBackgroundRefreshInheritsParentTraceId`）。原因：这些测试用**真实** `refreshScope`（`Dispatchers.Default`）以支持 `ThreadContextElement` 传播，再用 `delay(500)` 赌后台协程完成时机——期望 2 次回源、实测偶发 3 次。ADR-0048 已顺手修掉其中的 `ConcurrentModificationException`（`RecordingLogger.entries` 改 `CopyOnWriteArrayList`），全套上下文通过率从 0/6 提升到 5/6，但时序赌注未根除。正解是引入可控的刷新完成信号（如 `CompletableDeferred` 或可推进的调度器）替代固定 `delay`，属测试设计重构，与标签规整无关故未纳入。
- [ ] 在待分配阶段补充：日志查看器支持按「域」与「层」筛选（当前仅能按等级筛选）。原因：ADR-0048 已把域收敛为 `LogDomain` 枚举、层由 `deriveLayer` 派生，筛选所需的数据侧结构已就位；但本轮范围限于标签规整，未动筛选 UI 与 `LogStorage` 查询接口。附带：`LogStorage.readLogsByTag` 目前无任何调用方，做筛选时一并决定是复用还是删除。
- [ ] 在待分配阶段补充：日志「功能标签」维度，并随之移除 `LogDomain`。原因：ADR-0048 决策 15/18——页面归属已改为框架自动注入（`LogEntry.pageScope`），消除了人工归类这一错误来源（曾连错三次）；决策 18 又把弹幕、图片、播放上报三类跨页功能组件也接入了页面归属，**`LogDomain` 的兜底职责已实际消失**，现仅剩「这是什么功能」这层语义靠它承载（如在播放器页内区分「弹幕」与「播放上报」）。功能标签落地后域可整体退场（66 处赋值点 + 枚举 + 冒泡逻辑 + 展示层回退分支）。注意：功能标签应**重新设计取值**而非复用现有七值——现有值混着页面概念（收藏/搜索/服务器）与功能概念（弹幕/图片），只有后者属于功能标签。
- [ ] 在待分配阶段验收：弹幕日志在桌面/真机实跑核对（ADR-0048 决策 19）。原因：本轮修了「手动加载弹幕日志样式不匹配」的 5 处（`operation` 单一来源、`withNewRequest` 边界、UI 层入 trace、散行补页面标签、手动路径补业务日志），已有单测锁定层判定/跳数/操作名，但**未在实机核对最终观感**——需实跑确认三点：手动选集后是一个「加载弹幕 · 播放器」节点（而非一串素行）、数量查询各自成节点且不与加载混淆、官方源（弹弹play）不再显示假「2 跳」。
- [ ] 在待分配阶段补充：日志导出 / 落盘功能。原因：当前 `LogStorage` 唯一实现是 `InMemoryLogStorage(maxCapacity = 2000)`，`StorageBackedLogger.delegate` 只写 stdout / logcat——桌面版打包运行后用户拿不到 stdout，等于无留存通道。设计需覆盖落盘策略、文件轮转、分享入口与 token 脱敏。附带：取消日志现已照常记录（ADR-0048 决策 20b 推翻了决策 9 的「取消不记录」），有了导出后可评估是否把这类高频条目改为「记入导出、查看器内按级别默认折叠」以缓解 2000 条环形缓冲的挤占。更新（ADR-0049，2026-08-18）：桌面端已可弹出独立日志窗口实时查看，故「运行时看不到日志」这一半已解决；剩余缺口收窄为**留存与转移**——进程退出即全丢、也拿不出去给别人看。独立窗口是最自然的导出入口。
- [ ] 在待分配阶段验收：本轮四修的实机复核（ADR-0048 决策 20）。原因：已单测锁定层派生/取消不计入来源汇总/摘要不被业务日志顶掉，但**未实机核对**：①播放器选集抽屉的 Primary 图仍标「播放器」且不再出现「请求失败: rememberCoroutineScope left the composition」；②弹幕请求子节点内「HTTP + 取数结果」成对出现、不再错位；③详情页/播放器切换不再出现「媒体库」节点；④时间与系统时钟一致（当前应为 UTC+8）。
- [ ] 在待分配阶段验收：日志独立窗口的实机细项复核（ADR-0049）。原因：已实机确认窗口可开启、可拖到副屏、几何持久化（`window-geometry.properties` 的 `logViewer.*`），但以下细项未逐条目视核对：①置顶图钉开关点击后窗口是否真的不再被主窗口盖住 / 再点恢复；②主窗口播放全屏时日志窗口的层级表现（主窗口走 Win32 无边框铺满，与置顶窗口的 z-order 交互未验）；③已弹出时点设置页入口是否稳定置前取焦（已先置 `isMinimized=false` 再 `toFront()`，但部分 Windows 焦点策略下仍可能只闪任务栏）；④关闭主窗口时日志窗口是否随之关闭、进程正常退出，且 `onDispose` 的同步落盘确实赶在 Compose `application{}` 的 `System.exit` 之前（异步版本实测 6/6 丢失，故改同步）；⑤最大化日志窗口后再关窗，下次弹出不应被最大化时的负坐标污染（已按 `placement != Floating` 跳过落盘）；⑥实时追加在高频日志（如整页图片加载）下的观感与 CPU 占用，特别是贴顶跟随（`scrollToItem(0)`）在日志密集到达时是否有可感知抖动；⑦贴顶跟随的边界手感：滑到中途再滑回顶端应重新开始跟随、展开某节点后新日志到达不应打断阅读。
- [ ] 在待分配阶段补充：独立日志窗口的导出 / 复制能力。原因：ADR-0049 只解决「运行时可见」，未解决「拿得出去」——窗口内既无复制选中行也无导出按钮，排查时仍需手抄。与既有「日志导出 / 落盘」条目合并设计更佳：落盘方案定了之后，独立窗口是最自然的导出入口。
- [ ] 在待分配阶段验收：服务器名 chip 的实机目视核对（ADR-0048 决策 22）。原因：已单测锁定散日志行确实渲染出服务器名、且无服务器名时不显示占位，但**配色与排版需人眼判断**：①`secondary` 底色与相邻的页面 chip（`primary`）在浅色/深色/AMOLED/动态取色四种主题下是否都能一眼分辨为两类信息（色位选择的全部理由就是「不能糊成一片」，只有目视能验）；②非图片节点现最多 5 个 chip，手机窄屏扣掉 46dp 缩进后 `FlowRow` 的折行位置是否仍可纵向扫读；③长服务器名（用户可自定义）是否撑破单行——当前未设省略号或最大宽度，若实测确有问题再按 AGENTS「新增上限须有依据」补，不预先加。
- [ ] 在待分配阶段验收：图片日志按服务器拆分的聚合页实机核对（ADR-0048 决策 23）。原因：已单测锁定分组键与 extras（含两项变异验证），但**只有在真实多服务器聚合页上才能看到最终形态**：①聚合历史/搜索/收藏页滚一轮后，每台服务器的同类型海报确实各成节点，且各自的「缓存 N · 网络 M」独立可判读；②详情页「其他服务器上的同一部」横幅同样按服务器分开；③节点数增长在实际服务器数下是否仍可扫读（当前无上限，按 ADR-0042 不设）；④侧边栏图标与服务器管理页卡片仍是一个不带服务器的节点（`ImageSourceIdentity.Public` 无 serverId，属已知不覆盖范围，需确认它不会被误读成 bug）。
- [ ] 在待分配阶段验收：图片日志树的新建时机实机核对（ADR-0048 决策 24）。原因：已用可控时钟单测锁定批次判定（含四项变异验证），但**时机是否符合手感只有实操能验**：①进媒体库加载一批 → 离开 → 再进来，应是两棵树而非一棵变大；②在一页内持续滚动，中间停手超过 1 秒再滚，应切成两批（这是所选方案的预期，需确认观感可接受，否则调 `ImageLogBatchTracker.DefaultIdleGapMs`）；③每批的时间戳应贴近实际发生时刻、新批浮到列表顶部看得见（原缺陷正是节点被钉在首次出现时刻、沉到底部）；④滚动中大量取消时批次不应卡死在同一批（`endRequest` 在 `finally` 里释放在途计数，若漏则再也不开新批）。
- [ ] 在待分配阶段考虑：`buildOperationNode` 的节点排序时间语义（当前 `entries.minOf { timestamp }`）。原因：ADR-0048 决策 24 是用「分批」绕开了「节点被钉在首次出现时刻、随新条目到来不断下沉」这个问题，而该语义对**所有**长生命周期操作节点都成立（不止图片）。若后续出现同类现象（某个持续追加的操作节点沉底后看不见新内容），应正面评估是否给这类节点改用「最后一条的时间」排序——那会影响全部节点，属独立决策，不在决策 24 范围内。
- [ ] 在待分配阶段核查：`ServerTokenResolver` 归属判定修复（ADR-0048 决策 25）后的连带影响。原因：修复使 `ImageSourceIdentity.Authenticated` 首次真正产生，故 ①图片请求开始携带 `X-Emby-Token`——需确认没有服务器因此改变行为（例如对带 token 的图片请求有额外校验或限流）；②图片缓存 key 从公开形态变为认证形态，**图片会重下一次**（已实机观察到 `image.dataSource=NETWORK`），需确认磁盘缓存里旧的公开形态条目会被正常淘汰而非长期占用 512MB 上限；③ADR-0045 的「按服务器+用户隔离图片缓存」此前从未生效，现生效后需复核该 ADR 里依赖此隔离的结论是否仍成立。
- [ ] 在待分配阶段补充：把毛玻璃文本对比度自适应（ADR-0050）延伸到侧边栏 / 底部导航栏 / 竖屏抽屉。原因：本轮用户诉求限定为「页面文本」，且导航壳已有自己的一套按明暗分档取色与单层 `sidebarScrimAlpha` 遮罩（`YanamixNavigationScaffold.kt` 选中态分档 + `navigationOverlaySurface`），未纳入本次改动。但导航壳区域压的是**同一张**模糊图、且只有 `sidebarScrimAlpha` 一层遮罩（内容区遮罩已按 c78fb8c5 下沉），低遮罩下同样会出现导航项文字与背景同色。落地时应复用 `frostedOverlayBackground` 而非另起一套合成。验证：亮色模式 + 暗背景图 + 侧边栏遮罩拉到下限，确认导航项标签与图标可读。
- [ ] 在待分配阶段复查：毛玻璃文本对比度判定目前是**整页一个平均色**，不做分区（ADR-0050 §6 已知近似）。原因：默认 48dp 模糊 + 遮罩已使背景大幅均质化，单一平均色足以判极性；分区判定需按文本位置反查模糊图局部色，成本远高于收益。若实机出现「同一页内一半区域文字可读、另一半不可读」，再按中变更流程扩展。
- [ ] 在待分配阶段考虑：把 `urlOwnershipPrefix` 的归一化用于**写入端**（`RealServerRepository.normalizeServerUrl` 目前只 trim + 去尾斜杠，故 baseUrl 保留用户输入的显式默认端口）。原因：决策 25 在读取端消除了不一致，但写入端仍会存下 `https://host:443` 这类形态，任何**其他**按字符串比较 baseUrl 的地方都还可能踩同一个坑。改写入端需数据迁移且服务器 id 由 URL 派生，影响面更大，故本轮只修读取端。
- [x] 在待分配阶段补充：日志查看器增加「后端日志」切换选项，并把 mpv / mediamp 后端日志纳入该视图（ADR-0048 决策 27f → **已由 ADR-0064 实施**）。最终形态：mpv 日志不迁入 `AppLogger`，而是独立数据源（`video-player-api` 的 `MpvLogStore`）+ 查看器内 Tab 切换 + 「会话 → 模块 → 行」两级树 + 等级/模块 chip + 搜索。仅覆盖 MediaMP 后端；自构建 `video-player-backend-mpv` 按用户要求本轮忽略。
- [ ] 在待分配阶段验收：轨道切换日志的实机核对（ADR-0048 决策 27）。原因：已单测锁定文案/等级/字幕关闭区分（含两次变异验证），但**未实机核对最终观感**：①播放器内切音频/字幕/视频轨后，日志查看器出现一条散日志素行，首位 chip 为「播放器」（不是回退的「播放」域标签）；②轨道名与选轨菜单上点到的那一行逐字一致；③故意造一次选轨失败（如 ADR-0028 那类非数字 id）应出现 `Warning` 级、带引擎原因的一条，而非只弹 UI 错误；④字幕选「关闭」应记「关闭字幕」而非「切换字幕轨」。
- [ ] 在待分配阶段考虑：轨道切换之外的播放器命令是否也接入观测插槽（`onSourceSelected` / 播放 / 暂停 / seek / 停止 / 倍速 / 统计浮层）。原因：决策 27 的 `runTrackCommand` 只覆盖三个选轨动作，其余命令仍走 `runCommand`、失败只进 `commandError`。本轮范围由用户限定为轨道切换，未扩大。若后续接入，须先定 seek 这类高频动作的级别（`Verbose`）与是否会挤占 2000 条环形缓冲。
- [ ] 在待分配阶段补充：把自构建 mpv 后端（`video-player-backend-mpv`）也接入 `MpvLogSink`（ADR-0064 未纳入本轮，用户本轮明确要求忽略）。原因：该后端已有 `WindowsMpvLogSink` / `AndroidMpvLogSink` 两个 `internal fun interface`（per-engine 构造参数，落点在 `WindowsMpvEngine:949` / `AndroidMpvEngine:~808`），形态与 `MpvLogSink` 天然吻合，接入成本很低；接入后 Android 端也会有 mpv 日志源（当前 Android 的 MediaMP actual 是 Unavailable，故 Android 侧切换器不显示）。注意该后端自己用 `requestLogMessages(handle, "info")`（`WindowsMpvEngine:867`），级别口径与 MediaMP 的 `msg-level=all=v` 不同，接入时需决定是否统一。
- [ ] 在待分配阶段验收：mpv 日志源的实机核对（ADR-0064）。原因：已单测锁定缓冲语义、筛选分面与树结构（含三次变异验证），且四端编译通过，但**未实机运行**。需实跑确认：①播放前进入日志页，mpv 页签为空态文案而非报错；②开始播放后出现「播放会话 #N」节点且标题为媒体名；③换集产生**新的**会话节点而非并入旧节点；④模块 chip 反映真实 mpv `prefix`（`vo/gpu-next`、`ffmpeg/*`、`cplayer`、`ao/*` 等）且按条数降序；⑤等级筛选与搜索只作用于 mpv 源、切回应用日志后应用侧筛选不受影响；⑥高频日志下主窗口不掉帧（这是 `write` 非阻塞与按源门控重建两项设计的实测验证）；⑦独立日志窗口内的源切换与主窗口内互不影响；⑧`msg-level=all=v` 下 5000 条环形缓冲的实际覆盖时长是否够用，不够则调 `MpvLogStore.maxEntries`。
- [ ] 在待分配阶段补充：mpv 日志的导出/落盘，与既有「日志导出 / 落盘」条目合并设计。原因：ADR-0064 只解决「运行时可见」，mpv 日志同样进程退出即全丢；而它恰恰是最需要发给别人看的一类（播放故障排查）。

- [x] ~~在待分配阶段补充：给 `ImageSourceIdentity.Public` 引入服务器归属，使侧边栏服务器图标与服务器管理页卡片的图片日志也能按服务器分组。~~ **已由用户裁定否决**（ADR-0048 决策 26）：图标图片不需要显示服务器归属。取而代之的诉求是「同一批图标归为同一棵日志树」，已由决策 26 用「调用点给出稳定类型 key」实现。
- [ ] 在待分配阶段补充：侧边栏图标等**壳层图片**的页面归属。原因：ADR-0048 决策 26 实机确认侧边栏服务器图标的页面归属是壳层兜底 `currentRoute`，于是它们被标成用户当时所在的页面（在媒体库页加载标「媒体库」，在搜索页加载标「搜索」）。侧边栏不属于任何页面，取当前路由本就不准确——这与决策 17 修掉的错标是同一机制，只是那次明确保留了壳层兜底这条路径。需要的是给这类 UI 一个自己的归属标识（如「侧边栏」），而不是继续跟随当前路由。用户本轮未要求，故未动。
