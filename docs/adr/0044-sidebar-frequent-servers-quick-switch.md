# ADR-0044: Stage 8 侧边栏「常用服务器」快速切换栏（按最近使用倒序 + 仓库侧过滤/排序/截断 + 三形态单点渲染）

## Status

Accepted（v2.0，2026-07-10）

> **v1.0 / v1.1 的“按最近使用／使用频率自动选出前 6 台并排序”已废弃（Superseded by v2.0）。**
> 旧方案正文保留用于追溯；当前有效决策以“v2.0 显式钉选与手动排序”章节为准。

> v1.1 修订摘要（详见 §5 与 Revision History）：
> 1. **排序由「最近使用倒序」改为「使用频率倒序 + 最近使用 tie-break」**，新增持久化计数字段 `usageCount`。
> 2. **去除「常用服务器」小标题**，展开 / 收起态均改用一条分割线与上方主导航项分隔。
> 3. **切换服务器新增内容区过渡动画**（`AnimatedContent` 淡入淡出，以 `activeServer.id` 为 key）。

Builds on ADR-0033（Nav3 采用 + `AppNavigationState` 门面）、ADR-0042（服务器聚合模式 + 每服务器 `participatesInAggregation` 标记的读-map-copy-写回范式）、Stage 8 导航 shell（`SideNavigation` 单点驱动 Bottom / Rail / Side 三形态）。

## Context

用户诉求：**在侧边栏中部现有按钮下加入新栏，用于按使用频率显示已有服务器，用于快速切换，此区域允许滚动**。

当前基线：

- 侧边栏三形态（Bottom 竖屏抽屉 / Rail 横屏收起纯图标 / Side 横屏展开）由同一 `SideNavigation` composable 驱动，导航项经 `PlacedNavigationItems` 排布，中部用 `Spacer(weight=1f)` 撑开、Settings 钉在底部。
- 服务器数据由 `ServerRepository` 提供：`RealServerRepository` 以 JSON 持久化在 `SettingsStore`，`ServerRecordDto` 记录每服务器会话（`session`）与元数据。
- 缺口一：无「最近使用」维度。既有记录只有 `session` / `participatesInAggregation`，无法按使用频率 / 时间排序。
- 缺口二：无「已登录服务器按最近使用取前 N」的查询入口。
- 缺口三：`YanamixNavigationItem` 只承载 `ImageVector`，无法承载服务器自定义图标（`ServerCardIconSource`）。

约束依据（AGENTS.md）：

- **禁止无依据的上限 / 截断**：本栏「取最近使用的前 6 个」由用户明确要求，构成 `FrequentServersLimit = 6` 的唯一合法依据（代码注释 + 本 ADR + 总结均记录）。
- **零迁移向后兼容**：`Json{ ignoreUnknownKeys = true; encodeDefaults = false }`，新增字段给默认值即可，旧记录无此字段反序列化为默认值。
- **新增用户可见文本走 i18n**：新增「常用服务器」标题经 `AppDisplayLanguage` 分支提供。

## Decision

### 1. 数据模型：`ServerRecordDto.lastUsedAt`

`ServerRecordDto` 新增 `@SerialName("lastUsedAt") val lastUsedAt: Long? = null`（epoch 毫秒）。

- `encodeDefaults = false` + 默认 `null` ⇒ 旧记录无此字段时反序列化为 `null`，**零迁移向后兼容**。
- 排序时 `null` 视为最旧（`lastUsedAt ?: Long.MIN_VALUE`），排在有时间戳的记录之后。

**写入时机**（「一次使用」定义 = 显式切换 / 登录 / 启动恢复）：

- `login()`：登录即视为一次使用，构造记录时写入 `currentEpochMs()`。
- `activateServer()`：显式切换（快速切换栏点击 / 服务器管理激活 / 启动恢复）都走此方法，`copy(lastUsedAt = currentEpochMs())` 刷新。
- 时间源复用既有 `me.paxton.yanamix.data.cache.currentEpochMs()`，**不新增时间抽象**。

### 2. 仓库查询：`recentLoggedInServers(limit)`

`ServerRepository` 新增：

```kotlin
suspend fun recentLoggedInServers(limit: Int): DomainResult<List<ServerProfile>>
```

语义：**过滤（仅 `session != null` 的已登录服务器）→ 排序（`lastUsedAt` 倒序）→ 截断（取前 `limit`）** 全部在仓库内完成，UI 只负责渲染。

- 「已登录」= 本地持有有效会话记录（`session != null`），纯本地读取，**不触网**。
- `RealServerRepository`：读记录 → filter → sortedByDescending → take → toProfile。
- `FakeRepositories`：所有服务器视为已登录，当前活跃排最前，其余保持既有顺序，再截断。
- `limit` 上限由调用方（侧边栏产品需求 = 6）决定，仓库不硬编码。

### 3. UI：三形态单点渲染 + 中部可滚动区

> ⚠️ v1.1 修订：本节的 `frequentServersHeader` 参数与「标题仅展开态渲染」已被 §5.2 取代——小标题移除、`frequentServersHeader` 参数删除、改用分割线；排序描述见 §5.1（频率主键）。以下保留 v1.0 原文备查。

- 新增 `YanamixNavigationServerItem(id, name, icon: ServerCardIconSource?, selected)` 数据类——区别于只承载 `ImageVector` 的 `YanamixNavigationItem`，可承载服务器自定义图标。
- `YanamixNavigationScaffold` / `SideNavigation` 新增 3 个参数：`frequentServers`、`frequentServersHeader`、`onFrequentServerSelected`，Bottom / Rail / Side 三形态**在 `SideNavigation` 单点授权一次**，Bottom 分支的回调额外包一层关闭抽屉。
- `PlacedNavigationItems` 中部原 `Spacer(weight=1f)` 替换为：有 `frequentServersSection` 时用 `Box(weight=1f)` 承载可滚动区，否则回退 `Spacer`。**Settings 仍钉底部**。
- `FrequentServersSection`：`verticalScroll` 的 Column；标题 `header` 仅在展开态（`header != null && labelAlpha > 0.01f`）渲染，Rail 收起态隐藏标题只留图标。
- `SideNavigationServerItem`：复用 `SideNavigationActionSurface`（`selected` 驱动 `secondaryContainer` 高亮当前活跃服务器）；图标用 `ServerLogo(icon)`，`icon` 为 null 时回退 `Icons.Filled.Dns`。

### 4. 接线与刷新触发

- `App.kt`：`LaunchedEffect(activeServer)` 调 `recentLoggedInServers(FrequentServersLimit)` 映射为 `YanamixNavigationServerItem` 列表，`selected = server.id == activeServer?.id`。
- 每次显式切换 / 登录 / 启动恢复都改变 `activeServer` ⇒ effect 重跑 ⇒ 列表刷新。
- 点击回调：`serverRepo.server(id)` → `activateServer`（刷新 `lastUsedAt`）→ `nav.setActiveServer` → `nav.navigateTo(AppRoute.Library)`。
- 启动恢复 LaunchedEffect 增加 `serverRepo.activateServer(server.id)`（启动恢复也算一次使用）。
- 新增 `AppShellStrings.frequentServers`（「常用服务器」/「Frequent servers」）两 i18n 分支。

### 5. v1.1 修订：频率排序 + 去标题 + 切服过渡

#### 5.1 排序：使用频率倒序 + 最近使用 tie-break

用户明确「快切栏需要按照使用频率排序」，故 v1.0 的「纯最近使用倒序」不再满足诉求。

- `ServerRecordDto` 新增 `@SerialName("usageCount") val usageCount: Int = 0`（`encodeDefaults = false` + 默认 `0` ⇒ 旧记录零迁移向后兼容，反序列化为 `0`）。
- **自增时机**（沿用 v1.0「一次使用」定义，且 `login` 不经 `activateServer`，两处各自 +1 不重复计数）：
  - `activateServer()`：`copy(usageCount = usageCount + 1, lastUsedAt = currentEpochMs())`。
  - `login()`：构造记录时 `usageCount = (previousRecord?.usageCount ?: 0) + 1`（重认证保留累计次数，全新登录从 `0 + 1 = 1` 起）。
- `recentLoggedInServers` 排序键改为：**主键 `usageCount` 倒序 → tie-break `lastUsedAt` 倒序（null 视为最旧）**。相比纯最近使用，频率主键让高频服务器稳定居前，避免每次切换都整列重排的抖动。
- `ServerProfile` 不暴露 `usageCount`（排序纯在仓库内完成，UI 无感知）；`FakeRepositories` 无计数字段，预览沿用「活跃优先 + 既有顺序」简化行为。

#### 5.2 去除「常用服务器」小标题，改用分割线

- 用户要求展开态与收起态均不显示「常用服务器」小标题。
- 移除 `YanamixNavigationScaffold` / `SideNavigation` / `PlacedNavigationItems` / `FrequentServersSection` 的 `frequentServersHeader` 参数与标题渲染节点；删除 `AppShellStrings.frequentServers` i18n 字段（不再有用户可见文本）。
- `PlacedNavigationItems` 在常用服务器区块前插入一条 `HorizontalDivider`（仅当 `frequentServers` 非空时渲染，避免空列表出现孤立分割线），与上方主导航项分隔。

#### 5.3 切换服务器过渡动画（Option A）

- 现象：切服时路由不变（仍是 `AppRoute.Library`），Nav3 的 `AnimatedContent` 不触发过渡；而 `libraryHolder` 以 `activeServer?.id` 为 key 会被重建回 Loading 态，导致内容「瞬间闪回加载态」。
- 决策（Option A）：在 `entry<AppRoute.Library>` 内容再包一层 `AnimatedContent`，以 `activeServer?.id` 为 `targetState`，`fadeIn(tween()) togetherWith fadeOut(tween())`，让旧服务器视图淡出、新服务器视图淡入，柔化切服闪烁。
- 「保留旧内容直至新数据就绪」属 Holder 生命周期改造（Option B），本次不做，已记入 `docs/stage-follow-ups.md` 供后续单独评估。

## v2.0 当前有效决策：显式钉选与手动排序

### Problem

v1.0 / v1.1 由算法决定侧边栏成员和顺序，服务器一经登录／激活就可能移动，无法形成用户可控的固定布局；同时“最多 6 台”和“只显示已登录服务器”不再符合当前产品要求。

本修订是 Stage 8 **中变更**：调整侧边栏数据流、服务器编辑设置与三形态交互，但不新增 route、顶层目的地、导航参数或模块边界。

### Decision

1. **成员与顺序由单一有序钉选列表决定。** `ServerRepository` 提供读取侧边栏服务器、更新单台钉选状态和保存完整顺序的契约。运行期不再按 `usageCount` / `lastUsedAt` 过滤、排序或截断，也不再设 6 台上限；区域内部滚动展示全部已钉服务器。
2. **钉选、登录、当前服务器三者独立。** 新增／首次登录默认不钉选；开启钉选追加末尾；关闭后再开启仍追加末尾。登录、退出登录、激活和启动恢复均不改变钉选及顺序。取消当前服务器钉选只让它从侧边栏消失，绝不清空当前服务器、导航栈或播放器。
3. **设置入口。** 每台服务器的编辑／登录弹窗增加独立“钉在侧边栏”开关，立即保存，不依赖弹窗中其他字段提交或认证。失败时恢复开关与侧边栏原状态并显式展示真实错误；服务器管理卡片不额外显示钉图标。
4. **未登录服务器仍显示。** 展开态显示“未登录”辅助文字，收起态在服务器图标右下角显示徽标，无障碍描述同时包含服务器名与登录状态。点击未登录服务器进入服务器管理并自动打开该服务器编辑／登录弹窗；登录成功后再激活。当前服务器退出登录后保留当前身份、钉选和位置，服务器相关页面进入明确的重新登录状态。
5. **排序态。** 已钉服务器条目整体可长按拖拽（叉除外）。长按后移动立即排序；长按未移动松手则进入待拖拽排序态。排序态每项显示叉（展开态右侧，收起态图标右上角），叉只取消钉选且无二次确认；拖拽项显示轻微抬升／缩放，不做持续抖动或永久手柄。拖拽期间只更新本地顺序，松手持久化一次；库负责边缘自动滚动。失败恢复拖拽前顺序并显式报错。无障碍动作提供“上移／下移／从侧边栏移除”，不额外渲染上下箭头。
6. **退出排序态。** 点击服务器、导航项、侧边栏展开／收起、竖屏遮罩及其他导航操作均先退出排序态再继续原操作；Esc／系统返回只退出排序态并消费本次返回；滚轮、触控板和触摸滚动不退出。窗口尺寸／方向／Side-Rail 形态变化时先结束当前拖拽并保存最终顺序，再退出排序态。一次拖拽或一次成功移除后仍留在排序态；最后一项移除后自动退出。
7. **删除语义。** 删除服务器记录会从钉选列表移除。只有删除当前服务器才清空当前服务器、关闭绑定播放器并让相关页面提示选择服务器；单纯取消钉选不得触发这些行为，也不得自动切换其他服务器。
8. **加载与错误。** 首次读取失败时服务器区域原位显示错误和重试；已有成功快照时保留该列表并同时显示错误。禁止把失败伪装为空列表，也禁止回退到旧算法或服务器管理页卡片顺序。

### Legacy migration

新版首次读取侧边栏列表且未发现迁移标记时，按 v1.1 旧算法在该时刻会得到的结果执行一次迁移：从存在本地会话的服务器中按 `usageCount` 倒序、`lastUsedAt` 倒序取前 6 台，把该顺序写入新的显式钉选列表。随后写入迁移完成标记并清除 `usageCount` / `lastUsedAt` 字段，之后不再维护这两个字段。

这里的 **6 台仅是把旧版本可见状态无损转换为新模型的一次性兼容范围**，不是新版运行时上限。新列表必须区分“尚未迁移”和“用户明确清空”：缺少迁移标记表示尚未迁移，已完成标记 + 空列表表示用户明确不钉选任何服务器。迁移读写失败必须作为真实错误返回，不得假装迁移完成或回退到算法列表。

### Consequences

- 用户拥有稳定、可预测的侧边栏成员与顺序；服务器数量只受实际钉选数据约束。
- 仓库需在服务器记录 JSON 之外持久化有序 ID 列表与迁移完成标记，并验证重排提交恰好覆盖当前钉选成员。
- UI 需要显式的 Loading / Content / Error、排序态及乐观更新回滚；三种侧边栏形态继续由同一 foundation 组件驱动。
- v1.0 / v1.1 的 `recentLoggedInServers(limit)`、激活／登录统计写入和运行时 `FrequentServersLimit` 全部删除。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-10 | v2.0 | 废弃频率算法与运行时前 6 截断，改为每服务器显式钉选、手动拖拽排序、未登录保留及一次性旧数据迁移 | 用户重新定义侧边栏成员、顺序和当前服务器独立语义 |
| 2026-07-10 | v1.0 | 初始决策：侧边栏「常用服务器」快速切换栏落地——`lastUsedAt` 数据字段 + `recentLoggedInServers` 仓库查询 + 三形态单点渲染 + 中部可滚动区。 | 用户要求在侧边栏中部按使用频率显示已有服务器供快速切换 |
| 2026-07-10 | v1.1 | 三项增量（见 §5）：①排序由最近使用倒序改为使用频率倒序 + 最近使用 tie-break，新增持久化 `usageCount` 字段（`activateServer` / `login` 各自 +1）；②去除「常用服务器」小标题，展开 / 收起态改用分割线，删除 `frequentServersHeader` 参数与 `AppShellStrings.frequentServers`；③切服新增内容区 `AnimatedContent` 淡入淡出过渡（以 `activeServer.id` 为 key，Option A），Option B 记入 stage-follow-ups。 | 用户明确「快切栏需要按照使用频率排序」，并要求去小标题、加切服过渡动画 |

## Consequences

- 用户可在三形态侧边栏中部一屏内快速切换最近使用的服务器，无需进入服务器管理页。
- 过滤 / 排序 / 截断收敛在仓库，UI 无业务逻辑；`activeServer` 单点驱动高亮与刷新。
- `lastUsedAt` 零迁移，对既有登录 / 聚合 / 切换路径语义无侵入。
- 未新增 route / 目的地 / 参数 / 跳转，**导航契约不变**，导航地图无需更新。
- `FrequentServersLimit = 6` 为用户明确要求的唯一硬编码上限，来源可追溯。

## Alternatives Considered

1. ~~**按累计使用次数（frequency count）排序**：需额外计数字段与自增写入，且「最近用过」比「历史用得多」更贴合快速切换的心智；放弃，采用 `lastUsedAt` 最近使用倒序。~~ **（v1.1 Superseded：用户明确要求按使用频率排序，已改采 `usageCount` 频率主键 + `lastUsedAt` tie-break，见 §5.1。）**
2. **UI 侧过滤 / 排序 / 截断**：会把业务逻辑漏进 composable，且三形态各自实现易漂移；放弃，收敛到仓库 `recentLoggedInServers`。
3. **复用 `YanamixNavigationItem` 承载服务器**：其只有 `ImageVector`，无法表达服务器自定义图标；放弃，单列 `YanamixNavigationServerItem` + `SideNavigationServerItem` 渲染器。
4. **展示全部已登录服务器不截断**：与用户「取前 6」诉求冲突，且长列表在收起 Rail 态挤占导航项空间；放弃，取前 6 + 区域内可滚动。
