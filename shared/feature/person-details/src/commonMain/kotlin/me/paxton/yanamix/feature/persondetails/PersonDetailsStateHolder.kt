package me.paxton.yanamix.feature.persondetails

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource

class PersonDetailsStateHolder(
    private val mediaRepo: MediaRepository,
    private val ref: PersonRef,
    private val scope: CoroutineScope,
    /**
     * P2 过渡期保留的旧零网络 source 注入位。生产读取已由 [MediaRepository.observePersonDetails]
     * 同时承载缓存与回源；参数暂留在末尾以避免本切片扩大到装配调用清理，P7 再随旧 suspend 接口删除。
     */
    @Suppress("unused")
    private val cachedPersonSource: CachedMediaSummarySource? = null,
) {
    private val _state = MutableStateFlow<PersonDetailsUiState>(PersonDetailsUiState.Loading)
    val state: StateFlow<PersonDetailsUiState> = _state.asStateFlow()

    // P2b 后缓存态与服务器态由同一个 Flow 发射；取消旧 [loadJob] 即撤销旧意图的全部提交机会，
    // 不再并列维护 generation 检查。
    private var loadJob: Job? = null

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
        loadJob?.cancel()
        loadJob = scope.launch { load(preserveOnError) }
    }

    /** 首屏 cache-first；人物详情与参演作品仍是同一个加载事务。 */
    private suspend fun load(preserveOnError: PersonDetailsUiState.Content? = null) {
        if (preserveOnError == null) _state.value = PersonDetailsUiState.Loading
        mediaRepo.observePersonDetails(ref).collect { resource ->
            applyResource(resource, preserveOnError)
        }
    }

    private fun applyResource(
        resource: Resource<me.paxton.yanamix.domain.media.PersonDetail>,
        preserveOnError: PersonDetailsUiState.Content?,
    ) {
        val previous = _state.value as? PersonDetailsUiState.Content
        if (preserveOnError != null && resource.origin != Resource.Origin.Server) {
            when {
                resource.isRevalidating -> {
                    _state.value = preserveOnError.copy(isRefreshing = true)
                    return
                }
                resource.lastFailure != null -> {
                    _state.value = preserveOnError.copy(isRefreshing = false)
                    return
                }
            }
        }
        val detail = resource.value
        if (detail != null) {
            _state.value = PersonDetailsUiState.Content(
                detail = detail,
                isRefreshing = preserveOnError != null && resource.isRevalidating,
            )
            return
        }
        val failure = resource.lastFailure
        if (failure != null) {
            _state.value = (preserveOnError ?: previous)?.copy(isRefreshing = false)
                ?: PersonDetailsUiState.Error(failure.message)
        } else if (preserveOnError == null && previous == null) {
            _state.value = PersonDetailsUiState.Loading
        }
    }
}
