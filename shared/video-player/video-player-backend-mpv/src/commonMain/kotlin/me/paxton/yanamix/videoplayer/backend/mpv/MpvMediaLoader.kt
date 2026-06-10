package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerMedia

internal class MpvMediaLoader(
    private val commands: MpvCommandAdapter,
) {
    suspend fun load(media: PlayerMedia): MpvEngineResult<Unit> = commands.load(media)
}
