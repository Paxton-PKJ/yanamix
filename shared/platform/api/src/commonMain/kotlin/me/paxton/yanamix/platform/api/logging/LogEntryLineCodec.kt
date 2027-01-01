package me.paxton.yanamix.platform.api.logging

/**
 * [LogEntry] 与单行文本之间的编解码，供日志滚动文件使用。
 *
 * ## 为什么是自己写的行格式，而不是 JSON
 *
 * `platform/api` 是全仓的叶子模块（几乎所有模块都依赖它），当前 `commonMain` 只有
 * `kotlinx-coroutines-core` 一个依赖。为落盘引入 `kotlinx-serialization-json` 会让这个叶子的
 * 依赖面变宽，而这里要序列化的是一个**扁平的、字段全为 String/Long/枚举**的数据类——
 * JSON 的表达力用不上。故自己写格式，保持叶子模块零新增依赖。
 *
 * ## 格式
 *
 * 一条日志一行，行内是 TAB 分隔的 `key=value` 对：
 * ```
 * t=1717000000000<TAB>l=Info<TAB>g=Network<TAB>m=GET /Items → 200<TAB>x.http.status=200
 * ```
 * **只有一层转义。** [LogContext.extras] 不是嵌套结构，而是以 [EXTRA_KEY_PREFIX] 前缀平铺成
 * 同级的 `key=value` 对——这是本格式最关键的一处选择：嵌套会带来「在已转义的值里再转义一层」的
 * 双重转义，那正是这类手写格式最容易出错的地方。平铺后每个 key 和每个 value 都恰好被
 * [escape] 处理一次。
 *
 * 转义 5 个字符：`\` `TAB` `\n` `\r` `=`。转义 `=` 使得**每个字段里第一个未转义的 `=` 必然是
 * 分隔符**，解析无需回溯。转义 `\n` 使多行文本（如异常栈）不会破坏「一行一条」。
 *
 * 未知 key 在解码时忽略，缺失的可选 key 解为 null——两者共同保证向前兼容：将来给 [LogEntry]
 * 加字段，旧文件仍可读。
 */
internal object LogEntryLineCodec {
    private const val TIMESTAMP = "t"
    private const val LEVEL = "l"
    private const val TAG = "g"
    private const val MESSAGE = "m"
    private const val THROWABLE = "e"
    private const val STACK_TRACE = "s"
    private const val DOMAIN = "d"
    private const val OPERATION = "o"
    private const val TRACE_ID = "r"
    private const val REQUEST_ID = "q"
    private const val PAGE_SCOPE = "p"

    /** [LogContext.extras] 键的前缀，使其与上面的保留键不可能相撞。 */
    private const val EXTRA_KEY_PREFIX = "x."

    fun encode(entry: LogEntry): String {
        val parts = ArrayList<String>(11)
        parts += field(TIMESTAMP, entry.timestamp.toString())
        parts += field(LEVEL, entry.level.name)
        parts += field(TAG, entry.tag)
        parts += field(MESSAGE, entry.message)
        entry.throwableMessage?.let { parts += field(THROWABLE, it) }
        entry.stackTrace?.let { parts += field(STACK_TRACE, it) }
        entry.context?.domain?.let { parts += field(DOMAIN, it.name) }
        entry.context?.operation?.let { parts += field(OPERATION, it) }
        entry.traceId?.let { parts += field(TRACE_ID, it) }
        entry.requestId?.let { parts += field(REQUEST_ID, it) }
        entry.pageScope?.let { parts += field(PAGE_SCOPE, it) }
        entry.context?.extras?.forEach { (key, value) ->
            parts += field(EXTRA_KEY_PREFIX + key, value)
        }
        return parts.joinToString("\t")
    }

    /**
     * 解码一行。**返回 null 表示该行不可解析**（截断、损坏、或等级名已不存在），由调用方决定如何处置——
     * 本函数不抛异常，因为「进程被杀时最后一行只写了一半」是完全正常的情况，不是缺陷。
     */
    fun decode(line: String): LogEntry? {
        if (line.isEmpty()) return null
        val values = HashMap<String, String>()
        for (part in line.split('\t')) {
            if (part.isEmpty()) continue
            val separator = part.indexOf('=')
            if (separator <= 0) return null
            val key = unescape(part.substring(0, separator)) ?: return null
            val value = unescape(part.substring(separator + 1)) ?: return null
            values[key] = value
        }

        val timestamp = values[TIMESTAMP]?.toLongOrNull() ?: return null
        val level = values[LEVEL]?.let { name -> LogLevel.entries.firstOrNull { it.name == name } } ?: return null
        val tag = values[TAG] ?: return null
        val message = values[MESSAGE] ?: return null

        val domain = values[DOMAIN]?.let { name -> LogDomain.entries.firstOrNull { it.name == name } }
        val operation = values[OPERATION]
        val extras = values
            .filterKeys { it.startsWith(EXTRA_KEY_PREFIX) }
            .mapKeys { it.key.removePrefix(EXTRA_KEY_PREFIX) }
            .takeIf { it.isNotEmpty() }
        val context = if (domain == null && operation == null && extras == null) {
            null
        } else {
            LogContext(domain = domain, operation = operation, extras = extras)
        }

        return LogEntry(
            timestamp = timestamp,
            level = level,
            tag = tag,
            message = message,
            throwableMessage = values[THROWABLE],
            context = context,
            traceId = values[TRACE_ID],
            requestId = values[REQUEST_ID],
            pageScope = values[PAGE_SCOPE],
            stackTrace = values[STACK_TRACE],
        )
    }

    private fun field(key: String, value: String): String = "${escape(key)}=${escape(value)}"

    /** 转义 `\` `TAB` `\n` `\r` `=`。无需转义时原样返回（不分配）——本函数在每条日志的每个字段上调用。 */
    private fun escape(raw: String): String {
        if (raw.none { it == '\\' || it == '\t' || it == '\n' || it == '\r' || it == '=' }) return raw
        val builder = StringBuilder(raw.length + 8)
        for (character in raw) {
            when (character) {
                '\\' -> builder.append("\\\\")
                '\t' -> builder.append("\\t")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '=' -> builder.append("\\e")
                else -> builder.append(character)
            }
        }
        return builder.toString()
    }

    /** [escape] 的逆。返回 null 表示遇到非法转义序列（文件损坏），由 [decode] 整行丢弃。 */
    private fun unescape(raw: String): String? {
        if (!raw.contains('\\')) return raw
        val builder = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val character = raw[index]
            if (character != '\\') {
                builder.append(character)
                index += 1
                continue
            }
            if (index + 1 >= raw.length) return null
            when (raw[index + 1]) {
                '\\' -> builder.append('\\')
                't' -> builder.append('\t')
                'n' -> builder.append('\n')
                'r' -> builder.append('\r')
                'e' -> builder.append('=')
                else -> return null
            }
            index += 2
        }
        return builder.toString()
    }
}
