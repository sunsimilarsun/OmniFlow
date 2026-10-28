package dev.omniflow.omniflow.content

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * B05 content database. Never initialized from Application, RouterEntry or Home.
 * Deliberately no fallbackToDestructiveMigration: unknown schemas must survive failures.
 */
@Database(
    entities = [
        ContentItemEntity::class,
        SourceLinkEntity::class,
        TagEntity::class,
        ContentTagEntity::class,
        ContentRelationEntity::class,
        ContentIndexStateEntity::class,
        ContentCommandReceiptEntity::class,
        ContentFtsEntity::class
    ],
    version = 3,
    exportSchema = true
)
internal abstract class ContentDatabase : RoomDatabase() {
    abstract fun contentDao(): ContentDao
    // Application only; a derived Home write must never retain an Activity.
    // Custom test builders may leave this null without affecting business writes.
    internal var homeSnapshotContext: Context? = null

    companion object {
        const val NAME = "omniflow_content_v1.db"
        const val SCHEMA_VERSION = 3

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `content_fts` USING FTS4(`title_terms` TEXT, `body_terms` TEXT, `source_terms` TEXT)"
                )
                // Existing v1 rows are rebuilt lazily on the first explicit search.
                database.execSQL("DELETE FROM index_state")
            }
        }
        // Legacy saved records remain organized; new v3 captures enter inbox.
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE `content_item` ADD COLUMN `inbox_pending` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }
        @Volatile private var singleton: ContentDatabase? = null

        fun instance(context: Context): ContentDatabase =
            singleton ?: synchronized(this) {
                singleton ?: open(context, NAME).also { singleton = it }
            }

        /** Testable file-backed builder; never use allowMainThreadQueries(). */
        fun open(context: Context, name: String): ContentDatabase =
            Room.databaseBuilder(context.applicationContext, ContentDatabase::class.java, name)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
                .also { it.homeSnapshotContext = context.applicationContext }
    }
}
