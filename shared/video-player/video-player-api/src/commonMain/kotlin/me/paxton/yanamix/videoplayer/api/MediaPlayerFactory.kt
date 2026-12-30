package me.paxton.yanamix.videoplayer.api

interface MediaPlayerFactory {
    val capabilities: PlayerCapabilities

    suspend fun resolveCapabilities(): PlayerCapabilities = capabilities

    suspend fun createPlayer(): MediaPlayer
}
