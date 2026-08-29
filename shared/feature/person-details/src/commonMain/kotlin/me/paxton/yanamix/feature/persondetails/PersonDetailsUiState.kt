package me.paxton.yanamix.feature.persondetails

import me.paxton.yanamix.domain.media.PersonDetail

sealed interface PersonDetailsUiState {
    data object Loading : PersonDetailsUiState

    data class Content(
        val detail: PersonDetail,
        val isRefreshing: Boolean = false,
        /**
         * 这份内容来自哪里（ADR-0059 §6）。与详情页的 `DetailProvenance` 同构。
         *
         * 它的唯一用途是决定**回源失败时保不保留内容**：缓存态下 `personDetails()` 失败应保留
         * 已经画出来的内容（用户看着有内容却被换成整页红字是错的），首次进入（无缓存）失败仍进
         * [Error]。不要拿它做别的判断——「有没有内容可显示」看的是本状态存在与否，不是它的来源。
         */
        val provenance: PersonProvenance = PersonProvenance.Server,
    ) : PersonDetailsUiState

    data class Error(val message: String) : PersonDetailsUiState
}

/** 人物详情内容的来源（ADR-0059）。 */
enum class PersonProvenance {
    /** 本次回源拿到的服务器真值。 */
    Server,

    /** 本地缓存垫的首屏，回源还在路上（或已失败但内容被保留）。 */
    CachedDetail,
    ;

    val isFromCache: Boolean get() = this == CachedDetail
}
