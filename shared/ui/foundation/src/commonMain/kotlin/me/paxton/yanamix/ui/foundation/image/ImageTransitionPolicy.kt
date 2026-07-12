package me.paxton.yanamix.ui.foundation.image

import coil3.decode.DataSource

enum class ImageTransitionPolicy {
    /** Preserve the existing Coil behavior: memory-cache hits are direct; other results may crossfade. */
    Standard,

    /** Animate any async success because the image was still pending when this visible consumer mounted. */
    PendingWhenVisible,

    /** Hidden preload work never needs a transition; completion only warms memory/disk for later visibility. */
    Preload,
}

internal fun shouldAnimateImageTransition(
    policy: ImageTransitionPolicy,
    dataSource: DataSource,
): Boolean = when (policy) {
    ImageTransitionPolicy.Standard -> dataSource != DataSource.MEMORY_CACHE
    ImageTransitionPolicy.PendingWhenVisible -> true
    ImageTransitionPolicy.Preload -> false
}
