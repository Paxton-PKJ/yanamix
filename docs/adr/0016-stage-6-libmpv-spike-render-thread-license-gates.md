# ADR 0016: Stage 6 libmpv 原生接入 Spike、渲染线程与发布许可门禁

- 状态: 已接受
- 日期: 2026-06-09
- 相关: ADR-0014、ADR-0015、`docs/stages/stage-6-mpv-player-backend-plan.md`、`docs/protocols/01-emby.md`

## 背景

Stage 6 已决定用 `video-player-backend-mpv` 替代 MediaMP 默认后端。原计划把 libmpv 原生接入、平台分发、Compose 渲染嵌入、事件桥接与 license 影响放在普通实现批次内，但这些问题实际上是 Stage 6 最大的不确定性：

- Android 需要按 ABI 交付 libmpv 及其 ffmpeg 等 native 依赖，并经 JNI 接入 KMP 模块。
- Desktop 的 Compose Desktop 基于 Skia，不能假设天然存在可交给 mpv 的原生 video surface；Stage 6 当前已选择并验证 SwingPanel/AWT heavyweight child window + `--wid` 嵌入，libmpv render API 不作为当前 Windows 生产路径。
- libmpv 有事件循环、wakeup callback 与 render context 线程要求，事件桥到 coroutine / Flow 与渲染线程隔离处理不当会成为崩溃源。
- libmpv / ffmpeg / x264 / x265 的构建配置可能让整体发布落入 GPL 约束，license 不是实现末尾的记录项，而是发布门禁。

如果先定公共 capability / surface / event 契约，再发现 libmpv 渲染和线程模型不匹配，`video-player-api` 和 `video-player-ui` 会被迫返工。

## 决策

Stage 6 在 `video-player-api` 契约定型前，先执行一次最小 libmpv 原生接入 spike。该 spike 是 Stage 6 的前置门禁，不是可选探索：

- Desktop 任选 Windows 或 Linux 一端，验证 libmpv 能初始化、渲染至少一帧，并播放一条 Emby direct URL 与一条 HLS transcode URL。
- Android 至少一台真实设备，验证对应 ABI 的 libmpv native 依赖能加载、渲染至少一帧，并播放同样类型的 Emby direct / HLS transcode。
- spike 必须验证 `PlayerMediaSource.requiredHttpHeaders` 等价 header 能进入视频请求；外挂字幕若使用 `sub-add` 或等价方式，也必须验证字幕请求携带同一鉴权 header 或记录明确缺口。
- spike 输出必须记录：native 依赖来源、ABI / OS、渲染路径、线程模型、事件模型、headers 行为、HLS seek 行为、license 观察与阻塞点。

spike 结束后必须形成 go / no-go 决策，不能只“记录阻塞”后继续按原计划推进：

- **Go**：Android 与至少一端 desktop 完成首帧、direct、HLS、headers、线程和 license 基础验证，且另一端 desktop 没有已知不可解 blocker。进入契约定型。
- **Change render path**：若 Windows `--wid` 渲染路径失败，但 native loading、headers 和播放链路成立，必须重新记录可行 surface 方案，并先更新 ADR / Stage Plan 后再定 `PlayerSurface` 契约。
- **Platform blocker**：若 Android、Windows 或 Linux 任一目标端存在 native 分发、渲染嵌入或线程模型硬阻塞，不得把“记录阻塞”当作 Stage 6 通过。需要先修复 blocker；若要把该端移出 Stage 6 必过范围，必须新建 Stage Change Proposal 并请求用户确认。
- **Backend re-evaluation**：若 libmpv 在两类平台均无法在可接受实现复杂度内完成渲染与播放闭环，必须创建新的 Stage Change Proposal，比较 mpv、VLC、Media3 或分平台后端方案，不能继续按 `video-player-backend-mpv` 默默推进。

spike 代码处置规则：

- spike 代码默认是一次性探路代码，不能直接沉淀为生产 `video-player-backend-mpv` 实现。
- 若要复用 spike 中的任意代码，必须先按生产边界重写或评审：mpv 类型不得外泄，backend 外不得出现 mpv import，线程和资源释放规则必须进入正式实现测试。
- spike 结论必须沉淀到 spike report / Stage Plan / ADR；生产 backend 基于定型后的 `video-player-api` 契约实现。

Stage 6 的契约定型以 spike 结果为输入：

- `PlayerSurface` / surface carrier 不在不了解渲染路径前定死；Stage 6 当前 Windows 主路径是 AWT heavyweight child window + `--wid`，Android 主路径是 Java `Surface` `--wid`。
- `MpvEventAdapter` 必须明确 libmpv event loop / wakeup callback 到 coroutine / Flow 的线程桥接规则。
- render context 调用必须限定在持有 GL/render context 的线程上；UI 主线程、mpv event 线程、渲染线程之间的职责必须记录。
- Windows 与 Linux 不再默认“先共享 desktopMain 后续再拆”；native library loading、窗口句柄、WGL/GLX/EGL 或 AWT heavyweight 行为一旦不同，就在 backend-mpv 内部建立 OS strategy。

播放器能力声明中的硬解语义：

- DeviceProfile 的编码声明表示“当前后端能 decode”，软解和硬解都算；不得把硬解是否成功作为 PlaybackInfo 前的 direct play 能力门槛。
- mpv 运行时 hwdec 失败后回到软解属于播放器内部行为，不应导致 DeviceProfile 在同一次 PlaybackInfo 前保守缩窄到转码。
- 若未来要为弱设备做性能 gating，例如 4K HEVC 10bit 软解不可用时宁可请求转码，必须另行建模设备/平台档位、评估时点和粒度。该策略不属于 Stage 6 P0，不能以脆弱的播放前 runtime probe 影响通用 decode profile。

Stage 6 的 Emby DeviceProfile mapper 必须避免多余转码：

- `SubtitleProfile` 的 delivery method 必须与真实 pipeline 一致。Stage 6 mpv profile 必须为 Emby 字幕矩阵声明 libmpv 原生渲染，不得以服务端烧录或字幕转码作为修复路径。
- 音频能力不能只声明 AAC / MP3 / AC3 / EAC3。mpv 软解能力覆盖 DTS、FLAC、Opus、Vorbis 等常见格式时，DeviceProfile 应按真实解码能力声明，直通能力另行建模，不把“不能 passthrough”误写成“不能 decode”。
- DeviceProfile 必须包含 TranscodingProfiles 与带条件的 CodecProfiles，不能只写 DirectPlayProfiles。

Stage 6 不能假设 HLS/transcode seek 对 mpv 透明可用：

- 转码流 seek 需要作为独立路径验证。若 Emby 需要重新以 `startTimeTicks` 或等价参数协商新的 `TranscodingUrl`，则 `seek` 必须触发 datasource / playback 协商路径，而不是只向 mpv 发本地 seek 命令。
- `reportStopped` 与 `DELETE /Videos/ActiveEncodings` 的顺序、幂等性和参数来源必须核对；Emby stop 上报可能已经释放转码，显式 DELETE 只能作为已记录依据的补充清理路径。
- mpv 秒 double 与 Emby ticks 的转换和取整必须在 mapper / adapter 中集中测试，避免 resume/progress 漂移。

Stage 6 必须在进入后端主体实现前完成 license 决策：

- 明确使用预编译 libmpv 还是自编 libmpv / ffmpeg。
- 明确 LGPL-only 构建是否可行；若采用 GPL 构建，必须记录对 Yanamix 发布形态、源码开放策略和分发包的影响。
- license 决策未完成时，不得把 Stage 6 标记为可发布完成。

## 否决的替代方案

1. **先定契约，再按契约写 mpv 后端**：会在不了解 libmpv surface、线程和事件模型时抽象公共 API，返工风险高。否决。
2. **把 native 分发与 license 放到实现末尾记录**：license 可能直接卡发布，native 分发可能决定模块结构和 CI 产物。否决。
3. **只用 fake mpv engine 覆盖大部分风险**：fake engine 能验证命令适配，但不能证明 surface、GL/render thread、native loader、ABI、headers 与真实 HLS 行为。否决。
4. **Linux / Windows 默认共用 desktopMain 到后期再拆**：普通 Kotlin 代码可以共享，但 native library loading 与渲染句柄差异很可能立即出现。否决作为默认假设。

## 后果

正面:

- 先暴露 libmpv 原生接入、渲染嵌入、线程和 license 风险，降低 Stage 6 后段返工概率。
- `video-player-api` 的 surface / capability / event 契约能建立在真实 mpv 约束上。
- Emby DeviceProfile 更不容易因为字幕或音频能力声明过窄而触发不必要转码。

成本:

- Stage 6 第一批任务需要真实 Android 设备和至少一个 desktop OS 环境，不能只在 common tests 中推进。
- spike 代码可能是 throwaway，不应直接沉淀为生产实现；但 spike 结论必须沉淀进 Stage Plan / ADR / implementation notes。
- go/no-go 规则可能要求额外 spike 或 Stage Change Proposal；这是为了在低成本阶段暴露硬阻塞，而不是把阻塞带进生产实现。
- license 决策可能要求调整 native dependency 来源或构建方式。

## 验证

Stage 6 实现时至少验证：

- spike report 记录 Android 与一端 desktop 的 libmpv 初始化、渲染首帧、headers、direct URL、HLS transcode 与 native dependency 来源。
- spike report 包含 go/no-go 决策、阻塞分类、采用的渲染路径、被放弃路径和 spike 代码处置结论。
- `video-player-api` surface / event / capability 契约的最终形状引用 spike 结论。
- backend-mpv 测试或真实验证覆盖 event loop / wakeup callback 到 Flow 的线程桥接。
- DeviceProfile mapper 测试覆盖 PGS subtitle delivery、宽音频 decode 能力、TranscodingProfiles、CodecProfiles。
- HLS/transcode seek 验证结果明确：本地 mpv seek 可用，或通过重新协商 `TranscodingUrl` 实现。
- license 决策记录可追溯到实际 native dependency 来源和构建配置。
