package com.TopMob.bookmt.data.tts

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class VoiceFileInstallerTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file(name: String) = File(folder.root, name)
    private val files = linkedMapOf("a" to 4L, "b" to 6L)

    @Test fun lowSpaceIsDetectedBeforeAnyFileIsReplaced() {
        file(".ready").writeText("old")
        file("a").writeText("xx")
        file("b.part").writeText("abandoned")
        assertThrows(IOException::class.java) {
            installVoiceFiles(folder.root, "new", files, { 7L }, { _, _ -> error("unexpected write") }) {
                error("unexpected read")
            }
        }
        assertEquals("old", file(".ready").readText())
        assertEquals("xx", file("a").readText())
        assertFalse(file("b.part").exists())
    }

    @Test fun preallocatedLengthDoesNotHideAnIncompleteCopy() {
        assertThrows(IOException::class.java) {
            installVoiceFiles(folder.root, "new", files, { 10L }, { _, size ->
                java.io.RandomAccessFile(file("a.part"), "rw").use { it.setLength(size) }
            }) { "x".byteInputStream() }
        }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun repairsOnlyIncompleteFilesAndReusesVerifiedRevision() {
        file(".ready").writeText("same")
        file("a").writeText("kept")
        file("b").writeText("short")
        val reads = mutableListOf<String>()
        repeat(2) {
            installVoiceFiles(folder.root, "same", files, { throw IOException() }, { _, _ -> throw IOException() }) {
                reads += it
                "repair".byteInputStream()
            }
        }
        assertEquals(listOf("b"), reads)
        assertEquals("kept", file("a").readText())
        assertEquals("repair", file("b").readText())
    }

    @Test fun failedUpgradeDoesNotMarkMixedFilesAsReadyAndRetrySucceeds() {
        file(".ready").writeText("old")
        file("a").writeText("1234")
        file("b").writeText("123456")
        assertThrows(IOException::class.java) {
            installVoiceFiles(folder.root, "v2", files, { 6L }, { _, _ -> }) {
                if (it == "b") throw IOException()
                "abcd".byteInputStream()
            }
        }
        assertFalse(file(".ready").exists())
        assertFalse(file("b.part").exists())
        installVoiceFiles(folder.root, "v2", files, { 6L }, { _, _ -> }) {
            (if (it == "a") "abcd" else "abcdef").byteInputStream()
        }
        assertEquals("v2", file(".ready").readText())
        assertEquals("abcdef", file("b").readText())
    }
}
