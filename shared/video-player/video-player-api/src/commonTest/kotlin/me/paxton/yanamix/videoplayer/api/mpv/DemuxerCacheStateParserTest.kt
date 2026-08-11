package me.paxton.yanamix.videoplayer.api.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * `demuxer-cache-state` 解析的边界验证。
 *
 * 样本取自真实 libmpv 的实测输出（Windows MediaMP 后端 spike），不是手工构造的理想 JSON——
 * 其中 `ts-per-stream` 子数组含有与顶层同名的 `cache-end` / `reader-pts`，正是全文正则会
 * 误匹配的陷阱。
 */
class DemuxerCacheStateParserTest {

    /** 播放中（缓存已覆盖整片）的真实输出。 */
    private val playingJson = """
        {"cache-end":9.900000,"reader-pts":0.033333,"cache-duration":9.866667,"eof":true,
         "underrun":false,"idle":true,"total-bytes":1154560,"fw-bytes":1151744,
         "file-cache-bytes":990711,"raw-input-rate":437074,"debug-low-level-seeks":0,
         "debug-byte-level-seeks":0,"debug-ts-last":9.900000,
         "ts-per-stream":[{"type":"video","cache-duration":9.866667,"reader-pts":0.033333,"cache-end":9.900000}],
         "bof-cached":true,"eof-cached":true,
         "seekable-ranges":[{"start":0.000000,"end":9.966667}]}
    """.trimIndent().replace("\n", "")

    /** seek 后缓存被清空的真实输出：ranges 为空数组，且无 file-cache-bytes。 */
    private val emptyRangesJson = """
        {"cache-duration":0.000000,"eof":false,"underrun":true,"idle":false,"total-bytes":0,
         "fw-bytes":0,"debug-low-level-seeks":2,"debug-byte-level-seeks":0,"ts-per-stream":[],
         "bof-cached":false,"eof-cached":false,"seekable-ranges":[]}
    """.trimIndent().replace("\n", "")

    @Test
    fun parsesRangesFromRealRuntimeOutput() {
        val ranges = DemuxerCacheStateParser.parseSeekableRanges(playingJson)

        assertEquals(1, ranges?.size)
        assertEquals(0.0.seconds, ranges!!.single().start)
        assertEquals(9.966667.seconds, ranges.single().end)
    }

    @Test
    fun doesNotMistakeNestedTsPerStreamFieldsForTopLevelOnes() {
        // ts-per-stream 里有同名的 cache-end / reader-pts；若按全文搜索键名，
        // 解析出的区间会被子对象的数值污染。这里断言结果只来自 seekable-ranges。
        val ranges = DemuxerCacheStateParser.parseSeekableRanges(playingJson)!!

        assertTrue(
            ranges.all { it.start == 0.0.seconds && it.end == 9.966667.seconds },
            "parsed ranges were polluted by fields inside ts-per-stream: $ranges",
        )
    }

    @Test
    fun emptyRangeArrayMeansNoCacheNotUnavailable() {
        // 空数组＝确实没有可 seek 的缓存（刚 seek 完）；null＝该指标不可用。两者不可合并。
        val ranges = DemuxerCacheStateParser.parseSeekableRanges(emptyRangesJson)

        assertEquals(emptyList(), ranges, "an empty seekable-ranges array must parse to an empty list")
    }

    @Test
    fun missingKeyOrMalformedInputYieldsUnavailable() {
        assertNull(DemuxerCacheStateParser.parseSeekableRanges(null))
        assertNull(DemuxerCacheStateParser.parseSeekableRanges(""))
        assertNull(DemuxerCacheStateParser.parseSeekableRanges("""{"cache-end":1.0}"""))
        assertNull(DemuxerCacheStateParser.parseSeekableRanges("not json at all"))
    }

    @Test
    fun parsesMultipleDiscontiguousRanges() {
        // 跳着看会留下多个缓存孤岛；mpv 文档明确 ranges 顺序任意。
        val json = """{"a":1,"seekable-ranges":[{"start":60.5,"end":90.25},{"start":0.0,"end":10.0}],"b":2}"""
        val ranges = DemuxerCacheStateParser.parseSeekableRanges(json)!!

        assertEquals(2, ranges.size)
        assertEquals(60.5.seconds, ranges[0].start)
        assertEquals(90.25.seconds, ranges[0].end)
        assertEquals(0.0.seconds, ranges[1].start)
        assertEquals(10.0.seconds, ranges[1].end)
    }

    @Test
    fun skipsRangesWithMissingOrDegenerateEndpoints() {
        val json = """{"seekable-ranges":[{"start":1.0},{"start":5.0,"end":5.0},{"start":2.0,"end":3.0}]}"""
        val ranges = DemuxerCacheStateParser.parseSeekableRanges(json)!!

        assertEquals(1, ranges.size, "only the well-formed, positive-width range should survive")
        assertEquals(2.0.seconds, ranges.single().start)
    }

    @Test
    fun parsesFileCacheBytesWhenDiskCacheIsEnabled() {
        assertEquals(990711L, DemuxerCacheStateParser.parseFileCacheBytes(playingJson))
    }

    @Test
    fun fileCacheBytesIsAbsentWhenDiskCacheIsOff() {
        // mpv 只在 cache-on-disk=yes 时输出该键；缺席表示未启用，不是 0。
        assertNull(DemuxerCacheStateParser.parseFileCacheBytes(emptyRangesJson))
        assertNull(DemuxerCacheStateParser.parseFileCacheBytes(null))
    }
}
