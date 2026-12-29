package me.paxton.yanamix.data.cache

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class MediaMembershipStoreTest {
    @Test
    fun upsertsMembersAndRoundTripsSyncWatermark() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also(YanamixCache.Schema::create)
        val store = MediaMembershipStore(YanamixCache(driver))
        val serverId = ServerId("server-1")
        val userId = UserId("user-1")

        // P5p.2（ADR-0069 §4.10）：同步拉完整清单，成员替换语义；重复 id 去重。
        store.replaceMembersAndWatermark(
            serverId,
            userId,
            listOf(MediaId("m-1"), MediaId("m-1"), MediaId("m-2")),
            MediaSyncWatermark(null),
            lastRefreshEpochMs = 1L,
        )
        assertEquals(
            listOf(MediaId("m-1"), MediaId("m-2")),
            store.allMediaIds(serverId, userId),
        )

        // P7.5：水位双列合并为单值（ADR-0069 §4.10 v1.37）。
        val watermark = MediaSyncWatermark(MembershipSyncWatermark(Instant.parse("2026-08-30T07:30:50Z")))
        store.writeWatermark(serverId, userId, watermark)
        assertEquals(watermark, store.watermark(serverId, userId))
        driver.close()
    }
}
