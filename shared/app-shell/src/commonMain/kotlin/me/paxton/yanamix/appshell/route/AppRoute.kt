package me.paxton.yanamix.appshell.route

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode

sealed interface AppRoute {
    data object Splash : AppRoute
    data object ServerManagement : AppRoute
    data object Library : AppRoute
    data object Search : AppRoute
    data object Settings : AppRoute
    data object AppearanceSettings : AppRoute
    data class Details(val mediaRef: MediaRef, val playbackTargetRef: MediaRef? = null) : AppRoute
    data class PersonDetails(val personRef: PersonRef) : AppRoute
    data class LibraryBrowse(val libraryId: LibraryId, val libraryName: String) : AppRoute
    data class MediaList(
        val serverId: ServerId,
        val libraryId: LibraryId,
        val title: String,
        val filter: MediaListFilter,
    ) : AppRoute
    data class IconManagement(val mode: IconManagementMode) : AppRoute
    data class Player(val mediaRef: MediaRef, val resume: Boolean = false) : AppRoute
    data object Diagnostics : AppRoute
}
