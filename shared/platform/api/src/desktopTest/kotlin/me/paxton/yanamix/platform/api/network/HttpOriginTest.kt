package me.paxton.yanamix.platform.api.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpOriginTest {
    @Test
    fun normalizesCasingAndOmitsDefaultPorts() {
        val explicitHttps = assertNotNull(HttpOrigin.from("HTTPS", "Emby.Example.Test", 443, 443))
        val implicitHttps = assertNotNull(HttpOrigin.from("https", "emby.example.test", 443, 443))
        assertEquals("https://emby.example.test", explicitHttps.normalized)
        assertTrue(explicitHttps.isSameOrigin(implicitHttps))
        assertTrue(explicitHttps.isSameOriginOrHttpsUpgrade(implicitHttps))

        val explicitHttp = assertNotNull(HttpOrigin.from("HTTP", "EMBY.example.test", 80, 80))
        assertEquals("http://emby.example.test", explicitHttp.normalized)
        assertTrue(explicitHttp.isDefaultPort)
    }

    @Test
    fun preservesAndDistinguishesNonDefaultPorts() {
        val port8920 = assertNotNull(HttpOrigin.from("https", "emby.example.test", 8920, 443))
        val port9443 = assertNotNull(HttpOrigin.from("https", "emby.example.test", 9443, 443))
        assertEquals("https://emby.example.test:8920", port8920.normalized)
        assertFalse(port8920.isDefaultPort)
        assertFalse(port8920.isSameOrigin(port9443))
        assertFalse(port8920.isSameOriginOrHttpsUpgrade(port9443))
    }

    @Test
    fun allowsSameHostHttpToHttpsUpgradeOnlyOnDefaultOrMatchingPorts() {
        val httpDefault = assertNotNull(HttpOrigin.from("http", "emby.example.test", 80, 80))
        val httpsDefault = assertNotNull(HttpOrigin.from("https", "emby.example.test", 443, 443))
        assertTrue(httpDefault.isHttpsUpgradeTo(httpsDefault))
        assertTrue(httpDefault.isSameOriginOrHttpsUpgrade(httpsDefault))
        assertFalse(httpsDefault.isHttpsUpgradeTo(httpDefault))
        assertFalse(httpsDefault.isSameOriginOrHttpsUpgrade(httpDefault))

        val httpCustom = assertNotNull(HttpOrigin.from("http", "emby.example.test", 8096, 80))
        val httpsSamePort = assertNotNull(HttpOrigin.from("https", "emby.example.test", 8096, 443))
        val httpsDifferentPort = assertNotNull(HttpOrigin.from("https", "emby.example.test", 8920, 443))
        assertTrue(httpCustom.isSameOriginOrHttpsUpgrade(httpsSamePort))
        assertFalse(httpCustom.isSameOriginOrHttpsUpgrade(httpsDifferentPort))
        assertFalse(httpDefault.isSameOriginOrHttpsUpgrade(httpsDifferentPort))
    }

    @Test
    fun rejectsDifferentHostsLookalikesAndInvalidParts() {
        val origin = assertNotNull(HttpOrigin.from("http", "emby.example.test", 80, 80))
        val lookalike = assertNotNull(HttpOrigin.from("https", "emby.example.test.evil.tld", 443, 443))
        assertFalse(origin.isSameOriginOrHttpsUpgrade(lookalike))

        assertNull(HttpOrigin.from("", "emby.example.test", 443, 443))
        assertNull(HttpOrigin.from("https", "   ", 443, 443))
        assertNull(HttpOrigin.from("https", "emby.example.test", 0, 443))
    }
}
