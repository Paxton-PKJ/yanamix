package me.paxton.yanamix.platform.api.file

actual val canRevealDirectory: Boolean = false

actual fun revealDirectory(directory: FileRef): Boolean = false
