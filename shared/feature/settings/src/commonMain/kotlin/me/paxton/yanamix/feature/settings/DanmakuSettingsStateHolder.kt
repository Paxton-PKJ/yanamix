package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.FontNameTableParser
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.ui.foundation.text.FontPickFailureReason
import me.paxton.yanamix.ui.foundation.text.FontPickResult
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

/**
 * 「弹幕」设置子页状态持有者（ADR-0039）。从 [SettingsStateHolder] 拆出弹幕域的全部职责：
 * 弹幕源管理、关键词黑名单、字体导入/选择/粗体（ADR-0035）与 dandanplay 凭证（ADR-0011 安全存储）。
 *
 * 沿用 [SettingsStateHolder] 的既有约定：[MutableStateFlow] 为唯一真源，改动即乐观更新 + 异步持久化；
 * init 里一次性读入已存状态。持久化按操作顺序串行执行，并在仓储内基于最新值增量修改。
 */
class DanmakuSettingsStateHolder(
    private val danmakuSettingsRepository: DanmakuSettingsRepository,
    private val danmakuFontStore: DanmakuFontStore,
    private val tokenStore: TokenStore,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    private val _state = MutableStateFlow(DanmakuSettingsUiState())
    val state: StateFlow<DanmakuSettingsUiState> = _state.asStateFlow()
    private val operations = Mutex()
    // 只在首次读取窗口记录操作；读取结束后以持久快照为底重放，不让空白初始态抹掉已保存条目。
    private var initialized = false
    private val initialEdits = mutableListOf<(DanmakuSettingsUiState) -> DanmakuSettingsUiState>()
    private val initialSourceEdits = mutableListOf<(List<SourceRow>) -> List<SourceRow>>()
    private var sourceRows = emptyList<SourceRow>()
    private val sourceTargets = mutableListOf<SourceTarget>()

    private fun edit(transform: (DanmakuSettingsUiState) -> DanmakuSettingsUiState) {
        if (!initialized) initialEdits += transform
        _state.value = transform(_state.value)
    }

    private fun editSources(transform: (List<SourceRow>) -> List<SourceRow>) {
        if (!initialized) initialSourceEdits += transform
        sourceRows = transform(sourceRows)
        _state.value = _state.value.copy(sources = sourceRows.map { it.entry })
    }

    // UI 行使用本 Holder 生命周期内的目标身份。重复名称/地址按已持久化的同键出现次序定位，
    // 成功删除后同步修正后续目标的次序；新建行在添加成功后取得位置，不把组合期下标带入写入协程。
    private class SourceTarget(val entry: DanmakuSourceEntry, var occurrence: Int? = null) {
        fun matches(source: DanmakuSourceEntry) = source.providerId == entry.providerId &&
            source.name == entry.name && source.address == entry.address

        fun indexIn(sources: List<DanmakuSourceEntry>, expectedCount: Int): Int {
            val ordinal = storedOccurrence()
            val matchingIndices = sources.indices.filter { matches(sources[it]) }
            // 无持久化行 ID 时，外部增删相同键会让出现次序失效；显式报错，不能把编辑转给另一个重复源。
            check(matchingIndices.size == expectedCount) {
                resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.danmaku_source_changed)
            }
            return checkNotNull(matchingIndices.getOrNull(ordinal)) {
                resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.danmaku_source_changed)
            }
        }

        fun storedOccurrence(): Int = checkNotNull(occurrence) {
            resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.danmaku_source_not_saved)
        }
    }

    private data class SourceRow(val target: SourceTarget, val entry: DanmakuSourceEntry)

    private fun sourceIndex(target: SourceTarget, sources: List<DanmakuSourceEntry>): Int = target.indexIn(
        sources,
        expectedCount = sourceTargets.count { it.occurrence != null && it.matches(target.entry) },
    )

    private fun launchWrite(
        operation: String,
        settingKey: String,
        settingValue: () -> String,
        write: suspend () -> Unit,
    ) = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        currentCoroutineContext().ensureActive()
        operations.withLock {
            try {
                write()
                val valueSummary = settingValue()
                writeErrors.reportInfo(
                    tag = "DanmakuSettingsStateHolder",
                    operation = "settings_updated",
                    message = "Updated setting $settingKey=$valueSummary",
                    domain = LogDomain.Danmaku,
                    extras = mapOf(
                        LogContext.EXTRA_SETTING_KEY to settingKey,
                        LogContext.EXTRA_SETTING_VALUE to valueSummary,
                    ),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                writeErrors.report("DanmakuSettingsStateHolder", operation, error)
            }
        }
    }

    private fun launchLoad(isInitial: Boolean) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().ensureActive()
            operations.withLock {
                try {
                    val sources = danmakuSettingsRepository.getSources()
                    val blocklist = danmakuSettingsRepository.getBlocklist()
                    val fonts = danmakuSettingsRepository.getFonts()
                    val config = danmakuSettingsRepository.getConfig()
                    val dandanplayAppId = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_ID) ?: ""
                    val dandanplayAppSecret = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_SECRET) ?: ""
                    sourceTargets.clear()
                    val occurrences = mutableMapOf<DanmakuSourceEntry, Int>()
                    val loadedRows = sources.map { entry ->
                        val key = entry.copy(enabled = true)
                        val occurrence = occurrences[key] ?: 0
                        occurrences[key] = occurrence + 1
                        val target = SourceTarget(entry, occurrence)
                        sourceTargets += target
                        SourceRow(target, entry)
                    }
                    sourceRows = if (isInitial) {
                        initialSourceEdits.fold(loadedRows) { rows, transform -> transform(rows) }
                    } else {
                        loadedRows
                    }
                    val loaded = _state.value.copy(
                        enabled = config.enabled,
                        sources = sourceRows.map { it.entry },
                        blocklist = blocklist,
                        fonts = fonts,
                        fontId = config.fontId,
                        loadError = null,
                        loadErrorText = null,
                        dandanplayAppId = dandanplayAppId,
                        dandanplayAppSecret = dandanplayAppSecret,
                    )
                    _state.value = if (isInitial) {
                        initialEdits.fold(loaded) { state, transform -> transform(state) }
                    } else {
                        loaded
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    // 读取失败时保留占位展示并显式提示，绝不把占位状态写回持久化存储，也不标为设置写入失败。
                    _state.value = _state.value.copy(
                        loadError = "Failed to load danmaku settings. Showing placeholders; stored data was not modified.",
                        loadErrorText = UiText.Resource(AppStrings.danmaku_settings_load_error),
                    )
                    writeErrors.reportRead("DanmakuSettingsStateHolder", "读取弹幕设置", error)
                } finally {
                    if (isInitial) {
                        initialized = true
                        initialEdits.clear()
                        initialSourceEdits.clear()
                    }
                }
            }
        }
    }

    init {
        launchLoad(isInitial = true)
    }

    fun reload() {
        launchLoad(isInitial = false)
    }

    // ---- 弹幕源管理 ----

    fun toggleEnabled(enabled: Boolean) {
        edit { it.copy(enabled = enabled) }
        launchWrite("弹幕总开关", "danmaku_enabled", { enabled.toString() }) {
            persistConfig { it.copy(enabled = enabled) }
        }
    }

    fun toggleSource(index: Int, enabled: Boolean) {
        val target = sourceRows[index].target
        editSources { rows ->
            rows.map { row ->
                if (row.target === target) row.copy(entry = row.entry.copy(enabled = enabled)) else row
            }
        }
        launchWrite("弹幕源开关", "danmaku_source_enabled", { "${target.entry.providerId}:$enabled" }) {
            danmakuSettingsRepository.updateSources { sources ->
                val targetIndex = sourceIndex(target, sources)
                sources.mapIndexed { i, source -> if (i == targetIndex) source.copy(enabled = enabled) else source }
            }
        }
    }

    fun deleteSource(index: Int) {
        val target = sourceRows[index].target
        if (target.entry.providerId == DanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID) return
        editSources { rows -> rows.filterNot { it.target === target } }
        launchWrite("删除弹幕源", "danmaku_source_deleted", { target.entry.providerId }) {
            var deletedOccurrence: Int? = null
            danmakuSettingsRepository.updateSources { sources ->
                deletedOccurrence = target.storedOccurrence()
                val targetIndex = sourceIndex(target, sources)
                sources.filterIndexed { i, _ -> i != targetIndex }
            }
            target.occurrence = null
            sourceTargets.remove(target)
            sourceTargets.filter { it !== target && it.matches(target.entry) }.forEach { other ->
                other.occurrence?.let { if (it > checkNotNull(deletedOccurrence)) other.occurrence = it - 1 }
            }
        }
    }

    /**
     * 添加兼容弹弹play协议的自部署弹幕源（ADR-0032）。providerId 固定为 dandanplay-compatible，
     * 用户只填名称和地址。
     */
    fun addSource(name: String, address: String) {
        val providerId = "dandanplay-compatible"
        val entry = DanmakuSourceEntry(
            providerId = providerId,
            name = name,
            enabled = true,
            address = address,
        )
        val target = SourceTarget(entry)
        editSources { it + SourceRow(target, entry) }
        val sanitizedHost = sanitizeDanmakuSourceHost(address)
        launchWrite("添加弹幕源", "danmaku_source_added", { "$providerId:$sanitizedHost" }) {
            val persisted = danmakuSettingsRepository.updateSources { it + entry }
            target.occurrence = persisted.count { target.matches(it) } - 1
            sourceTargets += target
        }
    }

    /**
     * 持久化弹弹play 凭证到安全存储。AppId/AppSecret 走 TokenStore（ADR-0011 安全存储边界）。
     */
    fun saveDandanplayCredentials(appId: String, appSecret: String) {
        edit { it.copy(dandanplayAppId = appId, dandanplayAppSecret = appSecret) }
        val summary = "has_app_id=${appId.isNotBlank()},has_app_secret=${appSecret.isNotBlank()}"
        launchWrite("弹幕源凭证", "danmaku_credentials", { summary }) {
            tokenStore.write(DANDANPLAY_TOKEN_KEY_APP_ID, appId.ifBlank { null })
            tokenStore.write(DANDANPLAY_TOKEN_KEY_APP_SECRET, appSecret.ifBlank { null })
        }
    }

    // ---- 关键词黑名单 ----

    fun addBlocklistEntry(pattern: String, isRegex: Boolean) {
        val current = _state.value
        if (pattern.isBlank()) return
        if (current.blocklist.any { it.pattern == pattern }) return
        edit { state ->
            state.copy(blocklist = if (state.blocklist.any { it.pattern == pattern }) state.blocklist
                else state.blocklist + BlocklistEntry(pattern = pattern, isRegex = isRegex, enabled = true))
        }
        launchWrite("添加弹幕屏蔽词", "danmaku_blocklist_added", { "isRegex=$isRegex,length=${pattern.length}" }) {
            danmakuSettingsRepository.updateBlocklist { entries ->
                if (entries.any { it.pattern == pattern }) entries else entries + BlocklistEntry(pattern, isRegex)
            }
        }
    }

    fun removeBlocklistEntry(pattern: String) {
        edit { state -> state.copy(blocklist = state.blocklist.filterNot { it.pattern == pattern }) }
        launchWrite("删除弹幕屏蔽词", "danmaku_blocklist_removed", { "length=${pattern.length}" }) {
            danmakuSettingsRepository.updateBlocklist { entries -> entries.filterNot { it.pattern == pattern } }
        }
    }

    fun toggleBlocklistEntry(pattern: String, enabled: Boolean) {
        edit { state ->
            state.copy(blocklist = state.blocklist.map { entry ->
                if (entry.pattern == pattern) entry.copy(enabled = enabled) else entry
            })
        }
        launchWrite("弹幕屏蔽词开关", "danmaku_blocklist_toggled", { "enabled=$enabled,length=${pattern.length}" }) {
            danmakuSettingsRepository.updateBlocklist { entries ->
                entries.map { if (it.pattern == pattern) it.copy(enabled = enabled) else it }
            }
        }
    }

    // ---- 弹幕字体管理（ADR-0035）----
    // 字体列表持久化在 DanmakuSettingsRepository（fonts 元数据），字体文件本身写入 app 私有 fonts 目录
    // （DanmakuFontStore）。导入时按字节解析 name table 取 family name 作显示名（解析失败回退文件名）。
    //
    // 注意：DanmakuConfig 同时承载字体与播放器面板 owns 的其它字段（opacity/speed/fontScale/…）。
    // 本 holder 仅追踪 fontId/bold，故写 config 时必须先读当前完整 config 再 merge 目标字段，否则会用
    // 默认值覆盖用户在播放器面板里设的透明度/速度等；合并由仓储的原子更新完成。

    /**
     * 处理系统字体文件选择器的结构化结果：选中时委托 [importFont]；用户取消保持静默；
     * 选择器不可用、对话框异常或读取失败时记录脱敏告警并回写本地化错误文案。
     */
    fun handleFontPickResult(result: FontPickResult) {
        when (result) {
            is FontPickResult.Picked -> importFont(result.pick.fileName, result.pick.bytes)
            FontPickResult.Cancelled -> Unit
            is FontPickResult.Failed -> {
                writeErrors.reportWarning(
                    tag = "DanmakuSettingsStateHolder",
                    operation = "font_pick:${result.reason.name}",
                    error = result.cause,
                )
                val messageKey = when (result.reason) {
                    FontPickFailureReason.PickerUnavailable -> AppStrings.danmaku_font_picker_unavailable
                    FontPickFailureReason.DialogFailed -> AppStrings.danmaku_font_picker_failed
                    FontPickFailureReason.ReadFailed -> AppStrings.danmaku_font_read_failed
                }
                edit { state ->
                    state.copy(fontError = UiText.Resource(messageKey))
                }
            }
        }
    }

    /**
     * 导入一个用户选择的字体文件。校验扩展名为 .ttf/.otf，解析内部 family name 作显示名，生成随机 id，
     * 存盘文件名 `$id.$ext`，写文件 + 写 fonts 元数据。任意环节失败时显式回写错误文案，不伪造成功。
     */
    fun importFont(fileName: String, bytes: ByteArray) {
        val lower = fileName.lowercase()
        val ext = when {
            lower.endsWith(".ttf") -> "ttf"
            lower.endsWith(".otf") -> "otf"
            else -> null
        }
        if (ext == null) {
            edit { state ->
                state.copy(
                    fontError = UiText.Resource(AppStrings.danmaku_font_unsupported_format),
                )
            }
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
        // 先乐观更新列表 + 清错误，再异步写盘；写盘失败回滚并显式报错。
        edit { it.copy(fonts = it.fonts + entry, fontError = null) }
        launchWrite("导入弹幕字体", "danmaku_font_imported", { "id=$id,ext=$ext" }) {
            try {
                withContext(Dispatchers.IO) {
                    danmakuFontStore.saveFont(storedFileName, bytes)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                // 文件未落盘时只移除本次乐观条目，不能把旧字体列表写回覆盖后续导入。
                _state.value = _state.value.copy(
                    fonts = _state.value.fonts.filterNot { it.id == id },
                    fontError = UiText.Resource(AppStrings.danmaku_font_write_failed),
                )
                throw error
            }
            danmakuSettingsRepository.updateFonts { it + entry }
        }
    }

    /**
     * 删除一个已导入字体。删除文件 + 更新 fonts 元数据；若被删字体正是当前选中，则清空选中回退默认。
     */
    fun deleteFont(id: String) {
        edit { state ->
            state.copy(
                fonts = state.fonts.filterNot { it.id == id },
                fontId = if (state.fontId == id) null else state.fontId,
                fontError = null,
            )
        }
        launchWrite("删除弹幕字体", "danmaku_font_deleted", { id }) {
            var target: DanmakuFontEntry? = null
            danmakuSettingsRepository.updateFonts { fonts ->
                target = fonts.firstOrNull { it.id == id }
                fonts.filterNot { it.id == id }
            }
            // 以最新配置判断选择：播放面板可能在本页初始化后切换字体，不能用本页旧快照清掉新选择。
            persistConfig { if (it.fontId == id) it.copy(fontId = null) else it }
            // 删除字体文件本身；文件缺失视为已删（非错误）。
            withContext(Dispatchers.IO) {
                target?.let { danmakuFontStore.deleteFont(it.fileName) }
            }
        }
    }

    /**
     * 选择弹幕字体（null=默认字体）。仅持久化 config.fontId，字体列表不变。
     */
    fun selectFont(id: String?) {
        edit { it.copy(fontId = id) }
        launchWrite("选择弹幕字体", "danmaku_font_selected", { id ?: "default" }) {
            persistConfig { it.copy(fontId = id) }
        }
    }

    /** 清除字体导入/删除的即时错误提示。 */
    fun clearFontError() {
        edit { it.copy(fontError = null) }
    }

    /** 清除加载失败的即时错误提示。 */
    fun clearLoadError() {
        edit { it.copy(loadError = null, loadErrorText = null) }
    }

    /**
     * 读当前完整 DanmakuConfig，套用 [transform] 后写回。保证只改目标字段，其余字段原样保留。
     */
    private suspend fun persistConfig(transform: (DanmakuConfig) -> DanmakuConfig) {
        danmakuSettingsRepository.updateConfig(transform)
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

private fun sanitizeDanmakuSourceHost(rawAddress: String): String {
    val trimmed = rawAddress.trim()
    val schemeIndex = trimmed.indexOf("://")
    if (schemeIndex <= 0) return "[REDACTED]"
    val scheme = trimmed.substring(0, schemeIndex).lowercase()
    val afterScheme = trimmed.substring(schemeIndex + 3)
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    return if (hostPort.isNotBlank()) "$scheme://$hostPort" else "[REDACTED]"
}
