package me.paxton.yanamix.danmaku.ui.atlas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import java.awt.EventQueue
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger
import me.paxton.yanamix.danmaku.api.error
import me.paxton.yanamix.danmaku.ui.ComposeDanmakuTextRenderer
import me.paxton.yanamix.danmaku.ui.DanmakuTextRenderer
import me.paxton.yanamix.danmaku.ui.DanmakuTextRendererFrame
import me.paxton.yanamix.danmaku.ui.DanmakuInitialWidthInput
import me.paxton.yanamix.danmaku.ui.DanmakuInitialWidthPreparer
import me.paxton.yanamix.danmaku.ui.INITIAL_WIDTH_PREPARATION_PROPERTY
import me.paxton.yanamix.danmaku.ui.CONTINUOUS_WIDTH_PREPARATION_PROPERTY
import me.paxton.yanamix.danmaku.ui.COHORT_WIDTH_PREPARATION_PROPERTY
import me.paxton.yanamix.danmaku.ui.IndependentWidthMeasurer
import me.paxton.yanamix.danmaku.ui.resolveInitialWidthPreparation
import me.paxton.yanamix.danmaku.ui.resolveContinuousWidthPreparation
import me.paxton.yanamix.danmaku.ui.resolveCohortWidthPreparation

/** One Host generation owns one CPU worker and only its currently drawn layouts. */
internal class DesktopAtlasTextRenderer(
    private val redrawOnReady: () -> Boolean = { true },
    private val initializeCapture: () -> Unit = ::initializeParagraphCapture,
    private val measureInitialWidth: (DanmakuInitialWidthInput) -> Float = IndependentWidthMeasurer()::measure,
    override val initialWidthPreparationEnabled: Boolean = resolveInitialWidthPreparation(System.getProperty(INITIAL_WIDTH_PREPARATION_PROPERTY)),
    override val continuousWidthPreparationEnabled: Boolean = resolveContinuousWidthPreparation(System.getProperty(CONTINUOUS_WIDTH_PREPARATION_PROPERTY)),
    override val cohortWidthPreparationEnabled: Boolean = resolveCohortWidthPreparation(System.getProperty(COHORT_WIDTH_PREPARATION_PROPERTY)),
    private val logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
    private val beforeBuild: () -> Unit = {},
) : DanmakuTextRenderer, DanmakuInitialWidthPreparer, RememberObserver {
    // Keyed by the fill layout; [outline] is the layout drawn under it when this asset was captured.
    private class Entry(val outline: TextLayoutResult?, val captures: List<ParagraphCapture>,
        val scaleX: Float, val scaleY: Float, var seen: Long) {
        var started = false
        var retired = false
        var captureReleased = false
        @Volatile var asset: GlyphAtlas? = null
        lateinit var task: Runnable
        // Unified-capture observation only: enqueue instant and whether UI has replayed the ready asset.
        var queuedNano = 0L
        var drawnHot = false
    }
    private val owner = Thread.currentThread()
    private val instance = instances.incrementAndGet()
    private val ownedWorker = AtomicReference<Thread?>()
    private val entries = IdentityHashMap<TextLayoutResult, Entry>()
    private val failure = AtomicReference<Throwable?>()
    private val completedBuilds = AtomicLong()
    private val workerClosed = CountDownLatch(1)
    private val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.NANOSECONDS, LinkedBlockingQueue()) {
        Thread(it, "yanamix-danmaku-atlas-prepare-$instance").apply { isDaemon = true }.also { ownedWorker.set(it) }
    }
    private var workspace: GlyphRasterWorkspace? = null // Worker-owned, including final close.
    private var redrawVersion by mutableLongStateOf(0L)
    @Volatile private var closed = false
    private var frame = 0L
    private var captures = 0L
    private var hotPasses = 0L
    private var coldPasses = 0L
    private var retired = 0L
    // Per-frame unified-capture aggregate; decided once in beginFrame so a frame is observed completely or not at all.
    private var observeFrame = false
    private var frameBeginNano = 0L
    private var frameHot = 0
    private var frameCold = 0
    private var frameCaptures = 0
    private var frameFirstDraws = 0
    private var frameRetired = 0
    private var frameHotNanos = 0L
    private var frameMatrixNanos = 0L
    private var frameColdNanos = 0L
    private var frameCaptureNanos = 0L
    @Volatile private var finalRasterAllocations = 0L
    @Volatile private var finalRasterReads = 0L
    private val initializationLock = Any()
    @Volatile private var captureReady = false
    override var widthPreparationPending = false
        private set

    init {
        recordRendererBoundary("open")
        executor.execute {
            try {
                // Load the real capture resources on their existing worker, without a dummy
                // paragraph or glyph. The UI must not enter their JVM class initializer.
                initializeCapture()
                synchronized(initializationLock) {
                    if (!closed) { captureReady = true; requestRedraw() }
                }
            } catch (cause: Throwable) {
                failure.compareAndSet(null, cause)
                if (closed) {
                    logger.error("DanmakuAtlas", "Initialization failed during close", cause)
                }
                requestRedraw()
            }
        }
    }

    private fun checkOwner() {
        check(Thread.currentThread() === owner) { "Danmaku atlas frame/retire operations belong to the Host UI owner" }
    }

    // A remember calculation can be abandoned before the Host's DisposableEffect is
    // installed. Its already-started initializer still needs the same nonblocking close.
    override fun onRemembered() = Unit
    override fun onForgotten() = close()
    override fun onAbandoned() = close()

    override fun prepareInitialWidth(input: DanmakuInitialWidthInput, isCurrent: () -> Boolean,
        onFinished: () -> Unit, publish: (Float) -> Unit) {
        checkOwner()
        check(!closed && initialWidthPreparationEnabled)
        check(!widthPreparationPending) { "One renderer may prepare only one width at a time" }
        widthPreparationPending = true
        executor.execute {
            val result = runCatching { measureInitialWidth(input) }
            EventQueue.invokeLater {
                // Both success and failure belong to the still-needed request. A canceled
                // request, a closed Host or a width already measured by UI has no publication.
                try {
                    if (!closed && isCurrent()) result.fold(
                        onSuccess = publish,
                        onFailure = { cause -> failure.compareAndSet(null, cause); requestRedraw() },
                    )
                } finally { widthPreparationPending = false; onFinished() }
            }
        }
    }

    override fun beginFrame(scope: DrawScope) {
        checkOwner()
        check(!closed) { "Danmaku atlas renderer is closed" }
        // Reading this state subscribes the real Canvas to asynchronous ready/failure publication.
        redrawVersion.let { }
        failure.get()?.let { throw IllegalStateException("Danmaku atlas preparation failed", it) }
        frame++
        observeFrame = unifiedCapture && DanmakuAtlasFrameEvent().isEnabled
        if (observeFrame) {
            frameBeginNano = System.nanoTime()
            frameHot = 0; frameCold = 0; frameCaptures = 0; frameFirstDraws = 0; frameRetired = 0
            frameHotNanos = 0L; frameMatrixNanos = 0L; frameColdNanos = 0L; frameCaptureNanos = 0L
        }
    }

    private fun coldDraw(scope: DrawScope, layout: TextLayoutResult, color: Color, topLeft: Offset, style: DrawStyle) {
        val start = if (observeFrame) System.nanoTime() else 0L
        ComposeDanmakuTextRenderer.draw(scope, layout, color, topLeft, style)
        coldPasses++
        if (observeFrame) { frameColdNanos += System.nanoTime() - start; frameCold++ }
    }

    override fun draw(scope: DrawScope, layout: TextLayoutResult, color: Color, topLeft: Offset, style: DrawStyle) =
        drawLayers(scope, null, Color.Unspecified, style, layout, color, style, topLeft)

    override fun drawOutlined(scope: DrawScope, outline: TextLayoutResult, outlineColor: Color, outlineStyle: DrawStyle,
        fill: TextLayoutResult, fillColor: Color, topLeft: Offset) =
        drawLayers(scope, outline, outlineColor, outlineStyle, fill, fillColor, Fill, topLeft)

    private fun coldLayers(scope: DrawScope, outline: TextLayoutResult?, outlineColor: Color, outlineStyle: DrawStyle,
        layout: TextLayoutResult, color: Color, style: DrawStyle, topLeft: Offset) {
        if (outline != null) coldDraw(scope, outline, outlineColor, topLeft, outlineStyle)
        coldDraw(scope, layout, color, topLeft, style)
    }

    private fun captureLayers(outline: TextLayoutResult?, layout: TextLayoutResult): List<ParagraphCapture> {
        if (outline == null) return listOf(ParagraphCapture.capture(layout))
        val under = ParagraphCapture.capture(outline)
        return try { listOf(under, ParagraphCapture.capture(layout)) } catch (cause: Throwable) { under.close(); throw cause }
    }

    /** One asset and one hot pass per danmaku: the outline layer, when present, is baked under the fill. */
    private fun drawLayers(scope: DrawScope, outline: TextLayoutResult?, outlineColor: Color, outlineStyle: DrawStyle,
        layout: TextLayoutResult, color: Color, style: DrawStyle, topLeft: Offset) {
        checkOwner()
        check(!closed)
        failure.get()?.let { throw IllegalStateException("Danmaku atlas preparation failed", it) }
        if (!captureReady) {
            // This is the existing complete cold draw. In particular, do not touch
            // capture/matrix helpers while their actual resources are initializing.
            coldLayers(scope, outline, outlineColor, outlineStyle, layout, color, style, topLeft)
            return
        }
        val canvas = scope.drawContext.canvas.nativeCanvas
        val matrixStart = if (observeFrame) System.nanoTime() else 0L
        canvas.save()
        val matrix = try { canvas.translate(topLeft.x, topLeft.y); canvasMatrix(canvas) } finally { canvas.restore() }
        if (observeFrame) frameMatrixNanos += System.nanoTime() - matrixStart
        check(matrix[0] > 0f && matrix[4] > 0f && matrix[1] == 0f && matrix[3] == 0f &&
            matrix[6] == 0f && matrix[7] == 0f && matrix[8] == 1f) { "Danmaku Host atlas requires positive axis-aligned scaling" }
        var entry = entries[layout]
        if (entry != null && (entry.scaleX != matrix[0] || entry.scaleY != matrix[4] || entry.outline !== outline)) {
            retire(entry)
            entries.remove(layout)
            entry = null
        }
        if (entry == null) {
            // The cold frame is complete and installs each layer's exact Compose paragraph paint variant.
            coldLayers(scope, outline, outlineColor, outlineStyle, layout, color, style, topLeft)
            val captureStart = if (observeFrame) System.nanoTime() else 0L
            val captured = captureLayers(outline, layout)
            val request = Entry(outline, captured, matrix[0], matrix[4], frame)
            request.task = Runnable { prepare(request) }
            entries[layout] = request
            captures++
            if (unifiedCapture) request.queuedNano = System.nanoTime()
            if (observeFrame) { frameCaptureNanos += request.queuedNano - captureStart; frameCaptures++ }
            try { executor.execute(request.task) }
            catch (cause: Throwable) { entries.remove(layout); retire(request); throw cause }
            return
        }
        entry.seen = frame
        val asset = entry.asset
        if (asset == null) {
            coldLayers(scope, outline, outlineColor, outlineStyle, layout, color, style, topLeft)
            return
        }
        val hotStart = if (observeFrame) System.nanoTime() else 0L
        canvas.save()
        // Colors (including opacity) are draw-time uniforms: an opacity change reuses this asset as is.
        val fillArgb = color.toArgb()
        try { canvas.resetMatrix(); asset.draw(canvas, matrix, if (outline != null) outlineColor.toArgb() else fillArgb, fillArgb) }
        finally { canvas.restore() }
        hotPasses++
        if (observeFrame) {
            val hotEnd = System.nanoTime()
            frameHotNanos += hotEnd - hotStart
            frameHot++
            if (!entry.drawnHot) {
                frameFirstDraws++
                recordFirstDraw(asset, hotStart, hotEnd)
            }
        }
        entry.drawnHot = true
    }

    private fun recordFirstDraw(asset: GlyphAtlas, start: Long, end: Long) {
        val firstOfKind = if (asset.hasColorPage) firstColorHotDraw.compareAndSet(false, true)
            else firstMaskHotDraw.compareAndSet(false, true)
        DanmakuAtlasFirstDrawEvent().also {
            it.renderer = instance
            it.frame = frame
            it.startNano = start
            it.endNano = end
            it.pages = asset.pageCount
            it.logicalBytes = asset.logicalBytes
            it.colored = asset.hasColorPage
            it.firstOfKind = firstOfKind
            it.commit()
        }
    }

    private fun recordRendererBoundary(phase: String) {
        if (!unifiedCapture) return
        DanmakuAtlasRendererEvent().also {
            it.renderer = instance
            it.phase = phase
            it.nano = System.nanoTime()
            it.captures = captures
            it.builds = completedBuilds.get()
            it.hotPasses = hotPasses
            it.coldPasses = coldPasses
            it.retired = retired
            it.commit()
        }
    }

    private fun prepare(entry: Entry) {
        val shouldBuild = synchronized(entry) {
            if (entry.retired) false else { entry.started = true; true }
        }
        if (!shouldBuild) return
        try {
            beforeBuild()
            val active = synchronized(entry) { !entry.retired }
            if (!active) return
            val raster = workspace ?: GlyphRasterWorkspace().also { workspace = it }
            val buildStart = if (unifiedCapture) System.nanoTime() else 0L
            val asset = GlyphAtlas.build(entry.captures, entry.scaleX, entry.scaleY, raster)
            val buildEnd = if (unifiedCapture) System.nanoTime() else 0L
            // Read metrics before publication: once published, UI retirement may close the asset.
            val pages = asset.pageCount
            val bytes = asset.logicalBytes
            val published = synchronized(entry) {
                if (entry.retired) { asset.close(); false } else { entry.asset = asset; true }
            }
            if (unifiedCapture) DanmakuAtlasBuildEvent().also {
                it.renderer = instance
                it.queuedNano = entry.queuedNano
                it.startNano = buildStart
                it.endNano = buildEnd
                it.glyphs = entry.captures.sumOf { capture -> capture.glyphs.size }
                it.pages = pages
                it.logicalBytes = bytes
                it.published = published
                it.commit()
            }
            completedBuilds.incrementAndGet()
            requestRedraw()
        } catch (cause: Throwable) {
            failure.compareAndSet(null, cause)
            if (closed) {
                logger.error("DanmakuAtlas", "Preparation failed during close", cause)
            }
            requestRedraw()
        } finally {
            synchronized(entry) {
                if (!entry.captureReleased) { entry.captures.forEach { it.close() }; entry.captureReleased = true }
            }
        }
    }

    private fun requestRedraw() {
        EventQueue.invokeLater {
            // Playing already invalidates from its display-clock tick. A second ready-driven
            // invalidation can move the Skiko update/Present phase between those pulses.
            // Read pause state only here on UI; a paused cold frame still gets its ready repaint.
            if (!closed && (failure.get() != null || redrawOnReady())) redrawVersion++
        }
    }

    override fun endFrame() {
        checkOwner()
        var resident = 0
        var residentBytes = 0L
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.seen != frame) { retire(entry); iterator.remove() }
            else if (observeFrame) entry.asset?.let { resident++; residentBytes += it.logicalBytes }
        }
        if (observeFrame) DanmakuAtlasFrameEvent().also {
            it.renderer = instance
            it.frame = frame
            it.beginNano = frameBeginNano
            it.endNano = System.nanoTime()
            it.hotPasses = frameHot
            it.coldPasses = frameCold
            it.captures = frameCaptures
            it.firstDraws = frameFirstDraws
            it.retired = frameRetired
            it.hotNanos = frameHotNanos
            it.matrixNanos = frameMatrixNanos
            it.coldNanos = frameColdNanos
            it.captureNanos = frameCaptureNanos
            it.resident = resident
            it.residentBytes = residentBytes
            it.commit()
        }
    }

    private fun retire(entry: Entry) {
        synchronized(entry) {
            if (entry.retired) return
            entry.retired = true
            entry.asset?.close()
            entry.asset = null
            if (!entry.started) {
                executor.remove(entry.task)
                if (!entry.captureReleased) { entry.captures.forEach { it.close() }; entry.captureReleased = true }
            }
        }
        retired++
        if (observeFrame) frameRetired++
    }

    override fun close() {
        checkOwner()
        synchronized(initializationLock) {
            if (closed) return
            closed = true
        }
        entries.values.forEach(::retire)
        entries.clear()
        recordRendererBoundary("close")
        // In-flight native raster work finishes on its owner. The Host/UI never joins this worker.
        executor.execute {
            try {
                workspace?.let {
                    finalRasterAllocations = it.allocations
                    finalRasterReads = it.reads
                    it.close()
                }
                workspace = null
            } catch (cause: Throwable) {
                failure.compareAndSet(null, cause)
                logger.error("DanmakuAtlas", "CPU workspace release failed", cause)
            } finally { workerClosed.countDown() }
        }
        executor.shutdown()
    }

    /** Controlled tests only; ordinary playback never waits for worker completion. */
    fun awaitIdle() {
        check(!EventQueue.isDispatchThread()) { "Do not wait for the atlas worker on the UI thread" }
        val done = CountDownLatch(1)
        executor.execute { done.countDown() }
        done.await()
        failure.get()?.let { throw IllegalStateException("Danmaku atlas preparation failed", it) }
    }

    fun awaitClosed() {
        check(!EventQueue.isDispatchThread()) { "Do not join atlas close on the UI thread" }
        workerClosed.await()
        failure.get()?.let { throw IllegalStateException("Danmaku atlas preparation failed", it) }
    }

    fun snapshot() = AtlasRendererSnapshot(captures, completedBuilds.get(), hotPasses, coldPasses, retired,
        entries.size, executor.queue.size, closed, workerClosed.count == 0L, finalRasterAllocations, finalRasterReads)

    override fun diagnosticSnapshot(): DanmakuTextRendererFrame {
        checkOwner()
        return DanmakuTextRendererFrame("atlas", instance, captures, hotPasses, entries.size,
            entries.values.count { it.asset != null }, ownedWorker.get()?.id ?: 0L)
    }

    companion object {
        private val instances = AtomicLong()
        // Same opt-in signal as the frame trace: ordinary launches never construct atlas JFR events.
        private val unifiedCapture = System.getProperty("yanamix.diagnostics.captureDir") != null
        private val firstMaskHotDraw = AtomicBoolean()
        private val firstColorHotDraw = AtomicBoolean()
    }
}

internal data class AtlasRendererSnapshot(val captures: Long, val builds: Long, val hotPasses: Long, val coldPasses: Long,
    val retired: Long, val resident: Int, val queued: Int, val closed: Boolean, val workerClosed: Boolean,
    val rasterAllocations: Long, val rasterReads: Long)
