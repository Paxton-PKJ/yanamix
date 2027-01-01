package me.paxton.yanamix.ui.foundation.text

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest

class FontFilePickerDesktopTest {
    @Test
    fun returnsPickedForReadableFontFile() = runTest {
        val tempFile = File.createTempFile("test-font-", ".ttf")
        try {
            val expectedBytes = byteArrayOf(0x00, 0x01, 0x00, 0x00)
            tempFile.writeBytes(expectedBytes)

            val result = resolveDesktopFontPick(
                pickFile = { DesktopFileDialogOutcome.Selected(tempFile) },
            )

            val picked = assertIs<FontPickResult.Picked>(result)
            assertEquals(tempFile.name, picked.pick.fileName)
            assertContentEquals(expectedBytes, picked.pick.bytes)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun returnsCancelledWhenDialogIsDismissed() = runTest {
        val result = resolveDesktopFontPick(
            pickFile = { DesktopFileDialogOutcome.Cancelled },
        )

        assertSame(FontPickResult.Cancelled, result)
    }

    @Test
    fun returnsDialogFailedWhenAwtDialogThrows() = runTest {
        val cause = IllegalStateException("AWT headless error")
        val result = resolveDesktopFontPick(
            pickFile = { DesktopFileDialogOutcome.Failed(cause) },
        )

        val failed = assertIs<FontPickResult.Failed>(result)
        assertEquals(FontPickFailureReason.DialogFailed, failed.reason)
        assertSame(cause, failed.cause)
    }

    @Test
    fun returnsReadFailedWhenFileIsMissingOrUnreadable() = runTest {
        val missingFile = File("/nonexistent/path/missing.ttf")
        val missingResult = readDesktopFontPick(
            selectedFile = missingFile,
            isReadableFile = { false },
        )
        val missingFailed = assertIs<FontPickResult.Failed>(missingResult)
        assertEquals(FontPickFailureReason.ReadFailed, missingFailed.reason)
        assertIs<IOException>(missingFailed.cause)

        val ioError = IOException("Permission denied")
        val ioResult = readDesktopFontPick(
            selectedFile = File("custom.otf"),
            isReadableFile = { true },
            readBytes = { throw ioError },
        )
        val ioFailed = assertIs<FontPickResult.Failed>(ioResult)
        assertEquals(FontPickFailureReason.ReadFailed, ioFailed.reason)
        assertSame(ioError, ioFailed.cause)
    }

    @Test
    fun rethrowsCancellationExceptionDuringRead() = runTest {
        val cancellation = CancellationException("picker cancelled")
        val thrown = assertFailsWith<CancellationException> {
            readDesktopFontPick(
                selectedFile = File("custom.ttf"),
                isReadableFile = { true },
                readBytes = { throw cancellation },
            )
        }
        assertSame(cancellation, thrown)
    }
}
