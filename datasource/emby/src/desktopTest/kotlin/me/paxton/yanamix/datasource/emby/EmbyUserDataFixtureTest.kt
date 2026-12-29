package me.paxton.yanamix.datasource.emby

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.http.embyJson

class EmbyUserDataFixtureTest {
    // Fixture ServerId values use a fixed placeholder; this does not affect the UserData field-presence evidence.
    @Test
    fun realEmbyUserDataResponsesDeserializeAndExposeFavoriteKey() {
        assertFavoriteValue("emby-user-item-unfavorited.json", expected = false)
        assertFavoriteValue("emby-user-item-favorited.json", expected = true)

        val browse = load("emby-items-browse-with-userdata.json")
        val decoded = embyJson.decodeFromString<EmbyQueryResultDto<EmbyBaseItemDto>>(browse)
        assertEquals(20, decoded.items.size)
        assertEquals(30, decoded.totalRecordCount)
        decoded.items.forEachIndexed { index, _ ->
            val userData = browseItem(browse, index)["UserData"]?.jsonObject
            assertNotNull(userData, "Browse item $index must include UserData")
            assertTrue("IsFavorite" in userData, "Browse item $index must include UserData.IsFavorite")
            val favoriteValue = userData["IsFavorite"]?.jsonPrimitive?.content
            assertTrue(
                favoriteValue == "true" || favoriteValue == "false",
                "Browse item $index must contain a non-null boolean IsFavorite value",
            )
        }
    }

    private fun assertFavoriteValue(resource: String, expected: Boolean) {
        val raw = load(resource)
        embyJson.decodeFromString<EmbyQueryResultDto<EmbyBaseItemDto>>(raw)
        val userData = browseItem(raw, 0)["UserData"]?.jsonObject
        assertNotNull(userData, "$resource must include UserData")
        assertTrue("IsFavorite" in userData, "$resource must include UserData.IsFavorite")
        assertEquals(expected, userData["IsFavorite"]?.jsonPrimitive?.content?.toBoolean())
    }

    private fun load(resource: String): String =
        requireNotNull(javaClass.getResourceAsStream("/$resource")) {
            "Missing test resource: $resource"
        }.bufferedReader().use { it.readText() }

    private fun browseItem(raw: String, index: Int): JsonObject =
        embyJson.parseToJsonElement(raw).jsonObject["Items"]!!.jsonArray[index].jsonObject
}
