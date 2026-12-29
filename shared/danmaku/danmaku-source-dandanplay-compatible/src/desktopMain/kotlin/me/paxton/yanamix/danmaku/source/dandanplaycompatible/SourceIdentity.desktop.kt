package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import java.security.MessageDigest

internal actual fun sourceIdentity(address: String): String =
    MessageDigest.getInstance("SHA-256").digest(address.encodeToByteArray()).joinToString("") {
        (it.toInt() and 0xff).toString(16).padStart(2, '0')
    }
