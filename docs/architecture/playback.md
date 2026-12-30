# 播放协商、会话与后端边界

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["architecture/playback"],"sources":["docs/adr/0012-stage-5-playback-reporting-and-player-media-contract.md","docs/adr/0013-stage-5-service-request-frequency-policy.md","docs/adr/0015-stage-6-player-profile-and-device-profile-boundary.md","docs/mediamp-mpv/mediamp-integration.md","docs/mediamp-mpv/adr-0003-player-exit-and-details-refresh.md","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealPlaybackUseCase.kt","shared/playback/playback-session/src/commonMain/kotlin/me/paxton/yanamix/playback/session/DefaultPlaybackSessionManager.kt","docs/initial-changes/2026-06-09-default-player-backend-mpv.md","docs/initial-changes/2026-07-21-video-player-backend-mediamp.md","docs/research/desktop-transparent-overlay.md","docs/research/step2-execution-report.md","docs/research/step3-execution-report.md","docs/research/step3-final-report.md","docs/adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md","docs/adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md"]} -->

承接建设期 Stage 5 的播放业务边界、Stage 6 的协商/事件/后端规则，按 `c465bb34` 静态源码校准。旧执行顺序、fake-only 范围、spike 结果和逐版修复留在建设期档案；本页不以旧编译/真机记录证明当前所有平台已验收。

## 责任与协商

- feature/player 经 data 的 PlaybackUseCase 调用播放业务；resolver 只转换 DatasourcePlayback → PlayerMedia，不联网、不读平台存储、不解析 Emby DTO。session manager 管理业务 session，不直接消费 PlayerEvent；事件翻译归 PlayerPlaybackEventBridge。
- video-player-ui 观察和命令传入的 MediaPlayer，不自行创建播放器或依赖具体 backend；PlayerRoute 使用注入的 MediaPlayerFactory 管理实例。播放器状态、播放会话、认证会话是不同身份，不能互相替代。
- 能力链为当前后端 PlayerCapabilities/profile → data mapper → datasource-neutral DatasourcePlaybackProfile → Emby DeviceProfile。datasource-api 不依赖 video-player-api；Emby DTO 不出实现模块。能力不能来自另一后端或尚未接入的平台。
- decode 与 passthrough、可尝试硬解与运行时硬解成功分开；不因不能预判硬解成功就缩窄可解码编码声明。弱设备性能 gating 需独立需求、证据和决策，不能恢复建设期固定 HEVC/4K 禁令或隐藏直连失败转码兜底。
- `prepare` 真实协商并读用户选轨，resolver 保留 URI、delivery、headers、轨道和外挂字幕 URL，创建本地 prepared session，不发送 start。`resume=true` 时 `RealPlaybackUseCase` 优先经 `CachedMediaUserState.selectEffectiveByMediaIds` 读取本地有效进度（覆盖较旧的远端详情位置，并尊重更新的待发 `SetWatched`），再回退详情用户态；PlayerRoute 的显式 startPosition 优先于 resume，随 load 提交，不能恢复“先从零播放再 seek”。
- `resolvePlayback` 也会真实协商；文件固有轨道缓存仅为详情选轨首屏服务，不替代本次 URI、PlaySessionId、delivery。并发调用可经 coordinator 合并；不能把“真实协商”理解为每个重叠调用各发一次 HTTP。
- 详情失败在 resume=true 时会终止当前 prepare；非 resume 的 logo/选集上下文缺失不一定阻止播放，这是当前代码的分支，不泛化为所有错误都可以忽略。

## 文件固有轨道缓存

依据 [ADR-0057](../adr/0057-playback-tracks-intrinsic-cache.md)与 [ADR-0061](../adr/0061-cache-media-aggregate-ownership.md)，在 `d6a16d29` 核对 PlaybackTracksCacheStore、payload/mapper、RealPlaybackUseCase 的 resolve/缓存读入口及详情展示接线：

- 文件 owner 使用 datasource 已提供且非空的 mediaSourceId；不从 PlayerMediaSource.id 的 direct/transcoded 后缀猜身份。同文件优先 direct 变体，没有 direct 才选首个变体；再按变体 id 找 resolver 产物。它是既有选择策略，不证明只剩转码变体时所有展示字段仍严格等于原文件。
- 持久 payload 不含 uri、requiredHttpHeaders、PlaySessionId、delivery、字幕 url、selectedTracks 六类字段，不引入 profile 指纹。缓存还原为只可展示的 CachedPlaybackSource，不伪造空 URI 为可播源；缓存 delivery 是未知，不猜 Direct/Transcoded。
- 非空可映射 source set 在单事务内替换该 server/user/media 的全部文件行并保存 position；没有可证明身份的 source 或全部无法映射时保留旧集合。当前 mapNotNull 可跳过部分缺 ID/映射的 source，余下非空集合仍会替换旧集合，不能把“整套原子写入”说成已证明协议输入完整。
- 任一行版本不匹配或 JSON 解码失败使整次缓存读返回 miss，不返回部分 source set；底层 SQL 错误不由这两种 miss 分支吞掉。缓存读为零网络，未登录仍 Unauthorized，无本地缓存时 NotFound；真正协商是独立入口。
- resolvePlayback 的提交 guard 只保护缓存写入：generation/session 拒绝的 Boolean 当前未转换为调用失败，仍返回已解析的 PlayerMedia。它不同于 CachingMediaRepository.commitOrReject，不能由“拒绝写缓存”推导“不向调用者返回旧解析”。store 的写事务异常记录 Warning、保留本次播放结果，取消原样传播；prepare 不因本规则自动获得同一 single-flight 或缓存写入口。
- 详情 displaySources 在真 sources 非空时选真值，否则用 cachedSources；trackSelectionEnabled 只认真 sources，缓存预览可看不可选。迟到缓存不得覆盖真协商，成功协商清掉 cachedSources；媒体信息栏另受切页动画门控，不能承诺每次首帧都立即组合。

原 ADR 同称“8例”却列出更多用例名称，且明示当时缺 holder/UI/真机验证；本批不修订历史数字、不把静态接线当运行验收。其缺失的旧 ADR-0041 引用仍未定位；不伪造链接。SQL scope 清除包含本表，但 logout 保留缓存；不能把旧“退出服务器”解释成所有登出都删缓存。

## 轨道、headers 与协议身份

- source 的 requiredHttpHeaders 是结构化字段，不塞进展示 metadata；外挂字幕 URL 从 datasource 传递，不在 backend 凭 Emby 记忆拼 endpoint。字段透传测试不等于真实字幕 HTTP 已验收。
- 公共轨道 ID 全程为 datasource ID；mpv ordinal 只在 backend 命令边界转换，不污染 UI、事件或持久偏好。具体映射决定见 [轨道 ID](../adr/0028-stage-6-track-selection-id-unification.md)。
- 持久化 UserTrackSelection 优先于语言/default 自动选择；字幕 null 表示用户主动关闭。无用户选择时，语言命中优先，其次 datasource 默认轨，最后不伪造选中。只有 TracksChanged(origin=User) 回写；System 变化不固化成用户选择。详情目标与选轨规则见 [选轨决定](../adr/0023-stage-8-details-track-selection-and-layout.md)。
- PlaySessionId 与 MediaSourceId 来自本次协商并保存到 session。当前 session manager 在 prepare 时保存 source ID，事件桥忽略 SourceChanged；运行时换 source 后上报身份是否同步更新仍需专项验证，不能承诺已覆盖所有切源情形。
- Emby ticks 转换留在 mapper/reporter，shared 层用 Duration 或明确的毫秒字段。当前 Emby start 请求发送 ItemId、PlaySessionId、MediaSourceId、PositionTicks；progress/stop 另带可选 RunTimeTicks，progress 带 IsPaused。不要从早期“可用时带 duration”推导 start 已发送该字段。

## 上报：业务入口与实际 HTTP 不同

| 事件 | 当前业务路径 |
|---|---|
| Playing | bridge 调 reportStarted；session reporter 成功才记 started，prepare/load 不直接上报 start |
| PositionChanged | 播放已到达 Playing 后产生 Periodic；中央 policy 默认最小间隔 10 秒，间隔内仍更新最后位置 |
| Pause / PauseCheckpoint / SeekCompleted | Checkpoint；暂停带 isPaused=true，seek 带 false；相同 position/reason/isPaused 的重复 checkpoint 可去重 |
| Stopped / Completed | 具备本地播放活动（`started || progressed`）的 session 经 `PlaybackStopSink` 本地持久化入队 `ReportStop`（`Stopped` 入队即成功；`Completed` 另需等待服务端确认成功才放行自动续播，离线/阻塞/退避立即失败）；无本地播放活动时清本地状态，并返回已记录的 startFailure（没有该错误才成功），不自动标记 watched |
| 直接 close / prepare 替换 | 具备本地播放活动（`started || progressed`）时仅本地入队 `ReportStop`（不等待远端 HTTP）；无播放活动时直接清理并成功，即使记录过 startFailure。不能与 Stopped/Completed 的返回语义混同 |

- 10 秒是 ADR-0013 基于真实账号高频上报风险接受的既有可注入 PlaybackReportingPolicy，不是全局 HTTP 限频或本次新增限制；不限制登录、搜索、协商，也不替代同步器自己的发送规则。
- **生产 progress 已走本地队列**：DataModule 注入 PlaybackProgressSink → PendingOperationStore.enqueueProgress，成功表示本地意图已接纳，不表示 HTTP 成功。无 sink 的测试/其他装配才直接调用 reporter；不要照旧 ADR 图把所有 progress 都画成同步 HTTP。
- 进度队列保留报告产生时的可空 `PlaySessionId`、`MediaSourceId`，补发原样传给 reporter，与该报告的位置/暂停态属于同一快照；不从后来活跃的播放会话借用 ID。旧载荷缺字段仍解为 null，不伪造身份。该传递保证不代表历史播放会话在服务器端永不失效，远端拒绝仍按既有失败规则处理。依据见 [Genshin 进度上报修复记录（归档索引）](../history/archive.md#source-0cac496f9ac1b2ed3a39cd5b3ef1edc6008fce61)。
- Pending 进度合并取得新 id，Failed 手动重试保留原 id；Progress/Watched 先后与显式 null 归[本地意图顺序](../development/data/local-membership.md)，不在播放器层另维护覆盖副本，也不把合并测试的样本数迁成播放上限。
- **生产 stop 已纳入本地写队列**（2026-12-30 起替代旧「stop 仅直连 reporter」条款，见[统一停止上报决定](../adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md)）：`start` 仍直连 reporter，但 `stop` 经 `DataModule` 注入两阶段 `PlaybackStopSink`（`PendingOperationStore.enqueueStop` + `PendingOperationSynchronizer.awaitStopConfirmation`）。每次会话生成独立的 UUID `clientPlaybackSessionId`（仅用于本机同会话清理与确认关联，绝不冒充 Emby `playSessionId`）。用户退出/手动切集/手动停止仅等本地入队，自然完成（`reportCompleted`）在本地入队后继续等待服务端确认（离线/Blocked/退避/Failed 立即失败）。bridge 记住 playingObserved，start 失败后若产生了实际本地播放进度（`progressed=true`），停止同样入队 `ReportStop`；队列持久化、合并、阻塞与后续发送归 [本地成员与意图](../development/data/local-membership.md) 和 [写队列决定](../history/legacy/adr/0068-local-first-write-queue-and-overlay.md)。
- 自然完成只走 stop，不再额外调用 PlayedItems；手动 watched/unwatched/favorite 是独立 data 动作，不要求活跃 PlaybackSessionRef。旧“收藏推迟到 Stage 8”只是历史范围，不是现行禁令。
- 默认 session manager 为单活跃会话；新 prepare 会先关闭旧已 started 会话，旧仅 prepared 状态无需远端 stop。**stop 失败也丢弃旧会话、照常建立新会话**，失败原因经 `PreparedPlaybackSession`/`PreparedPlayback.replacedSessionStopFailure` 交给 `PlayerRoute` 记 Warning；显式 `close()` 失败仍保留会话，下一次替换再尝试 stop 一次后丢弃。2026-11-04 起替代原「失败不替换」：旧语义下 stop 持续失败（如 token 已撤销）会让单例 manager 在进程内永远无法再 prepare，见[决定 d3cb0e70](../adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md)。该类可变状态没有自行建立并发互斥，本轮不宣称任意并发调用安全。

2026-10-02 校准（`a19b6c9a`）：原表将 Stopped/Completed/close 合在一起，遗漏了 startFailure 分支，现按 DefaultPlaybackSessionManager 与 PlayerPlaybackEventBridge 分开。bridge 在观察 Playing 后允许进度入队，不要求 start HTTP 已成功；但 bridge.close 直接委托 use case.close，最终走 manager.close，不能据旧 P4e 的“终态失败”概括保证关闭路径也暴露保存的 start 错误。这一目标/路径差异保留为专项验证点，本批不改代码或宣称真实退出已验。

## 退出、换集与资源释放

- Player 为标签栈之外的覆盖层；换集原地替换 overlay 参数，保留 player/surface/全屏实例，再结束旧 session 并 prepare/load 新媒体。不能将换集等同于创建新窗口/后端实例。
- 自动续播（[ADR 928e8f54](../adr/928e8f54-e731-40d2-aa91-cd4abc010560-mediamp-episode-auto-next.md)）：`PlayerRoute` 的事件采集协程**仅**在 `PlayerEvent.PlaybackCompleted`（MediaMP 自然 `MediaEnded`）经当前会话 bridge **上报成功后**，经 `PlayerAutoNextController` 判定是否为**当前会话 + 当前集 + 本会话已激活 + 未认领 + 有同剧 next**；是则以 `MediaRef(当前 serverId, MediaId(next.id))` 走与手动切集**同一** `onPlayEpisode` 入口原地换集，保留锁态/全屏。**不**由 `StateChanged` 的 Completed/Stopped/Error/Buffering 推断；stop(切集/退出)/seek/失败不误跳；电影/缺上下文/最后一集/未注入回调不动作。跨 await 用实时 `mediaRef`/`onPlayEpisode`/`isExiting` 快照与 bridge 身份比对拒绝旧会话迟到结果；首次接受即同步闩住本会话去重。自动续播**不读锁态**——锁定 UI 门控不得门控播放业务事件。
- 自动续播的**会话激活与按状态作废**（审查修订 T7）：本场会话在 `prepare` 成功、新 bridge 建立时以 `beginSession` 登记为**待激活（pending）**；只有采集器观测到**本会话自身的 `StateChanged→Playing`**（`markPlaying`）才激活它，`claimCompletion` 对 pending 一律返回 null。**已激活**会话收到自身终态（`StateChanged→Stopped/Error/Released` / `ErrorOccurred`）时按身份作废（`invalidateActiveSession(identity)`；`Completed` **不**作废——那正是要放行的一种终态），此后迟到的 `PlaybackCompleted` 不得重启续播。**pending 不因先于自身 Playing 的旧终态而丢失**：换集时 `stop()` 的 `Stopped` 若因 `prepare` 命中缓存/立即返回而被采集器归属到刚建立的新 bridge，该新会话仍是 pending，此作废是 no-op——否则一次快速 prepare 就会掐死新集续播。本集 `load` 失败与完成**上报失败**改用**无条件** `invalidateSession(identity)`（当前会话自身的确定性失败，即便仍 pending 也作废，且不得被随后的 Playback 复活）；换集/退出/新建媒体生命周期用无条件 `invalidate()`。作废一律按 bridge 身份而非无条件清空，故旧会话迟到的结果绝不误伤此后新建的会话。已知边界：`PlayerEvent` 不带 media/会话身份，一轮上报在途（采集器挂在 `onEvent`）期间发生的切集/停止，其迟到事件由采集器按**处理时**的当前 bridge 归属；该身份归属边界沿用既有「事件无媒体身份」限制，本实现以会话代际 + 激活态保护已验证路径，不改后端公共事件模型。
- 错误页「重试」以相同参数重跑媒体生命周期（stop 旧集 → 关旧 bridge → prepare → load），复用同一播放器实例；错误页另有「退出播放」。用户点击才重试，不自动重试、不设次数。重试读取进入时的 resume/startPosition 参数，不从失败前的播放位置续接。2026-11-04 起替代原「重试即退出」，见[决定 d3cb0e70](../adr/d3cb0e70-606e-4deb-a370-1a83b60f53c8-playback-action-failure-and-session-replacement.md)。
- 退出先响应导航，不等待 stop HTTP 才开始动画；PlayerRoute 的 `finally` 在 `NonCancellable` 中执行 `bridge.close` 与 `player.release`，并用独立 `try/catch/finally` 保护 `bridge.close()`，确保即便关闭抛出未映射异常，`activePlayer.release()` 与诊断回调也始终执行（2026-12-30 起替代旧「未包独立 try/finally」边界，见[统一停止上报决定](../adr/ba067df7-ee21-4dcd-ac41-b4949024a801-unified-playback-stop-reporting-and-persistence.md)）。`PlayerPlaybackEventBridge` 分离了本地终态锁与状态锁，确保 `reportCompleted` 等待远端确认期间绝不阻塞 `close()`/`reportStopped()`。该不可取消清理区间仍仅限退出收尾与本地入队，不推广为整个播放/网络请求都不可取消。
- 返回详情保留可读 Content，刷新与错误遵守当前请求/本地用户态契约；旧“必须重读服务器才是真实用户态”的绝对句不覆盖本地意图权威。
- 当前 Emby reporter.stop 只发送 Sessions/Playing/Stopped。静态检索 datasource/emby 未发现 ActiveEncodings 调用；本地 native release、业务 stop 请求和服务端转码资源实际释放是三件事。HLS 跨未转码区 seek 与 ActiveEncodings 调用顺序仍待真实证据，不因旧 P0 表就声称已实现自动重新协商/释放。

## 后端、surface 与许可

- [统一播放器后端决定](../adr/822701f8-ee64-44fa-8934-ef0e9ee45cbb-mediamp-platform-players.md)取代早期双后端选择策略。Windows 使用 MediaMP mpv 主窗口画布，Android 手机和 TV 使用 MediaMP ExoPlayer。各端按实际实例的解码、字幕及网络能力协商。Android 不能沿用 Windows 的解码声明。
- MediaMP 版本、线程、窗口和缓存细则见[播放器后端](player-backends.md)。桌面缓存与引擎配置由新实例读取。原生子窗口、播放器选择器和调试覆盖已经移除，下文涉及这些实现的说明仅适用于相应历史版本。
- backend-neutral surface carrier 可以在平台 source set 表达 Android Surface / Desktop 宿主，不暴露后端句柄。UI 创建 host、backend 适配渲染目标；render context、事件循环、UI collector 的线程与生命周期必须明确，不在 native 回调中阻塞网络上报。
- 经典 mpv Windows 的 wid 必须在 initialize 前设置，并绑定可见、有效尺寸的宿主；对应早期黑屏/重绑经验保留在 [Stage 6 档案](../stages/stage-6-mpv-player-backend-plan.md) 和所引报告，不套用到 ComposeCanvas 路径。
- 本分支MediaMP已升级0.5.1，Windows平台runtime的POM声明与0.3.0历史GPL声明分别适用对应制品；经典mpv仍为另一来源，不互相借许可背书。实际包已核，完整分发材料尚缺，见[播放器后端](player-backends.md)及[升级决定](../adr/cb38c635-62a3-4062-97c3-bcde345b065a-mediamp-0-5-1-windows-upgrade.md)。原生zip/runtime缺失必须报告，禁止从另一个worktree猜取不同版本替代。

## 播放器呈现与窗口历史来源裁定

2026-10-03以`aa0b4678`核六任务目录37材料、九报告全文及列明源码/断言。MediaMP的ComposeCanvas与经典mpv的DesktopChildWindow/owned overlay是两条路径；七月0.2.0研究、现行0.3.0与占位平台分别记录，不用旧Stage/PLAN完成描述重新启动流程。当前资料归属见[播放器后端](player-backends.md)、[弹窗](../development/ui/dialogs.md)、[日志](../development/logging.md)及[质量](../development/quality.md)。未运行播放、原生窗口、真实字幕、画质或性能。

### 入口、退出与保持唤醒

- PlayerRoute在create/prepare尚无media时显示本地化LoadingState；media发布后进入VideoPlayerUi，ComposeCanvas以首帧布尔遮住旧纹理并把首帧前buffering投影为true。Playing/Ready不是像素已呈现的证明，首次prepare、换集网络窗口和后端首帧各有不同门控，不恢复只看Loading的旧遮罩。
- 宿主按activeBackend下发retainPlayerContentOnExit；MediaMP退出捕获route，AnimatedVisibility真正idle且不可见才finishExit，PlayerRoute以isExiting阻止新prepare并对Playing/Buffering调用pause保持末帧；经典native路径不保留route，以黑块完成剩余容器动画。旧局部ADR-0003“退出均黑块”与后来MediaMP保内容不同，原文不整体撤回。保留route、pause成功、实际末帧、surface ring存活与finally释放分层，不由六纯状态/颜色例或Fake暂停例证明整个动画时序/单次调用/快速再进入已验。
- 关闭网络不是导航前置；真实释放仍按前述finally顺序，不能沿旧“严格执行”KDoc宣称任意throw均release必达。MediaMP release当前先close上游再restore增强，之后才取消scope；这些步骤的失败与native后台拆除未完成不能合称“无泄漏”。本批仅记录，不重排释放链。
- KeepScreenAwake在UI消费枚举Playing或Buffering；Windows effect申请/撤销线程电源请求，返回值未检查；Android绑定LocalView并在dispose设false，不保留原值或合并其他请求。共用状态门控不证明系统已接受、跨线程始终成对或所有暂停/缓冲组合必关闭；MediaMP三轴折叠可把缓冲置为Buffering。两平台实际空闲/锁屏/View替换仍沿[原报告](../fix-reports/player-keep-screen-awake.md)待验，未新增权限或计时阈值。

### 经典Windows mpv与透明overlay

依据[页面区域报告](../fix-reports/stage-8-player-inline-page-region.md)、[resize报告](../fix-reports/overlay-resize-windows.md)、[AltSnap报告](../fix-reports/overlay-altsnap-passthrough-redirect.md)和[全屏报告](../fix-reports/stage-6-fullscreen-enter-no-flash-no-white.md)：

- 源HWND矩形曾被主窗口客户区PlayerContentBounds替代；现码Compose更新保存lastBounds，native WINDOWPOS直接用GetClientRect+ClientToScreen，modal拖边冻结起始内容偏移、结束再由relayout纠正断点变化。恢复消息走scheduleSync合并，不能照旧描述把所有native事件都称下一EDT轮合并；native回调是AWT-Windows工具线程，非EDT。不同消息路径和坐标原点须明确，不推广为所有DPI/窗口的逐帧一致。
- 当前预扩HWND/scene与实际viewport分开，枚举最大单屏work area，失败沿原用户批准的2560×1440后备。region裁真实viewport并让出系统DPI边缘，Canvas也让出对应边缘，页面色填interop边带、视频Canvas保持黑。overlay region失败会使sync失败/隐藏；Canvas几何无可用region时直接不更新、创建/应用失败记录，不能沿报告“与overlay一致”保证两层同样隐藏/恢复。首次创建、重建/最小化、全屏退出重新裁剪各需实际运行证据。
- AltSnap旧WS_EX_TRANSPARENT、v2否决+异步回写及反推边距已被后续反证替代；现码移动用净delta，缩放以可见viewport的3×3锁边和光标相对起点位移驱动owner，缩放帧主动重贴位置/region。disabled/isDragging先排全屏转换和普通主窗拖动；这些信号不构成全部同步方法的统一互斥，Volatile深度guard也不是原子锁。保留递归寄生帧、预扩大rect误判和v6编译被用户中断的原时点，不用后来pure helper存在补旧GUI验收。
- 当前WindowProc/Sync已无旧修饰键检测隐藏和resize边缘强制隐藏，16ms timer只在externalDragActive期间观测鼠标释放，close在EDT停止。旧resize报告末尾“保留快捷键隐藏”是后续AltSnap重构前范围，不作为当前规则或新增轮询授权；正尺寸/无缩放边界与失败超时分开。
- syncOverlayBounds的true主要表示Native定位/region路径推进，scene bridge不可用时仍可返回true，未由Boolean证明Compose/Skiko重绘成功。一般拖边预扩策略与FullscreenTransition里的forceOverlayComposeResize/内部反射是不同路径，不把旧“禁止普通动态扩容”解释成当前全程序没有resize反射；probe装置仍存在，旧删除/上报upstream建议不授权清理或发消息。
- 经典全屏隐藏→改样式/reparent→定位→显示是同步调用序列，不由此证明Win32事务原子、每个调用成功或仅合成一帧；旧黑刷/vid/notify尝试被证伪，首帧遮罩后来扩为窗口化和全屏共用。Canvas挂载/卸载interop洞一帧白闪是原已知限制，与稳定加载期遮罩不同，不恢复常驻SwingPanel或探针方案。
- HWND重绑且VO缺失的重选只属经典Windows；当前非首次换HWND、有currentLoad、vo-configured非yes才写vid，优先当前vid、选择/唯一轨再auto。一个RecordingNativeApi测试模拟111→222且固定vo=no、断言最后wid/vid；不证明真实有声黑屏已修、全部排除分支或MediaMP也需要该恢复。overlay logo当前仍96×200dp allowance/Fit，竖/横/方比例的原人工三项未本批关闭，不自动裁剪或读取图片比例。

## 协商、选轨与上报报告的后续校准

2026-10-03以`49ed7ce5`审定播放链路九份报告、四份MediaMP局部报告和缓存调查，共14份历史来源。原测试/运行记录仍保留其版本，不恢复Stage执行顺序；交互细则归[UI通用约束](../development/ui/common.md)，缓存和MediaMP事件差异归[播放器后端](player-backends.md)，Popup坐标归[弹窗](../development/ui/dialogs.md)。

- Emby PlaybackInfo的body和query都写`MaxStreamingBitrate=Long.MAX_VALUE`（9223372036854775807），表示此请求不施加实际客户端码率上限；不保证服务端一定返回direct、PGS一定可见或弱设备必能解码。旧报告的9.6Mbps转码/无字幕观察与高概率归因保留为当时证据，MockEngine URL/JSON断言只验证请求构造与返回映射，不是全部服务端版本的兼容证明。
- 语言摘要由共用formatter按language/title信号生成，中文展示`zh-Hans`/`zh-Hant`，可组合识别出的语言；泛中文缺少精确信息时显示Hans是既有展示策略，不把启发式标签当作文件真实文字认证。resolver仍按用户选择→语言偏好→首个默认轨→不伪造选择；语言偏好按 `languagePreferenceRank` 分档：脚本一致（或双方都无脚本）→ 一方无脚本（chi/zho/zh）→ 简繁互配（仍命中，排最后），档内保持轨道顺序，排序、默认选择与跨服务器代表音轨同一分档（2026-11-04，修复偏好简体时选中繁体轨）；无偏好命中且无默认时，对应选中trackId为null不等于命令强制关闭所有轨道，MediaMP预加载的未选轨仍会写mpv `auto`，显式关字幕的映射须按具体路径核对。
- 六月限频报告描述的progress同步HTTP链已经被生产本地队列装配替代；默认10秒控制业务progress接纳节奏，成功enqueue才更新时间/元组，不证明HTTP发出或服务器成功。checkpoint绕过时间门，但只与最近一次成功progress的position/reason/isPaused元组比较；不是永久记录所有历史checkpoint。失败不更新成功标记，后续调用可再尝试，不等于存在自动重试循环。
- 重复start只有started=true才直接成功，且不覆盖较新的位置；start失败仍可由后续Playing再尝试。stop/close去重只记一个lastClosedSessionRef，不能保证任意旧session跨多个关闭后仍成功。manager没有自行建立并发互斥，顺序fake用例不证明多个collector并发只发一次；bridge提前设置terminalReported的失败边界继续按前述退出条款记录。
- SeekCompleted和PauseCheckpoint在公共事件、bridge和UI消费者中已有显式分支，分别带false/true的isPaused进入checkpoint。当前 mpv 与 MediaMP 后端都不构造 PauseCheckpoint，2026-11-04 起两者能力位 `supportsPauseCheckpoint=false`；暂停的 checkpoint 来自 `StateChanged→Paused`。旧桌面编译失败及后来进入运行态、手动中断常驻进程保留；静态穷尽分支与事件注入测试不证明真实后端所有边沿/实际HTTP或当前desktop run已重验。新增sealed事件仍需检查实际消费者，不用默认分支吞语义。

关联ADR仅审阅列明条款，不整体结案；详情dirty返回遵守现有[请求所有权](../development/ui/request-ownership.md)与本地用户态契约，不新增另一套刷新规范。源材料与读取范围见迁移映射`playback-chain-interaction-cache-v1`。

## 原生来源与完整决定的B4收口

2026-10-04在`a49bfae6`完成剩余播放器/MediaMP决定及两原生研究的资料裁定；逐文件去向和旧编号见[审计附件（归档索引）](../history/archive.md#source-ad288b78c15cf70173226505de16576d099632b6)。旧spike、后端默认、全屏/退出与线程/许可各保留自己的版本；这次完整来源审定不把历史Stage门禁重新启用，也不关闭前述实现差异。

[原生验证报告](../spikes/stage-6.1-libmpv-native-render-validation.md)的Windows top-level HWND和Android临时JNI不是现生产canvas/ComposeCanvas；armv7附件列出不代表该设备覆盖。Android30s从Activity启动、Windows30s从vo-configured后首time-pos计，两者只属原harness。Windows SDR选项接受后video-out仍bt2020/pq，原文已限定参数接受/播放链通过；不将其补成输出色彩认证。PGS轨选中、code=-5未接受与GL/LittleCMS观察、前轮HTTPS/d3d11失败均原样保留，本批不读取原zip/DLL/APK或日志，不跑native。

MediaMP能力申报不先于实际runtime；固定runtime matrix断言和真实媒体样本、设备硬解、字幕HTTP及许可分发分层，详见[能力清单](player-capabilities.md)与[集成说明](../mediamp-mpv/mediamp-integration.md)。B4完成只是资料关系收口，原§验证/Follow-up未验项不转成当前已通过或新执行清单。

## 验证边界

### 透明overlay早期研究与交付的归属

2026-10-03在`07c54f4c`全文审定六份透明overlay研究/Step 1–3记录。原GO只是当时允许继续实施，Step 3 v1.1已将“最终完成”限定为源码接线，不是当前流程门禁或真实桌面验收。六份历史正文、未勾项、强结论与修订并列保留，不恢复Step 4–8或早期fallback路线。

- Step 2纯UI提取原则仍有效，当前PlayerOverlayContent不持MediaPlayer，状态/轨道/source/错误/设备能力与回调来自上层。旧示例本身已经使用PlayerState，不编造“旧paused Boolean被替代”历史；progress的isPaused是另一契约。Android SurfaceView、MediaMP同窗ComposeCanvas和经典mpv child-window/owned overlay分流，不恢复旧桌面0.45权重分栏。
- owner找不到时当前走inline banner/控件兼容路径，不表示独立透明窗已成功；找到owner、composition挂载、surface绑定、首帧、控件可见性与Windows焦点/z-order各有不同证据。旧按Playing/Paused创建、Stopped立刻销毁的Superseded示例不覆盖现参数/route/渲染路径生命周期。
- classic安装在EDT保存原owner/ownerProc/overlayProc和callback强引用，设置NOACTIVATE后同步；release按当前安装对象依次停止sync和恢复指针/owner。native设置多处未核返回，close缺独立try/finally，sync.close只停Timer，不主动撤销此前排入的invokeLater或建立disposed token；不能据DisposableEffect保证任意失败均完整恢复/零泄漏。以上只静态登记，未运行销毁/异常交错。
- 旧全owner客户区与DeferWindowPos单窗更新已被页面内容bounds、Native客户区同步、预扩/region和外部拖动协议扩展；native WINDOWPOS直接同步与restored的EDT合并分流仍按前节，不恢复“所有窗口操作/回调自然EDT”或旧WM_ACTIVATE路径。模型/辅助API存在不证明整窗批次原子、合成帧数下降或真实无闪烁。

共享控件细则见[UI通用](../development/ui/common.md)，热区/线程与Probe命题见[平台专题](platform-capabilities.md)，证据层级见[质量规范](../development/quality.md)。原MediaMP集成及关联ADR只条款，不整体结案。

2026-10-03在`756257a4`审定六月mpv默认与七月MediaMP并存提案后：旧Android/Windows/Linux统一真实后端目标不作全平台实现证明；当前两Android入口装配经典mpv，Windows可选两个后端，MediaMP非Windows/Android仍是占位。下次进入生效、调试覆盖优先和render path分流沿前述专题，不用六月默认声明覆盖当前桌面默认MediaMP。

SettingsDrivenMediaPlayerFactory实际在委托createPlayer之前置playerCreated、choiceForCapabilities并调用onBackendActivated；因此固定选择也可能反映最近一次创建尝试，失败没有在该处回滚。这与“成功创建实例后才固定”的强概括不同，Koin eager登记测试不启动容器，不证明创建成功/失败选择恢复、所有协商能力时序或native播放。API/vendor依赖和提案内“全部上层不动”差异只维护在[模块专题](modules.md)，本批不修改工厂、默认值或恢复路径。

修改播放时至少覆盖 resolver 的 headers/轨道身份/空 source、prepare 不 start、周期限频与 checkpoint、生产 progress sink、start 失败后本地意图、终态错误与取消、原地换集、退出释放及 source/session ID；平台渲染、真实鉴权字幕、HLS seek、转码释放和分发许可须独立验证。fake engine/MockEngine 通过不代表这些真实场景通过。

本批完整阅读 resolver、session manager/API、RealPlaybackUseCase、PlayerPlaybackEventBridge、EmbyPlaybackReporter；定向核对 DataModule 和 PlayerRoute。未运行应用测试、Gradle、真实服务或 native 播放；不据此承诺已解决列出的实现差异。
