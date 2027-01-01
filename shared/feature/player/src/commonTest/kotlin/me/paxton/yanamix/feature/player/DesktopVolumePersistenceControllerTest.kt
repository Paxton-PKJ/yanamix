package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.player.FakePlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopVolumePersistenceControllerTest {

    @Test
    fun rapidSliderUpdatesAreDebouncedIntoASingleWrite() = runTest {
        var writeCount = 0
        val delegate = FakePlayerInteractionSettingsRepository()
        val countingRepo = object : PlayerInteractionSettingsRepository by delegate {
            override suspend fun updateConfig(
                transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
            ): PlayerInteractionConfig {
                writeCount += 1
                return delegate.updateConfig(transform)
            }
        }
        val controller = DesktopVolumePersistenceController(
            repository = countingRepo,
            scope = this,
            debounceDelay = 250.milliseconds,
        )

        controller.onVolumeChanged(90)
        advanceTimeBy(100)
        controller.onVolumeChanged(75)
        advanceTimeBy(100)
        controller.onVolumeChanged(55)
        assertEquals(0, writeCount, "debounce must defer writes during continuous drag")

        advanceTimeBy(250)
        advanceUntilIdle()
        assertEquals(1, writeCount, "debounced slider updates should coalesce into one disk write")
        assertEquals(55, delegate.getConfig().desktopVolumePercent)
    }

    @Test
    fun muteTogglePersistsImmediatelyTogetherWithPendingVolume() = runTest {
        val repo = FakePlayerInteractionSettingsRepository()
        val controller = DesktopVolumePersistenceController(
            repository = repo,
            scope = this,
            debounceDelay = 250.milliseconds,
        )

        controller.onVolumeChanged(40)
        controller.onMutedChanged(true)
        advanceUntilIdle()

        val saved = repo.getConfig()
        assertEquals(40, saved.desktopVolumePercent)
        assertTrue(saved.desktopMuted)
    }

    @Test
    fun flushPendingPersistsLatestVolumeBeforeExit() = runTest {
        val repo = FakePlayerInteractionSettingsRepository()
        val controller = DesktopVolumePersistenceController(
            repository = repo,
            scope = this,
            debounceDelay = 250.milliseconds,
        )

        controller.onVolumeChanged(62)
        controller.flushPending()
        advanceUntilIdle()

        assertEquals(62, repo.getConfig().desktopVolumePercent)
    }

    @Test
    fun storageFailureIsSwallowedWithoutCrashing() = runTest {
        val failingRepo = object : PlayerInteractionSettingsRepository {
            override suspend fun getConfig(): PlayerInteractionConfig = PlayerInteractionConfig()
            override suspend fun setConfig(config: PlayerInteractionConfig) = error("disk full")
            override suspend fun updateConfig(
                transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
            ): PlayerInteractionConfig = error("disk full")
            override fun observeConfig(): Flow<PlayerInteractionConfig> = emptyFlow()
        }
        val controller = DesktopVolumePersistenceController(
            repository = failingRepo,
            scope = this,
            debounceDelay = 50.milliseconds,
        )

        controller.onVolumeChanged(25)
        advanceTimeBy(100)
        advanceUntilIdle()
    }

    @Test
    fun muteWhileDebouncedWriteIsSuspendedPersistsVolumeAndMuteInOrder() = runTest {
        val delegate = FakePlayerInteractionSettingsRepository()
        val firstWriteEntered = CompletableDeferred<Unit>()
        val allowFirstWriteFinish = CompletableDeferred<Unit>()
        val recordedConfigs = mutableListOf<Pair<Int, Boolean>>()
        var startedWrites = 0

        val gatedRepo = object : PlayerInteractionSettingsRepository by delegate {
            override suspend fun updateConfig(
                transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
            ): PlayerInteractionConfig {
                startedWrites += 1
                if (startedWrites == 1) {
                    firstWriteEntered.complete(Unit)
                    allowFirstWriteFinish.await()
                }
                val updated = delegate.updateConfig(transform)
                recordedConfigs += updated.desktopVolumePercent to updated.desktopMuted
                return updated
            }
        }

        val controller = DesktopVolumePersistenceController(
            repository = gatedRepo,
            scope = this,
            debounceDelay = 250.milliseconds,
        )

        controller.onVolumeChanged(42)
        advanceTimeBy(250)
        runCurrent()
        assertTrue(firstWriteEntered.isCompleted, "debounced volume write should be suspended inside updateConfig")

        controller.onMutedChanged(true)
        runCurrent()
        assertEquals(1, startedWrites, "mute write must wait for in-flight volume write to finish")

        allowFirstWriteFinish.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(42 to false, 42 to true), recordedConfigs)
        val saved = delegate.getConfig()
        assertEquals(42, saved.desktopVolumePercent)
        assertTrue(saved.desktopMuted)
    }

    @Test
    fun exitFlushAndPageScopeCancelWhileDebouncedWriteIsSuspendedPreservesVolume() = runTest {
        val delegate = FakePlayerInteractionSettingsRepository()
        val firstWriteEntered = CompletableDeferred<Unit>()
        val allowFirstWriteFinish = CompletableDeferred<Unit>()

        val gatedRepo = object : PlayerInteractionSettingsRepository by delegate {
            override suspend fun updateConfig(
                transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
            ): PlayerInteractionConfig {
                firstWriteEntered.complete(Unit)
                allowFirstWriteFinish.await()
                return delegate.updateConfig(transform)
            }
        }

        val pageScope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = DesktopVolumePersistenceController(
            repository = gatedRepo,
            scope = pageScope,
            debounceDelay = 250.milliseconds,
        )

        controller.onVolumeChanged(37)
        advanceTimeBy(250)
        runCurrent()
        assertTrue(firstWriteEntered.isCompleted, "debounced volume write should be suspended inside updateConfig")

        controller.flushPending()
        pageScope.cancel()
        runCurrent()
        assertEquals(100, delegate.getConfig().desktopVolumePercent, "write should still be awaiting latch")

        allowFirstWriteFinish.complete(Unit)
        advanceUntilIdle()

        assertEquals(37, delegate.getConfig().desktopVolumePercent)
        assertFalse(delegate.getConfig().desktopMuted)
    }

    @Test
    fun flushPendingFollowedImmediatelyByPageScopeCancelStillPersistsVolume() = runTest {
        val repo = FakePlayerInteractionSettingsRepository()
        val pageScope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = DesktopVolumePersistenceController(
            repository = repo,
            scope = pageScope,
            debounceDelay = 250.milliseconds,
        )

        controller.onVolumeChanged(68)
        controller.flushPending()
        pageScope.cancel()
        advanceUntilIdle()

        assertEquals(68, repo.getConfig().desktopVolumePercent)
    }

    @Test
    fun volumeAndMuteDuringSuspendedWriteSurvivePageScopeCancelAndPersistInOrder() = runTest {
        val delegate = FakePlayerInteractionSettingsRepository()
        val firstWriteEntered = CompletableDeferred<Unit>()
        val allowFirstWriteFinish = CompletableDeferred<Unit>()
        val recordedConfigs = mutableListOf<Pair<Int, Boolean>>()
        var startedWrites = 0

        val gatedRepo = object : PlayerInteractionSettingsRepository by delegate {
            override suspend fun updateConfig(
                transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
            ): PlayerInteractionConfig {
                startedWrites += 1
                if (startedWrites == 1) {
                    firstWriteEntered.complete(Unit)
                    allowFirstWriteFinish.await()
                }
                val updated = delegate.updateConfig(transform)
                recordedConfigs += updated.desktopVolumePercent to updated.desktopMuted
                return updated
            }
        }

        val pageScope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = DesktopVolumePersistenceController(
            repository = gatedRepo,
            scope = pageScope,
            debounceDelay = 250.milliseconds,
        )

        controller.onVolumeChanged(30)
        advanceTimeBy(250)
        runCurrent()
        assertTrue(firstWriteEntered.isCompleted)

        controller.onVolumeChanged(75)
        controller.onMutedChanged(true)
        controller.flushPending()
        pageScope.cancel()

        allowFirstWriteFinish.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(30 to false, 75 to true), recordedConfigs)
        val saved = delegate.getConfig()
        assertEquals(75, saved.desktopVolumePercent)
        assertTrue(saved.desktopMuted)
    }
}
