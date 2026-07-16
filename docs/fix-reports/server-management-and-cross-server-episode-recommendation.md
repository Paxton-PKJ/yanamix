# 服务器管理卡片与跨服同集质量优选展示实现报告

## 1. 背景

本次交付解决三个相互关联的展示问题：

1. 服务器管理 Grid 只是把横向 List 卡片压缩进 `GridCells.Adaptive(180.dp)`，信息层级与宽屏空间利用不足；
2. 服务器卡片已有 active/login/aggregation/sidebar/alternate lines 等可靠数据，但主体只显示名称、URL 与 enum 类型；
3. 聚合详情「其他服务器上的同一部」只显示海报、服务器名、「当前」和「可能是」，无法对照当前选中单集在其他服务器上的连接可用性与视频质量。

用户明确：自动优选仅是其他服务器来源卡的展示标记，不得修改媒体详情页播放逻辑。

## 2. 文档决策

- ADR-0042 更新至 v1.2：在原 series 级强/弱判同之后增加选中单集质量对照。
- Stage 8 Plan 更新至 v1.159，并在 Stage History 记录中变更背景与影响。
- 未修改导航地图：route、参数、顶层目的地、卡片点击导航和返回语义均不变。

## 3. 服务器管理实现

### 3.1 List / Grid

- List 保留紧凑横向卡片。
- Grid 使用独立纵向管理卡片，并将可靠状态拆为可换行 chips；仍复用 server id、点击激活、长按拖拽、更多菜单与图标逻辑。
- app-shell 显式传入 `activeServer?.id`；feature 不通过顺序或登录状态推断当前服务器。

### 3.2 展示字段

卡片基于真实 `ServerProfile` 字段展示：

- 当前使用；
- 已登录 / 未登录；
- 参与聚合；
- 已固定；
- 备选线路数量；
- 本地化服务器类型（Emby / Jellyfin / WebDAV / 本地媒体 / 未知）。

`loggedIn` 只表达本地存在可恢复登录会话，未标为在线/离线。

所有新增文案经 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支提供。

## 4. 跨服选中单集评估

### 4.1 identity

- 先复用 `FindSameMediaAcrossServersUseCase` 的 series 级 `MediaMatch`。
- Series 中用户显式选集时使用 `selectedEpisodeRef`；未手动选集时使用现有 `playbackTargetRef`。`Movie` / 独立 `Episode` 详情直接以当前媒体 ref 对照其他服务器判同 ref，不要求 series episode 列表。
- 在其他服务器同 series detail 中按 `seasonNumber + episodeNumber` 定位对应集。
- 当前服务器生成 `CurrentServer` 展示状态，不调用播放解析、不参与排名。
- Series 缺集或源季/集 identity 不完整时显式失败，不用标题模糊猜测参与推荐。

### 4.2 只读质量解析

数据层复用既有 `PlaybackUseCase.resolvePlayback(ref)` 获取 `PlayerMedia`。该路径只读媒体信息，没有调用 prepare、创建播放 session、上报进度或写入选择。

质量摘要包括：

- Direct / Transcoded / Unknown；
- width / height；
- 视频码率、编码、帧率、bit depth、range / range type；
- 容器、文件大小；
- 音频编码、声道、layout、码率；
- 字幕数量。

缺失字段保持 null/unknown，不伪造 0、SDR、声道或码率。

### 4.3 错误状态

显式区分：

- 对应集缺失；
- 鉴权 / session 失效；
- 网络失败；
- HTTP / 响应错误；
- 服务端 / resolver / storage 错误；
- 无媒体源。

失败候选不会被伪造成可用，也不会被推荐。

## 5. 自动优选展示（已由 ADR-0042 v1.6 / Stage 8 v1.178 废弃）

以下“仅其他服务器参评”与固定 `delivery → 分辨率 → 视频码率` 顺序为 v1.159 历史实现，已废弃 / Superseded。当前有效契约为：每台服务器先按固定音轨与 source 质量顺序选出最佳版本，当前服务器复用 Details 已解析的全部 source 一同参评；服务器间按基础预设或详细八项顺序比较，完整说明见 `stage-8-cross-server-poster-cards.md`。

只在其他服务器的 `Available` 候选中产生，最多一个。比较器使用分层字典序：

1. Available；
2. Direct > Transcoded > Unknown；
3. 双方分辨率均可比较时，像素数更高；
4. 双方码率均可比较时，视频码率更高；
5. 完全平局保持 `MediaMatch` 输入顺序，即服务器持久化顺序。

不使用加权总分。推荐原因由数据层随结果提供：OnlyAvailable / DirectPlayback / HigherResolution / HigherBitrate / ServerOrder；UI 不重算排序。

主线程代码审查发现并修复：原比较循环仅在后续 challenger 取代首个 winner 时更新原因，首个候选凭 Direct/质量优势保持胜出会错误显示 ServerOrder。修复后 winner 选择与原因推导分离，并将 Direct winner 调整到测试首位覆盖该场景。

## 6. Details 展示与并发

来源比较卡展示：

- 服务器名与 SxxExx；
- 当前 / 正在检测 / 可用 / 不可用；
- Direct / Transcoded；
- 分辨率、真实 HDR/SDR range；
- 视频编码 / 码率；
- 音频编码 / 声道；
- 弱匹配「可能是」；
- 唯一「自动优选」与原因。

切集时取消旧评估 job；即使底层旧请求不可及时取消，应用结果前仍核对当前 Checking source、当前比较目标和返回 `sourceEpisodeRef`，避免旧结果覆盖新集。

## 7. 播放与导航边界验证

评估只更新 `crossServer` 展示状态，未修改：

- `playbackTargetRef` 生成或选择；
- `selectedTracks` / `preferredSourceId`；
- 主播放按钮 / `onPlay` 参数；
- active server；
- 卡片点击导航；
- prepare/session/progress；
- 实际播放来源。

## 8. 限制与保护逻辑说明

本次没有新增；同时，来源比较卡和新增 Grid 分支未使用 `maxLines` / Ellipsis 静默截断合法服务器名、URL或质量字段：

- 固定超时；
- 文本或输出长度上限；
- 服务器 / 候选 / 媒体源条数上限；
- 重试次数；
- 截断；
- 加权评分阈值；
- 静默降级或隐藏回退。

切集 identity 校验不是人为限制，而是异步正确性约束：只允许与当前比较目标 identity 相同的结果更新 UI，不影响合法成功路径。

## 9. 自动化验证

使用 Windows Android Studio JBR 与 `gradlew.bat`：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:data:allTests :shared:feature:details:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests --rerun-tasks
```

结果：主实现验证 `BUILD SUCCESSFUL`，178 actionable tasks executed。Trellis 自修复后另运行 `:shared:data:desktopTest :shared:feature:details:desktopTest :shared:feature:server-management:desktopTest`，结果 `BUILD SUCCESSFUL in 19s`（89 actionable tasks，31 executed）；`git diff --check` 通过。

最终 reviewer 自修复后统一回归：

```powershell
.\gradlew.bat :shared:data:allTests :shared:feature:details:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks
```

结果：`BUILD SUCCESSFUL in 1m 8s`，307 actionable tasks 全部执行。
定向覆盖：

- data（v1.159 历史验证）：同集映射、错误分类、source 质量拍平、唯一推荐、字典序、平局稳定、当前服务器排除、只读播放调用；当前服务器排除已由 v1.178 Superseded。
- details：默认比较目标、切集旧结果隔离、展示 formatter、缺字段、无可用候选、播放状态不变；
- server-management：active/login/aggregation/pinned/type/alternate lines 语义；
- app-shell：生产 DI 与构造接线编译及测试。

## 10. 风险与后续验证

- 尚未取得真实 Android/Desktop/TV 视觉截图与遥控器焦点证据；自动化覆盖状态和编译，但不能替代真实尺寸下的卡片信息密度验证。
- `resolvePlayback` 会对每个已匹配的其他服务器同集发起只读解析；本次按用户要求不增加服务器条数上限或固定超时。真实多服务器环境应观察请求量与 UI Checking 体验。
- HDR/range 字段按服务端真实值展示，不参与首版排序；设备能力适配不在本次范围。

## 11. v1.160 服务器管理 Grid 卡片补充

- Emby 使用一次 `GET /Items/Counts?UserId=<当前用户>` 读取 Movie/Series 数量；字段缺失保留未知，未登录、加载、Unsupported、网络与解析失败在 UI 统一显示“—”，成功的 `0` 保持为 `0`。不增加 fallback、固定超时或重试。 真实环境恒为“—”的根因不是端点不可用，而是生产 DI 绑定 `CachingMediaRepository`，新增能力最初只实现在 `RealMediaRepository`，因此调用落入接口默认 Unsupported；现已在缓存仓库显式解析 session 并透传 datasource，同时覆盖有/无 session 回归测试。
- “显示用户名”为每服务器独立持久化偏好；损坏设置显式暴露，写入失败回滚勾选态。用户名不可得或偏好关闭时，用户名和绿色会话圆点均不显示。
- 固定尺寸限制仅在 Grid 触发：卡片高 `176.dp`，名称、类型、用户名和状态单行 ellipsis。依据是产品明确要求所有网格卡片同尺寸；目的为防止长文本撑高单卡；影响仅限视觉排版，领域及持久化数据不截断。
- Jellyfin/WebDav/Local 当前无 datasource 实现，计数能力返回 Unsupported，不以 `0` 冒充。

## 12. v1.161 卡片内容行与上次观看天数补充

- 名称与服务器类型保留在同一标题块；用户名移至标题下方且留有间距的内容第一行，上次观看天数与用户名同行。
- “显示用户名”和“显示上次观看时间”使用两个独立设置键，均按服务器 ID 持久化；损坏设置显式暴露，写失败只回滚对应开关。
- Grid 半透明状态胶囊调整为倒数第二行，Movie/Series 数量调整为最后一行。
- **已废弃 / Superseded（见 §13 v1.162）**：本段最初记录的 `Filters=IsPlayed&Fields=UserData` 查询经实机复验确认错误；当前有效查询为 `SortBy=DatePlayed&SortOrder=Descending&Limit=1&Fields=UserDataLastPlayedDate`，且不发送 `IsPlayed`。`Limit=1` 仍是“最近一次观看”的客观查询语义。
- 日期缺失或请求失败时不伪造文案；服务端日期晚于客户端当前时间时仅将展示天数归零，触发条件是负 duration，目的是避免“负数天前”的无效语义，影响范围只限卡片文案，原始 `Instant` 不修改。

## 13. v1.162 实机复验修复

1. **胶囊不可辨识、贴近数量。** 原实现只是 `Text.background(surfaceVariant alpha=0.62)`，在部分主题下与卡片底色对比很低，并且只隔 `4.dp`。现改为 `secondaryContainer alpha=0.82` 的圆形 Surface、`1.dp outlineVariant` 边框和 `8×3.dp` 内容内边距，与数量行间隔 `10.dp`。
2. **最近观看不显示。** 原请求使用 `Fields=UserData`，但 Emby 获取 `UserData.LastPlayedDate` 的合法 ItemFields 是 `UserDataLastPlayedDate`；同时 `Filters=IsPlayed` 会排除 resumable 最近播放。现改为 DatePlayed 降序、Limit=1、Fields=UserDataLastPlayedDate，不发送 IsPlayed。测试先红后绿。
3. **左侧 Logo 模糊。** 自定义本地 Logo 曾使用 constrained decode identity；同一文件会在图标管理、小图、Leading 和 Background 多个尺寸复用，先缓存的小位图可能被放大。现统一 Full 原图解码，背景路径同时显式使用本地 public content key。测试先因策略契约缺失编译红灯，修复后转绿。

本轮未新增固定超时、重试、条数上限或第二请求 fallback。`Limit=1` 仍是“只取最近一次观看”的接口语义。Full 解码仅影响本地服务器 Logo，不改变普通媒体图片内存策略。

## 14. v1.163 服务器卡片自定义标签与标签云编辑

### 实现

- `ServerProfile.customTags` 与服务器 JSON `customTags` 按用户顺序完整持久化；旧记录缺少字段时读取为空列表，重新登录同一服务器保留标签。
- `ServerRepository.updateServerCustomTags` 的 Real/Fake 实现均不截断、不限制数量、不自动排序；目标服务器不存在时显式返回 NotFound。
- 卡片在系统状态胶囊上方显示中性描边用户标签；List/Grid 预览最多两行，溢出通过原生 FlowRow indicator 按 `totalItemCount - shownItemCount` 显示准确 `+N`，点击可进入编辑器。
- Grid 保持 `176.dp` 高度，Adaptive 最小列宽由 `180.dp` 调整为用户确认的 `240.dp`。
- 卡片选项新增“编辑标签”；居中标签云第一项始终为输入胶囊，IME Done 创建，空白忽略，完全重复以 spring 描边 pulse 提示。
- 已有标签支持叉叉即时删除与长按二维 FlowRow 拖动；拖动取消恢复本地顺序且不保存，结束仅在顺序变化时保存一次。
- 保存失败恢复最后成功列表：弹窗仍打开时恢复新增草稿并显示错误，弹窗已关闭时在页面显示错误。
- 编辑服务器表单已删除“钉在侧边栏”Checkbox；卡片选项中的钉选入口、即时保存、失败回滚与侧边栏刷新链路保持不变。

### 明确布局限制

1. **Grid 最小列宽 `240.dp`**
   - 触发条件：服务器管理使用 Grid 模式并由 Adaptive Grid 计算列数。
   - 目的：用户明确选择“拉宽而不增高”，在保持 `176.dp` 等高卡片时为标签预览提供横向空间。
   - 影响范围：宽屏同屏列数可能减少；窄屏可能单列铺满；不影响 List 模式与标签持久化数据。
   - 测试方式：Android Mobile/TV 与 Desktop 编译通过；仍需真实窗口尺寸下视觉核对列数与信息密度。
   - 风险：极长单标签仍可能占据一行，但不会被领域层截断或删除。
2. **卡片用户标签预览最多两行**
   - 触发条件：卡片拥有超过两行可见空间的自定义标签。
   - 目的：避免标签无限撑高卡片，保持 Grid 等高与页面扫描效率。
   - 影响范围：仅卡片预览收敛并显示准确 `+N`；编辑弹窗、领域模型和 JSON 保留完整列表。
   - 测试方式：纯函数测试覆盖准确剩余数量与无负数；Compose Desktop/Android 编译通过；仍需人工核对不同标签宽度下的 `+N`。
   - 风险：Compose 1.11.1 原生 `FlowRowOverflow` 已标记 deprecated，但当前仍可编译并提供准确 shown/total 计数；未来升级 Compose 时需迁移到等价测量方案。

除以上用户确认的两项布局限制外，本轮未新增标签长度／数量、固定超时、重试上限、持久化截断、静默 fallback 或隐藏错误。

### 自动化验证

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:domain:allTests :shared:data:allTests :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks
```

结果：`BUILD SUCCESSFUL in 2m 40s`，310 actionable tasks 全部执行。定向测试另覆盖领域默认值／保序、旧 JSON、NotFound、StateHolder 成功／失败／关闭竞态、输入 reducer 与溢出计数。`git diff --check` 通过（仅既存工作区 CRLF 提示）。

### 尚需人工验证

- 真实 Desktop/Android 窗口下两行 `+N` 的视觉与点击；
- 标签输入焦点、删除按钮命中区、重复 pulse；
- 长按跨行拖动、取消恢复及结束单次保存；
- 240dp 列宽与 176dp 卡片高度在不同窗口尺寸下的信息密度。

最终 reviewer 发现并移除用户标签 chip 的单标签 Ellipsis，避免两行预览约束扩张为字符截断；同时抽出并测试拖动顺序 reducer。修复后运行 `:shared:feature:server-management:allTests` 与 Android Mobile/TV/Desktop 编译，结果 `BUILD SUCCESSFUL in 1m 19s`（286 actionable tasks 全部执行），随后 `git diff --check` 退出码 0。

## 15. v1.164 Desktop 标签回车后卡片重组崩溃

### 现象与根因

Desktop 在服务器已有标签、用户输入新标签并回车保存后，Grid 卡片从“不溢出”重组为“溢出”状态。普通 `FlowRowOverflow.expandIndicator` 的 indicator 在 composition 阶段读取延迟到测量阶段才设置的 `shownItemCount`，因此抛出：

```text
IllegalStateException: Accessing shownItemCount before it is set
```

附件堆栈与新增 `ImageComposeScene + LazyVerticalGrid` 回归测试均精确落在 `ServerUserTagsPreview`。初始空标签不会复现，因为 composable 会直接返回并新建 FlowRow；初始已有标签后再增加到溢出数量可稳定复现同一异常。

### 修复

卡片预览改为 `ContextualFlowRow(itemCount = tags.size)` 与 `ContextualFlowRowOverflow.expandIndicator`。该 API 在 composition 阶段初始化 `totalItemCount` / `shownItemCount`，继续以 `total - shown` 计算准确 `+N`。两行预览、240dp Grid 列宽、176dp 卡片高度和完整标签持久化均保持不变。

没有加入 try/catch、固定延时、标签数量上限、静默隐藏 `+N` 或其他降级逻辑。

### 回归测试

新增 Desktop 运行时测试：

1. 在 240dp Adaptive `LazyVerticalGrid` 中渲染一条已有标签；
2. 保留同一预览实例，将状态更新为 12 条标签；
3. 再次 render，覆盖回车保存后的同实例 composition/measure 顺序。

旧实现稳定红灯，异常文本与用户附件一致；切换 Contextual Flow 后定向测试 `BUILD SUCCESSFUL in 25s`（51 actionable tasks）。测试使用仅限 `desktopTest` 的 `compose.desktop.currentOs`，为 `ImageComposeScene` 提供对应 Skiko Native 运行库，不进入生产依赖。

### 风险

Compose Foundation 1.11.1 同时将 Contextual Flow 标记为 deprecated，但当前异常信息明确推荐它作为 composition 阶段安全方案。未来升级 Compose 时需迁移到官方后继的可测量 overflow API，并保留本次“已有标签→新增后溢出”的桌面运行时测试。

最终质量门：`server-management:allTests`、Android Mobile/TV 与 Desktop 编译全部通过，`BUILD SUCCESSFUL in 1m 6s`，286 actionable tasks 全部执行。Trellis task validate 与 `git diff --check` 同步通过。

## 16. v1.165 标签删除竞态、合并标签云、编辑器高度与服务器版本

### 删除用户标签越界

附件堆栈显示 `ServerCardTagsPreview` 的 `ContextualFlowRow` 子组合仍以删除前的 `itemCount` 请求 index 1，但内容 lambda 已捕获删除后的单项列表，最终在 `tags[index]` 抛出 `IndexOutOfBoundsException`。修复不使用 `getOrNull`、try/catch 或静默隐藏：预览先构造不可变 `snapshot`，再以 `key(snapshot)` 重建 Contextual Flow，使 `itemCount` 与 index lookup 始终来自同一份列表快照。Desktop 运行时回归覆盖 1 项→12 项→1 项的同实例长短列表切换。

### 合并标签云与编辑器尺寸

- 卡片预览将用户标签与聚合、钉住、备选线路系统标签合并到同一个最多两行的标签云；用户标签在前，系统标签在后。
- 两类标签仍保持视觉差异：用户标签为描边胶囊，系统标签为半透明填充胶囊；横向和纵向间距统一为 `3.dp`。
- 编辑弹窗仍只读取和保存 `editor.tags`，系统标签不进入编辑器。
- 标签编辑面板新增 `240.dp` 最小高度。触发条件是编辑器内容不足该高度；目的是避免只有一行标签时标题与内容过度拥挤；影响仅限弹窗视觉体量，不限制标签长度、数量或持久化内容。内容超过现有面板上限时继续使用既有滚动行为。

### Emby/Jellyfin 版本数据流

Datasource API 新增服务器信息契约，Emby 复用 `/System/Info/Public` 或恢复会话已有的 `/System/Info` 响应映射名称与版本。登录时版本写入服务器 JSON；旧 JSON 的 `serverVersion` 默认 `null`。已有服务器在 `currentUser` 恢复会话时将后台版本规范化后持久化，StateHolder 同步回写当前卡片列表，因此不要求用户重新登录。Emby/Jellyfin 副标题按“类型 · 版本”展示；版本缺失时仅显示类型，其他服务器类型不附加版本。

版本规范化只去除首尾空白并拒绝持久化纯空白值，不是长度限制或静默伪造；后台未提供有效版本时保留已有记录。没有新增固定超时、重试次数、标签长度／数量上限、持久化截断或异常吞噬。

### 定向验证

使用 Windows Android Studio JBR 与 `gradlew.bat` 运行 domain、Emby datasource、data、server-management 的定向 desktopTest，覆盖服务器信息映射、登录及旧 JSON、恢复会话版本持久化、StateHolder 卡片版本回写、Emby/Jellyfin 副标题、用户／系统标签顺序和 Desktop 长短列表删除竞态。结果：`BUILD SUCCESSFUL in 39s`，74 actionable tasks 全部执行。

最终质量门覆盖 Domain、Datasource API、Emby、Data、UI Foundation、Server Management、App Shell 全测试及 Android Mobile/TV、Desktop 编译；结果：`BUILD SUCCESSFUL in 1m 38s`，317 actionable tasks 全部执行。

## 17. v1.166 Grid 标签垂直节奏优化

### 真实现象与根因

用户明确本轮只处理 Grid。Desktop 应用在 1200×800、三列 `240.dp` Adaptive Grid 下稳定复现：第一张卡片的用户标签“签到”下沉，而同一标签云中的系统标签“聚合/钉住”位于其上方；其他只有系统标签的卡片则保持单行。修复前截图：

`C:\Users\52563\.codex\visualizations\2026\07\12\019f5647-ab02-7133-835a-c5a0042e7331\server-tags-grid-baseline-1200.png`

根因不是 Flow 顺序或数据顺序，而是同一 Flow 内混用了两种测量契约：

- 普通用户标签虽然不可点击，仍调用 `Surface(onClick, enabled = false)`；
- 系统标签调用普通非交互 `Surface`；
- AndroidX Material3 官方参考说明交互组件会通过 minimum interactive component size 至少保留 `48.dp` 布局空间；因此用户标签的 Flow item 高于系统标签，默认顶部对齐后视觉胶囊中心线相差 13px。

Desktop 像素红灯直接测得：`user=13..34`、`system=1..20`。

### 修复

- 仅 Grid 调用标签预览时传入 `compactLayout = true`；List 调用和排布保持现状。
- Grid 普通用户标签改用非交互 Surface，不再为不可点击内容保留触控布局空间。
- Grid `+N` 继续使用 clickable Surface，但仅在该 Chip 内设置 `LocalMinimumInteractiveComponentSize provides 0.dp`，避免它单独撑高行；平台 hit-test 仍可按 ViewConfiguration 扩展触控边界，卡片选项也保留“编辑标签”完整入口。
- Grid Contextual Flow item 使用垂直居中，防止未来不同内容高度再次出现上浮/下沉。
- 用户标签在前、系统标签在后、描边/填充 UI、同一两行云、3dp 间距、准确 `+N`、176dp 高度、240dp 列宽及完整持久化数据全部不变。

### 局部尺寸覆盖说明

- **触发条件**：仅 Grid 标签云发生溢出并渲染可点击 `+N` 时。
- **目的**：关闭 Material clickable Surface 对布局的额外最小尺寸预留，使 `+N` 与普通用户/系统胶囊同高同线。
- **影响范围**：只影响 `+N` 的 Flow 测量盒，不改变全局 Material 设置、标签数据、标签数量/长度、文本或卡片高度；标签编辑仍可通过 `+N` 和卡片菜单进入。
- **测试方式**：Desktop 像素中心线回归、12 标签 Contextual Flow 运行时测试、真实 1200×800 前后截图与三端编译。
- **风险**：相邻紧凑 Chip 视觉间距仍为 3dp；平台扩展触控边界发生重叠时由 Compose hit-test 规则选择目标。`+N` 是该区域唯一可点击 Chip，普通预览标签不可点击，因此不会在标签之间产生操作歧义。

### 验证结果

修复后截图：

`C:\Users\52563\.codex\visualizations\2026\07\12\019f5647-ab02-7133-835a-c5a0042e7331\server-tags-grid-after-final.png`

截图中“签到/聚合/钉住”已处于同一垂直中心线，标签与数量行间距保持稳定。Desktop 像素测试由红转绿；`:shared:feature:server-management:allTests`、Android Mobile/TV 与 Desktop 编译结果为 `BUILD SUCCESSFUL in 1m 12s`，286 actionable tasks 全部执行。

## 18. v1.167 Grid 卡片密度与标签层级

### 调整内容

- Grid Adaptive 最小列宽由 `240.dp` 调整为 `220.dp`，固定卡片高度由 `176.dp` 调整为 `160.dp`，降低桌面网格卡片整体体量。
- Grid 元数据改为单一连续文本：用户名与上次观看时间同时存在时显示为 `用户名 | N天前`；缺少任意一项时只显示存在项，不生成多余分隔符。用户名存在时继续保留绿色会话圆点。
- 标签云固定从元数据行下方 `6.dp` 开始；弹性留白移到标签之后，Movie/Series 数量行仍固定为最后一行。
- Grid 系统标签使用不透明 `secondaryContainer`、更高对比边框与 `SemiBold` 字重；用户描边标签保持原视觉差异。
- List 继续使用原元数据行、卡片尺寸与标签样式，本轮不修改列表视图。

### 布局限制依据、影响与风险

- **220dp 最小列宽**：触发条件是服务器管理 Grid 的 Adaptive 分列；目的为在相同窗口宽度下减小单卡体量并容纳更多列；影响仅限 Grid 分列阈值。风险是极窄列中长标题更早进入既有单行省略，但不会截断持久化数据。
- **160dp 固定高度**：触发条件是 Grid 卡片布局；目的为降低卡片纵向体量，同时维持等高、最多两行标签和底部数量行；影响仅限 Grid 卡片视觉高度。风险是标题、元数据和两行标签同时占满时弹性留白减少，但真实 1200×800 两种图标模式均未发生内容挤压。
- **标签前 6dp 间距**：触发条件是 Grid 存在元数据行与标签云；目的为让标签在用户名/观看时间下方形成明确但紧凑的内容层级；影响仅限两者之间的固定视觉间隔。该值来自用户本轮明确的“下方一定间距”需求与真实窗口复验，不改变标签数量、文本、顺序或溢出计算。

以上三项均为产品明确要求的 Grid 布局约束，不是为掩盖异常添加的防御性限制。没有新增标签长度/数量上限、固定超时、重试次数、持久化截断、降级或静默回退。

### 测试与证据

- 纯函数回归覆盖 `noxtap | 3天前`、仅用户名、仅时间和均不显示四种元数据组合。
- 定向测试覆盖 `ServerCardDisplayTest` 与 `ServerUserTagsPreviewDesktopTest`，结果 `BUILD SUCCESSFUL in 43s`，55 actionable tasks 全部执行。
- 完整质量门覆盖 `:shared:feature:server-management:allTests`、Android Mobile/TV 与 Desktop 编译，结果 `BUILD SUCCESSFUL in 1m 12s`，282 actionable tasks 全部执行。
- Desktop 1200×800 背景图标模式：`C:\Users\52563\.codex\visualizations\2026\07\12\019f5647-ab02-7133-835a-c5a0042e7331\server-tags-grid-v167-1200.png`。
- Desktop 1200×800 左侧图标模式：`C:\Users\52563\.codex\visualizations\2026\07\12\019f5647-ab02-7133-835a-c5a0042e7331\server-tags-grid-v167-leading.png`。

## 19. v1.168 标签编辑弹窗三段 Flow 与紧凑输入胶囊

### 需求与实现

- 编辑弹窗统一使用 `FlowRow`，顺序固定为系统标签 → 用户标签 → 输入项。
- 系统标签由当前服务器的 `serverCardLabels` 实时派生，固定在头部，只使用填充状态 Chip，不提供删除、bounds 或 pointer input，也不进入 `editor.tags` 和 Repository。
- 用户标签继续使用本地 working list，提供叉叉删除与长按拖动；拖动目标 map 只记录用户标签，因此最终顺序不可能进入系统标签之前或输入项之后。
- 输入项最后渲染；`resolveTagSubmission` 继续执行 `existingTags + normalized`，新标签自然追加在用户标签末尾并位于输入项之前。

### 输入框过大根因与修复

初版保留 `BasicTextField` 外层 `widthIn(min = 88.dp, max = 180.dp)`，用户指出输入胶囊明显大于创建后的标签。移除 `widthIn` 后实跑仍偏大，证明 `BasicTextField` 自身默认最小测量宽度仍在撑宽。

最终使用 `rememberTextMeasurer()` 测量占位文字或当前草稿的实际排版宽度，Surface 宽度为文字宽度加 `16.dp`。系统标签、输入项和用户标签统一使用服务器卡片的 `labelSmall`、水平 8dp/纵向 3dp 与胶囊圆角；用户标签删除叉局部设置 `LocalMinimumInteractiveComponentSize = 0.dp`，使用 20dp 按钮布局和 12dp 图标，避免 Material 48dp 布局把用户标签单独撑高。输入内容增长时胶囊同步自然增长，不设置最大宽度、字符上限或 Ellipsis。

### 验证

- Red：新增 `tagEditorFlowKeepsSystemsFirstUsersInOrderAndInputLast`，旧代码因缺少 Flow presentation 编译失败；实现后转绿。
- Desktop 真实服务器 `mebian`：系统标签“聚合/钉住”固定头部；创建“测试标签”后显示“聚合 → 钉住 → 测试标签× → 新标签”；点击叉删除成功并确认临时数据未保留。
- 最终截图：`C:\Users\52563\.codex\visualizations\2026\07\12\019f5647-ab02-7133-835a-c5a0042e7331\server-tag-editor-v168-unified-chips.png`。
- 定向测试：`BUILD SUCCESSFUL in 17s`，51 actionable tasks。
- 完整质量门：`:shared:feature:server-management:allTests`、Android Mobile/TV 和 Desktop 编译结果 `BUILD SUCCESSFUL in 1m 29s`，282 actionable tasks 全部执行。

本轮没有新增标签长度/数量上限、固定超时、重试、截断、降级或静默回退。

## 20. v1.169 卡片标签顺序与编辑器拖拽体验

### 问题与根因

1. 卡片标签顺序错误：编辑弹窗已按系统 → 用户排列，但 `serverCardTagItems` 仍先追加 `customTags`，再追加聚合/钉住等系统标签。
2. 首行贴分割线：`YanamixPanelHeader` 自带底部分割线，标签编辑内容 Column 只有左右和底部 padding，没有顶部 padding。
3. 拖拽看似无效：旧实现只在指针跨过目标后重排 `working`，被拖拽标签没有跟手 translation；其他标签也没有 placement animation，因此视觉上表现为标签不移动或突然跳位。
4. 移动/TV 尺寸不足：v1.168 为追求与卡片一致，把弹窗也压到 `labelSmall + 8dp/3dp` 和 20dp 删除按钮，误把“卡片信息密度”与“编辑器交互尺寸”绑定。

### 修复

- `serverCardTagItems` 改为系统标签 → 用户标签；用户标签内部仍保持持久化顺序，两类 Chip UI 不变。
- 标签编辑内容区增加 `spacingL` 顶部 padding。
- 弹窗三类标签独立放大为 `labelMedium + 12dp/8dp`；删除按钮 32dp、图标 16dp；输入项按放大字体实宽加 24dp 自然增长。服务器卡片继续使用原紧凑尺寸。
- 拖拽期间维护 `dragVisualCenter`，按当前 Flow 槽位中心计算 `graphicsLayer` translation；拖拽标签以 spring 略放大到 1.06，松手后弹性回槽。
- FlowRow 放入 `LookaheadScope`；系统标签、非拖拽用户标签和输入项使用 `animateBounds` 对重排目标位置做避让动画。
- `tagReorderTargetIndex` 只读取当前用户标签列表对应 bounds，忽略已删除标签的陈旧 map 项；指针位于标签云外时仍选择最近用户标签目标。

### 验证与边界

- Red：新增 helper 测试后旧代码因缺少 `tagReorderTargetIndex` 编译失败。
- Green：Desktop 40 项测试通过；卡片顺序断言为 System → User；标签云外左上/下方拖拽中心分别命中首/末用户标签。
- 真实 Desktop Grid：确认卡片系统标签位于用户标签之前；编辑弹窗顶部间距、放大尺寸和系统 → 用户 → 输入顺序生效，Lookahead 组合无运行时异常。
- computer-use 的 `drag` API 不提供长按持续时间，无法触发 Compose 的 `detectDragGesturesAfterLongPress`；因此本报告不声称已完成自动化长按手势验收，仍需人工长按体验复验。
- 完整质量门：`BUILD SUCCESSFUL in 1m 26s`，282 actionable tasks 全部执行，覆盖 server-management allTests、Android Mobile/TV 与 Desktop 编译。
- 未新增标签长度/数量、拖动距离、超时、重试、截断、降级或静默回退。

## 21. v1.170 修复标签换位时拖拽手势退出

### 根因

上一版将 `detectDragGesturesAfterLongPress` 挂在每个用户标签自身。拖拽标签即将换位时，`working` 顺序变化触发 FlowRow 重新布局，正在拖拽的子项命中布局节点随槽位变化，Compose 取消该子项的 pointer input；因此长按缩放正常，但换位前拖拽态立即结束并回归原位。

### 修复

- 将长按拖拽监听提升到整个标签云 FlowRow 父层，父层节点在用户标签换位时保持不变。
- `onDragStart` 仅接受命中当前用户标签 bounds 的起点；系统标签和输入项不会启动用户排序。
- 父层持续处理拖拽位移、最近用户标签目标、取消回滚和结束单次保存；`rememberUpdatedState` 保证事件处理读取当前拖拽标签和起始顺序。
- 保留拖拽标签 1.06 放大、跟手 translation、Lookahead 避让和系统/用户标签 UI 差异。

### 验证

- `:shared:feature:server-management:desktopTest --rerun-tasks`：`BUILD SUCCESSFUL in 40s`，51 actionable tasks。
- 完整质量门已通过：`:shared:feature:server-management:allTests`、Android Mobile/TV、Desktop 编译 `BUILD SUCCESSFUL in 1m 6s`，282 actionable tasks。
- computer-use 的通用 `drag` API 不支持长按持续时间，因此不声称已完成真实长按自动化验收。

## 22. v1.171 拖拽范围与重排动画稳定性

### 修复

- FlowRow 填充标题分割线下方的弹窗剩余内容区，父层 pointer input 覆盖整个区域；用户标签 bounds 仍只用于判断拖拽起点，系统标签和输入项不会成为排序起点。
- 其他标签和输入项的 `animateBounds` 改用 `BoundsTransform + tween(180ms)`，避免连续换位时默认弹簧反复重新定向导致闪现与抖动；拖拽标签自身仍使用独立跟手位移和缩放。

### 验证

- 定向测试：`BUILD SUCCESSFUL in 29s`，51 actionable tasks。
- 完整质量门：`BUILD SUCCESSFUL in 1m 8s`，282 actionable tasks，覆盖 server-management allTests、Android Mobile/TV 与 Desktop 编译。
- 180ms 是标签位置变化的视觉过渡参数，不是网络/任务超时，也不限制拖拽持续时间、标签数量或移动距离。

## 23. v1.172 修复被拖拽标签自身抖动

### 根因

被拖拽标签也参与了 `animateBounds`，同时又通过 `dragTranslation` 跟随指针。换位时 Flow 槽位动画和指针位移同时改变同一个标签的位置，产生严重抖动。

### 修复

- `isDragging` 时移除当前标签的 `animateBounds`。
- 拖拽项只使用跟手 translation 和 scale；其他标签、系统标签及输入项继续使用 180ms bounds tween 挤压避让。
- 父层 pointer input 保持不变，因此移除拖拽项自身动画不会回归手势取消问题。

### 验证

- `:shared:feature:server-management:desktopTest --rerun-tasks`：`BUILD SUCCESSFUL in 1m 4s`，51 actionable tasks。

## 24. v1.173 修复拖拽换位目标反转反馈环

### 根因修正

v1.172 移除拖拽项自身 `animateBounds` 后，用户复验症状完全相同，说明动画叠加不是持续抖动的根因。实际问题位于排序目标算法：旧实现先选择最近的“其他标签”，再读取该标签在当前 `working` 中的索引。首次换位会交换拖拽项与目标标签的位置；同一指针位置的下一帧仍命中同一标签，但该标签索引已经反向，导致拖拽项立即移回。每个指针帧重复该过程，形成稳定的 A/B 顺序反馈环。

### 修复

- 长按开始时按起始用户标签顺序冻结全部槽位 bounds。
- 拖动期间按指针中心选择最近的绝对槽位索引，直接将拖拽标签移动到该索引。
- 同一指针位置在换位前后始终映射到同一槽位，排序结果具备连续帧幂等性。
- 保留独立 overlay、FlowRow 占位符、拖拽缩放和其他项 180ms tween 避让。

### 验证与边界

- 新增 `frozenDragSlotsDoNotReverseTheReorderOnTheNextPointerFrame`，连续两帧使用相同指针中心，第二帧不得把标签移回；测试通过。
- `:shared:feature:server-management:desktopTest --rerun-tasks`：`BUILD SUCCESSFUL in 35s`，51 actionable tasks。
- 启动最新 Desktop 并打开真实 `mebian` 标签编辑弹窗，确认布局与运行无异常。computer-use 的通用 `drag` 没有长按持续时间参数，未触发 `detectDragGesturesAfterLongPress`，因此仍需用户人工复验动态跟手与避让效果。
- 未新增标签数量/长度、拖拽距离、超时、重试、截断、降级或静默回退。

## 25. v1.174 调整 List/Grid 标签空间与数量行定位

### 修复

- List 改为先测量信息块与数量行，再将 Movie/Series 数量固定放在信息列底部；标签列在信息列右侧 `8.dp` 处开始。
- List 标签列沿用既有 `280.dp` 首选最大宽度；卡片变窄时先消耗标签列右侧空白，仅剩 `4.dp` 卡片内留白后才压缩标签列。
- List 标签预览使用保留上下 `4.dp` 后的卡片完整高度；Grid 标签预览使用元数据行与底部数量行之间的全部剩余高度，溢出继续通过既有 `+N` 进入完整标签云。
- List/Grid 共用的服务器 identity 标题使用 `FontWeight.Bold`。

### 边界

- `280.dp` 是任务既有的 List 标签视觉首选宽度，不是标签文本长度或数量上限；`8.dp`/`4.dp` 只控制卡片内列间距与右侧留白。
- 未改变标签持久化、排序、删除、溢出入口、服务器卡片点击、拖拽排序、数据读取或导航契约。

### 验证

- 新增标签列宽度边界测试；定向 Desktop 测试 `BUILD SUCCESSFUL in 53s`，51 actionable tasks。
- `:shared:feature:server-management:allTests` + Android Mobile/TV/Desktop 编译 `BUILD SUCCESSFUL in 2m 11s`，282 actionable tasks 全部执行。
- 真实 Desktop 800×600 复验：List 的多行标签、信息列底部数量与粗体标题正确；Grid 标签下边界位于数量行上方，标题与数量行正确。Android/TV 本轮未执行真机视觉验证。

