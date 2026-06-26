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

        val keys = icons.map { it.iconGridKey() }

        assertEquals(keys.size, keys.toSet().size)
    }
}
