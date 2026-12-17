package com.TopMob.bookmt.data.backup

import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.stringPreferencesKey
import com.TopMob.bookmt.core.common.Constants
import com.TopMob.bookmt.data.backup.BackupManager.Companion.BOOKS_ASSET_REGEX
import com.TopMob.bookmt.data.backup.BackupManager.Companion.COVERS_ASSET_REGEX
import com.TopMob.bookmt.data.backup.BackupManager.Companion.DATASTORE_DIR
import com.TopMob.bookmt.data.backup.BackupManager.Companion.DB_ENTRY
import com.TopMob.bookmt.data.backup.BackupManager.Companion.FONTS_ASSET_REGEX
import com.TopMob.bookmt.data.backup.BackupManager.Companion.allowedEntries
import com.TopMob.bookmt.data.backup.BackupManager.Companion.assetEntry
import com.TopMob.bookmt.data.importing.OwnedBookStorage
import com.TopMob.bookmt.data.settings.ReaderSettingsCodec
import com.TopMob.bookmt.data.settings.ReaderSettingsCodec.toReaderSettings
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val MAX_BACKUP_BYTES = 4L * 1024 * 1024 * 1024
private const val MAX_BACKUP_ENTRIES = 100_000

/** Enforce restore limits on uncompressed bytes while still writing the temporary archive. */
internal class BackupZipOutput(
    output: OutputStream,
    private val maxBytes: Long = MAX_BACKUP_BYTES,
    private val maxEntries: Int = MAX_BACKUP_ENTRIES,
) : ZipOutputStream(output) {
    private var bytes = 0L
    private var entries = 0
    private var remaining = 0L

    override fun putNextEntry(entry: ZipEntry) {
        check(entries < maxEntries) { "Too many backup entries" }
        super.putNextEntry(entry)
        remaining = entryLimit(entry.name)
        entries++
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        check(bytes + length <= maxBytes && length <= remaining) { "Backup is too large" }
        super.write(buffer, offset, length)
        bytes += length
        remaining -= length
    }
}

data class BackupPreview(
    val hasDatabase: Boolean,
    val databaseVersion: Int?,
    val bookCount: Int,
    val bookmarkCount: Int,
    val packagedBooks: Int,
    val packagedCovers: Int,
    val packagedFonts: Int,
    val hasSettings: Boolean,
    val totalUnpackedBytes: Long,
    internal val fingerprint: String,
)

internal data class DbInspectionStats(
    val version: Int,
    val bookCount: Int,
    val bookmarkCount: Int,
    val referencedAssets: Set<String>,
)

private const val MAX_SETTINGS_BYTES = 1024L * 1024

private fun entryLimit(name: String): Long = when {
    name.startsWith("$DATASTORE_DIR/") -> MAX_SETTINGS_BYTES
    name.startsWith("covers/") -> 20L * 1024 * 1024
    name.startsWith("fonts/") -> 20L * 1024 * 1024
    name.startsWith("books/") -> 512L * 1024 * 1024
    else -> MAX_BACKUP_BYTES
}

/** Preview only materializes the database. Import runs the same checks while staging the files. */
internal suspend fun readBackupArchive(
    input: InputStream,
    tempDir: File,
    dbInspector: (File) -> DbInspectionStats,
    staging: File? = null,
    filesDir: File? = null,
    stagedEntries: MutableMap<String, String>? = null,
): BackupPreview {
    val seen = mutableSetOf<String>()
    val fingerprint = MessageDigest.getInstance("SHA-256")
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    val context = currentCoroutineContext()
    val dbFile = staging?.let { File(it, DB_ENTRY) } ?: File.createTempFile("backup-inspect-", ".db", tempDir)
    var totalBytes = 0L
    var entries = 0
    try {
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                context.ensureActive()
                val entry = zip.nextEntry ?: break
                check(++entries <= MAX_BACKUP_ENTRIES) { "Too many backup entries" }
                if (entry.isDirectory) {
                    check(zip.read() == -1) { "Directory entry contains data" }
                    continue
                }
                val name = entry.name
                check(name.length <= 255 && (name in allowedEntries || assetEntry(name))) { "Unknown backup entry" }
                check(seen.add(name)) { "Duplicate backup entry: $name" }
                val limit = entryLimit(name)
                val settings = if (name.startsWith("$DATASTORE_DIR/")) Buffer() else null
                val file = if (name == DB_ENTRY) dbFile else staging?.let { File(it, name) }
                file?.parentFile?.mkdirs()
                var size = 0L
                file?.outputStream().use { out ->
                    while (true) {
                        context.ensureActive()
                        val count = zip.read(buffer)
                        if (count < 0) break
                        size += count
                        totalBytes += count
                        check(size <= limit && totalBytes <= MAX_BACKUP_BYTES) { "Backup is too large" }
                        out?.write(buffer, 0, count)
                        settings?.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                }
                if (settings != null) validatePreferences(name, settings, filesDir, file)
                // Include entry boundaries so a provider cannot swap the confirmed contents.
                fingerprint.update(name.toByteArray())
                fingerprint.update(0.toByte())
                val hash = digest.digest()
                fingerprint.update(hash)
                if (stagedEntries != null) {
                    // Reuse the digest already computed for preview validation. Preserve distinct
                    // rows (and their bookmarks) if an older library had identical files.
                    val destination = if (BOOKS_ASSET_REGEX.matches(name)) {
                        val target = "books/" + OwnedBookStorage.fileName(hash, name.substringAfterLast('.'))
                        val local = File(requireNotNull(staging), target)
                        if (local.exists()) name else {
                            check(requireNotNull(file).renameTo(local)) { "Cannot stage book" }
                            target
                        }
                    } else name
                    stagedEntries[name] = destination
                }
                zip.closeEntry()
            }
        }
        val hasSettings = seen.any { it.startsWith("$DATASTORE_DIR/") }
        check(hasSettings || DB_ENTRY in seen) { "No database or settings in backup" }
        val stats = if (DB_ENTRY in seen) dbInspector(dbFile) else null
        val books = seen.filterTo(mutableSetOf(), BOOKS_ASSET_REGEX::matches)
        val covers = seen.filterTo(mutableSetOf(), COVERS_ASSET_REGEX::matches)
        check(stats?.referencedAssets.orEmpty() == books + covers) { "Missing or unreferenced book or cover" }
        return BackupPreview(
            hasDatabase = stats != null,
            databaseVersion = stats?.version,
            bookCount = stats?.bookCount ?: 0,
            bookmarkCount = stats?.bookmarkCount ?: 0,
            packagedBooks = books.size,
            packagedCovers = covers.size,
            packagedFonts = seen.count(FONTS_ASSET_REGEX::matches),
            hasSettings = hasSettings,
            totalUnpackedBytes = totalBytes,
            fingerprint = fingerprint.digest().joinToString("") { "%02x".format(it) },
        )
    } finally {
        if (staging == null) {
            dbFile.delete()
            for (suffix in listOf("-wal", "-shm", "-journal")) File(dbFile.path + suffix).delete()
        }
    }
}

private suspend fun validatePreferences(name: String, data: Buffer, filesDir: File?, staged: File?) {
    val hadBytes = data.size > 0
    val prefs = PreferencesSerializer.readFrom(data)
    // Protobuf can skip unknown fields and return an empty map for unrelated input.
    // DataStore serializes an actually empty map as a zero-byte file.
    check(!hadBytes || prefs.asMap().isNotEmpty()) { "Unrecognized preferences data" }
    if (name == "$DATASTORE_DIR/${Constants.APP_SETTINGS_DATASTORE_NAME}.preferences_pb") {
        prefs[stringPreferencesKey("language")]?.let { check(it.length <= 128) }
    } else {
        ReaderSettingsCodec.needsMigration(prefs)
        val font = prefs.toReaderSettings().customFontPath ?: return
        val file = File(font)
        check(file.parentFile?.name == "fonts" && FONTS_ASSET_REGEX.matches("fonts/${file.name}")) { "Invalid font path" }
        // Android profiles can have different absolute directories on the destination phone.
        if (staged != null && filesDir != null) {
            val local = File(File(filesDir, "fonts"), file.name).absolutePath
            if (font != local) {
                val updated = prefs.toMutablePreferences()
                updated[stringPreferencesKey("custom_font_path")] = local
                val output = Buffer()
                PreferencesSerializer.writeTo(updated, output)
                staged.writeBytes(output.readByteArray())
            }
        }
    }
}
