# ADR 0013: Stage 5 服务端请求频率策略

- 状态: 已接受
- 日期: 2026-06-03
- 相关: `docs/stages/stage-5-playback-business-plan.md`、`docs/protocols/01-emby.md`、ADR-0012、`docs/fix-reports/stage-5-playback-report-frequency.md`

## 背景

Stage 5 已接通 fake player 到 Emby playback reporter 的事件链路：

```text
FakeMediaPlayer PositionChanged
  -> PlayerPlaybackEventBridge
  -> PlaybackUseCase.reportProgress
  -> PlaybackSessionManager.reportProgress
  -> DatasourcePlaybackReporter.reportProgress
  -> Emby POST /Sessions/Playing/Progress
```

真实账号测试时已观测到 fake player 进度回传频率过快，存在触发服务端风控、导致账号风险的可能。当前 fake player 每 250ms 发出一次 `PositionChanged`，而 Stage 5 旧决策只规定“由播放器事件显式触发 progress”，未在服务端回传边界建立中央频率策略。

这不是为了隐藏错误而新增的兜底，而是产品安全需求：所有自动对服务端发起的请求和回传都必须符合正常客户端调用频率，尤其是播放进度回传不得每帧、每秒或按 fake player UI tick 猛发。

## 决策

Stage 5 新增服务端请求频率策略，作为 ADR-0012 中“Stage 5 不固定 progress 上报节奏，留到 Stage 6 决定”的局部替代决策。

所有服务端自动请求必须在对应 Stage Plan、ADR 或协议文档中写明：

- 触发条件。
- 是否允许自动周期触发。
- 频率依据。
- 对用户动作、生命周期关键事件和后台自动行为的区别。

播放会话上报策略如下：

- `reportStart` / `POST /Sessions/Playing`：仅由播放器进入 Playing 的 started 事件触发，立即上报，不做周期节流。
- `reportProgress` / `POST /Sessions/Playing/Progress`：播放中周期性 progress 由 `PlaybackSessionManager` 中央限频，默认最小间隔为 10 秒。
- progress 限频必须做成 `PlaybackReportingPolicy`，由 `DefaultPlaybackSessionManager` 构造参数注入，后续可以按真实客户端证据调整。
- 10 秒内收到的 periodic progress 不调用 datasource reporter，但必须更新内存中的最后播放位置，保证 close、stop、completed 能用最新 position 上报。
- pause checkpoint 可以立即发送一次 progress，用于记录暂停位置；它不替代 stop。
- seek checkpoint 当前不在 Stage 5 凭空识别。原因是 `PlayerEvent` 尚无独立 seek 事件，Stage 6 接真实播放器时再补齐 seek / pause / `IsPaused` 等真实事件映射。
- `reportStop` / `POST /Sessions/Playing/Stopped`：停止、退出、自然完成时立即上报最终 position，不受 progress 限频影响。
- 手动 watched / unwatched 是用户显式动作，仍走独立 UserData use case，不属于播放 progress 周期节流。

本策略放在 `shared/playback/playback-session` 的中央 session manager 中，而不是只放在 `feature/player` 或 `datasource/emby`：

- feature 只负责把播放器事件翻译为业务事件。
- session manager 负责所有播放 session 上报策略，避免后续其他调用方绕过 Player feature 后直接高频回传。
- datasource reporter 只负责发送已被业务层允许的请求，不吞调用、不静默降级。

## 否决的替代方案

1. **只降低 fake player 的 250ms 事件频率**：这会影响 UI 进度体验和测试事件模型，而且无法保护真实播放器或其他调用方。否决。
2. **只在 `PlayerPlaybackEventBridge` 节流**：当前路径能变慢，但 data facade 或后续功能仍可能直接调用 `PlaybackUseCase.reportProgress`。否决。
3. **在 `EmbyPlaybackReporter` 内吞掉高频请求**：datasource 会变成隐式策略层，测试也难以区分“业务允许上报”和“reporter 静默忽略”。否决。
4. **继续等到 Stage 6 再定节奏**：真实账号已观测到风险，Stage 5 fake 链路已经能写入真实 Emby，因此等待 Stage 6 会让当前阶段继续暴露账号风险。否决。
5. **把所有服务端请求都加统一 10 秒节流**：登录、连接测试、搜索、详情、播放协商等不是同类周期回传，请求触发语义不同。统一节流会误伤正常用户动作。否决。

## 后果

正面:

- fake player 仍可用高频 UI tick 驱动播放界面，但不会高频写入真实 Emby progress。
- Stage 5 在接真实播放器前已有中央服务端回传阀门，降低真实账号风险。
- 后续 MediaMP 或其他真实播放器后端的事件频率差异不会直接变成服务端请求频率。
- 所有未来服务端自动请求都需要在文档中说明触发和频率，避免隐性轮询或高频回传。

成本:

- `PlaybackUseCase.reportProgress` 与 `PlaybackSessionManager.reportProgress` 需要扩展 progress reason / checkpoint 语义。
- 单元测试需要注入可控时钟，验证周期 progress、pause checkpoint 和 stop 的区别。
- Stage 6 仍需验证真实播放器事件流，并补齐 seek / pause / `IsPaused` 等真实事件到 reporter 字段的映射。

## 验证

- `.\gradlew.bat :shared:playback:playback-session:allTests`
- `.\gradlew.bat :shared:feature:player:allTests`
- `.\gradlew.bat :shared:data:allTests`
- `.\gradlew.bat :datasource:emby:allTests`
- `.\gradlew.bat build`