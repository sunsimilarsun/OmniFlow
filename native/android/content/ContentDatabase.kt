package dev.omniflow.omniflow.content

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * B05 database v1. Never initialized from Application, RouterEntry or Home.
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
        ContentCommandReceiptEntity::class
    ],
    version = 1,
    exportSchema = true
)
internal abstract class ContentDatabase : RoomDatabase() {
    abstract fun contentDao(): ContentDao

    companion object {
        const val NAME = "omniflow_content_v1.db"
        @Volatile private var singleton: ContentDatabase? = null

        fun instance(context: Context): ContentDatabase =
            singleton ?: synchronized(this) {
                singleton ?: open(context, NAME).also { singleton = it }
            }

        /** Testable file-backed builder; never use allowMainThreadQueries(). */
        fun open(context: Context, name: String): ContentDatabase =
            Room.databaseBuilder(context.applicationContext, ContentDatabase::class.java, name)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
    }
}
