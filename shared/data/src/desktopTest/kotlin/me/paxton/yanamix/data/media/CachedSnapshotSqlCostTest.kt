package me.paxton.yanamix.data.media

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/** Real file/WAL and production connection lifetime; timing observations are not performance budgets. */
@OptIn(ExperimentalCoroutinesApi::class)
class CachedSnapshotSqlCostTest {
    @Test
    fun realCommitsMeasureSnapshotReadsConnectionsAndObserverFanout() = runTest {
        val directory = Files.createTempDirectory("snapshot-sql-cost")
        val metrics = Metrics()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val jobs = mutableListOf<Job>()
        var driver: SqlDriver? = null
        try {
            fun open(): SqlDriver = createDesktopCacheDriver(directory.toString(), silentLogger(), metrics::connect)
            var started = System.nanoTime()
            driver = open()
            metrics.report("first-schema", System.nanoTime() - started, emptyMap())
            assertTrue(Files.size(directory.resolve("yanamix_cache.db")) > 0)
            val measured = MeasuringDriver(driver, metrics)
            val cache = YanamixCache(measured)
            val settings = MemorySettingsStore()
            val tokens = MemoryTokenStore()
            settings.writeString("emby.servers", """{"servers":[{"id":"server-synthetic","name":"Synthetic","baseUrl":"https://example.test","type":"Emby","session":{"sessionId":"synthetic-session","userId":"user-synthetic","userName":"Synthetic"}}]}""")
            tokens.write(RealServerRepository.tokenKey(server), "synthetic-token")
            val items = listOf(item("A"), item("B"))
            var networkCalls = 0
            val datasource = Proxy.newProxyInstance(MediaDatasource::class.java.classLoader, arrayOf(MediaDatasource::class.java)) { _, method, args ->
                check(method.name == "browse") { "Unexpected datasource call: ${method.name}" }
                networkCalls++
                val query = args!![1] as MediaQuery
                val selected = items.filter { it.libraryId == query.libraryId && (query.mediaTypes.isEmpty() || it.type in query.mediaTypes) }
                DatasourceResult.Success(PagedResult(selected, totalRecordCount = selected.size))
            } as MediaDatasource
            fun repository(cache: YanamixCache, sqlDriver: SqlDriver) = CachingMediaRepository(
                datasource = datasource, sqlCacheLifecycle = SqlCacheLifecycle(cache),
                sharedScopeMediaGc = SharedScopeMediaGc(sqlDriver), settingsStore = settings, tokenStore = tokens,
                refreshScope = backgroundScope, dataChangeBus = RealDataChangeBus(), clock = { 1_000L },
                storageContext = dispatcher,
            )
            val repository = repository(cache, measured)
            for (library in listOf("A", "B")) {
                assertEquals(listOf(item(library)), assertIs<DomainResult.Success<List<MediaItem>>>(
                    repository.browseOnce(query(library).copy(cachePolicy = CachePolicy.ForceRefresh)),
                ).value)
            }
            assertEquals(2, networkCalls)
            val image = cache.cachedMediaImageQueries.selectByOwnerIds(server.value, user, "Media", listOf("media-A")).executeAsOne()
            val emissions = linkedMapOf<String, MutableList<Resource<List<MediaItem>>>>()
            fun subscribe(name: String, library: String) {
                val values = mutableListOf<Resource<List<MediaItem>>>()
                emissions[name] = values
                jobs += backgroundScope.launch(dispatcher + metrics.owner.asContextElement(name)) {
                    repository.observeBrowse(query(library)).collect { values += it }
                }
            }
            // All repository/flow work uses this scheduler; runCurrent drains actual synchronous JDBC
            // materialization and downstream mapping, including notifications whose values are deduplicated.
            fun drain() = testScheduler.runCurrent()
            fun writeImage(url: String) = cache.transaction {
                cache.cachedMediaImageQueries.insertOrReplace(image.server_id, image.user_id, image.owner_kind,
                    image.owner_id, image.source_key, image.source_kind, url, image.full_size_url, image.kind, image.cached_at_epoch_ms)
            }
            fun stage(name: String, expectedReaders: Set<String>, changes: Map<String, Int>, verify: () -> Unit = {}, write: () -> Unit) {
                val before = emissions.mapValues { it.value.size }
                metrics.reset()
                val begin = System.nanoTime()
                write()
                drain()
                val deltas = emissions.mapValues { (name, values) -> values.size - before.getValue(name) }
                metrics.report(name, System.nanoTime() - begin, deltas)
                // Domain assertions precede accounting assertions so a semantic mutation reports
                // the stale image/favorite value even when Resource deduplication suppresses emission.
                verify()
                assertEquals(emissions.keys.associateWith { changes[it] ?: 0 }, deltas, name)
                assertEquals(expectedReaders, metrics.selects.map { it.owner }.toSet(), name)
                for (reader in expectedReaders) {
                    val reads = metrics.selects.filter { it.owner == reader }
                    // Count categories and materialization, rather than merely waiting for an emission.
                    assertEquals(mapOf("snapshot" to 1, "images" to 1, "effective-user" to 1, "pending-check" to 1), reads.groupingBy { it.kind }.eachCount(), "$name/$reader")
                }
                assertTrue(metrics.notifications.isNotEmpty(), "$name must commit a real generated-SQL notification")
                assertEquals(metrics.opens, metrics.closes, "$name short connections must close")
            }
            metrics.reset()
            started = System.nanoTime()
            subscribe("A1", "A")
            drain()
            assertEquals(listOf(item("A")), emissions.getValue("A1").last().value)
            assertEquals(mapOf("snapshot" to 1, "images" to 1, "effective-user" to 1, "pending-check" to 1), metrics.selects.groupingBy { it.kind }.eachCount())
            metrics.report("first-observer", System.nanoTime() - started, mapOf("A1" to emissions.getValue("A1").size))

            stage("same-image-value", setOf("A1"), emptyMap()) { writeImage(image.url) }
            assertEquals(listOf(item("A")), emissions.getValue("A1").last().value)
            stage("unrelated-table", emptySet(), emptyMap()) { cache.transaction { cache.cachedGenreQueries.deleteAll() } }
            stage("effective-image", setOf("A1"), mapOf("A1" to 1), verify = {
                assertEquals("changed-A", emissions.getValue("A1").last().value!!.single().images.single().url, "Effective image notification must expose the committed URL")
            }) { writeImage("changed-A") }
            stage("effective-user", setOf("A1"), mapOf("A1" to 1), verify = {
                assertEquals(false, emissions.getValue("A1").last().value!!.single().isFavorite, "Effective user-state notification must expose committed favorite=false")
            }) {
                cache.transaction { cache.cachedMediaUserStateQueries.clearFavoriteByMediaIds(server.value, user, listOf("media-A")) }
            }
            assertEquals(false, emissions.getValue("A1").last().value!!.single().isFavorite)
            assertEquals("changed-A", emissions.getValue("A1").last().value!!.single().images.single().url)

            metrics.reset()
            started = System.nanoTime()
            subscribe("A2", "A")
            drain()
            assertEquals(emissions.getValue("A1").last().value, emissions.getValue("A2").last().value)
            metrics.report("second-same-key-subscribe", System.nanoTime() - started, mapOf("A2" to emissions.getValue("A2").size))
            assertEquals(0, metrics.selects.size, "A joining observer must reuse the active CacheRead snapshot")
            stage("same-key-two-observers", setOf("A1"), mapOf("A1" to 1, "A2" to 1)) { writeImage("changed-A-twice") }
            metrics.reset()
            started = System.nanoTime()
            subscribe("A3", "A")
            subscribe("A4", "A")
            drain()
            assertEquals(0, metrics.selects.size, "Four same-key observers must still own one materialization chain")
            assertEquals(listenersPerUpstream, metrics.listeners.size, "Four same-key observers share one generated listener set")
            stage("same-key-four-observers", setOf("A1"), listOf("A1", "A2", "A3", "A4").associateWith { 1 }) {
                writeImage("changed-A-four")
            }
            metrics.reset()
            subscribe("B1", "B")
            drain()
            assertEquals(listOf(item("B")), emissions.getValue("B1").last().value)
            metrics.report("different-library-key-subscribe", System.nanoTime() - started, mapOf("B1" to emissions.getValue("B1").size))
            assertEquals(4, metrics.selects.size, "A distinct complete query key needs its own snapshot")
            stage("cross-library-image-fanout", setOf("A1", "B1"), listOf("A1", "A2", "A3", "A4").associateWith { 1 }) { writeImage("changed-A-final") }
            for (name in listOf("A1", "A2", "A3", "A4")) {
                val actual = emissions.getValue(name).last().value!!.single()
                assertEquals(item("A").copy(images = listOf(item("A").images.single().copy(url = "changed-A-final")), isFavorite = false), actual)
            }
            assertEquals(listOf(item("B")), emissions.getValue("B1").last().value)
            assertEquals(2, networkCalls, "CacheOnly subscriptions never call the datasource")

            // The first participant's cancellation must not cancel the shared upstream, whose
            // measured context still carries A1. Only A4 remains after these three departures.
            for (job in jobs.take(3)) job.cancelAndJoin()
            assertEquals(2 * listenersPerUpstream, metrics.listeners.size, "One listener set per still-active full query identity")
            stage("first-participant-cancelled", setOf("A1", "B1"), mapOf("A4" to 1), verify = {
                assertEquals("surviving-A", emissions.getValue("A4").last().value!!.single().images.single().url)
            }) { writeImage("surviving-A") }
            jobs[3].cancelAndJoin()
            assertEquals(listenersPerUpstream, metrics.listeners.size, "Last A participant must release A's listeners before cancellation returns")
            metrics.reset()
            writeImage("detached-A")
            drain()
            assertEquals(setOf("B1"), metrics.selects.map { it.owner }.toSet(), "Retired A upstream must do no work")
            assertEquals("surviving-A", emissions.getValue("A4").last().value!!.single().images.single().url)
            metrics.reset()
            started = System.nanoTime()
            subscribe("A-new", "A")
            drain()
            assertEquals(4, metrics.selects.size, "A new lifetime must materialize a fresh snapshot")
            assertEquals("detached-A", emissions.getValue("A-new").last().value!!.single().images.single().url)
            metrics.report("new-lifetime", System.nanoTime() - started, mapOf("A-new" to emissions.getValue("A-new").size))
            tokens.write(RealServerRepository.tokenKey(server), "rotated-synthetic-token")
            metrics.reset()
            started = System.nanoTime()
            subscribe("A-new-session", "A")
            drain()
            assertEquals(4, metrics.selects.size, "A different session fingerprint must not consume the previous session's replay")
            assertEquals(emissions.getValue("A-new").last().value, emissions.getValue("A-new-session").last().value)
            assertEquals(3 * listenersPerUpstream, metrics.listeners.size, "Session identities own separate upstream listeners")
            metrics.report("new-session", System.nanoTime() - started, mapOf("A-new-session" to emissions.getValue("A-new-session").size))
            assertEquals(2, networkCalls)
            for (job in jobs) job.cancelAndJoin()
            jobs.clear()
            assertEquals(0, metrics.listeners.size, "All generated listeners must be removed")
            metrics.reset()
            writeImage("unobserved-A")
            drain()
            assertEquals(0, metrics.selects.size, "No orphan upstream may read after the final cancellation")
            driver.close()
            driver = null
            assertEquals(0, metrics.liveConnections, "WAL anchor and all short connections close")

            metrics.reset()
            started = System.nanoTime()
            driver = open()
            metrics.report("reopen-existing-schema", System.nanoTime() - started, emptyMap())
            val reopenedDriver = MeasuringDriver(driver, metrics)
            val reopened = repository(YanamixCache(reopenedDriver), reopenedDriver)
            metrics.reset()
            val reopenedValues = mutableListOf<Resource<List<MediaItem>>>()
            jobs += backgroundScope.launch(dispatcher + metrics.owner.asContextElement("reopened-A")) {
                reopened.observeBrowse(query("A")).collect { reopenedValues += it }
            }
            started = System.nanoTime()
            drain()
            assertEquals("unobserved-A", reopenedValues.last().value!!.single().images.single().url)
            assertEquals(2, networkCalls)
            metrics.report("reopened-first-observer", System.nanoTime() - started, mapOf("reopened-A" to reopenedValues.size))
        } finally {
            for (job in jobs) job.cancelAndJoin()
            driver?.close()
            assertEquals(0, metrics.liveConnections)
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }

    private data class Select(val owner: String, val kind: String, val nanos: Long)
    private class Metrics {
        val owner = ThreadLocal.withInitial { "writer" }
        val selects = mutableListOf<Select>()
        val notifications = mutableListOf<List<String>>()
        val listeners = mutableSetOf<Query.Listener>()
        var opens = 0
        var closes = 0
        var prepares = 0
        var openNs = 0L
        var prepareNs = 0L
        var closeNs = 0L
        var liveConnections = 0
        fun reset() { selects.clear(); notifications.clear(); opens = 0; closes = 0; prepares = 0; openNs = 0; prepareNs = 0; closeNs = 0 }
        fun connect(url: String, properties: Properties): Connection {
            val begin = System.nanoTime()
            val real = DriverManager.getConnection(url, properties)
            openNs += System.nanoTime() - begin
            opens++
            liveConnections++
            return Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                val start = System.nanoTime()
                try {
                    method.invoke(real, *(args ?: emptyArray())).also {
                        if (method.name == "close") { closes++; liveConnections-- }
                    }
                } catch (failure: InvocationTargetException) {
                    throw failure.targetException
                } finally {
                    when (method.name) {
                        "prepareStatement" -> { prepares++; prepareNs += System.nanoTime() - start }
                        "close" -> closeNs += System.nanoTime() - start
                    }
                }
            } as Connection
        }
        fun report(stage: String, elapsed: Long, emissions: Map<String, Int>) {
            val counts = selects.groupingBy { "${it.owner}/${it.kind}" }.eachCount().toSortedMap()
            println("SQL_COST stage=$stage select=${selects.size} categories=$counts notifications=$notifications opens=$opens closes=$closes jdbc_prepareStatement=$prepares open_ns=$openNs prepare_ns=$prepareNs close_ns=$closeNs select_materialized_ns=${selects.sumOf { it.nanos }} stage_ns=$elapsed emissions=$emissions live=$liveConnections")
        }
    }

    /** Delegation preserves transaction, binding and listener behavior of the production driver. */
    private class MeasuringDriver(private val delegate: SqlDriver, private val metrics: Metrics) : SqlDriver by delegate {
        override fun <R> executeQuery(identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<R> {
            val begin = System.nanoTime()
            try {
                return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
            } finally {
                if (sql.trimStart().startsWith("SELECT", true) || sql.trimStart().startsWith("WITH", true)) {
                    val kind = when {
                        "CacheMetadata" in sql && "CachedQueryResult" in sql -> "snapshot"
                        "FROM CachedMediaUserState" in sql -> "effective-user"
                        "FROM PendingOperation" in sql -> "pending-check"
                        "CachedMediaImage" in sql -> "images"
                        else -> "other"
                    }
                    // Desktop driver and SQLDelight generated mappers are synchronous; return means
                    // the executeAsList mapper has advanced/materialized all cursor rows.
                    metrics.selects += Select(metrics.owner.get(), kind, System.nanoTime() - begin)
                }
            }
        }
        override fun notifyListeners(vararg queryKeys: String) {
            metrics.notifications += queryKeys.toList()
            delegate.notifyListeners(*queryKeys)
        }
        override fun addListener(vararg queryKeys: String, listener: Query.Listener) {
            metrics.listeners += listener
            delegate.addListener(*queryKeys, listener = listener)
        }
        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) {
            delegate.removeListener(*queryKeys, listener = listener)
            check(metrics.listeners.remove(listener))
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String) = strings[key]
        override suspend fun writeString(key: String, value: String?) { if (value == null) strings.remove(key) else strings[key] = value }
        override suspend fun readBoolean(key: String) = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) { if (value == null) booleans.remove(key) else booleans[key] = value }
    }
    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String) = values[key]
        override suspend fun write(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = value }
    }
    private fun silentLogger(): AppLogger = Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger
    private fun query(library: String) = MediaQuery(server, libraryId = LibraryId(library), cachePolicy = CachePolicy.CacheOnly)
    private fun item(library: String) = MediaItem(MediaRef(server, MediaId("media-$library")), "Synthetic $library", MediaType.Movie,
        libraryId = LibraryId(library), images = listOf(MediaImage("image-$library", "full-$library", MediaImageKind.Primary)), isFavorite = true)
    private companion object {
        val server = ServerId("server-synthetic")
        const val user = "user-synthetic"
        // 每个快照上游登记三个表依赖互不相交的生成查询监听：快照本身（CacheMetadata / CachedQueryResult /
        // CachedMediaItem）、只登记 CachedMediaImage 的触发查询，以及只登记 CachedMediaUserState +
        // PendingOperation 的有效用户态触发查询（后两者 asFlow 不执行，不增加 select）。
        const val listenersPerUpstream = 3
    }
}
