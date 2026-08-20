# ADR-0050：mpv 后端日志接入日志查看器（第二数据源）

- 状态：已接受
- 日期：2026-08-20
- 关联：ADR-0048（日志标签体系，决策 27f 裁定本项单独实施）、ADR-0049（日志查看器独立窗口与实时追加）、ADR-0047（MediaMP 0.3.0 接入）

## 背景

ADR-0048 决策 27f 由用户裁定：mpv / mediamp 后端日志**不并入应用日志时间线**，另做「后端日志」切换选项分开查看。在此之前，MediaMP 后端的日志只经 `DesktopMediampPlatform` 的 `System.err.println` 落到桌面 stdout——打包运行后用户根本拿不到，等于没有留存通道。

本轮范围：把**现有 MediaMP mpv 后端**的日志接入应用内查看器（自构建的 `video-player-backend-mpv` 后端按用户要求忽略）。

### 调研确认的关键事实

沿 `MediaMP 公共层 → 平台 backend → native mediampv.dll` 实际读代码/反编译得出（非按命名推测）：

| 事实 | 依据 |
|---|---|
| 日志注册面只有**一个**：`MPVHandle.Companion.setLogHandler(MPVLogHandler?)` | `javap` 反编译 `mediamp-mpv-desktop-0.3.0.jar`；`MPVEvent` 无 LOG_MESSAGE、`EventListener` 无日志回调 |
| 它是**进程级单槽 static**（`MPVLog.handler`），无 per-instance 注册 | `MPVLog` 为 Kotlin `object`，`handler` 是 `private static volatile` |
| 回调载荷 `MPVLogMessage` 只有 4 个字段：`instanceHandle: Long` / `level: Int` / `prefix: String` / `line: String` | 同上；**无时间戳、无 throwable** |
| 级别编号 `FATAL=10 / ERROR=20 / WARN=30 / INFO=40 / V=50 / DEBUG=60 / TRACE=70`，**越小越严重** | `javap -constants MPVLog`，与 libmpv `mpv_log_level` 同一套 |
| native 层固定执行 `mpv_request_log_messages(ctx,"terminal-default")` + `msg-level=all=v`，**应用侧无法配置** | 反汇编 `mediampv.dll` 的 `mpv_handle_t::create`；故实际到达的最细一档是 `V`，`DEBUG`/`TRACE` 永不到达 |
| 回调运行在 **mpv 事件循环线程**、就在 `mpv_wait_event` 同一轮迭代内 | 反汇编 `event_loop` → `emit_log_message` → `log_forward` → JNI `onNativeLog` |
| 另有 Compose 绘制线程与渲染线程的少量调用点 | `MpvMediampPlayerSurface_desktopKt` / `MpvSurfaceRing` / `OpenGLSurfaceDrawResolver` |
| **阻塞该回调会破坏播放**：停止排空 libmpv 客户端事件队列 → `MPV_EVENT_QUEUE_OVERFLOW` → 静默丢弃 property-change 事件，而 MediaMP 状态机依赖它们 | libmpv 契约 + `DesktopMediampMediaPlayer` 对单一 native listener 槽的既有注释 |
| `instanceHandle` 是**播放器实例**标识，跨集不变（换集在同一实例上重新 loadfile） | `DesktopMediampMediaPlayer` 类注释与 `stop()` 的实现 |
| 应用日志侧写入路径**无任何过滤**：无等级门槛、无域白名单、无 build flavor 门控 | `StorageBackedLogger.log` 无条件转发 |

## 决策

### 1. 数据模型：新建 `MpvLogEntry`，不复用 `LogEntry`

mpv 日志与应用日志的字段几乎不相交：前者有 `prefix`（模块）与原始数值级别，没有 `traceId`/`requestId`/`pageScope`/`domain`/`operation`/`extras`；后者反之没有模块概念。复用 `LogEntry` 只能把 `prefix` 塞进 `tag`、把原始级别塞进 `extras`，然后在查看器里再解回来——既丢原始语义，又让应用日志侧的 `deriveLayer`（按 `domain`/`requestId`/`extras` 判层）对 mpv 条目产出无意义的「业务/传输」标签。

故新建独立模型，**保留 mpv 原样给出的四个字段**（`rawLevel` / `prefix` / `line` / `instanceHandle`），采集端只补 mpv 拿不到的三项（`sequence` / `timestamp` / `sessionId`）与一个归一化 `level`。

**不做正文解析**：mpv 的 `prefix` 本身已是结构化模块名，是最有诊断价值的那一维，没有理由再从自由文本里猜。

`MpvLogLevel` 保留 mpv 的**七档**而非压到应用日志的五档：`Fatal` 与 `Error`、`Verbose` 与 `Debug` 在 mpv 语境下是不同的东西。但枚举顺序刻意做成**严重度升序**，与 `LogLevel` 同构——查看器的 `>= minLevel` 与 `maxOf { it.level }` 因此可以逐字复用，无需为 mpv 另写一套比较方向。mpv 自身方向相反（越小越严重），换算集中在 `MpvLogLevels.normalize`，并用区间判定（留空档里的未来取值归入相邻已知级别，而不是掉进「未知」分支被丢弃）。

### 2. 契约位置：`video-player-api` 的 `diagnostics` 包

`MpvLogEntry` / `MpvLogLevel(s)` / `MpvLogSession` / `MpvLogSnapshot` / `MpvLogSink` / `MpvLogStore` 全部放在 `shared/video-player/video-player-api`。

- **不放 `platform:api`**：那会要求 `video-player-backend-mediamp` 依赖应用侧模块，破坏「`shared/video-player` 全树不认识应用日志门面」这条既有边界（ADR-0048 决策 27a 刚确认过）。
- **不放 `video-player-backend-mediamp`**：查看器就得依赖某个具体后端实现，与「应用层不直接依赖某平台 backend」相悖。
- `video-player-api` 是叶子契约模块（依赖只有 coroutines），所有 video-player 模块与 app-shell 本就依赖它；`feature/log-viewer` 为此新增一条对它的依赖——依赖的是**播放器诊断契约**，不是任何平台实现，故不会因新增平台后端而改动。

### 3. 平台无关的采集接口 `MpvLogSink`

```kotlin
interface MpvLogSink {
    fun beginSession(label: String?)
    fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long)
}
```

参数刻意全是原始类型：后端不需要认识 `MpvLogEntry`，不做级别换算、不补时间戳、不判断会话。**这就是新平台接入的全部工作量。**

`beginSession` 必须由后端给出而非采集端推断：mpv 的日志流首尾相连，换集是在同一实例上重新 loadfile，日志里没有任何「第几次播放」的标记，`instanceHandle` 又只区分实例、跨集不变。只有播放适配器知道「一次新的播放开始了」。落点选在 `DesktopMediampMediaPlayer.executeLoadLocked` 的**最前面**——首载/换集/换清晰度都经此路径，一处覆盖全部；放在 `transitionTo(Loading)` 之后则 mpv 早期解析日志会被记到上一次会话。

`MpvLogSink.Noop` 作默认值，使后端可以无条件调用而不必处处判空，也让未接入采集的端零改动。

### 4. 缓冲策略：无界队列 + 单消费者 + 有界环形缓冲

`MpvLogStore` 实现 `MpvLogSink`：`write` 只做「构造一个小对象 + `Channel.trySend`」，消费协程贪心排空后整批加锁落缓冲、只发一条变更信号。

- **写入侧绝不能取协程 `Mutex`**（须挂起）或做排序/淘汰/通知：回调线程即 mpv 事件循环线程，任何争用都会表现为播放卡顿，严重时触发事件队列溢出（见背景表）。改为入队后，代价比它原先那句 `System.err.println` **更低**。
- **队列用 `Channel.UNLIMITED` 而非有界**：有界必然要在满时静默丢日志，而丢的正是排查最需要的爆发段（AGENTS 禁止无依据的静默降级）。真正的保留上限是 `maxEntries` 这个显式、可见、可调的环形缓冲。无界在此不构成风险——消费协程只做「入缓冲 + 淘汰」，不做 IO。
- **贪心排空天然成批**：一帧内涌入的十几条只产生一次锁争用与一次 UI 唤醒。
- **时间戳在回调线程取**：消费协程可能落后一整批，在那里取会把同一帧的日志压成同一时刻。
- `changes: Flow<Unit>` 与 `LogStorage.changes` **同一契约**（`replay=1` + 构造时预置一条 + `DROP_OLDEST`），使查看器的实时追加逻辑逐字复用，也避免「先读一次再订阅」之间的丢信号窗口（ADR-0049 记录过该缺陷）。

**新增上限 `maxEntries = 5000`**（按 AGENTS「新增上限须单独说明」）：
- 触发条件：超出后按到达顺序淘汰最旧一条，并连带清掉已无条目的会话记录。
- 依据：沿用项目既有 `InMemoryLogStorage` 的**类默认值 5000**，不另造数量级；不沿用应用日志实际装配的 2000，因为 mpv 在 `msg-level=all=v` 下密度远高于业务日志。
- 影响范围：只决定保留窗口。不丢正在写入的日志、不截断内容、不影响播放。
- 可调整：构造参数，非埋在函数体里的字面量。

### 5. 会话剪枝不需要「保护当前会话」的守卫

初版给剪枝加了 `first.id != currentSessionId` 守卫。**变异验证证明它不可达**：会话号单调递增故 `currentSessionId` 恒为最大，而 `oldestSessionId` 取自缓冲内条目、必然 `<= currentSessionId`，判据 `id < oldestSessionId` 对当前会话永远不成立；且剪枝只在 `Line` 分支调用，「刚 beginSession、尚无条目」的会话根本不会经历剪枝。按 AGENTS「禁止无依据的防御性编程」移除，理由写进代码注释以免后人重加。

### 6. 全局 handler 的采集去向必须可重定向

`MPVLog` 的 handler 是进程级单槽，本桥用 CAS 只安装一次。若让 handler 闭包**捕获** sink，则只有第一个被创建的工厂所带的 sink 永久生效——宿主换了 sink，或先用无 sink 的默认工厂创建过一次播放器，此后都会静默失效（「看起来接上了、实际没数据」）。故改为读 `AtomicReference<MpvLogSink>`，每次安装时重定向。

### 7. 两处的级别口径有意不同

- `System.err` 仍只输出 `level <= INFO`：这是控制台冗长度过滤，**行为与本次改动前完全一致**。
- sink 收**全部到达的级别**（含 `V`）：查看器自带等级筛选与环形缓冲，而 `V` 恰是排查解码/VO/demux 问题最有价值的一档；在采集端丢掉它，等于让查看器永远看不到。又因 native 层固定 `msg-level=all=v`，`DEBUG`/`TRACE` 根本不会来，收全不会引入无界量级。

### 8. UI：同一页面内的源切换，不新开页面

日志查看器内新增 `PrimaryTabRow` 切换「应用日志 / mpv 日志」。

- **不新开独立页面**：两者是同一件事（「看日志」）的两个视角，共用顶栏的暂停/清空/弹出独立窗口；分成两页会让这些操作重复三份（主窗口页 ×2 + 独立窗口）。
- **用 Tab 而非 chip 或分段按钮**：chip 在本页已被用作**筛选**语汇（mpv 侧的等级/模块 chip），源切换若也用 chip 会与筛选混作一谈。Tab 与项目既有 `LibraryBrowserTabRow`、弹幕面板同构。用 `PrimaryTabRow` 而非已废弃的 `TabRow`。
- **应用日志侧 UI 与行为一行未改**：`LogViewerScreen` / `LogViewerStateHolder` / `buildLogTree` 全部原样，只把 `TintedChip` / `SubtleLabel` / `formatTimestamp` 三个视觉原语由 `private` 提升为 `internal` 供 mpv 视图复用（避免另写一份等价样式）。
- **切换器在无 mpv 源时整体不显示**（`mpvLogStore == null`），页面退化为接入前的样子。

### 9. 树结构：会话 → 模块 → 日志行

不照搬应用日志的「操作 → 请求 → 行」——mpv 日志里没有「操作」和「请求」，硬套只会造出空层。选这两维的理由：

- **会话**把首尾相连的日志流切成可读单元，直接回答「这次播放 vs 上次播放」。
- **模块**（mpv `prefix`）直接指向子系统：`ffmpeg/demuxer` / `vo/gpu-next` / `ao/wasapi` / `cplayer` / `stream` …，正是「demux 还是解码还是 VO 还是 AO 出问题」的答案。

层级深度与应用日志相同（两级嵌套），不为展示而加深。

排序取舍：
- 会话按 `startedAt` 倒序（新会话浮到顶部）。用开始时刻而非「组内最早条目」作主依据是安全的——会话是有界时间段且号码单调，不会出现 ADR-0048 决策 24 记录的「节点被钉在首次出现时刻后不断下沉」。
- 模块**先按最高级别降序**再按条数降序：出问题的子系统置顶，排查时第一眼就看到。
- 模块内条目按 `sequence` 升序而非 `timestamp`——mpv 一帧可发多条、时间戳会撞，只有到达序号能还原真实先后。
- 模块折叠态显示**最近一条正文**作摘要（与应用日志请求子节点显示 `用途 · 主机 → 状态码` 同一思路）：不展开也能判断这个模块出了什么事。
- 最新会话默认展开，更早的默认收起。

### 10. Chip：等级 + 模块，模块**动态生成**且分面筛选

- **不预设 mpv 模块名清单**：`prefix` 取决于实际启用的 VO/AO/解码器与片源容器，写死一张表必然既有遗漏又有永不出现的死项。改为由当前日志动态派生，附条数。
- **不设 chip 数量上限**（AGENTS：不加无依据的上限）：`FlowRow` 自动折行，mpv 的模块集天然有界；按**条数降序**排列，使噪声大户排在最前，一眼就能点掉——这正是模块 chip 的首要用途。
- **分面筛选**：模块 chip 由「等级 + 搜索筛完」的结果派生，但**不受模块选择本身影响**。否则勾选某个模块后其余 chip 会消失，用户再也点不回来。已由 `moduleChipsSurviveTheirOwnDeselectionBecauseFacetsIgnoreTheModuleFilter` 锁定并变异验证。
- **等级筛选做成 chip 而非沿用顶栏下拉**：mpv 侧本来就有模块 chip 一行，等级同为 chip 才是同一形态；实际只有 5 档会到达，一行放得下，比「点开下拉再选」少一次交互。顶栏的等级下拉在 mpv 源下**隐藏**（`showLevelFilter = false`），避免出现两个语义相同、值却各自独立的入口。
- **未选 backend/platform 维度**：当前只有一个 mpv 后端接入，该 chip 恒为同一值、零区分度，属 ADR-0048 反复消除的那类冗余标签。`instanceHandle` 同理暂不上屏（字段已保留在模型里，多实例场景出现时再加）。

### 11. 搜索：仅作用于 mpv 源

应用日志侧**今天没有搜索**（核实过：`LogStorage` 无文本查询、`LogViewerScreen` 无输入框）。给 mpv 侧加搜索是因为 mpv 正文是自由文本且信息密度高（编解码器名、分辨率、错误串），子串匹配比任何结构化拆分都实用；同时匹配 `line` 与 `prefix`，忽略大小写。

只给 mpv 加、不动应用日志侧，符合用户「应用日志保持现有 UI 和行为」的要求；「搜索作用于当前日志源」这一条因此成立。

### 12. 生命周期：始终采集，按源门控**重建视图**

- **查看器未打开也继续采集**：代价是固定的（有界缓冲 + 一次入队），而用户打开日志查看器通常是因为**已经**出了问题——那时想看的那段恰好没采到就毫无意义。
- **按源门控视图重建**：切到应用日志时 mpv Holder 置不可见、停止重建，反之亦然。否则切走的那一路仍在每 150ms 重读并重建整棵树，白付一份代价。主窗口页与独立窗口各自按自己的选中源门控。
- **播放结束不清日志**、**新播放不清旧日志**：只按会话分组 + 环形缓冲淘汰。「换一集就把上一集的日志清掉」会让「上一集结尾出的问题」永远查不到，而分组已足以区分。
- 清空只能由用户显式触发（顶栏清空按钮，按当前源分发）。

### 13. 装配：走 `YanamixApp` 形参而非 Koin

`MpvLogStore` 的唯一实例在 `app/desktop/main.kt` 创建，同时交给 MediaMP 工厂（采集端）与 `YanamixApp`（展示端）。

理由：采集端在应用入口装配 MediaMP 工厂处、展示端在壳层，两处都在 Koin 容器之外或之上；而 mpv 的日志 handler 本身就是进程级单槽，实例唯一性由此天然成立。这也沿用本函数既有的插槽范式（`detachedWindowRenderer` / `playerVideoSurface` / `mediampFactoryFor`）。走 Koin 反而要处理「哪个模块注册、非 mediamp 端是否也要注册」这些与本质无关的问题。

`mpvLogStore` 默认 null → Android / TV 与任何未接入端零改动、切换器不显示。

## 影响

新增：

- `shared/video-player/video-player-api/.../diagnostics/MpvLogEntry.kt`（模型 + 级别换算 + `MpvLogSink`）
- `shared/video-player/video-player-api/.../diagnostics/MpvLogStore.kt`（环形缓冲 + 变更流）
- `shared/feature/log-viewer/.../MpvLogViewerStateHolder.kt`（状态、筛选、建树；`buildMpvLogContent` 为纯函数）
- `shared/feature/log-viewer/.../MpvLogViewerScreen.kt`（筛选栏 + 两级树）
- 测试：`MpvLogStoreTest`（12）、`MpvLogViewerContentTest`（11）

修改：

- `MediampPlayerBackendModule.kt`：`mediampMediaPlayerFactory` / `platformMediampMediaPlayerFactory` 增 `logSink` 参数（默认 `Noop`，故既有调用点零改动）；两个 actual 同步适配
- `DesktopMediampPlatform.kt`：桥接改为「stderr + sink」双落点，采集去向经 `AtomicReference` 可重定向
- `DesktopMediampMediaPlayer.kt`：构造增 `logSink`，`executeLoadLocked` 起始处打会话边界
- `LogViewerRoute.kt`：源切换 Tab + 按源分发的页面主体；`LogViewerTrailingActions` 增 `showLevelFilter`
- `DetachedLogViewerContent.kt`：独立窗口同样支持源切换，自持源选择与按源可见性
- `LogViewerScreen.kt`：三个视觉原语 `private` → `internal`（**无行为变化**）
- `App.kt`：`YanamixApp` / `AppShell` 增 `mpvLogStore`；日志页两个 Holder 打包为 `LogViewerHolders` 共用条目作用域
- `app/desktop/main.kt`：创建唯一 store 并分发两端
- `feature/log-viewer/build.gradle.kts`：新增对 `videoPlayerApi` 的依赖
- `video-player-api/build.gradle.kts`：commonTest 增 `kotlinx-coroutines-test`

## 未纳入本轮

- 自构建的 `video-player-backend-mpv` 后端（`WindowsMpvEngine` / `AndroidMpvEngine`）未接入——用户明确要求本轮忽略。它已有 `WindowsMpvLogSink` / `AndroidMpvLogSink` 这两个 `internal fun interface`（per-engine 构造参数），接入形态与本 ADR 的 `MpvLogSink` 天然吻合，后续按需对接即可。
- mpv 日志的导出/落盘（与应用日志的同名 follow-up 合并设计）。
- `instanceHandle` 未上屏（多 mpv 实例并存的场景当前不存在）。
- 未实机运行验证（见验证一节）。

## 后续接入指南：新增一个平台的 MediaMP mpv 后端

1. 在该平台的 `platformMediampMediaPlayerFactory` actual 里接住 `logSink` 参数，透传给平台工厂。
2. 在平台的 MediaMP 日志回调处调 `logSink.write(rawLevel, prefix, line, instanceHandle)`——`MPVHandle.setLogHandler` 是 mediamp 的公共 API（`MPVLog.kt` 在其 common 代码里），Android 端拿到的是同一套字段与同一套级别编号。**回调线程约束同样适用：只允许非阻塞动作。**
3. 在该平台播放适配器的 load 路径起始处调 `logSink.beginSession(label)`。
4. 宿主入口把已有的 `MpvLogStore` 实例传给该平台工厂。

以上四步全部落在 backend 模块与宿主装配点之内。**日志查看器、数据模型、筛选与树结构、生命周期策略均无需改动。**
