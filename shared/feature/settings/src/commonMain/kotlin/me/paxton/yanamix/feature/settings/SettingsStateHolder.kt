package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class SettingsStateHolder(
    private val settingsStore: SettingsStore,
    private val cacheCleaner: CacheCleaner?,
    private val danmakuSettingsRepository: DanmakuSettingsRepository,
    private val tokenStore: TokenStore,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SettingsUiState>(
        SettingsUiState.Content(
            isDarkTheme = true,
            diagnosticsAvailable = true,
            appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
            preferredAudioLanguage = null,
            preferredSubtitleLanguage = null,
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        scope.launch {
            val dark = settingsStore.readBoolean("dark_theme") ?: true
            val cacheSize = withContext(Dispatchers.IO) {
                cacheCleaner?.totalSizeBytes() ?: 0L
            }
            val danmakuSources = danmakuSettingsRepository.getSources()
            val danmakuBlocklist = danmakuSettingsRepository.getBlocklist()
            val dandanplayAppId = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_ID) ?: ""
            val dandanplayAppSecret = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_SECRET) ?: ""
            _state.value = SettingsUiState.Content(
                isDarkTheme = dark,
                diagnosticsAvailable = true,
                appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
                preferredAudioLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey),
                preferredSubtitleLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredSubtitleLanguageKey),
                cacheSizeBytes = cacheSize,
                danmakuSources = danmakuSources,
                danmakuBlocklist = danmakuBlocklist,
                dandanplayAppId = dandanplayAppId,
                dandanplayAppSecret = dandanplayAppSecret,
            )
        }
    }

    fun toggleTheme() {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(isDarkTheme = !current.isDarkTheme)
    }

    fun selectPreferredAudioLanguage(languageCode: String?) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(preferredAudioLanguage = languageCode)
        scope.launch {
            settingsStore.writeString(PlaybackLanguageSettings.preferredAudioLanguageKey, languageCode)
        }
    }

    fun selectPreferredSubtitleLanguage(languageCode: String?) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(preferredSubtitleLanguage = languageCode)
        scope.launch {
            settingsStore.writeString(PlaybackLanguageSettings.preferredSubtitleLanguageKey, languageCode)
        }
    }

    fun clearCache() {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(isClearingCache = true)
        scope.launch {
            withContext(Dispatchers.IO) {
                cacheCleaner?.clearAll()
            }
            val newSize = withContext(Dispatchers.IO) {
                cacheCleaner?.totalSizeBytes() ?: 0L
            }
            val latest = _state.value as? SettingsUiState.Content ?: return@launch
            _state.value = latest.copy(
                cacheSizeBytes = newSize,
                isClearingCache = false,
            )
        }
    }

    // ---- 弹幕源管理 ----

    fun toggleDanmakuSource(providerId: String, enabled: Boolean) {
        val current = _state.value as? SettingsUiState.Content ?: return
        val updated = current.danmakuSources.map { source ->
            if (source.providerId == providerId) source.copy(enabled = enabled) else source
        }
        _state.value = current.copy(danmakuSources = updated)
        scope.launch { danmakuSettingsRepository.setSources(updated) }
    }

    fun deleteDanmakuSource(providerId: String) {
        val current = _state.value as? SettingsUiState.Content ?: return
        val updated = current.danmakuSources.filterNot { it.providerId == providerId }
        _state.value = current.copy(danmakuSources = updated)
        scope.launch { danmakuSettingsRepository.setSources(updated) }
    }

    /**
     * 添加兼容弹弹play协议的自部署弹幕源（ADR-0032）。providerId 固定为 dandanplay-compatible，
     * 用户只填名称和地址。
     */
    fun addDanmakuSource(name: String, address: String) {
        val current = _state.value as? SettingsUiState.Content ?: return
        val providerId = "dandanplay-compatible"
        val updated = current.danmakuSources + DanmakuSourceEntry(
            providerId = providerId,
            name = name,
            enabled = true,
            address = address,
        )
        _state.value = current.copy(danmakuSources = updated)
        scope.launch { danmakuSettingsRepository.setSources(updated) }
    }

    /**
     * 持久化弹弹play 凭证到安全存储。AppId/AppSecret 走 TokenStore（ADR-0011 安全存储边界）。
     */
    fun saveDandanplayCredentials(appId: String, appSecret: String) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(dandanplayAppId = appId, dandanplayAppSecret = appSecret)
        scope.launch {
            tokenStore.write(DANDANPLAY_TOKEN_KEY_APP_ID, appId.ifBlank { null })
            tokenStore.write(DANDANPLAY_TOKEN_KEY_APP_SECRET, appSecret.ifBlank { null })
        }
    }

    // ---- 关键词黑名单 ----

    fun addBlocklistEntry(pattern: String, isRegex: Boolean) {
        val current = _state.value as? SettingsUiState.Content ?: return
        if (pattern.isBlank()) return
        if (current.danmakuBlocklist.any { it.pattern == pattern }) return
        val updated = current.danmakuBlocklist + BlocklistEntry(pattern = pattern, isRegex = isRegex, enabled = true)
        _state.value = current.copy(danmakuBlocklist = updated)
        scope.launch { danmakuSettingsRepository.setBlocklist(updated) }
    }

    fun removeBlocklistEntry(pattern: String) {
        val current = _state.value as? SettingsUiState.Content ?: return
        val updated = current.danmakuBlocklist.filterNot { it.pattern == pattern }
        _state.value = current.copy(danmakuBlocklist = updated)
        scope.launch { danmakuSettingsRepository.setBlocklist(updated) }
    }

    fun toggleBlocklistEntry(pattern: String, enabled: Boolean) {
        val current = _state.value as? SettingsUiState.Content ?: return
        val updated = current.danmakuBlocklist.map { entry ->
            if (entry.pattern == pattern) entry.copy(enabled = enabled) else entry
        }
        _state.value = current.copy(danmakuBlocklist = updated)
        scope.launch { danmakuSettingsRepository.setBlocklist(updated) }
    }
}

// TokenStore key for the dandanplay provider credentials. Kept in sync with
// DandanplayClient.TOKEN_KEY_APP_ID / TOKEN_KEY_APP_SECRET in danmaku-source-dandanplay. The settings
// feature must not depend on the concrete source module (ADR-0031), so the keys are duplicated here
// rather than imported; if they drift the provider's signed requests will use stale credentials.
private const val DANDANPLAY_TOKEN_KEY_APP_ID = "dandanplay.appId"
private const val DANDANPLAY_TOKEN_KEY_APP_SECRET = "dandanplay.appSecret"
