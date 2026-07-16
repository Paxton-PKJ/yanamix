package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import me.paxton.yanamix.domain.id.ServerId

class ServerUsernameVisibilityCodecTest {
    @Test
    fun codecRoundTripsArbitraryServerIdCharactersInStableOrder() {
        val ids = setOf(
            ServerId("server|with:delimiters"),
            ServerId("普通服务器"),
            ServerId(""),
        )

        val encoded = encodeUsernameVisibleServerIds(ids)

        assertEquals(ids, decodeUsernameVisibleServerIds(encoded))
        assertEquals(encoded, encodeUsernameVisibleServerIds(ids.reversed().toSet()))
    }

    @Test
    fun missingSettingMeansNoServerHasOptedIn() {
        assertEquals(emptySet(), decodeUsernameVisibleServerIds(null))
        assertEquals(emptySet(), decodeUsernameVisibleServerIds("v1"))
    }

    @Test
    fun lastPlayedVisibilityUsesTheSameLosslessEncodingContract() {
        val ids = setOf(ServerId("server|one"), ServerId("服务器二"))

        assertEquals(ids, decodeLastPlayedVisibleServerIds(encodeLastPlayedVisibleServerIds(ids)))
        assertEquals(emptySet(), decodeLastPlayedVisibleServerIds(null))
        assertFailsWith<IllegalArgumentException> {
            decodeLastPlayedVisibleServerIds("v1|5:abc")
        }
    }

    @Test
    fun corruptedSettingsAreRejectedInsteadOfDecodedAsEmptyOrPartialData() {
        listOf(
            "",
            "v2",
            "v1|x:value",
            "v1|5:abc",
            "v1|1:a|1:a",
            "v1trailing",
        ).forEach { encoded ->
            assertFailsWith<IllegalArgumentException>(encoded) {
                decodeUsernameVisibleServerIds(encoded)
            }
        }
    }
}
