package me.paxton.yanamix.data.playback

import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef

/**
 * Given a series [MediaRef], computes the episode the user should continue with (the PlaybackTarget,
 * see CONTEXT.md). Shared by the details page and the future "continue watching" entry point so the
 * resume-target rule has a single owner (see ADR-0023). Movies return their own ref.
 */
interface ResolvePlaybackTargetUseCase {
    suspend fun resolve(ref: MediaRef): DomainResult<MediaRef>
}
