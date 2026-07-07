package me.paxton.yanamix.danmaku.source.dandanplay

internal actual fun currentTimeSeconds(): Long {
    return System.currentTimeMillis() / 1000
}
