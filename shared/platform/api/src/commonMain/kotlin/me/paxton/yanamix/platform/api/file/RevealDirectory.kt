package me.paxton.yanamix.platform.api.file

/** 在系统文件管理器中打开 [directory]；当前平台无此能力时返回 false，调用方据此隐藏入口。 */
expect fun revealDirectory(directory: FileRef): Boolean
expect val canRevealDirectory: Boolean
