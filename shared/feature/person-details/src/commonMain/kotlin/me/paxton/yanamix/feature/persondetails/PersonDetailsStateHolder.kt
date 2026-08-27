package me.paxton.yanamix.feature.persondetails

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository

class PersonDetailsStateHolder(
    private val mediaRepo: MediaRepository,
    private val ref: PersonRef,
    private val scope: CoroutineScope,
    /**
     * 人物详情的零网络本地读（ADR-0059）。**放在末尾且可空**是为了不动既有位置参数调用点：
     * 没有 SQL 缓存的装配（fake / 测试）不注入，此时首屏行为与本轮改动前逐帧一致。
     */
    private val cachedPersonSource: CachedMediaSummarySource? = null,
) {
    private val _state = MutableStateFlow<PersonDetailsUiState>(PersonDetailsUiState.Loading)
    val state: StateFlow<PersonDetailsUiState> = _state.asStateFlow()

    // 请求归属（`.trellis/spec/frontend/request-ownership.md`，ADR-0059 §6）。
    // 本轮首屏从「一个提交点」变成「缓存态 + 服务器态两个提交点」，不带世代号就会出现
    // ADR-0058 那类「两条轴互相覆盖」的缺陷：上一次进入的迟到回源结果可以覆盖本次的缓存首屏。
    // 统一经 [startLoad] 自增 [loadGeneration] 并取消上一个 [loadJob]；每个提交点先校验代号仍是当前代。
    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L

    init {
        startLoad()
    }

    fun retry() {
        startLoad()
    }

    /**
     * 手动刷新（ADR-0043）。人物详情为实时端点，无条件重读。
     * Content 态下先置 [PersonDetailsUiState.Content.isRefreshing]，重读期间保留当前内容不闪 Loading；
     * 失败保留旧内容仅清 isRefreshing（沿用 ADR-0041 §4.5，不覆盖 Error、不伪造成功）。
     * 非 Content 态退化为整页 [load]。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is PersonDetailsUiState.Content) {
            _state.value = current.copy(isRefreshing = true)
            startLoad(preserveOnError = current)
        } else {
            startLoad()
        }
    }

    private fun startLoad(preserveOnError: PersonDetailsUiState.Content? = null) {
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = scope.launch { load(generation, preserveOnError) }
    }

    /**
     * 首屏 cache-first（ADR-0059 §6）：先零网络读本地人物详情，命中即立刻提交
     * [PersonProvenance.CachedDetail]；随后 `personDetails()` 到达后原子替换为
     * [PersonProvenance.Server]。
     *
     * 人物详情与参演作品仍是同一个加载事务（`personDetails` 内部为同一调用）。
     * preserveOnError 非 null（forceRefresh）时不闪 Loading，失败保留旧内容仅清 isRefreshing。
     */
    private suspend fun load(generation: Long, preserveOnError: PersonDetailsUiState.Content? = null) {
        fun isCurrent(): Boolean = generation == loadGeneration

        // 缓存首屏只在「没有内容可显示」时垫：forceRefresh 手里已经有真值了，用缓存去盖它是倒退
        // （同 ADR-0058 「在同一目标上永不倒退」的纪律）。
        val cachedContent = if (preserveOnError == null) commitCachedDetail(generation) else null
        if (preserveOnError == null && cachedContent == null) {
            if (!isCurrent()) return
            _state.value = PersonDetailsUiState.Loading
        }

        val result = mediaRepo.personDetails(ref)
        if (!isCurrent()) return
        _state.value = when (result) {
            is DomainResult.Success ->
                PersonDetailsUiState.Content(result.value, provenance = PersonProvenance.Server)
            is DomainResult.Failure ->
                // 保留顺序：forceRefresh 的旧内容优先，其次是本次缓存垫出来的内容。
                // 两者都没有才进 Error——那才是「本地真的没有可显示的东西」。
                preserveOnError?.copy(isRefreshing = false)
                    ?: cachedContent?.copy(isRefreshing = false)
                    ?: PersonDetailsUiState.Error(result.error.message)
        }
    }

    /**
     * 零网络读本地人物详情并提交。返回提交出去的 Content（供回源失败时保留），未命中返回 null。
     *
     * 未命中 / 版本不匹 / 损坏都是 `NotFound`，一律当作「本地没有」——**不伪造内容**，
     * 调用方据此照旧走加载态。
     */
    private suspend fun commitCachedDetail(generation: Long): PersonDetailsUiState.Content? {
        val source = cachedPersonSource ?: return null
        val cached = source.cachedPersonDetail(ref)
        if (generation != loadGeneration) return null
        val detail = (cached as? DomainResult.Success)?.value ?: return null
        val content = PersonDetailsUiState.Content(detail, provenance = PersonProvenance.CachedDetail)
        _state.value = content
        return content
    }
}
