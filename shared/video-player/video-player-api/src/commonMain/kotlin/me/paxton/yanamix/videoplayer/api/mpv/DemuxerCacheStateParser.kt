package me.paxton.yanamix.videoplayer.api.mpv

import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.CachedRange

/**
 * mpv `demuxer-cache-state` 的最小解析器。
 *
 * 为什么手写而不引入序列化框架：该属性是 NODE 类型，**子路径不可读**——实测
 * `demuxer-cache-state/seekable-ranges`、`.../0/start` 等全部返回 null，只有整体读为字符串
 * 才拿得到内容（三端的 native 封装都只有字符串接口）。而这里只需要其中两个字段，为此给两个
 * 后端模块各加一份序列化插件与依赖不成比例；本解析器只认自己要的键，mpv 增删其它字段不受影响。
 *
 * **两个字段的用途严格分离，不可混用**：
 * - [parseSeekableRanges]＝**有效缓存范围**，进度条与"拖过去不会重新下载"一律以它为准。
 * - [parseFileCacheBytes]＝临时文件的**物理大小**，**只用于限制磁盘占用**
 *   （[DiskCacheCutoff]），不可拿来推断缓存范围——文件里仍有数据 ≠ 该位置可 seek。
 *
 * 为什么必须按结构定位而不能全文搜键名：`demuxer-cache-state` 的 `ts-per-stream` 数组里
 * **含有与顶层同名的 `cache-end` / `reader-pts` 字段**（实测确认），全文正则会误匹配。
 * 因此这里只在嵌套深度 1（即顶层对象的直接子键）上匹配键名。
 *
 * 为什么放在 api 模块：两个后端（backend-mediamp / backend-mpv）都要用它，而两者互不依赖；
 * 让 mediamp 依赖 backend-mpv 会把后者的 JNI 原生构建与 libmpv 解包一并拖进来，代价远大于
 * 一个纯函数。api 模块是两者本就共同依赖的最小公共位置。
 *
 * 输入形如：
 * ```
 * {"cache-end":9.9,"reader-pts":0.2,"fw-bytes":306620736,"file-cache-bytes":990711,
 *  "ts-per-stream":[{"type":"video","cache-end":9.9,"reader-pts":0.2}],
 *  "bof-cached":false,"eof-cached":true,
 *  "seekable-ranges":[{"start":0.000000,"end":9.966667}]}
 * ```
 */
object DemuxerCacheStateParser {

    /**
     * 解析 `seekable-ranges` 为绝对播放时刻区间。
     *
     * @return 解析出的区间；输入为 null / 非法 / 无该键时返回 null（表示「该指标不可用」，
     * UI 据此不画缓存段）；键存在但数组为空时返回**空列表**（表示「确实没有可 seek 的缓存」）。
     * 两者含义不同，不可合并。
     */
    fun parseSeekableRanges(json: String?): List<CachedRange>? {
        val body = topLevelValueOf(json ?: return null, "seekable-ranges") ?: return null
        if (!body.startsWith("[")) return null
        val ranges = mutableListOf<CachedRange>()
        var index = 0
        while (index < body.length) {
            val objectStart = body.indexOf('{', index)
            if (objectStart < 0) break
            val objectEnd = body.indexOf('}', objectStart)
            if (objectEnd < 0) break
            val element = body.substring(objectStart, objectEnd + 1)
            val start = numberOf(element, "start")
            val end = numberOf(element, "end")
            // 端点缺失、非有限或非正宽度的项跳过：画不出合法区间，也无从推断意图。
            if (start != null && end != null && end > start) {
                ranges += CachedRange(start.seconds, end.seconds)
            }
            index = objectEnd + 1
        }
        return ranges
    }

    /**
     * 临时缓存文件已写入的字节数。**只可用于限制磁盘占用**（见 [DiskCacheCutoff]），
     * **不可**用于判断有效缓存范围——它是文件的**物理大小**，与"哪些位置仍可 seek"无关：
     * 实测文件涨到 32.5 MiB 时 `seekable-ranges` 起点已从 0 前移到 26 秒，那 26 秒的字节
     * 仍在文件里，但对应的 demuxer metadata 已被 prune，跳过去仍要重新拉流。
     * 有效缓存范围一律看 [parseSeekableRanges]。
     *
     * 未启用 `cache-on-disk`（或文件尚未创建）时 mpv 不输出该键，返回 null。
     */
    fun parseFileCacheBytes(json: String?): Long? =
        topLevelValueOf(json ?: return null, "file-cache-bytes")
            ?.trim()
            ?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?.toLong()

    /**
     * 取**顶层**某个键的值文本。只在嵌套深度 1（顶层对象的直接子键）上匹配键名，
     * 因此不会命中 `ts-per-stream` 等子对象里的同名键。
     */
    private fun topLevelValueOf(json: String, key: String): String? {
        val needle = "\"$key\":"
        var depth = 0
        var index = 0
        var inString = false
        while (index < json.length) {
            val ch = json[index]
            // 先判断是否命中目标键，再处理当前字符：键名的起始引号会把 inString 翻成 true，
            // 若先处理字符再判断，任何键都无法在其起始位置被匹配到。
            if (!inString && depth == 1 && json.startsWith(needle, index)) {
                return takeValue(json.substring(index + needle.length).trimStart())
            }
            when {
                ch == '"' && (index == 0 || json[index - 1] != '\\') -> inString = !inString
                inString -> Unit
                ch == '{' || ch == '[' -> depth++
                ch == '}' || ch == ']' -> depth--
            }
            index++
        }
        return null
    }

    /** 从值起始处截取一个完整的 JSON 值（数组/对象按括号配对，标量到分隔符为止）。 */
    private fun takeValue(text: String): String {
        if (text.isEmpty()) return text
        val opening = text[0]
        if (opening != '[' && opening != '{') {
            val end = text.indexOfFirst { it == ',' || it == '}' || it == ']' }
            return if (end < 0) text else text.substring(0, end)
        }
        val closing = if (opening == '[') ']' else '}'
        var depth = 0
        var inString = false
        text.forEachIndexed { index, ch ->
            when {
                ch == '"' && (index == 0 || text[index - 1] != '\\') -> inString = !inString
                inString -> Unit
                ch == opening -> depth++
                ch == closing -> {
                    depth--
                    if (depth == 0) return text.substring(0, index + 1)
                }
            }
        }
        return text
    }

    /** 在给定文本内取某个键的数值。用于已经缩小到单个对象的片段。 */
    private fun numberOf(text: String, key: String): Double? {
        val needle = "\"$key\":"
        val at = text.indexOf(needle)
        if (at < 0) return null
        val raw = text.substring(at + needle.length).trimStart()
        val end = raw.indexOfFirst { it == ',' || it == '}' || it == ']' }
        val token = (if (end < 0) raw else raw.substring(0, end)).trim()
        return token.toDoubleOrNull()?.takeIf { it.isFinite() }
    }
}
