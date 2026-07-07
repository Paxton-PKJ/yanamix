package me.paxton.yanamix.danmaku.source.dandanplay

internal expect fun platformSha256(input: ByteArray): ByteArray

internal expect fun currentTimeSeconds(): Long
