package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.SessionIdentity
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.UiText

internal sealed interface LibrarySessionIdentityRead {
    data class Active(val value: String) : LibrarySessionIdentityRead
    data object LoggedOut : LibrarySessionIdentityRead
    data object Unsupported : LibrarySessionIdentityRead
    data class Failed(val messageText: UiText) : LibrarySessionIdentityRead
}

internal sealed interface LibrarySessionCheckResult {
    data object Valid : LibrarySessionCheckResult
    data object Superseded : LibrarySessionCheckResult
    data class Failed(val messageText: UiText) : LibrarySessionCheckResult
}

internal class LibrarySessionGuard(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
) {
    // 当前已提交内容与内存归属缓存所属的会话标识（由 MediaRepository.currentSessionIdentity 提供，不含凭证）。
    // 同服切换账号后 holder 被复用时，用于隔离上一账号的内容、归属映射与旧订阅。
    var activeSessionIdentity: String? = null

    suspend fun readSessionIdentity(): LibrarySessionIdentityRead = try {
        when (val result = mediaRepo.currentSessionIdentity(serverId)) {
            is DomainResult.Success -> when (val identity = result.value) {
                is SessionIdentity.Active -> LibrarySessionIdentityRead.Active(identity.value)
                SessionIdentity.LoggedOut -> LibrarySessionIdentityRead.LoggedOut
            }
            is DomainResult.Failure -> when (result.error) {
                is DomainError.Unsupported -> LibrarySessionIdentityRead.Unsupported
                else -> LibrarySessionIdentityRead.Failed(sessionIdentityReadFailedUiText())
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        LibrarySessionIdentityRead.Failed(sessionIdentityReadFailedUiText())
    }

    suspend fun currentOriginSession(): LibrarySessionIdentityRead =
        activeSessionIdentity?.let(LibrarySessionIdentityRead::Active) ?: readSessionIdentity()

    fun committedOriginSession(): LibrarySessionIdentityRead =
        activeSessionIdentity?.let(LibrarySessionIdentityRead::Active) ?: LibrarySessionIdentityRead.Unsupported

    suspend fun checkSession(originSession: LibrarySessionIdentityRead): LibrarySessionCheckResult {
        if (originSession is LibrarySessionIdentityRead.Unsupported) return LibrarySessionCheckResult.Valid
        return when (val current = readSessionIdentity()) {
            is LibrarySessionIdentityRead.Failed -> LibrarySessionCheckResult.Failed(current.messageText)
            is LibrarySessionIdentityRead.Unsupported -> LibrarySessionCheckResult.Valid
            else -> if (current == originSession) LibrarySessionCheckResult.Valid else LibrarySessionCheckResult.Superseded
        }
    }

    fun isSessionSwitched(requestSessionId: String?): Boolean =
        activeSessionIdentity != null &&
            requestSessionId != null &&
            requestSessionId != activeSessionIdentity

    fun clear() {
        activeSessionIdentity = null
    }

    fun sessionChangedMessage(): String = "Session changed. Please try again."

    fun sessionChangedUiText(): UiText = UiText.Resource(AppStrings.error_session_changed)

    fun sessionIdentityReadFailedMessage(): String = "Failed to read current session. Please try again."

    fun sessionIdentityReadFailedUiText(): UiText = UiText.Resource(AppStrings.error_session_identity_read_failed)
}
