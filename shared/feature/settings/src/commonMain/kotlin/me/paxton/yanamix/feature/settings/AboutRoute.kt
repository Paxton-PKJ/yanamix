package me.paxton.yanamix.feature.settings

import androidx.compose.runtime.Composable

/**
 * 「关于」子页 route 包装。本页为只读页面，无状态流与写操作，故不引入 StateHolder：
 * 运行期信息由 app-shell 以 [AboutInfo] 直接传入（与 `DiagnosticsRoute` 接受 `PlatformDiagnosticsUiState` 同款）。
 */
@Composable
fun AboutRoute(
    info: AboutInfo,
    onNavigateToLicenses: () -> Unit,
) {
    AboutScreen(info = info, onNavigateToLicenses = onNavigateToLicenses)
}

/** 「开源许可」子页 route 包装：静态清单 + 点击跳项目主页，无状态流。 */
@Composable
fun OpenSourceLicensesRoute() {
    OpenSourceLicensesScreen()
}
