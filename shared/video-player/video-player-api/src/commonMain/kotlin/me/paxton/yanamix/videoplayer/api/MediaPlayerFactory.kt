package me.paxton.yanamix.videoplayer.api

interface MediaPlayerFactory {
    val capabilities: PlayerCapabilities

    suspend fun createPlayer(): MediaPlayer
}
