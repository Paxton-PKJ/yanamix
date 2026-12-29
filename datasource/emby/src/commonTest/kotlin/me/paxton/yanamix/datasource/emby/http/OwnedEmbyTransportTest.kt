package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlinx.coroutines.Job

class OwnedEmbyTransportTest {
    @Test
    fun closingBeforeFirstRequestDoesNotCreateAClientAndRejectsLateCreation() {
        var creates = 0
        val owned = OwnedEmbyTransport { creates++; error("Must stay lazy") }
        owned.close()
        owned.close()
        assertEquals(0, creates)
        assertFailsWith<IllegalStateException> { owned.get() }
        assertEquals(0, creates)
    }

    @Test
    fun wrappersShareOneClientAndOwnerClosesIt() {
        var creates = 0
        val owned = OwnedEmbyTransport {
            creates++
            HttpClient(MockEngine { respond("{}") })
        }
        val client = owned.get()
        try {
            assertSame(client, owned.get())
            assertEquals(1, creates)
            owned.close()
            owned.close()
            assertFalse(client.coroutineContext[Job]!!.isActive)
            assertFailsWith<IllegalStateException> { owned.get() }
        } finally {
            owned.close()
        }
    }
}
