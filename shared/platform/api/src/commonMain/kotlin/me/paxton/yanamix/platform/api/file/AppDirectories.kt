package me.paxton.yanamix.platform.api.file

data class AppDirectories(
    val cache: FileRef,
    val database: FileRef,
    val settings: FileRef,
    val downloads: FileRef,
    // 弹幕导入字体文件存放目录（app 私有，ADR-0035）。由 DanmakuFontStore 读写，DanmakuFontResolver 按路径加载。
    val fonts: FileRef,
    /**
     * 应用日志滚动文件目录（app 私有持久区）。由 `PersistentLogStorage` 读写。
     *
     * **不放在 [cache] 下**：Android 的 cacheDir 系统可随时回收，而本目录的全部价值就是「进程退出、
     * 甚至应用重装间隔之外仍然存在」——被回收掉等于这项能力不存在。这与 P3 把数据库从 cache 迁走
     * 是同一条理由。
     */
    val logs: FileRef,
)
