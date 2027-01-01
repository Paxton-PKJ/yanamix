package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger

/**
 * Android 平台探针工厂：本诊断**不**新增 Android 用户入口，恒返回 `null`（探针在 Android 上始终关闭，
 * 不创建文件、不采样、无任何平台属性读取）。
 */
internal actual fun openDanmakuFrameTrace(
    modeName: String,
    logger: DanmakuDiagnosticLogger,
): DanmakuFrameTrace? = null
