package me.paxton.yanamix.appshell

/**
 * 应用版本号（gradle/libs.versions.toml 的 `yanamix-app`，经构建期生成的 [YanamixAppVersion]）。
 * 供入口装配数据源时作为客户端版本上报（Emby `X-Emby-Authorization` 的 Version），不再各处写死。
 */
val yanamixAppVersion: String get() = YanamixAppVersion
