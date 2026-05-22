package me.paxton.yanamix.domain.media

data class MediaSort(
    val field: MediaSortField = MediaSortField.Title,
    val direction: SortDirection = SortDirection.Ascending,
)

enum class MediaSortField {
    Title,
    CreatedAt,
    UpdatedAt,
    ReleaseDate,
    Runtime,
}

enum class SortDirection {
    Ascending,
    Descending,
}
