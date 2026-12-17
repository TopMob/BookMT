package com.TopMob.bookmt

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import okio.Buffer
import androidx.test.platform.app.InstrumentationRegistry
import com.TopMob.bookmt.core.common.Constants
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.data.backup.BackupManager
import com.TopMob.bookmt.data.backup.snapshot
import com.TopMob.bookmt.data.local.BookMTDatabase
import com.TopMob.bookmt.data.mapper.toEntity
import com.TopMob.bookmt.data.parser.BookParserFactory
import com.TopMob.bookmt.data.parser.TxtBookParser
import com.TopMob.bookmt.data.repository.BookRepositoryImpl
import com.TopMob.bookmt.core.common.Resource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupRestoreTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: BookMTDatabase
    private lateinit var manager: BackupManager
    private lateinit var dispatchers: DispatcherProvider
    private val entry = "datastore/${Constants.SETTINGS_DATASTORE_NAME}.preferences_pb"

    @Before fun setUp() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(app.cacheDir, "backup-test-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(app) {
            override fun getFilesDir(): File = root
            override fun getDatabasePath(name: String): File = File(root, "db/$name")
        }
        database = Room.inMemoryDatabaseBuilder(app, BookMTDatabase::class.java).build()
        dispatchers = object : DispatcherProvider {
            override val main = Dispatchers.Main
            override val io = Dispatchers.IO
            override val default = Dispatchers.Default
        }
        manager = BackupManager(context, database, dispatchers)
    }

    @After fun tearDown() { database.close(); root.deleteRecursively() }

    private suspend fun settings(theme: String = "NIGHT"): ByteArray {
        val data = Buffer()
        PreferencesSerializer.writeTo(mutablePreferencesOf(stringPreferencesKey("theme") to theme), data)
        return data.readByteArray()
    }

    private fun backup(name: String, bytes: ByteArray): Uri {
        val file = File(root, "source.zip")
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry(name)); it.write(bytes); it.closeEntry()
        }
        return Uri.fromFile(file)
    }

    @Test fun restoreDoesNotTouchLivePreferencesUntilNextStartup() = runBlocking {
        val prefs = File(root, entry).apply { parentFile!!.mkdirs(); writeText("old") }
        assertTrue(manager.import(backup(entry, settings())).isSuccess)
        assertEquals("old", prefs.readText())
        BackupManager.applyPendingRestore(context)
        assertArrayEquals(settings(), prefs.readBytes())
        assertFalse(File(root, "pending-restore").exists())
    }

    @Test fun restoreInvalidatesDerivedAppearanceBeforeNextLaunch() = runBlocking {
        com.TopMob.bookmt.data.settings.AppearanceLaunchCache.write(context,
            com.TopMob.bookmt.domain.model.AppearanceSettings(appTheme = com.TopMob.bookmt.domain.model.AppThemeMode.BLACK))
        assertTrue(manager.import(backup(entry, settings())).isSuccess)
        BackupManager.applyPendingRestore(context)
        // The launch cache is derived data; stale pre-restore colors must not win over restored preferences.
        assertFalse(context.getSharedPreferences("appearance_launch_cache", Context.MODE_PRIVATE).contains("app"))
    }

    @Test fun rejectsTraversalWithoutReplacingExistingData() = runBlocking {
        val prefs = File(root, entry).apply { parentFile!!.mkdirs(); writeText("old") }
        assertTrue(manager.import(backup("datastore/../escaped", "bad".toByteArray())).isFailure)
        assertEquals("old", prefs.readText())
        assertFalse(File(root, "escaped").exists())
        assertFalse(File(root, "pending-restore").exists())
    }

    @Test fun settingsOnlyRestorePreservesOwnedBooksAndCovers() = runBlocking {
        val book = File(root, "books/existing.txt").apply { parentFile!!.mkdirs(); writeText("owned book") }
        val cover = File(root, "covers/existing.img").apply { parentFile!!.mkdirs(); writeText("owned cover") }
        assertTrue(manager.import(backup(entry, settings())).isSuccess)
        BackupManager.applyPendingRestore(context)
        assertEquals("owned book", book.readText())
        assertEquals("owned cover", cover.readText())
        assertFalse(File(root, "pending-restore").exists())
    }

    @Test fun unavailableBookMakesExportFailInsteadOfReportingPortableSuccess() = runBlocking {
        database.bookDao().insert(com.TopMob.bookmt.domain.model.Book(
            uri = Uri.fromFile(File(root, "missing.txt")).toString(), title = "Missing book",
            format = com.TopMob.bookmt.domain.model.BookFormat.TXT).toEntity())
        val existingBackup = File(root, "incomplete.zip").apply { writeText("previous backup") }
        assertTrue(manager.export(Uri.fromFile(existingBackup)).isFailure)
        assertEquals("previous backup", existingBackup.readText())
    }

    @Test fun failedRestoreCannotOverwriteLaterEditsWithoutNewConfirmation() = runBlocking {
        val obstruction = File(root, "datastore").apply { writeText("keep this file") }
        val book = File(root, "books/existing.txt").apply { parentFile!!.mkdirs(); writeText("owned book") }
        assertTrue(manager.import(backup(entry, settings())).isSuccess)
        assertFalse(BackupManager.applyPendingRestore(context))
        assertEquals("keep this file", obstruction.readText())
        assertFalse(BackupManager.needsRestore(context))
        assertEquals("owned book", book.readText())
        assertTrue(obstruction.delete())
        val prefs = File(root, entry).apply { parentFile!!.mkdirs(); writeBytes(settings("DAY")) }
        assertTrue(BackupManager.applyPendingRestore(context))
        assertArrayEquals(settings("DAY"), prefs.readBytes())
        manager.import(Uri.fromFile(File(root, "source.zip"))).getOrThrow()
        assertTrue(BackupManager.applyPendingRestore(context))
        assertArrayEquals(settings(), File(root, entry).readBytes())
        assertFalse(File(root, "pending-restore").exists())
        assertEquals("owned book", book.readText())
    }

    @Test fun interruptedRestoreDoesNotReplayUnconfirmedFiles() = runBlocking {
        val prefs = File(root, entry).apply { parentFile!!.mkdirs(); writeBytes(settings("DAY")) }
        manager.import(backup(entry, settings())).getOrThrow()
        assertTrue(File(root, "pending-restore/ready").delete())
        assertFalse(BackupManager.applyPendingRestore(context))
        assertArrayEquals(settings("DAY"), prefs.readBytes())
        assertFalse(BackupManager.needsRestore(context))
    }

    @Test fun rejectsCorruptDatabaseBeforeStagingRestore() = runBlocking {
        assertTrue(manager.import(backup(BackupManager.DB_ENTRY, "not sqlite".toByteArray())).isFailure)
        assertFalse(File(root, "pending-restore").exists())
        assertFalse(context.getDatabasePath(Constants.DATABASE_NAME).exists())
    }

    @Test fun changedArchiveAndInvalidSettingsAreNeverStaged() = runBlocking {
        val preview = manager.inspect(backup(entry, settings("NIGHT"))).getOrThrow()
        assertTrue(manager.import(backup(entry, settings("BLACK")), preview).isFailure)
        assertTrue(manager.import(backup(entry, "broken".toByteArray())).isFailure)
        val invalid = Buffer()
        PreferencesSerializer.writeTo(mutablePreferencesOf(stringPreferencesKey("font_size_sp") to "bad"), invalid)
        assertTrue(manager.import(backup(entry, invalid.readByteArray())).isFailure)
        assertFalse(File(root, "pending-restore").exists())
        assertFalse(File(root, "restore-staging").exists())
    }

    @Test fun rejectsSchemaMismatchEvenWithOriginalIdentityHash() = runBlocking {
        val dbFile = File(root, "wrong.db")
        database.snapshot(dbFile)
        android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.path, null, 0).use {
            it.execSQL("DROP TABLE bookmarks")
            it.execSQL("CREATE TABLE bookmarks(id INTEGER PRIMARY KEY)")
        }
        val source = backup(BackupManager.DB_ENTRY, dbFile.readBytes())
        assertTrue(manager.inspect(source).isFailure)
        assertTrue(manager.import(source).isFailure)
        assertFalse(File(root, "pending-restore").exists())
    }

    @Test fun refusesNonBookPrivateFileAndKeepsPreviousPendingRestore() = runBlocking {
        val dbFile = File(root, "private.db")
        database.bookDao().insert(com.TopMob.bookmt.domain.model.Book(
            uri = Uri.fromFile(File(root, entry)).toString(), title = "Invalid").toEntity())
        database.snapshot(dbFile)
        assertTrue(manager.import(backup(BackupManager.DB_ENTRY, dbFile.readBytes())).isFailure)
        manager.import(backup(entry, settings())).getOrThrow()
        assertTrue(manager.import(backup(entry, settings("DAY"))).isFailure)
        BackupManager.applyPendingRestore(context)
        assertArrayEquals(settings(), File(root, entry).readBytes())
    }

    @Test fun restoresLegacyDatabasesWithDocumentUrisBeforePublishing() = runBlocking {
        for (version in 1..3) {
            val schema = InstrumentationRegistry.getInstrumentation().context.assets
                .open("com.TopMob.bookmt.data.local.BookMTDatabase/$version.json").bufferedReader().use {
                    org.json.JSONObject(it.readText()).getJSONObject("database")
                }
            val file = File(root, "legacy-$version.db")
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    fun execute(sql: String) = db.execSQL(sql.replace("$" + "{TABLE_NAME}", entity.getString("tableName")))
                    execute(entity.getString("createSql"))
                    val indices = entity.getJSONArray("indices")
                    for (j in 0 until indices.length()) execute(indices.getJSONObject(j).getString("createSql"))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                db.insertOrThrow("books", null, android.content.ContentValues().apply {
                    put("id", 41)
                    put("uri", "content://documents/legacy.fb2")
                    put("title", "Legacy")
                    put("format", "FB2")
                    put("progress_percent", 0.5)
                    put("last_read_position", 42)
                    put("last_read_timestamp", 55)
                    put("added_timestamp", 10)
                    put("tags", "")
                    if (version >= 2) {
                        put("file_size", 100)
                        put("total_reading_time_ms", 50)
                    }
                })
                db.version = version
            }
            val source = backup(BackupManager.DB_ENTRY, file.readBytes())
            val preview = manager.inspect(source).getOrThrow()
            assertEquals(version, preview.databaseVersion)
            manager.import(source, preview).getOrThrow()
            BackupManager.applyPendingRestore(context)
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(Constants.DATABASE_NAME).path,
                null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { restored ->
                assertEquals(4, restored.version)
                restored.rawQuery("SELECT last_read_position FROM books WHERE id = 41", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(42, it.getInt(0))
                }
            }
        }
    }

    @Test fun portableSchemaFourBackupRetainsBothPositionsAndAnnotationAnchors() = runBlocking {
        val source = File(root, "original.txt").apply { writeText("Текст переносимой книги") }
        val anchor = com.TopMob.bookmt.domain.model.TextAnchor("chapter:0", 8, "Текст ", "книги").encode()
        val book = com.TopMob.bookmt.domain.model.Book(uri = Uri.fromFile(source).toString(), title = "Книга",
            format = com.TopMob.bookmt.domain.model.BookFormat.TXT, lastReadPosition = 8, positionAnchor = anchor,
            listeningPosition = 12, listeningAnchor = anchor, contentRevision = 2, series = "Серия", seriesNumber = 3)
        val id = database.bookDao().insert(book.toEntity())
        database.bookmarkDao().insert(
            com.TopMob.bookmt.domain.model.Bookmark(bookId = id, type = com.TopMob.bookmt.domain.model.BookmarkType.NOTE,
                position = 8, endPosition = 12, note = "Заметка", startAnchor = anchor, endAnchor = anchor).toEntity()
        )
        val archive = Uri.fromFile(File(root, "portable.zip"))
        assertTrue(manager.export(archive).isSuccess)
        val preview = manager.inspect(archive).getOrThrow()
        manager.import(archive, preview).getOrThrow()
        BackupManager.applyPendingRestore(context)
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(Constants.DATABASE_NAME).path, null,
            android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { restored ->
            assertEquals(4, restored.version)
            restored.rawQuery("SELECT uri,last_read_position,listening_position,position_anchor,listening_anchor,series,series_number FROM books WHERE id=?", arrayOf(id.toString())).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(8, cursor.getInt(1)); assertEquals(12, cursor.getInt(2)); assertEquals(anchor, cursor.getString(3))
                assertEquals(anchor, cursor.getString(4))
                assertEquals("Серия", cursor.getString(5))
                assertEquals(3, cursor.getInt(6))
                assertEquals(source.readText(), File(Uri.parse(cursor.getString(0)).path!!).readText())
            }
            restored.rawQuery("SELECT note,start_anchor,end_anchor FROM bookmarks WHERE book_id=?", arrayOf(id.toString())).use { cursor ->
                assertTrue(cursor.moveToFirst()); assertEquals("Заметка", cursor.getString(0)); assertEquals(anchor, cursor.getString(1))
                assertEquals(anchor, cursor.getString(2))
            }
        }
        val live = Room.databaseBuilder(context.applicationContext, BookMTDatabase::class.java,
            context.getDatabasePath(Constants.DATABASE_NAME).absolutePath).build()
        try {
            val repository = BookRepositoryImpl(live.bookDao(), BookParserFactory(setOf(TxtBookParser(dispatchers))),
                context.contentResolver, dispatchers, storageDir = File(root, "books"))
            val result = repository.importBook(Uri.fromFile(source).toString(), "renamed.txt", "text/plain")
            assertTrue(result is Resource.Success)
            val existing = (result as Resource.Success).data
            assertEquals(id, existing.id)
            assertEquals(8, existing.lastReadPosition)
            assertEquals(1, File(root, "books").listFiles()!!.size)
        } finally {
            live.close()
        }
    }
}
