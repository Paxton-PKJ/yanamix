package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class EmbyDatasourceResolveLibraryIdTest {
    private val profile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0")
    private val serverId = ServerId("server-1")

    @Test
    fun resolveLibraryIdSendsUserIdAndPicksCollectionTypeNode() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith { url ->
            requestedUrl = url
            ancestorsResponse
        }

        val result = datasource.resolveLibraryId(session(), MediaRef(serverId, MediaId("series-1")))

        val success = assertIs<DatasourceResult.Success<LibraryId?>>(result)
        // 顶层库节点（带非空 CollectionType）的 id 被选中，而非季/根节点。
        assertEquals("library-tvshows", success.value?.value)
        assertTrue(requestedUrl.contains("/Items/series-1/Ancestors"))
        // 根因回归：必须带 UserId，Emby 才会在用户视图上下文解析祖先链并序列化 CollectionType。
        assertTrue(requestedUrl.contains("UserId=user-1"), "Ancestors 请求缺少 UserId: $requestedUrl")
    }

    @Test
    fun resolveLibraryIdReturnsNullWhenNoCollectionTypeNode() = runTest {
        val datasource = datasourceWith { ancestorsWithoutCollectionTypeResponse }

        val result = datasource.resolveLibraryId(session(), MediaRef(serverId, MediaId("series-1")))

        val success = assertIs<DatasourceResult.Success<LibraryId?>>(result)
        assertNull(success.value)
    }

    private fun datasourceWith(responseForUrl: (String) -> String): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler { request ->
                            respond(
                                content = responseForUrl(request.url.toString()),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                },
            )
        },
    )

    private fun session(accessToken: String? = "token-1"): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = accessToken,
    )

    private companion object {
        // 祖先链从直接父级到根：季 -> 剧集所属库（带 CollectionType）-> 根（无 CollectionType）。
        const val ancestorsResponse = """
            [
              { "Id": "season-1", "Name": "Season 1", "Type": "Season" },
              { "Id": "library-tvshows", "Name": "TV Shows", "Type": "CollectionFolder", "CollectionType": "tvshows" },
              { "Id": "root", "Name": "Media Folders", "Type": "Folder" }
            ]
        """

        const val ancestorsWithoutCollectionTypeResponse = """
            [
              { "Id": "season-1", "Name": "Season 1", "Type": "Season" },
              { "Id": "root", "Name": "Media Folders", "Type": "Folder" }
            ]
        """
    }
}
