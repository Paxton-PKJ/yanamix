package me.paxton.yanamix.feature.logviewer

import androidx.compose.runtime.Composable
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.i18n.appStringResource
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.log_level_debug
import me.paxton.yanamix.ui.foundation.resources.log_level_error
import me.paxton.yanamix.ui.foundation.resources.log_level_info
import me.paxton.yanamix.ui.foundation.resources.log_level_verbose
import me.paxton.yanamix.ui.foundation.resources.log_level_warning

@Composable
internal fun LogLevel.localizedDisplayName(): String = appStringResource(
    when (this) {
        LogLevel.Verbose -> Res.string.log_level_verbose
        LogLevel.Debug -> Res.string.log_level_debug
        LogLevel.Info -> Res.string.log_level_info
        LogLevel.Warning -> Res.string.log_level_warning
        LogLevel.Error -> Res.string.log_level_error
    },
)
