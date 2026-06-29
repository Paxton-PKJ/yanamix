package me.paxton.yanamix.danmaku.api

data class DanmakuProviderCapabilities(
    val supportsHashMatch: Boolean = false,
    val requiresCredentials: Boolean = false,
    val supportsSend: Boolean = false,
    val tagSyntaxSet: Set<String> = emptySet(),
)
