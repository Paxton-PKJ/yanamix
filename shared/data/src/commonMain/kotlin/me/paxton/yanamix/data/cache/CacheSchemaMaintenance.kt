package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver

internal fun SqlDriver.ensureCacheSchemaMaintenance() {
    ensureUserScopedCacheTables()
    ensureGenreCacheTable()
    ensureCacheMetadataFamilyKeyColumn()
    ensureCachedMediaItemProductionEndYearColumn()
    ensureCachedMediaItemBadgeColumns()
    ensureCachedMediaItemMetaColumns()
    ensureCachedMediaImageFullSizeUrlColumn()
    ensureCachedMediaItemWatchedColumns()
    ensureCachedMediaItemFavoriteColumn()
    ensureCachedMediaItemEpisodeColumns()
    ensureCachedMediaUserStateTable()
    ensureItemLibraryAttributionTable()
    ensureCachedMediaDetailTable()
    ensureCachedPlaybackTracksTable()
    ensureCachedMediaItemAggregateTables()
    ensureCachedPersonDetailTable()
    ensureCachedPersonListTable()
}

/**
 * ADR-0045 requires authenticated cache rows to be isolated by user. Legacy rows have no user
 * identity that can be migrated safely, so only the disposable cache tables are rebuilt. The
 * database file itself and every non-cache store remain untouched.
 */
internal fun SqlDriver.ensureUserScopedCacheTables() {
    val requiresRebuild = requiredCacheTableColumns.any { (tableName, requiredColumns) ->
        requiredColumns.any { columnName -> !tableHasColumn(tableName, columnName) }
    }
    if (!requiresRebuild) return

    YanamixCache(this).transaction {
        userScopedCacheTableNames.forEach { tableName -> executeSql("DROP TABLE IF EXISTS $tableName") }
        userScopedCacheCreateStatements.forEach(::executeSql)
    }
}

internal fun SqlDriver.ensureItemLibraryAttributionTable() {
    executeSql(userScopedCacheCreateStatements.last())
}

/**
 * 详情缓存表（ADR-0056）。整张表是新增的，故只需 `CREATE TABLE IF NOT EXISTS`——没有旧行要迁移，
 * 也没有列要补。payload 结构演进走 `CachedMediaDetailPayload.VERSION`（读取端版本不等即当作未命中回源），
 * 不走 ALTER TABLE：本表只有一个 blob 业务列，没有可 ALTER 的东西。
 *
 * 刻意**不**放进 [userScopedCacheCreateStatements]：那个清单同时被
 * [ensureUserScopedCacheTables] 的「缺 user_id 列就整批 DROP 重建」逻辑使用，
 * 把新表放进去会让它参与那条重建路径，而本表从第一天起就带 user_id、永远不需要被那条路径重建。
 */
internal fun SqlDriver.ensureCachedMediaDetailTable() {
    executeSql(cachedMediaDetailCreateStatement)
}

/**
 * 播放信息文件固有部分的缓存表（ADR-0057）。与 [ensureCachedMediaDetailTable] 同理：
 * 整张表新增，只需 `CREATE TABLE IF NOT EXISTS`，结构演进走
 * `CachedPlaybackTracksPayload.VERSION` 而非 ALTER TABLE。
 */
internal fun SqlDriver.ensureCachedPlaybackTracksTable() {
    if (!tableExists("CachedPlaybackTracks")) {
        executeSql(cachedPlaybackTracksCreateStatement)
        return
    }
    val columns = tableInfo("CachedPlaybackTracks")
    val expectedPrimaryKey = listOf("server_id", "user_id", "media_id", "source_key")
    val expectedColumns = setOf(
        "server_id", "user_id", "media_id", "source_key", "position",
        "payload", "payload_version", "cached_at_epoch_ms",
    )
    val actualPrimaryKey = columns.sortedBy { it.pk }.filter { it.pk > 0 }.map { it.name }
    if (
        expectedPrimaryKey == actualPrimaryKey &&
        columns.map { it.name }.toSet().containsAll(expectedColumns)
    ) return

    // 旧表没有可靠的文件 source identity；按可丢弃缓存定向重建，禁止猜测 direct/transcoded 后缀。
    YanamixCache(this).transaction {
        executeSql("DROP TABLE IF EXISTS CachedPlaybackTracks")
        executeSql(cachedPlaybackTracksCreateStatement)
    }
}

private fun SqlDriver.ensureCachedMediaItemAggregateTables() {
    executeSql(cachedMediaContributionCommitCreateStatement)
    executeSql(cachedMediaItemContributionCreateStatement)
    if (!tableExists("CachedMediaItem")) return
    val columns = tableInfo("CachedMediaItem").map { it.name }.toSet()
    if (columns.containsAll(setOf("aggregate_version", "projected_commit_id"))) return

    // 旧共享行无法证明来自哪个端点；只失效媒体聚合根，不把历史值猜成任一 contribution。
    YanamixCache(this).transaction {
        executeSql("DROP TABLE IF EXISTS CachedMediaItem")
        executeSql(cachedMediaItemCreateStatement)
    }
}

/**
 * 人物详情缓存表（ADR-0059）。与 [ensureCachedMediaDetailTable] 同理：整张表新增，
 * 只需 `CREATE TABLE IF NOT EXISTS`，结构演进走 `CachedPersonDetailPayload.VERSION` 而非 ALTER TABLE。
 */
internal fun SqlDriver.ensureCachedPersonDetailTable() {
    executeSql(cachedPersonDetailCreateStatement)
}

/**
 * 人物列表快照表（ADR-0059），承载收藏演员页签。同上：整张表新增，结构演进走
 * `CachedPersonListPayload.VERSION`。
 */
internal fun SqlDriver.ensureCachedPersonListTable() {
    executeSql(cachedPersonListCreateStatement)
}

internal fun SqlDriver.ensureGenreCacheTable() {
    executeSql(userScopedCacheCreateStatements[1])
}

private fun SqlDriver.ensureCachedMediaItemProductionEndYearColumn() {
    if (tableHasColumn("CachedMediaItem", "production_end_year")) return
    executeSql("ALTER TABLE CachedMediaItem ADD COLUMN production_end_year INTEGER")
}

private fun SqlDriver.ensureCachedMediaItemBadgeColumns() {
    if (!tableHasColumn("CachedMediaItem", "episode_count")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN episode_count INTEGER")
    }
    if (!tableHasColumn("CachedMediaItem", "community_rating")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN community_rating REAL")
    }
}

// 推荐信息行 / 亲和度推算依赖 genres、contentRating、tags；旧缓存表无这些列时命中后恒为空。
// 仅 ADD COLUMN，不删表、不迁移业务值；配合 browse/latest cacheKey 版本递增使旧行失效后重拉。
private fun SqlDriver.ensureCachedMediaItemMetaColumns() {
    if (!tableHasColumn("CachedMediaItem", "genres")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN genres TEXT")
    }
    if (!tableHasColumn("CachedMediaItem", "content_rating")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN content_rating TEXT")
    }
    if (!tableHasColumn("CachedMediaItem", "tags")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN tags TEXT")
    }
}

// hero/全幅大图消费点需要原图 URL（无服务端尺寸参数）；旧缓存行只存约束缩略图 url，无此列时回退 url（会糊）。
// 仅 ADD COLUMN，不删表；新写入行填 full_size_url，旧行读取时 CacheMappers 回退到 url。见 ADR-0030/0045。
// 观看态（ADR-0052）：旧缓存行无这四列，命中后 watchedState 恒为 null，使「播放状态」筛选把所有条目
// 判为未观看，且 watchHistory 缓存命中时继续观看卡的进度条会整条消失。
// 仅 ADD COLUMN，不删表、不迁移业务值；配合 browse/latest cacheKey 递增到 v8 使旧行失效后重拉。
private fun SqlDriver.ensureCachedMediaItemWatchedColumns() {
    if (!tableHasColumn("CachedMediaItem", "watched_status")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN watched_status TEXT")
    }
    if (!tableHasColumn("CachedMediaItem", "playback_position_ms")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN playback_position_ms INTEGER")
    }
    if (!tableHasColumn("CachedMediaItem", "playback_duration_ms")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN playback_duration_ms INTEGER")
    }
    if (!tableHasColumn("CachedMediaItem", "last_played_epoch_ms")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN last_played_epoch_ms INTEGER")
    }
}

private fun SqlDriver.ensureCachedMediaImageFullSizeUrlColumn() {
    if (tableHasColumn("CachedMediaImage", "full_size_url")) return
    executeSql("ALTER TABLE CachedMediaImage ADD COLUMN full_size_url TEXT")
}

// 收藏态（ADR-0053）：旧缓存行无此列。详情页首屏改为先画本地缓存摘要（cachedMediaSummary 按 media_id
// 直取，绕过查询快照），hero 上的收藏按钮直接读这一位；独立用户状态的 NULL 表示该来源尚未建立
// 权威收藏值，只有它与 legacy 列同时为 NULL 时 CacheMappers 才判该行损坏。
// 仅 ADD COLUMN，不删表、不迁移业务值。此处**不**递增缓存键：条目级读绕过快照，键递增管不到那种旧行，
// 真正的防线是映射层的「两处来源均未知才损坏」（见 CacheMappers.toDomain）。
private fun SqlDriver.ensureCachedMediaItemFavoriteColumn() {
    if (tableHasColumn("CachedMediaItem", "is_favorite")) return
    executeSql("ALTER TABLE CachedMediaItem ADD COLUMN is_favorite INTEGER")
}

private fun SqlDriver.ensureCachedMediaUserStateTable() {
    executeSql(cachedMediaUserStateCreateStatement)
    if (!tableColumnIsNotNull("CachedMediaUserState", "is_favorite")) return

    // Existing releases created this table with NOT NULL. SQLite cannot alter that constraint in place;
    // rebuild the small user-state table so upgraded installations can represent an unknown favorite axis.
    YanamixCache(this).transaction {
        executeSql("DROP TABLE IF EXISTS CachedMediaUserState_nullable_migration")
        executeSql(cachedMediaUserStateNullableMigrationCreateStatement)
        executeSql(
            """
                INSERT INTO CachedMediaUserState_nullable_migration (
                    server_id, user_id, media_id,
                    watched_status, playback_position_ms, playback_duration_ms, last_played_epoch_ms,
                    is_favorite, cached_at_epoch_ms
                )
                SELECT server_id, user_id, media_id,
                       watched_status, playback_position_ms, playback_duration_ms, last_played_epoch_ms,
                       is_favorite, cached_at_epoch_ms
                FROM CachedMediaUserState
            """.trimIndent(),
        )
        executeSql("DROP TABLE CachedMediaUserState")
        executeSql("ALTER TABLE CachedMediaUserState_nullable_migration RENAME TO CachedMediaUserState")
    }
}

private fun SqlDriver.ensureCacheMetadataFamilyKeyColumn() {
    if (tableHasColumn("CacheMetadata", "family_key")) return
    executeSql("ALTER TABLE CacheMetadata ADD COLUMN family_key TEXT")
}

// 集归属（ADR-0054）：旧缓存行无这四列。ADR-0052 把 watchHistory 变成缓存端点后，命中路径读回的
// Episode 行缺集归属，于是继续观看卡把**集标题当作主标题**、副标题退化成同一串、且
// toWatchHistoryNavigation() 因 seriesRef 为 null 把点击目标指向集自身而不是「剧集页 + 续播定位」。
// 首次进入是 MISS 走网络所以正常，第二次起才退化——这是本轮修掉的在架缺陷。
// 仅 ADD COLUMN，不删表、不迁移业务值；配合 watchHistory cacheKey 递增到 v2 使旧行失效后重拉。
private fun SqlDriver.ensureCachedMediaItemEpisodeColumns() {
    if (!tableHasColumn("CachedMediaItem", "series_id")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN series_id TEXT")
    }
    if (!tableHasColumn("CachedMediaItem", "series_title")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN series_title TEXT")
    }
    if (!tableHasColumn("CachedMediaItem", "season_number")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN season_number INTEGER")
    }
    if (!tableHasColumn("CachedMediaItem", "episode_number")) {
        executeSql("ALTER TABLE CachedMediaItem ADD COLUMN episode_number INTEGER")
    }
}

private fun SqlDriver.tableHasColumn(tableName: String, columnName: String): Boolean = executeQuery(
    identifier = null,
    sql = "PRAGMA table_info($tableName)",
    mapper = { cursor ->
        var exists = false
        while (cursor.next().value) {
            if (cursor.getString(1) == columnName) exists = true
        }
        QueryResult.Value(exists)
    },
    parameters = 0,
    binders = null,
).value

private data class CacheTableColumn(val name: String, val pk: Long)

private fun SqlDriver.tableInfo(tableName: String): List<CacheTableColumn> = executeQuery(
    identifier = null,
    sql = "PRAGMA table_info($tableName)",
    mapper = { cursor ->
        val columns = mutableListOf<CacheTableColumn>()
        while (cursor.next().value) {
            columns += CacheTableColumn(cursor.getString(1) ?: "", cursor.getLong(5) ?: 0L)
        }
        QueryResult.Value(columns)
    },
    parameters = 0,
    binders = null,
).value

private fun SqlDriver.tableExists(tableName: String): Boolean = executeQuery(
    identifier = null,
    sql = "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
    mapper = { cursor -> QueryResult.Value(cursor.next().value) },
    parameters = 1,
    binders = { bindString(0, tableName) },
).value

private fun SqlDriver.tableColumnIsNotNull(tableName: String, columnName: String): Boolean = executeQuery(
    identifier = null,
    sql = "PRAGMA table_info($tableName)",
    mapper = { cursor ->
        var notNull = false
        while (cursor.next().value) {
            if (cursor.getString(1) == columnName) notNull = cursor.getLong(3) == 1L
        }
        QueryResult.Value(notNull)
    },
    parameters = 0,
    binders = null,
).value

private fun SqlDriver.executeSql(sql: String) {
    execute(
        identifier = null,
        sql = sql,
        parameters = 0,
        binders = null,
    )
}

private val requiredCacheTableColumns = mapOf(
    "CachedLibrary" to setOf("cache_key", "user_id"),
    "CachedGenre" to setOf("user_id", "cache_key"),
    "CachedMediaItem" to setOf("user_id"),
    // 旧表只有裸 media_id，无法证明它属于 Media/Library/Genre；缺 owner 列时整批失效可丢弃缓存。
    "CachedMediaImage" to setOf(
        "user_id", "owner_kind", "owner_id", "source_key", "source_kind", "cached_at_epoch_ms",
    ),
    "CachedQueryResult" to setOf("user_id"),
    "CacheMetadata" to setOf("user_id"),
    "ItemLibraryAttribution" to setOf("user_id"),
)

private val userScopedCacheTableNames = requiredCacheTableColumns.keys

private val userScopedCacheCreateStatements = listOf(
    """
        CREATE TABLE IF NOT EXISTS CachedLibrary (
            cache_key TEXT NOT NULL,
            server_id TEXT NOT NULL,
            user_id TEXT NOT NULL,
            library_id TEXT NOT NULL,
            name TEXT NOT NULL,
            supported_types TEXT NOT NULL,
            cached_at_epoch_ms INTEGER NOT NULL,
            PRIMARY KEY (cache_key, server_id, user_id, library_id)
        )
    """.trimIndent(),
    """
        CREATE TABLE IF NOT EXISTS CachedGenre (
            cache_key TEXT NOT NULL,
            server_id TEXT NOT NULL,
            user_id TEXT NOT NULL,
            library_id TEXT NOT NULL,
            genre_id TEXT NOT NULL,
            name TEXT NOT NULL,
            cached_at_epoch_ms INTEGER NOT NULL,
            PRIMARY KEY (cache_key, server_id, user_id, library_id, genre_id)
        )
    """.trimIndent(),
    """
        CREATE TABLE IF NOT EXISTS CachedMediaItem (
            server_id TEXT NOT NULL,
            user_id TEXT NOT NULL,
            media_id TEXT NOT NULL,
            title TEXT NOT NULL,
            type TEXT NOT NULL,
            library_id TEXT,
            overview TEXT,
            runtime_ms INTEGER,
            production_year INTEGER,
            production_end_year INTEGER,
            episode_count INTEGER,
            community_rating REAL,
            genres TEXT,
            content_rating TEXT,
            tags TEXT,
            watched_status TEXT,
            playback_position_ms INTEGER,
            playback_duration_ms INTEGER,
            last_played_epoch_ms INTEGER,
            is_favorite INTEGER,
            series_id TEXT,
            series_title TEXT,
            season_number INTEGER,
            episode_number INTEGER,
            aggregate_version INTEGER NOT NULL,
            projected_commit_id INTEGER NOT NULL,
            cached_at_epoch_ms INTEGER NOT NULL,
            PRIMARY KEY (server_id, user_id, media_id)
        )
    """.trimIndent(),
    """
        CREATE TABLE IF NOT EXISTS CachedMediaImage (
            server_id TEXT NOT NULL,
            user_id TEXT NOT NULL,
            owner_kind TEXT NOT NULL,
            owner_id TEXT NOT NULL,
            source_key TEXT NOT NULL,
            source_kind TEXT NOT NULL,
            url TEXT NOT NULL,
            kind TEXT NOT NULL,
            cached_at_epoch_ms INTEGER NOT NULL,
            PRIMARY KEY (server_id, user_id, owner_kind, owner_id, source_key, kind)
        )
    """.trimIndent(),
    """
        CREATE TABLE IF NOT EXISTS CachedQueryResult (
            cache_key TEXT NOT NULL,
            media_id TEXT NOT NULL,
            server_id TEXT NOT NULL,
            user_id TEXT NOT NULL,
            position INTEGER NOT NULL,
            PRIMARY KEY (cache_key, media_id, server_id, user_id)
        )
    """.trimIndent(),
    """
        CREATE TABLE IF NOT EXISTS CacheMetadata (
            cache_key TEXT NOT NULL,
            server_id TEXT NOT NULL,
            user_id TEXT NOT NULL,
            family_key TEXT,
            last_refresh_epoch_ms INTEGER NOT NULL,
            PRIMARY KEY (cache_key, server_id, user_id)
        )
    """.trimIndent(),
    """
        CREATE TABLE IF NOT EXISTS ItemLibraryAttribution (
            server_id TEXT NOT NULL,
            user_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            library_id TEXT NOT NULL,
            cached_at_epoch_ms INTEGER NOT NULL,
            PRIMARY KEY (server_id, user_id, item_id)
        )
    """.trimIndent(),
)

// 播放信息文件固有部分（ADR-0057）。与 CachedPlaybackTracks.sq 的 CREATE 必须逐字一致。
// 注意**没有** profile 指纹列：本表只存与 DeviceProfile 无关的文件属性（delivery 不入库）。
private val cachedPlaybackTracksCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedPlaybackTracks (
        server_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        media_id TEXT NOT NULL,
        source_key TEXT NOT NULL,
        position INTEGER NOT NULL,
        payload TEXT NOT NULL,
        payload_version INTEGER NOT NULL,
        cached_at_epoch_ms INTEGER NOT NULL,
        PRIMARY KEY (server_id, user_id, media_id, source_key)
    )
""".trimIndent()

private val cachedMediaContributionCommitCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedMediaContributionCommit (
        commit_id INTEGER PRIMARY KEY AUTOINCREMENT
    )
""".trimIndent()

private val cachedMediaItemContributionCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedMediaItemContribution (
        server_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        media_id TEXT NOT NULL,
        source_key TEXT NOT NULL,
        source_kind TEXT NOT NULL,
        commit_id INTEGER NOT NULL,
        title TEXT,
        type TEXT,
        library_id TEXT,
        overview TEXT,
        runtime_ms INTEGER,
        production_year INTEGER,
        production_end_year INTEGER,
        episode_count INTEGER,
        community_rating REAL,
        genres TEXT,
        content_rating TEXT,
        tags TEXT,
        favorite_hint INTEGER,
        series_id TEXT,
        series_title TEXT,
        season_number INTEGER,
        episode_number INTEGER,
        cached_at_epoch_ms INTEGER NOT NULL,
        PRIMARY KEY (server_id, user_id, media_id, source_key)
    )
""".trimIndent()

private val cachedMediaItemCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedMediaItem (
        server_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        media_id TEXT NOT NULL,
        title TEXT NOT NULL,
        type TEXT NOT NULL,
        library_id TEXT,
        overview TEXT,
        runtime_ms INTEGER,
        production_year INTEGER,
        production_end_year INTEGER,
        episode_count INTEGER,
        community_rating REAL,
        genres TEXT,
        content_rating TEXT,
        tags TEXT,
        watched_status TEXT,
        playback_position_ms INTEGER,
        playback_duration_ms INTEGER,
        last_played_epoch_ms INTEGER,
        is_favorite INTEGER,
        series_id TEXT,
        series_title TEXT,
        season_number INTEGER,
        episode_number INTEGER,
        aggregate_version INTEGER NOT NULL,
        projected_commit_id INTEGER NOT NULL,
        cached_at_epoch_ms INTEGER NOT NULL,
        PRIMARY KEY (server_id, user_id, media_id)
    )
""".trimIndent()

private val cachedMediaUserStateCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedMediaUserState (
        server_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        media_id TEXT NOT NULL,
        watched_status TEXT,
        playback_position_ms INTEGER,
        playback_duration_ms INTEGER,
        last_played_epoch_ms INTEGER,
        is_favorite INTEGER,
        cached_at_epoch_ms INTEGER NOT NULL,
        PRIMARY KEY (server_id, user_id, media_id)
    )
""".trimIndent()

private val cachedMediaUserStateNullableMigrationCreateStatement = cachedMediaUserStateCreateStatement
    .replace("CachedMediaUserState", "CachedMediaUserState_nullable_migration")

// 详情缓存（ADR-0056）。与 CachedMediaDetail.sq 的 CREATE 必须逐字一致。
private val cachedMediaDetailCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedMediaDetail (
        server_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        media_id TEXT NOT NULL,
        payload TEXT NOT NULL,
        payload_version INTEGER NOT NULL,
        cached_at_epoch_ms INTEGER NOT NULL,
        PRIMARY KEY (server_id, user_id, media_id)
    )
""".trimIndent()

// 人物详情缓存（ADR-0059）。与 CachedPersonDetail.sq 的 CREATE 必须逐字一致。
// 主键含 person_id 而**不含 name**：name 不作为唯一身份（见 PersonRef 的 KDoc），它存在 payload 里。
private val cachedPersonDetailCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedPersonDetail (
        server_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        person_id TEXT NOT NULL,
        payload TEXT NOT NULL,
        payload_version INTEGER NOT NULL,
        cached_at_epoch_ms INTEGER NOT NULL,
        PRIMARY KEY (server_id, user_id, person_id)
    )
""".trimIndent()

// 人物列表快照（ADR-0059）。与 CachedPersonList.sq 的 CREATE 必须逐字一致。
// 主键第三列是 cache_key（不是 person_id）：本表按查询身份整份存一个列表。
private val cachedPersonListCreateStatement = """
    CREATE TABLE IF NOT EXISTS CachedPersonList (
        server_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        cache_key TEXT NOT NULL,
        payload TEXT NOT NULL,
        payload_version INTEGER NOT NULL,
        cached_at_epoch_ms INTEGER NOT NULL,
        PRIMARY KEY (server_id, user_id, cache_key)
    )
""".trimIndent()
