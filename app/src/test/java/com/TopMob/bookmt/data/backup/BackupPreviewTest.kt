package com.TopMob.bookmt.data.backup

import com.TopMob.bookmt.core.common.Constants
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupPreviewTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun inspect(input: ByteArrayInputStream, tempDir: java.io.File, dbInspector: (java.io.File) -> DbInspectionStats) =
        runBlocking { readBackupArchive(input, tempDir, dbInspector) }

    private fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `valid full backup returns exact counts and unpacked size`() {
        val bytes = zipBytes(
            BackupManager.DB_ENTRY to ByteArray(500),
            "books/1.fb2" to ByteArray(1000),
            "books/2.epub" to ByteArray(2000),
            "covers/1.img" to ByteArray(300),
            "fonts/custom.ttf" to ByteArray(400),
            "${BackupManager.DATASTORE_DIR}/${Constants.SETTINGS_DATASTORE_NAME}.preferences_pb" to ByteArray(0),
        )
        val preview = inspect(
            input = ByteArrayInputStream(bytes),
            tempDir = tempFolder.root,
            dbInspector = {
                DbInspectionStats(
                    version = 4,
                    bookCount = 2,
                    bookmarkCount = 7,
                    referencedAssets = setOf("books/1.fb2", "books/2.epub", "covers/1.img"),
                )
            },
        )
        assertTrue(preview.hasDatabase)
        assertEquals(4, preview.databaseVersion)
        assertEquals(2, preview.bookCount)
        assertEquals(7, preview.bookmarkCount)
        assertEquals(2, preview.packagedBooks)
        assertEquals(1, preview.packagedCovers)
        assertEquals(1, preview.packagedFonts)
        assertTrue(preview.hasSettings)
        assertEquals(4200L, preview.totalUnpackedBytes)
    }

    @Test
    fun stagedBooksUseImportNamesWithoutMergingExistingRecords() = runBlocking {
        val content = "abc".toByteArray()
        val bytes = zipBytes(
            BackupManager.DB_ENTRY to ByteArray(1),
            "books/1.txt" to content,
            "books/2.txt" to content,
        )
        val staging = tempFolder.newFolder()
        val entries = linkedMapOf<String, String>()
        val inspector = { _: java.io.File ->
            DbInspectionStats(4, 2, 0, setOf("books/1.txt", "books/2.txt"))
        }
        val preview = readBackupArchive(ByteArrayInputStream(bytes), tempFolder.root, inspector)
        val restored = readBackupArchive(ByteArrayInputStream(bytes), tempFolder.root, inspector,
            staging = staging, stagedEntries = entries)
        assertEquals(preview, restored)
        val hashPath = "books/ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad.txt"
        assertEquals(hashPath, entries["books/1.txt"])
        assertEquals("books/2.txt", entries["books/2.txt"])
        assertEquals("abc", staging.resolve(hashPath).readText())
        assertEquals("abc", staging.resolve("books/2.txt").readText())
    }

    @Test
    fun `settings-only backup succeeds cleanly`() {
        val bytes = zipBytes(
            "${BackupManager.DATASTORE_DIR}/${Constants.APP_SETTINGS_DATASTORE_NAME}.preferences_pb" to ByteArray(0),
        )
        val preview = inspect(
            input = ByteArrayInputStream(bytes),
            tempDir = tempFolder.root,
            dbInspector = { error("Should not inspect DB") },
        )
        assertFalse(preview.hasDatabase)
        assertNull(preview.databaseVersion)
        assertEquals(0, preview.bookCount)
        assertTrue(preview.hasSettings)
        assertEquals(0L, preview.totalUnpackedBytes)
    }

    @Test
    fun `rejects unknown path traversal entry`() {
        val bytes = zipBytes("books/../evil.fb2" to ByteArray(10))
        assertThrows(IllegalStateException::class.java) {
            inspect(
                input = ByteArrayInputStream(bytes),
                tempDir = tempFolder.root,
                dbInspector = { error("Should not run") },
            )
        }
    }

    @Test
    fun `rejects duplicate entries`() {
        val raw = zipBytes(
            "books/1.fb2" to ByteArray(10),
            "books/2.fb2" to ByteArray(10),
        )
        // ZipOutputStream refuses to emit two identical names, so patch the second local header name.
        val text = String(raw, Charsets.ISO_8859_1).replace("books/2.fb2", "books/1.fb2")
        val duplicateZip = text.toByteArray(Charsets.ISO_8859_1)
        assertThrows(IllegalStateException::class.java) {
            inspect(
                input = ByteArrayInputStream(duplicateZip),
                tempDir = tempFolder.root,
                dbInspector = { error("Should not run") },
            )
        }
    }

    @Test
    fun `rejects missing referenced asset`() {
        val bytes = zipBytes(BackupManager.DB_ENTRY to ByteArray(200))
        assertThrows(IllegalStateException::class.java) {
            inspect(
                input = ByteArrayInputStream(bytes),
                tempDir = tempFolder.root,
                dbInspector = {
                    DbInspectionStats(
                        version = 4,
                        bookCount = 1,
                        bookmarkCount = 0,
                        referencedAssets = setOf("books/1.fb2"),
                    )
                },
            )
        }
    }

    @Test
    fun `rejects empty archive`() {
        val bytes = zipBytes()
        assertThrows(IllegalStateException::class.java) {
            inspect(
                input = ByteArrayInputStream(bytes),
                tempDir = tempFolder.root,
                dbInspector = { error("Should not run") },
            )
        }
    }

    @Test fun rejectsDirectoryDataAndUnreferencedFiles() {
        val settings = "datastore/${Constants.SETTINGS_DATASTORE_NAME}.preferences_pb" to byteArrayOf()
        for (extra in listOf("books/" to ByteArray(100), "books/1.txt" to byteArrayOf(1))) {
            assertThrows(IllegalStateException::class.java) {
                inspect(zipBytes(settings, extra).inputStream(), tempFolder.root) { error("unexpected DB") }
            }
        }
        assertTrue(tempFolder.root.listFiles()!!.isEmpty())
    }

    @Test fun rejectsInvalidPreferencesBeforeRestore() {
        val settings = "datastore/${Constants.SETTINGS_DATASTORE_NAME}.preferences_pb"
        for (data in listOf("damaged".toByteArray(), ByteArray(1024 * 1024 + 1))) {
            assertThrows(Exception::class.java) {
                inspect(zipBytes(settings to data).inputStream(), tempFolder.root) { error("unexpected DB") }
            }
        }
    }

    @Test fun equalSizeWithDifferentContentsChangesFingerprint() {
        fun preview(byte: Byte) = inspect(zipBytes(BackupManager.DB_ENTRY to byteArrayOf(byte)).inputStream(), tempFolder.root) {
            DbInspectionStats(4, 0, 0, emptySet())
        }
        assertEquals(preview(1), preview(1))
        assertFalse(preview(1) == preview(2))
    }
}
