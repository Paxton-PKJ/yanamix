package me.paxton.yanamix.videoplayer.ui.fullscreen.internal

import com.sun.jna.platform.win32.WinDef
import java.awt.Canvas
import javax.swing.JPanel

internal class FullscreenWindowHandles(
    val canvasHwnd: WinDef.HWND,
    val canvas: Canvas,
    val panel: JPanel,
    val overlayHwnd: WinDef.HWND,
    val overlayOriginalOwner: WinDef.HWND,
    val onSyncDisable: () -> Unit,
    val onSyncEnable: () -> Unit,
)
