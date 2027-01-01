package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthState

class CacheInFlightCoordinatorTest {
    @Test
    fun concurrentMissesShareOneProducer() = runTest {
        val events = mutableListOf<CacheCoordinationEvent>()
        val coordinator = CacheInFlightCoordinator(events::add)
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val identity = testIdentity("server", "user", "browse", "browse:v1")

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
        val identity = testIdentity("server", "user", "browse", "browse:v1")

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
        val identity = testIdentity("server", "user", "browse", "browse:v1")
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
        val identity = testIdentity("server", "user", "browse", "browse:v1")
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
                testIdentity("server", "user", "browse", "browse:a"),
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
                testIdentity("server", "user", "browse", "browse:b"),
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
        val identity = testIdentity("server", "user", "browse", "browse:v1")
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
        val identity = testIdentity("server", "user", "browse", "browse:v1")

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
                identity = testIdentity("server-1", "user-1", "browse", "browse:a"),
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
                identity = testIdentity("server-2", "user-2", "libraries", "libraries:b"),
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
                identity = testIdentity("server-1", "user-1", "browse", "k"),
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
                identity = testIdentity("server-1", "user-2", "browse", "k"),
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
                identity = testIdentity("server-2", "user-1", "browse", "k"),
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
        val identity = testIdentity("server-1", "user-1", "browse", "browse:race")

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

    @Test
    fun exitingParticipantDoesNotRemoveReusedRegistrationWhenEntryContendsOnRegistryMutex() = runTest {
        val events = mutableListOf<CacheCoordinationEvent>()
        val coordinator = CacheInFlightCoordinator(events::add)
        val keyK = testIdentity("server-k", "user", "browse", "membership:k")
        val keyX = testIdentity("server-x", "user", "browse", "browse:x")

        val aEntered = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val dInCommit = CompletableDeferred<Unit>()
        val releaseD = CompletableDeferred<Unit>()
        val bEntered = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()

        val producers = mutableListOf<String>()
        val commits = mutableListOf<String>()

        // 1. A occupies K and suspends before produce returns; D on X suspends inside commitIfCurrent holding state_X.mutex.
        val taskA = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                producers += "A"
                aEntered.complete(Unit)
                releaseA.await()
                commitIfCurrent {
                    commits += "A"
                    true
                }
                "A"
            }
        }
        aEntered.await()

        val taskD = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyX, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                commitIfCurrent {
                    dInCommit.complete(Unit)
                    releaseD.await()
                    true
                }
                "D"
            }
        }
        dInCommit.await()

        // 2. Hold registryMutex via invalidateServer("server-x") waiting on state_X.mutex; queue B on registryMutex.
        val invX = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.invalidateServer("server-x")
        }
        val taskB = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                producers += "B"
                bEntered.complete(Unit)
                releaseB.await()
                commitIfCurrent {
                    commits += "B"
                    true
                }
                "B"
            }
        }
        testScheduler.runCurrent()

        // 3. Release A so A finishes produce and queues on registryMutex in finally BEHIND B, then release D.
        releaseA.complete(Unit)
        testScheduler.runCurrent()
        releaseD.complete(Unit)
        bEntered.await()
        assertEquals("A", taskA.await())
        assertEquals("D", taskD.await())
        invX.await()
        testScheduler.runCurrent()

        // 4. While B is still suspended in produce, start C on the same key K.
        val taskC = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                producers += "C"
                commitIfCurrent {
                    commits += "C"
                    true
                }
                "C"
            }
        }
        testScheduler.runCurrent()

        assertFalse(taskC.isCompleted, "C must join active producer B rather than starting a second producer")
        assertEquals(listOf("A", "B"), producers, "B and C must not run as two concurrent producers")

        releaseB.complete(Unit)
        assertEquals("B", taskB.await())
        assertEquals("B", taskC.await())
        assertEquals(listOf("A", "B"), producers)
        assertEquals(listOf("A", "B"), commits)

        val kEvents = events.filter { it.identity == keyK }
        val bGeneration = kEvents.last { it.coordination == "producer" }.generation
        assertTrue(
            kEvents.any { it.coordination == "joined" && it.generation == bGeneration },
            "C must join B on B's generation: $kEvents",
        )

        // 5. Registration must be reclaimed once B and C exit (fresh call restarts at generation 1).
        val eventsBeforeFresh = events.size
        assertEquals(
            "fresh",
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { "fresh" },
        )
        val freshEvent = events.drop(eventsBeforeFresh).single { it.identity == keyK }
        assertEquals("producer", freshEvent.coordination)
        assertEquals(1L, freshEvent.generation, "Reclaimed IdentityState must restart at generation 1")
    }

    @Test
    fun exitingParticipantAndConcurrentRegistrationOnAnotherKeyNeverProduceDuplicateProducers() = runTest {
        val events = mutableListOf<CacheCoordinationEvent>()
        val coordinator = CacheInFlightCoordinator(events::add)
        val keyK = testIdentity("server", "user", "browse", "membership:k")
        val keyX = testIdentity("server", "user", "browse", "browse:x")

        val aEntered = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val dInCommit = CompletableDeferred<Unit>()
        val releaseD = CompletableDeferred<Unit>()
        val bEntered = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()

        val producers = mutableListOf<String>()
        val commits = mutableListOf<String>()

        // Exact 4-step ForceRefresh interleaving reported on PR #49:
        // 1. A occupies K, suspended before produce returns; D on X holds state_X.mutex in commitIfCurrent.
        val taskA = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                producers += "A"
                aEntered.complete(Unit)
                releaseA.await()
                commitIfCurrent {
                    commits += "A"
                    true
                }
                "A"
            }
        }
        aEntered.await()

        val taskD = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyX, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                commitIfCurrent {
                    dInCommit.complete(Unit)
                    releaseD.await()
                    true
                }
                "D"
            }
        }
        dInCommit.await()

        // 2. Start E on X and B on K (all ForceRefresh).
        val taskE = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyX, CacheRefreshIntent.ForceRefresh) { "E" }
        }
        val taskB = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                producers += "B"
                bEntered.complete(Unit)
                releaseB.await()
                commitIfCurrent {
                    commits += "B"
                    true
                }
                "B"
            }
        }
        testScheduler.runCurrent()

        // 3. Release A, then release D so B enters produce and A exits completely.
        releaseA.complete(Unit)
        testScheduler.runCurrent()
        releaseD.complete(Unit)
        bEntered.await()
        assertEquals("A", taskA.await())
        assertEquals("D", taskD.await())
        taskE.await()
        testScheduler.runCurrent()

        // 4. Keep B suspended and start C on the same key K; C must join B rather than running a second producer.
        val taskC = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { commitIfCurrent ->
                producers += "C"
                commitIfCurrent {
                    commits += "C"
                    true
                }
                "C"
            }
        }
        testScheduler.runCurrent()

        assertFalse(taskC.isCompleted, "C must join suspended producer B instead of running concurrently")
        assertEquals(listOf("A", "B"), producers, "B and C must never both enter produce concurrently: $producers")

        releaseB.complete(Unit)
        assertEquals("B", taskB.await())
        assertEquals("B", taskC.await())
        assertEquals(listOf("A", "B"), producers)
        assertEquals(listOf("A", "B"), commits)

        val kEvents = events.filter { it.identity == keyK }
        val bGeneration = kEvents.last { it.coordination == "producer" }.generation
        assertTrue(
            kEvents.any { it.coordination == "joined" && it.generation == bGeneration },
            "C must join B on B's generation: $kEvents",
        )

        // 5. Registration must be reclaimed once all participants exit.
        val eventsBeforeFresh = events.size
        assertEquals(
            "fresh",
            coordinator.execute(keyK, CacheRefreshIntent.ForceRefresh) { "fresh" },
        )
        val freshEvent = events.drop(eventsBeforeFresh).single { it.identity == keyK }
        assertEquals("producer", freshEvent.coordination)
        assertEquals(1L, freshEvent.generation, "Reclaimed IdentityState must restart at generation 1")
    }

    @Test
    fun distinctSessionScopeAndWriteEpochDoNotCoalesceAndRedactInToString() = runTest {
        val coordinator = CacheInFlightCoordinator()
        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<Unit>()
        val sessionA = testSessionScope(userId = "user-1", token = "secret-token-alpha")
        val sessionB = testSessionScope(userId = "user-1", token = "secret-token-beta")
        val idA = testIdentity("server-1", "user-1", "browse", "browse:v1", sessionScope = sessionA)
        val idB = testIdentity("server-1", "user-1", "browse", "browse:v1", sessionScope = sessionB)

        val aEntered = CompletableDeferred<Unit>()
        val bEntered = CompletableDeferred<Unit>()
        val first = async {
            coordinator.execute(idA, CacheRefreshIntent.DefaultMiss) {
                aEntered.complete(Unit)
                gateA.await()
                "from-A"
            }
        }
        aEntered.await()
        val second = async {
            coordinator.execute(idB, CacheRefreshIntent.DefaultMiss) {
                bEntered.complete(Unit)
                gateB.await()
                "from-B"
            }
        }
        bEntered.await()

        gateA.complete(Unit)
        gateB.complete(Unit)
        assertEquals("from-A", first.await())
        assertEquals("from-B", second.await())

        assertEquals(idA.stableLogId(), idB.stableLogId(), "stableLogId must stay independent of sessionScope/writeEpoch")
        assertEquals(
            stableCacheLogId("server-1", "user-1", "browse", "browse:v1"),
            idA.stableLogId(),
        )
        assertFalse(idA.toString().contains("secret-token-alpha"), "CacheIdentity.toString() must redact tokens: $idA")
        assertFalse(idB.toString().contains("secret-token-beta"), "CacheIdentity.toString() must redact tokens: $idB")
        assertTrue(idA.toString().contains("SessionCoordinationKey(redacted)"))
    }

    private fun testSessionScope(
        userId: String = "user",
        sessionId: String = "session-$userId",
        token: String = "token-$userId",
    ): SessionCoordinationKey = SessionCoordinationKey.of(
        SessionFingerprint(
            sessionId = sessionId,
            userId = userId,
            accessToken = token,
            serverUrl = "https://example.com",
            authState = DatasourceAuthState.Authenticated,
        ),
    )

    private fun testIdentity(
        serverId: String,
        userId: String,
        kind: String,
        cacheKey: String,
        sessionScope: SessionCoordinationKey = testSessionScope(userId = userId),
        writeEpoch: WriteEpochCoordinationKey? = null,
    ): CacheIdentity = CacheIdentity(
        serverId = serverId,
        userId = userId,
        kind = kind,
        cacheKey = cacheKey,
        sessionScope = sessionScope,
        writeEpoch = writeEpoch,
    )
}
