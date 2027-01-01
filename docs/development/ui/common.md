# UI 通用约束

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/common"],"sources":["docs/fix-reports/server-management-and-cross-server-episode-recommendation.md","docs/fix-reports/stage-8-server-management-loading-and-title.md","docs/fix-reports/stage-8-details-episode-preview-selection.md","docs/fix-reports/stage-8-details-four-experience-fixes.md","docs/fix-reports/stage-8-search-empty-suggestions.md","docs/fix-reports/stage-8-search-filter-options.md","docs/research/step2-execution-report.md","docs/research/server-management-and-aggregate-media-ux.md"]} -->

来源：旧 `.trellis/spec/frontend/index.md`，SHA-256 `8180c6fb57228e28d14693eb7bdd573682a49d32c02eac3ee229be8010059253`；原件保留只读，逐文件映射见迁移工作记录。旧索引内独有的检查条款保留在本页；主题路由由 docs/index.md 负责，不复制第二个总索引。

## 组件、状态与形态边界

建设期 Stage 2 §4/§5 与 Stage 8 §4 中的长期约束在此承接；阶段顺序与“以后才实现”不是当前门禁：

- Material3 交互控件、业务点击容器、媒体 rail 和列表经 Yanamix foundation 或更高层 wrapper 使用；Text/Row/Column/Box 等基础布局不因此禁止。不要在 feature、app-shell、video-player-ui 再造一套按钮/点击/列表风格。
- 一项逻辑操作对应清晰的交互与可聚焦单元，多动作卡片显式分组；不能以 wrapper 已存在为由声称 TV 初始焦点、DPAD 或焦点记忆已经验收。
- 共享容器、行组件或拖拽库只复用其呈现/手势职责；保存、关闭弹窗时应用更改、取消回滚和持久化完成仍由调用方承担。标准弹窗与不同排序场景的具体事务边界见[弹窗](dialogs.md)、[拖拽](drag-reorder.md)，不能把“统一视觉/同一库”当作统一业务生命周期或全部回调已验证。
- feature 通过构造/入口获得依赖，不直接调用 Koin get/inject/koinInject；DI 归组合根和各层 module 定义。foundation 不依赖 data/feature/datasource/playback 或具体平台实现。
- 状态显式区分初始加载、成功空内容、失败、保留旧内容的刷新；null 只表达语义上的缺失，不同时冒充加载/权限/错误。具体请求交错与取消见请求所有权专题。
- 业务状态和加载逻辑不按 phone/tablet/desktop/TV 复制；形态、输入和密度按自适应专题选择呈现，remote 可以有专用 layout，不能因此复制业务。
- 图片统一走图片专题规定的组件与装配边界；旧“Coil 只能出现在一个组件内部”的绝对句不能否定 app-shell 的已建立图片 loader/缓存/预热装配。

## 服务器卡片与设置页的历史约束归属

2026-10-03 在 `ba50f87f` 关联六任务目录38材料与六报告，定向核对当前服务器/设置页。详细行为分别维护在[图片](image-loading.md)、[布局过渡](layout-transition.md)、[图标](stateful-icons.md)、[弹窗](dialogs.md)和[只读评估](../data/cross-server-evaluation.md)，不把历史大报告作为第二份现行规范。

- 服务器当前身份由app-shell显式传activeServerId，不用顺序/loggedIn推断；loggedIn是本地会话信息，不等于网络在线。缺失计数与真实0分开，计数/观看时间的旧实机DI透传和请求字段返修保留；本批未重验所有端点。Grid现有220dp最小列宽/160dp固定高度、List96dp为视觉约束，领域值完整；旧240/176dp不是今天尺寸。
- 卡片系统标签先于用户标签，编辑器只存用户列表。当前生产调用把预览maxLines设为Int.MAX_VALUE，使用卡片剩余高度并保留+N入口；组件默认两行不代表List/Grid仍固定最多两行。ContextualFlow以immutable snapshot为key，itemCount与lookup来自同一快照，不用getOrNull吞删除竞态。两Desktop预览例只验证1→12→1重组无异常及特制颜色的中心线误差≤1像素，不证明全部字体/标签/溢出数量与点击。固定尺寸、预览收敛和数据截断分别判断。
- 旧报告List信息后8dp、280dp首选标签宽度是当时排版；当前ServerListCardColumns另有140dp信息首选、70dp数量列和4dp间隔/右留白，定向测试已断言信息后4dp，不以报告恢复8dp。准确+N、完整标签编辑与删除可达性继续有效；具体事务只维护在弹窗专题。
- 卡片详情刷新失败（2026-11-05 用户裁定，见[数据写回与缓存一致性修复记录（归档索引）](../../history/archive.md#source-ba96d1082f6a8d6d3a1de94db41bec7a0535ca19)）：失败字段保留旧值，先取本页已显示的值，其次取已存缓存（过期也用），两者都没有才显示失败；失败经全局 AppSnackbar 按服务器去重提示一次，不清空卡片。`Unsupported`（数据源不提供该字段）不算刷新失败，不提示。只有三项全部成功才前移 cachedAt。
- ServerManagementHolder在App组合长期remember；LoadingState默认零延迟，仅服务器页沿既有150ms显示阈值，隐藏期间是空内容Box，离开Loading组合后effect取消。该参数不取消请求、不判失败，不是请求超时；旧“标题与媒体库一致”基于当时媒体库标题，今天媒体库已用全幅Hero，不能由此恢复旧标题。此次未量当前两页标题高度。
- 设置首页标题、提示和入口同处页面verticalScroll，rememberScrollState可随现有保存容器保留位置；宽窗仅设置内容限宽居中，标题全宽。旧九入口后来已扩为13类；当前清缓存→日志查看器→诊断→关于，PlayerBackend按平台回调隐藏。旧名为cacheEntryIsImmediatelyAboveDiagnostics的测试只比相对bounds，不能证明紧邻；不按旧需求删日志入口。
- 设置Desktop七例在360×320dp/default MaterialTheme测试诊断滚动点击、全入口24dp图标、两个特定向量、相对顺序、缓存弹窗和关于入口及顶部/底部非单色PNG。没有真实触摸/触控板/TV DPAD、返回滚动恢复或所有入口回调断言；旧勾选与当前静态断言不冒充新一轮运行。

本批不新增布局/加载参数、限制或回退；旧真实Desktop1200×800/800×600目视、编译通过、未触发长按及Android/TV未验均保持原范围。ADR的早期条款按具体后续修订解释，不整体宣布无效或已审。

## 服务器管理研究的现行归属

2026-10-03在`8ef52424`全文审定[服务器管理与聚合体验研究](../../research/server-management-and-aggregate-media-ux.md)263行。§2是当时现状，§4为建议，§7才是已确认产品决定；不是三份独立验收。List紧凑/Grid独立管理卡、activeServerId显式输入、状态字段不伪造、保持点击导航继续由本页及[只读评估](../data/cross-server-evaluation.md)承接。

旧180dp/72dp共用卡片已不同于当前220dp/160dp Grid与96dp List，早期不展示用户名/媒体数量的理由也不能变成永久禁止：现cardDetails等独立载荷提供相关字段，不是ServerProfile凭空增加数据。loggedIn仍只代表本地可恢复会话，不作为在线/最快线路或实时健康证明。研究要求据内容及多端截图确认尺寸，当前常量存在、后续有限Desktop反馈不等于窄屏/超宽/TV、跨行拖拽与全部状态矩阵已通过。

来源比较目标不等于恢复首版chips或“所有MediaItem字段都要上卡”：当前海报框、Match/Loading/Missing/Degraded/NotFound分组、Check/ThumbUp和可选质量行按评估专题维护。研究§4.2先建议不引入解析成本，§4.3/§7随后确认单集质量解析与状态模型，二者分时点；不据前段删当前质量载荷。自动推荐只展示、不改变播放目标、活动服务器或导航；自动跨服播放/故障切换/测速仍是另一个业务范围，旧Stage提案流程不重新启动。

## 播放器触摸、交互配置与倍速

2026-10-03以`49ed7ce5`审定触摸、交互选项、倍速三报告及语言/Popup关联，定向核PlayerOverlayContent、VideoPlayerUi与Android控制器。协议选轨与上报归[播放契约](../../architecture/playback.md)，嵌入菜单坐标归[弹窗](dialogs.md)，不在UI复制后端或持久化真相。

- 触摸层只在Touch且菜单/倍速轮盘未展开时挂载；越touchSlop以首段主轴锁向，横向seek预览、正常抬指一次提交，纵向按起点半屏控制左亮度/右音量并实时提交。未知时长/关闭开关/能力null分支只消费，不预览/提交；菜单让位不证明所有多指、取消、焦点或TV场景已验。HUD基于拖动状态，没有新增停留计时器。
- Android亮度只写Activity窗口，不写系统设置；种子来自原窗口/系统值，系统键不可读时既有0.5仅作HUD起点。dispose统一设BRIGHTNESS_OVERRIDE_NONE，不恢复进入前可能已有的窗口override，也没有多owner合并。音量用STREAM_MUSIC/flag=0，fraction只首次播种后由手势更新，硬件键没有订阅；后续拖动可从旧fraction出发，不能沿旧报告保证绝不跳回旧音量。真实设备副作用/系统HUD/恢复未本批验证。
- PlayerInteractionConfig的手势、显示和长按开关是持久配置；亮度与当前倍速是会话状态，不按同一存储语义概括。平台能力缺失为null使对应功能隐藏，能力存在不证明实际调用成功或保存/并发已验。系统时间、电量与cache-speed来自不同刷新源，旧编译记录不证明真实刷新、所有片源速率或电池行为。
- 常驻倍速范围0.25×–4.0×，按钮0.1×、轮盘0.25×，两位小数格式已替代最初去尾零/一位小数方案。收起/展开共用胶囊，中心高亮显式Center；展开/高度过渡暂停自动隐藏，过渡锁点击。initialFirstVisibleItemIndex先定位不保证真实窗口无跳帧；点中心/外部收起已接线，返回键和TV焦点/DPAD仍不因通用布局存在而完成。
- 长按按平台viewConfiguration.longPressTimeoutMillis识别；关闭时Long.MAX_VALUE/2是原哨兵，不是网络超时。配置倍率1–5乘原当前速度后封顶4×，HUD显示绝对速度。VideoPlayerUi暂存基准/是否非Playing并隔离boost回声，onEnd异步恢复；相关PlayerResult未消费，手势onEnd也不在finally，不能保证取消、dispose、命令失败/迟到回声与交错协程下均还原。纯倍率/格式测试不是控制器端到端或真实引擎回抛证明，FakeMediaPlayer缺SpeedChanged的旧测试缺口保留。

原18/64/6例与后续格式断言均按报告版本保留，不累计成当前执行结果；真机手感、硬件键、长按恢复、TV/返回键和生产MediaMP视觉验收仍开放。既有步进/动画/量程不改，新增用户可见文案仍遵守统一展示语言入口。

## 搜索建议与详情呈现的后续来源

2026-10-03以`ae7c9001`审定六份页面/详情/搜索报告。请求资格与来源归[请求与缓存](../data/request-cache-lifecycle.md)，选择与异步字段归[请求所有权](request-ownership.md)，图片身份/重试沿[图片规范](image-loading.md)，不从旧Stage范围恢复执行门禁。

- 建议是空输入结果区的服务器内容派生文本，不是键入联想、历史或热搜。旧Adaptive Grid→左对齐FlowRow→居中FlowRow的返修保留；当前生产已用AnimatedFlowSuggestionLayout自定义测量/行居中和位置插值，不是普通FlowRow。所有建议一次组合，文本单行不软换行、测量宽度可为无限；长气泡不保证完整落在视口内，不由“数据未截断”宣称任意窗口均可读。
- 现有150ms只在建议云宽度变化时冻结旧布局宽度/size class，之后spring插值；它是既有UI防抖，不是请求超时或主题过渡结束信号。oldPositions按文本保存位置，当前没有随新列表清表；100请求批量不保证整个map/组件生命周期最多100项。真实连续resize、字体/长文本、取消与所有设备未本批验收，不增新阈值或删除缓存。
- 搜索类型是Genre，媒体对象类型仍为搜索范围；年份和年代可以并列多选、任一命中。筛选行标题和已选标签同处YanamixActionSurface，领域值不为视觉裁切而截断。filter/sort在Content本地投影，单服只有displayStyle写设置；旧“不缓存筛选选项”和显示样式持久化不是同一概念，也不声称所有设置变化自动重载。
- 详情当前Logo/LogoLight按isNeutralPageForegroundLight选择并互为缺席回退，沿真实页面前景极性而非旧仅Material背景亮度；maxHeight为heroHeight×0.22、maxWidth为可用宽×0.62、最小高度56dp和Fit属于本场景既有布局。加载/失败回退标题，不保证任意比例/字体/窗口都无裁切或重复请求。播放进度的双侧裁剪共用胶囊，不等于实际播放进度已经远端确认。
- 详情简介独立AnimatedContent，预览4行/ellipsis只影响呈现，点击bottom sheet显示全文；简介与选轨过渡分开，当前竖屏位置在选轨器之后、季集之前，不用旧“操作区后立即简介”复原页面顺序。缓存摘要不能用缺少的外部链接/剧集信息冒充已确认空；字段完整度和主已看目标仍按请求所有权及现有主体决定。

旧报告中的编译/状态用例不覆盖上述全部生产布局、真实图片和交互。没有修改既有用户文案、量程、150ms/4行或任何存储行为。

## 播放器共享控件提取报告的后续边界

2026-10-03在`07c54f4c`全文审定[Step 2记录](../../research/step2-execution-report.md)。旧254/83/282行文件统计和372→159精简、98任务/40s只属当时版本，不按它恢复桌面分栏、MediaSelectSheet/commandError待接线。当前共有状态/回调契约已扩到source/选轨、选集、弹幕、全屏、倍速和设备能力；平台actual仍持播放器履行surface协议，公共overlay不持实例不等于纯函数无composition状态。

Playing才投影暂停动作，菜单/倍速轮盘/过渡暂停自动隐藏；3s/300ms是既有视觉参数，不是请求超时。Pointer唤醒/双击全屏、Touch手势和nullable能力回调各有门控，低层回调存在不保证命令成功、所有键/焦点或真实surface一致。Android Box叠加不单凭架构证明SurfaceFlinger实际启用hardware overlay、零拷贝或稳定60FPS；桌面MediaMP同窗和classic独立owned窗也不能由同一公共组件获得相同合成保证。

完整PlayerOverlayContent缓存轨道像素wiring用例确实从生产公共组件进入，但900×600样本全部操作回调为空、没有真实MediaPlayer；整帧像素非零差异和两个离散区间不等于所有位置、交互/淡出计时或native输入端到端验收。菜单与原点细则继续归[弹窗](dialogs.md)，窗口/后端生命周期归[播放](../../architecture/playback.md)，不新增同义控件或重写旧步骤计划。

## 收藏分段浏览与显示契约

承接[收藏决定的已接受修订](../../adr/0037-stage-8-favorites-page.md)，导航位置/栈归导航专题，媒体用户态与当前响应式缓存归数据专题，不恢复旧直接passthrough或cachedLoad接口：

- 收藏有电影、剧集、演员、集、季五标签；非聚合时依当前服务器，聚合时外层类型、内层服务器分区，演员不跨服去重。无全库过滤端点替代本页已加载结果派生选项。
- 每标签显示过滤动作；演员即使无可用维度也保留该动作。集标签不提供样式切换，其余四标签提供搜索页同款List/PosterGrid/BackdropCards/BannerCards与单选bottom sheet，不提供排序按钮。
- 四个可切样式标签各自持久化样式键，不改成搜索页单一全局键；布局/尺寸遵守对应搜索style及共享组件，不恢复最初统一140dp/两态toggle。该旧值不是新限制，本次不改变代码尺寸。
- 电影/剧集复用海报呈现，季/演员遵循对应卡片语义；集主标题为剧名，副标题保留S×E×/集名等信息，点击用seriesRef进入详情并携episode播放目标。季用自身ref，演员用PersonDetails；UI不伪造Person为MediaType。
- 过滤选项从当前已加载收藏集合本地派生，移除“仅收藏”开关；初入只加载当前标签，其他按需加载并在访问内复用。辅助隐藏分类策略、未知归属及失败语义继续按请求所有权，不以访问内复用替代SQL/用户态权威。
- API/数据层的media与person路径保留类型区别，能力不支持显式Unsupported。旧ADR演员“不能缓存”、媒体“直接passthrough”的历史判断不能覆盖后来当前缓存/用户态契约；本次只承接产品语义，不恢复P7删除的旧仓储接口或宣称全部加载交错/真实设备已验。

## 按任务读取

- 居中弹窗、弹窗内列表或设置项：读取 [Dialog Guidelines](dialogs.md)。
- 外观主题模式或调色板选择器：读取 [Appearance Selection Guidelines](appearance-selection.md)。
- 带 query/filter/tab/refresh 的状态持有器：读取 [Feature Request Ownership](request-ownership.md)。
- Lazy 列表或网格的拖拽排序、边缘自动滚动：读取 [Compose Lazy Drag Reorder Guidelines](drag-reorder.md)。
- 修复间距、对齐、换行或裁切等视觉布局缺陷：回归测试必须渲染真实页面入口或生产代码实际复用的布局组件；不得用手写的简化父子结构代替真实测量链。
- 同一稳定条目集合在 List/Grid 等布局之间切换：读取 [Layout Transition Guidelines](layout-transition.md)，以单卡片共享边界位移/变形表达布局变化，不使用整页淡入淡出。
- 跨 feature/UI 的多态状态图标：读取 [Stateful Icon Guidelines](stateful-icons.md)。
- 顶层过渡同时保留两棵 live 页面树，且全局 Theme/CompositionLocal 也会逐帧变化：读取 [Root Transition & Global Theme Animation](root-transition-theme.md)，用同一个 Transition 的真实 idle 状态错峰。

## Quality Check

- 居中弹窗必须同时在浅色和深色主题检查容器层级。
- 弹窗内行组件不得依赖页面默认 `surface` 背景；调用侧必须显式选择与弹窗匹配的容器色。
- 共享组件新增参数必须保持默认值兼容，排除页面不得被间接改变。
- 被两个及以上页面/控件复用的项目本地第三方矢量图标必须在 `ui:foundation` 单一定义；定义旁记录官方源文件 URL、固定 revision 与许可证，消费端只引用共享 `ImageVector`，不得复制 SVG path。单图标需求不得在没有额外收益证据时引入完整第三方图标包。
- 可视化选择器必须保持既有状态回调、RadioButton 语义和紧凑/宽屏响应式布局。
- 可替换请求必须采用 latest-wins；刷新中切换 tab/target 不得遗留页级 refreshing。
- Lazy 拖拽排序必须让真实容器和 reorderable state 共享同一 Lazy state；可点击卡片的 drag handle 不得被内部 clickable 抢占。
- 跨列表 / 标签区域的自定义 Lazy 拖拽必须保持稳定 `startOrder`，以当前 `layoutInfo.visibleItemsInfo` 解析目标，并让非活动项只在真实 Lazy item 内位移；浮层使用 `matchParentSize()`，不得恢复冻结槽位、scroll displacement 或根层全列表副本。release target 必须区分 baseIndex 与物理槽，并以 `-viewportStartOffset` 转 root 坐标；生产测试需比较 overlay 末端与最终真实行 Rect，而非只看最终顺序。
- 视觉布局缺陷除节点边界断言外，至少完成一次真实组合的离屏截图核验；自动化若不持久化并人工查看截图，不得只断言 `captureToImage()` 的宽高大于零，至少要验证截图存在非单色像素或目标关键区域的像素差异。从用户截图估算窗口尺寸时必须区分物理像素与 Compose `dp`，避免以截图像素直接构造错误的测试宽度。
- 当前顶层与登记的栈内双live树过渡都门控全局主题：顶层直读同一Transition，栈内通过同一登记表，并结合route/registrationEpoch处理未应用空档；无空档且idle才提交latest。禁止用delay/timeout/轮询近似结束，动画hooks保持无条件调用；细则只维护在[根过渡专题](root-transition-theme.md)，不复制旧顶层排除规则。

## Shared Refresh Button as Loading / Retry Leading Action

- 服务器分区标题等“同一前导位置在 Loading 与可重试终态之间切换”的场景直接复用 `YanamixRefreshButton(isRefreshing, onRefresh, modifier, contentDescription)`；不得新建平行加载/重试包裹组件。
- 调用方只把领域状态投影为 `isRefreshing`：`true` 显示按钮既有加载态并禁用，`false` 显示 Refresh 图标并调用 `onRefresh`。不得把 `PartitionStatus`、请求 Job、generation/token 或退避策略下沉到 foundation。
- `contentDescription` 缺省时继续使用页面级本地化“刷新”；分区重试必须传入遵循 `AppLanguageSettings.lockedDisplayLanguage` 的“重试”描述，不得以可见文字替代图标。按钮内部统一用 fade in/out 切换内容。
- 紧凑标题行不得叠加额外 item spacing；复用按钮自身视觉边缘即可。回归测试至少覆盖 Loading、Success、Degraded：所有终态均可重试、标题 x 坐标在状态切换前/中/后不变、按钮与标题间距符合页面要求，并验证过渡中间帧与真实页面截图内容。

## Inline & Transient Feedback Component Selection Matrix

All user-facing error, warning, info, and success feedback in production UI modules must use shared `:shared:ui:foundation` feedback primitives (enforced by `python tools/ci/check_feedback_ui.py`). Bare inline `Text(..., color = MaterialTheme.colorScheme.error)` or `Text(..., color = MaterialTheme.colorScheme.semanticColors.warning)` calls are disallowed outside approved foundation primitives and domain log throwable stacktrace rows.

| Scenario | Component | Severity / Accessibility | Notes |
| --- | --- | --- | --- |
| Full-screen load failure (no usable content) | `ErrorState` | Error icon + message + Retry button | Do not hand-roll centered error `Box`/`Column` containers (e.g. log viewers). |
| Persistent inline / section / sheet / dialog feedback | `AppBanner` (`Default` or `Compact` density) | `Info`, `Success`, `Warning`, `Error` via `ColorScheme.semanticColors`; `Modifier.statusLiveRegion` (`Alert` for Error, `Status` otherwise) | Supports optional primary/secondary action and dismiss controls; pass `announceLiveRegion = false` only when an outer wrapper already owns `statusLiveRegion`. |
| Transient action failure or non-blocking notification | `LocalAppSnackbarManager` (`AppSnackbarMessage` via `AppSnackbarHost`) | `Info`, `Success`, `Warning`, `Error` with `dedupeKey` | Provided at `App.kt` root while preserving `shellChrome.snackbar` gating; use for zero-layout-shift transient alerts (e.g. `LibraryScreen` partial refresh, cache clear failure). |
| Form field validation error | `YanamixTextField(isError = true, supportingText = ...)` | Error border + supporting text | Keep field-specific validation attached to the input field instead of detached bare `Text`. |
| Compact capsule status indicator (zero layout shift) | Structured `Surface` pill with severity `Icon` + `Text` + `statusLiveRegion` | `resolveAppBannerColors(AppBannerSeverity.Warning, ...)` + `Icons.Filled.Warning` | Used in `LibraryScreen` `ServerBadge` paired with deduplicated `AppSnackbarMessage` (see ADR `7c8e4b1a-5d2f-4e90-a631-9f4c2b8d10e5`). |

