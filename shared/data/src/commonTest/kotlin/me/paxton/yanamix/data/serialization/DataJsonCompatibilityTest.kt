package me.paxton.yanamix.data.serialization

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import me.paxton.yanamix.data.sync.PendingProgressPayload
import me.paxton.yanamix.data.sync.PendingStopPayload
import me.paxton.yanamix.data.sync.decodePendingProgressPayload
import me.paxton.yanamix.data.sync.decodePendingStopPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DataJsonCompatibilityTest {
    @Test
    fun tolerantOmittingDefaultsRolesPreserveNamesNullsAndUnknownFieldHandling() {
        val value = CompatibilityRecord(recordId = "record", requiredNullable = null)
        val encoded = """{"record_id":"record","requiredNullable":null}"""
        val withUnknownField = """{"record_id":"record","requiredNullable":null,"futureField":true}"""

        listOf(DataJson.protocol, DataJson.snapshot, DataJson.preferences).forEach { json ->
            assertEquals(encoded, json.encodeToString(value))
            assertEquals(value, json.decodeFromString<CompatibilityRecord>(withUnknownField))
        }
    }

    @Test
    fun explicitPreferenceDefaultsRemainPresent() {
        val value = CompatibilityRecord(recordId = "record", requiredNullable = null)

        assertEquals(
            """{"record_id":"record","enabled":false,"optionalText":null,"requiredNullable":null}""",
            DataJson.preferencesWithDefaults.encodeToString(value),
        )
        assertEquals(
            value,
            DataJson.preferencesWithDefaults.decodeFromString<CompatibilityRecord>(
                """{"record_id":"record","requiredNullable":null,"futureField":true}""",
            ),
        )
    }

    @Test
    fun strictQueueKeepsLegacyProgressPayloadAndRejectsUnknownFields() {
        val legacy = """{"positionMs":null,"durationMs":null,"lastPlayedEpochMs":null}"""
        val value = PendingProgressPayload(null, null, null)

        assertEquals(legacy, DataJson.strictQueuePayload.encodeToString(value))
        assertEquals(value, decodePendingProgressPayload(legacy))
        assertFailsWith<SerializationException> {
            decodePendingProgressPayload(
                """{"positionMs":null,"durationMs":null,"lastPlayedEpochMs":null,"futureField":true}""",
            )
        }
    }

    @Test
    fun strictQueueSerializesPendingStopPayloadAndRejectsUnknownFields() {
        val value = PendingStopPayload(
            positionMs = 45_000L,
            durationMs = 600_000L,
            lastPlayedEpochMs = 1_700_000_000_000L,
            playSessionId = "ps-1",
            mediaSourceId = "ms-1",
            clientPlaybackSessionId = "client-uuid-1",
        )
        val encoded = DataJson.strictQueuePayload.encodeToString(value)
        assertEquals(value, decodePendingStopPayload(encoded))
        // Historical payload without playSessionId / mediaSourceId / clientPlaybackSessionId remains readable.
        val legacy = """{"positionMs":45000,"durationMs":600000,"lastPlayedEpochMs":1700000000000}"""
        assertEquals(
            PendingStopPayload(
                positionMs = 45_000L,
                durationMs = 600_000L,
                lastPlayedEpochMs = 1_700_000_000_000L,
            ),
            decodePendingStopPayload(legacy),
        )
        assertFailsWith<SerializationException> {
            decodePendingStopPayload(
                """{"positionMs":45000,"durationMs":600000,"lastPlayedEpochMs":1700000000000,"futureField":true}""",
            )
        }
    }

    @Test
    fun everyRoleKeepsStrictSyntaxAndRequiredNullableFields() {
        listOf(
            DataJson.protocol,
            DataJson.snapshot,
            DataJson.preferences,
            DataJson.preferencesWithDefaults,
            DataJson.strictQueuePayload,
        ).forEach { json ->
            assertFailsWith<SerializationException> {
                json.decodeFromString<CompatibilityRecord>("""{record_id:"record",requiredNullable:null}""")
            }
            assertFailsWith<SerializationException> {
                json.decodeFromString<CompatibilityRecord>("""{"record_id":"record"}""")
            }
        }
    }

    @Serializable
    private data class CompatibilityRecord(
        @SerialName("record_id") val recordId: String,
        val enabled: Boolean = false,
        val optionalText: String? = null,
        val requiredNullable: String?,
    )
}
