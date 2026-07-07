package me.paxton.yanamix.platform.api.file

data class AppDirectories(
    val cache: FileRef,
    val settings: FileRef,
    val downloads: FileRef,
    // 弹幕导入字体文件存放目录（app 私有，ADR-0035）。由 DanmakuFontStore 读写，DanmakuFontResolver 按路径加载。
    val fonts: FileRef,
)
