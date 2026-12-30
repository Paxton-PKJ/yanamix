package me.paxton.yanamix.appshell.image

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.ui.foundation.image.FailedImageRegistry

/**
 * 监听网络连接从离线恢复为在线（false -> true）的边沿跳变，并清空 [FailedImageRegistry]。
 *
 * - 初始即在线或在线期间重复发射（含仅切换 NetworkType）不会清空失败记录，避免永久失效链接反复重试。
 * - 仅在检测到上一次状态为离线（false）且新状态为在线（true）时调用 [FailedImageRegistry.clearAll]，
 *   让先前因断网耗尽重试的图片在恢复联网后自动重新加载。
 */
internal suspend fun clearFailedImagesOnReconnect(
    networkStates: Flow<NetworkState>,
    failedImageRegistry: FailedImageRegistry,
) {
    var previousOnline: Boolean? = null
    networkStates
        .map { it.isOnline }
        .distinctUntilChanged()
        .collect { isOnline ->
            if (previousOnline == false && isOnline) {
                failedImageRegistry.clearAll()
            }
            previousOnline = isOnline
        }
}
