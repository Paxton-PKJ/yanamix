# Stage 8 Cross-server Poster Cards

## Background

详情页“其他服务器上的同一部”此前使用由内容撑高的 `264.dp` 普通信息卡，无法把来源媒体作为直观识别线索。用户确认海报只是辅助，服务器、季集号、状态、质量与推荐理由等文字才是优先内容；即使文字占据海报大部分区域，也不能为了露出图片省略信息。

海报卡视觉 v1.175-v1.177 属 Stage 8 小变更。v1.178 在用户确认多版本与可配置优选后扩展为 Stage 8 中变更：新增领域偏好、data 两阶段选择、Details 时序和 Settings 栈内子页，但仍不改变 active server、播放目标或真实选轨。

v1.175 首轮真实运行后，用户指出同字号文本纵向堆叠仍然过于单调，并提供整体层级、三段媒体信息和自动优选强调的参考图。v1.176 在不改变卡片尺寸和语义的前提下继续重构展示层级。

v1.176 复验后，用户进一步指出完成态“可用”“可直放”胶囊与底部自动优选文字容器使固定海报卡过于拥挤。v1.177 用右上角主题勾/星圆标替代身份文字层，让当前服务器也消费详情页已解析源的真实三段质量信息，并把高亮改为预留阴影空间内的整卡缩放。

## Changes

- 卡片本体复用主题 `posterWidth = 140.dp` 与 `posterHeight = 210.dp`，`YanamixHighlightableCard` 使用零内容内边距，让背景层精确填满海报尺寸；rail item 在本体外复用 `cardHighlightPadding = 10.dp` 作为稳定阴影空间，该空间不进入卡片内容尺寸。
- 每张卡只从自身 `MediaMatch.item.images` 选择 `MediaImageKind.Primary`；不回退 Backdrop、Thumbnail、季海报、当前服务器图片或其他服务器图片。
- 图片加载中、缺失或失败时不显示伪造占位图，直接保留 `surfaceVariant` 容器背景，并切回主题 `onSurface` / `onSurfaceVariant` 前景色。
- 图片加载成功后使用轻量全卡暗化 + 左侧横向渐变 + 底部纵向渐强，标题和底部信息保持高对比，同时让海报右侧主体比 v1.175 更清晰。
- **已由 v1.177 废弃 / Superseded**：高亮态只把背景图缩放到 `1.06f`，外框尺寸和文字布局不移动。
- v1.177 高亮由外层 hover 与卡片 click/focus/press 两个 interaction source 合并驱动；整张 140×210dp 卡在 10dp 稳定空间内缩放至 `1.04f` 并抬升 10dp 阴影，rail item 不重排，阴影不被卡片裁掉或覆盖。
- 服务器名保持粗体标题层级，季集号下保留短强调线；Checking 与失败继续使用显式状态胶囊。**v1.176 的当前/可用/可直放完成态胶囊已由 v1.177 废弃 / Superseded。**
- presentation 将真实质量字段同时组织为分辨率、视频编码、音频三类展示行；UI 使用图标、类别标签、值和分隔线呈现，字段缺失时仍不伪造占位值。
- **已由 v1.177 废弃 / Superseded**：自动优选使用独立深色强调容器与固定绿色确认图标。
- 当前服务器使用右上角 `primary` 实心圆底 + `onPrimary` 勾图标；自动优选服务器使用同位置主题色星图标。三段媒体信息图标、段间分隔线和短强调线均使用主题 `primary`，不保留固定金色或绿色。
- 当前服务器的三段信息由 `currentServerQualitySummary` 从详情页现有 `PlayerMediaSource` 与 `UserTrackSelection` 纯投影：用户选轨优先，随后源内已选轨、默认音轨和首轨；不发起第二次播放解析。其他可用服务器继续消费评估候选的 `EpisodeQualitySummary`，缺失类别不制造占位。
- 保留服务器名、SxxExx、Checking spinner、失败原因、全部真实质量字段、推荐身份和“可能是”；当前服务器仍不可点击，其他服务器仍导航到原 `match.ref`。
- 卡片无障碍描述保留完整服务器名、可用/播放方式和推荐原因；这些完成态信息不再占据视觉卡片，图像仍作为装饰层不重复朗读。
- v1.178 将 `currentServerQualitySummary` 的 feature 侧投影标记为 Superseded：所有服务器（含当前）都由 data 层固定 selector 从全部 source 选出代表质量。当前 source 只复用 Details 已有解析结果，不追加解析请求。
- 单服务器固定按用户音轨 → 默认语言组最佳 → 默认标记组最佳 → 第一条选音轨，再按分辨率 → HDR → 帧率 → 视频码率 → 音频编码 → 声道 → 音频码率 → 播放方式选 source；基础/详细设置不能改变该顺序。
- 服务器间采用八项可配置字典序和持久化服务器顺序最终 tie-break；自动优选关闭时仍保留每台服务器内部最佳质量，只清空推荐身份与理由。Settings 新增“聚合与优选”子页承载总开关、自动开关、三个基础预设与详细排序。
- 质量检查补齐拖拽保存失败的一致性：仓储偏好仍以最后成功快照为准，`writeError` 触发详细列表本地顺序重新同步，避免 UI 在失败后继续显示未持久化的拖拽结果；新增 preference 写失败回归测试。
- v1.181 修复类型顺序弹窗列表手柄绕过实时重排的问题：移除弹窗内独立 `Reorderable` 手势竞争，列表行、手柄和待排序标签统一使用按下即拖的行级手势；指针移动按根坐标 y 每帧重算目标行，跨区立即切换临时列表项/标签，列表位置变化以 `animateItem()` 实时让位，取消恢复起始 draft。
- v1.182 将拖拽视觉从列表行/标签布局节点中抽离为编辑器根 Box 上方的独立浮动项。浮动项保持拖拽开始时的抓取锚点跟随指针，仅根据列表区内外切换列表行样式或标签样式；源节点透明保留手势与布局占位，避免跨区后视觉固定在插入位置或标签流位置。
- v1.183 修复两个跨区拖拽边界问题：空列表提示卡取消不必要的最小高度，并收紧其底边到分割线的显式间距；列表项拖出上方区域后不再追加到 `LazyColumn` 末尾，而是在拖拽开始/最近一次列表位置保留透明占位，避免源节点离开视口被回收导致 pointer input 取消、浮动标签消失或残留在错误位置。
- v1.184 为超出视口的排序列表增加边缘自动滚动：指针靠近列表顶部/底部时按距离驱动 `LazyListState.scrollBy`，每帧重新计算可见行插入位置；离开列表、松手或取消时清零滚动增量并取消帧循环。
- v1.185 修复自动滚动后的插入让位偏差：移除会保留离屏旧坐标的全量 `rowBounds` 缓存，改用 `LazyListState.layoutInfo.visibleItemsInfo` 的实时 offset，并通过 stable key 映射到完整 draft 全局索引后决定插入点。
- v1.186 调低拖拽边缘自动滚动速度：最大滚动增量从 `20.dp`/帧降为 `4.dp`/帧。48.dp 触发范围、线性速度曲线和插入定位保持不变，避免指针停在边缘时一帧一帧快速越过目标卡片。
- v1.187 修复顶部列表项向下拖拽时多项同时让位：插入比较从鼠标指针 y 改为浮动列表卡片中心 y，按抓取锚点与列表项高度换算中心位置；鼠标 y 仍仅负责边缘滚动。这样从卡片底部抓取不会提前越过后续行中心。
- v1.188 增加插入单槽位步进：普通指针事件的原始目标索引最多相对当前槽位移动一项，自动滚动帧每帧最多继续一项，避免一次大幅移动直接造成 2、3、4 项连续让位或拖拽项瞬移到末尾。
- v1.189 深度排查确认 v1.188 只限制单次回调，无法阻止同一渲染帧内多次 `onDrag` 连续更新 draft。当前把最新指针跟手与重排提交拆开：普通事件每帧最多提交一次重排，自动滚动仅在该帧没有普通重排时推进；拖拽源行保留真实测量的透明占位但禁用拖拽回调，拖拽期间所有列表行停用 `animateItem()`，避免动画追赶与编号/槽位错位。
- v1.190 全面重构拖拽手势承载：将唯一 `detectDragGestures` 提升到编辑器根 `Box`，列表行/标签只报告 bounds，避免 LazyColumn 回收或占位重组销毁活动手势。跨区判定改用排序列表视口 bounds；实时可见候选为空时沿用当前插入槽位，避免边界滚动把目标重置到首位。v1.189 的“透明源行禁用拖拽回调”规则标记为 Superseded。
- v1.191 根据用户“列表内拖拽彻底失效”的真实复验全面重构：删除工作区中残留的行/标签拖拽检测器，只保留根 `Box` 单一手势宿主；按当前 draft 过滤 stale bounds 后命中列表卡片或标签。preview/display draft 统一，活动项仅在指针位于上方排序视口时进入列表占位，离开立即从列表移除并切换浮动标签。插入位置直接比较浮动卡片中心与实时可见行中心，删除造成迟滞和集中跳动的相邻槽位限制；上下按钮继续修改同一 draft。
- v1.192 修复只有首项参与拖拽时的乱跳：所有拖拽状态写入统一经 `applyDragState` 比较前后列表首个 stable key；若首项变化且视口仍位于 index 0，使用 `requestScrollToItem(0, currentOffset)` 覆盖 LazyColumn 对旧首项 key 的自动锚定，避免视口 remap 改变下一帧行中心。已滚动视口、非首项重排和边缘自动滚动不强制回顶。
- v1.193 修复拖拽浮层缩小：浮层改用与列表行一致的 medium shape；上下/移除三个操作位使用 48.dp 非交互 IconButton 等效槽位，拖拽手柄保持 24.dp，保持原行的 padding 与文本测量。颜色、阴影和边框仍表达拾起态，但不再因裸 Icon 的紧凑布局缩小卡片。
- v1.194 将卡片/标签边界改为弹窗真实分割线：指针 y 小于分割线顶部一律为卡片，位于分割线或下方一律为标签；排序列表视口只继续负责自动滚动与插入测量，避免标题/说明区域与列表区域出现两套形态边界。
- v1.195 修复首个列表卡片与第二项交换时让位卡片带动列表滚动：首项 key 变化时先调用 `requestScrollToItem` 抑制下一次 key remap，写入新状态后再按原 offset 调用 `scrollToItem`，复用媒体库排序对 index 0 的显式归位处理。
- v1.196 修复按钮路径绕过锚点：上下移动、移除、恢复默认和标签添加此前仍直接写 `draft`，现全部经 `applyDragState(nextDraft = ...)`，按钮交换与拖拽交换共享同一首项视口归位。
- v1.197 修复详细模式外层 criterion 按钮路径仍绕过视口锚点：按钮现在先同步 `orderedCriteria`，记录当前 LazyColumn absolute index/offset，并在状态更新前后调用 `requestScrollToItem` 与 `scrollToItem`，使新首项填入原槽位而不带动设置页面；最后复用 `onMoveCriterion` 持久化。新增 headless Compose 逐帧回归测试。
- v1.198 修复类型偏好列表按钮首项锚点被 `dragActive` 条件屏蔽：按钮路径虽进入 `applyDragState`，但无 drag session 导致首项换位没有锚点；现所有 draft 顺序变更均可触发首项 `requestScrollToItem` + `scrollToItem` 归位。
- v1.199 对齐媒体库管理弹窗，移除类型偏好列表行的 `Modifier.animateItem()`：按钮换位直接落入新槽位，拖拽移动反馈仅由独立 overlay 承担，避免首项交换时整列 placement animation 被感知为页面移动。

## Limits And Risk

- 服务器名视觉标题最多两行，超出时显示省略号。触发条件是服务器名在 `140.dp` 卡宽内排版超过两行；该限制是固定 `140.dp × 210.dp` 外框下为状态、质量和推荐信息保留空间所必需，只影响视觉标题，不改持久化数据、匹配键或导航参数。完整服务器名仍在卡片 `contentDescription` 中，代码旁有原因注释，且 `maxLines` 位于单一调用点，后续容易调整。
- 状态和质量行没有新增 `maxLines`、条数上限或字段省略；异常长错误详情可能占据海报大部分区域，这是文字优先策略的预期结果。推荐原因仅从视觉容器移至无障碍描述，不截断领域值。
- 遮罩透明度是卡片视觉参数，不改变图片请求、缓存、失败重试或认证 scope；图片失败仍由既有 `AsyncMediaImage` 错误链显式处理。
- “自动优选”文案缩短只影响 `EpisodeRecommendationReason.OnlyAvailable` 的展示标签，不删除推荐身份，也不改变推荐排序、候选集合或播放行为。
- 八项 criterion 是用户确认的完整产品契约，不是运行时条数上限；本增量不新增请求超时、重试、候选/source/track 数量上限、文本截断或静默回退。
- v1.183 未新增高度、候选或条数限制；空态仅移除原有最小高度，列表最大视口高度仍沿用既有弹窗布局约束。
- v1.184 的边缘距离和每帧滚动增量仅用于拖拽交互速度，不限制列表内容、候选数量或持久化顺序；只有存在活动拖拽项时才运行滚动帧循环。
- v1.185 不缓存离屏行坐标、不新增可见项数量限制；当前视口之外的位置由可见项的全局索引边界自然衔接，随着自动滚动逐帧扩展。
- v1.186 新增的 `4.dp`/帧是用户反馈驱动的交互速度参数，不限制列表内容或排序范围；仅影响拖拽指针停留在边缘时的滚动速度。
- v1.187 未增加排序范围或移动次数限制；中心换算只修正插入阈值，仍允许按实时指针位置完成任意合法重排。
- v1.188 的单槽位步进只限制单次事件的变化幅度，不限制最终可达位置；用户继续移动或自动滚动帧会逐项到达任意合法位置。
- v1.189 的“每渲染帧最多一次普通重排”来自实际高频指针回调导致同帧多次写 draft 的证据，不是固定毫秒节流或移动距离限制；它不限制最终排序范围，也不改变自动滚动的 `4.dp`/帧速度参数。
- v1.190 未新增超时、条数或距离限制；根节点手势只改变事件承载位置，视口 bounds 只定义“是否在列表区”的既有交互范围，空可见项时沿用当前槽位是为了保持连续拖拽状态，不截断合法排序。
- v1.191 未新增超时、长度、条数、重试、截断或降级逻辑。Compose `touchSlop` 是平台既有拖拽识别阈值，不是本任务新增的硬编码限制；删除相邻槽位截断后，任意合法目标位置都可由当前真实指针位置直接到达。
- v1.192 未新增时间、距离或次数限制；锚点请求只在拖拽活动、前后首项 key 均存在且变化、当前视口位于 absolute index 0 时触发，目的仅是抵消 Compose stable-key remap，不改变合法排序范围。
- v1.193 的 48.dp/24.dp 是复用 Material3 `IconButton` 与既有拖拽手柄的视觉测量契约，不是内容数量、文本长度或交互范围限制；浮层仍保持非交互，不新增手势入口。
- v1.194 不新增高度、距离或内容限制；分割线 bounds 只是用户明确的视觉分区边界，排序列表视口仍保留原有自动滚动范围。
- v1.195 不新增延迟或重试；`scrollToItem` 只在拖拽活动、前后首项 key 变化且视口位于 index 0 时执行，目的仅为抵消 Compose stable-key 维护，不改变排序目标。
- v1.196 不新增排序限制或额外状态；统一状态入口只消除绕过锚点逻辑的直接写入。
- v1.197 不新增排序限制、超时或回退；absolute index/offset 归位仅用于按钮换位期间抵消外层 LazyColumn 的 stable-key remap，保持页面视觉位置。
- v1.198 不新增排序限制、超时或回退；移除的 `dragActive` 仅是锚点触发条件，首项 key 未变化或视口已滚动到中间时仍不归位。
- v1.199 不新增排序、距离或时间限制；仅停用列表行 placement animation，不改变 draft、拖拽目标、自动滚动或保存顺序。

## Verification

- `:shared:feature:details:desktopTest --rerun-tasks`：`BUILD SUCCESSFUL in 52s`，63 actionable tasks，含新增 Primary-only / 缺少 Primary 不回退测试。
- v1.176 定向 `desktopTest --rerun-tasks`：`BUILD SUCCESSFUL in 32s`，63 actionable tasks；新增结构化分辨率/编码/音频断言与 OnlyAvailable 不再包含“唯一可用”的回归测试。
- v1.176 完整质量门：`:shared:feature:details:allTests` + Android Mobile/TV + Desktop 编译 `BUILD SUCCESSFUL in 1m 12s`，282 actionable tasks 全部执行。
- v1.177 presentation 回归：`CrossServerCardPresentationTest` 9 项、0 failures / 0 errors，新增当前源用户选轨优先、源选轨/默认音轨回退、无源不伪造与当前卡三段信息断言。
- v1.177 完整质量门：首次强制重跑执行 242 项后发现并恢复 Details 其他区域仍使用的两个图标 import；同一任务组最终 `:shared:feature:details:allTests` + `:app:android-mobile:compileDebugKotlin` + `:app:android-tv:compileDebugKotlin` + `:app:desktop:compileKotlin` 为 `BUILD SUCCESSFUL in 18s`，282 actionable tasks（61 executed / 221 up-to-date）。
- `:app:desktop:createDistributable`：`BUILD SUCCESSFUL in 12s`，169 actionable tasks。
- Desktop 800×600 真实运行：`nyamedia`《剑来》跨服务器区同时显示 `野草地` 与 `nyamedia` 两张 `140.dp × 210.dp` 卡；检测完成后左卡的 S01E01、可用、可直放、3840×1608、HDR、HEVC、码率、EAC3 stereo 与自动优选理由全部可读。
- 真实交互：点击当前 `nyamedia / 当前` 卡保持原详情页；点击 `野草地` 卡进入其 2160p HEVC《剑来》详情，侧栏 active server 仍保持 `nyamedia`，未触发播放。
- v1.176 Desktop 800×600 真实运行：`野草地` 完成态卡同时显示更强标题层级、S01E01/可能是、“可用”“可直放”胶囊、三段媒体信息及绿色“自动优选”容器，所有内容位于海报边界内；`nyamedia` 当前卡保留更大海报露出；“唯一可用”不再出现。
- v1.177 Desktop `:app:desktop:run` 800×600 真实运行：`野草地` 当前详情来源卡显示主题勾圆标，`nyamedia` 自动优选卡显示主题星圆标；两卡均显示分辨率、编码、音频三段；页面不再出现“可用”“可直放”胶囊或底部自动优选文字容器。鼠标停留不可点击的当前卡后整卡放大、四周阴影可见且旁卡不位移，证明 hover 外层也覆盖当前卡。
- v1.178 最终模块门：`:shared:playback:playback-resolver:allTests`、`:shared:data:allTests`、`:shared:feature:settings:allTests`、`:shared:feature:details:allTests`、`:shared:app-shell:allTests` 为 `BUILD SUCCESSFUL in 10s`，181 actionable tasks；修复前完整门同样为 `BUILD SUCCESSFUL in 55s`，185 tasks。新增失败路径后单独运行 Settings `allTests` 为 `BUILD SUCCESSFUL in 34s`，56 tasks。
- v1.178 三端编译：`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 修复前为 `BUILD SUCCESSFUL in 1m 48s`，280 tasks；最终复跑为 `BUILD SUCCESSFUL in 13s`，276 tasks。
- v1.178 Desktop `:app:desktop:run` 真实运行：Settings 主页只显示“聚合与优选”入口和“聚合已开启 · 自动优选已开启”摘要；push/back 正常。聚合关闭时自动开关和策略区禁用，自动优选关闭时 Basic/Detailed 与三个预设禁用；重新开启后配置恢复。三个基础预设均显示对应选中态/摘要；Detailed 首次显示全部八项、首末按钮禁用、上下移动与恢复画质默认均实际改变并持久化顺序。
- v1.180 Desktop `:app:desktop:run` 真实运行：打开 HDR 类型顺序弹窗，移除 `Dolby Vision` 后确认按钮立即禁用并显示待排序标签；将该标签直接拖入列表后立即恢复为列表项并启用保存；再将 `HDR10+` 列表项直接拖出后立即恢复为待排序标签。无需长按。详细行的 HDR 标签与名称垂直居中。Computer Use 的 `drag` 已能触发本次跨区拖放；列表内 Reorderable 手柄仍按现有范式保留。
- v1.181 Desktop `:app:desktop:run` 真实运行：从列表拖动手柄跨行后顺序即时变化；列表项拖出列表区后待排序标签即时恢复并正确禁用不完整保存；标签拖入列表中部按指针 y 插入到目标位置。该轮确认列表手柄与标签共享同一实时位置更新路径。
- v1.182 Desktop `:app:desktop:run` 真实运行：新构建中标签拖入列表、列表项拖出恢复标签、目标 y 插入与不完整保存禁用均正常；拖拽视觉由独立浮动项承载，不再复用固定列表/标签节点的位置。
- v1.183 回归质量门：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`；本轮未重新执行 Desktop Run，待下一次可用桌面交互窗口复验非末尾列表项拖出视口的跟手状态。
- v1.184 回归质量门：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`；本轮未重新执行 Desktop Run，待桌面交互复验超出视口后的上下边缘滚动。
- v1.185 回归质量门：新增滚动视口全局插入索引测试；`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。
- v1.186 回归质量门：`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。
- v1.187 回归质量门：新增底部抓取中心点插入测试；`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。
- v1.188 回归质量门：新增向上/向下单槽位步进测试；`:shared:feature:settings:allTests`、`:app:android-mobile:compileDebugKotlin`、`:app:android-tv:compileDebugKotlin`、`:app:desktop:compileKotlin` 均 `BUILD SUCCESSFUL`。
- v1.189 回归质量门：`:shared:feature:settings:allTests --rerun-tasks` 与 `:app:desktop:compileKotlin --rerun-tasks` 均 `BUILD SUCCESSFUL`。Desktop Run 新实例可启动，但点击设置页时出现既有 `NoClassDefFoundError: me/paxton/yanamix/feature/settings/SettingsRouteKt`，未能进入“聚合与优选”弹窗完成动态拖拽视觉验收；临时 `[DEBUG-TO]` 与 Desktop Run 日志已清理。
- v1.190 回归质量门：`:shared:feature:settings:allTests --rerun-tasks` `BUILD SUCCESSFUL`。Desktop Run 已进入“聚合与优选 → 详细模式 → HDR 类型顺序”，首项拖到第二项后顺序成功改变；根节点拖拽承载在列表重排后仍保持可交互。
- v1.191 回归质量门：先用“列表项拖出后 display draft 仍残留源卡片”测试获得确定性红灯；重构后连续两次 `:shared:feature:settings:allTests --rerun-tasks` 均 `BUILD SUCCESSFUL`。新增当前区域命中与 stale bounds 过滤测试。按用户要求未启动 Desktop Run，未控制用户电脑；v1.190 的运行结论已由用户后续真实复验推翻，不再用于当前验收。
- v1.192 回归质量门：首项 key 变化测试先因缺少锚点决策实现产生编译红灯；实现后 `:shared:feature:settings:allTests --rerun-tasks` `BUILD SUCCESSFUL`。新增首项变化保持 index 0/current offset、首项不变不请求、已滚动视口不回顶三组断言。按用户要求未启动 Desktop Run。
- v1.193 回归质量门：`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`。未启动 Desktop Run。
- v1.194 回归质量门：新增分割线上方/分割线/分割线下方三组形态边界断言；`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`。未启动 Desktop Run。
- v1.195 回归质量门：修正接入语法后，`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`。未启动 Desktop Run。
- v1.196 回归质量门：`:shared:feature:settings:allTests --rerun-tasks` `BUILD SUCCESSFUL`；按钮排序路径已静态核对无直接 `draft` 写入。未启动 Desktop Run。
- v1.197 回归质量门：`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`；未启动 Desktop Run。
- v1.198 回归质量门：`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`；未启动 Desktop Run。
- v1.199 回归质量门：`:shared:feature:settings:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks` `BUILD SUCCESSFUL`；未启动 Desktop Run。
- v1.178 真实详情《魔女与使魔》S01E01：`mebian`、`野草地`、`nyamedia` 三张 Primary 海报卡同时常显；`mebian` 显示 1920×1080 SDR、h264 2527 kbps、aac stereo，`野草地` 显式显示“暂无对应剧集”，当前 `nyamedia` 显示 1920×1080 SDR、h264 8079 kbps、aac stereo 并同时出现主题色勾与星。完成态没有“可用”“可直放”“自动优选”或“唯一可用”文字容器。
- v1.180 的“Computer Use 通用 `drag` 未触发 Reorderable 手柄”结论已由 v1.181 修复取代：问题根因为手柄与跨区回调分属两套指针路径；当前统一行级手势后已由 Desktop `drag` 复验通过。TV DPAD 仍按既有替代路径保留。

## Evidence

- Stage plan：`docs/stages/stage-8-ui-navigation-plan.md` v1.199
- Stage history：`docs/stages/stage-8-ui-navigation-history.md` v1.199
- UI：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt`
- Primary selection：`shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/CrossServerCardPresentation.kt`
- Selection / ranking：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/aggregation/EpisodeQualitySelection.kt`、`CrossServerEpisodeRanking.kt`
- Settings：`shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/AggregationSettingsScreen.kt`
- Tests：`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/aggregation/EpisodeQualitySelectionTest.kt`、`shared/feature/details/src/commonTest/kotlin/me/paxton/yanamix/feature/details/CrossServerCardPresentationTest.kt`、`shared/feature/settings/src/commonTest/kotlin/me/paxton/yanamix/feature/settings/AggregationSettingsStateHolderTest.kt`
