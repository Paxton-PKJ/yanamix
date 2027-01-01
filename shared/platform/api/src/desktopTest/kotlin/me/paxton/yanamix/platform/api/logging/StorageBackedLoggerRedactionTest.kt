package me.paxton.yanamix.platform.api.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class StorageBackedLoggerRedactionTest {

    private data class DelegatedCall(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    @Test
    fun storageBackedLoggerRedactsDelegateAndSinkWhilePreservingMetadataAndCodecRoundTrip() = runTest {
        val delegated = mutableListOf<DelegatedCall>()
        val delegate = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                delegated += DelegatedCall(level, tag, message, cause, context)
            }
        }
        val stored = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                stored += entry
            }
        }
        val logger = StorageBackedLogger(delegate, sink, this)

        val cause = IllegalStateException(
            "Handshake failed with X-Emby-Token: secret-cause-tok at C:\\Users\\Bob\\cache.db",
            RuntimeException("Authorization: Bearer nested-cause-secret"),
        )
        val context = LogContext(
            domain = LogDomain.Server,
            operation = "恢复会话",
            extras = mapOf(
                LogContext.EXTRA_HTTP_STATUS to "500",
                LogContext.EXTRA_REQUEST_KIND to LogContext.REQUEST_KIND_DANMAKU_SEARCH,
                LogContext.EXTRA_REFRESH_ERROR to "Cookie: sid=extra-cookie-secret",
            ),
        )

        withPageScope("ServerManagement") {
            withNewTrace {
                withNewRequest {
                    logger.log(
                        level = LogLevel.Error,
                        tag = "EmbyDatasource",
                        message = "请求失败 https://alice:pass123@emby.test/Items?api_key=url-secret-1 /home/alice/a.mkv",
                        cause = cause,
                        context = context,
                    )
                }
            }
        }
        logger.close()

        val delegateCall = delegated.single()
        val entry = stored.single()

        val secrets = listOf(
            "alice:pass123",
            "pass123",
            "url-secret-1",
            "alice",
            "secret-cause-tok",
            "Bob",
            "nested-cause-secret",
            "extra-cookie-secret",
        )
        for (secret in secrets) {
            assertFalse(secret in delegateCall.message, "Delegate message leaked $secret: ${delegateCall.message}")
            assertFalse(secret in delegateCall.cause?.message.orEmpty(), "Delegate cause leaked $secret")
            assertFalse(secret in delegateCall.cause?.cause?.message.orEmpty(), "Delegate nested cause leaked $secret")
            assertFalse(
                secret in delegateCall.context?.extras?.values?.joinToString().orEmpty(),
                "Delegate extras leaked $secret",
            )
            assertFalse(secret in entry.message, "Stored entry message leaked $secret: ${entry.message}")
            assertFalse(secret in entry.throwableMessage.orEmpty(), "Stored throwableMessage leaked $secret")
            assertFalse(
                secret in entry.context?.extras?.values?.joinToString().orEmpty(),
                "Stored extras leaked $secret",
            )
        }

        // Preserve structured metadata and bilingual diagnostics
        assertEquals(LogDomain.Server, entry.context?.domain)
        assertEquals("恢复会话", entry.context?.operation)
        assertEquals("500", entry.context?.extras?.get(LogContext.EXTRA_HTTP_STATUS))
        assertEquals(LogContext.REQUEST_KIND_DANMAKU_SEARCH, entry.context?.extras?.get(LogContext.EXTRA_REQUEST_KIND))
        assertEquals("ServerManagement", entry.pageScope)
        assertNotNull(entry.traceId)
        assertNotNull(entry.requestId)
        assertTrue(entry.message.contains("请求失败"))
        assertTrue(entry.throwableMessage.orEmpty().startsWith("IllegalStateException:"))

        // Wire-compatibility check with LogEntryLineCodec
        val encoded = LogEntryLineCodec.encode(entry)
        val decoded = LogEntryLineCodec.decode(encoded)
        assertEquals(entry, decoded)
    }

    @Test
    fun storageBackedLoggerRedactsAuthTokenPwdExtrasAndSharedCauseSuppressedAcrossDelegateAndSink() = runTest {
        val delegated = mutableListOf<DelegatedCall>()
        val delegate = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                delegated += DelegatedCall(level, tag, message, cause, context)
            }
        }
        val stored = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                stored += entry
            }
        }
        val logger = StorageBackedLogger(delegate, sink, this)

        val shared = RuntimeException("shared https://host/play?auth_token=causeSampleA&pwd=causeSampleB&ItemId=42")
        val outer = IllegalStateException("outer failure", shared).apply {
            addSuppressed(shared)
        }
        val context = LogContext(
            domain = LogDomain.Playback,
            operation = "播放启动",
            extras = mapOf(
                "auth_token" to "extraSampleA",
                "pwd" to "extraSampleB",
                "ItemId" to "42",
            ),
        )

        logger.log(
            level = LogLevel.Error,
            tag = "PlaybackTest",
            message = "open https://host/play?auth_token=sampleA&pwd=sampleB&ItemId=42",
            cause = outer,
            context = context,
        )
        logger.close()

        val delegateCall = delegated.single()
        val entry = stored.single()
        val encoded = LogEntryLineCodec.encode(entry)

        val delegateOuter = delegateCall.cause
        val delegateCause = delegateOuter?.cause
        val delegateSuppressed = delegateOuter?.suppressed?.singleOrNull()
        assertNotNull(delegateCause)
        assertNotNull(delegateSuppressed)
        assertTrue(delegateCause === delegateSuppressed, "Expected shared redacted throwable instance")

        val secrets = listOf(
            "sampleA",
            "sampleB",
            "extraSampleA",
            "extraSampleB",
            "causeSampleA",
            "causeSampleB",
        )
        for (secret in secrets) {
            assertFalse(secret in delegateCall.message, "Delegate message leaked $secret: ${delegateCall.message}")
            assertFalse(secret in delegateCause.message.orEmpty(), "Delegate cause leaked $secret")
            assertFalse(secret in delegateSuppressed.message.orEmpty(), "Delegate suppressed leaked $secret")
            assertFalse(
                secret in delegateCall.context?.extras?.values?.joinToString().orEmpty(),
                "Delegate extras leaked $secret",
            )
            assertFalse(secret in entry.message, "Stored message leaked $secret: ${entry.message}")
            assertFalse(secret in entry.throwableMessage.orEmpty(), "Stored throwableMessage leaked $secret")
            assertFalse(
                secret in entry.context?.extras?.values?.joinToString().orEmpty(),
                "Stored extras leaked $secret",
            )
            assertFalse(secret in encoded, "Encoded persisted log line leaked $secret: $encoded")
        }

        assertTrue("ItemId=42" in delegateCall.message, "ItemId must be preserved in delegate message")
        assertTrue("ItemId=42" in entry.message, "ItemId must be preserved in stored message")
        assertTrue("ItemId=42" in encoded, "ItemId must be preserved in persisted log line")
        assertEquals("42", delegateCall.context?.extras?.get("ItemId"))
        assertEquals("42", entry.context?.extras?.get("ItemId"))
        assertEquals(LogRedactor.REDACTED, delegateCall.context?.extras?.get("auth_token"))
        assertEquals(LogRedactor.REDACTED, delegateCall.context?.extras?.get("pwd"))
        assertEquals(LogRedactor.REDACTED, entry.context?.extras?.get("auth_token"))
        assertEquals(LogRedactor.REDACTED, entry.context?.extras?.get("pwd"))
    }

    @Test
    fun storageBackedLoggerAppliesMinLevelGateBeforeRedactingAndForwardingToDelegateAndSink() = runTest {
        val delegated = mutableListOf<DelegatedCall>()
        val delegate = object : AppLogger {
            override fun log(
                level: LogLevel,
                tag: String,
                message: String,
                cause: Throwable?,
                context: LogContext?,
            ) {
                delegated += DelegatedCall(level, tag, message, cause, context)
            }
        }
        val stored = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                stored += entry
            }
        }
        val controller = LogLevelController(defaultLevel = LogLevel.Info)
        val logger = StorageBackedLogger(
            delegate = delegate,
            sink = sink,
            scope = this,
            levelController = controller,
        )

        // Below minLevel: dropped before delegate and sink.
        logger.log(
            level = LogLevel.Debug,
            tag = "EmbyHttp",
            message = "dropped https://host/play?auth_token=droppedSecret&ItemId=42",
            cause = IllegalStateException("Authorization: Bearer droppedCauseSecret"),
            context = LogContext(
                domain = LogDomain.Server,
                operation = "调试请求",
                extras = mapOf("pwd" to "droppedExtraSecret", "ItemId" to "42"),
            ),
        )

        // Meets minLevel: passes gate, redacted before delegate and sink.
        logger.log(
            level = LogLevel.Warning,
            tag = "EmbyHttp",
            message = "allowed https://host/play?auth_token=warnSecret&pwd=warnPwd&ItemId=42",
            cause = IllegalStateException("Authorization: Bearer warnCauseSecret"),
            context = LogContext(
                domain = LogDomain.Server,
                operation = "告警请求",
                extras = mapOf("auth_token" to "warnExtraSecret", "ItemId" to "42"),
            ),
        )

        // Lower minLevel dynamically: Verbose now passes gate and is redacted.
        controller.setMinLevel(LogLevel.Verbose)
        logger.log(
            level = LogLevel.Verbose,
            tag = "EmbyHttp",
            message = "verbose https://host/play?api_key=verboseSecret&ItemId=42",
        )

        logger.close()

        assertEquals(2, delegated.size, "Debug entry below Info gate must not reach delegate")
        assertEquals(2, stored.size, "Debug entry below Info gate must not reach sink")
        assertEquals(listOf(LogLevel.Warning, LogLevel.Verbose), delegated.map { it.level })

        val warningDelegate = delegated[0]
        val warningEntry = stored.single { it.level == LogLevel.Warning }
        val verboseDelegate = delegated[1]
        val verboseEntry = stored.single { it.level == LogLevel.Verbose }

        val secrets = listOf(
            "droppedSecret",
            "droppedCauseSecret",
            "droppedExtraSecret",
            "warnSecret",
            "warnPwd",
            "warnCauseSecret",
            "warnExtraSecret",
            "verboseSecret",
        )
        val combinedOutputs = listOf(
            warningDelegate.message,
            warningDelegate.cause?.message.orEmpty(),
            warningDelegate.context?.extras?.values?.joinToString().orEmpty(),
            warningEntry.message,
            warningEntry.throwableMessage.orEmpty(),
            warningEntry.context?.extras?.values?.joinToString().orEmpty(),
            LogEntryLineCodec.encode(warningEntry),
            verboseDelegate.message,
            verboseEntry.message,
            LogEntryLineCodec.encode(verboseEntry),
        )
        for (secret in secrets) {
            for (output in combinedOutputs) {
                assertFalse(secret in output, "Output leaked $secret: $output")
            }
        }

        assertTrue("ItemId=42" in warningDelegate.message)
        assertTrue("ItemId=42" in warningEntry.message)
        assertEquals("42", warningEntry.context?.extras?.get("ItemId"))
        assertEquals(LogRedactor.REDACTED, warningEntry.context?.extras?.get("auth_token"))
        assertTrue("ItemId=42" in verboseEntry.message)
    }
}
