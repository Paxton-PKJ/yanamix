package me.paxton.yanamix.data.fake

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackDeletePreview
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.PlaybackSessionId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCredit
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.PlaybackHistory
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.PlaybackHistoryRepository
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.domain.server.AuthSessionRef
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.server.UserProfile
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

// -- seed data ----------------------------------------------------------------

private val serverS1 = ServerId("s1")
private val serverS2 = ServerId("s2")
private val userU1 = UserId("u1")

private val libMoviesS1 = LibraryId("lib-movies-s1")
private val libSeriesS1 = LibraryId("lib-series-s1")
private val libAnimS2 = LibraryId("lib-anim-s2")

private val mInception = MediaId("m-inception")
private val mShawshank = MediaId("m-shawshank")
private val mBreakingBad = MediaId("m-breaking-bad")
private val mSpiritedAway = MediaId("m-spirited-away")
private val mAttackOnTitan = MediaId("m-aot")
private val fMoviesDirectors = MediaId("f-movies-directors")
private val fSeriesCrime = MediaId("f-series-crime")

private val gSciFi = GenreId("g-sci-fi")
private val gDrama = GenreId("g-drama")
private val gAnime = GenreId("g-anime")

private val sBrBaS1 = MediaId("s-brb-s1")
private val sBrBaS2 = MediaId("s-brb-s2")
private val sAotS1 = MediaId("s-aot-s1")
private val epBrBaS1E1 = MediaId("ep-brb-s1e1")
private val epBrBaS1E2 = MediaId("ep-brb-s1e2")
private val epBrBaS2E1 = MediaId("ep-brb-s2e1")
private val epAotS1E1 = MediaId("ep-aot-s1e1")

private val posterUrl = "https://fake-cdn.yanamix.test/poster.jpg"
private val backdropUrl = "https://fake-cdn.yanamix.test/backdrop.jpg"
private val personPhotoUrl = "https://fake-cdn.yanamix.test/person.jpg"

private val personCranston = PersonId("p-cranston")
private val personGilligan = PersonId("p-gilligan")
private val personMiyazaki = PersonId("p-miyazaki")

fun fakeServers(): List<ServerProfile> = listOf(
    ServerProfile(serverS1, "我家 NAS", "https://nas.local:8096", ServerType.Emby),
    ServerProfile(serverS2, "云服务器", "https://cloud.example.com:8096", ServerType.Emby),
)

fun fakeLibraries(serverId: ServerId): List<LibrarySummary> = when (serverId) {
    serverS1 -> listOf(
        LibrarySummary(libMoviesS1, serverS1, "电影", setOf(MediaType.Movie)),
        LibrarySummary(libSeriesS1, serverS1, "电视剧", setOf(MediaType.Series)),
    )
    serverS2 -> listOf(
        LibrarySummary(libAnimS2, serverS2, "动画", setOf(MediaType.Movie, MediaType.Series)),
    )
    else -> emptyList()
}

fun fakeMediaItems(serverId: ServerId, libraryId: LibraryId?): List<MediaItem> =
    allFakeItems().filter { item ->
        item.ref.serverId == serverId &&
            (libraryId == null || item.libraryId == libraryId)
    }

fun fakeGenres(serverId: ServerId, libraryId: LibraryId): List<Genre> = when (libraryId) {
    libMoviesS1 -> listOf(
        Genre(gSciFi, serverId, libraryId, "科幻", poster()),
        Genre(gDrama, serverId, libraryId, "剧情", poster()),
    )
    libSeriesS1 -> listOf(
        Genre(gDrama, serverId, libraryId, "剧情", poster()),
    )
    libAnimS2 -> listOf(
        Genre(gAnime, serverId, libraryId, "动画", poster()),
    )
    else -> emptyList()
}

fun fakeMediaDetail(ref: MediaRef): MediaDetail? = allFakeDetails()[ref]

fun fakePersonDetail(ref: PersonRef): PersonDetail? {
    // 仅当 serverId 与 personId 命中种子数据时返回；name 不参与匹配（与真实链路一致，仅作接口参数）。
    val seed = fakePersonSeeds[ref.personId] ?: return null
    return PersonDetail(
        ref = ref,
        name = seed.name,
        overview = seed.overview,
        images = listOf(MediaImage(personPhotoUrl, kind = MediaImageKind.Primary)),
        externalIds = seed.externalIds,
        movies = allFakeItems().filter { it.ref.serverId == ref.serverId && it.type == MediaType.Movie },
        series = allFakeItems().filter { it.ref.serverId == ref.serverId && it.type == MediaType.Series },
    )
}

fun fakeSearchItems(serverId: ServerId, keyword: String): List<MediaItem> =
    allFakeItems().filter { item ->
        item.ref.serverId == serverId &&
            item.title.contains(keyword, ignoreCase = true)
    }

fun fakeSearchPeople(serverId: ServerId, keyword: String): List<PersonSearchItem> =
    fakePersonSeeds.mapNotNull { (personId, seed) ->
        if (!seed.name.contains(keyword, ignoreCase = true)) return@mapNotNull null
        PersonSearchItem(
            ref = PersonRef(serverId, personId, seed.name),
            name = seed.name,
            overview = seed.overview,
            images = listOf(MediaImage(personPhotoUrl, kind = MediaImageKind.Primary)),
        )
    }

fun fakeSearchSuggestions(serverId: ServerId): List<String> =
    (
        allFakeItems()
            .filter { it.ref.serverId == serverId }
            .map { it.title } +
            fakePersonSeeds.values.map { it.name }
        ).distinct()

fun fakeWatchHistoryItems(serverId: ServerId): List<MediaItem> = when (serverId) {
    serverS1 -> listOf(
        MediaItem(
            ref = MediaRef(serverS1, epBrBaS1E1),
            title = "试播集",
            type = MediaType.Episode,
            libraryId = libSeriesS1,
            runtime = 58.minutes,
            images = poster(),
            watchedState = WatchedState(
                serverId = serverS1,
                userId = userU1,
                mediaId = epBrBaS1E1,
                status = WatchStatus.InProgress,
                position = PlaybackPosition(18.minutes, 58.minutes),
            ),
            seriesTitle = "绝命毒师",
            seriesRef = MediaRef(serverS1, mBreakingBad),
            seasonNumber = 1,
            episodeNumber = 1,
        ),
        MediaItem(
            ref = MediaRef(serverS1, mInception),
            title = "盗梦空间",
            type = MediaType.Movie,
            libraryId = libMoviesS1,
            runtime = 148.minutes,
            productionYear = 2010,
            images = poster(),
            watchedState = WatchedState(
                serverId = serverS1,
                userId = userU1,
                mediaId = mInception,
                status = WatchStatus.InProgress,
                position = PlaybackPosition(62.minutes, 148.minutes),
            ),
        ),
    )
    serverS2 -> listOf(
        MediaItem(
            ref = MediaRef(serverS2, epAotS1E1),
            title = "致二千年后的你",
            type = MediaType.Episode,
            libraryId = libAnimS2,
            runtime = 24.minutes,
            images = poster(),
            watchedState = WatchedState(
                serverId = serverS2,
                userId = userU1,
                mediaId = epAotS1E1,
                status = WatchStatus.InProgress,
                position = PlaybackPosition(8.minutes, 24.minutes),
            ),
            seriesTitle = "进击的巨人",
            seriesRef = MediaRef(serverS2, mAttackOnTitan),
            seasonNumber = 1,
            episodeNumber = 1,
        ),
    )
    else -> emptyList()
}

private class FakePersonSeed(
    val name: String,
    val overview: String?,
    val externalIds: Map<ExternalIdSource, String>,
)

private val fakePersonSeeds: Map<PersonId, FakePersonSeed> = mapOf(
    personCranston to FakePersonSeed(
        name = "Bryan Cranston",
        overview = "美国男演员、导演、编剧，因在《绝命毒师》中饰演沃尔特·怀特而广为人知。",
        externalIds = mapOf(ExternalIdSource.TMDB to "17419", ExternalIdSource.IMDB to "nm0186505"),
    ),
    personGilligan to FakePersonSeed(
        name = "Vince Gilligan",
        overview = "美国编剧、制片人、导演，《绝命毒师》主创。",
        externalIds = mapOf(ExternalIdSource.TMDB to "66633"),
    ),
    personMiyazaki to FakePersonSeed(
        name = "Hayao Miyazaki",
        overview = null,
        externalIds = emptyMap(),
    ),
)

private fun poster() = listOf(
    MediaImage(posterUrl, kind = MediaImageKind.Primary),
    MediaImage(backdropUrl, kind = MediaImageKind.Backdrop),
)

private fun fakeCredits(serverId: ServerId): List<MediaCredit> = listOf(
    MediaCredit(
        name = "Bryan Cranston",
        role = "Walter White",
        category = "Actor",
        personRef = PersonRef(serverId, personCranston, "Bryan Cranston"),
    ),
    MediaCredit(
        name = "Vince Gilligan",
        category = "Director",
        personRef = PersonRef(serverId, personGilligan, "Vince Gilligan"),
    ),
    // 无 personRef 的演职人员：详情页只展示、不可跳转。
    MediaCredit(name = "Hayao Miyazaki", category = "Writer"),
)

private fun allFakeItems(): List<MediaItem> = listOf(
    MediaItem(MediaRef(serverS1, mInception), "盗梦空间", MediaType.Movie, libMoviesS1, "一部关于梦境的科幻电影", 148.minutes, 2010, poster(), contentRating = "PG-13", tags = listOf("科幻", "梦境")),
    MediaItem(MediaRef(serverS1, mShawshank), "肖申克的救赎", MediaType.Movie, libMoviesS1, "希望是美好的", 142.minutes, 1994, poster(), contentRating = "R", tags = listOf("剧情")),
    MediaItem(MediaRef(serverS1, fMoviesDirectors), "导演收藏", MediaType.Folder, libMoviesS1, "电影库直接子文件夹", null, null, poster()),
    MediaItem(MediaRef(serverS1, mBreakingBad), "绝命毒师", MediaType.Series, libSeriesS1, "一名化学教师的转变", null, 2008, poster(), contentRating = "TV-MA", tags = listOf("犯罪", "剧情"), episodeCount = 62, productionEndYear = 2013),
    MediaItem(MediaRef(serverS1, fSeriesCrime), "犯罪剧", MediaType.Folder, libSeriesS1, "电视剧库直接子文件夹", null, null, poster()),
    MediaItem(MediaRef(serverS2, mSpiritedAway), "千与千寻", MediaType.Movie, libAnimS2, "宫崎骏经典动画", 125.minutes, 2001, poster(), contentRating = "PG", tags = listOf("动画")),
    MediaItem(MediaRef(serverS2, mAttackOnTitan), "进击的巨人", MediaType.Series, libAnimS2, "人类与巨人的战争", null, 2013, poster(), contentRating = "TV-MA", tags = listOf("动画", "动作"), episodeCount = 94, productionEndYear = 2023),
)

private fun allFakeDetails(): Map<MediaRef, MediaDetail> = mapOf(
    MediaRef(serverS1, mInception) to MediaDetail(
        ref = MediaRef(serverS1, mInception),
        title = "盗梦空间",
        type = MediaType.Movie,
        libraryId = libMoviesS1,
        overview = "道姆·柯布是一位经验老道的窃贼，他能够潜入人们梦境之中窃取潜意识中最有价值的秘密。",
        runtime = 148.minutes,
        productionYear = 2010,
        externalIds = mapOf(ExternalIdSource.TMDB to "27205", ExternalIdSource.IMDB to "tt1375666"),
        images = poster(),
        credits = fakeCredits(serverS1),
    ),
    MediaRef(serverS1, mShawshank) to MediaDetail(
        ref = MediaRef(serverS1, mShawshank),
        title = "肖申克的救赎",
        type = MediaType.Movie,
        libraryId = libMoviesS1,
        overview = "银行家安迪因被误判杀害妻子及其情人而被关进肖申克监狱。",
        runtime = 142.minutes,
        productionYear = 1994,
        externalIds = mapOf(ExternalIdSource.TMDB to "278", ExternalIdSource.IMDB to "tt0111161"),
        images = poster(),
        credits = fakeCredits(serverS1),
    ),
    MediaRef(serverS1, mBreakingBad) to MediaDetail(
        ref = MediaRef(serverS1, mBreakingBad),
        title = "绝命毒师",
        type = MediaType.Series,
        libraryId = libSeriesS1,
        overview = "一名普通高中化学教师沃尔特·怀特被诊断出患有肺癌后，为了家庭生计走上制毒之路。",
        productionYear = 2008,
        externalIds = mapOf(ExternalIdSource.TMDB to "1396", ExternalIdSource.IMDB to "tt0903747"),
        images = poster(),
        credits = fakeCredits(serverS1),
        seasons = listOf(
            SeasonSummary(sBrBaS1, "第一季", 1, 7),
            SeasonSummary(sBrBaS2, "第二季", 2, 13),
        ),
        episodes = listOf(
            EpisodeSummary(epBrBaS1E1, "试播集", 1, 1, 58.minutes),
            EpisodeSummary(epBrBaS1E2, "木已成舟…", 1, 2, 48.minutes),
            EpisodeSummary(epBrBaS2E1, "737", 2, 1, 47.minutes),
        ),
    ),
    MediaRef(serverS2, mSpiritedAway) to MediaDetail(
        ref = MediaRef(serverS2, mSpiritedAway),
        title = "千与千寻",
        type = MediaType.Movie,
        libraryId = libAnimS2,
        overview = "少女千寻随父母搬家途中误入了一个神秘世界。",
        runtime = 125.minutes,
        productionYear = 2001,
        externalIds = mapOf(ExternalIdSource.TMDB to "129", ExternalIdSource.IMDB to "tt0245429"),
        images = poster(),
        credits = fakeCredits(serverS2),
    ),
    MediaRef(serverS2, mAttackOnTitan) to MediaDetail(
        ref = MediaRef(serverS2, mAttackOnTitan),
        title = "进击的巨人",
        type = MediaType.Series,
        libraryId = libAnimS2,
        overview = "人类生活在被巨人支配的恐惧之中，少年艾伦誓言要将巨人全部驱逐出去。",
        productionYear = 2013,
        externalIds = mapOf(ExternalIdSource.TMDB to "1429"),
        images = poster(),
        credits = fakeCredits(serverS2),
        seasons = listOf(SeasonSummary(sAotS1, "第一季", 1, 25)),
        episodes = emptyList(),
    ),
)

// -- repository implementations -----------------------------------------------

enum class FakeDataScenario { Normal, Empty, Error }

class FakeServerRepository(
    var scenario: FakeDataScenario = FakeDataScenario.Normal,
) : ServerRepository {
    private var activeServerId: ServerId? = null
    private val customIcons = mutableMapOf<ServerId, ServerCustomIcon>()
    private val customTagsByServerId = mutableMapOf<ServerId, List<String>>()
    private val aggregationFlags = mutableMapOf<ServerId, Boolean>()
    private val serverOrder = fakeServers().map { it.id }.toMutableList()
    private val sidebarPinnedServerIds = mutableListOf<ServerId>()

    override suspend fun servers(): DomainResult<List<ServerProfile>> = when (scenario) {
        FakeDataScenario.Normal -> DomainResult.Success(orderedFakeServers().map { it.withPresentationState() })
        FakeDataScenario.Empty -> DomainResult.Success(emptyList())
        FakeDataScenario.Error -> DomainResult.Failure(
            DomainError.ExternalFailure("Fake server load error")
        )
    }

    override suspend fun server(id: ServerId): DomainResult<ServerProfile> {
        val found = fakeServers().find { it.id == id }?.withPresentationState()
        return if (found != null) DomainResult.Success(found)
        else DomainResult.Failure(DomainError.NotFound("Server not found: ${id.value}"))
    }

    override suspend fun activeServer(): DomainResult<ServerProfile?> = when (val result = servers()) {
        is DomainResult.Success -> DomainResult.Success(
            result.value.find { it.id == activeServerId } ?: result.value.firstOrNull(),
        )
        is DomainResult.Failure -> result
    }

    override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = when (scenario) {
        FakeDataScenario.Normal -> {
            val serversById = orderedFakeServers().associateBy { it.id }
            DomainResult.Success(
                sidebarPinnedServerIds.mapNotNull { id ->
                    serversById[id]?.withPresentationState()?.copy(pinnedToSidebar = true)
                },
            )
        }
        FakeDataScenario.Empty -> DomainResult.Success(emptyList())
        FakeDataScenario.Error -> DomainResult.Failure(DomainError.ExternalFailure("Fake server load error"))
    }

    override suspend fun updateServerPinnedToSidebar(
        serverId: ServerId,
        pinned: Boolean,
    ): DomainResult<Unit> {
        if (fakeServers().none { it.id == serverId }) {
            return DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
        }
        if (pinned) {
            if (serverId !in sidebarPinnedServerIds) sidebarPinnedServerIds += serverId
        } else {
            sidebarPinnedServerIds.remove(serverId)
        }
        return DomainResult.Success(Unit)
    }

    override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> {
        if (serverIds.size != sidebarPinnedServerIds.size || serverIds.toSet() != sidebarPinnedServerIds.toSet()) {
            return DomainResult.Failure(DomainError.Validation("Sidebar order does not match pinned servers."))
        }
        sidebarPinnedServerIds.clear()
        sidebarPinnedServerIds.addAll(serverIds)
        return DomainResult.Success(Unit)
    }

    override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = when (val result = server(serverId)) {
        is DomainResult.Success -> {
            activeServerId = result.value.id
            DomainResult.Success(Unit)
        }
        is DomainResult.Failure -> result
    }

    override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
        val srv = fakeServers().find { it.id == serverId }?.withPresentationState()
            ?: return DomainResult.Failure(DomainError.NotFound("Server not found"))
        val user = AuthenticatedUser(
            server = srv,
            profile = UserProfile(userU1, "测试用户"),
            session = AuthSessionRef("fake-session-${serverId.value}"),
        )
        return DomainResult.Success(user)
    }

    override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = DomainResult.Success(Unit)

    override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> {
        val server = ServerProfile(
            id = ServerId("fake-${request.serverUrl.hashCode().toUInt().toString(16)}"),
            name = request.serverName?.trim()?.takeIf { it.isNotBlank() } ?: request.serverUrl,
            baseUrl = request.serverUrl,
            type = ServerType.Emby,
            alternateLines = request.alternateLines.map { line ->
                ServerConnectionLine(
                    name = line.name.trim(),
                    baseUrl = line.baseUrl.trim(),
                )
            },
        )
        return DomainResult.Success(
            AuthenticatedUser(
                server = server,
                profile = UserProfile(userU1, request.username.ifBlank { "测试用户" }),
                session = AuthSessionRef("fake-session-${server.id.value}"),
            ),
        )
    }

    override suspend fun logout(serverId: ServerId): DomainResult<Unit> = DomainResult.Success(Unit)

    override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> {
        sidebarPinnedServerIds.remove(serverId)
        return DomainResult.Success(Unit)
    }

    override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> {
        val availableIds = fakeServers().map { it.id }
        if (serverIds.size != availableIds.size || serverIds.toSet() != availableIds.toSet()) {
            return DomainResult.Failure(DomainError.Validation("Server order does not match saved servers."))
        }
        serverOrder.clear()
        serverOrder.addAll(serverIds)
        return DomainResult.Success(Unit)
    }

    override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> {
        if (fakeServers().none { it.id == serverId }) {
            return DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
        }
        if (icon == null) customIcons.remove(serverId) else customIcons[serverId] = icon
        return DomainResult.Success(Unit)
    }

    override suspend fun updateServerCustomTags(
        serverId: ServerId,
        tags: List<String>,
    ): DomainResult<Unit> {
        if (fakeServers().none { it.id == serverId }) {
            return DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
        }
        customTagsByServerId[serverId] = tags
        return DomainResult.Success(Unit)
    }

    private fun orderedFakeServers(): List<ServerProfile> {
        val serversById = fakeServers().associateBy { it.id }
        return serverOrder.mapNotNull { id -> serversById[id] }
    }

    override suspend fun updateServerParticipatesInAggregation(
        serverId: ServerId,
        participates: Boolean,
    ): DomainResult<Unit> {
        if (fakeServers().none { it.id == serverId }) {
            return DomainResult.Failure(DomainError.NotFound("Server not found: ${serverId.value}"))
        }
        aggregationFlags[serverId] = participates
        return DomainResult.Success(Unit)
    }

    private fun ServerProfile.withPresentationState(): ServerProfile = copy(
        customIcon = customIcons[id],
        customTags = customTagsByServerId[id].orEmpty(),
        loggedIn = true,
        pinnedToSidebar = id in sidebarPinnedServerIds,
        participatesInAggregation = aggregationFlags[id] ?: participatesInAggregation,
    )
}

class FakeIconPackRepository : me.paxton.yanamix.domain.repository.IconPackRepository {
    private val packs = mutableListOf(
        IconPack(
            id = IconPackId("fake-pack-1"),
            sourceUrl = "https://example.test/icon-pack.json",
            name = "示例图标包",
            description = "Fake icon pack for preview.",
            icons = listOf(
                IconPackIcon(
                    packId = IconPackId("fake-pack-1"),
                    name = "emby",
                    remoteUrl = "https://example.test/emby.png",
                    localFilePath = "https://example.test/emby.png",
                ),
                IconPackIcon(
                    packId = IconPackId("fake-pack-1"),
                    name = "jellyfin",
                    remoteUrl = "https://example.test/jellyfin.png",
                    localFilePath = "https://example.test/jellyfin.png",
                ),
            ),
        ),
    )

    override suspend fun iconPacks(): DomainResult<List<IconPack>> = DomainResult.Success(packs.toList())

    override suspend fun importOrUpdate(sourceUrl: String): DomainResult<IconPack> = DomainResult.Success(packs.first())

    override suspend fun update(packId: IconPackId): DomainResult<IconPack> =
        packs.find { it.id == packId }?.let { DomainResult.Success(it) }
            ?: DomainResult.Failure(DomainError.NotFound("Icon pack not found: ${packId.value}"))

    override suspend fun updateAll(): DomainResult<List<IconPack>> = DomainResult.Success(packs.toList())

    override suspend fun reorder(orderedIds: List<IconPackId>): DomainResult<List<IconPack>> {
        val byId = packs.associateBy { it.id }
        val reordered = orderedIds.mapNotNull { byId[it] }
        val remaining = packs.filter { it.id !in orderedIds.toSet() }
        val next = reordered + remaining
        packs.clear()
        packs.addAll(next)
        return DomainResult.Success(packs.toList())
    }

    override suspend fun cacheIcons(packId: IconPackId, iconUrls: List<String>): DomainResult<IconPack> =
        packs.find { it.id == packId }?.let { DomainResult.Success(it) }
            ?: DomainResult.Failure(DomainError.NotFound("Icon pack not found: ${packId.value}"))

    override suspend fun deletePreview(packId: IconPackId): DomainResult<IconPackDeletePreview> =
        packs.find { it.id == packId }?.let { pack ->
            DomainResult.Success(IconPackDeletePreview(pack, affectedServers = 0))
        } ?: DomainResult.Failure(DomainError.NotFound("Icon pack not found: ${packId.value}"))

    override suspend fun delete(packId: IconPackId, clearServerIcons: Boolean): DomainResult<Unit> = DomainResult.Success(Unit)

    override suspend fun setServerIcon(serverId: ServerId, icon: IconPackIcon): DomainResult<Unit> = DomainResult.Success(Unit)
}

class FakeMediaRepository(
    var scenario: FakeDataScenario = FakeDataScenario.Normal,
) : MediaRepository, CachedMediaSummarySource {

    /**
     * fake 环境背后没有 SQL 缓存，故条目级摘要读永远「本地没有」（ADR-0053）。
     * 这不是降级兜底——它是真实答复，详情页据此照旧走自己的加载态。
     */
    override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> =
        DomainResult.Failure(DomainError.NotFound("Fake repository has no local item cache"))

    /** 同 [cachedSummary]：fake 背后没有 SQL 缓存，详情缓存读也永远「本地没有」（ADR-0056）。 */
    override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> =
        DomainResult.Failure(DomainError.NotFound("Fake repository has no local detail cache"))

    /** 同上：人物详情缓存读在 fake 环境也永远「本地没有」（ADR-0059）。 */
    override suspend fun cachedPersonDetail(ref: PersonRef): DomainResult<PersonDetail> =
        DomainResult.Failure(DomainError.NotFound("Fake repository has no local person cache"))

    override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
        when (scenario) {
            FakeDataScenario.Normal -> DomainResult.Success(fakeLibraries(query.serverId))
            FakeDataScenario.Empty -> DomainResult.Success(emptyList())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake library load error")
            )
        }

    override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> =
        observeFakeServerResult { libraries(query) }

    // P7.1b（ADR-0070 §6 判据 1）：接口的 suspend watchHistory 已删除；本实现只服务
    // observeWatchHistory 的 observeFakeServerResult { watchHistory(query) }，随之下沉为 private。
    private suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> =
        when (scenario) {
            FakeDataScenario.Normal -> DomainResult.Success(
                fakeWatchHistoryItems(query.serverId).filter { item ->
                    query.mediaTypes.isEmpty() || item.type in query.mediaTypes
                },
            )
            FakeDataScenario.Empty -> DomainResult.Success(emptyList())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake watch history error")
            )
        }

    override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        observeFakeServerResult { watchHistory(query) }

    // P7.1（ADR-0070 §6 判据 1）：接口的 suspend browse 已删除；本实现只服务
    // observeBrowse（observeFakeServerResult 单发射），随之下沉为 private。
    private suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> =
        when (scenario) {
            FakeDataScenario.Normal -> DomainResult.Success(
                fakeMediaItems(query.serverId, query.libraryId).filter { item ->
                    query.mediaTypes.isEmpty() || item.type in query.mediaTypes
                },
            )
            FakeDataScenario.Empty -> DomainResult.Success(emptyList())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake browse error")
            )
        }

    override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        observeFakeServerResult { browse(query) }

    override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
        when (scenario) {
            FakeDataScenario.Normal -> DomainResult.Success(fakeGenres(query.serverId, query.libraryId))
            FakeDataScenario.Empty -> DomainResult.Success(emptyList())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake genres error")
            )
        }

    override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
        when (scenario) {
            FakeDataScenario.Normal -> DomainResult.Success(
                fakeSearchItems(query.serverId, query.keyword).filter { item ->
                    query.mediaTypes.isEmpty() || item.type in query.mediaTypes
                }
            )
            FakeDataScenario.Empty -> DomainResult.Success(emptyList())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake search error")
            )
        }

    override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
        when (scenario) {
            FakeDataScenario.Normal -> {
                val mediaResults = if (query.mediaTypes.isEmpty()) {
                    emptyList()
                } else {
                    fakeSearchItems(query.serverId, query.keyword)
                        .filter { item -> item.type in query.mediaTypes }
                        .map { SearchResult.Media(it) }
                }
                val personResults = if (query.includePeople) {
                    fakeSearchPeople(query.serverId, query.keyword).map { SearchResult.Person(it) }
                } else {
                    emptyList()
                }
                DomainResult.Success(mediaResults + personResults)
            }
            FakeDataScenario.Empty -> DomainResult.Success(emptyList())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake search error")
            )
        }

    override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
        when (scenario) {
            FakeDataScenario.Normal -> DomainResult.Success(
                fakeSearchSuggestions(query.serverId).map { SearchSuggestion(text = it) },
            )
            FakeDataScenario.Empty -> DomainResult.Success(emptyList())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake search suggestions error")
            )
        }

    // P7.1b：Fake 从未覆写 suspend favorites（原 observeFavorites 调的是接口默认体，
    // 返回 Unsupported Resource）。删默认体后显式给出同款 Unsupported，行为不变——
    // 不趁机给 Fake 造收藏数据。
    override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> =
        flowOf(
            Resource(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = DomainError.Unsupported("Favorites listing is not supported by this repository."),
            ),
        )

    override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
        when (scenario) {
            FakeDataScenario.Normal -> {
                val items = fakeMediaItems(query.serverId, libraryId = null)
                DomainResult.Success(
                    SearchFilterOptions(
                        mediaTypes = items.map { it.type }.distinct(),
                        tags = items.flatMap { it.tags }.filter { it.isNotBlank() }.distinct().sorted(),
                        years = items.mapNotNull { it.productionYear }.distinct().sortedDescending(),
                        officialRatings = items.mapNotNull { it.contentRating?.takeIf { rating -> rating.isNotBlank() } }
                            .distinct()
                            .sorted(),
                    ),
                )
            }
            FakeDataScenario.Empty -> DomainResult.Success(SearchFilterOptions())
            FakeDataScenario.Error -> DomainResult.Failure(
                DomainError.ExternalFailure("Fake search filter options error")
            )
        }

    override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> {
        if (scenario == FakeDataScenario.Error) {
            return DomainResult.Failure(DomainError.ExternalFailure("Fake detail error"))
        }
        val detail = fakeMediaDetail(ref)
        return if (detail != null) DomainResult.Success(detail)
        else DomainResult.Failure(DomainError.NotFound("Media not found: ${ref.mediaId.value}"))
    }

    override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> =
        observeFakeServerResult { details(ref) }

    override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> {
        if (scenario == FakeDataScenario.Error) {
            return DomainResult.Failure(DomainError.ExternalFailure("Fake person detail error"))
        }
        val detail = fakePersonDetail(ref)
        return if (detail != null) DomainResult.Success(detail)
        else DomainResult.Failure(DomainError.NotFound("Person not found: ${ref.personId.value}"))
    }

    override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> =
        observeFakeServerResult { personDetails(ref) }

    override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
        DomainResult.Success(Unit)

    private fun <T> observeFakeServerResult(load: suspend () -> DomainResult<T>): Flow<Resource<T>> = flow {
        emit(
            when (val result = load()) {
                is DomainResult.Success -> Resource(
                    value = result.value,
                    origin = Resource.Origin.Server,
                    lastLoadedAt = Clock.System.now(),
                    isRevalidating = false,
                    lastFailure = null,
                )
                is DomainResult.Failure -> Resource(
                    value = null,
                    origin = Resource.Origin.None,
                    lastLoadedAt = null,
                    isRevalidating = false,
                    lastFailure = result.error,
                )
            },
        )
    }
}

class FakePlaybackHistoryRepository(
    var scenario: FakeDataScenario = FakeDataScenario.Normal,
) : PlaybackHistoryRepository {
    private val storage = mutableMapOf<MediaId, PlaybackHistory>()

    fun upsert(entry: PlaybackHistory) {
        storage[entry.mediaId] = entry
    }

    override suspend fun history(
        serverId: ServerId,
        userId: UserId,
    ): DomainResult<List<PlaybackHistory>> = when (scenario) {
        FakeDataScenario.Normal -> DomainResult.Success(
            storage.values.filter { it.serverId == serverId && it.userId == userId }
        )
        FakeDataScenario.Empty -> DomainResult.Success(emptyList())
        FakeDataScenario.Error -> DomainResult.Failure(
            DomainError.ExternalFailure("Fake history error")
        )
    }

    override suspend fun watchedState(
        serverId: ServerId,
        userId: UserId,
        mediaId: MediaId,
    ): DomainResult<WatchedState?> = when (scenario) {
        FakeDataScenario.Normal -> {
            val entry = storage[mediaId]
            val state = if (entry != null) {
                WatchedState(serverId, userId, mediaId, entry.status, entry.position)
            } else {
                WatchedState(serverId, userId, mediaId, WatchStatus.Unwatched)
            }
            DomainResult.Success(state)
        }
        FakeDataScenario.Empty -> DomainResult.Success(null)
        FakeDataScenario.Error -> DomainResult.Failure(
            DomainError.ExternalFailure("Fake watched-state error")
        )
    }
}

class FakeTrackSelectionRepository : TrackSelectionRepository {
    private val storage = mutableMapOf<MediaRef, UserTrackSelection>()
    private val writes = MutableSharedFlow<MediaRef>(extraBufferCapacity = 64)

    override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> =
        DomainResult.Success(storage[ref])

    override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> {
        storage[ref] = selection
        writes.tryEmit(ref)
        return DomainResult.Success(Unit)
    }

    override suspend fun update(
        ref: MediaRef,
        transform: (UserTrackSelection?) -> UserTrackSelection,
    ): DomainResult<Unit> {
        storage[ref] = transform(storage[ref])
        writes.tryEmit(ref)
        return DomainResult.Success(Unit)
    }

    override fun observe(ref: MediaRef): Flow<UserTrackSelection?> =
        merge(
            flow { emit(storage[ref]) },
            writes.filter { it == ref }.map { storage[ref] },
        )
}

class FakeLibraryCategoryPreferenceRepository : LibraryCategoryPreferenceRepository {
    private val storage = mutableMapOf<ServerId, LibraryCategoryPreference>()

    override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
        DomainResult.Success(storage[serverId] ?: LibraryCategoryPreference.Empty)

    override suspend fun set(
        serverId: ServerId,
        preference: LibraryCategoryPreference,
    ): DomainResult<Unit> {
        storage[serverId] = preference
        return DomainResult.Success(Unit)
    }
}
