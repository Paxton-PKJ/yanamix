package me.paxton.yanamix.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

/** The component may cancel its work without cancelling an injected caller's scope. */
internal fun CoroutineScope.ownedChildScope(): CoroutineScope =
    CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
