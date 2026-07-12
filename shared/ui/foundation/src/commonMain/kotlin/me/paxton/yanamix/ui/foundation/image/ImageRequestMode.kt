package me.paxton.yanamix.ui.foundation.image

/** Controls which cache/network sources an image request may use. */
enum class ImageRequestMode {
    /** Normal visible or preload request using memory, disk, and network. */
    Standard,

    /**
     * Recommendation startup probe that may read memory/disk but must not start network work.
     * A miss is a scheduling result, not an image failure, so it does not update retry state.
     */
    CacheOnlyProbe,
}
