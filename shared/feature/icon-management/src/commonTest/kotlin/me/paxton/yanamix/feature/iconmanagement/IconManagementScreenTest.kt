package me.paxton.yanamix.feature.iconmanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId

class IconManagementScreenTest {
    @Test
    fun iconGridKeyDistinguishesSameIconNameFromDifferentPacks() {
        val icons = listOf(
            IconPackIcon(
                packId = IconPackId("pack-a"),
                name = "Emby",
                remoteUrl = "https://cdn.example.test/a/emby.png",
                localFilePath = "",
            ),
            IconPackIcon(
                packId = IconPackId("pack-b"),
                name = "Emby",
                remoteUrl = "https://cdn.example.test/b/emby.png",
                localFilePath = "",
            ),
        )

        val keys = icons.mapIndexed { index, icon -> icon.iconGridKey(index) }

        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun iconGridKeyDistinguishesDuplicateEntriesWithinSamePack() {
        val icons = listOf(
            IconPackIcon(
                packId = IconPackId("icon-pack-e0b12d78a5a4e9f0"),
                name = "Emby",
                remoteUrl = "https://raw.githubusercontent.com/sooyaaabo/conLibrary/main/Emby/Emby.png",
                localFilePath = "",
            ),
            IconPackIcon(
                packId = IconPackId("icon-pack-e0b12d78a5a4e9f0"),
                name = "Emby",
                remoteUrl = "https://raw.githubusercontent.com/sooyaaabo/conLibrary/main/Emby/Emby.png",
                localFilePath = "",
            ),
        )

        val keys = icons.mapIndexed { index, icon -> icon.iconGridKey(index) }

        assertEquals(keys.size, keys.toSet().size)
    }
}
