package me.paxton.yanamix.datasource.emby.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.id.UserId

class EmbyHeadersTest {
    private val clientProfile = EmbyClientProfile(
        client = "Yanamix",
        device = "Desktop",
        deviceId = "device-1",
        version = "0.1.0",
    )

    @Test
    fun anonymousHeadersContainClientIdentityOnly() = runTest {
        val headers = EmbyHeaders.build(clientProfile)

        assertEquals(1, headers.size)
        assertEquals(
            "Emby Client=\"Yanamix\", Device=\"Desktop\", DeviceId=\"device-1\", Version=\"0.1.0\"",
            headers[EmbyHeaders.authorization],
        )
        assertFalse(headers.containsKey(EmbyHeaders.token))
    }

    @Test
    fun authenticatedHeadersUseOfficialTokenHeader() = runTest {
        val headers = EmbyHeaders.build(
            clientProfile = clientProfile,
            authContext = EmbyAuthContext(
                userId = UserId("user-1"),
                accessToken = "secret-token",
            ),
        )

        assertEquals("secret-token", headers[EmbyHeaders.token])
        assertTrue(headers[EmbyHeaders.authorization].orEmpty().contains("UserId=\"user-1\""))
        assertFalse(headers[EmbyHeaders.authorization].orEmpty().contains("secret-token"))
    }
}