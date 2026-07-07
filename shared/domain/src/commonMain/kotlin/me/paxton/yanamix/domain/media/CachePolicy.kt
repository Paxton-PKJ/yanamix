package me.paxton.yanamix.domain.media

sealed interface CachePolicy {
    data object Default : CachePolicy
    data object ForceRefresh : CachePolicy
    data object CacheOnly : CachePolicy
}
