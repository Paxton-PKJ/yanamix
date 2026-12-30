# 播放动作失败语义、会话替换与播放器事件模型

<!-- agent-docs {"kind":"decision","status":"accepted","id":"d3cb0e70-606e-4deb-a370-1a83b60f53c8","scope":["architecture/playback","architecture/player-backends"],"sources":["docs/history/archive.md","docs/architecture/playback.md","docs/architecture/player-backends.md","docs/adr/b715d8c3-bf24-47cb-97b8-c07098493c16-windows-mediamp-screenshot-page-lock.md","docs/adr/928e8f54-e731-40d2-aa91-cd4abc010560-mediamp-episode-auto-next.md"],"archived_sources":["docs/work/2676d3de-d2cc-45f5-b5f0-1c8ee4aeaa6f-playback-player-semantics/record.md"]} -->

## 背景与授权

[分支工作记录（归档索引）](../history/archive.md#source-f2693fdceb584246a1f7b696f66c3c7f7d632357)登记了 dev `61a1f934` 全仓只读审查发现的播放链路问题，其中第 1、2 项会改变专题已记录的行为。2026-11-04 用户裁定：经典 mpv（Windows `--wid`）及其独立 overlay 窗口的问题一律忽略，该路径不再维护，但 MediaMP 相关问题不得忽略；其余各项按主代理推荐裁定后直接执行，不启动应用。本决定记录这些裁定，是对 [playback.md](../architecture/playback.md)「单活跃会话……失败不替换」与 [player-backends.md](../architecture/player-backends.md) 统计层「与历史一致走 fail()」两处既有条款的替代。

范围说明：`video-player-backend-mpv` 的 commonMain（`MpvMediaPlayer`/`MpvEventAdapter`/`MpvCapabilities`）同时是 Android 手机与 TV 的唯一播放后端，不属于「经典 mpv」，本决定照常覆盖；`WindowsMpvEngine`、`DesktopPlayerOverlayWindow`、`WindowProc` 不在范围内（记录第 4、7 项）。

## 决定

1. **替换会话时 stop 失败不阻断新会话**（替代「失败不替换」）。`DefaultPlaybackSessionManager.prepare` 对已 started 的旧会话仍先 stop；失败时照样丢弃旧会话、建立新会话，失败原因放进 `PreparedPlaybackSession.replacedSessionStopFailure`，经 `PreparedPlayback` 同名字段交给 `PlayerRoute` 记 Warning。显式 `close()` 失败仍保留会话，下一次替换会再尝试 stop 一次，然后丢弃。理由：旧语义下 stop 一旦持续失败（如 token 已撤销），单例 manager 在进程内永远无法再 prepare，只能重启；丢掉一次 stop 上报的代价远小于此。
2. **动作失败语义**。选轨（音/字幕/视频）、外挂字幕、统计层开关、倍速、seek，以及它们和换源的前置校验（未装载、轨道/源不存在、能力不支持）失败时只返回 `PlayerResult.Failure`，不把公共状态切到 `PlayerState.Error`，不发 `ErrorOccurred`。截图与统计抑制早已如此，本条推广为所有动作。装载、初始化、换源进入重载之后、play/pause/stop、surface 绑定与释放仍是致命失败。引擎在异步路径上发现的同类动作失败（Android 引擎 file-loaded 时外挂字幕、待执行 seek、初始选轨被拒；MediaMP 首帧后 sub-add 被拒）改发新事件 `PlayerEvent.ActionFailed`，UI 作为命令错误提示，bridge 不上报，不作废自动续播资格。理由：`ErrorOccurred` 的既有消费者语义是「致命」——未锁定时用错误页替换视频，route 作废本会话续播；动作失败让正在播放的视频被错误页替换不符合用户预期。
3. **播放器事件模型**。mpv 公共层：引擎事件只有一个收集点，在播放器构造时订阅，映射一次、在状态锁下写一次状态，再发进唯一的事件流；晚订阅者拿到的 replay 只是历史通知，不再改写状态；公共命令经命令锁串行。事件流发射不挂起，以免「命令持锁等慢收集者 / 收集者在回调里等命令锁」成环。MediaMP：release 在 `close()` 之前停掉并等待所有观察协程和增强命令、恢复增强属性，再 close；`transitionTo` 加状态锁，消除命令路径与状态观察协程的并发读改写。
4. **错误页「重试」真正重试**。重试以相同参数重跑媒体生命周期（stop 旧集 → 关旧 bridge → prepare → load）；错误页另加「退出播放」按钮。桌面全屏时错误页没有其他返回路径，重试不再兼任退出后必须单独给出出口。新文案按 `AppDisplayLanguage` 提供；「重试」原文案不变。重试由用户点击触发，不自动重试、不设次数。
5. **PauseCheckpoint 能力位改为 false**（mpv 与 MediaMP）。两后端从不构造该事件，暂停经 `StateChanged→Paused` 上报 checkpoint；实现该事件属新功能，另行设计。
6. **中文脚本偏好排序**。语言匹配从「命中/不命中」改为分档：脚本一致（或双方都无脚本）→ 一方无脚本（chi/zho/zh）→ 简繁互配。简繁互配仍算命中，只排最后，原来能命中的轨道不会变成不命中。resolver 的排序与默认选择、跨服务器质量比较的代表音轨都用同一分档。

暂缓：记录第 9 项（DeviceProfile 的 `IsRequired=false` 因 `encodeDefaults=false` 不发送）需要真实服务器确认缺省值的处理，本次不启动应用，不改。

## 验证与代价

- 先红后绿：新增测试在未改生产代码（`61018e8c`）时 19 项失败、均在目标断言上（不是编译或夹具失败）；守护用例（加载失败仍致命、简繁互配仍命中、非中文别名不变）红绿两态都通过。实施后新增的断言用变异复验：去掉 `replacedSessionStopFailure` 透传、把 `isActionLevel()` 恒置 false、把重试改回 `exitPlayer()`、恢复旧 release 顺序、去掉抽屉索引 `+1`，各自让对应测试在目标断言上变红，恢复后复绿。命令、XML 与补丁见工作记录。
- 代价：mpv 事件流不再背压上游。原冷流会把 route 桥的网络上报延迟一路传回 native 事件循环；现在缓冲随最慢收集者消费释放，收集者长期卡住时内存随事件增长。MediaMP 事件流仍是挂起式 replay=32，「命令持锁时 emit 被慢收集者挂起、该收集者又在回调里等命令锁」的环在本次之前就存在，本次未改，登记为后续风险。
- 未验证：Android 真机（mpv 公共层改动只经 fake engine 测试）；MediaMP 依赖本机素材的 10 项 skip 用例（网络速率、磁盘缓存、增强运行时、流日志归因）；真实服务器上的 stop 失败与重试。
