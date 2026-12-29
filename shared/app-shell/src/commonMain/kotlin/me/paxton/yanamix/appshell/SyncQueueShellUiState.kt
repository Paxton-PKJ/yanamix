package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadge

/**
 * 壳层真正需要从队列快照里读出来的**全部**内容：导航角标 + 失败行 id 集合。
 *
 * 为什么要有这个类型：`AppShell` 原先直接 `collectAsState` 整份 [SyncQueueSnapshot]，
 * 任何一行（标题、`attemptCount`、`nextAttemptAtEpochMs`、`lastErrorKind`…）变化都会让
 * 壳层组合体重新执行；而壳层只把快照折成两样东西——同步项的角标（[syncNavigationBadge]）与
 * 一次性失败提示的 id 集合（`newlyFailed` 的输入）。把这两样折成一个**不可变数据类**之后，
 * 没有壳层 UI 意义的原始字段变化就不再是壳层可见变化。
 *
 * 两者必须**同源同帧**：角标与失败集合都是「哪几行处于什么状态」的投影，来自同一次
 * [SyncQueueSnapshot] 发射。分成两条 `Flow` 或两次独立 collect 会允许壳层读到
 * 两次不同发射拼起来的、现实里从未存在过的组合，故 [projectSyncQueueShellUiState] 只从
 * 一个快照产生一个实例，[rememberSyncQueueShellUiState] 也只建立**一条**订阅。
 *
 * 本类型只表达投影结果，不新增计数、阈值、定时器、日志字段或业务语义：角标仍由同一个
 * [syncNavigationBadge] 派生，失败集合仍是「`state == Failed` 的行 id」（与原先内联在
 * `AppShell` 里的 `rows.filter { … }.map { it.id }.toSet()` 同一口径）。
 */
internal data class SyncQueueShellUiState(
    val badge: YanamixNavigationBadge?,
    val failedIds: Set<Long>,
)

/**
 * 单次快照 → 壳层可见投影。纯函数，无时钟、无缓存、无副作用。
 *
 * `badge` 直接复用 [syncNavigationBadge]（`None` / 「还没读到」都给 `null`，档位映射不在此重复
 * 实现）；`failedIds` 与原先 `AppShell` 内联口径逐字一致。
 */
internal fun projectSyncQueueShellUiState(snapshot: SyncQueueSnapshot): SyncQueueShellUiState =
    SyncQueueShellUiState(
        badge = syncNavigationBadge(snapshot),
        failedIds = snapshot.rows
            .filter { it.state == PendingOperationState.Failed }
            .map { it.id }
            .toSet(),
    )

/**
 * 队列快照流 → 壳层可见投影状态；`snapshots` 为 null 时**不建立任何订阅**（与原先
 * `observer?.state?.collectAsState(initial = null)` 的可空读取路径一致）。
 *
 * 语义要点：
 * - `remember(snapshots)` 以流为 key：源被换掉时整条管线重建，`collectAsState` 的 effect 随旧 key
 *   一起离开组合 ⇒ **旧源订阅被取消**、新源获得**唯一**订阅；不会出现两条管线同时活着。
 * - `initial = null` 保留「首次发射之前 = 未读到」这一态（ADR-0072 决策 C）：loading 不伪装成
 *   「队列为空」的空快照。
 * - `distinctUntilChanged()` 只去重**投影结果**（[SyncQueueShellUiState] 是 data class，按值比较），
 *   不改变任何业务投影：角标或失败 id 集合真变了仍然传播。
 * - 不使用 `shareIn` / `stateIn` / 定时器，不新增订阅；队列的**唯一状态源**仍是
 *   `SyncQueueObserver`（ADR-0072 决策 C / `docs/architecture/sync-center.md`）。
 */
@Composable
internal fun rememberSyncQueueShellUiState(
    snapshots: Flow<SyncQueueSnapshot>?,
): State<SyncQueueShellUiState?> {
    val projected = remember(snapshots) {
        snapshots?.map(::projectSyncQueueShellUiState)?.distinctUntilChanged()
    }
    return if (projected == null) {
        // 无源：一个恒为 null 的状态，不启动 collector。
        remember { mutableStateOf<SyncQueueShellUiState?>(null) }
    } else {
        projected.collectAsState(initial = null)
    }
}
