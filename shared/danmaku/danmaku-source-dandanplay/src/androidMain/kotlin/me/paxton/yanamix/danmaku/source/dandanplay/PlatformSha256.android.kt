package me.paxton.yanamix.danmaku.source.dandanplay

import java.security.MessageDigest

internal actual fun platformSha256(input: ByteArray): ByteArray {
    return MessageDigest.getInstance("SHA-256").digest(input)
}
