package me.paxton.yanamix.data.serialization

import kotlinx.serialization.json.Json

/** Data-layer codec roles; equivalent configurations share an immutable Json instance. */
internal object DataJson {
    private val tolerantOmittingDefaults = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    /** External documents, currently icon-pack manifests. */
    val protocol: Json = tolerantOmittingDefaults

    /** Versioned media and playback snapshots; payload validation stays with their readers. */
    val snapshot: Json = tolerantOmittingDefaults

    /** Persisted preferences and records whose default fields remain omitted. */
    val preferences: Json = tolerantOmittingDefaults

    /** Existing preference formats that explicitly persist default fields. */
    val preferencesWithDefaults = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** Durable queue payloads reject unknown fields and keep their existing wire shape. */
    val strictQueuePayload = Json {
        encodeDefaults = false
        ignoreUnknownKeys = false
    }
}
