package me.paxton.yanamix.ui.foundation.component

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.icon.ServerCustomIcon

class ServerLogoDecodePolicyTest {
    @Test
    fun customRasterOrVectorFilesUseFullSizeDecodeAcrossLogoPlacements() {
        val custom = ServerCardIconSource.Custom(
            ServerCustomIcon(
                packId = IconPackId("pack-1"),
                iconName = "custom",
                localFilePath = "cache/custom-logo.png",
            ),
        )

        assertTrue(serverLogoUsesFullSizeDecode(custom))
        assertFalse(serverLogoUsesFullSizeDecode(ServerCardIconSource.Default(ServerDefaultIconKind.Emby)))
    }
}
