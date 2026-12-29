package me.paxton.yanamix.danmaku.ui

/**
 * 桌面平台诊断属性读取：读 JVM 系统属性 `yanamix.experiment.danmakuMode`，值由
 * `app/desktop/build.gradle.kts` 的 JavaExec 参数 provider 从同名 Gradle 属性透传
 * （`gradlew :app:desktop:run -Pyanamix.experiment.danmakuMode=baseline|clock|preflight|both`）。
 * 未设置返回 null（→ 默认 BOTH）。
 */
internal actual fun experimentDanmakuModeProperty(): String? =
    System.getProperty("yanamix.experiment.danmakuMode")
