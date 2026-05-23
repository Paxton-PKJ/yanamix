package me.paxton.yanamix.platform.api.file

data class AppDirectories(
    val cache: FileRef,
    val settings: FileRef,
    val downloads: FileRef,
)
