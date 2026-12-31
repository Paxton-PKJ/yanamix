package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns

internal actual suspend fun resolveIconPackHostAddresses(host: String): List<ByteArray> =
    withContext(Dispatchers.IO) {
        try {
            InetAddress.getAllByName(host).map { it.address }
        } catch (_: UnknownHostException) {
            emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

internal actual fun createDefaultIconPackHttpClient(): HttpClient = HttpClient(OkHttp) {
    followRedirects = false
    install(HttpTimeout) {
        connectTimeoutMillis = ICON_PACK_CONNECT_TIMEOUT_MS
        socketTimeoutMillis = ICON_PACK_SOCKET_TIMEOUT_MS
        requestTimeoutMillis = ICON_PACK_REQUEST_TIMEOUT_MS
    }
    engine {
        config {
            followRedirects(false)
            followSslRedirects(false)
            // Enforce public-only IP resolution at connect time to prevent DNS rebinding bypasses.
            dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val addresses = Dns.SYSTEM.lookup(hostname)
                        if (addresses.isEmpty() || addresses.any { !isPublicIpAddress(it.address) }) {
                            throw UnknownHostException("Blocked non-public address")
                        }
                        return addresses
                    }
                },
            )
        }
    }
}
