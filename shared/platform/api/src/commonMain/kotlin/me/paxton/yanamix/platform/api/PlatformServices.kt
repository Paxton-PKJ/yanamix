package me.paxton.yanamix.platform.api

import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider

interface PlatformServices {
    val tokenStore: TokenStore
    val secureStorage: SecureStorage
    val settingsStore: SettingsStore
    val systemLanguageProvider: SystemLanguageProvider
    val systemAppearanceProvider: SystemAppearanceProvider
    val networkMonitor: NetworkMonitor
    val fileSystem: AppFileSystem
    val logger: AppLogger
    val crashReporter: CrashReporter
}
