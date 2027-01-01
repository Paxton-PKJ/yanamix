package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class AppSyncShellScopeIsolationTest {

    @Test
    fun isolatedSupervisedChildScopeIsolatesFailuresAndCancellationFromParent() = runBlocking {
        val caught = mutableListOf<Throwable>()
        val parentScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, throwable ->
                caught += throwable
            },
        )
        val childScope = isolatedSupervisedChildScope(parentScope)

        val failingJob = childScope.launch {
            throw IllegalStateException("sync center failure")
        }
        failingJob.join()

        assertTrue(parentScope.coroutineContext[Job]?.isActive == true, "Parent appScope must stay active")
        assertTrue(childScope.coroutineContext[Job]?.isActive == true, "Supervised childScope must stay active")
        assertTrue(caught.any { it is IllegalStateException })

        childScope.cancel()
        assertFalse(childScope.coroutineContext[Job]?.isActive == true)
        assertTrue(parentScope.coroutineContext[Job]?.isActive == true, "Cancelling childScope must not cancel appScope")

        val secondChild = isolatedSupervisedChildScope(parentScope)
        parentScope.cancel()
        assertFalse(secondChild.coroutineContext[Job]?.isActive == true, "Cancelling appScope must cancel childScope")
    }
}
