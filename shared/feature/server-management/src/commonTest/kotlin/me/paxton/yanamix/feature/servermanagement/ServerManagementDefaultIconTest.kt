package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.component.ServerCardIconSource
import me.paxton.yanamix.ui.foundation.component.ServerDefaultIconKind
import me.paxton.yanamix.ui.foundation.component.serverCardIconSource

class ServerManagementDefaultIconTest {
    @Test
    fun embyServerWithoutCustomIconUsesBuiltInDefaultIcon() {
        val source = serverCardIconSource(server(type = ServerType.Emby))

        val default = assertIs<ServerCardIconSource.Default>(source)
        assertEquals(ServerDefaultIconKind.Emby, default.kind)
    }

    @Test
    fun customIconOverridesServerTypeDefaultIcon() {
        val customIcon = ServerCustomIcon(
            packId = IconPackId("pack-1"),
            iconName = "custom",
            localFilePath = "cache/custom.svg",
        )
        val source = serverCardIconSource(
            server(
                type = ServerType.Emby,
                customIcon = customIcon,
            ),
        )

        val custom = assertIs<ServerCardIconSource.Custom>(source)
        assertEquals(customIcon, custom.icon)
    }

    @Test
    fun unsupportedServerTypesHaveNoDefaultIconYet() {
        assertNull(serverCardIconSource(server(type = ServerType.Jellyfin)))
        assertNull(serverCardIconSource(server(type = ServerType.WebDav)))
        assertNull(serverCardIconSource(server(type = ServerType.Local)))
        assertNull(serverCardIconSource(server(type = ServerType.Unknown)))
    }

    private fun server(
        type: ServerType,
        customIcon: ServerCustomIcon? = null,
    ): ServerProfile = ServerProfile(
        id = ServerId("server-1"),
        name = "Server",
        baseUrl = "https://example.test",
        type = type,
        customIcon = customIcon,
    )
}
