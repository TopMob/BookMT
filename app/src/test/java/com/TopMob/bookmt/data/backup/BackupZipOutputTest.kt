package com.TopMob.bookmt.data.backup

import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry

class BackupZipOutputTest {
    @Test fun limitsApplyAcrossEntriesBeforeCompression() {
        BackupZipOutput(ByteArrayOutputStream(), maxBytes = 10, maxEntries = 2).use { zip ->
            zip.putNextEntry(ZipEntry("one"))
            zip.write(ByteArray(5))
            zip.putNextEntry(ZipEntry("two"))
            zip.write(ByteArray(5))
            assertThrows(IllegalStateException::class.java) { zip.write(ByteArray(1)) }
            assertThrows(IllegalStateException::class.java) { zip.putNextEntry(ZipEntry("three")) }
        }
    }
}
