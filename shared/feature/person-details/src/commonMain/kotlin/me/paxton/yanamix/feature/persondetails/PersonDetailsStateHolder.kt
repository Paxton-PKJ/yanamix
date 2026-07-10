package me.paxton.yanamix.feature.persondetails

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.MediaRepository

class PersonDetailsStateHolder(
    private val mediaRepo: MediaRepository,
    private val ref: PersonRef,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<PersonDetailsUiState>(PersonDetailsUiState.Loading)
    val state: StateFlow<PersonDetailsUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    /**
     * 手动刷新（ADR-0043）。人物详情为实时端点，无条件重读。
     * Content 态下先置 [PersonDetailsUiState.Content.isRefreshing]，重读期间保留当前内容不闪 Loading；
     * 失败保留旧内容仅清 isRefreshing（沿用 ADR-0041 §4.5，不覆盖 Error、不伪造成功）。
     * 非 Content 态退化为整页 [load]。
     */
    fun forceRefresh() {
        scope.launch {
            val current = _state.value
            if (current is PersonDetailsUiState.Content) {
                _state.value = current.copy(isRefreshing = true)
                load(preserveOnError = current)
            } else {
                load()
            }
        }
    }

    // 人物详情与参演作品视为同一页面加载事务：单一整页 loading；任一失败进入错误态，
    // 重试时重新拉取人物详情与参演作品（personDetails 内部为同一调用）。
    // preserveOnError 非 null（forceRefresh）时不闪 Loading，失败保留旧内容仅清 isRefreshing。
    private suspend fun load(preserveOnError: PersonDetailsUiState.Content? = null) {
        if (preserveOnError == null) _state.value = PersonDetailsUiState.Loading
        _state.value = when (val result = mediaRepo.personDetails(ref)) {
            is DomainResult.Success -> PersonDetailsUiState.Content(result.value)
            is DomainResult.Failure ->
                preserveOnError?.copy(isRefreshing = false)
                    ?: PersonDetailsUiState.Error(result.error.message)
        }
    }
}
