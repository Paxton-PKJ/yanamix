## ADR 0005:默认播放器后端采用 MediaMP

- 状态:已废弃 / Superseded
- 日期:2026-05-21(按实际决策日调整)
- 相关:ADR 0004、ADR 0014、`docs/01-initial-project-structure.md`

### Superseded 记录

2026-06-09：阶段六准备期间确认 MediaMP 在 Android、Windows、Linux 不同后端策略上的开发和定制难度较高，默认真实播放器后端改为 `video-player-backend-mpv`。本 ADR 只作为历史决策保留；当前有效决策见 ADR-0014。

### 背景

在 ADR 0004 确立"Yanamix 自有播放器抽象、后端可替换"之后,仍需选定一个**默认**的具体后端。要求:覆盖 Windows/Linux/Android 三类目标;与 Kotlin Multiplatform + Compose Multiplatform 协作良好;集成与分发成本可控;有可借鉴的成熟实践。

### 决策

默认后端采用 `shared/video-player/video-player-backend-mediamp`,基于 open-ani/mediamp。

- MediaMP 与 Yanamix 借鉴的 Animeko 同生态、在 Animeko 中已被验证,且是 KMP/Compose Multiplatform 一等公民,可覆盖 Android 与 JVM desktop。
- 它仅作为"默认实现之一",通过 ADR 0004 的抽象保持可替换;后续可平行加入 `video-player-backend-mpv`、`-vlc`、`-media3` 等而不改 feature 层。
- **唯一允许出现** **`import org.openani.mediamp`** **的模块是** **`video-player-backend-mediamp`**;该约束由 CI/detekt 规则在阶段 9 强制。

### 否决的替代方案

1. **Media3/ExoPlayer(Android)+ 另选 desktop 播放器**作为默认:不是 KMP 一等公民,desktop 端需另行集成,初期工作量大。否决作为默认,保留为后续可加 backend。
2. **mpv / libVLC 经 JNI 或绑定**作为默认:跨平台集成与分发复杂。否决作为默认,保留为后续 backend。
3. **完全自研播放管线**:投入产出比差,不现实。否决。

### 后果

正面:

- 单一后端即可覆盖三平台,省去自行封装各平台原生播放器。
- 复用 Animeko 生态经验,能更快打通"登录—浏览—详情—播放"主链路。

负面/风险:

- MediaMP API/ABI 尚未稳定:需在 `libs.versions.toml` 锁定版本,并把所有 MediaMP 适配集中在 `video-player-backend-mediamp`,使上游变更影响面可控。
- 某些平台或编码能力可能受 MediaMP 限制:能力差异统一通过 `PlayerCapabilities` 暴露;若 desktop 或 Android 某一端因 MediaMP 限制无法真实播放,按阶段 6 完成标准明确记录。
- 需持续跟踪上游版本。
- emby客户端所需播放器功能在MediaMP封装中可能未被实现，需要定制修改MediaMP在对应平台的集成

缓解:依赖 ADR 0004 的抽象 + `PlayerCapabilities` 能力声明 + 保留 `video-player-backend-fake` 与未来其他 backend 通道。
