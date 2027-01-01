package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.settings.FakeSettingsRepository
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.domain.settings.comparisonOrder

@OptIn(ExperimentalCoroutinesApi::class)
class AggregationSettingsStateHolderTest {
    @Test
    fun firstDetailedEntryInitializesFromCurrentBasicPresetAndThenStaysIndependent() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = AggregationSettingsStateHolder(repository, scope)

        holder.setBasicPreset(CrossServerRecommendationPreset.AudioQuality)
        scope.runCurrent()
        holder.setMode(CrossServerRecommendationMode.Detailed)
        scope.advanceUntilIdle()

        val initialized = holder.state.value.preferences.detailedOrder
        assertEquals(CrossServerRecommendationPreset.AudioQuality.comparisonOrder(), initialized)

        holder.setMode(CrossServerRecommendationMode.Basic)
        scope.runCurrent()
        holder.setBasicPreset(CrossServerRecommendationPreset.VideoQuality)
        scope.runCurrent()
        holder.setMode(CrossServerRecommendationMode.Detailed)
        scope.advanceUntilIdle()

        assertEquals(initialized, holder.state.value.preferences.detailedOrder)
    }

    @Test
    fun aggregationAndAutomaticSwitchesApplyTwoLevelDisabledMatrixWithoutClearingPreferences() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = AggregationSettingsStateHolder(repository, scope)

        assertFalse(holder.state.value.automaticRecommendationControlEnabled)
        assertFalse(holder.state.value.strategyControlsEnabled)

        holder.setAggregationEnabled(true)
        scope.advanceUntilIdle()
        assertTrue(holder.state.value.automaticRecommendationControlEnabled)
        assertTrue(holder.state.value.strategyControlsEnabled)

        holder.setAutomaticRecommendationEnabled(false)
        scope.advanceUntilIdle()
        assertTrue(holder.state.value.automaticRecommendationControlEnabled)
        assertFalse(holder.state.value.strategyControlsEnabled)
        assertEquals(CrossServerRecommendationPreset.VideoQuality, holder.state.value.preferences.basicPreset)
    }

    @Test
    fun buttonsAndResetPersistCompleteDetailedOrder() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = AggregationSettingsStateHolder(repository, scope)
        holder.setMode(CrossServerRecommendationMode.Detailed)
        scope.advanceUntilIdle()

        holder.moveDetailedCriterion(CrossServerComparisonCriterion.Resolution, 1)
        scope.advanceUntilIdle()
        assertEquals(CrossServerComparisonCriterion.Hdr, holder.state.value.preferences.detailedOrder?.first())

        holder.resetDetailedOrder()
        scope.advanceUntilIdle()
        assertEquals(
            CrossServerRecommendationPreset.VideoQuality.comparisonOrder(),
            holder.state.value.preferences.detailedOrder,
        )
    }

    @Test
    fun customHdrAndAudioOrdersPersistAndCanReturnToDefaults() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = AggregationSettingsStateHolder(repository, scope)
        val hdrOrder = CrossServerHdrType.entries.reversed()
        val audioOrder = CrossServerAudioCodec.entries.reversed()

        holder.setHdrOrder(hdrOrder)
        holder.setAudioCodecOrder(audioOrder)
        scope.advanceUntilIdle()

        assertEquals(hdrOrder, holder.state.value.preferences.hdrOrder)
        assertEquals(audioOrder, holder.state.value.preferences.audioCodecOrder)

        holder.setHdrOrder(null)
        holder.setAudioCodecOrder(null)
        scope.advanceUntilIdle()

        assertEquals(null, holder.state.value.preferences.hdrOrder)
        assertEquals(null, holder.state.value.preferences.audioCodecOrder)
    }

    @Test
    fun writeFailureKeepsLastPersistedStateAndExposesError() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = AggregationSettingsStateHolder(repository, scope)
        repository.writeFailure = IllegalStateException("settings write failed")

        holder.setAggregationEnabled(true)
        scope.advanceUntilIdle()

        assertFalse(holder.state.value.aggregationEnabled)
        assertNotNull(holder.state.value.writeError)
    }

    @Test
    fun detailedOrderWriteFailureKeepsLastPersistedPreferencesAndExposesError() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = AggregationSettingsStateHolder(repository, scope)
        holder.setMode(CrossServerRecommendationMode.Detailed)
        scope.advanceUntilIdle()
        val persisted = holder.state.value.preferences
        repository.writeFailure = IllegalStateException("settings write failed")

        holder.moveDetailedCriterion(CrossServerComparisonCriterion.Resolution, 1)
        scope.advanceUntilIdle()

        assertEquals(persisted, holder.state.value.preferences)
        assertNotNull(holder.state.value.writeError)
    }
}
