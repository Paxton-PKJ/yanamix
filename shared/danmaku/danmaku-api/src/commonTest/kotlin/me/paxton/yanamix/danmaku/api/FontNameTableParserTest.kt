package me.paxton.yanamix.danmaku.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * FontNameTableParser 纯字节解析单测（ADR-0035）。用手工构造的最小 TTF name table 覆盖：
 * 语言优先级（preferred > en-US > 其它）、nameID 过滤、结构异常回退 null。
 */
class FontNameTableParserTest {

    @Test
    fun parseFamilyName_returnsEnUs_whenOnlyEnUsPresent() {
        val bytes = buildTtf(listOf(NameRec(3, 1, 0x0409, 1, "TestFont")))
        assertEquals(
            "TestFont",
            FontNameTableParser.parseFamilyName(bytes, preferredWindowsLanguageId = 0x0804),
        )
    }

    @Test
    fun parseFamilyName_prefersPreferredLanguage() {
        val bytes = buildTtf(
            listOf(
                NameRec(3, 1, 0x0409, 1, "EnglishName"),
                NameRec(3, 1, 0x0804, 1, "中文字体"),
            )
        )
        assertEquals(
            "中文字体",
            FontNameTableParser.parseFamilyName(bytes, preferredWindowsLanguageId = 0x0804),
        )
    }

    @Test
    fun parseFamilyName_fallsBackToEnUs_whenPreferredAbsent() {
        val bytes = buildTtf(
            listOf(
                NameRec(3, 1, 0x0411, 1, "JapaneseName"),
                NameRec(3, 1, 0x0409, 1, "EnglishName"),
            )
        )
        assertEquals(
            "EnglishName",
            FontNameTableParser.parseFamilyName(bytes, preferredWindowsLanguageId = 0x0804),
        )
    }

    @Test
    fun parseFamilyName_ignoresNonFamilyNameIds() {
        // nameID=4（full name）应被忽略，只取 nameID=1（family）。
        val bytes = buildTtf(
            listOf(
                NameRec(3, 1, 0x0409, 4, "FullFontName"),
                NameRec(3, 1, 0x0409, 1, "FamilyName"),
            )
        )
        assertEquals("FamilyName", FontNameTableParser.parseFamilyName(bytes))
    }

    @Test
    fun parseFamilyName_returnsNull_forTooFewBytes() {
        assertNull(FontNameTableParser.parseFamilyName(ByteArray(5)))
    }

    @Test
    fun parseFamilyName_returnsNull_whenNoNameTable() {
        // offset table 声明 1 张表，但 tag 不是 'name'。
        val bytes = buildTtfWithNameTag(0x6F747272L, ByteArray(0))
        assertNull(FontNameTableParser.parseFamilyName(bytes))
    }

    private data class NameRec(
        val platformId: Int,
        val encodingId: Int,
        val languageId: Int,
        val nameId: Int,
        val value: String,
    )

    /** 构造仅含 name table 的最小 TTF：offset table(12) + 1 张表目录(16) + name table。 */
    private fun buildTtf(records: List<NameRec>): ByteArray {
        val storage = ByteBuilder()
        val recordBytes = ByteBuilder()
        var strOffset = 0
        for (r in records) {
            val raw = if (r.platformId == 1) {
                r.value.toByteArray(Charsets.ISO_8859_1)
            } else {
                r.value.toByteArray(Charsets.UTF_16BE)
            }
            recordBytes.u16(r.platformId)
            recordBytes.u16(r.encodingId)
            recordBytes.u16(r.languageId)
            recordBytes.u16(r.nameId)
            recordBytes.u16(raw.size)
            recordBytes.u16(strOffset)
            storage.bytes(raw)
            strOffset += raw.size
        }
        val count = records.size
        val stringOffset = 6 + count * 12
        val nameTable = ByteBuilder()
        nameTable.u16(0) // format
        nameTable.u16(count)
        nameTable.u16(stringOffset)
        nameTable.bytes(recordBytes.build())
        nameTable.bytes(storage.build())
        return buildTtfWithNameTag(0x6E616D65L, nameTable.build())
    }

    private fun buildTtfWithNameTag(nameTag: Long, nameTable: ByteArray): ByteArray {
        val out = ByteBuilder()
        // offset table: sfnt(4)=00010000, numTables(2)=1, searchRange(2)=16, entrySelector(2)=0, rangeShift(2)=0
        out.u32(0x00010000L)
        out.u16(1)
        out.u16(16)
        out.u16(0)
        out.u16(0)
        // 表目录（1 项）：tag(4) + checksum(4) + offset(4) + length(4)
        val nameTableOffset = 12 + 16
        out.u32(nameTag)
        out.u32(0)
        out.u32(nameTableOffset.toLong())
        out.u32(nameTable.size.toLong())
        out.bytes(nameTable)
        return out.build()
    }

    private class ByteBuilder {
        private val list = ArrayList<Int>()

        fun u16(v: Int) {
            list += (v shr 8) and 0xFF
            list += v and 0xFF
        }

        fun u32(v: Long) {
            list += ((v shr 24) and 0xFF).toInt()
            list += ((v shr 16) and 0xFF).toInt()
            list += ((v shr 8) and 0xFF).toInt()
            list += (v and 0xFF).toInt()
        }

        fun bytes(b: ByteArray) {
            for (x in b) list += x.toInt() and 0xFF
        }

        fun build(): ByteArray = ByteArray(list.size) { list[it].toByte() }
    }
}
