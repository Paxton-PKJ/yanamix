# Stage Change Proposal

## Problem

当前推荐列表 (`LibraryStateHolder.buildRecommendationList`) 以端点真推荐 `visibleLatest` 打底，
不足 10 由本地可见分区合成（聚焦优先 + 回退亲和度 / 无信号轮询交织）补齐。用户明确要求重构为：

1. **无继续观看记录** → 从本地未被屏蔽的媒体库中按伪随机精选 10 条推荐。
2. **存在继续观看记录**（不含被本地屏蔽内容）→ **完全由继续观看记录推算推荐内容**：
   先取继续观看所属媒体库分类中命中在看 `genres`/`tags` 的候选，不足回退到同库其他条目，
   仍不足放宽到其他可见库，按亲和度排序；推荐内容**不再包含端点 `latest()` 的结果**。
3. 两种模式都填满 10 页；推荐内容**不得包含被屏蔽媒体库的内容**。
4. 已加载完成后被屏蔽的媒体库推荐页面**立即从推荐列表消失**（就地剔除，**不重新生成整张推荐列表**），
   只在**下次加载该媒体库时**才生成新列表。

与现状的冲突：

- 端点 `latest()` 不再参与推荐 → 与 ADR-0036（推荐数据源采用 Emby `Suggestions` 端点的 `latest()` 抽象）契约直接冲突。
- 推荐源改为本地媒体库分区 + 继续观看 → 数据流由「端点主导 + 本地补齐」变为「本地主导」，影响推荐数据流（ADR-0035 §过滤重定位的延伸）。
- 屏蔽后推荐列表「就地剔除不重生成」与现状「每次 `buildContentState` 重组 (含重算)」的本地重组语义改变。

## Why It Matters

- 用户体验诉求：推荐应贴近「正在看的」内容；无观看记录时给随机精选（避免空白/同质化）。
- 性能/稳定：屏蔽某库时不应触发整张推荐重算（旧逻辑每次屏蔽切都重算），且应保持已呈现序列尽量稳定，
  下次真正加载该媒体库时才换新序列。
- 商业语义：端点 `latest()` 当前用于推荐，重构后不再为推荐服务，需明确其去留以免遗留无用请求。

## Options

- **A（已确认采用）**：完全脱离端点 `latest()`；推荐由本地可见分区 + 继续观看推算；屏蔽就剔除不重生成；
  下次 `load`/`forceRefresh`/`reloadWatchHistory` 才重算并定稿。
- B：保留 `latest()` 仅为无观看记录时的随机精选来源；其余同 A。被否：用户明确「不再使用 latest 端点」。
- C：屏蔽就剔除不补齐。被否：用户明确「从定稿池补满 10」。

## Decision

采用 A：

- `load` 加载完成后**生成一次定稿推荐序列**并缓存（`recommendationDraft`）。伪随机（无观看记录）于此时定稿，
  之后不重抽。有观看记录时此时按亲和度推算定稿。
- `buildContentState` 不再每次重算推荐；改为从 `recommendationDraft` 中**按当前可见库集合过滤**得到
  `latestItems`（被屏蔽库的条目就地剔除），**不补齐到 10 的新条目**——但若定稿池中还有尚未被屏蔽且未入选的
  备选条目，则按定稿顺序补满 10（即「从定稿池补满 10」）。
- 真正生成/重算推荐列表的时机改为：`load`（初次/刷新/重试）、`forceRefresh`、`reloadWatchHistory` 后。
- ADR-0036 状态由 Accepted 改为 Superseded（推荐数据源不再走 `latest()` / Suggestions 端点；
  Suggestions 端点若将来恢复可降级为「无观看记录时」之外的独立能力，但本提案不保留）。
- ADR-0035 §过滤重定位：推荐侧由「过滤 + 端点打底」的本地重组，改为「定稿池 + 过滤剔除」的本地重组。

## Impact

- 受影响 ADR：0036（Superseded）、0035（推荐侧补述「定稿池 + 过滤剔除」）。
- 受影响文件：
  - `shared/feature/library/src/commonMain/.../LibraryStateHolder.kt`：移除 `allLatest` 与 `latest()` 调用；
    新增 `recommendationDraft` 缓存 + `buildRecommendationDraft()`；`buildContentState` 改为从 draft 过滤补满；
    `onCategorySheetDismiss` / `setCategoryVisible` 走剔除路径（不重算）。
  - `shared/feature/library/src/commonTest/.../LibraryStateHolderTest.kt`：重写推荐相关测试（端点打底等用例删除/改写）。
  - `docs/fix-reports/stage-8-library-recommendation-hero-refactor.md`：append 新 Decision。
  - Stage Plan `docs/stages/stage-8-ui-navigation-history.md`：Revision History 追加一条引用本 Proposal。
- 接口契约：`MediaRepository.latest()` 在媒体库功能内不再被调用（其他模块若用不受影响）。
- 行为变化：屏蔽某库不重算推荐、下次加载才换；有观看记录时端点不再出现在推荐区。

## Follow-up Tasks

- [x] 更新 ADR-0036 状态为 Superseded（Status 块 + Revision History v2.0）
- [x] 更新 ADR-0035 推荐侧补述（§过滤重定位 §v1.2：定稿池 + 过滤剔除）
- [x] 更新 Stage Plan Revision History（`stage-8-ui-navigation-plan.md` v1.225 + `stage-8-ui-navigation-history.md` v1.225；不占用已有 v1.222–v1.224）
- [x] 实现 `LibraryStateHolder` 重构（移除 `allLatest`/`latest()` 调用；新增 `recommendationDraft` + `buildRecommendationDraft()` + `pseudoRandomDraft()` + `rankByAffinity()`；`buildContentState` 改为从 draft 过滤补满；屏蔽切换走剔除路径不重算）
- [x] 重写/验证 `LibraryStateHolderTest` 推荐用例（重写为 6 例：可见性过滤/亲和度推算/伪随机精选/页数上限/空态/屏蔽不重算/聚焦优先）
- [x] 桌面单测验证（`:shared:feature:library:desktopTest --tests LibraryStateHolderTest --rerun-tasks`：`BUILD SUCCESSFUL in 36s`，`tests="16" failures="0" errors="0"`）
- [x] 更新 fix report `stage-8-library-recommendation-hero-refactor.md`（Follow-up Feature 2026-07-20 修订：本地推算定稿池 + 过滤剔除、端点 `latest` 请求条数限制随重构移除）
- [ ] 运行时观感复验（无继续观看随机精选呈现、有继续观看亲和度推断主观质量、屏蔽即时剔除不重算稳定性）—— 记入 `docs/stage-follow-ups.md` Stage 8 既有「运行时视觉」项
