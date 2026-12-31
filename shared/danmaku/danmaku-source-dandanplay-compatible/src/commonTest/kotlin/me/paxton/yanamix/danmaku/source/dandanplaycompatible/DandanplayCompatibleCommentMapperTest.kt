package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class DandanplayCompatibleCommentMapperTest {

    @Test
    fun toDanmakuListMatchesSingleCommentMappingAndPreservesOpaqueIdentity() {
        val address = "https://private-user:secret@danmu.internal.test/private-token"
        val comments = listOf(
            DandanplayCompatibleComment(cid = 1, p = "1.25,1,16777215", m = "plain rolling comment"),
            DandanplayCompatibleComment(cid = 2, p = "2.5,4,16711680", m = "bottom [smile] comment"),
            DandanplayCompatibleComment(cid = 3, p = "3.0,5,65280", m = "[a][b] []text [x[y]]"),
            DandanplayCompatibleComment(cid = 4, p = "invalid", m = "skipped"),
            DandanplayCompatibleComment(cid = 5, p = "4.0,99,notanint", m = "   "),
        )

        val expected = comments.mapNotNull { DandanplayCompatibleCommentMapper.toDanmaku(it, address) }
        val actual = DandanplayCompatibleCommentMapper.toDanmakuList(comments, address)

        assertEquals(expected, actual)
        assertEquals(4, actual.size)

        val expectedPrefix = "dandanplay-compatible-${sourceIdentity(address)}-"
        for (item in actual) {
            assertEquals(DandanplayCompatibleProvider.PROVIDER_ID, item.providerId)
            assertFalse(item.id.contains("private-user"))
            assertFalse(item.id.contains("secret"))
            assertFalse(item.id.contains("private-token"))
            assertFalse(item.id.contains("danmu.internal.test"))
            assertEquals(true, item.id.startsWith(expectedPrefix))
        }
    }

    @Test
    fun toDanmakuListHashesSourceAddressOncePerBatch() {
        val address = "https://danmu.example.test/api"
        val comments = List(100) { index ->
            DandanplayCompatibleComment(
                cid = index.toLong() + 1,
                p = "${index * 0.5},1,16777215",
                m = if (index % 10 == 0) "tagged [laugh] #$index" else "plain comment #$index",
            )
        }

        var hashInvocations = 0
        val mapped = DandanplayCompatibleCommentMapper.toDanmakuList(
            comments = comments,
            sourceAddress = address,
            sourceIdentityProvider = { input ->
                hashInvocations += 1
                assertEquals(address, input)
                sourceIdentity(input)
            },
        )

        assertEquals(1, hashInvocations)
        assertEquals(comments.size, mapped.size)
        assertEquals(
            comments.mapNotNull { DandanplayCompatibleCommentMapper.toDanmaku(it, address) },
            mapped,
        )
    }

    @Test
    fun toDanmakuListDoesNotHashForEmptyBatch() {
        var hashInvocations = 0
        val mapped = DandanplayCompatibleCommentMapper.toDanmakuList(
            comments = emptyList(),
            sourceAddress = "https://danmu.example.test/api",
            sourceIdentityProvider = {
                hashInvocations += 1
                sourceIdentity(it)
            },
        )

        assertEquals(0, hashInvocations)
        assertEquals(emptyList(), mapped)
    }

    @Test
    fun providerFetchMapsBatchIdenticallyToSingleCommentMapping() = runTest {
        val address = "https://user:pass@danmu.batch.test/secret"
        val headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        val payload = """
            {
              "comments": [
                {"cid": 10, "p": "1.5,1,16777215", "m": "hello world"},
                {"cid": 11, "p": "2.0,5,16711680", "m": "hi [smile] there"},
                {"cid": 12, "p": "bad", "m": "ignored"},
                {"cid": 13, "p": "3.0,4,255", "m": "[a[b]]"}
              ]
            }
        """.trimIndent()

        val http = HttpClient(MockEngine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            engine { addHandler { respond(payload, HttpStatusCode.OK, headers) } }
        }
        try {
            val provider = DandanplayCompatibleProvider(DandanplayCompatibleClient(httpClient = http))
            val result = provider.fetch("$address|42")
            val success = assertIs<DanmakuProviderResult.Success<List<Danmaku>>>(result)

            val expectedComments = listOf(
                DandanplayCompatibleComment(cid = 10, p = "1.5,1,16777215", m = "hello world"),
                DandanplayCompatibleComment(cid = 11, p = "2.0,5,16711680", m = "hi [smile] there"),
                DandanplayCompatibleComment(cid = 12, p = "bad", m = "ignored"),
                DandanplayCompatibleComment(cid = 13, p = "3.0,4,255", m = "[a[b]]"),
            )
            val expected = expectedComments.mapNotNull {
                DandanplayCompatibleCommentMapper.toDanmaku(it, address)
            }
            assertEquals(expected, success.data)
        } finally {
            http.close()
        }
    }
}
