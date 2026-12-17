package com.TopMob.bookmt.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import com.TopMob.bookmt.core.common.Constants
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.data.local.BookMTDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import android.database.sqlite.SQLiteDatabase
import javax.inject.Inject

/**
 * Exports and restores the user's library (Room database) and preferences (DataStore files) as a
 * single ZIP, so statistics, bookmarks and settings survive a phone change.
 *
 * Restore overwrites the live data files and therefore requires an app restart — the caller is
 * expected to relaunch the process after a successful [import].
 */
class BackupManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val database: BookMTDatabase,
    private val dispatchers: DispatcherProvider,
) {

    /** Writes a backup ZIP to [target]. */
    suspend fun export(target: Uri): Result<Unit> = withContext(dispatchers.io) {
        runCatching {
            val snapshotFile = File.createTempFile("library-backup-", ".db", context.cacheDir)
            val archiveFile = File(snapshotFile.path + ".zip")
            try {
                database.snapshot(snapshotFile)
                // Validate and package every source before replacing a user-selected backup file.
                BackupZipOutput(archiveFile.outputStream().buffered()).use { zip ->
                    SQLiteDatabase.openDatabase(snapshotFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { snapshot ->
                        snapshot.rawQuery("SELECT id, uri, format, cover_image_path FROM books", null).use { cursor ->
                            while (cursor.moveToNext()) {
                                val id = cursor.getLong(0)
                                val entry = "books/$id.${cursor.getString(2).lowercase().filter { it in 'a'..'z' || it in '0'..'9' }}"
                                val uri = Uri.parse(cursor.getString(1))
                                zip.putNextEntry(ZipEntry(entry))
                                val stream = context.contentResolver.openInputStream(uri)
                                    ?: error("Cannot back up book #$id: source is unavailable")
                                stream.use { it.copyTo(zip) }
                                zip.closeEntry()
                                snapshot.execSQL("UPDATE books SET uri=? WHERE id=?", arrayOf<Any?>("bookmt-backup://$entry", id))
                                if (!cursor.isNull(3)) {
                                    val cover = File(cursor.getString(3))
                                    if (cover.isFile) {
                                        val coverEntry = "covers/$id.img"
                                        zip.putFile(coverEntry, cover)
                                        snapshot.execSQL("UPDATE books SET cover_image_path=? WHERE id=?", arrayOf<Any?>("bookmt-backup://$coverEntry", id))
                                    } else {
                                        snapshot.execSQL("UPDATE books SET cover_image_path=NULL WHERE id=?", arrayOf(id))
                                    }
                                }
                            }
                        }
                    }
                    zip.putFile(DB_ENTRY, snapshotFile)
                    dataStoreFiles().forEach { (entryName, file) -> zip.putFile(entryName, file) }
                    File(context.filesDir, "fonts").listFiles()?.filter { it.isFile && assetEntry("fonts/${it.name}") }
                        ?.forEach { zip.putFile("fonts/${it.name}", it) }
                }
                val output = context.contentResolver.openOutputStream(target)
                    ?: error("Cannot open output stream")
                output.use { destination -> archiveFile.inputStream().use { it.copyTo(destination) } }
            } finally { snapshotFile.delete(); archiveFile.delete() }
            Unit
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    /** Recheck the selected archive before publishing it for the next startup. */
    suspend fun import(source: Uri, expected: BackupPreview? = null): Result<Unit> = withContext(dispatchers.io) {
        restoreMutex.withLock {
            runCatching {
                val staging = File(context.filesDir, "restore-staging")
                try {
                    check(!staging.exists() || staging.deleteRecursively())
                    check(staging.mkdirs()) { "Cannot create restore staging directory" }
                    val entries = linkedMapOf<String, String>()
                    val preview = readBackup(source, staging, entries)
                    check(expected == null || preview == expected) { "Backup changed after preview" }
                    if (preview.hasDatabase) rewriteAssetPaths(File(staging, DB_ENTRY), entries)
                    File(staging, READY).writeText(entries.values.joinToString("\n"))
                    currentCoroutineContext().ensureActive()
                    val pending = File(context.filesDir, PENDING_DIR)
                    check(!pending.exists()) { "A restore is already pending. Restart the app first." }
                    check(staging.renameTo(pending)) { "Cannot stage backup for restart" }
                } finally {
                    if (staging.exists()) staging.deleteRecursively()
                }
                Unit
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    suspend fun inspect(source: Uri): Result<BackupPreview> = withContext(dispatchers.io) {
        runCatching { readBackup(source, null) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    private suspend fun readBackup(
        source: Uri, staging: File?, entries: MutableMap<String, String>? = null,
    ): BackupPreview {
        val input = context.contentResolver.openInputStream(source) ?: error("Cannot open input stream")
        return input.use {
            readBackupArchive(it, context.cacheDir, ::inspectDatabaseFile, staging, context.filesDir, entries)
        }
    }

    private fun rewriteAssetPaths(file: File, entries: Map<String, String>) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.beginTransaction()
            try {
                db.rawQuery("SELECT id, uri, cover_image_path FROM books", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        val uri = cursor.getString(1)
                        val cover = cursor.getString(2)
                        if (uri.startsWith(ASSET_PREFIX)) {
                            val book = File(context.filesDir, entries.getValue(uri.removePrefix(ASSET_PREFIX)))
                            db.execSQL("UPDATE books SET uri=? WHERE id=?", arrayOf<Any>(Uri.fromFile(book).toString(), id))
                        }
                        if (cover?.startsWith(ASSET_PREFIX) == true) {
                            val image = File(context.filesDir, cover.removePrefix(ASSET_PREFIX))
                            db.execSQL("UPDATE books SET cover_image_path=? WHERE id=?", arrayOf<Any>(image.absolutePath, id))
                        }
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun inspectDatabaseFile(dbFile: File): DbInspectionStats {
        // This is always a disposable preview or staging copy. Never open the live database here.
        val stats = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            check(db.version in 1..VALID_IDENTITY_HASHES.size) { "Unsupported backup database version" }
            db.rawQuery("SELECT name FROM sqlite_master WHERE type IN ('trigger','view') OR " +
                "(type='table' AND name NOT IN ('books','bookmarks','room_master_table','android_metadata'," +
                "'sqlite_sequence') AND name NOT LIKE 'sqlite_stat%') LIMIT 1", null).use {
                check(!it.moveToFirst()) { "Unexpected database objects" }
            }
            db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == VALID_IDENTITY_HASHES[db.version - 1]) {
                    "This is not a compatible BookMT backup"
                }
            }
            db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "ok") { "Corrupt backup database" }
            }
            db.rawQuery("PRAGMA foreign_key_check", null).use {
                check(!it.moveToFirst()) { "Broken bookmark references" }
            }
            val bookCount = db.rawQuery("SELECT COUNT(*) FROM books", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
            val bookmarkCount = db.rawQuery("SELECT COUNT(*) FROM bookmarks", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
            val referenced = mutableSetOf<String>()
            db.rawQuery("SELECT id, uri, cover_image_path FROM books", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val value = cursor.getString(1)
                    if (value.startsWith(ASSET_PREFIX)) {
                        val relative = value.removePrefix(ASSET_PREFIX)
                        check(BOOKS_ASSET_REGEX.matches(relative) && relative.startsWith("books/$id.")) {
                            "Invalid book reference"
                        }
                        referenced += relative
                    } else {
                        // Early backups stored document-provider URIs or local copies directly.
                        val uri = Uri.parse(value)
                        check((uri.scheme == "content" && !uri.authority.isNullOrBlank()) ||
                            (uri.scheme == "file" && isOwnedPath(uri.path, "books"))) { "Invalid book path" }
                    }
                    val cover = cursor.getString(2)
                    if (cover?.startsWith(ASSET_PREFIX) == true) {
                        val relative = cover.removePrefix(ASSET_PREFIX)
                        check(relative == "covers/$id.img") { "Invalid cover reference" }
                        referenced += relative
                    } else {
                        check(cover.isNullOrBlank() || isOwnedPath(cover, "covers")) { "Invalid cover path" }
                    }
                }
            }
            // An identity hash alone says nothing about the actual tables. Force Room to verify
            // the schema and run any migrations here, before replacing the user's working copy.
            db.execSQL("DROP TABLE room_master_table")
            DbInspectionStats(
                version = db.version,
                bookCount = bookCount,
                bookmarkCount = bookmarkCount,
                referencedAssets = referenced,
            )
        }
        val disposable = Room.databaseBuilder(context.applicationContext, BookMTDatabase::class.java, dbFile.absolutePath)
            .addMigrations(BookMTDatabase.MIGRATION_1_2, BookMTDatabase.MIGRATION_2_3, BookMTDatabase.MIGRATION_3_4)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            disposable.openHelper.writableDatabase
        } finally {
            disposable.close()
        }
        return stats
    }

    private fun isOwnedPath(path: String?, directory: String): Boolean =
        path != null && File(path).canonicalFile.parentFile == File(context.filesDir, directory).canonicalFile

    private fun dataStoreFiles(): List<Pair<String, File>> {
        val dir = File(context.filesDir, "datastore")
        return listOf(
            Constants.SETTINGS_DATASTORE_NAME,
            Constants.APP_SETTINGS_DATASTORE_NAME,
        ).map { name -> "$DATASTORE_DIR/$name.preferences_pb" to File(dir, "$name.preferences_pb") }
            .filter { it.second.exists() }
    }

    private fun ZipOutputStream.putFile(entryName: String, file: File) {
        putNextEntry(ZipEntry(entryName))
        file.inputStream().use { it.copyTo(this) }
        closeEntry()
    }

    companion object {
        const val DB_ENTRY = "database/bookmt.db"
        const val DATASTORE_DIR = "datastore"
        private const val PENDING_DIR = "pending-restore"
        private const val JOURNAL = "restore-transaction"
        private const val READY = "ready"
        private val ownedBook = Regex("books/[a-f0-9]{64}\\.[a-z0-9]+")

        private val VALID_IDENTITY_HASHES = listOf(
            "aa0f6cfc7351c57ed761785a142e4a00",
            "e235dd67b0a52228c8e513074e295a72",
            "7b7f1e18ec37febebc293fd51bdc8bca",
            "3c59ddf71c72c97568a780ae409f55df",
        )
        private val restoreMutex = Mutex()
        private const val ASSET_PREFIX = "bookmt-backup://"
        internal val allowedEntries = setOf(
            DB_ENTRY,
            "$DATASTORE_DIR/${Constants.SETTINGS_DATASTORE_NAME}.preferences_pb",
            "$DATASTORE_DIR/${Constants.APP_SETTINGS_DATASTORE_NAME}.preferences_pb",
        )

        internal val BOOKS_ASSET_REGEX = Regex("books/[0-9]+\\.[a-z0-9]+")
        internal val COVERS_ASSET_REGEX = Regex("covers/[0-9]+\\.img")
        internal val FONTS_ASSET_REGEX = Regex("fonts/[a-zA-Z0-9-]+\\.(ttf|otf)")

        internal fun assetEntry(name: String): Boolean =
            BOOKS_ASSET_REGEX.matches(name) ||
                COVERS_ASSET_REGEX.matches(name) ||
                FONTS_ASSET_REGEX.matches(name)

        // The archive accepts only numeric book IDs. Hash names are generated locally.
        private fun installable(entry: String) =
            entry in allowedEntries || assetEntry(entry) || ownedBook.matches(entry)

        internal fun needsRestore(context: Context) =
            File(context.filesDir, PENDING_DIR).exists() || File(context.filesDir, JOURNAL).exists()

        /** Returns false after a safe rollback. An unsuccessful rollback must block library access. */
        fun applyPendingRestore(context: Context): Boolean {
            val pending = File(context.filesDir, PENDING_DIR)
            val transaction = RestoreTransaction(File(context.filesDir, JOURNAL)) { entry ->
                when (entry) {
                    DB_ENTRY -> context.getDatabasePath(Constants.DATABASE_NAME)
                    "$DB_ENTRY-wal" -> File(context.getDatabasePath(Constants.DATABASE_NAME).path + "-wal")
                    "$DB_ENTRY-shm" -> File(context.getDatabasePath(Constants.DATABASE_NAME).path + "-shm")
                    "$DB_ENTRY-journal" -> File(context.getDatabasePath(Constants.DATABASE_NAME).path + "-journal")
                    else -> {
                        require(installable(entry)) { "Invalid restore journal entry" }
                        File(context.filesDir, entry)
                    }
                }
            }
            // Failure to recover is fatal: opening a partially restored database is unsafe.
            if (!transaction.recover()) {
                if (!pending.isDirectory) return true
                val ready = File(pending, READY)
                // Consume permission before touching live files. Interrupted or legacy attempts
                // without a fresh confirmation must never overwrite edits on a later launch.
                if (!ready.isFile) {
                    pending.deleteRecursively()
                    return false
                }
                try {
                    val entries = ready.readLines()
                    check(ready.delete()) { "Cannot consume restore confirmation" }
                    check(DB_ENTRY in entries || entries.any { it in allowedEntries })
                    val replacements = linkedMapOf<String, File?>()
                    for (entry in entries) {
                        check(installable(entry) && entry !in replacements)
                        val source = File(pending, entry)
                        check(source.isFile) { "Missing staged file" }
                        replacements[entry] = source
                    }
                    if (DB_ENTRY in replacements) {
                        replacements["$DB_ENTRY-wal"] = null
                        replacements["$DB_ENTRY-shm"] = null
                        replacements["$DB_ENTRY-journal"] = null
                    }
                    transaction.install(replacements)
                } catch (error: Exception) {
                    transaction.recover()
                    check(!ready.exists() || ready.delete()) { "Cannot cancel restore" }
                    pending.deleteRecursively()
                    android.util.Log.e("BackupManager", "Restore rolled back", error)
                    return false
                }
            }
            // Older backups can contain only settings or external book URIs. Never infer orphaned
            // books from missing ZIP entries; their current files may still be referenced by the DB.
            com.TopMob.bookmt.data.settings.AppSettingsDataStore.invalidateLanguageCache(context)
            com.TopMob.bookmt.data.settings.AppearanceLaunchCache.invalidate(context)
            if (!pending.exists() || pending.deleteRecursively()) transaction.finish()
            return true
        }
    }
}
