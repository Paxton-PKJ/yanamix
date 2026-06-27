package me.paxton.yanamix.datasource.emby.mapper

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EmbyMediaMapperTest {
    @Test
    fun isoEndDateMapsToYear() {
        assertEquals(2013, "2013-09-29T00:00:00.0000000Z".toIsoYearOrNull())
    }

    @Test
    fun invalidEndDateDoesNotProduceYear() {
        assertNull("2013".toIsoYearOrNull())
        assertNull("not-a-date".toIsoYearOrNull())
        assertNull(null.toIsoYearOrNull())
    }
}
