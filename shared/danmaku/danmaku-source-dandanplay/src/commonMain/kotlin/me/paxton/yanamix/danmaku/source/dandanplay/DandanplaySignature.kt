package me.paxton.yanamix.danmaku.source.dandanplay

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal object DandanplaySignature {

    @OptIn(ExperimentalEncodingApi::class)
    fun sign(appId: String, appSecret: String, timestamp: Long, path: String): String {
        val payload = "$appId$timestamp$path$appSecret"
        val hash = sha256(payload.encodeToByteArray())
        return Base64.encode(hash)
    }

    private fun sha256(input: ByteArray): ByteArray {
        return platformSha256(input)
    }
}
