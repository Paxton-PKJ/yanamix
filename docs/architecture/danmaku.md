# 弹幕：来源、编排、渲染与设置契约

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["feature/danmaku"],"sources":["docs/adr/0030-danmaku-license-boundary.md","docs/adr/0031-danmaku-orchestration-and-dependency.md","docs/adr/0032-dandanplay-compatible-provider.md","docs/adr/0033-danmaku-match-and-render-rework.md","docs/adr/0035-danmaku-font-switching-and-bold.md","docs/adr/0036-danmaku-blocklist-render-layer-filter.md","docs/adr/0039-danmaku-settings-subpage.md","docs/fix-reports/danmaku-motion-clock-resync.md","docs/fix-reports/danmaku-render-frame-pacing.md","docs/fix-reports/danmaku-blocklist-overlay-panel.md","docs/fix-reports/danmaku-blocklist-overlay-panel-ui.md","docs/fix-reports/danmaku-font-bold-immediate-effect.md","docs/fix-reports/danmaku-loaded-notice-banner.md","docs/fix-reports/danmaku-panel-ui-reset.md","docs/fix-reports/danmaku-scale-with-window.md","docs/initial-changes/2026-06-29-danmaku-module-group.md","docs/initial-changes/2026-06-30-danmaku-compatible-provider.md","docs/research/danmaku-engine-integration.md","docs/history/archive.md"],"archived_sources":["docs/work/097f17fc-5dd8-4550-9269-3c2c92d2bbfa-danmaku-source-settings/record.md"]} -->

本专题从弹幕阶段计划及已接受修订提取当前契约；旧分期、反证和原验收全文保留于 [历史计划（归档索引）](../history/archive.md#source-7b197a35d322afa6496f8f11b81bed55dcb51948)。初始源码核对基线为 `2bb0083d`，后续条款按各自记录的版本和范围替代旧状态；不把旧“绿地新建”或旧任务 completed 当作当前状态。

## 归属与许可证边界

- `danmaku-api` 负责模型、provider 抽象、匹配和时序契约，不依赖 HTTP/Compose/data/具体源；`danmaku-ui` 负责 Compose 渲染，不依赖 data/HTTP/具体源。
- 官方与 compatible provider 各自拥有 internal 协议 DTO/解析；compatible 的引入已局部替代旧“只有官方模块能有协议 DTO”的绝对句。不能把协议 DTO 放进 api，也不为少量重复另建共享协议层。
- `DanmakuUseCase`、设置和字体存储归 data；feature/player 组合数据、渲染和播放器槽，video-player-ui 不内嵌弹幕业务。provider 必须在真实组合根注册，仅接口或 fake 测试存在不证明生产可达。
- 遵守 [许可证决定](../adr/0030-danmaku-license-boundary.md)：可参考架构思路，不复制/改编/fork animeko 弹幕源码；渲染、时序、provider 和匹配独立实现。公开 API 调用不等于获得源码使用许可；本次整理不是法律合规重新认证。
- 官方 AppId/AppSecret 走安全存储，不进入代码或文档；compatible 不携带官方签名，用户地址按既有协议拼接，填错显式暴露，不猜测剥离路径。

## 源身份、匹配与手动选择

- source entry 与 provider 种类不是同一个身份：多个 compatible 地址是独立逻辑源/独立结果 Tab，可共享 providerId。D5 启停/删除按当前列表项定位，不能一次修改所有同 providerId 条目，也不在本次新增持久化 id。
- 官方内置源可启停，不可删除或改地址；用户源通过名称+地址添加。Repository 保证内置条目存在，UI/UseCase 不各自补一份。
- 自动匹配按源列表顺序寻找首个最高候选达到接受阈值的源，仅从该源 fetch；不是跨源最高分，也不合并多源弹幕。[兼容源决定](../adr/0032-dandanplay-compatible-provider.md) 的旧“非空即选”已由 [匹配修订](../adr/0033-danmaku-match-and-render-rework.md) 收窄。
- 打分集中在 DanmakuMatcher，剧集使用 series 标题、季/集和已取得的 series 首播年；当前评分维度与权重见匹配 ADR §13，不恢复早期只按标题/时长的草图。未知年份取中性分，不为获取年份增加独立请求。
- 手动搜索保留每个源的成功/无结果/失败，选中后按匹配的 providerId 和可追溯 episodeId 拉取。compatible episodeId 带 address 与真实 id，绑定带 providerId；不使用 A 源的裸集号向 B 源请求。
- compatible 弹幕条目的 id 使用源地址的 SHA-256 摘要与 comment cid 组合，使不同地址的相同 cid 可区分，id 不包含原始地址。此身份只用于弹幕条目，不改变 `episodeId = address|realEpisodeId` 与绑定 `providerId|episodeId` 的现有格式，也不新增源持久化 id 或独立转义协议。
- resolve/manualFetch 返回 DanmakuResolveOutcome（弹幕及来源/标题信息），不是旧 List 返回签名。弹幕数量不进入同步快速打分，Tab 内只对已惰性取得的数量作同分次序调整。
- “完整集合”只表示不按 blocklist 预过滤；当前 data 路径仍有类型过滤与同文本/时间桶去重，不声称所有源原始数据一条不变。

## 弹幕源请求与客户端生命周期

依据[源与设置修复记录（归档索引）](../history/archive.md#source-b2dad081f28be1d451d8ec5355a124a9be968990)，以下条款替代旧客户端把业务失败当作成功、兼容端跳过番剧详情失败及取消请求记录 Warning 的实现状态；官方与 compatible 仍各持 internal 协议 DTO/解析，不抽公共协议模块。

- 两客户端的搜索关键词通过 Ktor `parameter` 编码，中文与 `&`、`#`、`+` 等字符属于同一 keyword 参数。官方签名继续仅取不含查询串的 endpoint path；compatible 不携带官方凭证或签名。
- HTTP 非 2xx 返回状态码错误；HTTP 2xx 仍检查业务响应：显式 `success = false`、非零 `errorCode` 或非空白 `errorMessage` 返回 Error，并保留错误码与提示。缺省 `success` 且无错误信息沿用成功语义，不能仅因省略该字段而把旧兼容响应判失败。此约定覆盖官方 search/comment 与兼容 search/bangumi/comment。
- provider 传播客户端 Error，不把业务失败折成空候选或零条弹幕。兼容端任一番剧详情失败即返回该源搜索的 Error，包括已有其他番剧候选的情况；不把部分候选当作完整成功。源间的失败隔离仍由 UseCase 编排。
- `CancellationException` 原样向上传播，HTTP 拦截器和业务层均不为取消记录失败 Warning；真实传输异常继续保留失败日志。自建和注入的 HttpClient 均接入拦截器，同一客户端的该源拦截器只安装一次，logger 通过请求属性选择，避免共享客户端时重复记录或串到其他实例。
- 客户端只关闭自己创建的 HttpClient；Koin 将客户端注册为单例并通过 `onClose` 释放，外部注入客户端的关闭责任属于其所有者。官方客户端不新增 HttpTimeout；兼容端保留既有 connect/socket 超时配置，不由本次修复扩展限制。

## 渲染与播放时钟

- Compose 共用Host、编排和字形测量；Windows最终文字绘制现有平台图集实现，见文末正式接入条款。surface/overlay挂载仍按平台分流，Windows独立overlay的composition/airspace不能当作主页面composition。原计划中的Linux一并可用只是目标，不是运行证据。
- 发射、几何和回收以有效入场时间统一：ROLLING 的确定性错峰同时参与排序/发射/轨道占用，不只移动绘制 x；文本实测单行宽度，真正完全离屏后才回收。
- 轨道可用性先于昂贵文本处理：`emitNewDanmaku` 在原「类型/屏蔽/密度」检查之后、文本展开/繁简/测宽之前，用 `TrackAllocator.findAvailableTrack(location, entryTimeMs)` 只读查询该 location 从低到高的首个空轨；无空轨时先跳过该条（不测文本，`nextIndex` 照常推进），有轨仍按原顺序测量后 `allocate` 正式登记。查询与 `allocate` 用同一 tail 判据，但只读、不预订、不改 tail；尾部顺序、密度、过滤、游标与显示规则保持。[本次实施与证据（归档索引）](../history/archive.md#source-414835baa30179f57e48b9aa874a02cd025b1286)。
- 时钟只有在 wantsPlay、首帧已渲染且非 buffering 时推进；Loading 清旧集状态。播放中普通 PositionChanged 不硬重锚，连续运动由单调帧时钟推进；冻结期位置事件更新冻结位置。新数据/切集经 repopulate 建立时间索引，seek(positionMs) 复用已有索引；相同播放倍率更新幂等，真实倍速变化在当前精确位置重锚。
- 总开关关闭时 Host 帧循环卸载，播放器事件继续维护最新位置样本及暂停、缓冲、首帧和倍速状态。同一媒体从关到开时，装载协调器读取事件维护的最新播放位置并调用一次 `seek` 校时，保持 Host 的暂停/缓冲语义；已成功装载的数据与手动选择保留，不重复匹配或拉取。普通重组及无关绘制配置不触发该校时，位置样本也不成为第二套连续推进时钟。
- 异步匹配结束使用 host 当前时钟，不维护第二套可能被迟到事件污染的 lastKnownPositionMs。首次/续播装载从右缘进场与 seek 的历史回补不同，不合并语义。
- 配置即时生效，幸存弹幕保持原轨：速度、字号/区域、繁简、类型过滤、字体测量口径及宽高比变化后，从空占用表按幸存原轨重新登记，释放旧 tail。字体/粗体以新 widthMeasurer 注入后的宽度为准；仅绘制配置不触发重建。面板的描边粗细与字号滑块松手（含点按、键盘调整结束）才写入配置，复位立即写入；生效后同样作用于已显示弹幕、不重排（[松手生效与绘制时透明度](../adr/b10cdef4-a986-43b7-ac37-faa7be2509f9-danmaku-slider-commit-on-release-and-draw-time-opacity.md)）。超出新区域的高轨条目按规则移除，draw 内的 setHostSize 只更新分配器，不修改可见集合。旧 relayoutVisible 已退役。
- 绘制与测量使用一致的字形/繁简口径；布局缓存以数据、字体/measurer 世代隔离，tick 与 draw 同帧线程串行，draw 不修改可见集合。tick 先回收后发射，过期集合只在实际存在时创建并批量提交；固定弹幕实际绘制与回收使用 [entry, entry+dwell) 半开区间，保留发射前视。热路径减少分配不等于时钟顿挫已解决，[帧节奏报告](../fix-reports/danmaku-render-frame-pacing.md) 的反证仍保留。
- 窗口缩放与 fontScale 是独立职责；[窗口缩放记录](../fix-reports/danmaku-scale-with-window.md) 保留方案与待验。其“hostHeightDp=size.height/density 同时在 resize 下不变”的文字有歧义，不能复制成数学不变量或真机通过结论。

## 屏蔽、字体与设置入口

- blocklist 由渲染层谓词处理，上层编译启用规则，匹配原始文本而非繁简后的字串；data 不为改屏蔽词重拉整集，也不扣除 blocklist 数量。
- 谓词在父 composition 的 LaunchedEffect(blocklist) 注入 DanmakuHostState，不放进独立 overlay lambda 等待跨 composition 重组，也不恢复 DanmakuHost 的默认空谓词参数覆盖真实谓词。
- 新增屏蔽词立即移除屏上命中项；删词只影响后续发射，不回补已经越过单调游标的条目；幸存者不换轨。非法正则的新输入显式校验；旧数据非法正则按既有实现不参与匹配，此边界不授权其他错误静默吞掉。
- D5 为 Settings 的独立弹幕子页，holder 与主设置页分离；三个管理入口为源（含全局 enabled）、过滤标签、字体管理。D6 负责播放中的渲染参数、字体选择/粗体、匹配与手动选集；源启停已从 D6 移出，粗体只在 D6。
- D5/D6 共用同一配置/源/过滤/字体数据；配置及列表操作通过仓储的 `updateConfig`、`updateSources`、`updateBlocklist`、`updateFonts` 增量修改。同一仓储实例在同一写锁内读取最新持久值、应用变换并写入，保留其他入口拥有的字段；读取或解码失败必须传播，不得用展示默认值覆盖原件。该保证不扩展为跨仓储实例、跨进程或多文件事务。
- 设置 Holder 与播放面板各自按操作调用顺序串行发起写入，UI 回调传变换/增删改操作，不用组合期列表或完整配置快照覆盖新值。播放入口以 `remember(settingsRepository)` 固定 config/fonts/blocklist 观察流，普通重组不重建订阅。D5的一次性读取与乐观更新仍不等于所有屏幕实时订阅。
- 首次读取尚未完成时的乐观操作会在持久快照上重放，保留未修改的旧值。操作目标由当前页面的行身份定位，同名同地址来源按已存出现次序区分；同键数量发生外部变化时报告冲突。写入后推进观察版本，慢观察者串行读取最新值，不承诺逐个交付全部中间版本。
- 写入失败经现有设置错误出口记录日志并提供提示，取消原样传播；乐观更新、文件写入与元数据保存不因此获得统一回滚保证。字体文件写入失败的特定回滚路径及其他旧观察按各自版本解释，见下文。
- 字体导入仅 D5，沿用 .ttf/.otf、内部 family name 和 app 私有 fonts 存储；加载失败使用平台默认，不伪称自定义字体已加载。fontId→文件→FontFamily 在上层解析，字体/粗体在实际绘制 composition 读取 live config。
- D5/D6 过滤入口现为标签直接管理，不恢复旧第二层列表弹窗。公共弹窗/i18n 规则见 [弹窗规范](../development/ui/dialogs.md) 与 AGENTS，已有文案不改。
- `osd-level=3` 常驻计时器已按用户反馈回退到默认 level 1；统计按钮继续使用相应 osd-msg1 路径，不把旧未勾选条目当成重新启用 level 3 的需求。

## 设置、过滤与字体来源的后续裁定

2026-10-03以`e99166c0`核对四目录23任务材料与八报告全文，定向读D5/D6、Host/State、Repository和选定断言；这是材料审定与源码事实核对，未运行播放、真实overlay、设备或性能。ADR-0035/0036/0039涉及条款继续按后续修订解释，不整体结案；许可、匹配/provider主体与全部原验收仍沿既有专题边界。

本节有关 UI 读改写、整值异步覆盖及未处理写失败的描述保留为当时实现事实，已由上文仓储原子增量更新、调用方顺序写入与显式错误出口替代；旧测试范围和反证不追溯改写成当前实现的验收结论。

- 屏蔽UI从卡内列表变为计数入口+管理Popup，后来被设置快捷修复替代为D5/D6直接FlowRow标签+标题加号+仅新增规则的弹窗。当前D5源/字体用标准YanamixDialog，D6新增/手动选集用视频内Popup，宿主差异见[弹窗规范](../development/ui/dialogs.md)。旧300dp管理列表、内联添加后不关闭和showBlocklistDialog不再是当前过滤入口规则。
- 当时D5启停/删除源按当前列表index，允许同providerId甚至同名称/地址的用户源逐项操作；内置源可关闭、不可删除。字段合并是getConfig后copy再setConfig，不是跨协程/跨实例原子事务；D5不订阅播放侧更新。当时两个Holder fake测试仅验顺序enabled写入保留opacity/speed/bold、重复源逐项操作及内置保护，不证明并发保存或源列表变化后旧index仍有效。逐项定位与内置保护继续保留；字段写入现遵守上文增量更新契约。
- 当时D5字体文件写入失败的特定路径回滚列表并提示；字体元数据写入、选择、源/过滤/总开关不是同一回滚保障。deleteFont对删除文件的runCatching结果未消费；RealRepository的config/sources/blocklist/fonts解码异常分别返回默认或空集合，source读取还可能补内置项。旧“错误全显式/写失败均回滚”不能概括这些当时路径。当前增量写入不使用展示兜底值覆盖原件，写失败显式报告；set先写存储再tryEmit通知仍不独自证明任意实时同步。
- 当时D6先即时更新panelState/HostState，再异步写完整config；其源快照与D5的read-merge-write不同。当前改为提交增量变换，仍先更新渲染状态；失败不是Host自动撤销渲染值，关闭面板也不等于存储成功。字体/粗体在实际danmakuContent调用composition读live Host config并注入FontFamily/bold；父作用域LaunchedEffect(blocklist)另行编译/注入谓词，不恢复DanmakuHost的旧默认空谓词参数。现存KDoc的“重新布局/重排”不是当前updateConfig行为。
- 谓词匹配原始danmaku.text，关键词忽略大小写、正则用其自身匹配语义；新增/启用规则可立即移除命中可见项，删除/停用仅影响后续发射，已越过nextIndex不回补。UI按trim后pattern判断空白/重复/非法正则；D5/D6规则增删按pattern而非新持久ID，旧坏正则在编译侧不参与，不由此授权其他失败返回空集合。data当前applyFilters仍按类型开关和可选mergeDuplicates处理，count/notice数量不是provider原始总数，也不是屏上可见数。
- 字体/粗体只清宽度缓存；类型关闭移除条目；fontScale/displayAreaRatio改变时按幸存条目原轨道book，越界高轨可移除。book取更晚tail、不重新allocate；字体变大后的实际字形/位置与占用保障不能仅凭“不换轨”保证任意像素/组合都不变。窗口/density路径setHostSize只重算分配器，不走同一rebook；六allocator测试未调用book，旧名含relayout的HostState测试只断言类型移除和幸存id，不证明重新分轨或字体全部无碰撞。

## 运动时钟、内部精度与装载提示

以下旧核对段保留各自版本事实；涉及 seek 回补、轨道重登记、数据缓存世代及异步结果隔离的旧状态，由文末“2026-10-15 实现修复”明确替代。旧设备反证、未验证的图形/字形边界仍保留，不因离线修复宣布关闭。

依据[位置重锚报告](../fix-reports/danmaku-motion-clock-resync.md)、[装载提示报告](../fix-reports/danmaku-loaded-notice-banner.md)及两运动任务：热路径优化后的同场景顿挫反证保留。当前取消普通播放位置样本的硬重锚，不表示全部运动症状、漂移或用户观感已经关闭——内部亚毫秒时钟已落地，但真实帧/呈现与用户同场景验收仍未做。2026-10-13 用户在同一修复树启动应用测试后反馈滚动弹幕顿挫「更加高频、移动不连续感更重」（原文与边界见[本 work（归档索引）](../history/archive.md#source-414835baa30179f57e48b9aa874a02cd025b1286)）：这是**真实运行观感反证**，与离线算法结果分属不同证据层——它不推翻、也不确认「精确时钟/空轨预检」在状态/算法层的离线结论，二者不能互相替代；平台/后端/是否同场景尚未确认，不据此单独归因。

- Player事件消费者以wantsPlay && firstFrameRendered && !buffering控制paused；Loading清空弹幕并重新等待首帧，SeekCompleted调用`seek(positionMs)`复用已装载索引，SpeedChanged更新当前估计位置锚点。旧“SeekCompleted按已解析数据repopulate”表述由此纠正，与上文新数据装载和seek分离的契约一致。syncPosition在播放中不覆盖位置/锚点，冻结时仍更新位置，且每次会写传入speed；恢复/改倍速在下一tick重新设wall anchor。四直接State测试的16→32ms、迟到/超前和冻结恢复不等于真实事件源、首帧/buffering或所有顺序组合已验。
- 内部运动时钟是单一可写`precisePositionMs: Double`（`mutableDoubleStateOf`，`DanmakuHostState.kt`）：`tick`从`anchorPositionMs: Double`一次按`(frameTimeNanos − anchorWallNanos) / 1_000_000.0 × speed`算得，内部不提前做 Long/Float 量化；`setPaused`恢复与`updateSpeed`在**内部精确位置**重锚，保留亚毫秒小数。`setAnchor`、`repopulate`与冻结期`syncPosition`的入参是公共 Long 毫秒，在边界处转 Double 进入同一精确时钟——Long 入参本身不含小数，这里只是「把整数毫秒装进精确时钟」，并非「保留了并不存在的精度」。公开`currentPositionMs`与内部`estimatedPositionMs`是同源派生 Long 边界（`precisePositionMs.toLong()`：截去小数，对非负播放时间等于向下取整），不是第二套可写时钟；内部精度只由`precisePositionMs`决定，入口 Long 取整不反向限制它。上一版「`estimated/currentPositionMs`仍为 Long、`(elapsedNanos / 1_000_000L * speed).toLong()`整毫秒量化」由[本批实施（归档索引）](../history/archive.md#source-414835baa30179f57e48b9aa874a02cd025b1286)替代；公共毫秒 API 与内部精度分开，不新建精度阈值、平滑延时或兜底。
- 滚动位移几何收敛为单一来源`rollingTravelPx(entryTimeMs, preciseMs, pxPerSec)`（**预缩放空间 P 的 px**，非设计 dp；末端由`DanmakuHost`的`scale(s)`映射到物理像素）：tick 过期回收、提示横幅回收与 Canvas 绘制共用它，回收边界与绘制位置不因取整分叉。`earliest`与 notice 的入场判断都消费精确时钟——精确时钟刚越过某整数入场时间不足 1ms 时，该条不再是 future 而取下一条真正未来；无后续弹幕时 notice 从精确时钟的 Long 边界（`toLong()`：截去小数，对非负播放时间等于向下取整）入场。notice 的领先量、样式与宽度口径是既有呈现参数，本批未调整。以上只属状态/算法层的离线契约，未证明真实帧/呈现、真实事件顺序或用户同场景观感；各轮回归、Task 状态与开放项见本 work 记录。
- 自动/绑定/手动选集成功先以Host当前位置repopulate(..., enterFromRightEdge=true)，再对非零outcome数量showNotice；seek使用已装载索引按真实寿命回补。旧lastKnownPositionMs已移除。首次/续播游标只排除当前位置之前的有效入场，后续仍受既有50ms look-ahead、密度和空轨条件，不推广“所有弹幕首次绘制恰好elapsed=0”。此前三条成功回调缺少独立generation校验的事实已由2026-10-15装载协调器替代：取消与请求令牌共同约束提交，见文末修复条款。
- 当前showNotice恒取earliestUpcomingEntry−1000ms，不再钳到当前时刻；不足领先量时可从右缘内侧起滑，无后续才取当前位置。earliest来自Host持有的输入集合，不先按blocklist/密度/类型筛“第一条实际显示”；提示不占轨道，也不受这些开关单独过滤，但总enabled关闭会卸载Host。匹配0条仍可为图标Matched，却不显示生产“已装载”提示；直接State测试可以手工注入0条文字，二者不矛盾。
- notice与普通弹幕同帧时钟，暂停冻结、repopulate清旧提示，无独立墙钟显示超时。当前回收宽度为baseWidth×1.15，绘制另有背景padding并用实际字号布局；不能以合成字宽用例证明含底板/描边的全部像素已离屏。fontScale=2回收测试只防错误乘用户字号，不验证所有真实字体。1000ms领先及样式常量是既有呈现参数，本批不新增或调整。
- **临时诊断开关（非长期契约）**：`DanmakuHostState` 当前带一个启动期**实验模式**开关 `DanmakuMotionMode`（`baseline`/`clock`/`preflight`/`both`，桌面经 JVM 系统属性 `yanamix.experiment.danmakuMode` 读取，Android 恒为默认 `both`），仅在「同一源码基线/依赖/设置/后端下切分『内部精确时钟』与『空轨预检』两项改动做单变量对照」这一诊断目的下存在。**未设置属性时默认 `both`，即上述稳定契约的现行行为不变**；本开关不进入 data/feature 设置或任何公开业务 API，每实例构造期固定、播放中不切换。它属临时实验代码（与既有 blur/卡片级实验属性同类），对照结束、用户观察收口后应连同模式分支、desktop/android actual 与 `app/desktop/build.gradle.kts` 的透传一并移除，其存在本身不是新增的已接受架构决定；解析默认/显式/非法边界与两轴行为见本 work 证据。

## 缩放坐标、缓存与性能证据

[窗口缩放报告](../fix-reports/danmaku-scale-with-window.md)中`heightDp=size.height/density`却称resize不变的文字不成立；当前Host调用已采用后续校正的预缩放空间P。保留原公式及反证，不复制原“零jank/零回归”为当前验收。

- 固定density、正尺寸时`s=(height/density)/1080`，传Host尺寸为width/s、height/s；故P高为1080×density，P宽为1080×density×宽高比。文本.sp测量结果作为P空间宽度，不再额外除density；末端scale(s)映射到物理像素。旧HostState注释的设计dp或/density描述不能覆盖实际调用。density/字体缩放环境变化、字体resolver和layout direction仍需独立核对，未实测跨屏/Android；不以数学关系关闭真实窗口抖动。
- ActiveDanmaku入场缓存展开文本，简体按需缓存，布局key为style+displayText；style包含不透明颜色和DrawStyle，用于隔离底层可变绘制状态，不改变字形测量判据；opacity不入键，随绘制颜色传入，首次测量用当前颜色，桌面图集按绘制时ARGB重建页面paint而不重建纹理。Host的renderCache按dataGeneration/textMeasurer/fontFamily/bold/frameTrace记忆世代，normal与notice共用cache但各自构造style。paint variant在外层miss时以TextMeasurer.measure(skipCache=true)取得自有段落，防止内部LRU忽略纯绘制属性后再次共享MultiParagraph；宽度测量沿原缓存路径。新数据安装释放旧宽度/布局缓存，seek不更换数据世代，保留同数据缓存。索引读取避免toList，却依赖既有tick/draw顺序，不是加锁的跨线程快照；不宣称零分配或真实GPU/GC收益。依据与红绿见[绘制变体修复（归档索引）](../history/archive.md#source-f8e4805a77bcc447aa8605849f76ece26b618482)。
- 20,000只约束当前布局cache条目，达到容量后的miss整体清理并日志，已有hit不清；描边、填充和不同颜色各占paint variant条目（透明度不占），可能更早到达原上限，冷态layout_miss也相应变化。它不是弹幕输入/可见/宽度缓存总数或固定100MB字节上限，不把代码估算当实测内存。densityLimit及无空轨丢弃保留；固定“最长两倍屏宽”的回补上界已移除，改按真实寿命考察历史候选，不新增任意文本上限或更大回看常数。
- 三个cache测试使用Int loader，120次循环仅证明同key复用；Active一例验证String实例；高密度seam用合成120项、手动tick与索引集合对比，不绘真实Canvas或测逐帧耗时。旧notice报告28项含1失败与“通过”措辞并存，后续轨道fixture修改分别保留，不追溯称全绿。相同文本+100ms不意味着相同jitter，当前fixture有效时间4724/4924ms，间隔200ms；详情与静态复算证据见[质量规范](../development/quality.md)。

## 初始接入研究的来源与后续取代

2026-10-03在`8ef52424`全文审定[独立接入研究](../research/danmaku-engine-integration.md)335行。它记录v2.0对参考项目、许可证与设计建议的重新调研；§1的“全仓零命中”、§5.1/§7的“无倍速事件”和S0–S7均属旧时点，不是今天的建设任务。原§1/§5.2称overlay已解决，同时§3.4仍写Windows不满足，保留这处文内叠加；不能误述为本批解决了airspace。

- 四模块草图已经扩为五叶子，构建边与组合根按[模块专题](modules.md)；取详情/设置及provider编排归data，feature组合独立弹幕UI的边界保留。§6.5自动并发搜索/跨源合并被源顺序阈值与单源fetch取代，手动按源检索另分；旧resolve(mediaRef):List不作当前签名。屏蔽由渲染谓词处理，data仍有类型过滤/简单去重，不将研究的多源合并、发送、所有设置项或“必须手动兜底”转换成全部已实现声明。
- 研究§6.3建议每个PositionChanged硬重锚，现普通播放样本不重锚；SpeedChanged事件已经存在。Loading/seek/冻结/倍速各守当前时钟契约，低频锚点不能当显示帧率。Windows/Linux共用Win32 overlay的旧表不证明Linux可用；MediaMP同窗与classic独立owned窗的现分流见[播放契约](playback.md)，不由研究硬件强句认证D3D11、DWM或任意z-order。
- R5与§6.7的中性富文本目标尚不能称为完整表情渲染：当前api的DanmakuRichTextParser仅以`\[(\w+)]`拆Text/Emoji，两个provider mapper调用它；模型含StyledRun，但该解析器不产生样式段。Host.displayText拼接Text/StyledRun.content，忽略bold/italic且把Emoji投影为空字符串，不是inlineContent、图片下载或id→URL管线。Unicode原文本与源标签图片分别判断；八个解析样本与Active文本实例复用例不证明BBCode/HTML/中文标签、任意源语法安全或真实表情像素。此处登记静态差异，不补解析器、图片或回退。
- §9的GitHub API/raw核验勾选是原研究声明，未本批重新获取外部源码/制品；参考项目无弹幕、许可标签与公开API签名也不是分发法律认证。遵守[许可证决定](../adr/0030-danmaku-license-boundary.md)中的独立实现边界，但不沿研究“风险已消除/可安全链接”保证任意组合制品。官方配额/鉴权、其他源标签及商业凭证方案的未勾项保持，当前SurfaceView/overlay静态挂载不替设备验证。原Stage/中变更/落地顺序不恢复为门禁。

## 未决事实与参数边界

2026-10-03在`756257a4`全文审定模块组与compatible两提案，当前五叶子include、组合根和纯API/vendor依赖按[模块专题](modules.md)维护。旧四模块/未勾compatible清单不覆盖现行结构；官方/兼容协议DTO各归自己provider、data编排和单源策略继续有效。提案审定不整体关闭原渲染研究或许可证决定。

该次核对的DandanplayCompatibleProvider以address|realId编码episodeId、首个竖线拆分，未建立独立转义协议；空地址/无法拆分会Error，不能由此保证任意地址字符可往返。其searchAnime失败直接返回Error，但逐anime的fetchBangumi失败会continue，全部bangumi失败也可能Success(empty)；这一吞错状态现已由上文业务失败传播契约替代。fetchComments成功后mapNotNull跳过不可映射项仍保留，不能沿摘要称provider原始内容全部保真。当时日志mock的request-id关联不证明完整search→bangumi→fetch协议、编码/业务映射或真实服务兼容；旧测试边界不追溯改写，也不据此新增校验或重试。

旧 follow-up 把官方凭证配置 UI 勾为完成；当前 DanmakuSettingsStateHolder 仍有 saveDandanplayCredentials，但 DanmakuSettingsRoute/Screen 没有接入保存回调。方法存在不证明 UI 可达；该来源改记为待核验差异，不自动关闭也不擅自补 UI。

旧 D7 的跨源合并与当前单源策略冲突，不按旧表执行；同源简单去重/现有 densityLimit 已有实现，不等于高级相似度合并计数或按时间优先丢弃已经验收。Emoji 图片仍需真实 id→URL 来源，与 Unicode 字符绘制区分。

匹配阈值、年份解析范围、错峰、描边/偏移/区域档位和 20,000 文本布局缓存上限是既有代码/决定中的约束，本迁移不新增或调整，也不把缓存条目上限变成弹幕总数上限。未知配额、商业分发和新 provider 能力仍需对应来源核验。

变更验收覆盖源身份、单源选择、失败隔离、生产 DI、设置持久化、过滤/字体即时且不跳轨、播放边界、真实高密度位移、Android/Windows/TV 输入与布局。历史编译、某次设备反馈和归档状态不能代替当前组合版本的全场景验收。

## 2026-10-15 实现修复

依据用户授权实施的[逐项修复记录（归档索引）](../history/archive.md#source-414835baa30179f57e48b9aa874a02cd025b1286)。以下条款替代前文旧核对中关于窗口/过滤不重登记、固定寿命严格大于端点、seek重复repopulate、跨集宽度缓存累计及缺少异步代际校验的实现状态；历史观察本身不删除。

- 空轨以明确空闲哨兵支持负有效入场时间，allocate/findAvailableTrack/book/reset 同口径，不钳制负偏移或错峰。
- 固定弹幕可见区间与分配器 tail 复用端点一致；过期先退出密度统计，历史回补中的已过期条目也不再重新占轨/占密度。滚动回收仍以真实尾部完全离屏为准。
- 数据安装预计算有效入场键并稳定排序一次；seek复用索引。首次从右缘装载二分定位，不扫描/测量过去文本；历史回补允许冷路径按真实寿命线性考察过去候选，不预先测量整集，也不将这次扫描称为性能提升。
- seek早于首次布局时记录pending，保持暂停语义，在几何就绪后的下一播放tick按当前精确时钟补执行；新seek/新数据替换pending，setHostSize不做全量回补或可见列表写入。
- PlayerDanmakuLoader统一自动、绑定回退、重匹配和手动选集的媒体身份/请求令牌。切换或退出取消旧请求；成功、失败、notice及面板提交校验归属。手动绑定用发起时捕获的mediaRef，持久化返回后再次校验，之后才提交成功状态。
- 身份变化立即清旧Host。Loading通过协调器清场并作废已装载标记：尚未提交的有效在途请求保留，已无未来结果时补有效重载；时钟暂停/首帧复位仍归Effect。总开关启用为当前媒体装载，同媒体成功数据的普通关开与无关绘制设置不重复拉取。
- 实验运动模式仍只切换时钟/空轨预检两个轴；这些公共正确性修复作用于各模式，不能再把baseline整状态等同b4旧算法。冻结的旧算法测试源与分歧说明保留。

## 窗口显示脉冲与独立视频层（桌面默认）

依据[轻量顿挫分析（归档索引）](../history/archive.md#source-bc87711f8fef14624e42b73e3fe6fb796326c023)及[帧源工作记录（归档索引）](../history/archive.md#source-7177601fde7a5b5aaa6af4713bdc26c37e91191b)，Host帧循环通过 `DanmakuFrameSource` 注入。2026-10-17 用户明确要求将独立视频绘制层和窗口VBlank帧源一起默认启用，见[默认接入决定](../adr/e214d108-f600-42f9-9c66-2fed220d1f18-default-danmaku-pacing.md)。桌面MediaMP普通启动不需优化参数；common／Android的Compose适配器继续在 `withFrameNanos` 回调内执行tick。一个Host state生命周期使用同一单调时钟域，播放中不切换时钟域，不恢复普通位置样本硬重锚。

桌面未设置 `yanamix.experiment.danmakuFrameSource` 即使用 `vblank`：由app组合根绑定主窗口，按窗口monitor对应DXGI output等待VBlank，UI协程消费最新已观察脉冲。Native线程不读写HostState、缓存或可见集合；tick与draw仍在UI线程串行，tick不要求位于同一个Compose帧回调中。未设置 `yanamix.experiment.videoDrawLayer` 即启用视频节点的 `graphicsLayer { compositingStrategy = Auto }`，弹幕与控件不纳入该层。保留旧属性名，显式 `compose`／`false` 仅作为诊断对照。

窗口首次需要后持续观测硬件脉冲，UI延迟时合并消费最新时刻，不按固定帧率、固定步长或延迟上限补造时间；JFR保留全部native脉冲及源身份，应用帧保留实际使用的时间。取消立即解除UI等待，daemon native线程在系统等待返回后释放COM资源；失败显式暴露、采集标失败，不自动降级。返回时刻只是VBlank唤醒单调时间，不冒充swapchain实际呈现反馈。

窗口帧源由 `DesktopDanmakuFrameSourceOwner` 随应用窗口持有。系统关闭与自绘关闭按钮都通过 `requestClose`，先close帧源、取消UI等待，再执行原来的窗口退出动作；组合的DisposableEffect只作幂等清理，不能单独承担“原生HWND销毁前停止源”的顺序保证。已经在途的native等待可以成功返回，也可以在关闭后失败；关闭状态下不再向Host交付或将等待异常记成播放期故障，COM仍由原线程释放，不在UI线程join。未声明关闭时的Monitor／DXGI失败继续使采集failed。来源与真实窗口／DXGI／采集红绿回归见[关闭修复记录（归档索引）](../history/archive.md#source-1f0c67cf986ead53fb8f546fddb023a1860751c7)。

本节记录用户已授权的默认实现，不替代暂停、seek、倍速、绘制几何与许可证契约，也不宣布所有场景真实流畅性通过。普通启动仍不启用JFR、逐帧导出或系统采集；显式诊断覆盖不自动降级。受控图形测试沿用同模块现有300秒终止预算以终结GPU／窗口异常，不给应用或采集新增时长上限。

[首次VBlank实际播放对照（归档索引）](../history/archive.md#source-507cefcc3c4719e6cdae116413912dd2f88d3775)观察到持续步长错配显著收敛，但仍有偶发长帧并揭示上述关闭竞态；原incomplete录制与旧测试边界保留。当时仍为非默认候选，默认接入由后续用户指令另行授权；该观察不代替光学、多屏或所有场景验收。

2026-10-15该轮离线验证为弹幕UI 218项、播放器功能139项通过，桌面应用与相关Android目标编译通过；真实Composition、字形、GPU/呈现、设备与流畅性未由这些测试覆盖。2026-10-16绘制变体修复后，弹幕UI全模块221项通过，Android兼容编译通过；新增真实raster测试验证了有限字体/密度样例的像素与原生调用，具体范围和未验证项见[本轮记录（归档索引）](../history/archive.md#source-f8e4805a77bcc447aa8605849f76ece26b618482)，播放器139项并非本轮重跑。MediaMP视频独立绘制层已消除用户此次测试中的逐帧顿挫这一结论保留，偶发顿挫仍待用户运行验收。

## 最终文字绘制排除实验（诊断专用）

`LocalDanmakuTextDrawExperiment`默认null，普通播放继续完整绘制；仅显式诊断composition提供`DanmakuTextDrawExperiment`。它控制普通／notice文字的最终描边与填充调用，测宽、paint布局、运动／裁剪、帧循环及notice底板继续执行；skip时帧探针不把计划位置冒充实际画出的代表文字。计数器只在提供实验对象时工作，由Host UI线程读取快照，无系统属性、持久设置或产品UI入口。受控验证与适用边界见[文字绘制对照（归档索引）](../history/archive.md#source-1c0982b98d8cbacc3d064328811e5abd64b52ff8)；这项排除实验不改变独立视频层和VBlank默认值，也不等于最终产品性能修复。

## 2026-10-18 Windows 正式图集接入

用户要求将现有优化接入正式播放，实施和未关闭项见[接入记录（归档索引）](../history/archive.md#source-815c413669e24c9c640344800923ba7d1ec0d28c)及[接入决定](../adr/b7d12e45-a432-4a42-9753-ae3b9574c76f-default-desktop-danmaku-atlas.md)。Windows x64 Host缺省atlas，Android及其他desktop文字路径保持Compose；实际自动化验收范围为Windows MediaMP。默认入口、像素、生命周期、受影响回归及同源码正反长测已完成；显示跑间波动、GC代价和真实用户播放待验范围由work明确保留，不宣称全部卡顿根治。

- 字形shaping、测宽、paint layout、运动和可见性仍归现有Compose Host；普通文字与notice经同一绘制接口，底板保留。实际Paragraph的Font/Paint/glyph位置在UI克隆，worker只处理独立CPU资源；冷态完整原绘制，ready后按当前位置/四相位重放，保留彩色RGBA。
- Native栅格按真实字形边界增长并复用readback存储，不沿用128像素实验上限；单色页为ALPHA_8，彩色页为声明sRGB的RGBA8888。纹理页受平台尺寸约束时分块，不截断文本。data/font/measurer世代更替及实际scale变化退役旧资产；seek、过滤、总开关和精确时钟的既有语义不变。
- worker每glyph只查询一次原生bounds，并只创建一次该glyph的TextBlob与不透明Paint，复用于该glyph的四个栅格相位；相位仅改变canvas变换，资源在这四相位结束或异常退出时释放，不跨glyph、布局或世代缓存。保持单glyph查询颗粒，不将原生单strike持锁跨度扩大到整个run。触边扩张和RGBA语义继续保留；计数红绿、CPU/Direct3D像素验证及未关闭显示保持见[残余显示保持记录（归档索引）](../history/archive.md#source-e24f3d6979ce87bbfc8140f794377cd09a3694e8)。
- 边界触边重试以当前glyph的请求范围移动整数origin，并将该请求宽高扩为3倍；共享已保留capacity只用于容器复用，不能作为下一相位／glyph的增长基数。扩张后仍保留原glyph区域、phase与裁剪语义；真实ink继续触边时允许再次扩张，不添加尺寸或重试次数上限。
- 播放中的ready发布沿用下一显示时钟绘制；暂停时ready才额外请求UI重绘，避免异步失效改变update/Present相位。失败显式传播，不自动切换renderer。Host关闭不joinCPU worker，worker在原线程释放工作区，native picture引用按Skia所有权保留。
- 捕获资源由同一worker实际初始化，UI在ready前不触碰capture／矩阵辅助类，继续完整Compose冷绘制；ready后才捕获真实布局。初始化失败沿原异常路径暴露，close与ready发布协调；renderer通过RememberObserver补齐组合forgotten／abandoned时的幂等非阻塞清理。DLL写回保留原字节相等校验与固定ABI检查。依据与仍未解决的首测／显示尾部见[初始化决定](../adr/fecf6595-4729-4811-96bc-4b388be3a018-desktop-atlas-capture-initialization.md)及[诊断记录（归档索引）](../history/archive.md#source-0b67ecc20708aabc2cd0b20e7863579fe04677ea)。
- 同一启动worker还用renderer所属classloader解析Compose冷绘制返回类型`androidx.compose.ui.graphics.Brush`，再发布原capture ready；`Class.forName(..., initialize=false)`只加载类型，不创建Brush、不运行其静态初始化、不生成假文本或绘制。实际采集观察到该类在播放中由`TextStyle.getBrush()`迟加载并读JAR；独立冷JVM验证准备线程归属，完整播放FileRead验证读取移至worker。它只覆盖这项已定位的类解析，不代表所有类／字体／GPU首次工作已准备完毕，依据见[残余显示保持记录（归档索引）](../history/archive.md#source-e24f3d6979ce87bbfc8140f794377cd09a3694e8)。
- Windows窗口根可授权自己的标准resolver身份；仅null默认字体且当前resolver同一引用时，atlas worker提前测量首个真实未来候选，UI按owner／epoch在缓存仍空时接纳Float。cache miss继续原同步测量，不等ready、不改帧起点／entry／轨道。State身份属于renderer世代；默认启用、显式false仅作诊断。选中字体、未知resolver、notice／回补等不满足条件时沿原路径。来源、单次显示改善、额外分配与未关闭项见[首次测宽决定](../adr/13a12aa1-b9d9-4176-b394-da0a8f459687-desktop-initial-width-cache-prefill.md)及[配对记录（归档索引）](../history/archive.md#source-7a62841234351a039a0e208d347fe59e6e423a2f)。
- 持续播放默认继续为`nextIndex`当前真实未来候选预填BASE宽度，仍限上述授权默认字体。过滤、过期、无空轨、已到发射前视或缓存命中时停止本次机会，不扫描后续尾段；原tick继续决定发射及跳过。每renderer最多一个排队/运行请求，完成不递归调度；notice／待回补解除后恢复资格。worker复用其独占测量环境，Paragraph不跨线程且不保留LRU。原initialWidthPrefetch=false关闭全部准备；continuousWidthPrefetch=false仅保留原首条诊断路径。两属性均不进入用户设置；行为、代价和残余脉冲/绘制长帧见[持续测宽决定](../adr/afc8c246-4532-4165-a747-b0abfa165e78-desktop-continuous-width-prefill.md)与[工作记录（归档索引）](../history/archive.md#source-c21579d6f9a9fca3aca07591315319180eab5327)。
- `yanamix.experiment.danmakuTextRenderer=compose`为显式对照；普通启动不需要优化参数。默认不采集，LocalDanmakuTextRendererProbe默认为null，仅显式诊断composition记录数字快照。
- native桥固定Skiko/Skia ABI，由普通Gradle构建并作为模块资源装配；运行时不读docs或旧实验DLL。Windows源码构建的MSVC/SDK前提见[构建规范](../development/build.md)。本节不改变许可证边界，不声称残余首用尖峰、所有色彩空间或所有用户场景已经解决。

2026-10-19 边界扩张修复及当前验收见[首用长帧反馈环记录（归档索引）](../history/archive.md#source-40b9c2a1df3f96586ba2d7d1b5a8bbb14183147c)：同glyph重用的有效红／定向8项绿、完整模块235项与独立GPU 1项（内部48组Direct3D完整RGBA像素比较）通过，Android仅编译通过。新增`介`字回归覆盖重用与四相位字节一致，不单独证明该扩张glyph对独立native reference全像素等价；GPU覆盖其既定字体／文本／密度／scale／偏移组合。有限30秒CJK对照显示供给和Picture长峰改善，但GC总暂停增加、PresentMode与显示周期不同，不能宣称全部显示改善；真实用户播放及残余GC／显示尾部仍开放。诊断参数后续严格解析只经CLI验证，旧性能数值仍对应各轮原agent SHA。

Windows桌面当前启动策略保留Skiko的周期显式GC请求，以`-XX:+ExplicitGCInvokesConcurrent`交由既有G1并发回收，避免已实测的显式G1Full长暂停；app测试共用同一参数列表，显式baseline诊断可覆盖。该策略不禁用GC、不改变堆／缓存预算、语料或默认绘制组合；仍有STW暂停与并发CPU成本，不关闭所有显示尾部。来源、适用JVM和验收边界见[并发显式GC决定](../adr/9b8c2284-ecfd-49f1-a85f-04112483fb36-desktop-concurrent-explicit-gc.md)及[本轮工作记录（归档索引）](../history/archive.md#source-9a330b7415a57b313e1695b3fec5a0edab206b2b)。
