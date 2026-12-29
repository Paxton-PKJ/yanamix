package me.paxton.yanamix.danmaku.ui

/**
 * Android 平台诊断属性读取：本实验**不**新增 Android 用户配置入口，恒返回 null，
 * 使 Android 端始终走默认 [DanmakuMotionMode.BOTH]（与本轮生产行为一致）。
 */
internal actual fun experimentDanmakuModeProperty(): String? = null
