package me.paxton.yanamix.videoplayer.ui.fullscreen.internal

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import com.sun.jna.platform.win32.WinDef
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext
import java.awt.LayoutManager
import java.awt.Window
import javax.swing.JFrame

internal class FullscreenTransition(
    private val handles: FullscreenWindowHandles,
) {
    private var savedCanvasParent: WinDef.HWND? = null
    private var savedCanvasStyle: Long = 0
    private var savedCanvasRect: WinDef.RECT? = null
    private var savedOverlayRect: WinDef.RECT? = null
    private var savedPanelLayout: LayoutManager? = null
    private var subclassInstallation: FullscreenSubclassInstallation? = null

    fun enter(): Boolean {
        val user32 = User32Ext.INSTANCE

        // Step 1: save state
        // The canvas is heavyweight; its Win32 parent is the panel's native peer container.
        savedCanvasParent = user32.GetAncestor(handles.canvasHwnd, User32Ext.GA_PARENT)

        val canvasRect = WinDef.RECT()
        user32.GetWindowRect(handles.canvasHwnd, canvasRect)
        savedCanvasRect = canvasRect

        savedCanvasStyle = user32.GetWindowLongPtrA(handles.canvasHwnd, User32Ext.GWL_STYLE).toLong()

        val overlayRect = WinDef.RECT()
        user32.GetWindowRect(handles.overlayHwnd, overlayRect)
        savedOverlayRect = overlayRect

        savedPanelLayout = handles.panel.layout

        // Step 2: null layout so AWT doLayout() cannot reposition the canvas mid-transition.
        // Deliberately NOT setting canvas.ignoreRepaint=true: the canvas IS the fullscreen
        // window here, and while mpv is still loading (no VO/first frame yet) AWT's background
        // fill is the only thing that paints it. Suppressing repaint left it white during load.
        handles.panel.layout = null

        // Step 3: DPI context
        val oldDpiContext = user32.SetThreadDpiAwarenessContext(
            User32Ext.DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2
        )

        try {
            // Step 4: get monitor rect. Resolve before any structural change so the failure
            // path leaves the windows untouched (only the null layout needs restoring).
            val monitorRect = queryMonitorRect(handles.canvasHwnd) ?: run {
                handles.panel.layout = savedPanelLayout
                return false
            }

            val left = monitorRect.left
            val top = monitorRect.top
            val width = monitorRect.right - monitorRect.left
            val height = monitorRect.bottom - monitorRect.top

            // Step 5: install WndProc subclass and arm fullscreen guards. ourPositionChangeInProgress
            // is true for the whole structural phase so our own SetParent / SetWindowPos / setSize
            // pass through, while external AWT/DPI reposition attempts are intercepted.
            val installation = installFullscreenSubclass(
                canvasHwnd = handles.canvasHwnd,
                overlayHwnd = handles.overlayHwnd,
                onCanvasDestroyed = { handleCanvasDestroyed() },
                onOverlayDestroyed = { handleOverlayDestroyed() },
            )
            subclassInstallation = installation
            installation.canvasSubclass.isFullscreen = true
            installation.overlaySubclass.isFullscreen = true
            installation.canvasSubclass.ourPositionChangeInProgress = true
            installation.overlaySubclass.ourPositionChangeInProgress = true
            // Pin target so the canvas WndProc can rewrite any external reposition to the monitor rect.
            installation.canvasSubclass.monitorLeft = left
            installation.canvasSubclass.monitorTop = top
            installation.canvasSubclass.monitorWidth = width
            installation.canvasSubclass.monitorHeight = height

            // Step 6: stop overlay sync so Compose bounds updates cannot revert positions.
            handles.onSyncDisable()

            // Step 7: hide BOTH windows before any reparent/restyle/resize. Every structural
            // change below then happens off-screen, so Windows never composites the intermediate
            // geometry (embedded size at stale top-left coords). This is the core fix for the
            // visible "top-left then expand" transition for both the canvas and the overlay.
            user32.SetWindowPos(
                handles.canvasHwnd, null, 0, 0, 0, 0,
                User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE or
                    User32Ext.SWP_NOZORDER or User32Ext.SWP_HIDEWINDOW,
            )
            user32.SetWindowPos(
                handles.overlayHwnd, null, 0, 0, 0, 0,
                User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE or
                    User32Ext.SWP_NOZORDER or User32Ext.SWP_HIDEWINDOW,
            )

            // Step 8: change canvas style from WS_CHILD to WS_POPUP (still hidden)
            val newStyle = (savedCanvasStyle and User32Ext.WS_CHILD.toLong().inv()) or
                User32Ext.WS_POPUP.toLong()
            user32.SetWindowLongPtrA(
                handles.canvasHwnd,
                User32Ext.GWL_STYLE,
                LONG_PTR(newStyle),
            )

            // Step 9: reparent canvas to desktop (null parent = top-level), still hidden
            user32.SetParent(handles.canvasHwnd, null)

            // Step 10: set overlay owner to canvas for Z-order, still hidden
            user32.SetWindowLongPtrA(
                handles.overlayHwnd,
                User32Ext.GWL_HWNDPARENT,
                LONG_PTR(Pointer.nativeValue(handles.canvasHwnd.pointer)),
            )
            user32.SetWindowPos(
                handles.overlayHwnd,
                handles.canvasHwnd,
                0, 0, 0, 0,
                User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE or
                    User32Ext.SWP_NOACTIVATE or User32Ext.SWP_NOZORDER,
            )

            // Step 11: clear window regions (resize-border clip), still hidden
            user32.SetWindowRgn(handles.canvasHwnd, null, false)
            user32.SetWindowRgn(handles.overlayHwnd, null, false)

            // Step 12: size the overlay Compose scene to fullscreen BEFORE it is shown, so the
            // overlay never appears at the old embedded size. Must run while
            // ourPositionChangeInProgress=true so the overlay WndProc lets the size change through.
            forceOverlayComposeResize(handles.overlayHwnd, width, height)

            // Step 13: show the canvas at the monitor rect (video goes fullscreen immediately),
            // and position the overlay at the same rect but keep it HIDDEN. The overlay's Compose
            // content only switches to fillMaxSize when the async isFullscreen state recomposes; if
            // shown now it would flash embedded-size controls at the top-left for a frame. The
            // overlay reveals itself after its fullscreen content has laid out (LaunchedEffect +
            // withFrameNanos in DesktopPlayerOverlayWindow).
            val canvasResult = user32.SetWindowPos(
                handles.canvasHwnd,
                User32Ext.HWND_TOP,
                left, top, width, height,
                User32Ext.SWP_FRAMECHANGED or User32Ext.SWP_SHOWWINDOW,
            )

            user32.SetWindowPos(
                handles.overlayHwnd,
                handles.canvasHwnd,
                left, top, width, height,
                User32Ext.SWP_FRAMECHANGED or User32Ext.SWP_NOACTIVATE,
            )

            // Step 14: clear position-change-in-progress flag
            installation.canvasSubclass.ourPositionChangeInProgress = false
            installation.overlaySubclass.ourPositionChangeInProgress = false

            // Step 15: fit any already-created mpv VO child window to the fullscreen canvas (the
            // "enter fullscreen while playing" case where the child already exists at embedded size).
            installation.canvasSubclass.resizeMpvSurfaceToFullscreen(handles.canvasHwnd)

            // Step 16: set focus to overlay
            user32.SetFocus(handles.overlayHwnd)
            return canvasResult
        } finally {
            // Step 17: restore DPI context
            if (oldDpiContext != null) {
                user32.SetThreadDpiAwarenessContext(oldDpiContext)
            }
        }
    }

    fun exit(restoreSync: Boolean) {
        val user32 = User32Ext.INSTANCE
        val installation = subclassInstallation ?: return

        // Step 2: hide overlay
        user32.SetWindowPos(
            handles.overlayHwnd,
            null,
            0, 0, 0, 0,
            User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE or
                User32Ext.SWP_NOZORDER or User32Ext.SWP_HIDEWINDOW,
        )

        // Step 3: restore overlay owner
        user32.SetWindowLongPtrA(
            handles.overlayHwnd,
            User32Ext.GWL_HWNDPARENT,
            LONG_PTR(Pointer.nativeValue(handles.overlayOriginalOwner.pointer)),
        )

        // Step 4: clear fullscreen flag, set position-change-in-progress
        installation.canvasSubclass.isFullscreen = false
        installation.overlaySubclass.isFullscreen = false
        installation.canvasSubclass.ourPositionChangeInProgress = true

        // Step 5: DPI context
        val oldDpiContext = user32.SetThreadDpiAwarenessContext(
            User32Ext.DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2
        )

        try {
            // Step 6: restore original canvas style (WS_CHILD was set before fullscreen)
            user32.SetWindowLongPtrA(
                handles.canvasHwnd,
                User32Ext.GWL_STYLE,
                LONG_PTR(savedCanvasStyle),
            )

            // Step 7: reparent canvas back to original parent
            val originalParent = savedCanvasParent
            if (originalParent != null) {
                user32.SetParent(handles.canvasHwnd, originalParent)
            }

            // Step 8: restore positions
            val canvasRect = savedCanvasRect
            val overlayRect = savedOverlayRect

            if (canvasRect != null && overlayRect != null && originalParent != null) {
                // Convert canvas screen rect to parent-relative coords
                val canvasTopLeft = WinDef.POINT(canvasRect.left, canvasRect.top)
                user32.ScreenToClient(originalParent, canvasTopLeft)
                val canvasWidth = canvasRect.right - canvasRect.left
                val canvasHeight = canvasRect.bottom - canvasRect.top

                var hdwp = user32.BeginDeferWindowPos(2)
                if (hdwp != null) {
                    hdwp = user32.DeferWindowPos(
                        hdwp,
                        handles.canvasHwnd,
                        null,
                        canvasTopLeft.x, canvasTopLeft.y,
                        canvasWidth, canvasHeight,
                        User32Ext.SWP_FRAMECHANGED or User32Ext.SWP_NOZORDER,
                    )
                    if (hdwp != null) {
                        hdwp = user32.DeferWindowPos(
                            hdwp,
                            handles.overlayHwnd,
                            null,
                            overlayRect.left, overlayRect.top,
                            overlayRect.right - overlayRect.left,
                            overlayRect.bottom - overlayRect.top,
                            User32Ext.SWP_SHOWWINDOW or User32Ext.SWP_NOZORDER,
                        )
                    }
                    if (hdwp != null) {
                        user32.EndDeferWindowPos(hdwp)
                    }
                }
            }

            // Step 9: clear position-change-in-progress
            installation.canvasSubclass.ourPositionChangeInProgress = false

            // Restore Compose scene size to original overlay dimensions
            val overlayWidth = overlayRect?.let { it.right - it.left } ?: 0
            val overlayHeight = overlayRect?.let { it.bottom - it.top } ?: 0
            if (overlayWidth > 0 && overlayHeight > 0) {
                forceOverlayComposeResize(handles.overlayHwnd, overlayWidth, overlayHeight)
            }
        } finally {
            // Step 10: restore DPI context
            if (oldDpiContext != null) {
                user32.SetThreadDpiAwarenessContext(oldDpiContext)
            }
        }

        // Step 11: uninstall WndProc subclass
        installation.uninstall()
        subclassInstallation = null

        // Step 12: restore layout
        handles.panel.layout = savedPanelLayout

        // Step 13: revalidate panel
        handles.panel.revalidate()

        // Step 14: re-carve the Canvas resize-border region once the windowed geometry settles.
        // enter() cleared it via SetWindowRgn(canvasHwnd, null); panel.revalidate() above and Compose's
        // switch back to windowed bounds are queued on the EDT, so carving synchronously here would read
        // the still-fullscreen (or in-flight) geometry and get overwritten by the pending relayout. The
        // helper posts the carve via invokeLater so it runs after both, restoring edge-drag immediately.
        me.paxton.yanamix.videoplayer.ui.recarveMpvSurfaceResizeBorderAfterFullscreenExit(handles.canvas)

        // Step 15: restore sync
        if (restoreSync) {
            handles.onSyncEnable()
        }

        // Clear saved state
        savedCanvasParent = null
        savedCanvasRect = null
        savedOverlayRect = null
        savedPanelLayout = null
    }

    private fun handleCanvasDestroyed() {
        // Canvas HWND destroyed unexpectedly during fullscreen.
        // Restore overlay owner to prevent it from being destroyed by the system.
        val user32 = User32Ext.INSTANCE
        user32.SetWindowLongPtrA(
            handles.overlayHwnd,
            User32Ext.GWL_HWNDPARENT,
            LONG_PTR(Pointer.nativeValue(handles.overlayOriginalOwner.pointer)),
        )
        user32.ShowWindow(handles.overlayHwnd, User32Ext.SW_HIDE)
        subclassInstallation?.canvasSubclass?.isFullscreen = false
        subclassInstallation?.overlaySubclass?.isFullscreen = false
    }

    private fun handleOverlayDestroyed() {
        // Overlay destroyed unexpectedly during fullscreen.
        // Attempt simplified exit: reparent canvas back without touching overlay.
        val user32 = User32Ext.INSTANCE
        val installation = subclassInstallation ?: return
        installation.canvasSubclass.isFullscreen = false
        installation.canvasSubclass.ourPositionChangeInProgress = true

        user32.SetWindowLongPtrA(handles.canvasHwnd, User32Ext.GWL_STYLE, LONG_PTR(savedCanvasStyle))

        val originalParent = savedCanvasParent
        if (originalParent != null) {
            user32.SetParent(handles.canvasHwnd, originalParent)
        }

        installation.canvasSubclass.ourPositionChangeInProgress = false
        // Canvas subclass will be cleaned up when handles are unregistered
    }
}

private fun forceOverlayComposeResize(
    overlayHwnd: WinDef.HWND,
    width: Int,
    height: Int,
) {
    val tag = "[Yanamix fullscreen]"

    val overlayFrame = findOverlayFrame(overlayHwnd)
    if (overlayFrame == null) {
        System.err.println("$tag forceResize: overlay JFrame not found")
        return
    }

    // Sync JFrame's AWT internal size to match the Win32 HWND.
    // Without this, ComposeSceneMediator's ComponentListener will reset
    // the scene size back to the old (small) dimensions on the next frame.
    overlayFrame.setSize(width, height)

    val contentPane = overlayFrame.contentPane
    contentPane.setBounds(0, 0, width, height)

    try {
        val composePanel = overlayFrame.javaClass.findFieldRecursive("composePanel")
            ?.also { it.isAccessible = true }?.get(overlayFrame)
        if (composePanel == null) {
            System.err.println("$tag forceResize: composePanel not found")
            return
        }
        (composePanel as java.awt.Component).setBounds(0, 0, width, height)

        val composeContainer = composePanel.javaClass.findFieldRecursive("_composeContainer")
            ?.also { it.isAccessible = true }?.get(composePanel)
            ?: run {
                System.err.println("$tag forceResize: _composeContainer not found")
                return
            }
        val mediator = composeContainer.javaClass.findFieldRecursive("mediator")
            ?.also { it.isAccessible = true }?.get(composeContainer)
            ?: run {
                System.err.println("$tag forceResize: mediator not found")
                return
            }

        // Resize SkiaLayer component
        val contentComponent = mediator.javaClass.findFieldRecursive("contentComponent\$receiver")
            ?.also { it.isAccessible = true }?.get(mediator)
        (contentComponent as? java.awt.Component)?.setBounds(0, 0, width, height)

        // Walk to Direct3DRedrawer and call changeSize
        val clipComponents = contentComponent?.javaClass?.findFieldRecursive("clipComponents\$receiver")
            ?.also { it.isAccessible = true }?.get(contentComponent)
        val redrawerManager = clipComponents?.javaClass?.findFieldRecursive("redrawerManager")
            ?.also { it.isAccessible = true }?.get(clipComponents)
        val redrawer = redrawerManager?.javaClass?.findFieldRecursive("redrawer")
            ?.also { it.isAccessible = true }?.get(redrawerManager)

        if (redrawer == null) {
            System.err.println("$tag forceResize: redrawer not found")
            return
        }

        val changeSizeMethod = redrawer.javaClass.declaredMethods
            .firstOrNull { it.name == "changeSize" && it.parameterCount == 2 }
            ?.also { it.isAccessible = true }

        if (changeSizeMethod == null) {
            System.err.println("$tag forceResize: changeSize method not found on ${redrawer.javaClass.name}")
            return
        }

        val result = changeSizeMethod.invoke(redrawer, width, height)
        System.err.println("$tag forceResize: changeSize($width, $height) -> $result (false=resized existing swap chain)")

        // Now set the ComposeScene size so Compose knows to render in the full area.
        // The Kotlin value-class mangling hash (e.g. -fhxjrPA) is version-specific, and the
        // setter may be inherited from BaseComposeScene / ComposeScene interface rather than
        // declared on CanvasLayersComposeSceneImpl directly. Discover it dynamically: search
        // all public methods (including inherited) by prefix, then determine the parameter
        // type at runtime to pass the correct packed representation.
        val sceneDelegate = mediator.javaClass.findFieldRecursive("scene\$delegate")
            ?.also { it.isAccessible = true }?.get(mediator)
        val scene = (sceneDelegate as? Lazy<*>)?.value
        if (scene == null) {
            System.err.println("$tag forceResize: ComposeScene not found via scene\$delegate")
            return
        }

        val setSizeMethod = scene.javaClass.findSizeMethod("setSize", paramCount = 1)
        if (setSizeMethod == null) {
            val available = scene.javaClass.collectSizeMethods()
            System.err.println(
                "$tag forceResize: setSize method not found on ${scene.javaClass.name}. " +
                    "Available size methods: $available"
            )
            return
        }
        setSizeMethod.isAccessible = true

        val paramType = setSizeMethod.parameterTypes[0]
        val packedValue = (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)
        val arg: Any = if (paramType.isPrimitive) {
            packedValue
        } else {
            val ctor = paramType.getDeclaredConstructor(java.lang.Long.TYPE)
            ctor.isAccessible = true
            ctor.newInstance(packedValue)
        }

        setSizeMethod.invoke(scene, arg)
        System.err.println(
            "$tag forceResize: scene.${setSizeMethod.name}($width, $height) done " +
                "[param=${paramType.name}, packed=0x${packedValue.toString(16)}]"
        )
    } catch (e: Throwable) {
        System.err.println("$tag forceResize error: ${e.javaClass.name}: ${e.message}")
        e.printStackTrace(System.err)
    }
}

private fun findOverlayFrame(overlayHwnd: WinDef.HWND): JFrame? {
    val targetPointer = overlayHwnd.pointer
    return Window.getWindows()
        .filterIsInstance<JFrame>()
        .firstOrNull { frame ->
            try {
                val ptr = Native.getWindowPointer(frame)
                ptr == targetPointer
            } catch (_: Throwable) {
                false
            }
        }
}

private fun Class<*>.findFieldRecursive(name: String): java.lang.reflect.Field? {
    var cls: Class<*>? = this
    while (cls != null) {
        try {
            return cls.getDeclaredField(name)
        } catch (_: NoSuchFieldException) {
            cls = cls.superclass
        }
    }
    return null
}

/**
 * Find a ComposeScene size accessor by prefix (e.g. "setSize", "getSize").
 * Searches public methods (including inherited from superclass / interfaces) first,
 * then falls back to recursively scanning declared methods up the class hierarchy.
 * For "setSize", filters to methods whose single parameter is either primitive long
 * (the JVM-erased form of Kotlin value class IntSize) or a reference type whose
 * simple name contains "IntSize" (the boxed form).
 */
private fun Class<*>.findSizeMethod(
    prefix: String,
    paramCount: Int,
): java.lang.reflect.Method? {
    val fromPublic = methods.firstOrNull { m ->
        m.name.startsWith(prefix) && m.parameterCount == paramCount &&
            (paramCount == 0 || isIntSizeParam(m.parameterTypes[0]))
    }
    if (fromPublic != null) return fromPublic

    var cls: Class<*>? = this
    while (cls != null) {
        val found = cls.declaredMethods.firstOrNull { m ->
            m.name.startsWith(prefix) && m.parameterCount == paramCount &&
                (paramCount == 0 || isIntSizeParam(m.parameterTypes[0]))
        }
        if (found != null) return found
        cls = cls.superclass
    }
    return null
}

private fun isIntSizeParam(type: Class<*>): Boolean =
    type == java.lang.Long.TYPE || type.simpleName.contains("IntSize")

private fun Class<*>.collectSizeMethods(): List<String> {
    val seen = mutableSetOf<String>()
    val result = mutableListOf<String>()
    for (m in methods) {
        val sig = "${m.name}(${m.parameterTypes.joinToString { it.simpleName }}) on ${m.declaringClass.simpleName}"
        if ((m.name.startsWith("setSize") || m.name.startsWith("getSize")) && seen.add(sig)) {
            result.add(sig)
        }
    }
    return result
}
