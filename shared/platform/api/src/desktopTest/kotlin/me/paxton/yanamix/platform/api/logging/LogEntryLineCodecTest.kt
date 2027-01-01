package me.paxton.yanamix.platform.api.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [LogEntryLineCodec] 的编解码契约。
 *
 * 这是落盘格式的正确性底座：日志文本里必然出现 URL（含 `=` 的查询串）、异常栈（含换行）、
 * 中日文与 emoji。任何一类没被转义干净，就会在读回时把一行拆成两行、或把一个字段的值切到另一个键上——
 * 而那种损坏只在真机日志里才显形。故此处逐类钉住。
 */
class LogEntryLineCodecTest {

    private fun roundTrip(entry: LogEntry): LogEntry? = LogEntryLineCodec.decode(LogEntryLineCodec.encode(entry))

    @Test
    fun minimalEntryRoundTrips() {
        val entry = LogEntry(
            timestamp = 1_717_000_000_000L,
            level = LogLevel.Info,
            tag = "CachingMediaRepository",
            message = "读取媒体库列表",
        )

        assertEquals(entry, roundTrip(entry))
    }

    @Test
    fun fullyPopulatedEntryRoundTrips() {
        val entry = LogEntry(
            timestamp = 1_717_000_000_123L,
            level = LogLevel.Warning,
            tag = "CachingMediaRepository",
            message = "陈旧命中，后台回源",
            throwableMessage = "IOException: connection reset",
            context = LogContext(
                domain = LogDomain.Library,
                operation = "获取继续观看",
                extras = mapOf(
                    LogContext.EXTRA_CACHE_RESULT to LogContext.CACHE_RESULT_HIT_STALE,
                    LogContext.EXTRA_SERVER_NAME to "家庭影院",
                ),
            ),
            traceId = "trace-8f2c1a",
            requestId = "req-41d0",
            pageScope = "Library",
        )

        assertEquals(entry, roundTrip(entry))
    }

    /**
     * 五个被转义的字符逐个进 message，且**同时**出现。
     *
     * `=` 是最容易出错的一个：解析按「字段内第一个 `=` 是分隔符」切分，若 message 里的 `=` 没被转义，
     * 一条带查询串的 URL 就会把后半段切成另一个键。TAB 与换行则会直接破坏「一行一条」。
     */
    @Test
    fun messageWithEveryEscapedCharacterRoundTrips() {
        val entry = LogEntry(
            timestamp = 1L,
            level = LogLevel.Error,
            tag = "EmbyHttp",
            message = "GET /Items?ParentId=abc&Limit=50 → 失败\n\tat Foo.bar(Foo.kt:1)\r\n路径 C:\\temp\\x",
            throwableMessage = "IllegalStateException: key=value\tsplit",
        )

        val decoded = roundTrip(entry)

        assertEquals(entry, decoded)
        // 编码结果必须仍是单行——否则「一行一条」的文件结构被破坏。
        assertEquals(1, LogEntryLineCodec.encode(entry).lines().size)
    }

    /** extras 的键与值同样可能带 `=` / TAB。平铺存放使二者各被转义一次，不存在双重转义。 */
    @Test
    fun extrasWithSeparatorCharactersRoundTrip() {
        val entry = LogEntry(
            timestamp = 2L,
            level = LogLevel.Debug,
            tag = "Danmaku",
            message = "匹配",
            context = LogContext(
                extras = mapOf(
                    "weird=key" to "value\twith\ttabs",
                    "normal" to "a=b=c",
                ),
            ),
        )

        assertEquals(entry, roundTrip(entry))
    }

    @Test
    fun unicodeAndEmojiRoundTrip() {
        val entry = LogEntry(
            timestamp = 3L,
            level = LogLevel.Verbose,
            tag = "Server",
            message = "连接「家庭影院」成功 ✅ ユーザー",
        )

        assertEquals(entry, roundTrip(entry))
    }

    /** 无 extras 时 context 必须解回 null，而不是解成 `LogContext(extras = emptyMap())`——否则不等价。 */
    @Test
    fun contextWithOnlyDomainRoundTripsWithoutSynthesizingExtras() {
        val entry = LogEntry(
            timestamp = 4L,
            level = LogLevel.Info,
            tag = "Server",
            message = "恢复会话",
            context = LogContext(domain = LogDomain.Server),
        )

        val decoded = roundTrip(entry)

        assertEquals(entry, decoded)
        assertNull(decoded?.context?.extras)
    }

    /**
     * 截断行解为 null 而不是抛异常。
     *
     * 进程被杀时最后一行常只写了一半，这是**正常情况**——读取路径必须能跳过它继续读，
     * 而不是让一次崩溃导致整个日志文件读不出来。
     */
    @Test
    fun truncatedLineDecodesToNull() {
        val complete = LogEntryLineCodec.encode(
            LogEntry(timestamp = 5L, level = LogLevel.Info, tag = "T", message = "完整的一条日志"),
        )

        assertNull(LogEntryLineCodec.decode(complete.substring(0, complete.length / 2)))
        assertNull(LogEntryLineCodec.decode(""))
        assertNull(LogEntryLineCodec.decode("没有等号的一行"))
        assertNull(LogEntryLineCodec.decode("t=abc\tl=Info\tg=T\tm=x"), "时间戳非数字应整行丢弃")
        assertNull(LogEntryLineCodec.decode("t=1\tl=NotALevel\tg=T\tm=x"), "未知等级名应整行丢弃")
        assertNull(LogEntryLineCodec.decode("t=1\tl=Info\tm=缺少 tag"), "缺必填字段应整行丢弃")
        assertNull(LogEntryLineCodec.decode("t=1\tl=Info\tg=T\tm=x\\q"), "非法转义序列应整行丢弃")
    }

    /**
     * 向前兼容：将来给 [LogEntry] 加字段后，旧版本写的行仍可读，新版本写的行被旧代码读到时未知键被忽略。
     * 若哪天有人把「未知键」改成解析失败，跨版本升级会让升级前的日志全部读不出来。
     */
    @Test
    fun unknownKeysAreIgnored() {
        val decoded = LogEntryLineCodec.decode("t=7\tl=Info\tg=T\tm=消息\tzz=未来新增的字段")

        assertEquals("消息", decoded?.message)
        assertEquals(7L, decoded?.timestamp)
    }

    @Test
    fun multilineStackTraceRoundTripsUnderCompactKeyS() {
        val entry = LogEntry(
            timestamp = 10L,
            level = LogLevel.Error,
            tag = "Playback",
            message = "decoder failed",
            throwableMessage = "IllegalStateException: boom",
            stackTrace = "java.lang.IllegalStateException: boom\n\tat Foo.bar(Foo.kt:42)\nCaused by: java.io.IOException: a=b\tc",
        )

        val encoded = LogEntryLineCodec.encode(entry)
        assertEquals(1, encoded.lines().size, "Encoded entry with multiline stackTrace must remain a single line")
        assertTrue("\ts=" in encoded, "Expected stackTrace to be encoded under compact key 's'")
        assertEquals(entry, LogEntryLineCodec.decode(encoded))
    }

    @Test
    fun legacyLineWithoutStackTraceDecodesWithNullStackTrace() {
        val legacyLine = "t=11\tl=Error\tg=Legacy\tm=old failure\te=RuntimeException: old"

        val decoded = LogEntryLineCodec.decode(legacyLine)

        assertEquals(11L, decoded?.timestamp)
        assertEquals("RuntimeException: old", decoded?.throwableMessage)
        assertNull(decoded?.stackTrace)
    }

    /** 每个 [LogLevel] 与每个 [LogDomain] 都必须能往返，防止将来新增取值时漏掉映射。 */
    @Test
    fun everyLevelAndDomainRoundTrips() {
        for (level in LogLevel.entries) {
            val entry = LogEntry(timestamp = 8L, level = level, tag = "T", message = "m")
            assertEquals(level, roundTrip(entry)?.level, "等级 $level 未能往返")
        }
        for (domain in LogDomain.entries) {
            val entry = LogEntry(
                timestamp = 9L,
                level = LogLevel.Info,
                tag = "T",
                message = "m",
                context = LogContext(domain = domain),
            )
            assertEquals(domain, roundTrip(entry)?.context?.domain, "域 $domain 未能往返")
        }
        assertTrue(LogLevel.entries.isNotEmpty() && LogDomain.entries.isNotEmpty())
    }
}
