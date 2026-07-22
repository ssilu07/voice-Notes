package com.royals.voicenotes

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [Note::class, Task::class], version = 9, exportSchema = false)
abstract class NoteDatabase : RoomDatabase() {
    abstract fun noteDao(): NoteDao
    abstract fun taskDao(): TaskDao

    companion object {
        private const val TAG = "NoteDatabase"

        @Volatile
        private var INSTANCE: NoteDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE notes ADD COLUMN noteType TEXT NOT NULL DEFAULT 'text'")
                database.execSQL("ALTER TABLE notes ADD COLUMN audioFilePath TEXT DEFAULT NULL")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE notes ADD COLUMN isPinned INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE notes ADD COLUMN category TEXT NOT NULL DEFAULT 'general'")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                createFtsTables(database)
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE notes ADD COLUMN isArchived INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE notes ADD COLUMN reminderTime INTEGER DEFAULT NULL")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                Log.d(TAG, "Migration 5->6: Fixing FTS triggers")
                createFtsTables(database)
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                Log.d(TAG, "Migration 6->7: Rebuilding FTS")
                createFtsTables(database)
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                Log.d(TAG, "Migration 7->8: Switch to standalone FTS (no content table)")
                createFtsTables(database)
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                Log.d(TAG, "Migration 8->9: Create tasks table")
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS tasks (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "isCompleted INTEGER NOT NULL DEFAULT 0, " +
                        "createdAt INTEGER NOT NULL DEFAULT 0)"
                )
            }
        }

        /**
         * Creates (or recreates) the FTS4 virtual table and sync triggers.
         *
         * Uses a STANDALONE FTS table (no content= option) so triggers can use a
         * plain DELETE instead of the FTS 'delete' command, which requires reading
         * back from the content table and fails on some Android/SQLite versions.
         */
        private fun createFtsTables(database: SupportSQLiteDatabase) {
            Log.d(TAG, "createFtsTables: dropping and recreating FTS")

            database.execSQL("DROP TRIGGER IF EXISTS notes_fts_ai")
            database.execSQL("DROP TRIGGER IF EXISTS notes_fts_au")
            database.execSQL("DROP TRIGGER IF EXISTS notes_fts_ad")
            database.execSQL("DROP TABLE IF EXISTS notes_fts")

            // Standalone FTS4 — stores its own copy of title/content.
            // No content= option → no dependency on reading back from 'notes' on delete.
            database.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS notes_fts USING fts4(title, content)"
            )

            // Seed from existing rows
            database.execSQL(
                "INSERT INTO notes_fts(rowid, title, content) SELECT rowid, title, content FROM notes"
            )

            // INSERT: add new note to FTS index
            database.execSQL("""
                CREATE TRIGGER IF NOT EXISTS notes_fts_ai AFTER INSERT ON notes BEGIN
                    INSERT INTO notes_fts(rowid, title, content) VALUES (new.rowid, new.title, new.content);
                END
            """)

            // DELETE: remove note from FTS index by rowid — no content-table read needed
            database.execSQL("""
                CREATE TRIGGER IF NOT EXISTS notes_fts_ad AFTER DELETE ON notes BEGIN
                    DELETE FROM notes_fts WHERE rowid = old.rowid;
                END
            """)

            // UPDATE: only fire when title or content actually changes
            database.execSQL("""
                CREATE TRIGGER IF NOT EXISTS notes_fts_au AFTER UPDATE OF title, content ON notes BEGIN
                    DELETE FROM notes_fts WHERE rowid = old.rowid;
                    INSERT INTO notes_fts(rowid, title, content) VALUES (new.rowid, new.title, new.content);
                END
            """)
        }

        fun getDatabase(context: Context): NoteDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    NoteDatabase::class.java,
                    "note_database"
                )
                    .addMigrations(
                        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4,
                        MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
                        MIGRATION_8_9
                    )
                    .addCallback(object : Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            super.onCreate(db)
                            createFtsTables(db)
                        }
                    })
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
