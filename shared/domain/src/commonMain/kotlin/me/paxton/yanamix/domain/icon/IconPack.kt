package me.paxton.yanamix.domain.icon

@JvmInline
value class IconPackId(val value: String)

data class IconPack(
    val id: IconPackId,
    val sourceUrl: String,
    val name: String,
    val description: String?,
    val icons: List<IconPackIcon>,
)

data class IconPackIcon(
    val packId: IconPackId,
    val name: String,
    val remoteUrl: String,
    val localFilePath: String,
    val errorMessage: String? = null,
)

data class ServerCustomIcon(
    val packId: IconPackId,
    val iconName: String,
    val localFilePath: String,
)

data class IconPackDeletePreview(
    val pack: IconPack,
    val affectedServers: Int,
)

