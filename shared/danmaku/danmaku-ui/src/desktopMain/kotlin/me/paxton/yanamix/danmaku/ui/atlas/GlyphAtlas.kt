package me.paxton.yanamix.danmaku.ui.atlas

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.VertexMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** CPU-prepared immutable images; only the owning UI mutates the reusable vertex arrays. */
internal class GlyphAtlas private constructor(
    private val geometries: List<Geometry>,
    private val pages: List<Page>,
    private val batches: List<Batch>,
    private val scaleX: Float,
    private val scaleY: Float,
    private val capturedTints: IntArray,
) : AutoCloseable {
    private data class Geometry(val x: Float, val y: Float, val originX: Float, val originY: Float, val subpixel: Boolean)
    private data class Region(val width: Int, val height: Int, val bearingX: Int, val bearingY: Int, val u: Int, val v: Int)
    private class Sprite(val glyph: Int, val page: Int, val phases: Array<Region?> = arrayOfNulls(4))
    // Coverage is color-independent; the page paint carries the layers' draw-time colors as shader uniforms.
    private class Page(val image: Image, val colored: Boolean, val split: Float, val bytes: Long) : AutoCloseable {
        private var paint: Paint? = null
        private var argb0 = 0
        private var argb1 = 0

        fun paint(tint0: Int, tint1: Int): Paint {
            paint?.let { if (tint0 == argb0 && tint1 == argb1) return it }
            val next = makePaint(image, rgba(tint0), rgba(tint1), split, colored)
            // A draw already recorded with the old paint keeps its own shader reference.
            paint?.close()
            paint = next; argb0 = tint0; argb1 = tint1
            return next
        }

        override fun close() { paint?.close(); paint = null; image.close() }
    }
    private class Batch(val page: Int, val sprites: List<Sprite>) {
        val positions = FloatArray(sprites.size * 12)
        val uv = FloatArray(sprites.size * 12)
    }
    private var closed = false
    val logicalBytes: Long = pages.sumOf { it.bytes }
    val pageCount: Int get() = pages.size
    val hasColorPage: Boolean = pages.any { it.colored }

    /** Draws with the colors captured at build time. */
    fun draw(canvas: Canvas, matrix: FloatArray) = draw(canvas, matrix, capturedTints[0], capturedTints[1])

    /**
     * [tint0]/[tint1] are layer 0/1 ARGB, exactly as Compose sets them on the native text paint; a single-layer
     * atlas passes the same value twice. A changed color rebuilds only page paints, never coverage textures.
     */
    fun draw(canvas: Canvas, matrix: FloatArray, tint0: Int, tint1: Int) {
        check(!closed)
        check(matrix[0] == scaleX && matrix[4] == scaleY) { "Atlas scale generation mismatch" }
        for (batch in batches) {
            var offset = 0
            for (sprite in batch.sprites) {
                val glyph = geometries[sprite.glyph]
                // Preserve the native direct-mask rounding order observed by the original phase tests.
                val roundedX = glyph.x * scaleX + ((matrix[2] + glyph.originX * scaleX) + if (glyph.subpixel) .125f else .5f)
                val roundedY = glyph.y * scaleY + ((matrix[5] + glyph.originY * scaleY) + .5f)
                val phase = if (glyph.subpixel) ((((roundedX - floor(roundedX)) + 1f) * 4f).toInt() and 3) else 0
                val state = sprite.phases[phase]
                if (state == null) {
                    batch.positions.fill(0f, offset, offset + 12)
                    batch.uv.fill(0f, offset, offset + 12)
                    offset += 12
                    continue
                }
                val left = floor(roundedX) + state.bearingX
                val top = floor(roundedY) + state.bearingY
                val right = left + state.width
                val bottom = top + state.height
                val u = state.u.toFloat()
                val v = state.v.toFloat()
                val ur = u + state.width
                val vb = v + state.height
                fun vertex(x: Float, y: Float, tx: Float, ty: Float) {
                    batch.positions[offset] = x; batch.uv[offset++] = tx
                    batch.positions[offset] = y; batch.uv[offset++] = ty
                }
                vertex(left, top, u, v); vertex(right, top, ur, v); vertex(right, bottom, ur, vb)
                vertex(left, top, u, v); vertex(right, bottom, ur, vb); vertex(left, bottom, u, vb)
            }
            canvas.drawVertices(VertexMode.TRIANGLES, batch.positions, null, batch.uv, null, BlendMode.SRC_OVER,
                pages[batch.page].paint(tint0, tint1))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        pages.forEach { it.close() }
    }

    companion object {
        // D3D11_REQ_TEXTURE2D_U_OR_V_DIMENSION (Windows D3D11 feature level 11+).
        // This is a texture page bound, never a text/glyph-count limit: oversized masks are tiled.
        private const val MAX_PAGE_SIDE = 16384
        private const val MAX_TILE_SIDE = MAX_PAGE_SIDE - 2

        private class Tile(val glyph: Int, val layer: Int, val phase: Int, val source: RasterGlyph,
            val left: Int, val top: Int, val width: Int, val height: Int) {
            var page = -1
            var u = 0
            var v = 0
        }
        private class PackingPage(val width: Int, val colored: Boolean) {
            var x = 1
            var y = 1
            var rowHeight = 0
            // First texel row of layer 1; rows above it belong only to layer 0.
            var split = Int.MAX_VALUE
            val tiles = ArrayList<Tile>()
            val height: Int get() = y + rowHeight + 1
        }

        fun build(capture: ParagraphCapture, scaleX: Float, scaleY: Float, workspace: GlyphRasterWorkspace): GlyphAtlas =
            build(listOf(capture), scaleX, scaleY, workspace)

        /**
         * [layers] are drawn in order at one position (outline before fill). They share pages and one
         * vertex batch per page; the page shader picks each layer's paint by texel row, so a stroked
         * danmaku costs one draw instead of two.
         */
        fun build(layers: List<ParagraphCapture>, scaleX: Float, scaleY: Float, workspace: GlyphRasterWorkspace): GlyphAtlas {
            check(scaleX.isFinite() && scaleY.isFinite() && scaleX > 0f && scaleY > 0f)
            check(layers.size in 1..2) { "Atlas layers are fill, or outline then fill" }
            val glyphs = layers.flatMapIndexed { layer, capture -> capture.glyphs.map { layer to it } }
            val geometries = glyphs.map { (_, it) -> Geometry(it.x, it.y, it.originX, it.originY, it.subpixel) }
            val tiles = ArrayList<Tile>()
            for ((index, entry) in glyphs.withIndex()) {
                val (layer, glyph) = entry
                // Reuse one glyph's CPU resources across its phases. Native metrics
                // remain per glyph; no strike lock spans this loop or a whole run.
                workspace.forEachPhase(glyph, scaleX, scaleY) { phase, raster ->
                    var top = 0
                    while (top < raster.height) {
                        var left = 0
                        val height = minOf(MAX_TILE_SIDE, raster.height - top)
                        while (left < raster.width) {
                            val width = minOf(MAX_TILE_SIDE, raster.width - left)
                            tiles += Tile(index, layer, phase, raster, left, top, width, height)
                            left += width
                        }
                        top += height
                    }
                }
            }
            val packing = ArrayList<PackingPage>()
            for (colored in listOf(false, true)) {
                val selected = tiles.filter { it.source.colored == colored }
                if (selected.isEmpty()) continue
                val area = selected.sumOf { (it.width + 2).toLong() * (it.height + 2) }
                val width = maxOf(selected.maxOf { it.width + 2 }, minOf(MAX_PAGE_SIDE, ceil(sqrt(area.toDouble())).toInt()))
                var page = PackingPage(width, colored).also { packing += it }
                for (tile in selected) {
                    // Layer 1 starts a fresh row, keeping the two layers' texels on either side of one split row.
                    val layerStart = tile.layer == 1 && page.split == Int.MAX_VALUE
                    if (layerStart || page.x + tile.width + 1 > page.width) {
                        if (page.rowHeight > 0) { page.x = 1; page.y += page.rowHeight + 2; page.rowHeight = 0 }
                    }
                    if (page.y + tile.height + 1 > MAX_PAGE_SIDE) {
                        page = PackingPage(width, colored).also { packing += it }
                    }
                    if (tile.layer == 1 && page.split == Int.MAX_VALUE) page.split = page.y
                    tile.page = packing.lastIndex
                    tile.u = page.x; tile.v = page.y
                    page.tiles += tile
                    page.x += tile.width + 2
                    page.rowHeight = maxOf(page.rowHeight, tile.height)
                }
            }
            val pages = ArrayList<Page>()
            try {
                val captured = layers.map { layer -> layer.glyphs.firstOrNull()?.paint?.color ?: 0 }
                val tints = intArrayOf(captured.first(), captured.last())
                for (page in packing) {
                    val channels = if (page.colored) 4 else 1
                    val raw = ByteArray(Math.multiplyExact(Math.multiplyExact(page.width, page.height), channels))
                    for (tile in page.tiles) for (y in 0 until tile.height) for (x in 0 until tile.width) {
                        val target = ((tile.v + y) * page.width + tile.u + x) * channels
                        val pixel = (tile.top + y) * tile.source.width + tile.left + x
                        if (page.colored) tile.source.bytes.copyInto(raw, target, pixel * 4, pixel * 4 + 4)
                        else raw[target] = tile.source.bytes[pixel]
                    }
                    // Color-font pixels have their source color space; alpha masks have no RGB semantics.
                    val info = ImageInfo(page.width, page.height, if (page.colored) ColorType.RGBA_8888 else ColorType.ALPHA_8, ColorAlphaType.PREMUL,
                        if (page.colored) ColorSpace.sRGB else null)
                    val image = checkNotNull(Image.makeRaster(info, raw, page.width * channels))
                    val split = if (page.split == Int.MAX_VALUE) Float.MAX_VALUE else page.split.toFloat()
                    val built = Page(image, page.colored, split, raw.size.toLong())
                    // Prepare the captured paint here so the first hot draw at the cold-frame color only reuses it.
                    try { built.paint(tints[0], tints[1]); pages += built }
                    catch (failure: Throwable) { built.close(); throw failure }
                }
                val sprites = ArrayList<Sprite>()
                val tilesByGlyph = tiles.groupBy { it.glyph }
                for (glyph in glyphs.indices) {
                    val groups = LinkedHashMap<Int, MutableList<Sprite>>()
                    val next = HashMap<Pair<Int, Int>, Int>()
                    for (tile in tilesByGlyph[glyph].orEmpty()) {
                        val key = tile.page to tile.phase
                        val index = next.getOrDefault(key, 0)
                        next[key] = index + 1
                        val group = groups.getOrPut(tile.page) { ArrayList() }
                        if (index == group.size) group += Sprite(glyph, tile.page)
                        group[index].phases[tile.phase] = Region(tile.width, tile.height,
                            tile.source.bearingX + tile.left, tile.source.bearingY + tile.top, tile.u, tile.v)
                    }
                    groups.values.forEach { sprites += it }
                }
                val batches = ArrayList<Batch>()
                var start = 0
                while (start < sprites.size) {
                    var end = start + 1
                    while (end < sprites.size && sprites[end].page == sprites[start].page) end++
                    batches += Batch(sprites[start].page, sprites.subList(start, end).toList())
                    start = end
                }
                return GlyphAtlas(geometries, pages, batches, scaleX, scaleY, tints)
            } catch (failure: Throwable) {
                pages.forEach { it.close() }
                throw failure
            }
        }

        // Same conversion the native paint applies to the ARGB Compose sets.
        private fun rgba(argb: Int): FloatArray = Paint().use { it.color = argb; it.color4f.flatten() }

        /** Texture rows from [split] on take layer 1's paint; a single-layer page passes a split no texel reaches. */
        private fun makePaint(image: Image, rgba: FloatArray, rgba1: FloatArray, split: Float, colored: Boolean): Paint {
            fun values(rgba: FloatArray): FloatArray {
                val values = if (colored) floatArrayOf(rgba[3]) else floatArrayOf(rgba[0] * rgba[3], rgba[1] * rgba[3], rgba[2] * rgba[3], rgba[3])
                // Native GPU text paint uses the premultiplied 8-bit tint observed by the phase prototype.
                if (!colored) for (index in values.indices) values[index] = (values[index] * 255f + .5f).toInt() / 255f
                return values
            }
            val tint = values(rgba)
            val tint1 = values(rgba1)
            val bytes = ByteBuffer.allocate((tint.size * 2 + 1) * 4).order(ByteOrder.LITTLE_ENDIAN)
                .also { it.asFloatBuffer().put(tint).put(tint1).put(split) }.array()
            val source = if (colored) {
                "uniform shader glyph; uniform float alpha; uniform float alpha1; uniform float split; " +
                    "half4 main(float2 p) { return glyph.eval(p) * (p.y < split ? alpha : alpha1); }"
            } else {
                "uniform shader glyph; uniform half4 tint; uniform half4 tint1; uniform float split; " +
                    "half4 main(float2 p) { return glyph.eval(p).a * (p.y < split ? tint : tint1); }"
            }
            // Uniforms are tightly packed in declaration order; a size mismatch makes makeShader return null.
            return RuntimeEffect.makeForShader(source).use { effect ->
                image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.DEFAULT).use { child ->
                    Data.makeFromBytes(bytes).use { uniforms ->
                        checkNotNull(effect.makeShader(uniforms, arrayOf(child), null)).use { shader ->
                            Paint().apply { this.shader = shader; isAntiAlias = false }
                        }
                    }
                }
            }
        }
    }
}
