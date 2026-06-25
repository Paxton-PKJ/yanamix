package me.paxton.yanamix.feature.iconmanagement

import me.paxton.yanamix.domain.id.ServerId

sealed interface IconManagementMode {
    data object ManageOnly : IconManagementMode
    data class PickForServer(val serverId: ServerId) : IconManagementMode
}

