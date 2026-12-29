package me.paxton.yanamix.datasource.emby

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import me.paxton.yanamix.datasource.emby.http.EmbyHeaders
import me.paxton.yanamix.datasource.emby.http.EmbyImageRequestPolicy
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import org.koin.dsl.koinApplication

class EmbyImageRequestPolicyTest {
    @Test
    fun moduleProvidesTheSameSettingsUsedByApiTransportWithoutConstructingIt() {
        var transportCreated = false
        val app = koinApplication {
            modules(embyDatasourceModule("test", createTransport = {
                transportCreated = true
                error("Resolving image settings must not construct the API transport")
            }))
        }
        try {
            val policy = app.koin.get<ImageRequestPolicy>()
            assertSame(EmbyImageRequestPolicy, policy)
            assertSame(policy, app.koin.get<ImageRequestPolicy>())
            assertEquals(15_000L, policy.connectTimeoutMillis)
            assertEquals(60_000L, policy.socketTimeoutMillis)
            assertEquals(EmbyHeaders.token, policy.accessTokenHeaderName)
            assertEquals(EmbyHeaders.accessTokenHeaders("current-token"), policy.authenticationHeaders("current-token"))
            assertEquals(mapOf("X-Emby-Token" to "current-token"), policy.authenticationHeaders("current-token"))
            assertEquals(false, transportCreated)
        } finally {
            app.close()
        }
    }
}
