package me.paxton.yanamix.datasource.api

@JvmInline
value class DatasourceId(val value: String)

enum class DatasourceKind {
    MediaServer,
    FileCollection,
    Unknown,
}

data class DatasourceIdentity(
    val id: DatasourceId,
    val kind: DatasourceKind,
    val displayName: String,
)
