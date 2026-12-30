package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class CacheInFlightCoordinatorTest {
    @Test
    fun concurrentMissesShareOneProducer() = runTest {
        val events = mutableListOf<CacheCoordinationEvent>()
        val coordinator = CacheInFlightCoordinator(events::add)
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val identity = CacheIdentity("server", "user", "browse", "browse:v1")

        val first = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = {
                    _ ->
                    calls += 1
                    gate.await()
                    "value"
                },
            )
        }
        val second = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = {
                    _ ->
                    calls += 1
                    "wrong"
                },
            )
        }

        testScheduler.runCurrent()
        assertEquals(1, calls)
        gate.complete(Unit)
        assertEquals("value", first.await())
        assertEquals("value", second.await())
        assertEquals(1, calls)
        assertEquals(listOf("producer", "joined"), events.map { it.coordination })
        assertEquals(1, events.map { it.generation }.distinct().size)
    }

    @Test
    fun forceRefreshSupersedesAnOlderProducerAndOldResultCannotWin() = runTest {
        val events = mutableListOf<CacheCoordinationEvent>()
        val coordinator = CacheInFlightCoordinator(events::add)
        val oldGate = CompletableDeferred<Unit>()
        val newGate = CompletableDeferred<Unit>()
        val identity = CacheIdentity("server", "user", "browse", "browse:v1")

        val commits = mutableListOf<String>()
        val old = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.StaleRevalidate,
                produce = {
                    oldGate.await()
                    it {
                        commits += "old"
                        true
                    }
                    "old"
                },
            )
        }
        testScheduler.runCurrent()

        val foreground = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.ForceRefresh,
                produce = {
                    newGate.await()
                    it {
                        commits += "new"
                        true
                    }
                    "new"
                },
            )
        }
        testScheduler.runCurrent()
        newGate.complete(Unit)

        assertEquals("new", foreground.await())
        oldGate.complete(Unit)
        assertEquals("old", old.await())
        assertEquals(listOf("new"), commits)
        assertTrue(events.any { it.coordination == "superseded" })
        assertTrue(events.any { it.coordination == "commit_rejected" && it.rejection == "generation_changed" })
    }

    @Test
    fun cancelledProducerLetsOneActiveWaiterReacquireProduction() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val producerGate = CompletableDeferred<Unit>()
        val waiterGate = CompletableDeferred<Unit>()
        val identity = CacheIdentity("server", "user", "browse", "browse:v1")
        var waiterProductions = 0

        val producer = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = {
                    producerGate.await()
                    "producer"
                },
            )
        }
        testScheduler.runCurrent()
        val firstWaiter = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = {
                    waiterProductions += 1
                    waiterGate.await()
                    "replacement"
                },
            )
        }
        val secondWaiter = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = {
                    waiterProductions += 1
                    "duplicate"
                },
            )
        }
        testScheduler.runCurrent()

        producer.cancelAndJoin()
        testScheduler.runCurrent()
        assertEquals(1, waiterProductions)
        waiterGate.complete(Unit)
        assertEquals("replacement", firstWaiter.await())
        assertEquals("replacement", secondWaiter.await())
    }

    @Test
    fun cancellingAllCallersDoesNotRestartProduction() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val gate = CompletableDeferred<Unit>()
        val identity = CacheIdentity("server", "user", "browse", "browse:v1")
        var calls = 0

        val first = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = {
                    calls += 1
                    gate.await()
                    "value"
                },
            )
        }
        val second = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = {
                    calls += 1
                    "replacement"
                },
            )
        }
        testScheduler.runCurrent()

        first.cancel()
        second.cancel()
        first.join()
        second.join()
        testScheduler.runCurrent()
        assertEquals(1, calls)
    }

    @Test
    fun differentIdentitiesProduceInParallel() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val first = async {
            coordinator.execute(
                CacheIdentity("server", "user", "browse", "browse:a"),
                CacheRefreshIntent.DefaultMiss,
                produce = {
                    firstEntered.complete(Unit)
                    release.await()
                    "first"
                },
            )
        }
        val second = async {
            coordinator.execute(
                CacheIdentity("server", "user", "browse", "browse:b"),
                CacheRefreshIntent.DefaultMiss,
                produce = {
                    secondEntered.complete(Unit)
                    release.await()
                    "second"
                },
            )
        }

        testScheduler.runCurrent()
        assertTrue(firstEntered.isCompleted)
        assertTrue(secondEntered.isCompleted)
        release.complete(Unit)
        assertEquals("first", first.await())
        assertEquals("second", second.await())
    }

    @Test
    fun producerCancelledWhileIdentityLockIsHeldStillReleasesJoiner() = runTest {
        // 生产者被取消时，同一 identity 的锁正被另一协程（在 commit 临界区内）持有。
        // 收尾的 withLock 若可被取消打断，就跳过 entry.result.cancel(...)，加入者永远停在 await。
        val coordinator = CacheInFlightCoordinator()
        val identity = CacheIdentity("server", "user", "browse", "browse:v1")
        val commitReady = CompletableDeferred<CacheCommitIfCurrent>()
        val insideCommit = CompletableDeferred<Unit>()
        val releaseCommit = CompletableDeferred<Unit>()

        val producer = launch {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    commitReady.complete(commitIfCurrent)
                    awaitCancellation()
                },
            )
        }
        testScheduler.runCurrent()
        val joiner = backgroundScope.async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { "replacement" },
            )
        }
        testScheduler.runCurrent()
        // 持锁者：经生产者的 commit 回调进入 identity 临界区并停在其中。
        backgroundScope.launch {
            commitReady.await().invoke {
                insideCommit.complete(Unit)
                releaseCommit.await()
                false
            }
        }
        insideCommit.await()

        producer.cancel()
        testScheduler.runCurrent()
        val producerExitedWhileLockHeld = producer.isCompleted
        releaseCommit.complete(Unit)
        // runCurrent 而不是 advanceUntilIdle：持锁者与加入者在 backgroundScope，advanceUntilIdle 只剩后台任务时即停。
        testScheduler.runCurrent()

        assertTrue(producer.isCancelled)
        assertTrue(joiner.isCompleted, "joiner must be released after the producer's cleanup acquires the lock")
        assertFalse(producerExitedWhileLockHeld, "the producer's cleanup must wait for the held identity lock")
        assertEquals("replacement", joiner.await())
        // 参与计数已归零、identity 已移除：同 identity 的新请求重新成为生产者。
        assertEquals(
            "fresh",
            coordinator.execute(identity, CacheRefreshIntent.DefaultMiss) { "fresh" },
        )
    }

    @Test
    fun invalidatingServerRevokesAnInFlightCommit() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var committed = false
        val identity = CacheIdentity("server", "user", "browse", "browse:v1")

        val request = async {
            coordinator.execute(
                identity = identity,
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    entered.complete(Unit)
                    release.await()
                    commitIfCurrent {
                        committed = true
                        true
                    }
                },
            )
        }
        entered.await()
        coordinator.invalidateServer("server")
        release.complete(Unit)

        assertEquals(false, request.await())
        assertEquals(false, committed)
    }

    @Test
    fun invalidatingAllRevokesInFlightCommitsAcrossAllServersAndUsers() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val enteredA = CompletableDeferred<Unit>()
        val enteredB = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var committedA = false
        var committedB = false

        val requestA = async {
            coordinator.execute(
                identity = CacheIdentity("server-1", "user-1", "browse", "browse:a"),
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    enteredA.complete(Unit)
                    release.await()
                    commitIfCurrent {
                        committedA = true
                        true
                    }
                },
            )
        }
        val requestB = async {
            coordinator.execute(
                identity = CacheIdentity("server-2", "user-2", "libraries", "libraries:b"),
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    enteredB.complete(Unit)
                    release.await()
                    commitIfCurrent {
                        committedB = true
                        true
                    }
                },
            )
        }

        enteredA.await()
        enteredB.await()
        coordinator.invalidateAll()
        release.complete(Unit)

        assertFalse(requestA.await())
        assertFalse(requestB.await())
        assertFalse(committedA)
        assertFalse(committedB)
    }

    @Test
    fun invalidatingUserRevokesOnlyMatchingServerAndUser() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val enteredTarget = CompletableDeferred<Unit>()
        val enteredSiblingUser = CompletableDeferred<Unit>()
        val enteredOtherServer = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val committed = mutableListOf<String>()

        val target = async {
            coordinator.execute(
                identity = CacheIdentity("server-1", "user-1", "browse", "k"),
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    enteredTarget.complete(Unit)
                    release.await()
                    commitIfCurrent {
                        committed += "target"
                        true
                    }
                },
            )
        }
        val siblingUser = async {
            coordinator.execute(
                identity = CacheIdentity("server-1", "user-2", "browse", "k"),
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    enteredSiblingUser.complete(Unit)
                    release.await()
                    commitIfCurrent {
                        committed += "siblingUser"
                        true
                    }
                },
            )
        }
        val otherServer = async {
            coordinator.execute(
                identity = CacheIdentity("server-2", "user-1", "browse", "k"),
                intent = CacheRefreshIntent.DefaultMiss,
                produce = { commitIfCurrent ->
                    enteredOtherServer.complete(Unit)
                    release.await()
                    commitIfCurrent {
                        committed += "otherServer"
                        true
                    }
                },
            )
        }

        enteredTarget.await()
        enteredSiblingUser.await()
        enteredOtherServer.await()
        coordinator.invalidateUser("server-1", "user-1")
        release.complete(Unit)

        assertFalse(target.await())
        assertTrue(siblingUser.await())
        assertTrue(otherServer.await())
        assertEquals(setOf("siblingUser", "otherServer"), committed.toSet())
    }

    @Test
    fun concurrentCompletionAndReentryNeverDetachesActiveStateFromInvalidation() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val identity = CacheIdentity("server-1", "user-1", "browse", "browse:race")

        repeat(40) { round ->
            val firstStarted = CompletableDeferred<Unit>()
            val firstRelease = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val secondRelease = CompletableDeferred<Unit>()
            var secondCommitted = false

            val first = async {
                coordinator.execute(
                    identity = identity,
                    intent = CacheRefreshIntent.DefaultMiss,
                    produce = { commitIfCurrent ->
                        firstStarted.complete(Unit)
                        firstRelease.await()
                        commitIfCurrent { true }
                    },
                )
            }
            firstStarted.await()
            firstRelease.complete(Unit)

            // Re-enter the same identity concurrently with first's finally cleanup.
            val second = async {
                coordinator.execute(
                    identity = identity,
                    intent = CacheRefreshIntent.ForceRefresh,
                    produce = { commitIfCurrent ->
                        secondStarted.complete(Unit)
                        secondRelease.await()
                        commitIfCurrent {
                            secondCommitted = true
                            true
                        }
                    },
                )
            }
            first.await()
            secondStarted.await()

            if (round % 2 == 0) {
                coordinator.invalidateServer("server-1")
            } else {
                coordinator.invalidateAll()
            }
            secondRelease.complete(Unit)

            assertFalse(second.await(), "round $round: re-entered producer must not detach from invalidation")
            assertFalse(secondCommitted, "round $round: invalidated producer must not commit")
        }
    }
}
