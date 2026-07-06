package me.paxton.yanamix.videoplayer.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 24 小时制 HH:mm，跟随系统默认时区。Locale.getDefault() 仅影响数字字形，HH:mm 本身语言中立。
private val wallClockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

internal actual fun formatWallClockTime(): String = wallClockFormat.format(Date())
