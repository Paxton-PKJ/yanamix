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
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.FontNameTableParser
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

class SettingsStateHolder(
    private val settingsStore: SettingsStore,
    private val settingsRepository: SettingsRepository,
    private val cacheCleaner: CacheCleaner?,
    private val danmakuSettingsRepository: DanmakuSettingsRepository,
    private val danmakuFontStore: DanmakuFontStore,
    private val tokenStore: TokenStore,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SettingsUiState>(
        SettingsUiState.Content(
            themeMode = settingsRepository.themeMode.value,
            selectedPalette = settingsRepository.selectedPalette.value,
            amoledBlack = settingsRepository.amoledBlack.value,
            dynamicColorEnabled = settingsRepository.dynamicColorEnabled.value,
            libraryDynamicThemeEnabled = settingsRepository.libraryDynamicThemeEnabled.value,
            detailDynamicThemeEnabled = settingsRepository.detailDynamicThemeEnabled.value,
            diagnosticsAvailable = true,
            aggregationEnabled = settingsRepository.aggregationEnabled.value,
            appDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
            preferredAudioLanguage = null,
            preferredSubtitleLanguage = null,
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        scope.launch {
            val cacheSize = withContext(Dispatchers.IO) {
                cacheCleaner?.totalSizeBytes() ?: 0L
            }
            val danmakuSources = danmakuSettingsRepository.getSources()
            val danmakuBlocklist = danmakuSettingsRepository.getBlocklist()
            val danmakuFonts = danmakuSettingsRepository.getFonts()
            val danmakuConfig = danmakuSettingsRepository.getConfig()
            val dandanplayAppId = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_ID) ?: ""
            val dandanplayAppSecret = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_SECRET) ?: ""
            val current = _state.value as? SettingsUiState.Content ?: return@launch
            _state.value = current.copy(
                preferredAudioLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey),
                preferredSubtitleLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredSubtitleLanguageKey),
                cacheSizeBytes = cacheSize,
                danmakuSources = danmakuSources,
                danmakuBlocklist = danmakuBlocklist,
                danmakuFonts = danmakuFonts,
                danmakuFontId = danmakuConfig.fontId,
                danmakuBold = danmakuConfig.bold,
                dandanplayAppId = dandanplayAppId,
                dandanplayAppSecret = dandanplayAppSecret,
            )
        }
        // 外观入口副标题跟随 SettingsRepository 主题模式 / 色源（调色板）/ AMOLED / 场景动态主题变化实时更新。
        scope.launch {
            settingsRepository.themeMode.collect { mode ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(themeMode = mode)
            }
        }
        scope.launch {
            settingsRepository.selectedPalette.collect { palette ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(selectedPalette = palette)
            }
        }
        scope.launch {
            settingsRepository.amoledBlack.collect { amoled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(amoledBlack = amoled)
            }
        }
        // 外观入口副标题色源片段随系统强调色开关（dynamicColorEnabled）切换为「系统强调色」/ 调色板名。
        scope.launch {
            settingsRepository.dynamicColorEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(dynamicColorEnabled = enabled)
            }
        }
        scope.launch {
            settingsRepository.libraryDynamicThemeEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(libraryDynamicThemeEnabled = enabled)
            }
        }
        scope.launch {
            settingsRepository.detailDynamicThemeEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(detailDynamicThemeEnabled = enabled)
            }
        }
        // 聚合模式总开关（ADR-0042）：随 SettingsRepository 变化实时反映到设置页开关。
        scope.launch {
            settingsRepository.aggregationEnabled.collect { enabled ->
                val current = _state.value as? SettingsUiState.Content ?: return@collect
                _state.value = current.copy(aggregationEnabled = enabled)
            }
        }
    }

    /** 切换聚合模式总开关（ADR-0042）。先乐观更新再持久化，与其它偏好写入同构。 */
    fun setAggregationEnabled(enabled: Boolean) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(aggregationEnabled = enabled)
        scope.launch { settingsRepository.setAggregationEnabled(enabled) }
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

    // ---- 弹幕字体管理（ADR-0035）----
    // 字体列表持久化在 DanmakuSettingsRepository（fonts 元数据），字体文件本身写入 app 私有 fonts 目录
    // （DanmakuFontStore）。导入时按字节解析 name table 取 family name 作显示名（解析失败回退文件名）。
    //
    // 注意：DanmakuConfig 同时承载字体与播放器面板 owns 的其它字段（opacity/speed/fontScale/…）。
    // 本 holder 仅追踪 fontId/bold，故写 config 时必须先读当前完整 config 再 merge 目标字段，否则会用
    // 默认值覆盖用户在播放器面板里设的透明度/速度等（read-merge-write，非“防御性兜底”）。

    /**
     * 导入一个用户选择的字体文件。校验扩展名为 .ttf/.otf，解析内部 family name 作显示名，生成随机 id，
     * 存盘文件名 `$id.$ext`，写文件 + 写 fonts 元数据。任意环节失败时显式回写错误文案，不伪造成功。
     */
    fun importDanmakuFont(fileName: String, bytes: ByteArray) {
        val current = _state.value as? SettingsUiState.Content ?: return
        val lower = fileName.lowercase()
        val ext = when {
            lower.endsWith(".ttf") -> "ttf"
            lower.endsWith(".otf") -> "otf"
            else -> null
        }
        if (ext == null) {
            _state.value = current.copy(
                danmakuFontError = localizedAppText(
                    simplifiedChinese = "仅支持 .ttf / .otf 字体文件",
                    english = "Only .ttf / .otf font files are supported.",
                ),
            )
            return
        }
        // 解析 family name；解析失败（非合法字体/结构异常）回退到去扩展名的文件名，不阻塞导入。
        val displayName = FontNameTableParser.parseFamilyName(
            bytes,
            preferredWindowsLanguageId = AppLanguageSettings.lockedDisplayLanguage.preferredFontLanguageId(),
        ) ?: fileName.substringBeforeLast('.', fileName)
        // id 用 8 字节随机 hex；与既有条目碰撞的概率可忽略，命中再导入一次即可。
        val id = kotlin.random.Random.nextBytes(8).joinToString("") { "%02x".format(it) }
        val storedFileName = "$id.$ext"
        val entry = DanmakuFontEntry(id = id, displayName = displayName, fileName = storedFileName)
        val updated = current.danmakuFonts + entry
        // 先乐观更新列表 + 清错误，再异步写盘；写盘失败回滚并显式报错。
        _state.value = current.copy(danmakuFonts = updated, danmakuFontError = null)
        scope.launch {
            val writeOk = runCatching {
                withContext(Dispatchers.IO) {
                    danmakuFontStore.saveFont(storedFileName, bytes)
                }
            }.isSuccess
            if (!writeOk) {
                // 写盘失败：回滚乐观更新，显式暴露错误（不吞为“成功无数据”）。
                danmakuSettingsRepository.setFonts(current.danmakuFonts)
                val latest = _state.value as? SettingsUiState.Content ?: return@launch
                _state.value = latest.copy(
                    danmakuFonts = current.danmakuFonts,
                    danmakuFontError = localizedAppText(
                        simplifiedChinese = "字体文件写入失败",
                        english = "Failed to write the font file.",
                    ),
                )
                return@launch
            }
            danmakuSettingsRepository.setFonts(updated)
        }
    }

    /**
     * 删除一个已导入字体。删除文件 + 更新 fonts 元数据；若被删字体正是当前选中，则清空选中回退默认。
     */
    fun deleteDanmakuFont(id: String) {
        val current = _state.value as? SettingsUiState.Content ?: return
        val target = current.danmakuFonts.firstOrNull { it.id == id } ?: return
        val updatedFonts = current.danmakuFonts.filterNot { it.id == id }
        val wasSelected = current.danmakuFontId == id
        _state.value = current.copy(
            danmakuFonts = updatedFonts,
            danmakuFontId = if (wasSelected) null else current.danmakuFontId,
            danmakuFontError = null,
        )
        scope.launch {
            danmakuSettingsRepository.setFonts(updatedFonts)
            if (wasSelected) {
                // 选中字体被删：清空 fontId 并持久化，避免 config 指向已不存在条目（read-merge-write）。
                persistDanmakuConfig { it.copy(fontId = null) }
            }
            // 删除字体文件本身；文件缺失视为已删（非错误）。
            withContext(Dispatchers.IO) {
                runCatching { danmakuFontStore.deleteFont(target.fileName) }
            }
        }
    }

    /**
     * 选择弹幕字体（null=默认字体）。仅持久化 config.fontId，字体列表不变。
     */
    fun selectDanmakuFont(id: String?) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(danmakuFontId = id)
        scope.launch { persistDanmakuConfig { it.copy(fontId = id) } }
    }

    /**
     * 切换弹幕粗体。仅持久化 config.bold。
     */
    fun toggleDanmakuBold(enabled: Boolean) {
        val current = _state.value as? SettingsUiState.Content ?: return
        _state.value = current.copy(danmakuBold = enabled)
        scope.launch { persistDanmakuConfig { it.copy(bold = enabled) } }
    }

    /** 清除字体导入/删除的即时错误提示。 */
    fun clearDanmakuFontError() {
        val current = _state.value as? SettingsUiState.Content ?: return
        if (current.danmakuFontError != null) {
            _state.value = current.copy(danmakuFontError = null)
        }
    }

    /**
     * 读当前完整 DanmakuConfig，套用 [transform] 后写回。保证只改目标字段，其余字段原样保留。
     */
    private suspend fun persistDanmakuConfig(transform: (DanmakuConfig) -> DanmakuConfig) {
        val cfg = danmakuSettingsRepository.getConfig()
        danmakuSettingsRepository.setConfig(transform(cfg))
    }
}

// TokenStore key for the dandanplay provider credentials. Kept in sync with
// DandanplayClient.TOKEN_KEY_APP_ID / TOKEN_KEY_APP_SECRET in danmaku-source-dandanplay. The settings
// feature must not depend on the concrete source module (ADR-0031), so the keys are duplicated here
// rather than imported; if they drift the provider's signed requests will use stale credentials.
private const val DANDANPLAY_TOKEN_KEY_APP_ID = "dandanplay.appId"
private const val DANDANPLAY_TOKEN_KEY_APP_SECRET = "dandanplay.appSecret"

/**
 * 将应用展示语言映射到 TTF/OTF name table 的 Windows 平台 languageID（ADR-0035），供 FontNameTableParser
 * 优先取对应语言的 family name。仅列出现有 AppDisplayLanguage 中字体名常带本地化的语种；其余返回 null，
 * 由 parser 回退英文(0x0409)再回退任意——不强行猜测。
 */
private fun AppDisplayLanguage.preferredFontLanguageId(): Int? = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> 0x0804 // zh-CN
    AppDisplayLanguage.TraditionalChinese -> 0x0404 // zh-TW
    AppDisplayLanguage.English -> 0x0409 // en-US
    AppDisplayLanguage.Japanese -> 0x0411 // ja
    AppDisplayLanguage.Korean -> 0x0412 // ko
    else -> null
}
