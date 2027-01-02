package me.paxton.yanamix.platform.api.diagnostics

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException

class BoundedFileRetentionTest {

    @Test
    fun prunesOldestMatchingFilesToSatisfyFileCountAndByteBudgets() {
        val dir = Files.createTempDirectory("yanamix-retention-caps-test").toFile()
        try {
            val files = (1..5).map { idx ->
                File(dir, "item-$idx.txt").apply {
                    writeText("a".repeat(100))
                    setLastModified(idx * 10_000L)
                }
            }

            val result = BoundedFileRetention.prune(
                directory = dir,
                policy = BoundedFileRetentionPolicy(maxFiles = 4, maxTotalBytes = 250L),
                matches = { it.name.startsWith("item-") && it.name.endsWith(".txt") },
            )

            assertFalse(files[0].exists())
            assertFalse(files[1].exists())
            assertFalse(files[2].exists())
            assertTrue(files[3].exists())
            assertTrue(files[4].exists())
            assertEquals(2, result.remainingFiles)
            assertEquals(200L, result.remainingBytes)
            assertEquals(3, result.deletedFiles)
            assertEquals(0, result.failedDeletions)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun protectsActiveFileAndIgnoresUnmatchedFilesAndSubdirectories() {
        val dir = Files.createTempDirectory("yanamix-retention-protect-test").toFile()
        try {
            val activeOldest = File(dir, "item-1.txt").apply {
                writeText("a".repeat(200))
                setLastModified(1_000L)
            }
            val olderDeletable = File(dir, "item-2.txt").apply {
                writeText("b".repeat(100))
                setLastModified(2_000L)
            }
            val newerDeletable = File(dir, "item-3.txt").apply {
                writeText("c".repeat(100))
                setLastModified(3_000L)
            }
            val unmatched = File(dir, "other.txt").apply {
                writeText("keep me")
                setLastModified(500L)
            }
            val matchingSubdir = File(dir, "item-0.txt").apply { mkdirs() }
            val nested = File(matchingSubdir, "nested.txt").apply { writeText("nested") }

            val result = BoundedFileRetention.prune(
                directory = dir,
                policy = BoundedFileRetentionPolicy(maxFiles = 1, maxTotalBytes = 150L),
                matches = { it.name.startsWith("item-") && it.name.endsWith(".txt") },
                protectedFile = activeOldest,
            )

            assertTrue(activeOldest.exists(), "Protected active file must never be deleted")
            assertFalse(olderDeletable.exists())
            assertFalse(newerDeletable.exists())
            assertTrue(unmatched.exists() && unmatched.readText() == "keep me")
            assertTrue(matchingSubdir.isDirectory && nested.exists())
            assertEquals(1, result.remainingFiles)
            assertEquals(200L, result.remainingBytes)
            assertEquals(2, result.deletedFiles)
            assertEquals(0, result.failedDeletions)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reportsDeletionFailuresThroughCallbackWithoutStoppingSubsequentPrunes() {
        val dir = Files.createTempDirectory("yanamix-retention-failure-test").toFile()
        try {
            val failReturnFalse = File(dir, "item-1.txt").apply {
                writeText("a".repeat(100))
                setLastModified(1_000L)
            }
            val failThrow = File(dir, "item-2.txt").apply {
                writeText("b".repeat(100))
                setLastModified(2_000L)
            }
            val deletable = File(dir, "item-3.txt").apply {
                writeText("c".repeat(100))
                setLastModified(3_000L)
            }
            val newest = File(dir, "item-4.txt").apply {
                writeText("d".repeat(100))
                setLastModified(4_000L)
            }

            val failures = mutableListOf<Pair<String, Throwable>>()
            val result = BoundedFileRetention.prune(
                directory = dir,
                policy = BoundedFileRetentionPolicy(maxFiles = 1, maxTotalBytes = 1_000L),
                matches = { it.name.startsWith("item-") && it.name.endsWith(".txt") },
                deleteFile = { candidate ->
                    when (candidate.name) {
                        failReturnFalse.name -> false
                        failThrow.name -> throw IOException("simulated lock")
                        else -> candidate.delete() || !candidate.exists()
                    }
                },
                onFailure = { message, error -> failures += message to error },
            )

            assertTrue(failReturnFalse.exists())
            assertTrue(failThrow.exists())
            assertFalse(deletable.exists())
            assertFalse(newest.exists())
            assertEquals(2, failures.size)
            assertTrue(failures[0].first.contains(failReturnFalse.name))
            assertTrue(failures[1].first.contains(failThrow.name))
            assertTrue(failures[1].second is IOException)
            assertEquals(2, result.remainingFiles)
            assertEquals(2, result.deletedFiles)
            assertEquals(2, result.failedDeletions)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellationExceptionPropagatesWithoutInvokingOnFailure() {
        val dir = Files.createTempDirectory("yanamix-retention-cancel-test").toFile()
        try {
            File(dir, "item-1.txt").apply {
                writeText("a".repeat(100))
                setLastModified(1_000L)
            }
            File(dir, "item-2.txt").apply {
                writeText("b".repeat(100))
                setLastModified(2_000L)
            }

            val failures = mutableListOf<String>()
            assertFailsWith<CancellationException> {
                BoundedFileRetention.prune(
                    directory = dir,
                    policy = BoundedFileRetentionPolicy(maxFiles = 1, maxTotalBytes = 1_000L),
                    matches = { it.name.startsWith("item-") },
                    deleteFile = { throw CancellationException("cancelled") },
                    onFailure = { message, _ -> failures += message },
                )
            }
            assertTrue(failures.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
