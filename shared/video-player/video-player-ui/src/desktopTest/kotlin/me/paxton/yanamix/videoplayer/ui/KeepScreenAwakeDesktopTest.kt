package me.paxton.yanamix.videoplayer.ui

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeepScreenAwakeDesktopTest {
    @Test
    fun controllerSelectionGuardsWindowsAndRoutesLinuxWithoutTouchingKernel32() {
        var windowsCalled = false
        var linuxCalled = false
        val windows = object : DesktopScreenAwakeController {
            override fun acquire(): DesktopScreenAwakeLease {
                windowsCalled = true
                return DesktopScreenAwakeLease {}
            }
        }
        val linux = object : DesktopScreenAwakeController {
            override fun acquire(): DesktopScreenAwakeLease {
                linuxCalled = true
                return DesktopScreenAwakeLease {}
            }
        }

        val linuxSelected = desktopScreenAwakeController(
            osName = "Linux",
            windowsController = windows,
            linuxController = linux,
        )
        linuxSelected.acquire().release()
        assertTrue(linuxCalled)
        assertEquals(false, windowsCalled)

        val macSelected = desktopScreenAwakeController(
            osName = "Mac OS X",
            windowsController = windows,
            linuxController = linux,
        )
        macSelected.acquire().release()
        assertEquals(false, windowsCalled)
    }

    @Test
    fun linuxDbusControllerKeepsSessionAliveUntilReleaseAndUninhibitsOnSameSession() {
        val sessions = mutableListOf<RecordingSession>()
        val directExecutor = Executor { it.run() }
        val controller = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = { RecordingSession(cookieToReturn = 4242L).also { sessions += it } },
            executor = directExecutor,
        )

        val lease = controller.acquire()
        assertEquals(1, sessions.size)
        val session = sessions.single()
        assertEquals(listOf("inhibit:Yanamix:Video playback"), session.events)
        assertFalse(session.closed)

        lease.release()
        assertEquals(
            listOf(
                "inhibit:Yanamix:Video playback",
                "uninhibit:4242",
                "close",
            ),
            session.events,
        )
        assertTrue(session.closed)

        // Idempotent second release must not send duplicate UnInhibit or open another session.
        lease.release()
        assertEquals(1, sessions.size)
        assertEquals(3, session.events.size)
    }

    @Test
    fun linuxDbusControllerUninhibitsAndClosesSameSessionWhenReleasedDuringInhibit() {
        val inhibitEntered = CountDownLatch(1)
        val allowInhibitReturn = CountDownLatch(1)
        val sessionClosed = CountDownLatch(1)
        val sessions = CopyOnWriteArrayList<RecordingSession>()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val controller = LinuxDbusScreenAwakeController(
                hasSessionBus = { true },
                openSession = {
                    RecordingSession(
                        cookieToReturn = 777L,
                        onInhibit = {
                            inhibitEntered.countDown()
                            assertTrue(allowInhibitReturn.await(5, TimeUnit.SECONDS))
                        },
                        onClose = { sessionClosed.countDown() },
                    ).also { sessions += it }
                },
                executor = executor,
            )

            val lease = controller.acquire()
            assertTrue(inhibitEntered.await(5, TimeUnit.SECONDS))
            val session = sessions.single()
            assertFalse(session.closed)

            // Release while Inhibit is still in flight: must not block the caller thread.
            lease.release()
            assertFalse(session.closed)

            allowInhibitReturn.countDown()
            assertTrue(sessionClosed.await(5, TimeUnit.SECONDS))

            assertEquals(1, sessions.size)
            assertEquals(
                listOf(
                    "inhibit:Yanamix:Video playback",
                    "uninhibit:777",
                    "close",
                ),
                session.events,
            )
            assertTrue(session.closed)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun linuxDbusControllerSkipsOpenOrInhibitWhenReleasedBeforeAcquireCompletes() {
        // Case 1: released before the acquire runnable starts on the executor.
        val pendingTasks = mutableListOf<Runnable>()
        var openCalls = 0
        val deferredController = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = {
                openCalls++
                RecordingSession(cookieToReturn = 1L)
            },
            executor = Executor { pendingTasks += it },
        )
        val deferredLease = deferredController.acquire()
        deferredLease.release()
        pendingTasks.forEach { it.run() }
        assertEquals(0, openCalls)

        // Case 2: released while openSession() is still running -> closes session without calling inhibit.
        val openEntered = CountDownLatch(1)
        val allowOpenReturn = CountDownLatch(1)
        val closedLatch = CountDownLatch(1)
        val sessions = CopyOnWriteArrayList<RecordingSession>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val controller = LinuxDbusScreenAwakeController(
                hasSessionBus = { true },
                openSession = {
                    openEntered.countDown()
                    assertTrue(allowOpenReturn.await(5, TimeUnit.SECONDS))
                    RecordingSession(
                        cookieToReturn = 99L,
                        onClose = { closedLatch.countDown() },
                    ).also { sessions += it }
                },
                executor = executor,
            )
            val lease = controller.acquire()
            assertTrue(openEntered.await(5, TimeUnit.SECONDS))
            lease.release()
            allowOpenReturn.countDown()
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))

            val session = sessions.single()
            assertEquals(listOf("close"), session.events)
            assertTrue(session.closed)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun linuxDbusControllerClosesSessionWhenInhibitFails() {
        val session = RecordingSession(cookieToReturn = null)
        val controller = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = { session },
            executor = Executor { it.run() },
        )

        val lease = controller.acquire()
        assertEquals(listOf("inhibit:Yanamix:Video playback", "close"), session.events)
        assertTrue(session.closed)

        lease.release()
        assertEquals(2, session.events.size)
    }

    @Test
    fun linuxDbusControllerLogsWarningsOnOpenInhibitUninhibitAndCloseFailures() {
        val directExecutor = Executor { it.run() }

        // 1. openSession throws
        val openWarnings = CopyOnWriteArrayList<String>()
        val failingOpenController = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = { throw IllegalStateException("dbus unavailable") },
            executor = directExecutor,
            onWarning = { message, _ -> openWarnings += message },
        )
        failingOpenController.acquire().release()
        assertEquals(1, openWarnings.size)
        assertTrue("session open failed" in openWarnings.single())

        // 2. inhibit throws and close throws
        val inhibitWarnings = CopyOnWriteArrayList<String>()
        val failingInhibitSession = object : LinuxScreenSaverSession {
            override fun inhibit(applicationName: String, reason: String): Long? =
                throw IllegalStateException("inhibit error")

            override fun uninhibit(cookie: Long) = Unit
            override fun close() = throw IllegalStateException("close error")
        }
        val failingInhibitController = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = { failingInhibitSession },
            executor = directExecutor,
            onWarning = { message, _ -> inhibitWarnings += message },
        )
        failingInhibitController.acquire().release()
        assertEquals(2, inhibitWarnings.size)
        assertTrue(inhibitWarnings.any { "inhibit failed" in it })
        assertTrue(inhibitWarnings.any { "session close failed" in it })

        // 3. uninhibit throws and close throws on release
        val releaseWarnings = CopyOnWriteArrayList<String>()
        val failingReleaseSession = object : LinuxScreenSaverSession {
            override fun inhibit(applicationName: String, reason: String): Long = 123L
            override fun uninhibit(cookie: Long) = throw IllegalStateException("uninhibit error")
            override fun close() = throw IllegalStateException("release close error")
        }
        val failingReleaseController = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = { failingReleaseSession },
            executor = directExecutor,
            onWarning = { message, _ -> releaseWarnings += message },
        )
        failingReleaseController.acquire().release()
        assertEquals(2, releaseWarnings.size)
        assertTrue(releaseWarnings.any { "uninhibit failed" in it })
        assertTrue(releaseWarnings.any { "session close failed on release" in it })

        // 4. native D-Bus library load failure emits warnings and falls back cleanly
        val loadWarnings = CopyOnWriteArrayList<String>()
        val loaded = loadNativeDbusLibrary<String>(
            libraryNames = listOf("dbus-1", "libdbus-1.so.3"),
            loader = { name ->
                if (name == "dbus-1") throw UnsatisfiedLinkError("missing dbus-1")
                "loaded-$name"
            },
            onWarning = { message, _ -> loadWarnings += message },
        )
        assertEquals("loaded-libdbus-1.so.3", loaded)
        assertEquals(1, loadWarnings.size)
        assertTrue("dbus-1" in loadWarnings.single())
    }

    @Test
    fun linuxDbusControllerDegradesToNoopWhenSessionBusOrSessionFactoryIsAbsent() {
        val directExecutor = Executor { it.run() }
        var invoked = false
        val noBus = LinuxDbusScreenAwakeController(
            hasSessionBus = { false },
            openSession = {
                invoked = true
                null
            },
            executor = directExecutor,
        )
        noBus.acquire().release()
        assertEquals(false, invoked)

        val failingSession = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = { null },
            executor = directExecutor,
        )
        failingSession.acquire().release()
    }

    @Test
    fun slowAcquireDoesNotBlockReleaseOfAnotherActiveLease() {
        val lease1Inhibited = CountDownLatch(1)
        val lease1Closed = CountDownLatch(1)
        val lease2Blocked = CountDownLatch(1)
        val allowLease2Finish = CountDownLatch(1)
        val lease2Closed = CountDownLatch(1)
        val sessionCounter = AtomicInteger(0)

        val controller = LinuxDbusScreenAwakeController(
            hasSessionBus = { true },
            openSession = {
                if (sessionCounter.incrementAndGet() == 1) {
                    RecordingSession(
                        cookieToReturn = 101L,
                        onInhibit = { lease1Inhibited.countDown() },
                        onClose = { lease1Closed.countDown() },
                    )
                } else {
                    RecordingSession(
                        cookieToReturn = 202L,
                        onInhibit = {
                            lease2Blocked.countDown()
                            allowLease2Finish.await(5, TimeUnit.SECONDS)
                        },
                        onClose = { lease2Closed.countDown() },
                    )
                }
            },
        )

        val lease1 = controller.acquire()
        assertTrue(lease1Inhibited.await(5, TimeUnit.SECONDS))

        val lease2 = controller.acquire()
        assertTrue(lease2Blocked.await(5, TimeUnit.SECONDS))

        // While lease2 is stuck inside inhibit(), releasing lease1 must still complete promptly.
        lease1.release()
        assertTrue(lease1Closed.await(2, TimeUnit.SECONDS))

        lease2.release()
        allowLease2Finish.countDown()
        assertTrue(lease2Closed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun realDbusSessionKeepsConnectionAliveAndUninhibitsFromSameSender() {
        if (!isLinuxTestHost()) return
        val daemon = startPrivateDbusDaemon() ?: return
        daemon.use { bus ->
            FakeDbusScreenSaverService.start(bus.address).use { service ->
                val controller = LinuxDbusScreenAwakeController(
                    hasSessionBus = { true },
                    openSession = { openLibDbusScreenSaverSession(busAddress = bus.address) },
                )

                val lease = controller.acquire()
                assertTrue(service.awaitInhibit(5, TimeUnit.SECONDS))
                val inhibitRecord = service.inhibitRecords.single()
                assertEquals("Yanamix", inhibitRecord.applicationName)
                assertEquals("Video playback", inhibitRecord.reason)
                assertTrue(service.activeInhibitionCount() == 1)
                assertFalse(
                    service.disconnectedWhileInhibited.get(),
                    "Caller D-Bus connection must stay alive while the lease is held",
                )

                lease.release()
                assertTrue(service.awaitUninhibit(5, TimeUnit.SECONDS))
                assertTrue(service.awaitCallerDisconnect(5, TimeUnit.SECONDS))

                val uninhibitRecord = service.uninhibitRecords.single()
                assertEquals(inhibitRecord.cookie, uninhibitRecord.cookie)
                assertEquals(
                    inhibitRecord.sender,
                    uninhibitRecord.sender,
                    "UnInhibit must be sent over the exact same D-Bus connection as Inhibit",
                )
                assertTrue(
                    uninhibitRecord.wasActiveBeforeUninhibit,
                    "Inhibition must still be active when UnInhibit arrives",
                )
                assertFalse(service.disconnectedWhileInhibited.get())
                assertEquals(0, service.activeInhibitionCount())
            }
        }
    }

    @Test
    fun realDbusSessionUninhibitsOnSameSenderWhenReleasedDuringInhibit() {
        if (!isLinuxTestHost()) return
        val daemon = startPrivateDbusDaemon() ?: return
        daemon.use { bus ->
            val allowReply = CountDownLatch(1)
            FakeDbusScreenSaverService.start(
                busAddress = bus.address,
                beforeInhibitReply = { allowReply.await(5, TimeUnit.SECONDS) },
            ).use { service ->
                val controller = LinuxDbusScreenAwakeController(
                    hasSessionBus = { true },
                    openSession = { openLibDbusScreenSaverSession(busAddress = bus.address) },
                )

                val lease = controller.acquire()
                assertTrue(service.awaitInhibitReceived(5, TimeUnit.SECONDS))

                // Release before the ScreenSaver service has replied to Inhibit.
                lease.release()
                allowReply.countDown()

                assertTrue(service.awaitUninhibit(5, TimeUnit.SECONDS))
                assertTrue(service.awaitCallerDisconnect(5, TimeUnit.SECONDS))

                val inhibitRecord = service.inhibitRecords.single()
                val uninhibitRecord = service.uninhibitRecords.single()
                assertEquals(inhibitRecord.cookie, uninhibitRecord.cookie)
                assertEquals(inhibitRecord.sender, uninhibitRecord.sender)
                assertTrue(uninhibitRecord.wasActiveBeforeUninhibit)
                assertFalse(service.disconnectedWhileInhibited.get())
            }
        }
    }

    @Test
    fun realDbusSessionTimesOutWhenScreenSaverServiceHangsWithoutReplying() {
        if (!isLinuxTestHost()) return
        val daemon = startPrivateDbusDaemon() ?: return
        daemon.use { bus ->
            FakeDbusScreenSaverService.start(
                busAddress = bus.address,
                dropInhibitReplies = true,
            ).use { service ->
                val session = openLibDbusScreenSaverSession(
                    busAddress = bus.address,
                    timeoutMs = 200,
                )
                assertNotNull(session)
                session.use {
                    val startNs = System.nanoTime()
                    val cookie = it.inhibit("Yanamix", "Video playback")
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
                    assertNull(cookie)
                    assertTrue(service.awaitInhibitReceived(5, TimeUnit.SECONDS))
                    assertTrue(
                        elapsedMs < 3_000,
                        "Expected bounded libdbus timeout (~200ms), got ${elapsedMs}ms",
                    )
                }
            }
        }
    }

    private class RecordingSession(
        private val cookieToReturn: Long?,
        private val onInhibit: () -> Unit = {},
        private val onClose: () -> Unit = {},
    ) : LinuxScreenSaverSession {
        val events = CopyOnWriteArrayList<String>()

        @Volatile
        var closed: Boolean = false
            private set

        override fun inhibit(applicationName: String, reason: String): Long? {
            events += "inhibit:$applicationName:$reason"
            onInhibit()
            return cookieToReturn
        }

        override fun uninhibit(cookie: Long) {
            events += "uninhibit:$cookie"
        }

        override fun close() {
            closed = true
            events += "close"
            onClose()
        }
    }
}

private fun isLinuxTestHost(): Boolean =
    "linux" in System.getProperty("os.name").orEmpty().lowercase()

private class PrivateDbusDaemon(
    val address: String,
    private val process: Process,
) : AutoCloseable {
    override fun close() {
        process.destroy()
        if (!process.waitFor(2, TimeUnit.SECONDS)) {
            process.destroyForcibly()
        }
    }
}

private fun startPrivateDbusDaemon(): PrivateDbusDaemon? = runCatching {
    val process = ProcessBuilder(
        "dbus-daemon",
        "--session",
        "--nopidfile",
        "--nofork",
        "--print-address=1",
    ).redirectErrorStream(true).start()
    val reader = BufferedReader(InputStreamReader(process.inputStream))
    val address = reader.readLine()?.trim()
    if (address.isNullOrBlank() || !address.startsWith("unix:")) {
        process.destroyForcibly()
        return@runCatching null
    }
    PrivateDbusDaemon(address = address, process = process)
}.getOrNull()

private interface TestLibDbus : Library {
    fun dbus_threads_init_default(): Int
    fun dbus_error_init(error: Pointer)
    fun dbus_error_free(error: Pointer)
    fun dbus_error_is_set(error: Pointer): Int
    fun dbus_connection_open_private(address: String, error: Pointer): Pointer?
    fun dbus_bus_register(connection: Pointer, error: Pointer): Int
    fun dbus_bus_request_name(connection: Pointer, name: String, flags: Int, error: Pointer): Int
    fun dbus_bus_add_match(connection: Pointer, rule: String, error: Pointer)
    fun dbus_connection_set_exit_on_disconnect(connection: Pointer, exitOnDisconnect: Int)
    fun dbus_connection_read_write(connection: Pointer, timeoutMilliseconds: Int): Int
    fun dbus_connection_pop_message(connection: Pointer): Pointer?
    fun dbus_message_is_method_call(message: Pointer, iface: String, method: String): Int
    fun dbus_message_is_signal(message: Pointer, iface: String, member: String): Int
    fun dbus_message_get_sender(message: Pointer): String?
    fun dbus_message_new_method_return(methodCall: Pointer): Pointer?
    fun dbus_message_iter_init(message: Pointer, iter: Pointer): Int
    fun dbus_message_iter_init_append(message: Pointer, iter: Pointer)
    fun dbus_message_iter_get_arg_type(iter: Pointer): Int
    fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer)
    fun dbus_message_iter_next(iter: Pointer): Int
    fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int
    fun dbus_connection_send(connection: Pointer, message: Pointer, serial: Pointer?): Int
    fun dbus_connection_flush(connection: Pointer)
    fun dbus_message_unref(message: Pointer)
    fun dbus_connection_close(connection: Pointer)
    fun dbus_connection_unref(connection: Pointer)
}

private val LoadedTestLibDbus: TestLibDbus by lazy {
    listOf("dbus-1", "libdbus-1.so.3").firstNotNullOf { name ->
        runCatching {
            Native.load(name, TestLibDbus::class.java).also { it.dbus_threads_init_default() }
        }.getOrNull()
    }
}

private class FakeDbusScreenSaverService private constructor(
    private val connection: Pointer,
    private val beforeInhibitReply: () -> Unit,
    private val dropInhibitReplies: Boolean,
) : AutoCloseable {
    data class InhibitRecord(
        val sender: String,
        val applicationName: String,
        val reason: String,
        val cookie: Long,
    )

    data class UninhibitRecord(
        val sender: String,
        val cookie: Long,
        val wasActiveBeforeUninhibit: Boolean,
    )

    private val running = AtomicBoolean(true)
    private val nextCookie = AtomicLong(1000L)
    private val activeByCookie = mutableMapOf<Long, String>()
    private val activeLock = Any()

    val inhibitRecords = CopyOnWriteArrayList<InhibitRecord>()
    val uninhibitRecords = CopyOnWriteArrayList<UninhibitRecord>()
    val disconnectedWhileInhibited = AtomicBoolean(false)

    private val inhibitReceivedLatch = CountDownLatch(1)
    private val inhibitRepliedLatch = CountDownLatch(1)
    private val uninhibitLatch = CountDownLatch(1)
    private val callerDisconnectLatch = CountDownLatch(1)
    private val observedSenders = CopyOnWriteArrayList<String>()

    private val worker = Thread(::dispatchLoop, "test-dbus-screensaver-service").apply {
        isDaemon = true
        start()
    }

    fun activeInhibitionCount(): Int = synchronized(activeLock) { activeByCookie.size }

    fun awaitInhibitReceived(timeout: Long, unit: TimeUnit): Boolean =
        inhibitReceivedLatch.await(timeout, unit)

    fun awaitInhibit(timeout: Long, unit: TimeUnit): Boolean =
        inhibitRepliedLatch.await(timeout, unit)

    fun awaitUninhibit(timeout: Long, unit: TimeUnit): Boolean =
        uninhibitLatch.await(timeout, unit)

    fun awaitCallerDisconnect(timeout: Long, unit: TimeUnit): Boolean =
        callerDisconnectLatch.await(timeout, unit)

    private fun dispatchLoop() {
        val lib = LoadedTestLibDbus
        while (running.get()) {
            lib.dbus_connection_read_write(connection, 50)
            while (running.get()) {
                val message = lib.dbus_connection_pop_message(connection) ?: break
                try {
                    handleMessage(lib, message)
                } finally {
                    lib.dbus_message_unref(message)
                }
            }
        }
    }

    private fun handleMessage(lib: TestLibDbus, message: Pointer) {
        when {
            lib.dbus_message_is_method_call(
                message,
                "org.freedesktop.ScreenSaver",
                "Inhibit",
            ) != 0 -> {
                val sender = lib.dbus_message_get_sender(message).orEmpty()
                val args = readStringArgs(lib, message)
                val appName = args.getOrElse(0) { "" }
                val reason = args.getOrElse(1) { "" }
                observedSenders += sender
                inhibitReceivedLatch.countDown()
                if (dropInhibitReplies) return
                beforeInhibitReply()

                val cookie = nextCookie.incrementAndGet()
                synchronized(activeLock) {
                    activeByCookie[cookie] = sender
                }
                inhibitRecords += InhibitRecord(
                    sender = sender,
                    applicationName = appName,
                    reason = reason,
                    cookie = cookie,
                )
                val reply = lib.dbus_message_new_method_return(message) ?: return
                try {
                    val iter = Memory(128L)
                    lib.dbus_message_iter_init_append(reply, iter)
                    val cookieRef = IntByReference(cookie.toInt())
                    lib.dbus_message_iter_append_basic(iter, 'u'.code, cookieRef.pointer)
                    lib.dbus_connection_send(connection, reply, null)
                    lib.dbus_connection_flush(connection)
                } finally {
                    lib.dbus_message_unref(reply)
                }
                inhibitRepliedLatch.countDown()
            }

            lib.dbus_message_is_method_call(
                message,
                "org.freedesktop.ScreenSaver",
                "UnInhibit",
            ) != 0 -> {
                val sender = lib.dbus_message_get_sender(message).orEmpty()
                val cookie = readUInt32Arg(lib, message) ?: return
                val wasActive = synchronized(activeLock) {
                    val owner = activeByCookie[cookie]
                    if (owner == sender) {
                        activeByCookie.remove(cookie)
                        true
                    } else {
                        false
                    }
                }
                uninhibitRecords += UninhibitRecord(
                    sender = sender,
                    cookie = cookie,
                    wasActiveBeforeUninhibit = wasActive,
                )
                val reply = lib.dbus_message_new_method_return(message) ?: return
                try {
                    lib.dbus_connection_send(connection, reply, null)
                    lib.dbus_connection_flush(connection)
                } finally {
                    lib.dbus_message_unref(reply)
                }
                uninhibitLatch.countDown()
            }

            lib.dbus_message_is_signal(
                message,
                "org.freedesktop.DBus",
                "NameOwnerChanged",
            ) != 0 -> {
                val args = readStringArgs(lib, message)
                val oldOwner = args.getOrElse(1) { "" }
                val newOwner = args.getOrElse(2) { "" }
                if (oldOwner.isNotEmpty() && newOwner.isEmpty()) {
                    synchronized(activeLock) {
                        val dropped = activeByCookie.entries.removeIf { it.value == oldOwner }
                        if (dropped) {
                            disconnectedWhileInhibited.set(true)
                        }
                    }
                    if (oldOwner in observedSenders) {
                        callerDisconnectLatch.countDown()
                    }
                }
            }
        }
    }

    private fun readStringArgs(lib: TestLibDbus, message: Pointer): List<String> {
        val iter = Memory(128L)
        if (lib.dbus_message_iter_init(message, iter) == 0) return emptyList()
        val result = mutableListOf<String>()
        while (true) {
            if (lib.dbus_message_iter_get_arg_type(iter) == 's'.code) {
                val ptrRef = PointerByReference()
                lib.dbus_message_iter_get_basic(iter, ptrRef.pointer)
                result += ptrRef.value?.getString(0, "UTF-8").orEmpty()
            }
            if (lib.dbus_message_iter_next(iter) == 0) break
        }
        return result
    }

    private fun readUInt32Arg(lib: TestLibDbus, message: Pointer): Long? {
        val iter = Memory(128L)
        if (lib.dbus_message_iter_init(message, iter) == 0) return null
        if (lib.dbus_message_iter_get_arg_type(iter) != 'u'.code) return null
        val intRef = IntByReference()
        lib.dbus_message_iter_get_basic(iter, intRef.pointer)
        return intRef.value.toUInt().toLong()
    }

    override fun close() {
        running.set(false)
        worker.join(2_000)
        val lib = LoadedTestLibDbus
        lib.dbus_connection_close(connection)
        lib.dbus_connection_unref(connection)
    }

    companion object {
        fun start(
            busAddress: String,
            beforeInhibitReply: () -> Unit = {},
            dropInhibitReplies: Boolean = false,
        ): FakeDbusScreenSaverService {
            val lib = LoadedTestLibDbus
            val error = Memory(128L)
            lib.dbus_error_init(error)
            try {
                val conn = requireNotNull(lib.dbus_connection_open_private(busAddress, error)) {
                    "Failed to open private D-Bus connection for test service"
                }
                lib.dbus_connection_set_exit_on_disconnect(conn, 0)
                check(lib.dbus_bus_register(conn, error) != 0 && lib.dbus_error_is_set(error) == 0) {
                    "Failed to register test service on private D-Bus"
                }
                check(
                    lib.dbus_bus_request_name(conn, "org.freedesktop.ScreenSaver", 0, error) == 1 &&
                        lib.dbus_error_is_set(error) == 0,
                ) {
                    "Failed to acquire org.freedesktop.ScreenSaver bus name"
                }
                lib.dbus_bus_add_match(
                    conn,
                    "type='signal',interface='org.freedesktop.DBus',member='NameOwnerChanged'",
                    error,
                )
                lib.dbus_connection_flush(conn)
                return FakeDbusScreenSaverService(
                    connection = conn,
                    beforeInhibitReply = beforeInhibitReply,
                    dropInhibitReplies = dropInhibitReplies,
                )
            } finally {
                lib.dbus_error_free(error)
            }
        }
    }
}
