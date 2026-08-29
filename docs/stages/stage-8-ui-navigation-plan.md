# Yanamix 阶段 8：Material3 UI 与导航体验重构开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md`、`docs/architecture/01-navigation-map.md`、`docs/architecture/03-adaptive-ui.md`、ADR-0006、ADR-0007、ADR-0012 与 `docs/stage-follow-ups.md` 制定阶段 8 计划。

## 1. 阶段目标

阶段 8 的核心目标是把阶段 2 到阶段 6 形成的可运行界面升级成一套可长期维护的 Material3 设计系统和导航体验，同时为后续 TV 适配预埋低成本扩展点。

### 1.1 当前有效计划

<!-- v1.3: 明确 adaptive UI 调整/重构以现有导航契约为基线。 -->
Stage 8 当前有效计划是：在 `docs/architecture/01-navigation-map.md` 已定义的 route key、route 参数、顶层目的地和 ADR-0006 app-shell 自有导航状态边界之上，调整 / 重构 `shared/ui/adaptive` 的形态与输入策略、导航 shell 的响应式呈现，以及核心页面的 layout policy。换言之，本阶段优先重构“同一套导航在不同窗口、输入和形态下如何呈现”，而不是把 adaptive UI 重构解释为新增 route、改顶层目的地、替换导航状态模型或引入新的导航库。

如果后续为了 adaptive 体验确需改变导航契约，必须先更新 `docs/architecture/01-navigation-map.md`，并按影响范围判断是否需要 ADR；在文档完成前，不把该类变更混入普通 UI 重构任务。

<!-- v1.234: 顶层 tab fade 与全色板动画错峰（中变更，见 ADR-0031 v1.12 / ADR-0033 v1.6）：旧“顶层过渡期立即使用目标页 seed 启动主题动画”规则已废弃 / Superseded。合并 dev 时因 v1.228-v1.233 已占用而顺延编号，不改变功能语义。 -->
顶层标签切换当前由 app-shell 显式持有的同一个 `Transition<NavTab?>` 同时驱动 300ms `AnimatedContent` fade 与场景主题目标门控：transition running 时保持切换开始前已提交主题目标，不让 480ms 全 `ColorScheme` 逐帧动画同时作用于来源页/目标页两棵 live 页面树；只有 transition 真正 idle、来源页退出后，才把当时最新的 scene target 提交给现有 `animateColorSchemeAsState`。运行期中间目标不排队、不补播。该门控仅作用于平级顶层 tab fade；同一 tab 内媒体库推荐图/详情封面 seed 变化、NavDisplay 栈内 push/pop、sceneSeed 加载态与取色失败保留规则均不变。保留 300ms/480ms 视觉节奏、毛玻璃、动态主题和全部设置，不使用 delay、超时、轮询或静默回退。

<!-- v1.247: 缓存并发、媒体聚合根与生命周期全面优化大变更，见 change proposal 与 ADR-0060；第一子任务并发协调已完成。 -->
Stage 8 缓存优化按三个有序子任务执行：① MISS/SWR/ForceRefresh 统一按 `serverId + userId + kind + cacheKey` 协调，单次 SessionSnapshot 贯穿请求与写入，generation/session guard 决定唯一提交权；② 将共享 `CachedMediaItem` 的整行覆盖重构为媒体聚合根、媒体子资源和独立用户状态；③ 治理 endpoint family/version、user/server/global 生命周期、刷新事件隔离和结构化可观测性。前三项的代码实现、自动化测试与 Windows 构建门均已完成；`MutableSharedFlow(DROP_OLDEST)` 的精确 dropped-count 受现有 API 限制，已明确不伪造，若未来需要需另立可观测队列设计。页面性能真实基线不属于本缓存优化实施范围。详见 `docs/stages/changes/stage-8-cache-entity-concurrency-redesign.md`。

<!-- v1.248: 媒体聚合根首个切片校准：撤回未经验证的来源 rank，保留稀疏响应非破坏性合并；完整来源 ownership 另行设计。 -->

<!-- v1.249: 缓存生命周期首个切片：新增 user-scope 清理与刷新事件 user identity；endpoint family/version 退休与观测仍在后续子任务。 -->

<!-- v1.250: 媒体用户状态拆分：新增 CachedMediaUserState，资料与用户状态分离；完整媒体子资源 ownership 仍在后续。 -->

<!-- v1.251: CachedGenre 绑定精确 cache_key，纳入版本退休，修复旧题材快照绕过 metadata 的问题。 -->

<!-- v1.252: 缓存协调结构化观测：记录 identity 摘要、intent、generation、producer/join/supersede 与提交拒绝；不伪造 SharedFlow overflow 计数。 -->
<!-- v1.253: 独立用户状态收藏未知态：非权威资料来源不再把默认 false 固化为用户真值；兼容迁移旧 NOT NULL 表。 -->
<!-- v1.254: 普通媒体资料字段空值非破坏性合并：Latest/Browse/Favorites 交错写入不清空已有 canonical 值；非空新值仍可更新。 -->
<!-- v1.255: 图片实体 ownership 第一阶段：CachedMediaImage 以 owner_kind + owner_id 隔离 Media/Library/Genre 命名空间；旧裸 ID 表定向失效。 -->
<!-- v1.256: 图片 query contribution ownership：按 source_key 保存完整集合，query 读取精确贡献，来源级替换/退休不删除其他快照。 -->
<!-- v1.257: WatchHistory 稀疏响应不建立/删除图片 contribution，仅更新观看态并保留既有图片集合。 -->
<!-- v1.258: 单服务器缓存刷新事件按 Server→User 身份快照精确过滤；旧 null 事件保持兼容，聚合 user map 另行推进。 -->
<!-- v1.259: 聚合收藏/历史接入每服务器 UserId 快照，非空用户事件精确过滤；旧 null 事件保持兼容。 -->
<!-- v1.260: 播放轨道文件 ownership 与并发提交：mediaSourceId 作为 source_key，完整 source set 原子替换；同媒体 PlaybackInfo single-flight + session guard；旧三元表定向失效。见 ADR-0057 v1.1 / ADR-0061。 -->
<!-- v1.261: 播放轨道同 source_key 变体归并显式优先 direct，并校验 schema 全部生成列；见 ADR-0057 v1.2。 -->
<!-- v1.262: CachedMediaItem.type 与所有 CachedMediaImage.kind 损坏时完整快照 Corrupt，禁止默认 Unknown/Primary 或返回部分图片。见 ADR-0061。 -->
<!-- v1.263: 普通媒体资料按 source_key 保存 contribution，canonical root 逐字段投影；来源退休可回退，旧共享根定向失效，跨端点 INSERT OR REPLACE 移除。见 ADR-0061。 -->
<!-- v1.264: 缓存生命周期与观测收口：browse family 退休、commit GC、family_key 迁移测试；retirement/reference GC/session rejection 结构化日志。SharedFlow 精确 dropped-count 不伪造。 -->
<!-- v1.265: 修复 WatchHistory 图片缓存往返与横版图片选型：非空 WatchHistory 图片按条目保存自身 source contribution，空响应保留既有贡献；Movie 优先 Backdrop/Thumbnail，Episode 保持本集 Primary 优先，避免电影海报误裁切或剧集误用整部背景。见 ADR-0061 修订记录。 -->
<!-- v1.266: 媒体库首次进入结构化并发加载实施：watchHistory/libraries 与逐库 browse 并发，保持原子提交、顺序与 generation 所有权；原无隐藏分类 attribution 快速路径因破坏同次加载后的本地隐藏过滤而废弃。 -->
<!-- v1.267: 修复结构化并发暴露的共享 SQLDelight/JDBC driver 事务重叠：CachingMediaRepository 写临界区互斥，网络 fan-out 保持并发。见 fix report。 -->
<!-- v1.268: 媒体库部分刷新失败不再丢弃本地已有内容：LibrarySection 增 status 正交轴，失败分区保留上一轮 items；顶部错误文本行改为胶囊单处提示；rail 三态（有内容/空/失败无内容）等高，顺带修掉既有空态跳变。ADR-0043 的「刷新失败静默」在本页被取代，见 ADR-0062。 -->
<!-- v1.269: 修正 v1.268 遗留的四个缺陷：Content/Partial 归一到单一 LibraryContent 调用点（消除跨分支子树重建导致的刷新闪烁）；分区重试按钮门控放宽为「只要 Degraded 就出现」；静默缓存重读改为逐库独立替换且不清 errors；全部失败与继续观看重读失败均落到 Partial 使胶囊有提示。见 ADR-0062 v1.1。 -->
<!-- v1.270: 合并质量检查修复局部请求归属：继续观看重读按提交时最新内容态合并，避免覆盖同代静默缓存 rail 更新；内容态已刷新时重复 forceRefresh no-op，见 ADR-0062 v1.2。Emby HttpSend 对 CancellationException 直接重抛、不误记网络失败，见 fix-report `emby-http-redirect-socket-timeout.md`。 -->
<!-- v1.271: 详情页 Season UserData 收藏/观看与剩余未观看数（中变更，见 ADR-0063）：Season.UserData.Played/UnplayedItemCount 为唯一显示真值；Season ID 单次 POST/DELETE 后重读完整详情并保持有效选择；客户端不逐集写入。 -->
<!-- v1.272: 修复详情页集/季角标点击后的焦点粘滞（小变更）：点击事件完成后的下一 Compose 帧把焦点归还所属卡片，后续异步 favorite/watched 状态重组保持该焦点，避免角标持续认领 nested highlight；见 ADR-0047 v1.1 / ADR-0063 v1.3。 -->
详情页 Season 卡片当前使用 Season item 自身 UserData：左上收藏只修改 Season `IsFavorite`；右上观看态只读取 `Played`，点击仅对 Season ID 发送一次 PlayedItems POST/DELETE，由 Emby Server 级联 Episodes。写成功后通过现有完整详情链路重新获取 Seasons/Episodes 并更新 `CachedMediaDetail`，以服务端返回的 Season played、UnplayedItemCount 和 Episode watched 为最终真值；仍存在的当前选季、选集与播放目标保持不跳动。操作期间全部季观看按钮禁用、目标季显示加载；写成功但重读失败保留旧内容并显式报错，后续只重试读取。原总集数圆标废弃，右下圆角矩形仅在未观看且 `UnplayedItemCount > 0` 时显示剩余数；左下评分保持。客户端不得遍历 Episode 写入，也不在本任务预建本地优先同步队列。
集/季卡片角标点击后不保留角标焦点：共享角标控件在点击事件后的下一 Compose 帧请求所属卡片焦点，不等待网络写入完成；favorite/watched 的同步 loading 或异步成功状态重组继续复用父卡片焦点。这样按钮 hover 时仍独占 nested highlight，动作完成后键盘/DPAD 导航锚点回到卡片，用户无需再点击页面其他组件解除角标高亮。

<!-- v1.145: 侧边栏排序态交互增量修订：页面/侧边栏空白单击退出、服务器单击退出并切换、共享抖动相位、拖拽仅放大无阴影、首个/最后一个钉选服务器直接淡入淡出；v1.144 中“普通页面区域单击不退出”的表述已废弃 / Superseded。 -->
<!-- v1.144: 侧边栏服务器策略改为显式钉选与手动排序；v1.142/v1.143 的运行时频率算法、仅已登录过滤和前 6 截断已废弃 / Superseded，见 ADR-0044 v2.0。 -->
<!-- v1.223: List/Grid 同卡片共享边界变形（小变更）：v1.222 的整页 fade-through 已废弃 / Superseded；按稳定 server id 插值卡片位置与尺寸，页面容器不做整体透明度切换。 -->
服务器管理页的 List + Leading、List + Background、Grid + Leading、Grid + Background 四种卡片展示方式在用户通过既有菜单切换单一维度时平滑过渡：List/Grid 使用稳定 server id 匹配同一张卡片，卡片在两个 Lazy 布局的真实起止边界之间位移并变形，内容随动画边界重新测量，页面容器不整体淡入淡出；Leading/Background 继续使用局部图标淡入淡出与左侧图标槽展开/收起。不改变最终固定卡片高度、滚动状态、拖拽排序、菜单、持久化或点击契约。
<!-- v1.222: 已废弃 / Superseded by v1.223。原方案让 List/Grid 使用先淡出后淡入的整页 fade-through；用户指出两种布局内容量完全相同，要求改为同卡片位移与变形。 -->
<!-- v1.179: 跨服质量细分与 Detailed 子顺序编辑（中变更增量，见 ADR-0042 v1.7）：v1.178 的像素总数分辨率、单字段 HDR 识别、单一有损层和不可编辑 criterion 子顺序已废弃 / Superseded。 -->
<!-- v1.180: 类型顺序弹窗拖拽交互修订（小变更）：v1.179 的长按拖动、松手后才切换形态已废弃 / Superseded；改为按下即拖、跨区即时临时列表项/标签互换，列表项可直接拖出恢复标签，详细行标签垂直居中。 -->
<!-- v1.181: 类型顺序弹窗手势统一（小变更）：v1.180 中旧 Reorderable 手柄路径可能绕过跨区更新已废弃 / Superseded；列表项、手柄和标签统一由按下即拖的行级手势按指针 y 实时重排。 -->
<!-- v1.182: 类型顺序弹窗浮动拖拽项（小变更）：v1.181 的拖拽视觉复用固定列表/标签节点已废弃 / Superseded；拖拽项改为独立浮动层，始终按抓取锚点跟随指针并实时切换形态。 -->
<!-- v1.183: 类型顺序弹窗跨区占位与空态间距修订（小变更）：v1.182 的拖出项追加到列表末尾方案已废弃 / Superseded；改为保留原位置透明占位，避免 LazyColumn 回收手势源节点。 -->
<!-- v1.184: 类型顺序弹窗列表边缘自动滚动（小变更）：列表拖拽靠近可滚动视口边缘时由逐帧 scrollBy 驱动滚动，并同步重算插入位置。 -->
<!-- v1.185: 自动滚动插入定位修复（小变更）：v1.184 继续统计离屏行缓存 bounds 的定位方式已废弃 / Superseded；改为 layoutInfo 可见项实时 offset 映射全局 draft 索引。 -->
<!-- v1.186: 拖拽边缘自动滚动速度调优（小变更）：最大每帧步长由 20.dp 降为 4.dp，触发区与插入定位算法不变。 -->
<!-- v1.187: 拖拽插入基准点修复（小变更）：v1.186 直接使用鼠标指针 y 的定位方式已废弃 / Superseded；改为使用浮动列表卡片中心 y。 -->
<!-- v1.189: 拖拽重排帧门控与占位手势隔离（小变更）：v1.188 仅限制单次回调、未限制同一渲染帧内连续回调的方式已废弃 / Superseded；普通指针事件每帧最多提交一次重排，自动滚动仅在该帧没有普通重排时推进，拖拽源行保留测量占位但不再注册拖拽手势。 -->
<!-- v1.190: 拖拽手势承载节点全面重构（小变更）：v1.189 要求透明源行禁用拖拽回调的做法已废弃 / Superseded；改由编辑器根 Box 统一承载按下即拖手势，列表行和标签仅提供 bounds 测量，允许 LazyColumn 回收/重组而不取消活动拖拽。 -->
<!-- v1.191: 类型顺序弹窗拖拽状态机重构（小变更）：v1.183 的列表透明占位、v1.188/v1.189 的相邻槽位推进，以及 v1.190 未完成的根/行双入口实现已废弃 / Superseded；保留唯一根 Box 手势宿主，列表与标签只上报 bounds，拖拽项仅在指针所在区域参与对应布局，插入位置直接取浮动卡片中心相对当前可见行中心的真实槽位。 -->
<!-- v1.192: 类型顺序首项视口锚点修复（小变更）：拖拽预览改变 absolute index 0 的 stable key 时，在状态写入前用 requestScrollToItem(0, currentOffset) 覆盖 LazyColumn 对旧首项 key 的自动位置保持；非首项重排和已滚动视口不强制回顶。 -->
<!-- v1.193: 类型顺序拖拽浮层尺寸修复（小变更）：拖拽浮层不得用裸 Icon 的紧凑布局替代列表卡片；三个操作位复用 Material3 IconButton 的 48.dp 测量槽，拖拽手柄保持 24.dp，形状与行内边距跟随列表卡片。 -->
<!-- v1.194: 类型顺序跨区判定改用弹窗分割线（小变更）：v1.193 仍按排序列表视口判断卡片/标签，现改为分割线以上统一卡片、分割线以下统一标签；排序列表视口仅负责滚动和插入测量。 -->
<!-- v1.195: 类型顺序首项交换显式滚动归位（小变更）：v1.192 的 requestScrollToItem 预请求不足以覆盖状态更新后的 key 维护；首项 key 变化时在写入新顺序后按原 index/offset 调用 scrollToItem，复用媒体库排序的 index 0 修正规则。 -->
<!-- v1.196: 类型顺序按钮排序接入首项锚点状态机（小变更）：按钮上下移动/移除/恢复默认/标签添加不得直接写 draft，统一经 applyDragState，使按钮交换与拖拽交换共享首项视口归位。 -->
<!-- v1.197: 详细模式比较项按钮排序补齐视口锚点（小变更）：外层 criterion 列表按钮此前直接调用状态持有器，未同步本地顺序或覆盖 stable-key remap；现先更新本地顺序，再保持当前 LazyColumn 的 absolute index 与 offset，使新首项填入原槽位、页面视觉位置不移动，持久化继续复用既有回调。 -->
<!-- v1.198: 类型偏好列表按钮首项锚点补齐（小变更）：v1.196 虽统一按钮进入 applyDragState，但锚点函数仍要求 dragActive，导致按钮换位没有 requestScrollToItem/scrollToItem；现所有 draft 顺序变更均可触发首项锚点。 -->
<!-- v1.199: 类型偏好列表按钮换位停用 placement animation（小变更）：对齐媒体库管理弹窗，列表行不再使用 animateItem；按钮与拖拽换位均直接落入目标槽位，移动反馈只由拖拽浮层承担。 -->
<!-- v1.200: 类型顺序卡片让位算法重构（小变更，见 ADR-0042 v1.11）：v1.185 运行中读取 visibleItemsInfo 与后续稳定中心归一化方案已废弃 / Superseded；拖拽开始冻结 absolute 槽位坐标系，运行中只按卡片中心、冻结候选槽与实际自动滚动位移解析目标。 -->
<!-- v1.201: 移除顶部卡片中心越界 50% 自动滚动门槛（小变更，见 ADR-0042 v1.12）：顶部恢复与底部一致的 pointer edge 区渐进触发；卡片中心只用于插入槽位，不参与滚动触发。 -->
<!-- v1.202: 类型顺序列表让位与释放归位动画（小变更，见 ADR-0042 v1.13）：仅真实拖拽期间非活动行启用 animateItem；按钮换位保持即时落槽；释放/取消 overlay 等待最终 bounds 后以 spring 归位。 -->
<!-- v1.203: 类型顺序快速释放让位连续性与拖拽缩放提示（小变更，见 ADR-0042 v1.14）：release 期间保留非目标行 animateItem，避免首项快速换位截断第二项动画；列表卡片/标签浮层移除高阴影，改为按抓取锚点轻微放大并在归位时恢复。 -->
<!-- v1.204: 首项相邻让位改用根层独立视觉轨道（小变更，见 ADR-0042 v1.15）：冻结原第二项 bounds，实际 Lazy 行透明且只负责布局；普通样式 overlay 用可中断 Animatable 在 0/1 槽间连续改向，消除快速来回拖拽闪现。 -->
<!-- v1.205: v1.204 的首项/第二项专用分支已废弃 / Superseded（小变更，见 ADR-0042 v1.16）：统一冻结所有已测量非活动行的 startIndex/bounds，并以相同根层 Animatable 轨道驱动让位，不按任何列表项或索引特殊处理。 -->
<!-- v1.206: v1.205 的“所有已测量行”范围已废弃 / Superseded（小变更，见 ADR-0042 v1.17）：位移轨道只冻结拖拽开始帧 committed 可见行，并统一裁剪到有序列表视口，排除离屏陈旧 bounds、越界显示和跨快照重叠。 -->
<!-- v1.207: 自动滚动与让位动画正交化（小变更，见 ADR-0042 v1.18）：位移 spring 只动画 index 换位，consumed scroll 在 placement 阶段即时应用；已有冻结轨道时，新进入视口行不再启用第二套 Lazy placement 动画。 -->
<!-- v1.208: TypeOrder 单一让位动画权威（小变更，见 ADR-0042 v1.19）：删除全部 Lazy placement 动画与回退；从单个 committed 可见参考槽位推导全列表非活动行轨道，根层 overlay 统一覆盖视口内外及自动滚动场景。 -->
<!-- v1.209: TypeOrder 按钮换位复用唯一 overlay 动画（小变更，见 ADR-0042 v1.20）：上移/下移冻结全 draft 轨道、提交最终顺序并由同一 Animatable 完成换位；v1.199-v1.208 的按钮即时落槽规则已废弃 / Superseded。 -->
<!-- v1.210: 聚合内容逐服务器渐进加载与重试（中变更，见 ADR-0042 v1.21）：v1.137-v1.178 中列表型聚合等待全部服务器、详情判同失败即少卡的实现语义已废弃 / Superseded；改为预建服务器骨架、逐分区提交、既有 RetrySpec 自动退避与耗尽后单服务器手动重试。 -->
<!-- v1.212: 详情跨服 Missing 与统一终态布局（小变更，见 ADR-0042 v1.23）：v1.211 的四组排序与仅 Degraded 底部手动重试呈现已废弃 / Superseded；改为五组排序、三终态统一布局与显式手动重试，并增加帧率。 -->
<!-- v1.211: 详情跨服卡片状态排序与过渡（小变更，见 ADR-0042 v1.22）：v1.210 只把 NotFound 后置、v1.177 使用优选星的呈现已废弃 / Superseded；改为 Match → Loading → Degraded → NotFound 稳定分组、内容 crossfade、跨组 placement animation、中下部检测提示与优选大拇指。 -->
详情页“其他服务器上的同一部”rail 当前按 `Match → Loading → Missing → Degraded → NotFound` 稳定分组；同组内保持参与服务器原始顺序。partition 与 episode evaluation 共同决定展示状态：当前服务器 partition 成功命中时保持 Match，其他服务器 Checking 为 Loading，缺少当前集为 Missing，其他单集不可用/评估失败为 Degraded，成功未匹配为 NotFound。卡片以 server id 为稳定 key，状态跨组时平滑换位，同一服务器五种状态在固定尺寸内淡入淡出；Loading 卡保留上部服务器名，并在下方显示加载圈与本地化提示。Missing/Degraded/NotFound 统一为状态类型图标、同位置提示文本与底部重试图标按钮。匹配卡新增真实帧率行，无值整行省略。自动优选右上角圆标继续使用大拇指，当前服务器勾和纯展示语义不变。
<!-- v1.215: 聚合分区复用页面刷新按钮并压缩标题间距（小变更）：v1.214 新建独立固定槽组件的方案已废弃 / Superseded；三页直接复用 YanamixRefreshButton，按钮内部淡入淡出，标题行不增加额外 item spacing。 -->
<!-- v1.214: 聚合分区前导动作图标与动画槽（小变更；已废弃 / Superseded by v1.215）：v1.213 的“仅 Degraded 显示文字重试、Success 无动作”已废弃；改为 Loading 加载圈、所有终态重试图标共享自建固定尺寸前导槽。 -->
<!-- v1.213: 聚合分区标题状态前置（小变更；已废弃 / Superseded by v1.214）：搜索、收藏、历史的单服务器 Loading 加载圈与 Degraded 文字重试按钮移到服务器名称之前；错误文本保留在标题行下方。 -->
聚合搜索、收藏、历史与详情页“其他服务器上的同一部”当前均以服务器为独立加载单元：页面/rail 在取得服务器清单后立即展示全部分区或卡片，快服务器结果不等待慢服务器。单服务器 `ExternalFailure` 在既有 RetrySpec 预算内保持 Loading 并自动退避重试，确定性错误直接 Degraded；自动预算耗尽后为 Degraded 提供手动重试，详情 Missing 与 NotFound 也允许用户显式触发同一单服务器重试，但仍不自动重试。刷新保留旧 items 并渐进替换。详情判同明确区分匹配、成功未匹配与失败，未匹配卡保留并稳定移至 rail 末尾；匹配卡 Primary 海报异步完成使用既有 pending-visible 图片过渡，同步内存命中不重复动画。该变更不修改聚合范围、自动 RetrySpec 资格/预算、自动优选算法、播放目标、选轨、active server 或导航契约。
聚合搜索、收藏、历史的每个服务器分区标题行直接复用既有 `YanamixRefreshButton`：Loading 使用按钮既有 refreshing 态，Success/Degraded 等所有请求终态显示 Refresh 重试图标；按钮内容在原容器内淡入淡出，服务器名称位置不随状态改变。标题行使用 `Arrangement.Start`，不再叠加额外 item spacing，按钮自身视觉边界到标题只保留 `spacingXS`。重试入口只显示图标，分区调用传入本地化“重试”作为无障碍描述；其他页面刷新按钮仍沿用默认“刷新”。Degraded 错误文本继续位于标题行下方；旧 rail 内容、单服务器回调和状态机不因标题排布改变。
<!-- v1.216: TypeOrder live Lazy 与真实行内让位重构（中变更增量，见 ADR-0042 v1.24）：v1.200-v1.209 的冻结 absolute 槽位、consumed-scroll 位移、根层全列表 displacement/release/button 副本动画已废弃 / Superseded；改为稳定 startOrder、当前真实 Lazy 可见槽位、真实行内 translation 与显式 settle 事务。 -->
<!-- v1.217: TypeOrder 归位目标坐标修复（小变更，见 ADR-0042 v1.25）：release overlay 从 startOrder 物理槽映射 final insertion，并以实时 -viewportStartOffset 转为 root 坐标；不改变 insertion resolver。 -->
<!-- v1.221: 并行分支合并编号校准（小变更）：保留聚合 UX 线 v1.210-v1.215，将 UI quickfix 线顺延为 v1.216-v1.220；ADR-0042 的 TypeOrder 修订同步顺延为 v1.24-v1.25。仅消除版本碰撞并同步 history，不改变 Current Plan 功能语义。 -->
<!-- v1.188: 拖拽插入单槽位步进（小变更）：v1.187 允许一次指针更新跨越多个目标槽位的方式已废弃 / Superseded；普通事件最多跨一项，自动滚动逐帧跨一项。 -->
跨服卡片分辨率统一显示为 `2160p`、`1080p` 等短边逐行值，内部与服务器间 Resolution criterion 直接比较该数字。HDR 分类同时消费 `videoRangeType`/`videoRange` 并覆盖 `dolbyvision` 等别名；固定内部音频等级改为无损、现代有损、核心有损、传统有损、未识别、缺失。Detailed 的 HDR/音频编码行增加编辑按钮和“上半列表 + 下半拖动标签”弹窗，只有空列表或完整排列全部类型时可保存；自定义顺序只影响服务器间对应 criterion，Basic 与内部固定选择不变。已保存顺序在行名称后以自动换行标签展示。
类型顺序弹窗提取为 `feature:settings` 内独立模块；编辑器根 `Box` 是唯一 pointer 生命周期所有者。上方列表只有显式 DragHandle 可直接起拖，下方标签整块直接起拖；行和标签只注册/注销当前 root bounds。越过 Compose touch slop 后根节点接管移动、结束与取消，Lazy 节点回收、形态切换或重组不得终止会话。
拖拽事务使用稳定的 `draft / startOrder / baseOrder / previewOrder`：Dragging 与 Settling 期间真实 Lazy keyed 顺序保持 `startOrder`，preview 只决定让位目标与最终结果。取消恢复 `startOrder`；正常结束等待视觉收敛后只提交一次弹窗 draft；设置持久化仍只由“保存”触发。外部 `initialOrder` 只有值真实变化且当前事务空闲时才同步，交互完成本身不得用旧输入回滚本地草稿。
卡片/标签形态边界继续读取弹窗真实分割线：分割线上方显示列表卡片，分割线及以下显示标签。列表来源留在上方时源行保留真实高度但透明，移到下方时折叠为零高；标签进入上方时只在 Lazy 末尾增加固定透明测量占位，用真实列表卡片高度补足新增一行和滚动范围。
插入 resolver 每帧只读取当前 `LazyListState.layoutInfo.visibleItemsInfo`：排除活动项与测量占位，把当前真实行 key 映射到 `baseOrder` index，并用浮动卡片视觉中心越过的真实可见槽位中心得到 insertion。列表来源保留源高度时，后续真实槽位中心不得人为上移；指针位于当前可见范围之外时只推进到可见边界，后续由 edge scroll 暴露新候选继续前进。
非活动行只在自己的真实 Lazy item 内使用 `Animatable<Float>` 与 `graphicsLayer.translationY`，目标为 preview index 与当前布局 index 的槽位差；不得再生成全列表根层副本、scroll displacement 或 Lazy placement fallback。真实 LazyColumn 继续统一负责滚动、裁剪、节点回收和新行进入视口。活动项由根层唯一 overlay 跟手和归位，overlay host 必须使用 `matchParentSize()`，不得以 `fillMaxSize()` 参与父测量并移动整个弹窗。
active overlay 的 release target 必须使用提交后真实卡片的物理槽坐标，而不能把 insertion 使用的 `baseIndex` 直接套到仍保留全高 source 的 `startOrder` layout。活动源可见时从当前 source center 按 `insertionIndex-originIndex` 槽距推导；source 不可见时先把参考 `baseIndex` 映射为当前 physical slot。`LazyListItemInfo.offset` 转 root 坐标必须减去实时 `layoutInfo.viewportStartOffset`，不得以固定 4px 补偿 content padding。该修正只属于归位几何，不反馈 insertion resolver。
交互阶段显式分为 Idle、Dragging、Settling 与 ButtonMoving。Settling 等待当前可见受影响行和活动 overlay 完成后原子提交/回滚，不使用固定延迟；单项列表归位使用当前活动 Lazy 槽位。上移/下移按钮复用同一真实行 translation，完成后经首项 `requestScrollToItem` 与 post-commit `scrollToItem` 提交；添加、移除和恢复默认继续经过统一 draft 入口。
边缘自动滚动保留顶部/底部 48.dp 触发区和 `4.dp`/帧最大增量。每次真实 `scrollBy` 后重新读取 live layout 解析 insertion；离开 edge、跨到标签区、松手、取消或到达边界后停止，不累计自定义 scroll displacement。卡片中心只用于插入，裸 pointer y 只用于 edge delta。
拖拽浮层继续复用真实列表卡片的 shape、padding、48.dp 操作槽与 24.dp 手柄，拾起态只允许轻微 `1.03x` 缩放和基础阴影。首项 stable-key 双阶段视口锚点、完整排列保存门、空顺序表示默认以及现有 i18n 文案保持不变。
<!-- v1.178: 跨服务器两阶段优选与“聚合与优选”设置子页（中变更，见 ADR-0042 v1.6）：v1.159/v1.177 的当前服务器不参评、feature 侧 current quality 投影与固定服务器间比较顺序已废弃 / Superseded。 -->
详情来源比较先在每台服务器内部固定选择代表音轨与最佳 source，再按用户策略进行服务器间排名。内部音轨层级固定为用户持久化选择 → 应用有效默认语言组最佳 → 默认标记组最佳 → 第一条；source 固定按分辨率 → HDR → 帧率 → 视频码率 → 音频编码 → 声道 → 音频码率 → 播放方式，完全相同时保留服务端顺序。当前服务器等待详情已有 source 解析终态后复用全部 source 参评，不重复解析；基础/详细设置仅改变服务器间八项字典序，不影响内部选择，视频编码不参评。Settings 新增栈内“聚合与优选”子页并迁入既有聚合总开关，提供默认开启的自动优选开关、画质/直放/音频基础预设及全部八项详细排序；关闭自动优选仍保留各卡内部最佳版本和三栏信息，已加载候选只本地重排，真实播放状态不变。
<!-- v1.177: 跨服务器海报卡密度与悬停修订（小变更）：v1.176 的完成态“可用/可直放”胶囊、底部自动优选文字容器和只缩放背景的高亮方式已废弃 / Superseded。 -->
跨服务器海报卡移除完成态“可用”“可直放”胶囊和底部自动优选文字容器；当前服务器改用右上角主题色实心圆底勾图标，自动优选服务器改用右上角主题色实心圆底星图标。当前服务器与其他可用服务器均展示分辨率、视频编码、音频三段真实信息；当前服务器从详情页已解析源和用户选轨状态投影，不额外解析。三段图标、分隔线、勾与星均跟随主题。悬停/焦点时整张 `140.dp × 210.dp` 卡片在预留阴影空间内放大并显示背景阴影，rail item 不重排，卡片不裁切或覆盖自身阴影。
<!-- v1.176: 跨服务器海报卡视觉层级修订（小变更）：v1.175 的同字号纯文字纵向堆叠样式已废弃 / Superseded；改为参考图式标题、状态胶囊、三段媒体信息与底部优选强调。其完成态胶囊、优选文字容器和背景单独缩放方式已被 v1.177 废弃 / Superseded。 -->
跨服务器海报卡使用左侧/底部定向渐变替代过重的全卡均匀暗化，在保留文字优先的前提下增加海报辨识度。服务器名、季集号与短强调线组成头部；状态与播放方式使用紧凑胶囊；分辨率、视频编码、音频三类真实媒体信息按图标、类别标签、值和分隔线分段；自动优选使用独立深色强调容器与绿色确认图标。`OnlyAvailable` 场景只显示“自动优选”，不再展示“唯一可用”，但推荐算法和其他推荐原因不变。
<!-- v1.175: 详情页跨服务器同媒体卡片改为文字优先的 Primary 海报背景卡（小变更）：替代既有由内容撑高的普通信息卡呈现，不改变卡片语义与交互边界。 -->
详情页“其他服务器上的同一部”卡片统一使用 `140.dp × 210.dp` 海报尺寸；每张卡只使用该服务器对应 `MediaMatch.item.images` 的 Primary 海报作为背景，缺图或加载失败时保留主题容器底色。文字继续完整承载服务器名、季集号、状态、质量、推荐理由与弱匹配提示，并通过全卡稳定暗化、下半部渐强保证可读性；文字优先于海报露出，不因图片省略质量字段。高亮时只轻微缩放背景图，卡片和文字不位移。当前服务器仍不可点击，其他服务器仍导航到原 `match.ref`，自动优选仍为纯展示，不改变播放目标或选轨状态。
<!-- v1.174: 服务器 List/Grid 卡片标签空间与底部数量行修订（小变更）：v1.163-v1.166 的卡片固定两行标签预览已废弃 / Superseded；标签改由卡片实际可用高度约束。 -->
服务器管理 List 的标签列紧跟信息列并保留小间距；标签列维持既有首选宽度，只有其右侧剩余空间缩至卡片内小间距后才随卡片压缩。List 标签可使用除上下边距外的卡片完整高度，Movie/Series 数量固定在信息列底部。Grid 标签可使用元数据行下方至数量行上方的全部剩余高度。两种模式的服务器标题均使用粗体。
<!-- v1.173: 修复标签换位目标逐帧反转（小变更，见 ADR-0046 v1.10）：v1.172 对根因的判断已废弃 / Superseded；拖拽开始时冻结绝对槽位，后续只按最近槽位索引排序。 -->
标签拖拽开始时冻结当前用户标签的槽位 bounds；指针移动期间按最近的绝对槽位索引重排，同一指针位置在首次换位后的下一帧仍得到同一目标，不再因“最近标签身份”的当前索引反转而往返抖动。拖拽视觉项继续使用独立覆盖层，其他项继续 tween 避让。
<!-- v1.172: 修复被拖拽标签自身抖动（小变更，见 ADR-0046 v1.9；根因判断已被 v1.173 废弃 / Superseded）：拖拽项跳过 animateBounds，只由跟手位移/缩放控制；其他项继续 tween 避让。 -->
拖拽用户标签不参与自身 `animateBounds`，避免槽位动画与指针跟手位移叠加；系统标签、其他用户标签和输入项继续使用稳定 tween 避让。
<!-- v1.171: 修复标签拖拽范围与重排动画抖动（小变更，见 ADR-0046 v1.8）：FlowRow 填充分割线下方剩余弹窗内容区；默认 bounds 弹簧改为稳定 tween，避免连续换位闪现/抖动。 -->
标签编辑 FlowRow 填充标题分割线下方的剩余弹窗内容区，父层拖拽范围覆盖整个该区域；用户标签 bounds 仅用于识别合法起点。其他标签和输入项的避让动画使用稳定的 `BoundsTransform + tween(180ms)`，不因连续换位反复弹簧起振。
<!-- v1.170: 修复标签换位时拖拽手势退出（小变更，见 ADR-0046 v1.7）：v1.169 的子项 pointerInput 承载方式已废弃 / Superseded；改由 FlowRow 父层统一承载长按拖拽。 -->
标签编辑 FlowRow 统一承载用户标签长按拖拽，起点通过当前用户标签 bounds 判定；换位引起子项重新布局时，父层 pointer input 保持不变，拖拽继续跟手，不再在首次换位时退出并回归原位。
<!-- v1.169: 标签卡片顺序与编辑器拖拽体验修订（小变更，见 ADR-0046 v1.6）：早期“卡片用户标签在前”和 v1.168“弹窗复用卡片紧凑尺寸”已废弃 / Superseded；卡片改为系统 → 用户，弹窗独立放大并支持自由跟手拖拽与避让动画。 -->
服务器管理卡片标签顺序统一为系统标签 → 用户标签；编辑标签弹窗首行与标题分割线保留 `spacingL`，三类标签使用独立放大规格。长按用户标签后可在弹窗内容范围内自由跟随指针移动，拖拽态略放大，其他标签与输入项以布局动画避让；系统标签和输入项仍不参与用户排序。
<!-- v1.168: 标签编辑弹窗顺序修订（小变更，见 ADR-0046 v1.5）：v1.163 的“输入首项”和 v1.165 的“系统标签不进入编辑器”已废弃 / Superseded；当前顺序为系统标签 → 用户标签 → 末尾输入项，系统标签只读，用户标签可删除/拖动。 -->
标签编辑弹窗使用单一流式布局：系统标签固定排列在头部，用户标签按持久化顺序排列并支持叉叉删除与长按拖动，标签输入项始终位于整个列表末尾；新标签追加到用户标签末尾并插入输入项之前，系统标签不进入用户标签排序或持久化。已废弃 / Superseded by v1.169：系统、用户和输入标签沿用服务器卡片的紧凑 `labelSmall` 与 8dp/3dp 胶囊规格。
<!-- v1.167: Grid 卡片密度与标签层级（小变更，见 ADR-0046 v1.4）：v1.163-v1.166 的 240dp/176dp Grid 尺寸调整为 220dp/160dp；观看时间紧随用户名并以 | 分隔；标签从元数据下方 6dp 开始、数量仍贴底；系统标签增强填充/边框/字重；List 不变。 -->
服务器管理 Grid 使用 `220.dp` Adaptive 最小列宽与 `160.dp` 等高卡片；用户名和上次观看时间形成连续元数据行，标签云固定从其下方 `6.dp` 开始，系统标签以更高对比填充表达状态，数量行保持最后一行。
<!-- v1.166: Grid 标签垂直节奏修复（小变更，见 ADR-0046 v1.3）：仅 Grid 使用紧凑同高标签测量；不可点击用户标签不再误走 clickable Surface，+N 保持局部点击；List 不变，并保持同云、两行、3dp 契约。 -->
服务器管理 Grid 中用户标签、系统标签与 `+N` 使用一致的紧凑胶囊测量和垂直中心线，避免 Material 最小交互尺寸把不可点击用户标签撑高后与系统标签上下错位；List 视图保持现状。
<!-- v1.165: 服务器卡片标签与版本增量（中变更，见 ADR-0046 v1.2）：标签编辑器最小高度 240dp；Emby/Jellyfin 类型副标题附加持久化后台版本；用户/系统标签合并为同一 3dp 间距两行云并保持描边/填充差异；Contextual Flow 使用 keyed immutable snapshot 修复删除越界。 -->
<!-- v1.164: 桌面标签新增崩溃修复（小变更，见 ADR-0046 v1.1）：v1.163 的普通 FlowRowOverflow 预览实现已废弃 / Superseded；改用 ContextualFlowRowOverflow，使 shownItemCount/totalItemCount 在 composition 阶段已初始化，同时保持两行与准确 +N 产品语义。 -->
<!-- v1.163: 服务器卡片自定义标签与标签云编辑（中变更，见 ADR-0046）：每服务器按序持久化自定义标签；卡片系统状态行上方最多两行描边标签并以 +N 收敛；Grid 保持 176dp、高度不变且最小列宽 180→240dp；卡片选项提供标签云编辑、即时保存与长按拖动；删除编辑服务器表单中的重复钉选项。 -->
服务器管理卡片新增用户自定义标签预览：用户标签与系统状态标签视觉分层，完整数据按用户顺序持久化；卡片只展示两行并用 `+N` 进入完整标签云。标签云首项始终可输入，已有标签可删除和长按拖动排序。Grid 保持 `176.dp` 等高并将 Adaptive 最小列宽调整为 `240.dp`；编辑服务器表单不再承载侧边栏钉选，钉选仍由卡片选项即时保存。
<!-- v1.162: v1.161 实机复验修复（小变更，见 ADR-0042 v1.5）：状态标签改为高对比半透明 Surface 胶囊并与数量行间隔 10dp；最近观看改用合法 `UserDataLastPlayedDate` 字段且不以 `IsPlayed` 排除进行中播放；自定义服务器 Logo 使用 Full 原图解码，避免不同尺寸调用点复用低分辨率 constrained 缓存。 -->
<!-- v1.161: 服务器管理卡片内容行与上次观看天数增量（小变更，见 ADR-0042 v1.4）：名称+类型保持一体标题块；用户名移入与标题留有间距的内容第一行，并可同行显示上次观看天数；“显示用户名/显示上次观看时间”按服务器独立开关；Grid 状态胶囊固定在倒数第二行、Movie/Series 数量固定最后一行。 -->
服务器管理卡片在名称+类型标题块之后留出内容间距；内容第一行按各自独立偏好显示用户名与“距上次观看”的整天数，缺失/失败不伪造日期。Grid 的“聚合/钉住/备选线路”半透明胶囊位于倒数第二行，Movie/Series 数量始终位于最后一行。
<!-- v1.160: 服务器管理 Grid 固定卡片、每服务器用户名隐私偏好与 Emby 媒体计数增量（中变更，见 ADR-0042 v1.3）；v1.159 的当前/登录文字与类型状态标签已废弃 / Superseded。 -->
服务器管理 Grid 当前统一固定尺寸：不展示地址、当前使用或登录文字；类型作为名称下副标题；每服务器可独立勾选显示用户名，且仅在已保存登录会话并成功读取非空用户名时显示用户名与绿色会话圆点。卡片底部展示当前用户可见的 Movie/Series 总数，Emby 使用一次 `/Items/Counts?UserId=`；所有无法取得数字的情况显示“—”，成功零值显示 `0`。固定尺寸所需的单行 ellipsis 仅作用于 Grid 视觉层。钉选控件使用 Checkbox，状态文案为“聚合/钉住”，Leading 图标缩小 25%，Grid 内容边距减半。
<!-- v1.159: 服务器管理网格/卡片与聚合详情来源比较增量（中变更，见 ADR-0042 v1.2）。 -->
服务器管理页的当前有效卡片方案是：List 保持紧凑横向卡片，Grid 使用独立纵向管理卡片；卡片以显式 active server identity 展示「当前使用」，并展示登录会话、参与聚合、侧边栏固定、备选线路数量和本地化服务器类型，`loggedIn` 不得表述为实时在线。聚合详情「其他服务器上的同一部」在既有 series 判同上增加当前选中单集的来源比较：其他服务器卡展示本次连接/媒体解析状态、直放/转码、分辨率、真实 HDR/SDR 字段、视频编码/码率和音频编码/声道；最多一个其他服务器候选按可用性 → delivery → 分辨率 → 码率 → 持久化顺序标记「自动优选」。该标记纯展示，不改变详情播放目标、主播放按钮、媒体源、active server、点击导航或实际播放来源。
<!-- v1.158: v1.157 实现状态澄清：整页 Rail planner/executor、可见 terminal failure 门控、推荐 primary+Logo 门控及自动化门已完成；显式 multi-owner handle/promotion 事件与真实双平台全页证据仍开放。 -->
<!-- v1.157: v1.156“仅单相邻 MediaRow 首屏、Category/WatchHistory 延后”范围已废弃 / Superseded；媒体库改为当前可见优先后的整页逐 Rail 链式预热，见 ADR-0030 v1.8。 -->
媒体库图片预热的当前有效目标是：当前可见图片优先，随后从当前视口向页面末尾逐 Rail 预热当前 UI 实际会渲染的全部图片，到末尾后回绕顶部补齐；推荐轮播从当前项向后再回绕。调度保持页面级 / Rail-local ownership，使用 scoped identity 与 Coil 既有内存/磁盘/网络引擎，不新增跨页面全局 scheduler、固定并发数、图片条数上限或位图强持有缓存。成功目标至少进入 Coil disk cache；正常 LRU 淘汰后允许磁盘重解码但不得重复网络下载。手动刷新保留未变化成功 identity，新增/变化项入队，并重新开放既有 speculative failure 的后台机会。
<!-- v1.156: MediaRow tracer 采用 Rail-local PrefetchPlan、显式可取消 preload handle 与方向感知的单相邻 Rail 首屏准备；Category/WatchHistory 暂留兼容路径，见 ADR-0030 v1.7。 -->
<!-- v1.155: 修复 pending 推荐页在 settle 时从相邻页 positional 调用点切到当前页调用点而 remount、重绘占位的问题；三页统一为同一 keyed sibling 集合。 -->
<!-- v1.154: 推荐启动预加载拆为全部磁盘 cache-only 并行预热与 miss 项顺序网络加载；v1.153 的 PendingWhenVisible 动画判定保留，但统一串行预加载调度已废弃 / Superseded，见 ADR-0030 v1.5。 -->
<!-- v1.153: ADR-0030 v1.3 NetworkOnly 已废弃 / Superseded；推荐轮播改按可见时是否进入异步 pending 分支判定动画，预加载已完成则无缝直显，见 ADR-0030 v1.4。 -->
<!-- v1.152: 推荐轮播图片维持页面打开后的顺序后台持久化，并按 Coil DataSource 仅对 NETWORK 完成播放 300ms 过渡；MEMORY/DISK/local 直接显示，见 ADR-0030 v1.3。 v1.153 根据用户最终澄清将 v1.152 的 NetworkOnly 结论标记为已废弃 / Superseded：推荐页可见时若已同步命中内存则无缝直显；若仍进入异步 loading，则后续无论 NETWORK/DISK/MEMORY/local success 都播放既有过渡，见 ADR-0030 v1.4。 -->
<!-- v1.151: v1.150 推荐轮播“视觉回归已修复”结论已废弃 / Superseded：dev 无黑闪，分支新增异步图片身份解析让热缓存 remount 首帧进入空 resolution；当前修订恢复 scoped identity 的同步热解析命中。 -->
<!-- v1.150: 真实运行视觉回归修复：推荐轮播 settle 原子提交 index/offset，图标可见缓存事务串行化，分别消除翻页结束闪帧与并发 metadata 丢失更新导致的图标反复跳变。 -->
<!-- v1.149: S-08 数据库增长假设已由红灯测试证实并修复：snapshot replacement 结束时执行 scope-local reference-safe orphan cleanup；不增加定期 sweeper、时间阈值或条数上限。 -->
<!-- v1.148: SQLDelight migration verification 环境问题已解决：向 Gradle process-isolation worker 工作目录提供与插件相同 sqlite-jdbc JAR 内的 native DLL，正式 aggregate task 完成 schema comparison；v1.147 中 migration“不可用”状态已废弃 / Superseded，真实运行矩阵仍未执行。 -->
<!-- v1.147: 缓存与图片加载审计实现及自动化验证完成；真实 Android/Desktop 运行矩阵、H-01–H-04 与 SQLDelight isolated-worker migration task 保持“不可用/未通过”记录，见 ADR-0045 与 fix report。 -->
<!-- v1.146: 缓存与图片加载身份、快照与生命周期中变更，见 ADR-0045。 -->
Stage 8 当前有效的缓存与图片加载边界是：在不改变 12 小时 TTL、默认 stale-while-revalidate、logout cache retention、ADR-0030 图片动画/retry/preload 或导航契约的前提下，审计并修复共享 SQLDelight/Coil 链路的 server/user/query/request identity、空结果与损坏快照、快照替换、迁移、清理和错误所有权。鉴权数据使用 `CacheScope(serverId, userId)`；受保护图片的 memory/disk/failure key 由同一 request identity 派生；删除服务器只清理其 cache ownership，不影响账号、Token、设置或图标配置。该中变更不新增 route、全局 preload scheduler、任意 timeout/上限/静默 fallback；`0.dp` preload、constrained 尺寸复用、hero `Size.ORIGINAL`、capacity 与 loader dispose 仅在 Android/Desktop 证据成立后调整，详见 ADR-0045 与任务 `.trellis/tasks/07-11-cache-image-loading-audit/`。 v1.147 已完成实现与 affected-scope 自动化测试/Android、Desktop 编译；真实运行矩阵与 H-01–H-04 仍未执行；SQLDelight migration Gradle task 的 worker native loading 已在 v1.148 通过同版本 DLL fallback 解决，正式 aggregate task 已完成 schema comparison 并通过。 v1.149 的 S-08 增长测试已证明不重叠 query 结果会形成永久 orphan；当前 snapshot transaction 会按 server/user scope 删除无任何 query/library/genre 引用的媒体实体与图片，跨 query shared row 保留。 v1.150 修复两项真实运行视觉回归：推荐轮播动画结束时把新页索引与零位移作为同一 Compose mutable snapshot 提交，避免新索引短暂继承旧整页位移；图标包自动可见缓存通过仓储实例级互斥串行化 metadata read-modify-write，避免并发批次用旧快照覆盖彼此已缓存路径。 用户在 Android/Desktop 复验确认推荐页仍会在 settle 后让同一图片黑闪；v1.151 将 v1.150 的“推荐视觉回归已修复”结论标记为已废弃 / Superseded（原子状态修复本身保留），并依据 dev 差分把根因定位到分支新增的异步 scoped identity 解析阻断热缓存首帧。 v1.152 进一步按用户确认的资源语义修订推荐动画：页面打开后继续顺序预加载并持久化推荐主视觉/Logo；只有真实 NETWORK 结果完成时过渡，MEMORY/DISK/local 命中直显，见 ADR-0030 v1.3。

侧边栏服务器的当前有效策略是：成员与顺序只由每台服务器编辑设置中的“钉在侧边栏”开关和用户手动拖拽决定；钉选、登录状态、当前服务器身份相互独立。侧边栏展示全部已钉服务器并内部滚动，未登录服务器保留原位置并提供明确状态与重新登录入口；取消当前服务器钉选只移除侧边栏条目，不改变当前服务器、页面、导航栈或播放器。长按服务器条目可直接拖拽，未移动松手进入显示快速移除叉并以轻微抖动提示的排序态；排序态中点击页面内空白区域或侧边栏空白区域退出排序态，点击任意侧边栏服务器也退出排序态并继续切换服务器；导航、展开／收起、重试、返回等显式操作仍退出排序态，Esc／系统返回只消费为退出排序态。所有未拖拽服务器共享同一抖动动画进度，拖拽服务器仅轻微放大且不显示阴影；无钉服务器区出现首个服务器或最后一个服务器移除时，分割线和服务器区直接淡入淡出。旧 `usageCount` / `lastUsedAt` 仅在首次新版迁移时用于还原旧算法当时可见的最多 6 台，迁移后清理且不再维护；该 6 台是一次性兼容范围，不是新运行时上限。读取、排序或取消钉选失败必须显式展示并回滚／保留最近成功数据，禁止回退旧算法。该变更不新增 route、顶层目的地、导航参数或模块边界，详见 ADR-0044 v2.0。

<!-- v1.76: 媒体库横排图片加载按当前窗口可见顺序触发。 -->
<!-- v1.227: 推荐区双滚动层级（小变更）：背景图单独层，纵向视差 50%（RecommendationVerticalParallaxFactor）；信息区+指示器+下方 rails 同 LazyColumn 正常滚动。详见 history v1.227。 -->
<!-- v1.226: 媒体库顶停推荐区加高（小变更）：fill=viewport−reserve；触底 absoluteMin=minWindow−reserve+headroom，自 minWindow+headroom 起粘住推荐，桌面最小 480 必触底。详见 history v1.226。 -->
<!-- v1.224: 推荐区 Hero 两段速翻页 + 背景优先预加载全量重构（小变更）：把 RecommendationPager 的翻页动画与离屏预热重写为「舞台/角色」纯函数状态机——过渡时叠放离场+入场两层背景各做单侧视差平移（图片慢，smoothstep），入场页由 reveal(p)=1-(1-p)^2.2 的裁剪边界快速扫过（遮罩快，恒 reveal≥imageShift），左下 Logo/信息行/简介三层跟随揭示边界错峰滑入、旧层反向滑出；离屏页按 [当前bg,当前logo,下页bg,下页logo,其余bg…,其余logo…] 背景优先队列经 CacheOnlyProbe→Standard 预热，受并发窗口 RecommendationPreloadConcurrency=3 约束。保留 v1.74 拖拽跟手、v1.94 当前页优先预加载、v1.150/v1.155 settle 原子提交与同 keyed sibling、ADR-0031 §4.3 主导页取色、ADR-0035 过滤重定位、ADR-0036 数据源等既有外部契约不变；不新增 route、顶层目的地、用户可见文案（信息行经 AppDisplayLanguage 分支）。详见 history v1.224 与 fix report `docs/fix-reports/stage-8-library-recommendation-hero-refactor.md`。 -->
<!-- v1.94: 媒体库顶部推荐页图片加载当前页优先，当前页主视觉图完成后按顺序预加载后续推荐页。 -->
<!-- v1.77: 搜索页新增范围选项、结果筛选/排序/展示样式和人物结果，见 ADR-0028。 -->
<!-- v1.78: 搜索页移除独立搜索按钮，输入框完成提交时触发搜索。 -->
<!-- v1.79: 搜索页背景图横版卡片和横幅卡片改为网格，并为剧集卡片显示总集数。 -->
<!-- v1.80: 搜索页媒体卡片、背景横版卡片和横幅卡片的主副标题移到卡片下方居中显示。 -->
<!-- v1.81: 搜索页空输入时展示服务器搜索建议文本气泡网格，见 ADR-0028 修订。 -->
<!-- v1.82: 修复 Emby 搜索建议原始数组响应导致搜索页进入失败。 -->
<!-- v1.83: 空 SearchHints 时改用服务器最近媒体标题作为未输入状态建议。 -->
<!-- v1.84: 空 SearchHints 的 Latest 回退显式请求 100 条预取批量，搜索建议改用懒网格按视口组合。 -->
<!-- v1.85: 搜索建议气泡改为紧凑流式布局，宽度随单行文本内容变化，气泡之间不留网格列空隙。 -->
<!-- v1.86: 搜索范围电影/剧集/演员改为靠左排列的高亮状态按钮，不使用勾选框或一行均分宽度。 -->
<!-- v1.87: 搜索建议气泡云每行居中排列，并用 spacingS 稍微拉开 x/y 间距。 -->
<!-- v1.88: 搜索筛选项改为服务器级读取，年份/标签/类型/分级点击后进入二级多选窗口并在行下方展示已选标签。 -->
<!-- v1.89: 修正搜索筛选项容器、年份年代筛选和 Emby 筛选项分页/映射。 -->
<!-- v1.90: 搜索筛选“类型”改为服务器全库 Genre，废弃 `/ItemTypes` 作为筛选类型来源。 -->
<!-- v1.93: 媒体库分类内容行和搜索结果按 PremiereDate 补开始年份，搜索结果显示年份跨度，Latest/Resume 不为该规则请求日期字段。 -->
<!-- v1.92: Series 缺少 EndDate 时显示至今，见 ADR-0029 修订。 -->
<!-- v1.91: 媒体库分类内容行媒体卡片副标题改为类型与年份范围，见 ADR-0029。 -->
媒体库 `Library` 页面在 Stage 8 追加媒体卡片副标题规则：除推荐轮播、媒体库分类卡片、继续观看卡片之外，媒体库分类内容行内列出的媒体卡片副标题统一显示为 `类型 · 年份`；跨年份内容在有开始年份与结束年份且二者不同时显示为 `类型 · 开始年份-结束年份`；Series 有开始年份但缺少结束年份时显示为 `类型 · 开始年份-至今`。类型名称和 `至今` 继续通过 `AppLanguageSettings.lockedDisplayLanguage` 对应的 `AppDisplayLanguage` 分支提供。Emby 数据源从 `BaseItemDto.ProductionYear ?: BaseItemDto.PremiereDate.year` 与 `BaseItemDto.EndDate.year` 映射开始/结束年份，列表缓存同步保存结束年份；Browse / Items 请求为该规则请求 `PremiereDate,EndDate`，推荐轮播 Latest 与继续观看 Resume 不为该规则请求年份或日期字段。该变更不新增 route、不改变顶层目的地、不改变媒体点击导航契约，不影响推荐轮播、媒体库分类卡片或继续观看卡片的展示；中变更记录见 ADR-0029。
搜索页在 Stage 8 追加搜索体验增强：搜索范围提供电影、剧集、演员三项，默认电影和剧集开启、演员关闭，至少保留一个范围开启；范围选项使用靠左排列的状态按钮，选中时高亮、未选中时不高亮，不使用勾选框，也不按三等分占满一整行。电影 / 剧集通过既有 Emby Items 搜索，演员通过 `/Persons` 返回独立人物结果并进入既有人物详情页。搜索输入区不放置独立搜索按钮，输入框通过键盘 Search / Done 完成提交时触发既有搜索动作。用户未输入搜索词时，搜索结果区域通过服务器搜索建议接口展示只含文本的不等大气泡网格；气泡使用流式布局，宽度只随单行文本内容变化，气泡之间使用 `spacingS` 在 x/y 方向稍微拉开，每行按居中对齐排布，不保留固定网格列空隙。Emby 当前优先使用 `/Search/Hints?SearchTerm=&UserId=...`，响应可为 `SearchHintResult.SearchHints[]` 对象包装或原始 `SearchHint[]` 数组；若该端点成功但返回空建议，则使用 `/Users/{UserId}/Items/Latest?IncludeItemTypes=Movie,Series&Limit=100` 的 Movie / Series 标题作为未输入状态建议文本，点击建议后填入搜索词并复用既有搜索结果请求。搜索结果支持客户端筛选类型、标签、年份、官方分级、收藏状态和播放状态，筛选项内容以服务器为单位读取：已废弃 / Superseded：Emby 使用 `/ItemTypes` 作为筛选“类型”来源。当前有效方案：筛选“类型”表示服务器全库媒体类型/Genre，Emby 使用 `/Genres` 按服务器读取并限定 `IncludeItemTypes=Movie,Series`；标签、年份和官方分级使用 `/Tags`、`/Years`、`/OfficialRatings`，同样携带 `IncludeItemTypes=Movie,Series` 并按 `TotalRecordCount` 分页拉取全部选项；年份只接受四位生产年份，忽略兼容响应中的非年份数值。搜索结果请求携带 `Fields=...,Genres,Tags,PremiereDate,EndDate`，以便客户端按 Genre 与标签过滤并显示年份跨度；媒体结果副标题显示类型、年份信息与官方分级，其中年份信息使用 `ProductionYear ?: PremiereDate.year` 和 `EndDate.year`，Series 缺少结束年份时显示 `开始年份-至今`。播放状态为固定枚举，收藏状态来自搜索结果媒体项 `UserData.IsFavorite`。筛选弹窗中类型、标签、年份、官方分级四行点击后打开二级多选窗口，完成选择后在同一筛选行容器内以文本标签展示已选项；年份二级窗口在年份列表上方按已存在年份归并展示年代选项，例如存在 1967 时展示 `1960s`。搜索结果支持相关性 / 标题 / 年份 / 播放状态排序，并支持列表、媒体库海报卡片、背景横版卡片、横幅长卡片四种展示样式。背景横版卡片和横幅长卡片都使用网格卡片布局，按 adaptive grid 最小单元宽度控制卡片大小和每行列数；媒体卡片、背景横版卡片和横幅长卡片的主副标题均不显示在卡片内，统一显示在卡片下方并居中；剧集搜索结果卡片右上角显示 Emby `ChildCount` 映射得到的总集数。展示样式通过 `SettingsStore` 持久化；搜索范围、筛选和排序不持久化。该变更不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界；中变更记录见 ADR-0028。
<!-- v1.75: 服务器未设置自定义图标时按类型显示应用内置默认图标，并修复图标选择网格重复 key。 -->
<!-- v1.74: 媒体库顶部推荐区域拖拽切换改为实时跟手。 -->
<!-- v1.73: 继续观看 episode 进入同一剧集详情页，并指定目标集用于播放按钮、进度和选轨。 -->
<!-- v1.72: 继续观看卡片改用详情页集横版卡片，剩余时长显示在右下角。 -->
<!-- v1.71: 媒体库分类行下方新增服务器继续观看行，见 ADR-0027。 -->
<!-- v1.70: 优化服务器卡片拖拽重排判定，减少抖动和大偏移需求。 -->
<!-- v1.69: 修复图标管理页同名图标 LazyGrid key 冲突。 -->
<!-- v1.68: 修复服务器卡片拖拽松手归位闪现，改为回归动画。 -->
<!-- v1.67: 增强服务器卡片长按进入拖拽态的提示动画。 -->
<!-- v1.66: 修复列表视图拖拽卡片移出已有卡片覆盖范围后不可见。 -->
<!-- v1.65: 服务器卡片拖拽态增加放大提示，并在拖拽过程中实时预览重排。 -->
<!-- v1.64: 服务器卡片在两种图标展示方式下支持长按拖拽排序，并持久化服务器顺序。 -->
<!-- v1.63: 服务器卡片图标展示方式菜单合并为单项切换，并持久化显示模式，见下文 v1.63 执行留痕。 -->
<!-- v1.62: 背景图标模式改为右下角贴边显示，见下文 v1.62 执行留痕。 -->
<!-- v1.61: 修复服务器选择图标后服务器管理页未刷新，并调整左侧图标垂直居中，见下文 v1.61 执行留痕。 -->
<!-- v1.60: 补充服务器卡片自定义图标展示方式切换，见下文 v1.60 执行留痕。 -->
<!-- v1.59: 调整图标管理卡片和标签条视觉，见下文 v1.59 执行留痕。 -->
<!-- v1.58: 修订图标管理标签页样式与缓存语义，见 ADR-0026 修订和下文 v1.58 执行留痕。 -->
<!-- v1.57: 校准图标管理页面交互与导入修复，见下文 v1.57 执行留痕。 -->
<!-- v1.56: 新增服务器图标管理 push 页面与本地图标包缓存能力，见 ADR-0026。 -->
服务器管理页在 Stage 8 追加图标管理能力：服务器管理页右上角可进入图标管理页管理图标包；服务器卡片选项可进入同一页面的选择模式，为目标服务器设置自定义图标。图标包通过来源 URL 导入/更新；已废弃 / Superseded：导入与更新时缓存包内所有图标到本地。当前有效方案：导入/更新只等待 JSON 元数据完成并立即展示卡片，图标图片按当前窗口可见顺序优先写入本地缓存；服务器保存图标包图标引用与当前本地缓存文件路径。该变更新增 `IconManagementRoute(mode)` push 页面，不改变顶层目的地集合，不接入 Stage 7 下载/离线体系。

<!-- v1.57: 校准图标管理页导入入口、搜索语义与 GitHub 文件页导入。 -->
图标管理页的图标包导入只通过页面右上角选项进入，不在搜索框旁放置独立导入按钮；搜索框只过滤当前选中图标包内的图标名称，不过滤图标包标签条。导入图标包链接支持常见 GitHub 文件页链接归一化为 raw 内容链接，并用仓储测试覆盖导入后落库与本地图标缓存。

<!-- v1.59: 调整图标管理展示视觉。 -->
图标管理页当前视觉要求：图标卡片为小型纵向卡片，图标统一放在正方形区域内渲染；非正方形图标保持原比例等比缩放，不裁剪；图标包标签条使用横向滚动的下划线式标签，选中项以主色文字和底部指示条表达。

<!-- v1.69: 修复图标卡片 key 身份。 -->
图标管理页图标网格的 LazyGrid item key 必须包含图标包身份，不能只使用图标名称；不同图标包允许存在同名图标，图标卡片 key 以图标包 id、图标名和远程图片 URL 组成，避免导入或切换到同名图标时触发 Compose duplicate key 崩溃。该修复只影响 UI 列表 item 身份，不改变图标包导入、缓存、选择、服务器自定义图标持久化格式或导航契约。

<!-- v1.75: 服务器默认图标与图标网格重复项 key。 -->
服务器管理页服务器未设置自定义图标时，按 `ServerType` 显示应用内置默认图标；当前只提供 Emby 默认图标。默认图标不属于导入图标包、不写入图标包缓存，也不填充 `ServerProfile.customIcon`，仅作为服务器卡片 UI 派生展示；用户设置自定义图标后仍优先显示自定义图标。图标管理页图标网格 key 在 v1.69 的 pack id / name / remote URL 基础上，还必须能区分同一图标包中完全重复的图标项；当图标包元数据没有更强唯一身份时，可把当前可见图标列表位置纳入 LazyGrid UI key，但不得改变图标包元数据或服务器自定义图标持久化格式。

<!-- v1.76: 媒体库图片加载顺序。 -->
媒体库页面横向媒体行、继续观看行和媒体库分类行的图片加载按当前窗口可见项顺序触发，行为与图标管理页按 LazyGrid 可见项优先缓存一致：先布局卡片和文字，再根据 `LazyListState.layoutInfo.visibleItemsInfo` 将当前可见卡片加入图片加载队列；窗口宽度变化、横向滚动或可见项集合变化时，新进入可见区域的图片按当前可见顺序继续加入。该变更只调整 `feature:library` 图片请求触发时机，不新增用户可见文本，不改变媒体数据来源、媒体点击导航契约或图片缓存契约。

<!-- v1.94: 媒体库顶部推荐页图片加载顺序。 -->
媒体库顶部推荐区域的图片加载以当前显示页为第一优先级：初始只放开当前推荐页图片请求；当前页主视觉图加载成功后，再按推荐列表顺序逐页放开后续推荐页预加载。拖拽过程中相邻页只有在已被顺序放开后才加载图片，否则先显示既有文字与渐变内容，避免相邻拖拽层抢占当前页图片请求。该变更只调整 `feature:library` 推荐区域图片请求触发时机，不新增用户可见文本，不改变推荐数据来源、媒体点击导航契约或图片缓存契约。

<!-- v1.95: 图片加载与动画策略（统一动画 / 窗口外预加载 / 推荐页专属 / 失败退避）。 -->
Stage 8 统一图片加载体验，作为 v1.76 媒体库图片可见顺序加载与 v1.94 推荐页当前页优先预加载的延续升级，中变更记录见 ADR-0030，grilling 决策树见 `docs/research/image-loading-strategy-grilling.md`。当前有效方案：

- **通用页面策略**：某页面应用生命周期内首次可见性窗口内的图片加载完成时播 crossfade（Coil 原生 crossfade，300ms，集中常量 `ImageTransitionSpec`）；可见窗口内图片加载尝试结束（成功或失败）后预取视口外两侧各最多 3 项（`railPreloadIndexes`，依据「覆盖 2 次滚动步进」），纵向 LazyColumn 同策略预取紧邻视口外的下一个 rail；视口内新可见项需加载时卸载预加载层做优先级抢占，视口内完成后再恢复挂载；`loadImage` 沿用现有「追加不回退」语义（一旦 true 不翻回 false，避免来回滑动时色块↔位图硬切闪烁），视口外合成开销靠 LazyList 回收处理；窗口外预加载用隐形 `AsyncMediaImage` 层（alpha=0，仿 `RecommendationImagePreloadLayers`），复用 `AsyncMediaImage` 全套策略、自身不播动画。
- **推荐页专属策略**：「推荐页」仅指 `RecommendationPager` 轮播组件，`LibraryContent` 中其余 rail 走通用策略；加载顺序为当前页优先 → 当前页主视觉图加载尝试结束后逐页链式预取后续页（`recommendationNextImageLoadIndex`），预加载资源集合 = primary backdrop + logo 不扩展；动画判定复用通用规则（查 Coil 内存缓存）不另起一套；翻页到尚未预加载完成的页 = 立即最高优先级抢占 + 播 crossfade。
- **动画判定（方案 C）**：Coil 内存缓存为唯一位图权威（保留现有 25% 上限，不另建自管位图缓存，撤回 B+ 自管 Map 与动态分档上限）。`AsyncMediaImage` 渲染前每次重组实查 `imageLoader.memoryCache.get(url)`：命中 → `AsyncImagePainter` + `Image(painter)` 直接渲染，绕过 `SubcomposeAsyncImage` 的 loading 子组合、无闪烁、无动画（消除子组合切换这层反复进加载态来源），**命中无视 `loadImage`**（位图已在内存，渲染不发请求无开销，避免纵向快速滚动时 LazyColumn 回收 rail 后重组首帧 `loadImage` 暂为 false 先显占位色块造成的 1 帧闪烁）；未命中（首次或磁盘解码）→ `SubcomposeAsyncImage` + crossfade + 退避重试，此分支才受 `loadImage` 约束（阻止发起新加载）。分支切换不套 `AnimatedContent`，靠未命中分支自身 crossfade 完成淡入后切到命中分支渲染同一张位图、视觉无变化。registry key = 完整 URL（token 经 `X-Emby-Token` header 注入，URL 天然稳定）。
- **失败处理**：失败不伪造成功、不写入「已加载」记录；`AsyncMediaImage` 新增 `onError: () -> Unit = {}`，`onSuccess`/`onError` 都推进预加载链（失败不阻塞）；进程级 `FailedImageRegistry`（`{url: failureCount}`，经 `LocalFailedImageRegistry` CompositionLocal 在 `YanamixApp` 顶层 provide，不设上限）记录失败计数，退避参数集中常量 `ImageRetrySpec`：初始 2s × 2 指数、上限 30s、最多 3 次（依据「覆盖瞬时网络抖动，3 次后判持续性故障停止以免无效占用带宽」），仅在该 URL 可见或处于预加载队列时运行、组件卸载即取消，3 次后标记放弃停止自动重试、组件重新挂载（= 重新可见）时清放弃标记重新尝试，加载成功后移除失败计数条目；错误占位沿用现有 `placeholderLabel`、不新增错误图标、不加手动重试按钮。
- **数据结构改造**：保留 `appendVisibleImageLoadKeys` 现有纯函数与测试，新增 `railPreloadIndexes` / `isRailContentLoaded` 等纯函数各配单元测试；`imageLoadKeys`（允许加载）与 `attemptedKeys`（已尝试结束）分离；推荐轮播 `primaryImageLoadedIndexes` 对齐为「已尝试结束」并接入 `onError`；`AsyncMediaImage` 内聚动画/退避/失败追踪，调用方只传 `url` + `loadImage` + `onSuccess`/`onError`。

该变更不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界、不改变媒体数据来源或导航契约；新增限制类参数（退避 2/4/8/30s、3 次重试、预取 `maxPerSide=3`、动画 300ms）均做成集中常量并注释依据、不暴露为用户设置、不改变正常成功路径。已废弃 / Superseded：方案 B+（自管位图 Map 强引用 + 绕过子组合，与 Coil 内存缓存功能重叠、内存冗余）；`LoadedImageRegistry`（方案 C 后动画判定查 Coil 内存缓存、无实际职能）；动态分档位图上限（随 B+ 撤回，沿用 Coil 25%）。

<!-- v1.60: 补充服务器卡片图标展示方式。 -->
服务器管理页右上角选项提供服务器卡片自定义图标展示方式切换：左侧图标模式直接在服务器卡片左侧显示已配置图标；已废弃 / Superseded：背景图标模式将已配置图标放在卡片左下角。当前有效方案：背景图标模式将已配置图标按低透明度、提亮处理后放在卡片右下角，图标区域贴住卡片右边缘和下边缘并裁切为水印式图形。右上角菜单只显示一个与当前模式相反的切换选项：当前为左侧图标时显示切换为背景图标，当前为背景图标时显示切换为左侧图标；切换后的显示模式通过既有 `SettingsStore` 保存，下一次应用启动继续使用用户上次选择。该切换只影响服务器管理页卡片视觉，不改变服务器自定义图标保存格式、图标包缓存语义或导航契约。

<!-- v1.61: 修复服务器图标选择后的列表刷新与左侧图标对齐。 -->
服务器卡片从图标管理页选择图标成功后，app-shell 必须刷新长期持有的 `ServerManagementStateHolder` 再返回服务器管理页，确保服务器列表读取到刚写入的 `ServerProfile.customIcon`；左侧图标模式下图标按服务器卡片 y 轴居中显示。

<!-- v1.62: 调整背景图标位置。 -->
服务器卡片背景图标模式下，水印图标显示在卡片右下角，图标区域穿过 `YanamixCard` 内容内边距并紧贴卡片右边缘和下边缘，不在边缘处保留空隙。

<!-- v1.64: 补充服务器卡片长按拖拽排序。 -->
服务器管理页服务器卡片在左侧图标模式和背景图标模式下均支持长按拖拽调整顺序；列表布局和网格布局共享同一服务器顺序，拖拽完成后的顺序写回服务器列表持久化存储，下一次应用启动或重新读取服务器列表时继续使用用户调整后的顺序。该交互只改变服务器列表排序，不改变 `ServerProfile` 字段、服务器自定义图标保存格式、图标包缓存语义或导航契约。

<!-- v1.65: 补充拖拽态视觉反馈与实时预览重排。 -->
服务器卡片进入长按拖拽态后应略微放大，作为进入拖拽状态的视觉提示；已废弃 / Superseded：拖拽过程中卡片跨过最近目标卡片中心时，列表 / 网格立即在本地预览新的卡片顺序并让其他卡片实时让位。当前有效方案见 v1.70。拖拽松手后只提交最终顺序并执行一次持久化写入，避免拖动过程中反复写设置存储。该变更只调整服务器管理页拖拽视觉和拖拽中本地预览排序，不改变服务器顺序持久化契约。

<!-- v1.66: 修复列表拖拽可见范围。 -->
列表视图的拖拽承载区域必须填满服务器管理页剩余内容区域，避免服务器数量较少时 `LazyColumn` 只包住已有卡片高度，导致拖拽卡片移动到当前页面空白区域后被列表自身边界裁剪不可见。该修复只调整列表视图容器尺寸，不改变排序提交时机、服务器顺序持久化契约或网格视图行为。

<!-- v1.67: 增强拖拽进入态提示动画。 -->
服务器卡片长按进入拖拽态时的放大提示需要比 v1.65 更明显：进入拖拽态后使用更高的卡片缩放幅度，并通过缩放动画表达已进入拖拽状态；拖拽过程中的实时预览排序、拖拽结束提交一次最终顺序、服务器顺序持久化契约和两种图标展示方式保持不变。

<!-- v1.68: 修复拖拽松手归位闪现。 -->
服务器卡片拖拽松手后不应瞬间清除拖拽位移导致卡片闪现归位，而应从松手位置通过位移动画回到最终卡片槽位；拖拽过程中仍必须即时跟随指针并实时预览重排，拖拽结束仍只提交一次最终顺序，服务器顺序持久化契约和图标展示方式保持不变。

<!-- v1.70: 优化拖拽重排判定。 -->
服务器卡片拖拽开始时记录当前可见卡片槽位快照；拖拽过程中用稳定槽位快照计算拖拽中心最近的目标槽位，并从拖拽开始时的原始服务器顺序重新生成预览顺序。列表模式下只按纵向距离选择最近槽位，网格模式下按二维距离选择最近槽位。这样拖拽越过相邻槽位中点即可触发位移，并避免其他卡片 `animateItem()` 过程中移动的 bounds 反过来导致预览顺序来回抖动。该变更只影响拖拽过程中的本地预览重排，不改变拖拽结束只提交一次最终顺序、不改变 `ServerRepository.reorderServers(serverIds)` 持久化契约、不改变服务器 profile 字段或导航契约。

<!-- v1.71: 媒体库继续观看行。 -->
媒体库页在媒体库分类展示行下方、各媒体库内容行上方新增继续观看行；数据通过 `MediaRepository.watchHistory(MediaQuery)` 从服务器读取，Emby 实现使用 `GET /Users/{UserId}/Items/Resume`。继续观看卡片使用与媒体详情页“集”一致的横版缩略图卡片形态，横图底部显示观看进度条，剩余时长显示在横图右下角。Episode 条目主标题显示剧名，副标题显示 `S01 · E02 集名称`；Movie 条目主标题直接显示电影名。该变更不新增 route、不改变顶层目的地、不改变 `onMediaClick(media.ref)` 路由行为，不接入 Stage 7 离线缓存；中变更记录见 ADR-0027。

<!-- v1.73: 继续观看详情入口目标集。 -->
继续观看 episode 卡片进入与普通剧集媒体卡片相同的 Details 页面：使用 `seriesRef` 作为 `DetailsRoute.mediaRef`，并通过可选 `DetailsRoute.playbackTargetRef` 传入被点击的 episode ref。详情页优先用该目标集决定默认季、播放按钮文案/进度和轨道预览；详情页选轨写入当前播放目标 ref，保证点播放时读取的是该集内容。继续观看 movie 卡片仍直接进入 movie 详情。该变更不新增页面、不改变顶层目的地、不改变 Player 路由语义；中变更记录见 ADR-0027 与 ADR-0023 修订。

<!-- v1.74: 推荐区域拖拽跟手。 -->
媒体库顶部推荐区域拖拽切换必须在拖拽过程中实时移动当前页和相邻页，不再只在松手超过阈值后触发 `AnimatedContent` 切页动画。拖拽跨过整页宽度时当前推荐索引实时推进，并保留余下拖拽位移继续跟随指针；松手后沿用既有 60dp 切页阈值决定吸附到相邻页或回弹到当前页。该变更只调整 `feature:library` 推荐区域 UI 交互，不新增用户可见文本，不改变媒体点击导航契约或数据契约。

完成后应满足：

- 所有可交互 Material3 组件、可点击行为和媒体横排/列表都经过 Yanamix 自有封装层，业务 feature 不再散落裸 `Button`、`Card`、`Surface`、`.clickable {}`、`LazyRow` 等调用点。
- `shared/ui/adaptive` 具备明确的输入模式与形态模型，至少提供 `LocalInputMode` 与 `LocalIsTv` 或等价 CompositionLocal；手机端、桌面端先作为 no-op / 策略输入，不提前实现完整 TV 焦点系统。
- 自适应 UI 重构以现有导航契约为起点：先调整导航呈现、adaptive local、页面 layout policy 和诊断可观测项，不静默改变 route key、route 参数、顶层目的地或 back stack 语义。
- 屏幕层保留按形态切换 layout 的扩展点，尤其 `Library` / `Search` / `Details` 这类浏览页不能只靠 WindowSizeClass 拉宽。
- 顶层导航改为 Material3 响应式导航：紧凑触摸使用底部导航，中大屏/桌面使用左侧侧边栏，侧边栏支持展开完整标签与收起仅图标两态，TV 先保留十英尺布局入口，不在本阶段强行完成遥控器全量体验。
- 播放页、详情页、媒体库、搜索、服务器管理和设置页完成一次一致的视觉、信息密度和交互梳理。
- `docs/stage-follow-ups.md` 中 Stage 8 已登记事项纳入计划：收藏状态通用建模、弱设备播放性能 gating 评估。

本阶段执行时按用户当前要求：暂时忽略阶段 6 中已被标记为忽略/延期的任务；不展开阶段 7 的缓存、离线与下载功能。

## 2. 当前基线

已存在：

- `shared/ui/foundation` 已有 `YanamixTheme`、`YanamixButton`、`YanamixCard`、`MediaPoster`、三态组件等 Material3 基础封装。
- `shared/ui/adaptive` 已有 `WindowSizeClass`、`LayoutProfile`、`InputProfile` 与 `AdaptiveScaffold`，但当前输入模式由 app-shell 固定传入 `InputProfile.Touch`。
- `shared/app-shell` 使用 ADR-0006 的自有导航状态，顶层目的地仍是 `ServerManagement` / `Library` / `Search` / `Settings`，`Details` / `Player` / `Diagnostics` 为 push。
- 代码中仍存在大量 feature 直接 import Material3 组件、直接 `.clickable {}`、直接 `LazyRow` / `LazyColumn` 的情况。
<!-- v1.1: 同步 adaptive UI 文档已补齐后的当前基线。 -->
- `docs/architecture/03-adaptive-ui.md` 已补齐 Stage 8 当前策略：先分竖屏 UI / 横屏 UI，再按 `touch` / `pointer` / `remote` 布局尺寸选择导航与页面布局。

阶段 8 开发前必须先确认这些基线，不得把已有 wrapper 或 ADR 决策当成空白重做。

## 3. 开发边界

### 3.1 本阶段要做

<!-- v1.3: 将“基于现有导航重构 adaptive UI”落到本阶段范围。 -->
- 基于现有导航契约做 adaptive UI 重构：
  - 保留 `ServerManagement` / `Library` / `Search` / `Settings` 顶层目的地、`Details` / `Player` / `Diagnostics` push 语义，以及 `MediaRef` 路由参数边界。
  - 重构 adaptive 策略注入、导航 shell 呈现、页面 layout policy 与诊断展示。
  - 若任何实现任务需要改 route key、route 参数、顶层目的地集合或 ADR-0006 导航状态模型，先暂停该实现并按 Stage Plan 变更流程补文档。
- 完善 `shared/ui/foundation` 的 Material3 设计系统封装：
  - `YanamixButton` / icon button / text button / tonal button。
  - `YanamixCard` / media card / list item / surface container。
  - `YanamixTextField` / dialog / sheet / segmented control / switch row / settings row。
  - `YanamixClickable` 或 `YanamixActionSurface`，统一承载点击、enabled、role、语义和未来 focus 修饰。
  - `YanamixMediaRail` / `YanamixLazyList` / `YanamixGrid` 等列表和横排 wrapper。
- 完善 `shared/ui/adaptive`：
  - 在现有 `InputProfile` 基础上确定 `InputMode` 命名与迁移策略。
  - 增加形态模型，例如 `UiFormFactor.Handheld` / `Tablet` / `Desktop` / `Tv`。
  - 提供 `LocalInputMode`、`LocalUiFormFactor`、`LocalIsTv` 或等价 CompositionLocal。
  - 让 app 入口按平台与窗口注入形态/输入策略，业务屏幕只读 adaptive local。
- 规划并落地 Material3 响应式导航 shell：
  - 紧凑触摸：底部导航。
- 平板/桌面：左侧侧边栏，支持展开完整标签与收起仅图标两态。
  - TV：保留横向浏览与十英尺 layout 入口，不把 TV 当成“手机 + 焦点”。
- 重构核心页面：
  - `Library`：首页化媒体浏览，使用统一 media rail/grid，保留 TV 横向排布局扩展点。
  - `Search`：从空壳/基础搜索升级为可扫描的结果页，保留当前 server / 聚合搜索入口的导航语义。
  - `Details`：重排详情 hero、播放动作、收藏动作、剧集列表和外部 ID 诊断信息。
  - `ServerManagement`：把添加、登录、切换、退出动作纳入统一表单与操作组件。
  - `Settings` / `Diagnostics`：用统一 settings row、section、状态组件表达运行态。
  - `Player` / `video-player-ui`：播放器控制层继续使用 Material3 与 `ui/mediaselect`，控制差异通过输入模式入口预留。
- 纳入 Stage 8 follow-ups：
  - 收藏状态通用建模、展示与写入能力。
  - 弱设备播放性能 gating 评估，优先建模和可观测信息，不在无依据时加入硬编码转码阈值。
- <!-- v1.137 -->落地**服务器聚合模式**（ADR-0042，stage-1 补充 §4 推迟项的本阶段落地）：新增第 6 顶层目的地 `AggregateHistory`（仅聚合开关开启时出现，窄屏降级为二级入口，见 `03-adaptive-ui.md` v1.21）；聚合开关开启后搜索 / 收藏 / 聚合历史按服务器分区、详情页「其他服务器同一部」卡片区判同。两个正交开关（全局 `SettingsRepository.aggregationEnabled` + 每服务器 `ServerProfile.participatesInAggregation`），参与 <2 时回退单服务器 + 显式提示（非静默）。use-case 归 `shared/data`，弱键判同为确定性判等（类型 + 归一化标题 + 年份严格相等/缺失豁免，无魔法阈值，见 ADR-0042 §7 v1.1）。本特性改顶层目的地集合，已走变更提案 `docs/stages/changes/aggregation-mode.md`，导航地图 / 自适应 UI / initial-project-structure / stage-1-supplement §4 已同步。
- 补齐阶段 8 相关文档：
  - 新建或更新 `docs/architecture/03-adaptive-ui.md`。
  - 如果修改路由 key、参数或顶层目的地，同步更新 `docs/architecture/01-navigation-map.md`。
  - 如果设计系统封装层、输入模式、导航职责发生中等以上契约变更，新增 ADR。

### 3.2 本阶段不做

- 不实现 Stage 7 的下载任务、离线详情、离线播放、本地缓存完整体系。
- 不恢复 Stage 6 已延期/忽略的 Linux libmpv runtime sourcing、surface binding 或真实播放验证。
- 不引入 Jellyfin、WebDAV、TMDB 刮削等 datasource 扩展。
- 不把 feature 目录按 phone/tablet/tv/desktop 拆分。
- 不在本阶段完成完整 Android TV DPAD 焦点体验、焦点记忆、focusGroup 边界、遥控器特殊按键或复杂页面的 focus-as-state 兜底。
- 不新增无依据的固定超时、列表上限、文本截断、重试上限或静默回退。

## 4. 总体设计约束

- **全部 UI 基于 Material3。** 业务页面可以使用 `Text`、`Row`、`Column`、`Box` 等 Compose 基础布局，但可交互控件和容器必须通过 Yanamix wrapper 间接使用 Material3。
- **组件过壳。** feature、app-shell、video-player-ui 不直接使用裸 `Button`、`Card`、`Surface`、`IconButton`、`TextButton`、`Switch`、`RadioButton`、`AlertDialog`、`.clickable {}` 承载业务操作；统一走 `shared/ui/foundation` 或更高层 wrapper。
- **列表/横排过壳。** 媒体 rail、设置列表、搜索结果、剧集列表应使用统一 wrapper，让后续焦点、间距、滚动行为和 TV 横向浏览策略可以集中调整。
- **一个逻辑操作等于一个可聚焦单元。** 卡片上的多个独立动作必须有清晰分组；不要让一张媒体卡同时暴露多个互相竞争的 clickable。
- **形态切 layout，而不是只拉宽。** `WindowSizeClass` 可用于桌面/平板尺寸分支，但 TV 需要 `UiFormFactor.Tv` 或 `LocalIsTv` 参与决策。
- **TV 能力分阶段叠加。** 本阶段只建立 wrapper、输入模式和 layout 扩展点；获焦视觉、初始焦点、焦点记忆、DPAD 按键等留给后续 TV 深化阶段。
- **路由契约仍以导航地图为准。** 不新增屏幕或改路由参数时，不修改 `docs/architecture/01-navigation-map.md`；一旦改动，先更新文档再实现。
- **错误显式表达。** 收藏、搜索、详情、播放性能评估等新增能力失败时要暴露真实错误原因，不伪造空数据或默认成功。

## 5. 开发顺序

### 5.1 P0：文档与契约校准

任务：

- 新建 `docs/architecture/03-adaptive-ui.md`，定义 Stage 8 采用的 `WindowSizeClass`、`LayoutProfile`、`InputMode`、`UiFormFactor`、`LocalIsTv` 与 layout policy 规则。
- 做一次 wrapper 命名决策：沿用现有 `Yanamix*` 命名，或迁移到 `App*` 命名。若迁移会影响公共 API，应记录 ADR。
- 扫描当前裸 Material3 与 `.clickable {}` 使用点，形成迁移清单。
- 确认导航是否只改视觉壳，还是要改顶层目的地/路由参数。若改导航契约，先更新 `docs/architecture/01-navigation-map.md` 并记录 ADR。

完成标准：

- adaptive UI 架构文档存在，并被 Stage 8 plan 引用。
- wrapper 命名和导入边界明确。
- Stage 8 的 route 变更范围明确；无静默修改导航契约。

#### 5.1 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.2 | 2026-06-15 |

### 5.2 P1：Material3 foundation wrapper 完整化

任务：

- 在 `shared/ui/foundation` 补齐按钮、图标按钮、卡片、surface、list item、settings row、text field、dialog/sheet、segmented control、selection row 等 wrapper。
- 增加 `YanamixActionSurface` / `YanamixClickable`，集中处理 click、enabled、role、语义描述、未来 focus modifier。
- 增加 `YanamixMediaRail`、`YanamixMediaGrid`、`YanamixList` 这类结构 wrapper，内部仍使用 Compose Lazy 组件。
- 让 wrapper 使用现有 Material3 theme、shape、typography、colorScheme；不在 feature 内散落局部色值和圆角。
- 给 wrapper 增加 focused/pressed/disabled 的参数入口，但本阶段可先不实现 TV 获焦视觉。

完成标准：

- 新增或重构后的业务交互点均通过 foundation wrapper。
- `shared/ui/foundation` 不依赖 feature、data、datasource、playback 或平台实现。
- wrapper 不引入无依据的内容长度截断、条数上限或固定超时。

#### 5.2 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.4 | 2026-06-15 |

### 5.3 P2：adaptive 输入模式与形态模型

任务：

- 将现有 `InputProfile.Touch` 固定注入改为由 app 入口或 app-shell 按平台传入。
- 增加 `InputMode.Touch` / `Pointer` / `Remote` 或对现有 `InputProfile` 做兼容扩展。
- 增加 `UiFormFactor` 与 `LocalIsTv`，避免 TV 只由 expanded width 推断。
- 为 Android mobile、desktop、Android TV 入口定义默认注入策略。
- Diagnostics 展示当前 window size、layout profile、input mode、form factor，便于验证。
<!-- v1.12: 补充 Android 方向切换时保持 Activity / Compose 内容树，只更新 adaptive 布局。 -->
- Android mobile 与 Android TV 入口声明处理方向相关配置变化，使屏幕方向切换不重新创建应用内容、不重新加载数据，只由窗口尺寸变化触发布局更新。

完成标准：

- 手机/桌面现有路径行为不变。
- TV 入口即使暂不做完整焦点，也能在 CompositionLocal 中表达 `Remote` / `Tv`。
- feature 只读取 adaptive local，不直接读取 Android `Context`、desktop window 或 app module 类型。

#### 5.3 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.5 | 2026-06-15 |
| v1.12 | 2026-06-16 |

### 5.4 P3：导航 shell 重构

任务：

- 把当前 `AppNavigationBar` 抽为自有 wrapper，例如 `YanamixNavigationScaffold`。
- 根据 adaptive profile 选择底部导航或左侧侧边栏；横屏左侧栏按输入档位决定默认收起 / 展开状态。
- 顶层目的地继续遵守 `ServerManagement` / `Library` / `Search` / `Settings` tab 语义，除非先完成导航地图更新。
- 为 `Details` / `Player` / `Diagnostics` 提供一致的 back affordance，避免每个 screen 自行拼接返回入口。
<!-- v1.54: 补充 Android 系统返回键接入 app-shell 自有导航返回栈。 -->
- Android mobile 与 Android TV 入口将系统返回键通过可注入槽位交给 app-shell；push 页面优先调用 `AppNavigationState.goBack()` 返回来源，顶层页面保留 Android 默认退出行为。
<!-- v1.55: 修正 Android runtime 不兼容的返回栈弹出实现。 -->
- `AppNavigationState.goBack()` 不得使用会在 Android 字节码中解析为 `java.util.List.removeLast()` 的调用；返回栈弹出使用 Android 兼容的索引删除路径。
<!-- v1.10: 修正 desktop 窗口控制呈现：不保留顶部标题栏占位，导航侧栏与页面内容覆盖完整 y 轴。 -->
- Desktop 入口隐藏系统原生标题栏，并在应用 UI 右上角叠加 Windows 系统图标字体风格的最小化、最大化 / 还原、关闭控制；侧边栏与页面内容从 y=0 开始铺满窗口，实现只落在 `app/desktop` 与 app-shell 的 `windowOverlay` 可选覆盖层槽位，不把 desktop window API 泄漏到 feature。
<!-- v1.11: 补充 desktop 透明拖拽区，不恢复可见标题栏。 -->
- Desktop 入口在顶部叠加透明窗口拖拽区，用于无标题栏窗口移动；拖拽实现只落在 `app/desktop`，不改变 app-shell / feature 的平台边界。
<!-- v1.24: v1.9-v1.11 的 undecorated + Compose 透明拖拽方案已废弃 / Superseded；改为保留系统窗口框架 + JNA 窗口过程接管，见 ADR-0020。 -->
- Desktop 入口改为保留标准（非 undecorated）窗口框架，通过 JNA 自定义窗口过程隐藏标题栏（`WM_NCCALCSIZE` 返回 0）并把拖拽 / 缩放命中交回系统（`WM_NCHITTEST`），从而恢复系统级最小化 / 最大化 / 还原动画、Aero Snap、阴影与原生边缘缩放；窗口控制按钮继续由 `windowOverlay` 自绘并上报 bounds，标题可拖拽区用几何命中、左上角导航控件固定让位。该实现替代 v1.9–v1.11 的 undecorated + 透明拖拽方案，仍只落在 `app/desktop` 与 app-shell `windowOverlay`，不把 desktop window API 泄漏到 feature。见 ADR-0020。
<!-- v1.39: 修正 desktop 窗口 chrome 的 app/shared 边界；v1.24 中“窗口控制按钮视觉仍落在 app/desktop”的表述已废弃 / Superseded。 -->
- Desktop 窗口 chrome 当前边界：`app/desktop` 只保留 Compose Desktop `Window` 创建、Windows JNA / Win32 窗口过程接管、窗口状态回调与命中状态适配；窗口控制按钮视觉、hover、语义、bounds 上报组件放在 `shared/ui/foundation`，desktop window chrome overlay 与 adaptive 让位几何放在 `shared/app-shell`。`app/desktop` 不直接依赖 Compose Material3 / foundation 视觉组件，不保留非必要 UI 代码。见 ADR-0020 v1.39 修订。
<!-- v1.25: 修复 v1.24 JNA 方案运行期窗口拖拽 / 边缘缩放失效、控制按钮悬停反馈、内容与控制组件重合、竖屏侧边栏遮罩。 -->
- Desktop 窗口拖拽与原生边缘缩放修复：v1.24 的窗口过程在子渲染窗口未及时安装命中过程时会被 Compose / Skiko 子窗口独吞鼠标，导致标题拖拽与边缘缩放失效；改为延迟并在父窗口 `WM_WINDOWPOSCHANGED` 中重复安装子窗口命中过程，直到成功一次为止（子窗口可能在窗口首帧后才创建）。
- Desktop 窗口控制按钮最小化 / 最大化（还原）补齐灰色悬停高亮：悬停背景改用 `onSurface` 半透明叠加（跟随浅 / 深色主题），与关闭按钮红色悬停一致提供可见反馈。
- Desktop 内容顶部安全区：为页面内容预留与窗口控制按钮等高的顶部 inset（经 `YanamixApp.windowContentTopPadding` → app-shell → `YanamixNavigationScaffold.contentTopInset` 注入），避免横屏 / 竖屏内容与右上角窗口控制组件重合。
- 竖屏侧边栏展开呈现：展开侧边栏与遮罩停在底部导航栏上方（不延伸到导航栏之后），并为非侧边栏覆盖区域加浅灰色遮罩，明确展开态并保留点击 / 拖动收起；遮罩不显示焦点高亮、ripple 或点击动画。
- 增加导航选择状态、禁用状态和无服务器状态下 Library/Search 的明确空态。
<!-- v1.13: 调整竖屏 Android 导航呈现，不使用标题栏和全屏覆盖抽屉。 -->
- 竖屏 UI 取消顶部标题栏；左上角导航按钮以浮层按钮呈现，展开后显示定宽侧边栏，不使用全屏覆盖式导航页。
<!-- v1.14: 补充竖屏悬浮按钮融合与侧边栏过渡动画。 -->
- 竖屏左上角导航按钮保持悬浮可见，展开时与定宽侧边栏顶部控制融合；竖屏侧边栏出现 / 退出和横屏侧边栏展开 / 收起均使用过渡动画。
<!-- v1.15: 补充竖屏标题避让与横屏侧边栏标签显示时机。 -->
- 竖屏 UI 存在左上角浮层导航 / 返回按钮时，导航 shell 为页面内容预留顶部安全空间，确保任意页面标题不与按钮重合；横屏侧边栏展开时，完整标签在宽度过渡完成后再显示，避免窄宽度下文本竖排换行。
<!-- v1.16: v1.15 的横屏标签延后显示方案已废弃 / Superseded；改为横排裁剪式露出。 -->
- 横屏侧边栏展开时，完整标签从展开开始保持单行横排渲染，由侧边栏当前宽度裁剪，并随着宽度扩大逐步露出完整文本。
<!-- v1.17: 补充横屏收起时横排标签逐步收入与图标稳定。 -->
- 横屏侧边栏收起时，宽度动画期间继续保持单行横排标签并随宽度缩小逐步收入；收起态图标与动画期间图标保持一致的起点对齐，避免图标弹跳。
<!-- v1.18: v1.17 的收起态图标起点对齐方案已废弃 / Superseded；收起态图标改为按钮内居中。 -->
- 横屏侧边栏收起完成后的仅图标按钮中，图标必须位于按钮中心。
<!-- v1.19: 补充横屏侧边栏图标随宽度动画同步移动。 -->
- 横屏侧边栏打开 / 收起过程中，图标应随侧边栏宽度动画在展开态图标位置与收起态按钮中心之间同步移动。
<!-- v1.20: v1.19 中用当前侧边栏宽度作为收起态端点的实现已废弃 / Superseded；改为固定端点插值，避免左右弹跳。 -->
- 横屏侧边栏打开 / 收起过程中，图标位置必须只在固定的收起态按钮中心与固定的展开态图标槽位之间插值：展开时从收起态按钮中心略微左移到展开态位置，收起时从展开态位置略微右移回收起态按钮中心。
<!-- v1.21: 补充侧边栏中段入口布局与竖屏展开关闭交互。 -->
- 侧边栏中段入口不再通过上下弹性留白垂直居中，改为紧跟顶部入口区排列；底部入口仍固定在底部。
- 竖屏 UI 侧边栏展开后，点击非侧边栏覆盖页面区域应收起侧边栏；在展开侧边栏内向左滑动也应收起侧边栏。
<!-- v1.22: 细化竖屏侧边栏拖动关闭与外部点击层反馈。 -->
- 竖屏 UI 展开侧边栏的拖动关闭不得在拖动过程中立即触发；用户长按或拖动停顿时保持展开，松手时按最后一段水平拖动方向决定：最后向左则关闭，最后向右或无水平拖动则保持展开。
- 竖屏 UI 展开侧边栏外部覆盖区域的点击关闭层不显示焦点高亮、ripple 或点击动画。
<!-- v1.23: 补充竖屏侧边栏拖动过程位置跟随。 -->
- 竖屏 UI 展开侧边栏在水平拖动过程中应跟随手指移动；松手后仍按最后一段水平拖动方向决定关闭或保持展开。

完成标准：

- app-shell 中不直接散落裸 `NavigationBar` / `NavigationBarItem`。
- 导航视觉与布局可由 adaptive profile 切换。
- ADR-0006 的自有导航状态边界仍成立，或已有新的 ADR 说明替代方案。

#### 5.4 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.6 | 2026-06-15 |
| v1.7 | 2026-06-15 |
| v1.8 | 2026-06-15 |
| v1.9 | 2026-06-16 |
| v1.10 | 2026-06-16 |
| v1.11 | 2026-06-16 |
| v1.13 | 2026-06-16 |
| v1.14 | 2026-06-16 |
| v1.15 | 2026-06-16 |
| v1.16 | 2026-06-16 |
| v1.17 | 2026-06-16 |
| v1.18 | 2026-06-16 |
| v1.19 | 2026-06-16 |
| v1.20 | 2026-06-16 |
| v1.21 | 2026-06-16 |
| v1.22 | 2026-06-16 |
| v1.23 | 2026-06-16 |
| v1.24 | 2026-06-16 |
| v1.25 | 2026-06-17 |
| v1.26 | 2026-06-17 |
| v1.27 | 2026-06-17 |
| v1.28 | 2026-06-17 |
| v1.29 | 2026-06-17 |
| v1.30 | 2026-06-17 |
| v1.38 | 2026-06-17 |
| v1.39 | 2026-06-18 |
| v1.54 | 2026-06-22 |
| v1.55 | 2026-06-22 |

### 5.5 P4：核心浏览页面 UI 重构

任务：

- `Library`：
  - 媒体 rail / grid 全部走 wrapper。
  - compact 使用纵向 section + 横向 rail；desktop/tablet 使用更高信息密度布局；TV 预留大海报横向排布局。
  - 媒体卡只暴露一个主点击单元，二级动作进入详情或统一 action menu。
- `Search`：
  - 搜索输入、scope 切换、结果列表/网格走 wrapper。
  - 当前 server / 聚合搜索的 UI 入口与导航语义保持清晰，不改变当前激活 server。
- `Details`：
  - 详情 hero、播放按钮、收藏按钮、剧集列表、元数据区重新组织。
  - 收藏功能作为 Stage 8 follow-up 落地时，状态和写入经 data/domain/datasource-api 边界，不在 UI 写 `if (emby)`。
  - 外部 ID 等诊断性信息默认放入低优先级区域，不抢主要观看路径。

完成标准：

- 三个页面在 compact、expanded、desktop profile 下都有可扫描布局。
- TV layout 入口存在，但完整遥控器焦点体验不作为本阶段完成标准。
- Details 收藏动作具备明确 loading/error/success 表达。

#### 5.5 执行留痕

<!-- v1.126: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.97 | 2026-07-01 |
| v1.96 | 2026-07-01 |
| v1.95 | 2026-06-29 |
| v1.90 | 2026-06-26 |
| v1.88 | 2026-06-26 |
| v1.87 | 2026-06-26 |
| v1.86 | 2026-06-26 |
| v1.85 | 2026-06-26 |
| v1.84 | 2026-06-26 |
| v1.83 | 2026-06-26 |
| v1.82 | 2026-06-26 |
| v1.81 | 2026-06-26 |
| v1.80 | 2026-06-26 |
| v1.79 | 2026-06-26 |
| v1.78 | 2026-06-26 |
| v1.77 | 2026-06-26 |
| v1.53 | 2026-06-22 |
| v1.52 | 2026-06-22 |
| v1.51 | 2026-06-22 |
| v1.50 | 2026-06-21 |
| v1.48 | 2026-06-20 |
| v1.47 | 2026-06-20 |
| v1.46 | 2026-06-20 |
| v1.45 | 2026-06-20 |
| v1.41 | 2026-06-19 |
| v1.40 | 2026-06-18 |

### 5.6 P5：管理、设置、诊断和播放器控制 UI 重构

任务：

  - `ServerManagement`：
  - 服务器卡片、登录表单、登录时连接校验、使用/退出动作全部走 wrapper。
  - 登录弹窗使用统一 dialog/text field/button，并在弹窗内直接展示连接/认证失败信息，不再提供独立测试连接按钮。
- `Settings`：
  - 使用统一 settings section、settings row、switch row、selection row。
  - 播放语言设置继续使用现有 data 层偏好，不引入 Stage 7 缓存功能。
<!-- v1.218: 设置主页滚动与入口图标（小变更）：标题、提示与全部设置项进入同一页面级滚动容器；九个主页项目增加各自语义对应的统一前导图标；用户复核后音轨使用 Headphones、弹幕使用 FeaturedVideo，清理缓存移动到诊断信息正上方。 -->
<!-- v1.219: 音轨与弹幕图标统一（小变更）：保留 v1.218 历史；设置与播放器音轨入口改用 MusicNote，弹幕入口统一复用 ui:foundation 的 MingCute danmaku_line。 -->
  - 设置主页从标题到“诊断信息”使用同一纵向滚动容器；外观、应用语言、默认音轨语言、默认字幕语言、交互与界面选项、弹幕、聚合与优选、清理缓存、诊断信息均显示独立的装饰性前导图标，其中音轨使用 `MusicNote`、弹幕使用共享 `MingCuteIcons.DanmakuLine`；保持原文字、摘要、分隔线和点击语义。“清理缓存”固定在“诊断信息”正上方。
- `Diagnostics`：
  - 增加 adaptive/profile 与 backend 信息的可扫描分组。
  - 保持诊断信息显式，不把真实错误伪装成正常无数据。
- `Player` / `video-player-ui`：
  - 控制按钮、进度条、轨道选择入口走 wrapper。
<!-- v1.220: 播放器弹幕按钮实心三态（小变更）：关闭使用 danmaku_off_fill，开启未匹配使用 danmaku_fill，开启已匹配使用 danmaku_on_fill；设置主页继续使用 danmaku_line。 -->
  - 播放器音轨菜单使用 `MusicNote`；弹幕按钮按关闭 / 开启未匹配 / 开启已匹配状态分别使用 `MingCuteIcons.DanmakuOffFill` / `DanmakuFill` / `DanmakuOnFill`，设置主页弹幕入口继续使用 `DanmakuLine`；音量 HUD 继续使用 `VolumeUp`。
  - 按 `InputMode` 预留 touch/pointer/remote 控制层布局入口。
  - 不在本阶段新增 DPAD 特殊按键、焦点记忆或复杂 focus state。
<!-- v1.119: 用户补充播放器区域不覆盖侧边栏。 -->
  - Desktop 播放页当前有效呈现：不做播放器独占整窗；mpv `--wid` child window 只绑定在 app-shell 页面内容区域内，播放器区域不得覆盖横屏侧边栏；播放器控制组件仍通过透明 overlay 叠加在视频上，但 overlay bounds 只跟随播放器页面区域，并继续保留 app-shell 提供的页面返回按钮、窗口控制、窗口拖拽和边缘缩放。
<!-- v1.120: 已废弃 / Superseded。旧方案让 overlay bounds 使用 Compose scene bounds 与 owner client physical size 换算；后续排查确认该方案仍会混用 Compose 渲染根窗口、顶层 owner client 与 AWT child window 的坐标/刷新节奏。 -->
<!-- v1.121: 已废弃 / Superseded by v1.122。该方案以 mpv 实际 AWT child window HWND 为单一几何权威；后续确认 overlay UI 应跟随主应用窗口客户区内的播放器内容 bounds，避免依赖子窗口 HWND rect 的刷新节奏。 -->
<!-- v1.122: 记录 desktop player overlay 改用主窗口客户区坐标定位。 -->
  - Desktop 播放页 overlay 当前有效行为：透明 overlay window 只作为播放器控件叠加层，不能被鼠标单独拖动或触发自身缩放；其位置与尺寸跟随 Compose 页面内容区在主窗口客户区内的 `PlayerContentBounds`。`DesktopPlayerSurfaceContent` 通过 `onGloballyPositioned` 获取播放器内容区相对主窗口的坐标与尺寸，overlay sync 层持有 owner HWND 并用 `ClientToScreen(ownerHwnd, topLeft)` 转换为屏幕坐标后定位 overlay；不再由 `PlayerSurfaceHost` 发布 child window `sourceHwnd`，也不再在 overlay 同步路径中读取 child HWND `GetWindowRect`。`WM_WINDOWPOSCHANGED` 仍作为主窗口移动 / 缩放后的补充同步触发。若从竖屏 UI 点击播放，desktop 入口将窗口宽度提升到横屏 UI 断点，Player 进入时横屏侧边栏初始收起。
<!-- v1.124: 补充 Windows 原生拖拽 resize 期间的 overlay 同步策略。 -->
  - Desktop 播放页 overlay 在 Windows 主窗口原生边缘拖拽 / AltSnap resize 期间的同步策略：`WM_WINDOWPOSCHANGED` 只作为触发信号，几何以 `GetClientRect(ownerHwnd)` 与 `ClientToScreen(ownerHwnd, POINT(...))` 为准。`WM_ENTERSIZEMOVE` 保存该次拖拽开始时 `lastBounds.leftPx/topPx`，拖拽中用该起始偏移与实时 owner client 尺寸计算 overlay bounds；`WM_EXITSIZEMOVE` 先按同一路径做最终同步，再等 Compose relayout 纠正响应式断点变化。已知限制：拖拽过程中跨响应式布局断点时，overlay 按起始偏移定位，`WM_EXITSIZEMOVE` 后 relayout 纠正，可能视觉跳变。最小化期间用 `IsIconic(ownerHwnd)` 跳过几何同步。
<!-- v1.125: 修正 overlay resize flags，移除会抑制透明 overlay 重绘的 SWP_NOREDRAW。 -->
  - Desktop 播放页 overlay 原生定位使用 `SetWindowPos(overlayHwnd, null, x, y, width, height, SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOCOPYBITS)`。不再传 `SWP_NOREDRAW`：实测用户反馈显示，只有 overlay 刚被鼠标唤出并存在动画 / 交互 invalidation 时才偶现跟手，说明抑制 redraw 会让透明 Compose overlay 的 resize relayout 缺少稳定绘制触发。

完成标准：

- app-shell、feature、video-player-ui 的业务交互导入基本收口到 foundation / mediaselect / adaptive wrapper。
- 播放页不直接依赖任何具体 backend，仍只通过 `video-player-api` 与注入的 `MediaPlayerFactory`。

#### 5.6 执行留痕

<!-- v1.126: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

<!-- v1.118-v1.125：合并自 try-mpv-overlay 分支的 desktop 播放器 overlay 执行留痕（原 v1.56-v1.63）。 -->
| Version | Date |
|---|---|
| v1.125 | 2026-06-24 |
| v1.124 | 2026-06-24 |
| v1.122 | 2026-06-23 |
| v1.121 | 2026-06-23 |
| v1.120 | 2026-06-23 |
| v1.119 | 2026-06-23 |
| v1.118 | 2026-06-23 |
| v1.93 | 2026-06-27 |
| v1.92 | 2026-06-27 |
| v1.91 | 2026-06-26 |
| v1.76 | 2026-06-26 |
| v1.75 | 2026-06-26 |
| v1.74 | 2026-06-26 |
| v1.73 | 2026-06-26 |
| v1.72 | 2026-06-26 |
| v1.71 | 2026-06-26 |
| v1.70 | 2026-06-26 |
| v1.69 | 2026-06-26 |
| v1.68 | 2026-06-26 |
| v1.67 | 2026-06-26 |
| v1.66 | 2026-06-26 |
| v1.65 | 2026-06-26 |
| v1.64 | 2026-06-26 |
| v1.63 | 2026-06-26 |
| v1.62 | 2026-06-25 |
| v1.61 | 2026-06-25 |
| v1.60 | 2026-06-25 |
| v1.59 | 2026-06-25 |
| v1.58 | 2026-06-25 |
| v1.57 | 2026-06-25 |
| v1.56 | 2026-06-25 |
| v1.37 | 2026-06-17 |
| v1.36 | 2026-06-17 |
| v1.35 | 2026-06-17 |
| v1.33 | 2026-06-17 |
| v1.32 | 2026-06-17 |
| v1.31 | 2026-06-17 |

### 5.7 P6：Stage 8 follow-ups 落地

任务：

- 收藏状态：
  - 在 domain 中建模通用收藏状态。
  - 在 datasource-api 中增加用户数据写入能力，Emby 实现核对 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`。
  - 在 data 层提供 facade，Details 通过 facade 读写收藏。
  - feature 不出现 `if (emby)`。
- 弱设备播放性能 gating：
  - 先定义评估信息来源，例如平台形态、播放器能力、媒体编码/分辨率/HDR、实际播放错误或诊断事件。
  - 不在无证据时加入固定 HEVC/4K 阈值或强制转码规则。
  - 如需要 gating 策略，先形成 ADR，说明触发条件、目的、影响范围和可调整方式。

完成标准：

- `docs/stage-follow-ups.md` 中 Stage 8 对应事项只有在实现、测试、文档完成后才能标记为完成。
- 收藏失败能向 UI 暴露真实错误。
- 性能 gating 若未进入实现，应保留为设计结论或后续 follow-up，不伪装成已完成。

### 5.8 P-T：主题系统改造

<!-- v1.98: 新增主题系统改造任务段，见 ADR-0031。 -->
本段为 Stage 8 追加的主题系统改造任务，完整分层决策、平台抽象边界、设置持久化方案与新依赖选型见 ADR-0031。当前有效方案：

<!-- v1.235: 毛玻璃页面文本按 WCAG AA 对比度自适应（中变更，见 ADR-0050）。 -->
> **v1.235（2026-08-21）毛玻璃页面文本对比度自适应（中变更，见 ADR-0050）**：媒体库 / 详情页在开启「毛玻璃页面背景」时不自绘页面底色，文本实际压在「模糊背景图 + 用户可调遮罩」的合成背景上，而两页原有的可读性判定只看主题 `background`，故亮色模式遇暗背景图（或反之）会让文本与背景同色。新增 `ui/foundation` 的 `FrostedPageBackground`（导航壳提供的合成上下文）+ `FrostedBackdropSampler`（背景图平均色采样），把判定输入从主题背景改为**真实合成背景**，并按 WCAG 2.1 AA（4.5:1）决定文本是否换到纯黑 / 纯白。毛玻璃关闭时全部消费入口原样返回主题色，行为与改动前一致。不改毛玻璃既有视觉参数（220ms 进出、480ms 换图、默认 48dp / 0.52 / 0.55），不改设置键、不新增用户可见文本、不新增 route 或导航状态。动画量以 `State` 持有并经 `derivedStateOf` 求阶跃结果，避免逐帧 CompositionLocal 更新（与 ADR-0031 v1.12 / ADR-0033 v1.6 的性能结论一致）。侧边栏 / 底部导航栏不在本次范围，见 `docs/stage-follow-ups.md`。
<!-- v1.237: v1.236 的「不并入」表述已部分废弃 / Superseded，见 ADR-0050 v1.2。 -->
> **v1.236（2026-08-21，已部分废弃 / Superseded）**：详情页顶部返回 / 刷新按钮经评估**不并入**上述文本机制。
> **v1.237（2026-08-21）一页只保留一套明暗规则（中变更，见 ADR-0050 §5b / v1.2）**：v1.236 只统一了判定**输入**、未统一判定**规则**——按钮走 `luminance() < 0.5`、页面文本走 WCAG 对比度门控，中间调下会出现「按钮白、分区标题黑」。现新增 `neutralForegroundIsLight` / `isNeutralPageForegroundLight`（与 `readableColorOnBackground` 共用判据的二值版，测试锁定恒等），并**删除** `isPageBackgroundDark()`；顶部按钮滚出 hero 后的分支、明 / 暗 logo 素材变体（含媒体库预热侧）、指示器圆点、文本阴影 halo、错误红成对色统一走该规则。仅 hero 原图上的按钮仍用 `analyzeTopRegion` 局部采样（该处无遮罩无模糊，局部采样严格更准）。
> **v1.238（2026-08-21）前景变色改为缓动（小变更，见 ADR-0050 §4 / v1.3）**：ADR-0050 v1.0 的「文本色阶跃不插值」已废弃 / Superseded。新增 `PageForegroundTransitionMillis = 300`（FastOutSlowIn）并由页面文本与详情页顶部按钮 tint **共用同一常量**；中性黑白前景与深 / 浅成对色直接对结果色缓动，主题色前景只对「校正差量」缓动以免滞后于 480ms 全色板动画；logo 素材变体与媒体库预热侧判据刻意保持阶跃。
> **v1.239（2026-08-21）hero 文本阴影上提共享 + 媒体库推荐文本加大（小变更，见 ADR-0050 v1.4）**：详情页私有 `rememberDetailsOverlayTextShadow` 上提为 `ui/foundation` 的 `pageOverlayTextShadow()`，详情页三处调用点改用共享实现、私有副本删除；媒体库推荐区信息行与简介行 `bodySmall`→`bodyMedium` 并接入同一 halo。简介三行槽位由 48dp 增至 60dp，推荐区高度下限 480dp 下内容列约 318dp 仍有余量，故不加高度守卫。

#### 5.8.1 范围与目标

引入四类主题能力：

1. **基础主题模式切换**：浅色 / 深色 / 自动（跟随系统）。
2. **智能化与个性化色彩**：动态色彩（系统强调色 / Android 壁纸主题色）+ 12 组预设调色板（动态色彩备用方案）。
3. **场景视觉增强**：播放页始终深色（沉浸式）；详情页基于封面取色的动态主题。
4. **硬件与节能优化**：高对比度深色（AMOLED 纯黑）。

#### 5.8.2 现状基线

- `shared/ui/foundation/theme/YanamixTheme.kt:15` 仅硬编码 `DarkColorScheme`，无浅色 / 动态色 / 调色板 / Shape。
- `shared/app-shell/.../App.kt:133` 零参数调用 `YanamixTheme`，主题状态不流入。
- `feature/settings` 的 `SettingsStateHolder.kt:33` 读 `"dark_theme"`，`toggleTheme()`（L48）只改内存、不持久化、无视觉；`SettingsScreen.kt:61-80` 开关副标题为「当前仅支持深色主题」。
- `PlatformServices.kt:12-21` 无系统外观 / 颜色抽象。
- `DetailsScreen.kt:312` `DetailsHeroBackdrop` 用固定 `MaterialTheme.colorScheme.background`，无取色。
- `PlayerRoute.kt` 无主题覆盖。
- `libs.versions.toml` 无 `material-color-utilities` / `androidx-palette`。
- `SettingsStore` 接口只有 suspend read/write，无监听。

#### 5.8.3 架构落点

```
shared/platform/api          + SystemAppearanceProvider（系统深浅 / 强调色抽象）
shared/platform/android      + AndroidSystemAppearanceProvider（UiModeManager + dynamicColorScheme）
shared/platform/desktop      + DesktopSystemAppearanceProvider（Windows 注册表 AccentColor；Linux 不实现）
shared/ui/foundation         + YanamixTheme 薄壳重构（单 ColorScheme 参数）+ resolveColorScheme 纯函数 + ThemeMode / ThemePalette 模型 + Shapes
shared/data                  + SettingsRepository（方案 A：内部 MutableStateFlow 缓存，不改 SettingsStore 契约）
shared/app-shell             + 主题状态组合 + 注入 YanamixTheme
shared/feature/settings      + 外观设置 UI（模式 / 动态色 / 调色板 / AMOLED / 详情页取色开关）
shared/feature/details       + 封面取色动态主题（CoverColorExtractor 接口 + 平台 actual）
shared/feature/player        + 播放页强制深色覆盖（局部 YananixTheme 包裹）
```

#### 5.8.4 关键决策

- **`YanamixTheme` 为薄壳**：只接收一个已解析好的 `ColorScheme`，不内聚优先级链 / light/dark 判定 / AMOLED 派生。所有解析由调用方经 `resolveColorScheme` 纯函数（`ui/foundation`，`(mode, systemInDark, seed, amoled) -> ColorScheme`）完成。理由：原三参数优先级链在场景覆盖调用点冗余，且把 light/dark 判定分散到 app-shell 与 `YanamixTheme` 两处；薄壳让解析逻辑集中为纯函数可单测。
- **`SystemAppearanceProvider` 用 `StateFlow`**：`isSystemInDarkTheme: StateFlow<Boolean>`（系统深浅总有确切值，无「无值」中间态）、`systemAccentColor: StateFlow<Color?>`（`null` 表示读不到）。与 `SettingsRepository` 方案 A 的 `StateFlow` 模型对齐，避免 app-shell 处理「首次值未到」中间态的无依据防御性编程。
- **`SettingsStore` 响应式升级采用方案 A**：`SettingsRepository` 内部 `MutableStateFlow` 缓存值，启动时一次性读取填入，写入时先 `writeString` 持久化再同步更新 flow。不改 `platform/api` 的 `SettingsStore` 接口。依据：当前所有设置写入都走 `feature/settings` 单一入口，不存在绕过 Repository 的场景；若未来引入多进程 / 外部同步再升级为 `observe` Flow 契约（届时补 ADR 修订）。
- **桌面端系统强调色只做 Windows**：读注册表 `HKCU\Software\Microsoft\Windows\DWM\AccentColor`，读不到返回 `null` 回退调色板。Linux 不实现（返回 `null` / 默认浅色）。
- **详情页取色**：commonMain 定义 `CoverColorExtractor` 接口，Android actual 用 `androidx-palette`（androidMain only），Desktop actual 用 material-color-utilities 的 `Quantizer` 自实现。开关 `detailDynamicThemeEnabled` 持久化，开启时提取封面主色作为 `seed` 经 `resolveColorScheme` 生成 `ColorScheme`，通过薄壳 `YanamixTheme(colorScheme=...)` 应用到详情页子树，退出自动恢复全局主题。
- **播放页深色**：`PlayerRoute.kt` 一处局部 `YanamixTheme(colorScheme = darkColorScheme())` 包裹，零新增抽象。
- **旧键迁移**：`dark_theme`（Boolean）废弃，`SettingsRepository` 初始化时迁移为 `theme_mode`；`dark_theme=true`→`dark`，`false`→`light`，首次升级默认 `auto`；迁移后不删除旧键以保留回滚能力。

#### 5.8.5 新增设置键

| key | 取值 | 说明 |
|---|---|---|
| `theme_mode` | `light` / `dark` / `auto` | 主题模式 |
| `dynamic_color_enabled` | `true` / `false` | 动态色彩开关 |
| `selected_palette` | `ThemePalette.name` | 预设调色板 |
| `amoled_black` | `true` / `false` | AMOLED 纯黑开关（仅 Dark 生效） |
| `detail_dynamic_theme_enabled` | `true` / `false` | 详情页封面取色开关 |

key 常量集中在 `SettingsRepository` 管理。所有新增用户可见文本（模式名、调色板名、开关标题 / 副标题、AMOLED 说明、详情页取色开关）经 `AppDisplayLanguage` 分支提供，不硬编码单一语言。

#### 5.8.6 新增依赖

- `material-kolor`（MaterialKolor，commonMain，KMP 友好，material-color-utilities 官方封装，见 ADR-0031 v1.2）：种子色 → tonal 色板 → ColorScheme 生成（P-T2 已经 `dynamicColorScheme` 接入 `resolveColorScheme`）；Desktop 封面取色 `Quantizer` 待 P-T6 评估复用 MaterialKolor 内置量化器或另选。
- `androidx-palette`（`androidMain` only）：Android 封面取色。commonMain / desktopMain 不依赖。

`libs.versions.toml` 与相关模块 `build.gradle.kts` 同步。

#### 5.8.7 实施分期

| 期 | 内容 | 依赖 | 新增依赖 |
|---|---|---|---|
| P-T1 | `ThemeMode` 三模式 + 浅色 ColorScheme + `SystemAppearanceProvider` 深浅检测 + `SettingsRepository` + Settings UI 三选一 + 旧键迁移 | 无 | 无 |
| P-T2 | 预设调色板 12 组 + MaterialKolor 依赖 | P-T1 | `material-kolor`（MaterialKolor，material-color-utilities 的 KMP 封装） |
| P-T3 | 动态色彩（Android `dynamicColorScheme` + Windows 强调色） | P-T2 | 无（复用 material3） |
| P-T4 | AMOLED 纯黑开关 | P-T1 | 无 |
| P-T5 | 播放页强制深色（一处 Composable 包裹） | P-T1 | 无 |
| P-T6 | 详情页封面取色动态主题 + `androidx-palette` 依赖 | P-T3 | `androidx-palette` |
| P-T7 | Shape 系统 + 主题相关文档同步 | 全程 | 无 |

P-T4、P-T5 可与 P-T1 并行。

#### 5.8.8 完成标准

- `PlatformServices` 新增 `systemAppearanceProvider` 字段，Android / Desktop / fake-preview 三套实现就位；`feature` 不直接依赖 `SystemAppearanceProvider`，通过 `app-shell` 组合注入。
- `SettingsRepository` 在 `shared/data` 落地，`feature/settings` 的 `SettingsStateHolder` 改依赖 `SettingsRepository`；旧 `dark_theme` 键迁移逻辑覆盖测试。
- `YanamixTheme` 多参数签名就位，`App.kt`、`PlayerRoute`、`DetailsScreen` 调用点更新。
- 浅色 / 深色 / 自动三模式在 Android 与 Windows desktop 实测可切换且持久化。
- 动态色彩在 Android 12+ 与 Windows desktop 实测可读取系统强调色；不支持时回退调色板。
- 12 组预设调色板在 Settings UI 可选且生效。
- AMOLED 纯黑开关在 Dark 模式下把 `background`/`surface` 改为 `Color.Black`，Light 模式下无效。
- 播放页无论全局模式均强制深色；退出播放页恢复全局主题。
- 详情页封面取色开关开启时按封面主色生成 ColorScheme 并应用到详情页子树；关闭时沿用全局主题；退出详情页恢复全局主题。
- 不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界。
- 本段不引入固定超时、长度截断、条数上限、重试上限、降级或静默回退逻辑；`amoledBlack` 与 `detailDynamicThemeEnabled` 为用户显式开关。

## 6. 验证计划

文档与静态检查：

- `rg "import androidx.compose.material3.(Button|Card|Surface|IconButton|TextButton|Switch|RadioButton|AlertDialog|NavigationBar|NavigationBarItem)" shared\app-shell shared\feature shared\video-player\video-player-ui`
- `rg "\.clickable\s*\{" shared\app-shell shared\feature shared\video-player\video-player-ui`
- `rg "LazyRow|LazyColumn|LazyVerticalGrid|LazyHorizontalGrid" shared\feature shared\video-player\video-player-ui`
- 核对 `docs/architecture/01-navigation-map.md` 与实际路由契约一致。
- 核对 `docs/architecture/03-adaptive-ui.md` 与 `shared/ui/adaptive` 实现一致。

构建与测试使用 Windows 侧 Gradle wrapper：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:ui:foundation:allTests :shared:ui:adaptive:allTests :shared:app-shell:allTests :shared:feature:library:allTests :shared:feature:details:allTests :shared:feature:settings:allTests
```

人工冒烟：

- Android mobile：启动、切换四个顶层目的地、Library -> Details -> Player -> Back。
- Desktop：调整窗口宽度，确认 bottom navigation / rail / side layout 切换稳定。
- Android TV 入口：确认 `InputMode.Remote` / `LocalIsTv` 注入和 TV layout 分支可观测；不把完整遥控器体验作为本阶段验收。

## 7. 完成标准

- Stage 8 相关文档存在且互相一致：本计划、adaptive UI 文档、必要 ADR、必要导航地图更新。
- Material3 可交互组件和 clickable 行为已通过 Yanamix wrapper 收口。
- 核心页面完成 UI 和信息架构重构，compact / tablet / desktop 至少有合理布局；TV 有布局扩展点。
- 业务 feature 不按平台拆目录，不直接依赖平台 API。
- 收藏状态 follow-up 已完成或明确记录未完成原因与后续阶段。
- 弱设备播放性能 gating 已完成评估；若新增任何 gating 限制，必须有 ADR、注释、测试和风险说明。
- 阶段 7 下载/离线功能未被混入本阶段。

## Revision History

<!-- v1.126: 详细 Revision History 已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与修改日期。 -->
详细修订说明见：`docs/stages/stage-8-ui-navigation-history.md`。

| Date | Version |
|---|---|
| 2026-08-29 | v1.272 |
| 2026-08-28 | v1.271 |
| 2026-08-28 | v1.270 |
| 2026-08-28 | v1.269 |
| 2026-08-28 | v1.268 |
| 2026-08-27 | v1.267 |
| 2026-08-27 | v1.266 |
| 2026-08-27 | v1.265 |
| 2026-08-27 | v1.264 |
| 2026-08-27 | v1.263 |
| 2026-08-27 | v1.262 |
| 2026-08-27 | v1.261 |
| 2026-08-27 | v1.260 |
| 2026-08-27 | v1.252 |
| 2026-08-27 | v1.253 |
| 2026-08-27 | v1.254 |
| 2026-08-27 | v1.255 |
| 2026-08-27 | v1.256 |
| 2026-08-27 | v1.257 |
| 2026-08-27 | v1.258 |
| 2026-08-27 | v1.259 |
| 2026-08-27 | v1.251 |
| 2026-08-27 | v1.250 |
| 2026-08-27 | v1.249 |
| 2026-08-27 | v1.248 |
| 2026-08-27 | v1.247 |
| 2026-08-26 | v1.246 |
| 2026-08-26 | v1.245 |
| 2026-08-26 | v1.244 |
| 2026-08-26 | v1.243 |
| 2026-08-25 | v1.242 |
| 2026-08-25 | v1.241 |
| 2026-08-25 | v1.240 |
| 2026-08-21 | v1.239 |
| 2026-08-21 | v1.238 |
| 2026-08-21 | v1.237 |
| 2026-08-21 | v1.236 |
| 2026-08-21 | v1.235 |
| 2026-08-19 | v1.234 |
| 2026-08-19 | v1.233 |
| 2026-08-19 | v1.232 |
| 2026-08-19 | v1.231 |
| 2026-08-19 | v1.230 |
| 2026-08-18 | v1.229 |
| 2026-08-18 | v1.228 |
| 2026-07-22 | v1.227 |
| 2026-07-22 | v1.226 |
| 2026-07-20 | v1.225 |
| 2026-07-19 | v1.224 |
| 2026-07-18 | v1.223 |
| 2026-07-18 | v1.222 |
| 2026-07-18 | v1.221 |
| 2026-07-18 | v1.220 |
| 2026-07-18 | v1.219 |
| 2026-07-18 | v1.218 |
| 2026-07-18 | v1.217 |
| 2026-07-17 | v1.216 |
| 2026-07-17 | v1.215 |
| 2026-07-17 | v1.214 |
| 2026-07-17 | v1.213 |
| 2026-07-17 | v1.212 |
| 2026-07-17 | v1.211 |
| 2026-07-17 | v1.210 |
| 2026-07-16 | v1.209 |
| 2026-07-16 | v1.208 |
| 2026-07-16 | v1.207 |
| 2026-07-16 | v1.206 |
| 2026-07-16 | v1.205 |
| 2026-07-16 | v1.204 |
| 2026-07-16 | v1.203 |
| 2026-07-16 | v1.202 |
| 2026-07-16 | v1.201 |
| 2026-07-16 | v1.200 |
| 2026-07-16 | v1.199 |
| 2026-07-16 | v1.198 |
| 2026-07-16 | v1.197 |
| 2026-07-16 | v1.196 |
| 2026-07-16 | v1.195 |
| 2026-07-16 | v1.194 |
| 2026-07-16 | v1.193 |
| 2026-07-16 | v1.192 |
| 2026-07-15 | v1.191 |
| 2026-07-15 | v1.190 |
| 2026-07-15 | v1.189 |
| 2026-07-15 | v1.188 |
| 2026-07-15 | v1.187 |
| 2026-07-15 | v1.186 |
| 2026-07-15 | v1.185 |
| 2026-07-15 | v1.184 |
| 2026-07-15 | v1.183 |
| 2026-07-15 | v1.182 |
| 2026-07-15 | v1.181 |
| 2026-07-15 | v1.180 |
| 2026-07-15 | v1.179 |
| 2026-07-15 | v1.178 |
| 2026-07-15 | v1.177 |
| 2026-07-14 | v1.176 |
| 2026-07-14 | v1.175 |
| 2026-07-14 | v1.174 |
| 2026-07-14 | v1.173 |
| 2026-07-14 | v1.172 |
| 2026-07-14 | v1.171 |
| 2026-07-14 | v1.170 |
| 2026-07-14 | v1.169 |
| 2026-07-13 | v1.168 |
| 2026-07-13 | v1.167 |
| 2026-07-13 | v1.166 |
| 2026-07-13 | v1.165 |
| 2026-07-13 | v1.164 |
| 2026-07-12 | v1.163 |
| 2026-07-12 | v1.162 |
| 2026-07-12 | v1.161 |
| 2026-07-12 | v1.160 |
| 2026-07-12 | v1.159 |
| 2026-07-12 | v1.158 |
| 2026-07-12 | v1.157 |
| 2026-07-11 | v1.156 |
| 2026-07-11 | v1.155 |
| 2026-07-11 | v1.154 |
| 2026-07-11 | v1.153 |
| 2026-07-11 | v1.152 |
| 2026-07-11 | v1.151 |
| 2026-07-11 | v1.150 |
| 2026-07-11 | v1.149 |
| 2026-07-11 | v1.148 |
| 2026-07-11 | v1.147 |
| 2026-07-11 | v1.146 |
| 2026-07-10 | v1.145 |
| 2026-07-10 | v1.144 |
| 2026-07-10 | v1.143 |
| 2026-07-10 | v1.142 |
| 2026-07-09 | v1.141 |
| 2026-07-09 | v1.140 |
| 2026-07-09 | v1.139 |
| 2026-07-09 | v1.138 |
| 2026-07-09 | v1.137 |
| 2026-07-08 | v1.136 |
| 2026-07-08 | v1.135 |
| 2026-07-08 | v1.134 |
| 2026-07-08 | v1.133 |
| 2026-07-08 | v1.132 |
| 2026-07-08 | v1.131 |
| 2026-07-08 | v1.130 |
| 2026-07-07 | v1.129 |
| 2026-07-07 | v1.128 |
| 2026-07-07 | v1.127 |
| 2026-07-07 | v1.126 |
| 2026-06-24 | v1.125 |
| 2026-06-24 | v1.124 |
| 2026-06-24 | v1.123 |
| 2026-06-23 | v1.122 |
| 2026-06-23 | v1.121 |
| 2026-06-23 | v1.120 |
| 2026-06-23 | v1.119 |
| 2026-06-23 | v1.118 |
| 2026-07-06 | v1.117 |
| 2026-07-06 | v1.116 |
| 2026-07-05 | v1.115 |
| 2026-07-05 | v1.114 |
| 2026-07-05 | v1.113 |
| 2026-07-05 | v1.112 |
| 2026-07-05 | v1.111 |
| 2026-07-03 | v1.106 |
| 2026-07-03 | v1.105 |
| 2026-07-03 | v1.104 |
| 2026-07-03 | v1.103 |
| 2026-07-03 | v1.102 |
| 2026-07-03 | v1.101 |
| 2026-07-02 | v1.100 |
| 2026-07-02 | v1.99 |
| 2026-07-01 | v1.98 |
| 2026-07-01 | v1.97 |
| 2026-07-01 | v1.96 |
| 2026-06-28 | v1.94 |
| 2026-06-27 | v1.93 |
| 2026-06-27 | v1.92 |
| 2026-06-26 | v1.91 |
| 2026-06-26 | v1.90 |
| 2026-06-26 | v1.89 |
| 2026-06-26 | v1.88 |
| 2026-06-26 | v1.87 |
| 2026-06-26 | v1.86 |
| 2026-06-26 | v1.85 |
| 2026-06-26 | v1.84 |
| 2026-06-26 | v1.83 |
| 2026-06-26 | v1.82 |
| 2026-06-26 | v1.81 |
| 2026-06-26 | v1.80 |
| 2026-06-26 | v1.79 |
| 2026-06-26 | v1.78 |
| 2026-06-26 | v1.77 |
| 2026-06-26 | v1.76 |
| 2026-06-26 | v1.75 |
| 2026-06-26 | v1.74 |
| 2026-06-26 | v1.73 |
| 2026-06-26 | v1.72 |
| 2026-06-26 | v1.71 |
| 2026-06-26 | v1.70 |
| 2026-06-26 | v1.69 |
| 2026-06-26 | v1.68 |
| 2026-06-26 | v1.67 |
| 2026-06-26 | v1.66 |
| 2026-06-26 | v1.65 |
| 2026-06-26 | v1.64 |
| 2026-06-26 | v1.63 |
| 2026-06-25 | v1.62 |
| 2026-06-25 | v1.61 |
| 2026-06-25 | v1.60 |
| 2026-06-25 | v1.56 |
| 2026-06-25 | v1.58 |
| 2026-06-25 | v1.57 |
| 2026-06-22 | v1.55 |
| 2026-06-22 | v1.54 |
| 2026-06-22 | v1.53 |
| 2026-06-22 | v1.52 |
| 2026-06-22 | v1.51 |
| 2026-06-20 | v1.48 |
| 2026-06-21 | v1.50 |
| 2026-06-21 | v1.49 |
| 2026-06-20 | v1.47 |
| 2026-06-20 | v1.46 |
| 2026-06-20 | v1.45 |
| 2026-06-20 | v1.44 |
| 2026-06-19 | v1.43 |
| 2026-06-19 | v1.42 |
| 2026-06-19 | v1.41 |
| 2026-06-18 | v1.39 |
| 2026-06-17 | v1.38 |
| 2026-06-17 | v1.37 |
| 2026-06-17 | v1.36 |
| 2026-06-17 | v1.35 |
| 2026-06-17 | v1.34 |
| 2026-06-17 | v1.33 |
| 2026-06-17 | v1.32 |
| 2026-06-17 | v1.31 |
| 2026-06-17 | v1.30 |
| 2026-06-17 | v1.29 |
| 2026-06-17 | v1.28 |
| 2026-06-17 | v1.27 |
| 2026-06-17 | v1.26 |
| 2026-06-17 | v1.25 |
| 2026-06-16 | v1.24 |
| 2026-06-16 | v1.23 |
| 2026-06-16 | v1.22 |
| 2026-06-16 | v1.21 |
| 2026-06-16 | v1.20 |
| 2026-06-16 | v1.19 |
| 2026-06-16 | v1.18 |
| 2026-06-16 | v1.17 |
| 2026-06-16 | v1.16 |
| 2026-06-16 | v1.15 |
| 2026-06-16 | v1.14 |
| 2026-06-16 | v1.13 |
| 2026-06-16 | v1.12 |
| 2026-06-16 | v1.11 |
| 2026-06-16 | v1.10 |
| 2026-06-16 | v1.9 |
| 2026-06-15 | v1.8 |
| 2026-06-15 | v1.7 |
| 2026-06-15 | v1.6 |
| 2026-06-15 | v1.5 |
| 2026-06-15 | v1.4 |
| 2026-06-15 | v1.3 |
| 2026-06-15 | v1.2 |
| 2026-06-14 | v1.1 |
| 2026-06-14 | v1.0 |
| 2026-06-29 | v1.95 |
