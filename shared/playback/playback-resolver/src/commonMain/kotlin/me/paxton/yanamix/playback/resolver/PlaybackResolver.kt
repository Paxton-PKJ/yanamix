package me.paxton.yanamix.playback.resolver

import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerMedia

data class PlaybackPreference(
    val preferredSourceId: String? = null,
    val preferredAudioLanguage: String? = null,
    val preferredSubtitleLanguage: String? = null,
)

interface PlaybackResolver {
    fun resolve(
        playback: DatasourcePlayback,
        preference: PlaybackPreference = PlaybackPreference(),
        capabilities: PlayerCapabilities,
        userSelection: UserTrackSelection? = null,
    ): DomainResult<PlayerMedia>
}
