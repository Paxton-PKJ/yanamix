package me.paxton.yanamix.platform.api.network

import kotlinx.coroutines.flow.StateFlow

interface NetworkMonitor {
    val state: StateFlow<NetworkState>

    val currentState: NetworkState
        get() = state.value
}
