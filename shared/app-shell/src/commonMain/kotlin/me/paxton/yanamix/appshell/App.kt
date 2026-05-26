package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.paxton.yanamix.appshell.di.platformFakeModule
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.dataFakeModule
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.ui.adaptive.AdaptiveScaffold
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayerFactory
import org.koin.compose.KoinApplication
import org.koin.compose.koinInject
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

val appShellModule = module {
    includes(dataFakeModule, platformFakeModule)
    singleOf(::FakeMediaPlayerFactory) bind MediaPlayerFactory::class
}

@Composable
fun YanamixApp() {
    KoinApplication(application = { modules(appShellModule) }) {
        YanamixTheme {
            AdaptiveScaffold(inputProfile = InputProfile.Touch) {
                AppShell()
            }
        }
    }
}

@Composable
private fun AppShell() {
    val nav = remember { AppNavigationState() }
    val currentRoute by nav.currentRoute.collectAsState()
    val serverRepo = koinInject<ServerRepository>()

    LaunchedEffect(Unit) {
        val result = serverRepo.servers()
        val servers = when (result) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> emptyList()
        }
        if (servers.isEmpty()) {
            nav.navigateTo(AppRoute.ServerManagement)
        } else {
            nav.setActiveServer(servers.first())
            nav.navigateTo(AppRoute.Library)
        }
    }

    val showNavBar = currentRoute !is AppRoute.Splash

    Scaffold(
        bottomBar = {
            if (showNavBar) {
                AppNavigationBar(
                    currentRoute = currentRoute,
                    onNavigate = { nav.navigateTo(it) },
                )
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (currentRoute) {
                is AppRoute.Splash -> SplashContent()
                is AppRoute.ServerManagement -> PlaceholderScreen("服务器管理")
                is AppRoute.Library -> PlaceholderScreen("媒体库")
                is AppRoute.Search -> PlaceholderScreen("搜索")
                is AppRoute.Settings -> PlaceholderScreen("设置")
                is AppRoute.Details -> PlaceholderScreen("详情: ${(currentRoute as AppRoute.Details).mediaRef.mediaId.value}")
                is AppRoute.Player -> PlaceholderScreen("播放: ${(currentRoute as AppRoute.Player).mediaRef.mediaId.value}")
                is AppRoute.Diagnostics -> PlaceholderScreen("诊断")
            }
        }
    }
}

@Composable
private fun SplashContent() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Yanamix",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "正在启动…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlaceholderScreen(title: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private data class NavItem(
    val route: AppRoute,
    val label: String,
)

@Composable
private fun AppNavigationBar(
    currentRoute: AppRoute,
    onNavigate: (AppRoute) -> Unit,
) {
    val items = listOf(
        NavItem(AppRoute.ServerManagement, "服务器"),
        NavItem(AppRoute.Library, "媒体库"),
        NavItem(AppRoute.Search, "搜索"),
        NavItem(AppRoute.Settings, "设置"),
    )

    NavigationBar {
        items.forEach { item ->
            val selected = currentRoute::class == item.route::class
            NavigationBarItem(
                selected = selected,
                onClick = { onNavigate(item.route) },
                icon = { Text(item.label.first().toString()) },
                label = { Text(item.label) },
            )
        }
    }
}
