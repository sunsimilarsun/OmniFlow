package dev.omniflow.omniflow

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Exercise a real ContentResolver/descriptor against a deliberately limited provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaLocalDocumentRobolectricTest {
    @Test fun readableFileDoesNotRequireDisplayNameOrMimeMetadata() {
        val (app, uri, provider) = provider()
        val selected = onWorker { MediaLocalDocumentReader.read(app, uri, 0, CancellationSignal()) }
        assertEquals(uri.toString(), selected.url)
        assertEquals("本地媒体", selected.title)
        assertEquals("VIDEO", selected.kind)
        assertTrue(selected.isLocal())
        assertEquals(1, provider.openCount.get())
    }

    @Test fun cancellationBeforeOpeningDoesNotTouchTheProvider() {
        val (app, uri, provider) = provider()
        val signal = CancellationSignal().apply { cancel() }
        val failure = onWorker { runCatching { MediaLocalDocumentReader.read(app, uri, 0, signal) }.exceptionOrNull() }
        assertTrue(failure is OperationCanceledException)
        assertEquals(0, provider.openCount.get())
    }

    @Test fun missingOrUnreadableDocumentCannotFallBackToMetadata() {
        val (app, uri, provider) = provider()
        provider.readable = false
        val failure = onWorker { runCatching { MediaLocalDocumentReader.read(app, uri, 0, CancellationSignal()) }.exceptionOrNull() }
        assertTrue(failure is FileNotFoundException)
        assertEquals(1, provider.openCount.get())
    }

    private fun provider(): Triple<Context, Uri, MetadataUnavailableProvider> {
        val app: Context = RuntimeEnvironment.getApplication()
        val authority = "media-document-" + UUID.randomUUID()
        val provider = MetadataUnavailableProvider(File(app.cacheDir, "$authority.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) })
        provider.attachInfo(app, ProviderInfo().apply { this.authority = authority })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        return Triple(app, Uri.parse("content://$authority/media"), provider)
    }

    private class MetadataUnavailableProvider(private val file: File) : ContentProvider() {
        val openCount = AtomicInteger()
        var readable = true
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            openCount.incrementAndGet()
            if (!readable) throw FileNotFoundException("fixture unavailable")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
            throw UnsupportedOperationException("fixture has no optional metadata")
        override fun getType(uri: Uri): String? = throw UnsupportedOperationException("fixture has no MIME metadata")
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private fun <T> onWorker(action: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        return try { executor.submit<T> { action() }.get(5, TimeUnit.SECONDS) }
        finally { executor.shutdownNow() }
    }
}
