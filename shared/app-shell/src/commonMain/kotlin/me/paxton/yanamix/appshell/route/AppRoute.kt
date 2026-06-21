package me.paxton.yanamix.appshell.route

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef

sealed interface AppRoute {
    data object Splash : AppRoute
    data object ServerManagement : AppRoute
    data object Library : AppRoute
    data object Search : AppRoute
    data object Settings : AppRoute
    data class Details(val mediaRef: MediaRef) : AppRoute
    data class PersonDetails(val personRef: PersonRef) : AppRoute
    data class Player(val mediaRef: MediaRef, val resume: Boolean = false) : AppRoute
    data object Diagnostics : AppRoute
}
