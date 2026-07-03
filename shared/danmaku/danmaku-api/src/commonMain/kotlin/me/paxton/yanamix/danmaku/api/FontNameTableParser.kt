package me.paxton.yanamix.danmaku.api

/**
 * 解析 TTF/OTF 字体文件的 name table，取 family name（nameID=1）。供弹幕导入字体时确定显示名（ADR-0035）。
 *
 * 纯字节解析、跨平台一致（Android Typeface 不暴露 family name，故不能依赖平台 API）。任何结构异常返回 null，
 * 调用方回退到文件名。仅读 nameID=1（family）；不处理 TTC/OTC 集合（v1 仅支持单字体 .ttf/.otf）。
 */
object FontNameTableParser {

    /**
     * @param bytes 字体文件字节。
     * @param preferredWindowsLanguageId 期望的 Windows 平台 languageID（如 0x0804=zh-CN、0x0409=en-US）。
     *   命中则优先取该语言的 family name；否则回退英文、再回退任意。
     */
    fun parseFamilyName(bytes: ByteArray, preferredWindowsLanguageId: Int? = null): String? {
        if (bytes.size < 12) return null
        // 偏移表：sfnt version(4) + numTables(2) + searchRange(2) + entrySelector(2) + rangeShift(2)
        val numTables = readUShort(bytes, 4) ?: return null
        val dirBase = 12
        val nameTag = 0x6E616D65L // 'name'（Long，与 readUInt 返回类型对齐）
        var nameOffset = -1
        var nameLength = 0
        for (i in 0 until numTables) {
            val entry = dirBase + i * 16
            if (entry + 16 > bytes.size) return null
            val tag = readUInt(bytes, entry) ?: return null
            if (tag == nameTag) {
                nameOffset = (readUInt(bytes, entry + 8) ?: return null).toInt()
                nameLength = (readUInt(bytes, entry + 12) ?: return null).toInt()
                break
            }
        }
        if (nameOffset < 0 || nameOffset + 6 > bytes.size) return null
        // name table header: format(2) + count(2) + stringOffset(2)
        val count = readUShort(bytes, nameOffset + 2) ?: return null
        val stringOffset = (readUShort(bytes, nameOffset + 4) ?: return null) + nameOffset
        val recordsBase = nameOffset + 6

        var best: ScoredName? = null
        for (i in 0 until count) {
            val r = recordsBase + i * 12
            if (r + 12 > bytes.size) break
            val platformID = readUShort(bytes, r) ?: continue
            val encodingID = readUShort(bytes, r + 2) ?: continue
            val languageID = readUShort(bytes, r + 4) ?: continue
            val nameID = readUShort(bytes, r + 6) ?: continue
            val length = readUShort(bytes, r + 8) ?: continue
            val offset = readUShort(bytes, r + 10) ?: continue
            if (nameID != 1) continue
            val strStart = stringOffset + offset
            if (strStart < 0 || strStart + length > bytes.size) continue
            val raw = bytes.copyOfRange(strStart, strStart + length)
            val text = decode(raw, platformID, encodingID) ?: continue
            val score = languageScore(platformID, languageID, preferredWindowsLanguageId)
            if (best == null || score < best.score) {
                best = ScoredName(text, score)
            }
        }
        return best?.text
    }

    private fun languageScore(platformID: Int, languageID: Int, preferred: Int?): Int = when {
        platformID == 3 && preferred != null && languageID == preferred -> 0
        platformID == 3 && languageID == 0x0409 -> 1 // Windows en-US
        platformID == 3 -> 2 // 其它 Windows 语言
        platformID == 0 -> 3 // Unicode 平台
        platformID == 1 && languageID == 0 -> 4 // Mac 英文
        else -> 5
    }

    private fun decode(raw: ByteArray, platformID: Int, encodingID: Int): String? = when {
        platformID == 3 || platformID == 0 -> utf16Be(raw)
        platformID == 1 -> latin1(raw) // MacRoman 近似按 Latin-1
        else -> null
    }

    private fun utf16Be(raw: ByteArray): String? {
        if (raw.size % 2 != 0) return null
        val sb = StringBuilder(raw.size / 2)
        var i = 0
        while (i + 1 < raw.size) {
            val cp = ((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF)
            sb.append(cp.toChar())
            i += 2
        }
        return sb.toString()
    }

    private fun latin1(raw: ByteArray): String {
        val sb = StringBuilder(raw.size)
        for (b in raw) sb.append((b.toInt() and 0xFF).toChar())
        return sb.toString()
    }

    private fun readUShort(bytes: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 2 > bytes.size) return null
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    private fun readUInt(bytes: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset + 4 > bytes.size) return null
        return ((bytes[offset].toInt() and 0xFF).toLong() shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF).toLong() shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF).toLong() shl 8) or
            (bytes[offset + 3].toInt() and 0xFF).toLong()
    }

    private class ScoredName(val text: String, val score: Int)
}
