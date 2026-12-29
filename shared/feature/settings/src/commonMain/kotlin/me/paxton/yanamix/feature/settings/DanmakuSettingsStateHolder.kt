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
import me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.FontNameTableParser
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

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

    private fun launchWrite(operation: String, write: suspend () -> Unit) = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        currentCoroutineContext().ensureActive()
        operations.withLock {
            try {
                write()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                writeErrors.report("DanmakuSettingsStateHolder", operation, error)
            }
        }
    }

    init {
        launchWrite("读取弹幕设置") {
            val sources = danmakuSettingsRepository.getSources()
            val blocklist = danmakuSettingsRepository.getBlocklist()
            val fonts = danmakuSettingsRepository.getFonts()
            val config = danmakuSettingsRepository.getConfig()
            val dandanplayAppId = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_ID) ?: ""
            val dandanplayAppSecret = tokenStore.read(DANDANPLAY_TOKEN_KEY_APP_SECRET) ?: ""
            _state.value = _state.value.copy(
                enabled = config.enabled,
                sources = sources,
                blocklist = blocklist,
                fonts = fonts,
                fontId = config.fontId,
                dandanplayAppId = dandanplayAppId,
                dandanplayAppSecret = dandanplayAppSecret,
            )
        }
    }

    // ---- 弹幕源管理 ----

    fun toggleEnabled(enabled: Boolean) {
        val current = _state.value
        _state.value = current.copy(enabled = enabled)
        launchWrite("弹幕总开关") { persistConfig { it.copy(enabled = enabled) } }
    }

    fun toggleSource(index: Int, enabled: Boolean) {
        val current = _state.value
        val updated = current.sources.mapIndexed { sourceIndex, source ->
            if (sourceIndex == index) source.copy(enabled = enabled) else source
        }
        _state.value = current.copy(sources = updated)
        launchWrite("弹幕源开关") {
            danmakuSettingsRepository.updateSources { sources ->
                sources.mapIndexed { i, source -> if (i == index) source.copy(enabled = enabled) else source }
            }
        }
    }

    fun deleteSource(index: Int) {
        val current = _state.value
        val target = current.sources[index]
        if (target.providerId == RealDanmakuSettingsRepository.BUILTIN_DANDANPLAY_PROVIDER_ID) return
        val updated = current.sources.filterIndexed { sourceIndex, _ -> sourceIndex != index }
        _state.value = current.copy(sources = updated)
        launchWrite("删除弹幕源") {
            danmakuSettingsRepository.updateSources { sources -> sources.filterIndexed { i, _ -> i != index } }
        }
    }

    /**
     * 添加兼容弹弹play协议的自部署弹幕源（ADR-0032）。providerId 固定为 dandanplay-compatible，
     * 用户只填名称和地址。
     */
    fun addSource(name: String, address: String) {
        val current = _state.value
        val providerId = "dandanplay-compatible"
        val entry = DanmakuSourceEntry(
            providerId = providerId,
            name = name,
            enabled = true,
            address = address,
        )
        _state.value = current.copy(sources = current.sources + entry)
        launchWrite("添加弹幕源") { danmakuSettingsRepository.updateSources { it + entry } }
    }

    /**
     * 持久化弹弹play 凭证到安全存储。AppId/AppSecret 走 TokenStore（ADR-0011 安全存储边界）。
     */
    fun saveDandanplayCredentials(appId: String, appSecret: String) {
        val current = _state.value
        _state.value = current.copy(dandanplayAppId = appId, dandanplayAppSecret = appSecret)
        launchWrite("弹幕源凭证") {
            tokenStore.write(DANDANPLAY_TOKEN_KEY_APP_ID, appId.ifBlank { null })
            tokenStore.write(DANDANPLAY_TOKEN_KEY_APP_SECRET, appSecret.ifBlank { null })
        }
    }

    // ---- 关键词黑名单 ----

    fun addBlocklistEntry(pattern: String, isRegex: Boolean) {
        val current = _state.value
        if (pattern.isBlank()) return
        if (current.blocklist.any { it.pattern == pattern }) return
        val updated = current.blocklist + BlocklistEntry(pattern = pattern, isRegex = isRegex, enabled = true)
        _state.value = current.copy(blocklist = updated)
        launchWrite("添加弹幕屏蔽词") {
            danmakuSettingsRepository.updateBlocklist { entries ->
                if (entries.any { it.pattern == pattern }) entries else entries + BlocklistEntry(pattern, isRegex)
            }
        }
    }

    fun removeBlocklistEntry(pattern: String) {
        val current = _state.value
        val updated = current.blocklist.filterNot { it.pattern == pattern }
        _state.value = current.copy(blocklist = updated)
        launchWrite("删除弹幕屏蔽词") {
            danmakuSettingsRepository.updateBlocklist { entries -> entries.filterNot { it.pattern == pattern } }
        }
    }

    fun toggleBlocklistEntry(pattern: String, enabled: Boolean) {
        val current = _state.value
        val updated = current.blocklist.map { entry ->
            if (entry.pattern == pattern) entry.copy(enabled = enabled) else entry
        }
        _state.value = current.copy(blocklist = updated)
        launchWrite("弹幕屏蔽词开关") {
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
     * 导入一个用户选择的字体文件。校验扩展名为 .ttf/.otf，解析内部 family name 作显示名，生成随机 id，
     * 存盘文件名 `$id.$ext`，写文件 + 写 fonts 元数据。任意环节失败时显式回写错误文案，不伪造成功。
     */
    fun importFont(fileName: String, bytes: ByteArray) {
        val current = _state.value
        val lower = fileName.lowercase()
        val ext = when {
            lower.endsWith(".ttf") -> "ttf"
            lower.endsWith(".otf") -> "otf"
            else -> null
        }
        if (ext == null) {
            _state.value = current.copy(
                fontError = localizedAppText(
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
        val updated = current.fonts + entry
        // 先乐观更新列表 + 清错误，再异步写盘；写盘失败回滚并显式报错。
        _state.value = current.copy(fonts = updated, fontError = null)
        launchWrite("导入弹幕字体") {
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
                    fontError = localizedAppText(
                        simplifiedChinese = "字体文件写入失败",
                        english = "Failed to write the font file.",
                    ),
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
        val current = _state.value
        val target = current.fonts.firstOrNull { it.id == id } ?: return
        val updatedFonts = current.fonts.filterNot { it.id == id }
        val wasSelected = current.fontId == id
        _state.value = current.copy(
            fonts = updatedFonts,
            fontId = if (wasSelected) null else current.fontId,
            fontError = null,
        )
        launchWrite("删除弹幕字体") {
            danmakuSettingsRepository.updateFonts { fonts -> fonts.filterNot { it.id == id } }
            // 以最新配置判断选择：播放面板可能在本页初始化后切换字体，不能用本页旧快照清掉新选择。
            persistConfig { if (it.fontId == id) it.copy(fontId = null) else it }
            // 删除字体文件本身；文件缺失视为已删（非错误）。
            withContext(Dispatchers.IO) {
                danmakuFontStore.deleteFont(target.fileName)
            }
        }
    }

    /**
     * 选择弹幕字体（null=默认字体）。仅持久化 config.fontId，字体列表不变。
     */
    fun selectFont(id: String?) {
        val current = _state.value
        _state.value = current.copy(fontId = id)
        launchWrite("选择弹幕字体") { persistConfig { it.copy(fontId = id) } }
    }

    /** 清除字体导入/删除的即时错误提示。 */
    fun clearFontError() {
        val current = _state.value
        if (current.fontError != null) {
            _state.value = current.copy(fontError = null)
        }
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
