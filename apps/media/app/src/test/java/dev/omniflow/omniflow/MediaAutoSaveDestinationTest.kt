package dev.omniflow.omniflow

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaAutoSaveDestinationTest {
    private lateinit var app: Context
    private lateinit var provider: LocalMediaProvider

    @Before fun setup() {
        app = RuntimeEnvironment.getApplication()
        provider = LocalMediaProvider(app.cacheDir)
        provider.attachInfo(app, android.content.pm.ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        app.getSharedPreferences(MediaAutoSaveStore.PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("omniflow_media_save_location_v1", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun clean() { provider.rows.values.forEach { it.file.delete() } }

    @Test fun mediaStoreFileRemainsPendingUntilBytesAndJournalAreComplete() {
        val store = MediaAutoSaveStore(app)
        val initial = store.request("publish", "test")
        val record = store.update(initial.id) { it.copy(state = MediaAutoSaveStore.State.EXPORTING,
            filename = MediaAutoSaveStore.filename(it, "mp4"), mime = "video/mp4") }!!
        val backend = MediaAutoSaveAndroidBackend(app)
        val target = backend.create(record)
        val withUri = store.update(record.id) { it.copy(destination = target.uri) }!!
        assertFalse(backend.find(withUri)!!.published)
        assertEquals("Download/OmniFlow/", provider.rows.values.single().values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        val input = File.createTempFile("source", ".mp4", app.cacheDir).apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        MediaAutoSaveQueue.Prepared(input, "video/mp4", "mp4").use { prepared ->
            val written = backend.copy(prepared, target, AtomicBoolean()) {}
            assertEquals(5L, written)
            assertFalse(backend.find(withUri)!!.published)
            val publishing = store.update(record.id) { it.copy(state = MediaAutoSaveStore.State.PUBLISHING, bytes = written) }!!
            provider.beforePublish = { assertEquals(MediaAutoSaveStore.State.PUBLISHING, store.get(record.id)!!.state) }
            val result = backend.publish(publishing, target)
            assertTrue(result.published)
            assertEquals(5L, result.bytes)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), provider.rows.values.single().file.readBytes())
            assertTrue(runCatching { backend.discard(publishing, result) }.isFailure)
            assertEquals(0, provider.deletes)
        }
    }

    @Test fun interruptedCopyCanOnlyDeleteItsOwnPendingRow() {
        val store = MediaAutoSaveStore(app)
        val record = store.request("partial", "partial").let { initial -> store.update(initial.id) {
            it.copy(filename = MediaAutoSaveStore.filename(it, "mp4"), mime = "video/mp4")
        }!! }
        val backend = MediaAutoSaveAndroidBackend(app)
        val target = backend.create(record)
        val input = File.createTempFile("source", ".mp4", app.cacheDir).apply { writeBytes(byteArrayOf(1, 2, 3)) }
        MediaAutoSaveQueue.Prepared(input, "video/mp4", "mp4").use { prepared ->
            assertTrue(runCatching { backend.copy(prepared, target, AtomicBoolean(true)) {} }.isFailure)
            assertFalse(backend.find(record)!!.published)
            backend.discard(record, target)
            assertNull(backend.find(record))
            assertEquals(1, provider.deletes)
        }
    }

    @Test fun modernAndroidUsesDefaultDirectoryWithoutOpeningPicker() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        assertTrue(MediaAutoSave.ensureDestination(activity))
        assertNull(shadowOf(activity).nextStartedActivity)
        activity.finish()
    }

    @Test fun saveAcquiresForegroundServiceBeforeDownloadIsComplete() {
        val state = MediaAutoSave.request(app, "future-download", "video")
        assertEquals(MediaAutoSaveStore.State.WAITING, state.state)
        assertTrue(state.pending)
        assertEquals(MediaAutoSaveService::class.java.name,
            shadowOf(app as android.app.Application).nextStartedService.component!!.className)
        // No completed download or follow-up DownloadManager callback was needed to acquire execution ownership.
        assertEquals(1, MediaAutoSaveStore(app).all().size)
    }

    @Test fun extensionlessVideoUsesBoundedLocalContainerEvidence() {
        fun sniff(bytes: ByteArray): Pair<String, String>? {
            val file = File.createTempFile("no-extension", ".data", app.cacheDir).apply { writeBytes(bytes) }
            return try { MediaAutoSaveAndroidBackend.sniffFormat(file) } finally { file.delete() }
        }
        assertEquals("video/mp4" to "mp4", sniff(byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray()))
        assertEquals("audio/mp4" to "m4a", sniff(byteArrayOf(0, 0, 0, 24) + "ftypM4A ".toByteArray()))
        assertEquals("video/webm" to "webm", sniff(byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) + "webm".toByteArray()))
        assertEquals("audio/mpeg" to "mp3", sniff("ID3test".toByteArray()))
        assertEquals("audio/aac" to "aac", sniff(byteArrayOf(0xff.toByte(), 0xf1.toByte(), 0x50, 0x80.toByte())))
        assertNull(sniff(byteArrayOf(0, 0, 0, 24) + "ftypavif".toByteArray()))
        assertNull(sniff("not a known media header".toByteArray()))
    }

    @Test @Config(sdk = [24]) fun olderAndroidSelectsDirectoryOnceAndReusesPersistentGrant() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        assertFalse(MediaAutoSave.hasDestination(activity))
        assertFalse(MediaAutoSave.ensureDestination(activity))
        assertEquals(MediaAutoSaveLocationActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component!!.className)
        val tree = Uri.parse("content://documents.example/tree/videos")
        MediaAutoSave.rememberDestination(activity, tree)
        assertTrue(MediaAutoSave.hasDestination(activity))
        assertTrue(MediaAutoSave.ensureDestination(activity))
        assertNull(shadowOf(activity).nextStartedActivity)
        activity.contentResolver.releasePersistableUriPermission(tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertFalse(MediaAutoSave.hasDestination(activity))
        activity.finish()
    }

    private class LocalMediaProvider(private val directory: File) : ContentProvider() {
        data class Row(val values: ContentValues, val file: File)
        val rows = linkedMapOf<Long, Row>()
        var beforePublish: (() -> Unit)? = null
        var deletes = 0
        override fun onCreate() = true
        override fun getType(uri: Uri) = "video/mp4"
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = (rows.keys.maxOrNull() ?: 0L) + 1
            rows[id] = Row(ContentValues(requireNotNull(values)).apply {
                put(MediaStore.MediaColumns.OWNER_PACKAGE_NAME, requireNotNull(context).packageName)
            }, File.createTempFile("provider", ".data", directory))
            return uri.buildUpon().appendPath(id.toString()).build()
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val columns = requireNotNull(projection)
            val cursor = MatrixCursor(columns)
            rows.filter { (_, row) -> selectionArgs == null ||
                (row.values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) == selectionArgs[0] &&
                    row.values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH) == selectionArgs[1]) }
                .forEach { (id, row) -> cursor.addRow(columns.map { column -> when (column) {
                    MediaStore.MediaColumns._ID -> id
                    MediaStore.MediaColumns.SIZE -> row.file.length()
                    else -> row.values.get(column)
                } }.toTypedArray()) }
            return cursor
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val row = rows[uri.lastPathSegment!!.toLong()] ?: return 0
            if (values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 0) beforePublish?.invoke()
            row.values.putAll(values)
            return 1
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val id = uri.lastPathSegment!!.toLong()
            val row = rows[id] ?: return 0
            check(row.values.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1)
            row.file.delete()
            rows.remove(id)
            deletes++
            return 1
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(
            rows.getValue(uri.lastPathSegment!!.toLong()).file, ParcelFileDescriptor.parseMode(mode))
    }
}
