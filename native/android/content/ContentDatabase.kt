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
    version = 2,
    exportSchema = true
)
internal abstract class ContentDatabase : RoomDatabase() {
    abstract fun contentDao(): ContentDao

    companion object {
        const val NAME = "omniflow_content_v1.db"
        const val SCHEMA_VERSION = 2

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `content_fts` USING FTS4(`title_terms` TEXT, `body_terms` TEXT, `source_terms` TEXT)"
                )
                // Existing v1 rows are rebuilt lazily on the first explicit search.
                database.execSQL("DELETE FROM index_state")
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
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
