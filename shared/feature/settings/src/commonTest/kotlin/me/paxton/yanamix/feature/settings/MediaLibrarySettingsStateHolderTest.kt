package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.settings.FakeSettingsRepository
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

@OptIn(ExperimentalCoroutinesApi::class)
class MediaLibrarySettingsStateHolderTest {
    @Test
    fun writeFailureLogsSanitizedEntryAndExposesLocalizedErrorWithoutRawException() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val logged = mutableListOf<Triple<LogLevel, String, String>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += Triple(level, tag, message)
            }
        }
        val holder = MediaLibrarySettingsStateHolder(
            repository = repository,
            scope = scope,
            writeErrors = SettingsWriteErrors(logger),
        )
        val rawCause = IllegalStateException("disk write denied at /var/private/media-library.db")
        repository.writeFailure = rawCause

        holder.setMediaImageQuality(MediaImageQuality.High)
        scope.advanceUntilIdle()

        assertEquals(
            presentOperationalError(OperationalErrorCode.SettingsSaveFailed),
            holder.state.value.writeError,
        )
        assertFalse(holder.state.value.writeError.orEmpty().contains("disk write denied"))
        assertFalse(holder.state.value.writeError.orEmpty().contains("/var/private/media-library.db"))

        val (level, tag, message) = logged.single()
        assertEquals(LogLevel.Error, level)
        assertEquals("MediaLibrarySettingsStateHolder", tag)
        assertFalse("/var/private/media-library.db" in message)
    }

    @Test
    fun writeSuccessViaSettingsWriteErrorsEmitsSingleInfoLog() = runTest {
        val repository = FakeSettingsRepository()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val logged = mutableListOf<Pair<LogLevel, LogContext?>>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += level to context
            }
        }
        val holder = MediaLibrarySettingsStateHolder(
            repository = repository,
            scope = scope,
            writeErrors = SettingsWriteErrors(logger),
        )

        holder.setMediaImageQuality(MediaImageQuality.High)
        scope.advanceUntilIdle()

        val (level, context) = logged.single()
        assertEquals(LogLevel.Info, level)
        assertEquals("settings_updated", context?.operation)
        assertEquals("media_image_quality", context?.extras?.get(LogContext.EXTRA_SETTING_KEY))
        assertEquals(MediaImageQuality.High.name, context?.extras?.get(LogContext.EXTRA_SETTING_VALUE))
    }
}
