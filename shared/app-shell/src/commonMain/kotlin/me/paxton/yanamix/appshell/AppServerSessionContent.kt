package me.paxton.yanamix.appshell

import me.paxton.yanamix.ui.foundation.i18n.appStringResource
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.nav_open_server_management

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.state.EmptyState

internal data class ActiveServerContentTarget<T : Any>(
    val server: ServerProfile?,
    val holder: T?,
)

@Composable
internal fun <T : Any> ActiveServerContent(
    target: ActiveServerContentTarget<T>,
    strings: AppShellStrings,
    missingMessage: String,
    contentPadding: PaddingValues,
    label: String,
    onOpenServerManagement: () -> Unit,
    onRelogin: (ServerId) -> Unit,
    content: @Composable (ServerProfile, T) -> Unit,
) {
    AnimatedContent(
        targetState = target,
        transitionSpec = { fadeIn(tween()) togetherWith fadeOut(tween()) },
        label = label,
    ) { current ->
        val server = current.server
        when {
            server == null -> Box(Modifier.fillMaxSize().padding(contentPadding)) {
                MissingServerContent(
                    message = missingMessage,
                    onOpenServerManagement = onOpenServerManagement,
                )
            }
            !server.loggedIn -> Box(Modifier.fillMaxSize().padding(contentPadding)) {
                ServerReloginContent(
                    serverName = server.name,
                    strings = strings,
                    onRelogin = { onRelogin(server.id) },
                )
            }
            current.holder != null -> content(server, current.holder)
            else -> Box(Modifier.fillMaxSize().padding(contentPadding)) {
                MissingServerContent(
                    message = missingMessage,
                    onOpenServerManagement = onOpenServerManagement,
                )
            }
        }
    }
}

@Composable
internal fun ServerBoundContent(
    loggedIn: Boolean,
    serverId: ServerId,
    serverName: String,
    strings: AppShellStrings,
    contentPadding: PaddingValues,
    label: String,
    onRelogin: (ServerId) -> Unit,
    content: @Composable () -> Unit,
) {
    AnimatedContent(
        targetState = loggedIn,
        transitionSpec = { fadeIn(tween()) togetherWith fadeOut(tween()) },
        label = label,
    ) { sessionAvailable ->
        if (sessionAvailable) {
            content()
        } else {
            Box(Modifier.fillMaxSize().padding(contentPadding)) {
                ServerReloginContent(
                    serverName = serverName,
                    strings = strings,
                    onRelogin = { onRelogin(serverId) },
                )
            }
        }
    }
}

@Composable
internal fun MissingServerContent(
    message: String,
    onOpenServerManagement: () -> Unit,
    actionLabel: String = appStringResource(Res.string.nav_open_server_management),
) {
    EmptyState(
        message = message,
        actionLabel = actionLabel,
        onAction = onOpenServerManagement,
    )
}

@Composable
private fun ServerReloginContent(
    serverName: String,
    strings: AppShellStrings,
    onRelogin: () -> Unit,
) {
    MissingServerContent(
        message = strings.serverRequiresLogin(serverName),
        actionLabel = strings.relogin,
        onOpenServerManagement = onRelogin,
    )
}
