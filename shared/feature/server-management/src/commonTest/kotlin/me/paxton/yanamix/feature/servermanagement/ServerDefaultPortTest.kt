package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServerDefaultPortTest {
    @Test
    fun schemeIsRecognizedThroughEveryIntermediateTypingState() {
        // 地址逐字符输入，从 "http" 到 "http://host" 的每一步都必须给出同一个默认端口，
        // 否则「默认 xx，可覆盖」提示会在 "https:/" 这类中间态消失再出现。
        listOf("http", "http:", "http:/", "http://", "http://nas.lan", "HTTP://NAS.LAN")
            .forEach { address ->
                assertEquals("80", defaultPortForAddress(address), "地址「$address」应给出默认端口 80")
            }
        listOf("https", "https:", "https:/", "https://", "https://nas.lan", "HTTPS://NAS.LAN")
            .forEach { address ->
                assertEquals("443", defaultPortForAddress(address), "地址「$address」应给出默认端口 443")
            }
    }

    @Test
    fun addressWithoutSchemeHasNoDefaultPort() {
        listOf("", "  ", "h", "ht", "htt", "nas.lan", "httpbin.org", "ftp://nas.lan")
            .forEach { address ->
                assertNull(defaultPortForAddress(address), "地址「$address」没有可识别协议，不应给默认端口")
            }
    }

    @Test
    fun typingSchemeFillsPortAndSwitchingToHttpsUpdatesIt() {
        assertEquals("80", defaultPortForAddressChange(currentPort = "", address = "http"))
        assertEquals("443", defaultPortForAddressChange(currentPort = "80", address = "https:/"))
        assertEquals("80", defaultPortForAddressChange(currentPort = "443", address = "http://nas.lan"))
    }

    @Test
    fun manuallyEnteredPortSurvivesAddressEditing() {
        assertEquals("8096", defaultPortForAddressChange(currentPort = "8096", address = "https://nas.lan"))
    }
}
