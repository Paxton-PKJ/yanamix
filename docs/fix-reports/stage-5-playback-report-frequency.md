# Fix Report: Stage 5 播放回传频率过快

- 日期: 2026-06-03
- 关联 ADR: `docs/adr/0013-stage-5-service-request-frequency-policy.md`
- 关联 Stage Plan: `docs/stages/stage-5-playback-business-plan.md`

## 背景

Stage 5 已把 fake player 的播放事件接到真实 Emby playback reporter。真实账号测试时观测到回传频率过快，存在触发服务端风控、导致真实账号风险的可能。

当前链路中 fake player 每 250ms 发出一次 `PositionChanged`，`PlayerPlaybackEventBridge` 会直接调用 `PlaybackUseCase.reportProgress`，随后进入 `PlaybackSessionManager.reportProgress` 和 `EmbyPlaybackReporter.reportProgress`，最终发送 `POST /Sessions/Playing/Progress`。

## 触发条件

满足以下条件时会触发本次限制：

- 已创建并 started 的 playback session。
- 播放器持续发送周期性 position / progress 事件。
- 上一次已发送到 datasource reporter 的 periodic progress 距当前时间不足 `PlaybackReportingPolicy.minimumProgressInterval`。

默认策略为 10 秒。该限制只作用于周期性 progress 回传，不作用于 start、stop、completed，也不作用于用户手动 watched / unwatched。

## 目的

- 避免 fake player 或真实播放器的高频 UI / clock 事件直接变成服务端 progress 请求。
- 保护真实账号，避免服务端把异常高频 playback progress 识别为异常客户端行为。
- 在 Stage 5 就建立中央服务端回传策略，避免等到 Stage 6 真实播放器接入后才处理风险。

## 影响范围

- `shared/playback/playback-session`: 中央 progress 限频与可配置策略。
- `shared/data`: `PlaybackUseCase.reportProgress` 透传 progress reason / checkpoint 语义。
- `shared/feature/player`: player event bridge 将周期 position 与 pause checkpoint 区分。
- `datasource/emby`: 不做节流，继续只负责发送被业务层允许的 reporter 请求。

不改变：

- prepare 不触发 start 的既有语义。
- started 立即上报。
- stopped / completed 立即上报最终 position。
- 自然完成只走 `Sessions/Playing/Stopped`，不双写 `PlayedItems`。
- 手动 watched / unwatched 仍由独立 UserData use case 处理。

## 实现方式

- 新增 `PlaybackReportingPolicy`，默认 `minimumProgressInterval = 10.seconds`。
- `DefaultPlaybackSessionManager` 接受 policy 和 clock 注入，测试可使用 fake clock。
- periodic progress 若未达到间隔，返回成功并更新 `lastKnownPosition`，不调用 datasource reporter。
- checkpoint progress 可以绕过周期限制并立即调用 reporter，用于 pause 等关键位置。
- stop / completed 使用最新 `lastKnownPosition` 或调用方传入 position，不受 progress 限制影响。

代码注释需说明 10 秒默认限制来自 2026-06-03 Stage 5 产品安全需求：避免 fake / 真实播放器高频事件导致 Emby progress 请求过快，影响真实账号。

## 测试方式

- `PlaybackSessionManagerTest` 覆盖：
  - started 后 10 秒内 periodic progress 不调用 reporter。
  - 到达 10 秒后 periodic progress 调用 reporter。
  - 10 秒内多次 periodic progress 仍更新最后位置。
  - close / stop 使用最新位置。
  - pause checkpoint 可立即 progress。
  - completed / stopped 不受 progress gate 影响。
  - reporter failure 继续显式暴露，不伪造成成功。
- `PlayerPlaybackEventBridgeTest` 覆盖：
  - fake player 250ms 事件不会直接形成 250ms 服务端 progress。
  - pause 事件会触发 checkpoint progress。
- `RealPlaybackUseCaseTest` 覆盖 progress reason 透传。
- `EmbyPlaybackReporterTest` 保持请求构造验证，不承担节流测试。

## 验证结果

- `.\gradlew.bat :shared:playback:playback-session:allTests :shared:feature:player:allTests :shared:data:allTests :datasource:emby:allTests` 已通过。
- `.\gradlew.bat build` 已通过。
- 构建期间仍出现既有 Skiko 版本不匹配警告，涉及 Compose / Coil 依赖版本；该警告与本次播放回传频率治理无关。

## 请求频率审计

本次同步搜索了 `datasource/emby/src/**`、`shared/data/src/**` 与 `shared/feature/**/src/**` 中的 `delay`、`while`、`timer`、`ticker`、`collect`、`reportProgress` 和 `Sessions/Playing/Progress` 等模式。

审计结论：

- Emby progress HTTP 请求只在 `EmbyPlaybackReporter.reportProgress` 中构造，业务调用统一经 `PlaybackUseCase` / `PlaybackSessionManager`。
- `feature/player` 只把播放器事件翻译为 `PlaybackProgressReason.Periodic` 或 `Checkpoint`，不直接依赖 `playback-session` 或 `datasource/emby`。
- `shared:data` 未出现 Emby endpoint、DTO 或 `X-Emby` header 泄漏。
- 搜索到的 `FakeMediaPlayer.delay(250)` 只保留为 UI / 测试播放器事件频率，不再代表服务端 progress 请求频率。
- 搜索到的 desktop network monitor 轮询属于平台网络状态监测，不是 Emby 服务端请求路径。

## 风险

- 10 秒是本次产品安全默认值，后续若取得 Emby 官方客户端更准确节奏，应更新 ADR 和 policy 默认值。
- 当前 `PlayerEvent` 没有独立 seek 事件，Stage 5 不凭空把所有 `PositionChanged` 当 seek；Stage 6 需要补齐真实播放器 seek / pause / `IsPaused` 映射。
- 如果后续新增后台同步、轮询或批量预取，需要按 ADR-0013 为对应服务端请求补充频率依据，不能复用播放 progress 的 10 秒策略作为万能规则。