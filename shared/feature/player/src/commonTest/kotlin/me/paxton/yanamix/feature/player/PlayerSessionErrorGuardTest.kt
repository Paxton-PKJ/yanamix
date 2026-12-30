package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerSessionErrorGuardTest {
    @Test
    fun playerCreationEpochRejectsSupersededAttempt() {
        val guard = PlayerSessionErrorGuard()
        val first = guard.beginPlayerCreation()
        assertTrue(guard.isCurrentPlayerCreation(first))

        val second = guard.beginPlayerCreation()
        assertFalse(guard.isCurrentPlayerCreation(first))
        assertTrue(guard.isCurrentPlayerCreation(second))
    }

    @Test
    fun playbackErrorRequiresActiveSessionAndMatchingBackendEpoch() {
        val guard = PlayerSessionErrorGuard()
        val bridge1 = Any()
        val bridge2 = Any()

        // Idle: reject
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = 1L))

        // Preparing: reject
        val epoch1 = guard.beginMediaSession()
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = 1L))

        // Loading: reject (load failure is surfaced directly by load()'s return/exception path)
        assertTrue(guard.markSessionLoading(epoch1, bridge1))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = 1L))

        // Active with backendSessionEpoch = 1L: accept only exact matching bridge AND sessionEpoch = 1L
        assertTrue(guard.markSessionActive(epoch1, bridge1, backendSessionEpoch = 1L))
        assertTrue(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = 1L))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = 0L))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = null))
        assertFalse(guard.shouldAcceptPlaybackError(bridge2, eventSessionEpoch = 1L))
        assertFalse(guard.shouldAcceptPlaybackError(null, eventSessionEpoch = 1L))
    }

    @Test
    fun playbackErrorFallbackForBackendWithoutSessionEpochAcceptsOnlyUntaggedActiveEvent() {
        val guard = PlayerSessionErrorGuard()
        val bridge = Any()

        val epoch = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch, bridge))
        assertTrue(guard.markSessionActive(epoch, bridge, backendSessionEpoch = null))

        assertTrue(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = null))
        assertFalse(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 1L))
    }

    @Test
    fun sessionEventsRejectStaleBufferedEpochAndUntaggedSessionEventsDuringLoadingAndActive() {
        val guard = PlayerSessionErrorGuard()
        val bridge1 = Any()
        val bridge2 = Any()

        val epoch1 = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch1, bridge1))
        assertTrue(guard.markSessionActive(epoch1, bridge1, backendSessionEpoch = 1L))

        // Switch to ep2: supersede backend epoch 1L
        val epoch2 = guard.beginMediaSession(supersededBackendSessionEpoch = 1L)
        assertTrue(guard.markSessionLoading(epoch2, bridge2))

        // During Loading before backend advances (currentBackendSessionEpoch == 1L == superseded),
        // stale epoch 1L, untagged null, AND arbitrary future epochs (2L / 11L) are all rejected.
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 1L, isSessionScoped = true, currentBackendSessionEpoch = 1L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = null, isSessionScoped = true, currentBackendSessionEpoch = 1L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 2L, isSessionScoped = true, currentBackendSessionEpoch = 1L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 11L, isSessionScoped = true, currentBackendSessionEpoch = 1L))
        // Once backend advances to 2L during Loading (before load() returns), only exact 2L passes;
        // stale 1L, untagged null, and arbitrary future 11L remain rejected.
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 1L, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = null, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 11L, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertTrue(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 2L, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertTrue(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = null, isSessionScoped = false, currentBackendSessionEpoch = 1L))

        // Once Active with backendSessionEpoch = 2L, stale epoch 1L and untagged null session-scoped events are rejected.
        assertTrue(guard.markSessionActive(epoch2, bridge2, backendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 1L, isSessionScoped = true))
        assertFalse(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = null, isSessionScoped = true))
        assertTrue(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = 2L, isSessionScoped = true))
        assertTrue(guard.shouldAcceptSessionEvent(bridge2, eventSessionEpoch = null, isSessionScoped = false))
    }

    @Test
    fun sessionEventsFallbackForBackendWithoutSessionEpochAcceptsOnlyUntaggedActiveEvent() {
        val guard = PlayerSessionErrorGuard()
        val bridge = Any()

        val epoch = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch, bridge))
        assertTrue(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = null, isSessionScoped = true))

        assertTrue(guard.markSessionActive(epoch, bridge, backendSessionEpoch = null))
        assertTrue(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = null, isSessionScoped = true))
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 1L, isSessionScoped = true))
    }

    @Test
    fun supersededSessionCannotMutatePhaseOrAcceptErrors() {
        val guard = PlayerSessionErrorGuard()
        val bridge1 = Any()
        val bridge2 = Any()

        val epoch1 = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch1, bridge1))
        assertTrue(guard.markSessionActive(epoch1, bridge1, backendSessionEpoch = 1L))

        // Episode switch starts epoch2
        val epoch2 = guard.beginMediaSession(supersededBackendSessionEpoch = 1L)
        assertFalse(guard.isCurrentMediaSession(epoch1))
        assertTrue(guard.isCurrentMediaSession(epoch2))

        // Stale epoch1 transitions are rejected
        assertFalse(guard.markSessionLoading(epoch1, bridge1))
        assertFalse(guard.markSessionActive(epoch1, bridge1, backendSessionEpoch = 1L))
        assertFalse(guard.markSessionFailed(epoch1))
        assertFalse(guard.shouldAcceptPlaybackError(bridge1, eventSessionEpoch = 1L))
        assertFalse(guard.shouldAcceptBridgeFailure(bridge1))

        // New epoch2 completes normally
        assertTrue(guard.markSessionLoading(epoch2, bridge2))
        assertTrue(guard.shouldAcceptBridgeFailure(bridge2))
        assertFalse(guard.shouldAcceptBridgeFailure(bridge1))
        assertTrue(guard.markSessionActive(epoch2, bridge2, backendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptPlaybackError(bridge2, eventSessionEpoch = 1L))
        assertTrue(guard.shouldAcceptPlaybackError(bridge2, eventSessionEpoch = 2L))
        assertTrue(guard.shouldAcceptBridgeFailure(bridge2))
    }

    @Test
    fun invalidateMediaSessionImmediatelyBlocksStalePlaybackAndBridgeErrors() {
        val guard = PlayerSessionErrorGuard()
        val bridge = Any()

        val epoch = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch, bridge))
        assertTrue(guard.markSessionActive(epoch, bridge, backendSessionEpoch = 1L))
        assertTrue(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 1L))
        assertTrue(guard.shouldAcceptBridgeFailure(bridge))

        guard.invalidateMediaSession(supersededBackendSessionEpoch = 1L)
        assertFalse(guard.isCurrentMediaSession(epoch))
        assertFalse(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 1L))
        assertFalse(guard.shouldAcceptBridgeFailure(bridge))
    }

    @Test
    fun controlledSourceSwitchHandsOffBackendEpochWhileRejectingUnapprovedLargerEpochs() {
        val guard = PlayerSessionErrorGuard()
        val bridge = Any()

        val epoch = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch, bridge))
        assertTrue(guard.markSessionActive(epoch, bridge, backendSessionEpoch = 1L))

        // Active 阶段未经过受控换源时，任意更大的 epoch 必须被拒绝
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 2L, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 2L))

        // 进入同集受控换源：允许本次换源推进后的当前新 epoch（>= 1L 且等于 currentBackendSessionEpoch），同时拒绝旧 epoch 或无关更大 epoch
        val switchToken = checkNotNull(guard.beginSourceSwitch(bridge))
        assertTrue(guard.shouldAcceptBridgeFailure(bridge))
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 1L, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertTrue(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 2L, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 3L, isSessionScoped = true, currentBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 2L))

        // 换源完成：权威身份切换为 epoch = 2L，旧 epoch 1L 失效，新 epoch 2L 接管事件与错误
        assertTrue(guard.completeSourceSwitch(switchToken, newBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 1L, isSessionScoped = true))
        assertTrue(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 2L, isSessionScoped = true))
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 3L, isSessionScoped = true))
        assertFalse(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 1L))
        assertTrue(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 2L))
    }

    @Test
    fun sourceSwitchCancelRestoresPreviousActiveEpochAndFailureInvalidatesSession() {
        val guard = PlayerSessionErrorGuard()
        val bridge = Any()

        val epoch = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch, bridge))
        assertTrue(guard.markSessionActive(epoch, bridge, backendSessionEpoch = 1L))

        // 1) 切源前置校验失败 -> cancelSourceSwitch 恢复旧源 Active(epoch = 1L)
        val token1 = checkNotNull(guard.beginSourceSwitch(bridge))
        assertTrue(guard.cancelSourceSwitch(token1))
        assertTrue(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 1L, isSessionScoped = true))
        assertTrue(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 1L))

        // 2) 切源进入重载后失败 -> failSourceSwitch 作废当前会话（epoch 1L 与失败的 2L 均被拒绝）
        val token2 = checkNotNull(guard.beginSourceSwitch(bridge))
        assertTrue(guard.failSourceSwitch(token2, failedBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 1L, isSessionScoped = true))
        assertFalse(guard.shouldAcceptSessionEvent(bridge, eventSessionEpoch = 2L, isSessionScoped = true))
        assertFalse(guard.shouldAcceptPlaybackError(bridge, eventSessionEpoch = 2L))
    }

    @Test
    fun bridgeResultOwnershipDistinguishesControlledSourceSwitchForEpochAndDualNullBackends() {
        // 1) 带 backendSessionEpoch 的后端：换源后拒绝旧源在途回执，前置校验取消则保留旧源资格
        val guard = PlayerSessionErrorGuard()
        val bridge = Any()
        val epoch = guard.beginMediaSession()
        assertTrue(guard.markSessionLoading(epoch, bridge))
        val loadingEvent = checkNotNull(
            guard.captureEventOwnership(bridge, eventSessionEpoch = 1L, isSessionScoped = true, currentBackendSessionEpoch = 1L),
        )
        assertTrue(guard.markSessionActive(epoch, bridge, backendSessionEpoch = 1L))
        // Loading 阶段捕获的同一源事件在进入 Active 后仍有效
        assertTrue(guard.shouldAcceptBridgeResult(loadingEvent, currentBackendSessionEpoch = 1L))

        val sourceAOwnership = checkNotNull(
            guard.captureEventOwnership(bridge, eventSessionEpoch = 1L, isSessionScoped = true, currentBackendSessionEpoch = 1L),
        )
        // 前置校验失败（cancelSourceSwitch）：原源 A 资格保留
        val cancelToken = checkNotNull(guard.beginSourceSwitch(bridge))
        assertFalse(guard.shouldAcceptBridgeResult(sourceAOwnership, currentBackendSessionEpoch = 1L))
        assertTrue(guard.cancelSourceSwitch(cancelToken))
        assertTrue(guard.shouldAcceptBridgeResult(sourceAOwnership, currentBackendSessionEpoch = 1L))

        // 受控换源成功（completeSourceSwitch）：旧源 A 在途回执被拒绝，新源 B 生效
        val switchToken = checkNotNull(guard.beginSourceSwitch(bridge))
        val sourceBInFlight = checkNotNull(
            guard.captureEventOwnership(bridge, eventSessionEpoch = 2L, isSessionScoped = true, currentBackendSessionEpoch = 2L),
        )
        assertTrue(guard.shouldAcceptBridgeResult(sourceBInFlight, currentBackendSessionEpoch = 2L))
        assertTrue(guard.completeSourceSwitch(switchToken, newBackendSessionEpoch = 2L))
        assertFalse(guard.shouldAcceptBridgeResult(sourceAOwnership, currentBackendSessionEpoch = 2L))
        assertTrue(guard.shouldAcceptBridgeResult(sourceBInFlight, currentBackendSessionEpoch = 2L))

        // 2) 过渡后端双 null：同样凭 sourceGeneration 区分受控换源前后的在途回执
        val dualNullGuard = PlayerSessionErrorGuard()
        val dualNullBridge = Any()
        val dnEpoch = dualNullGuard.beginMediaSession()
        assertTrue(dualNullGuard.markSessionLoading(dnEpoch, dualNullBridge))
        assertTrue(dualNullGuard.markSessionActive(dnEpoch, dualNullBridge, backendSessionEpoch = null))

        val dnSourceA = checkNotNull(
            dualNullGuard.captureEventOwnership(dualNullBridge, eventSessionEpoch = null, isSessionScoped = true, currentBackendSessionEpoch = null),
        )
        val dnCancel = checkNotNull(dualNullGuard.beginSourceSwitch(dualNullBridge))
        assertTrue(dualNullGuard.cancelSourceSwitch(dnCancel))
        assertTrue(dualNullGuard.shouldAcceptBridgeResult(dnSourceA, currentBackendSessionEpoch = null))

        val dnSwitch = checkNotNull(dualNullGuard.beginSourceSwitch(dualNullBridge))
        assertTrue(dualNullGuard.completeSourceSwitch(dnSwitch, newBackendSessionEpoch = null))
        assertFalse(dualNullGuard.shouldAcceptBridgeResult(dnSourceA, currentBackendSessionEpoch = null))
        val dnSourceB = checkNotNull(
            dualNullGuard.captureEventOwnership(dualNullBridge, eventSessionEpoch = null, isSessionScoped = true, currentBackendSessionEpoch = null),
        )
        assertTrue(dualNullGuard.shouldAcceptBridgeResult(dnSourceB, currentBackendSessionEpoch = null))
    }
}
