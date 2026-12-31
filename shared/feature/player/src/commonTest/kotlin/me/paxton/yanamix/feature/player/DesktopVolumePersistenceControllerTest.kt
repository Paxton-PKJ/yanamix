package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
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
}
