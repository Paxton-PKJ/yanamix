package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import kotlin.coroutines.CoroutineContext

/** Each Holder generation owns its jobs; abandoning a composition also releases them. */
internal class OwnedAppScope(
    parent: CoroutineScope,
    private val page: String,
    cancelOnFailure: Boolean = true,
    onFailure: (String, Throwable) -> Unit,
) : CoroutineScope, RememberObserver {
    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure !is CancellationException) {
            if (cancelOnFailure) {
                job.cancel(CancellationException("Holder failed: $page", failure))
            }
            onFailure(page, failure)
        }
    }
    override val coroutineContext: CoroutineContext = parent.coroutineContext + job +
        pageScopeContextElement(page) + exceptionHandler

    fun close() = job.cancel()
    override fun onRemembered() = Unit
    override fun onForgotten() = close()
    override fun onAbandoned() = close()
}

@Composable
internal fun rememberHolderScope(
    parent: CoroutineScope,
    page: String,
    vararg keys: Any?,
    onFailure: (String, Throwable) -> Unit,
): CoroutineScope = remember(parent, page, *keys) {
    OwnedAppScope(parent, page, onFailure = onFailure)
}
