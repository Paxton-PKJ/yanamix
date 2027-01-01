package me.paxton.yanamix.ui.foundation.state

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.spacingM
import kotlin.time.Duration

@Composable
fun LoadingState(
    modifier: Modifier = Modifier,
    message: String? = null,
    visibilityDelay: Duration = Duration.ZERO,
) {
    var visible by remember(visibilityDelay) {
        mutableStateOf(visibilityDelay == Duration.ZERO)
    }

    LaunchedEffect(visibilityDelay) {
        if (visibilityDelay == Duration.ZERO) {
            visible = true
        } else {
            visible = false
            delay(visibilityDelay)
            visible = true
        }
    }

    if (!visible) {
        Box(modifier = modifier.fillMaxSize())
    } else {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(48.dp)
                        .then(
                            if (message == null) {
                                Modifier.statusLiveRegion(StatusLiveRegionRole.Progress)
                            } else {
                                Modifier
                            },
                        ),
                    color = MaterialTheme.colorScheme.primary,
                )
                if (message != null) {
                    Spacer(modifier = Modifier.height(spacingM))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.statusLiveRegion(StatusLiveRegionRole.Progress),
                    )
                }
            }
        }
    }
}
