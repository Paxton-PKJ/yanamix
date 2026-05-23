package me.paxton.yanamix.platform.api.network

data class NetworkState(
    val isOnline: Boolean,
    val type: NetworkType = NetworkType.Unknown,
)
