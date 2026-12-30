# Cross-Server Episode Evaluation

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["data/cross-server-evaluation"],"sources":["docs/fix-reports/server-management-and-cross-server-episode-recommendation.md","docs/adr/0042-server-aggregation-mode.md","docs/research/server-management-and-aggregate-media-ux.md"]} -->

来源：旧 `.trellis/spec/backend/cross-server-episode-evaluation.md`，SHA-256 `a4853d388259580ac3c4f4727b240cb0d528a7d156d6a6cd30c5eba2af4fb7f7`；原件保留只读，逐文件映射见迁移工作记录。依据 ADR-0042 的替代条款与 DetailsScreen.kt 校准推荐标记为 thumbs-up；设置跨区手势引用唯一拖拽规范，排名与只读语义不变，Stage 仅作历史来源。

## 1. Scope / Trigger

2026-10-03在`ba50f87f`补审[早期服务器管理与跨服单集报告](../../fix-reports/server-management-and-cross-server-episode-recommendation.md)全文，作为此前聚合卡片批次的直接来源。其§4“当前不参评”、§5像素数/固定delivery优先、§6状态chips和§8“无视觉省略”只属于首版：§5自身已声明Superseded，后来完整专题使用当前候选、短边分辨率和可配置八项排名，并按后续卡片规范呈现。不能保留§4旧句却撤销这里的当前服务器复用规则，也不把Grid既有视觉ellipsis当领域数据截断。

此次不重新审整个评估实现或全部ADR-0042；只将早期测试/字段/错误来源与既有专题关联。旧报告178/307任务数、首位winner原因修复、后来服务器卡片目视及多服请求/Android/TV未验分时点保留，未取原XML或重跑。标签、服务器管理元数据和图标归UI专题，不由只读排名契约保证其持久化或长按验收。

Use this contract when Details compares the currently selected movie or episode across `MediaMatch` entries produced by server aggregation, or when Settings changes the policy used to recommend one of those entries.

The flow is display-only and spans `shared/domain`, `shared/data`, `shared/playback/playback-resolver`, `shared/feature/details`, `shared/feature/settings`, and `shared/app-shell`. It must not change the active server, `playbackTargetRef`, selected episode, persisted track selection, playback preparation, session state, or card navigation.

The implementation has two separate stages:

1. Select one representative source and audio track inside each server with a fixed algorithm.
2. Rank those server representatives with the user's Basic preset or Detailed criterion order.

Never let the server-ranking preference change the within-server selection algorithm.

### 原始UX研究与后续决定的关系

2026-10-03在`8ef52424`全文审定[UX研究](../../research/server-management-and-aggregate-media-ux.md)§1–7。原§7已确认的“最多一个其他服务器、当前不参评”和固定delivery/像素数/码率顺序是真实旧产品决定，后来由[聚合决定](../../adr/0042-server-aggregation-mode.md)§7.2/v1.6、§7.3/v1.7明确取代，不能写成研究从未获批准。当前源代表选择与服务器排名分层、当前质量可参评、短边投影和Basic/Detailed八项字典序遵守本专题；这次来源裁定不重新作业务决策。

研究§2“进入详情自动调用/awaitAll后返回”是旧链路，不盖过[显式触发决定](../../adr/0055-cross-server-lookup-manual-trigger.md)的Idle入口与[渐进聚合](progressive-aggregation.md)的服务器骨架/分区更新。判同触发、同集映射、质量评估和推荐标记是不同环节；研究的Checking/Available/Unavailable/Unknown草图不替代现CurrentServer/候选原因及UI五态。缺季号/集号不猜邻集，跨服MediaRef隔离、缺字段不伪0/SDR、检测耗时不参与排序、纯展示不改播放仍有效。

当前UseCase复用currentSources建立CurrentServer质量，不为当前再次resolvePlayback；所读fake用例构造当前2160p转码与其他1080p直放，断言当前胜出及只解析other，证明该样本的可区分性，不是所有片源/请求交错/设备可播性验收。每候选返回型错误可映射，不由研究“失败源不拖累”保证所有抛异常隔离；相关不确定性沿既有渐进聚合/请求归属专题。关联ADR仅上述条款，完整ADR仍另批。

## 2. Signatures

```kotlin
interface EvaluateCrossServerEpisodeCopiesUseCase {
    suspend fun evaluate(
        currentSeriesRef: MediaRef,
        selectedEpisodeRef: MediaRef,
        seriesMatches: List<MediaMatch>,
        currentSources: List<PlayerMediaSource> = emptyList(),
        currentUserSelection: UserTrackSelection? = null,
        preferences: CrossServerRecommendationPreferences = CrossServerRecommendationPreferences(),
    ): DomainResult<CrossServerEpisodeEvaluation>

    fun rerank(
        evaluation: CrossServerEpisodeEvaluation,
        preferences: CrossServerRecommendationPreferences,
    ): CrossServerEpisodeEvaluation
}
```

```kotlin
internal fun selectBestEpisodeQuality(
    sources: List<PlayerMediaSource>,
    userSelection: UserTrackSelection?,
    preferredAudioLanguage: String?,
): EpisodeQualitySummary?

fun rankCrossServerEpisodeEvaluation(
    evaluation: CrossServerEpisodeEvaluation,
    preferences: CrossServerRecommendationPreferences,
): CrossServerEpisodeEvaluation
```

```kotlin
data class CrossServerRecommendationPreferences(
    val automaticServerRecommendationEnabled: Boolean = true,
    val mode: CrossServerRecommendationMode = CrossServerRecommendationMode.Basic,
    val basicPreset: CrossServerRecommendationPreset = CrossServerRecommendationPreset.VideoQuality,
    val detailedOrder: List<CrossServerComparisonCriterion>? = null,
    val hdrOrder: List<CrossServerHdrType>? = null,
    val audioCodecOrder: List<CrossServerAudioCodec>? = null,
)
```

The complete server-ranking criterion set is:

```kotlin
Delivery, Resolution, Hdr, FrameRate, VideoBitrate,
AudioCodec, AudioChannels, AudioBitrate
```

Video codec remains in `EpisodeQualitySummary` for display and is not a comparison criterion.

Settings persistence is exposed as:

```kotlin
val aggregationEnabled: StateFlow<Boolean>
val crossServerRecommendationPreferences: StateFlow<CrossServerRecommendationPreferences>
suspend fun setAggregationEnabled(enabled: Boolean)
suspend fun setCrossServerRecommendationPreferences(preferences: CrossServerRecommendationPreferences)
```

Storage keys are independent:

```text
aggregation_enabled
cross_server_recommendation_preferences
```

## 3. Contracts

### Episode identity and requests

- Series copies match strictly by `seasonNumber + episodeNumber`. Do not use title similarity for episode identity.
- Movie or direct-media matches evaluate `MediaMatch.ref` directly.
- The current server is a real ranking candidate when Details has resolved sources. Pass every already-resolved current source into `evaluate`; never call `resolvePlayback(selectedEpisodeRef)` for the current server from the cross-server evaluator.
- Other servers retain the read-only detail lookup and playback resolution path. Each candidate failure stays attached to that candidate.
- Read the effective preferred audio language once per `evaluate`: explicit `PlaybackLanguageSettings.preferredAudioLanguageKey`, otherwise the system language tag.

### Fixed within-server selection

For every source, select one representative audio track in this exact tier order:

1. The stored user audio track id, if that id exists in the source.
2. The best track among all tracks matching the effective preferred language.
3. The best track among all `isDefault` tracks.
4. The source's first audio track.
5. No track when the source has no audio tracks.

Within tiers 2 and 3, compare `AudioCodec -> AudioChannels -> AudioBitrate`. Ties preserve track input order.

Then compare every source in the server with this fixed lexicographic order:

```text
Resolution -> Hdr -> FrameRate -> VideoBitrate ->
AudioCodec -> AudioChannels -> AudioBitrate -> Delivery
```

Fully equal sources preserve server response order. Do not use `preferredSourceId`, Basic/Detailed settings, or video codec in this stage. The selected representative is display/ranking data only and must not be written back to `UserTrackSelection`.

### Shared comparison semantics

- Nullable numeric fields compare as known > missing; both missing tie and continue. Non-positive numeric values are not valid known quality values.
- Resolution is known only when both positive width and height exist. Project it once as `min(width, height)`: 3840×2160 becomes `2160p`, 1920×1080 becomes `1080p`; compare that integer directly rather than pixel count. Presentation must reuse the same projection.
- Inspect both `videoRangeType` and `videoRange`. Recognize Dolby Vision (`dolbyvision`, DOVI, DVHE included), HDR10+, HDR10, HLG, generic HDR, and SDR. If either field confirms a specific HDR variant, do not let the other field's SDR/unknown value hide it.
- The default HDR rule remains recognized HDR > recognized SDR > unrecognized/missing, with HDR variants tied. In Detailed mode only, a complete `hdrOrder` replaces the relative order of recognized HDR/SDR types.
- Audio codec is first classified to `CrossServerAudioCodec`. The fixed within-server tiers are lossless > modern lossy (E-AC-3, AAC, Opus) > core lossy (DTS-HD HRA, DTS Core, Vorbis) > traditional lossy (AC-3, MP3, MPEG Audio) > present unrecognized > missing.
- Lossless includes TrueHD, FLAC, ALAC, PCM, MLP, and DTS-HD MA/master profiles. Atmos and DTS:X do not create a higher category. In Detailed mode only, a complete `audioCodecOrder` replaces recognized codec ordering for server ranking; Basic and within-server selection ignore it.
- Delivery ranks Direct > Transcoded > Unknown.
- Comparators must remain lexicographic, antisymmetric, transitive, and stable. Do not replace them with a weighted score.

### Configurable server ranking

- Filter to candidates carrying real quality: `Available.quality` and `CurrentServer.quality != null`.
- Basic preset orders are:
  - VideoQuality: Resolution, Hdr, FrameRate, VideoBitrate, AudioCodec, AudioChannels, AudioBitrate, Delivery.
  - DirectPlayback: Delivery, Resolution, Hdr, FrameRate, VideoBitrate, AudioCodec, AudioChannels, AudioBitrate.
  - AudioQuality: AudioCodec, AudioChannels, AudioBitrate, Resolution, Hdr, FrameRate, VideoBitrate, Delivery.
- Detailed mode must contain all eight unique criteria. It changes only their server-ranking order.
- `hdrOrder` and `audioCodecOrder` are independently nullable. Null means use the fixed default classification. A non-null list must contain every enum entry exactly once; partial or duplicate lists are invalid. These sub-orders are consumed only when `mode == Detailed` and their parent criterion is reached.
- Equal candidates use `evaluation.candidates` order, which is the persistent server order, as the final tie-break.
- No candidate produces null recommendation fields. One candidate produces `OnlyAvailable`. Multiple candidates produce a reason from the winner-versus-runner-up decisive criterion, or `ServerOrder` when all eight criteria tie.
- When automatic recommendation is off, preserve candidates and their selected quality but clear `recommendedServerId`, `recommendedEpisodeRef`, and `recommendationReason`.

### Details state and presentation

- Keep `persistedTrackSelection` separate from resolver-effective `selectedTracks`. Only the persisted value is user intent for within-server audio selection.
- Do not start cross-server evaluation while the current track preview is `Loading`. Start after the current sources become `Ready` or explicitly `Unavailable` so the current server is not omitted and other servers are not resolved twice.
- Apply results only while `sourceEpisodeRef` still equals the current comparison target.
- Preference-flow changes call `rerank` on the in-memory evaluation. They must not call remote detail/playback resolution again.
- Turning the aggregation master switch off hides the cross-server surface and cancels its work. Turning it back on restores the surface without clearing recommendation preferences.
- Presentation consumes candidate quality; it does not select sources, tracks, or winners.
- Each card uses only its own `MediaMatch.item.images` Primary image. Missing/failed Primary uses the theme container and never borrows another image kind or server image.
- Cards show real Resolution, FrameRate, Video, and Audio rows when data exists. Current and other available servers use the same optional-row projection; missing fields do not create placeholder rows.
- The current server uses a theme-colored check badge; the recommended server uses a theme-colored thumbs-up badge. A current winner shows both badges. Do not restore visible available/direct/auto-pick/only-available chips.
- Current cards remain non-navigable. Other cards retain navigation to their match ref. Recommendation never starts playback.

### 跨服卡片状态与质量载荷分开

2026-10-03 在 `330a6f69` 关联 [海报卡报告](../../fix-reports/stage-8-cross-server-poster-cards.md)、[四相位报告](../../fix-reports/stage-8-cross-server-card-state-polish.md)、[缺集报告](../../fix-reports/stage-8-cross-server-missing-card-state.md)，核对 DetailsUiState 和 presentation。旧当前服务器不参评、星标及四组排序不能覆盖后续决定。

- 当前完整分组为 Match → Loading → Missing → Degraded → NotFound；同组保留输入服务器顺序，排序发生在 feature 展示层，不反过来改变评估候选顺序或排名最终 tie-break。
- partition Loading/Degraded 优先，Degraded 即使有旧 match 也不是 Match。Success 空 items 为 NotFound；Success 命中当前服务器先保持 Match，即使当前质量未知。其他成功 match 才继续按 evaluation 投影：Checking 为 Loading、Failed 为 Degraded、MissingEpisode 为 Missing、其他 Unavailable 为 Degraded。NotApplicable 或 Ready 中找不到对应 candidate 时当前投影仍是 Match，不能把 Match 当作质量可用或推荐资格证明。
- Missing 表示剧已判同但当前比较集缺失；NotFound 表示判同成功但未收录，不把网络或评估失败伪装成两者。三类非 Loading 终态均有显式手动重试，Missing/NotFound 本身不获得自动重试资格。
- 实际 presentation 有 Resolution、FrameRate、Video、Audio 四类可选行。非空帧率复用 formatNumber（整数去 `.0`，其余保留值），缺失整行省略。比较器中的八个 criterion、领域质量全部字段与视觉四行不是同一集合；音频码率参与比较不表示当前 Audio 行已显示它，HDR 展示的原始字段也不是排名分类字符串。
- 固定海报外框、serverId key、跨组 placement 和同卡状态 fade 各有职责；Primary 只取自身 match，推荐仅用主题 ThumbUp，当前用 Check，双身份可并存。已存在的服务器标题两行视觉省略保留完整命中卡 contentDescription，不改数据或导航；不能由命中卡的描述构造外推所有终态卡的无障碍完整性。

状态投影与真实布局测试、单分区重试后的再评估及动画旧帧读取边界分别见[请求归属](../ui/request-ownership.md)和[质量规范](../quality.md)。本批未重跑页面、排名算法、实际播放或多平台视觉验收。

### Settings route and writes

跨区拖拽细节统一遵循 [Type-Order 拖拽规范](../ui/drag-reorder.md)，不再在评估契约中复写手势状态机。

- Settings contains one `AggregationSettings` stack child. The Settings home page shows an entry/summary and does not retain a second master switch.
- `aggregation_enabled` keeps its existing value and default. Recommendation preferences use a separate serialized snapshot and default to auto on, Basic, VideoQuality, detailed order uninitialized.
- First entry into Detailed initializes its order from the currently selected Basic preset. Later Basic preset changes must not overwrite an initialized Detailed order.
- Aggregation off disables the automatic switch and all policy controls. Aggregation on plus automatic off disables only policy controls; configuration remains visible and stored.
- Dragging updates a local temporary order and persists once at drag stop. Up/down buttons persist each move. Restore writes the VideoQuality order.
- Clicking an unordered tag, list up/down buttons, and remove actions remain keyboard/TV/accessibility alternatives. An empty sub-order saves as null/default; once non-empty, Save is disabled until every type is present exactly once.
- Detailed-row custom-order tags use a wrapping `FlowRow` with vertically centered items. Do not place chips at the line top or force them into one non-wrapping row.
- Persistence updates StateFlow only after the store write succeeds. On failure, expose the error and restore the UI's local detailed order from the last successful repository snapshot.

No fixed request timeout, retry count, candidate/source/track limit, text truncation, weighted score, silent fallback, or fabricated metadata belongs to this contract.

## 4. Validation & Error Matrix

| Condition | Required result |
|---|---|
| Current detail load fails | Return the original `DomainResult.Failure` |
| Selected episode absent from current series | `DomainError.NotFound` |
| Current series episode lacks season or episode number | `DomainError.Validation` |
| Other series has no exact season/episode | Candidate `Unavailable(MissingEpisode)` |
| Authentication/session failure | Candidate `Unavailable(Authentication(detail))` |
| Playback network failure | Candidate `Unavailable(Network(detail))` |
| Playback HTTP/response failure | Candidate `Unavailable(Response(detail))` |
| Resolver/storage/external/unsupported/validation failure | Candidate `Unavailable(Server(detail))` |
| Playback resolves with no source | Candidate `Unavailable(NoMediaSource)` |
| Current sources empty or current preview failed | Keep `CurrentServer(quality = null)`; do not rank or fabricate quality |
| Quality field missing | Keep it null/unknown; known peer wins that criterion |
| No quality-bearing candidates | All recommendation fields null |
| Automatic recommendation disabled | Recommendation fields null; candidates unchanged |
| Detailed order is not all eight unique criteria | Reject with the `CrossServerRecommendationPreferences` requirement; do not repair silently |
| HDR/audio sub-order is partial or duplicated | Reject with the preference requirement; do not append missing types or deduplicate silently |
| HDR/audio draft is empty | Save null and use the fixed default classification |
| HDR/audio draft is non-empty but incomplete | Disable Save; keep draft visible and explicit |
| Recommendation preference key absent | Use documented recommendation defaults; do not modify `aggregation_enabled` |
| Settings write fails | Keep last successful flows/order and expose `writeError` |
| Selected episode changes before completion | Reject the stale result by `sourceEpisodeRef` |

Per-candidate failures remain visible inside an otherwise successful evaluation. Do not collapse partial failure into an empty list or success-shaped quality.

## 5. Good / Base / Bad Cases

- Good: current and two other servers each have multiple sources. Each server first selects its representative with the fixed algorithm; VideoQuality ranks the current 1080p high-bitrate source first, and its card shows both check and thumbs-up without changing playback state.
- Good: the user changes Detailed order after the evaluation is ready. Details calls `rerank`, updates the thumbs-up/reason locally, and performs zero additional remote playback resolutions.
- Good: dragging a codec tag into the upper region immediately turns it into a transient list row; moving vertically reorders it against live row centers; dragging it back out before release restores the tag and leaves persisted preferences unchanged. Starting from the visible list handle follows the same path.
- Base: only one server has quality. It receives `OnlyAvailable`, visually expressed only by the thumbs-up; the domain reason remains available for accessibility.
- Base: current source resolution failed but another server is available. The current identity card remains with null quality, and the other server may win.
- Bad: rank raw `PlayerMediaSource` objects across servers before selecting one source per server.
- Bad: treat resolver-selected audio as a persisted user preference.
- Bad: compare video codec names, score different dimensions with weights, compare resolution by pixel count, read only one HDR range field, treat missing values as zero/SDR/lossy, or alphabetically rank unknown codecs.
- Bad: re-resolve the current server, rerun remote evaluation on a settings change, write the winning source/track into playback state, or default to the first candidate after an error.

## 6. Tests Required

- Within-server audio tiers: stored user id; best preferred-language group; best default group; first audio; no audio.
- Within-server audio comparisons: lossless/lossy/unrecognized, channels, bitrate, and stable input ties.
- Within-server source order: every fixed criterion, delivery last, fully equal source order, and video codec non-participation.
- Shared comparator: progressive-line resolution (including same-p different-width tie), known vs missing, both missing continuing, `dolbyvision` and conflicting dual-range fields, HDR vs SDR, default HDR-variant ties, all four audio quality tiers, audio profile aliases, antisymmetry, transitivity, and stability.
- Detailed sub-orders: custom HDR and audio winners, Basic ignoring stored sub-orders, within-server selection ignoring stored sub-orders, full-list validation, persistence round-trip, and null/default restoration.
- Server ranking: all three Basic presets, arbitrary valid Detailed order, persistent server-order tie, one/zero candidates, automatic off, and current-server winner.
- Persistence: defaults, snapshot reconstruction, independent `aggregation_enabled`, full-eight validation, and write failure preserving the last successful preference.
- Details timing: current Loading blocks evaluation; Ready passes every source once; final current failure still evaluates other servers; stale identity is rejected; preference changes rerank without an evaluator/resolve call increase.
- Details safety: `playbackTargetRef`, active server, selected episode, persisted tracks, and playback/session inputs remain unchanged.
- Presentation: Primary-only image selection, no placeholder rows, current/no-quality state, all recommendation reasons in Chinese/English accessibility text, and simultaneous current/recommended badges.
- Settings: Settings-to-AggregationSettings push/back, two-level disabled matrix, first Detailed initialization, independent orders, up/down/restore, drag-stop single write, HDR/audio edit/save/clear, direct cross-region drag transitions, incomplete Save disablement, wrapping centered summary tags, and error display/local-order restoration.
- Build gate: playback-resolver, data, settings, details, and app-shell tests plus Android Mobile, Android TV, and Desktop Kotlin compilation.

## 7. Wrong vs Correct

### Wrong: one configurable comparator for both stages

```kotlin
val winner = allSourcesAcrossServers.maxWith(userConfiguredComparator)
selectedTracks = winner.selectedTracks
```

This lets server-ranking settings alter within-server source/audio selection, mixes servers before each has a representative, and mutates playback state.

### Correct: fixed selection, then configurable display-only ranking

```kotlin
val representative = selectBestEpisodeQuality(
    sources = serverSources,
    userSelection = storedSelection,
    preferredAudioLanguage = effectiveLanguage,
)

val reranked = rankCrossServerEpisodeEvaluation(
    evaluation = evaluationWithRepresentatives,
    preferences = preferences,
)
```

### Wrong: rerun remote evaluation on preference changes

```kotlin
preferences.collect { evaluator.evaluate(seriesRef, episodeRef, matches) }
```

### Correct: rerank the ready result locally and keep identity protection

```kotlin
preferences.collect { preferences ->
    val ready = currentReadyEvaluation() ?: return@collect
    applyDisplayResult(evaluator.rerank(ready, preferences))
}

if (result.sourceEpisodeRef != currentComparisonEpisodeRef) return
```

The correct flow keeps remote requests stable, preserves playback state, and applies only results for the active episode.
