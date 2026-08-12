package me.paxton.yanamix.videoplayer.api

/**
 * 播放缓存设置的读取入口。
 *
 * 为什么是接口而不是直接传值：缓存容量在播放器实例创建时写入 mpv，必须在**每次创建前**读一次
 * 当前设置——装配时取一次会让用户改了设置也永远停留在启动时的值。而后端模块不能依赖 data 层
 * （backend-mpv 还带 JNI 原生构建），因此由装配层实现本接口并注册，后端只依赖这个 api 层契约。
 *
 * 实现返回 null＝不下发配置，后端沿用 mpv/上游默认值。
 */
fun interface PlayerCacheSettingsProvider {
    suspend fun current(): PlayerCacheSettings?
}
