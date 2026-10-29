package dev.omniflow.omniflow

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class NativeSearchProvidersTest {
    private lateinit var app: Application
    private lateinit var contacts: Provider
    private lateinit var calendar: Provider
    private val scopes = SearchScopes(apps = false, contacts = true, calendar = true,
        content = false, memos = false, todos = false)

    private class Provider(private val events: Boolean = false) : ContentProvider() {
        val queries = mutableListOf<Uri>()
        var denied = false
        var mainThreadQuery = false
        var selectionSeen: String? = null
        var argumentsSeen: Array<out String>? = null
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            queries.add(uri)
            mainThreadQuery = mainThreadQuery || Looper.myLooper() == Looper.getMainLooper()
            selectionSeen = selection; argumentsSeen = selectionArgs
            if (denied) throw SecurityException("permission revoked")
            return MatrixCursor(projection).apply {
                if (events) addRow(arrayOf(30L, "会议"))
                else if (uri.path.orEmpty().contains("phones")) {
                    addRow(arrayOf(9L, "小王", "13800138000", "lookup-9"))
                    addRow(arrayOf(9L, "小王", "13800138001", "lookup-9"))
                } else {
                    addRow(arrayOf(9L, "小王", "lookup-9"))
                    addRow(arrayOf(11L, "小王无电话", "lookup-11"))
                }
            }
        }
    }

    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        contacts = Provider(); calendar = Provider(true)
        ShadowContentResolver.registerProviderInternal("com.android.contacts", contacts)
        ShadowContentResolver.registerProviderInternal("com.android.calendar", calendar)
    }

    private fun search(text: String, cancellation: CancellationSignal? = null): NativeLocalSearch.Result {
        val worker = Executors.newSingleThreadExecutor()
        return try { worker.submit(Callable { NativeLocalSearch.search(app, text, cancellation, scopes) })
            .get(10, TimeUnit.SECONDS) } finally { worker.shutdownNow() }
    }

    @Test fun phoneAndNamelessNumberSearchUsesLocalFiltersAndDeduplicatesContactIds() {
        val result = search("小王")
        assertEquals(listOf(9L, 11L), result.items.filter { it.kind == "contact" }.map { it.id })
        assertEquals("lookup-9", result.items.first { it.kind == "contact" }.lookupKey)
        assertTrue(result.items.first { it.kind == "contact" }.subtitle.contains("13800138000"))
        assertEquals(2, contacts.queries.size)
        assertTrue(contacts.queries.all { it.path.orEmpty().endsWith("/小王") && it.getQueryParameter("directory") == "0" })
        assertFalse(contacts.mainThreadQuery)
        assertFalse(calendar.mainThreadQuery)
        assertEquals("available", result.calendarStatus)
    }

    @Test fun revokedContactsDoNotHideCalendarAndWildcardInputIsLiteral() {
        contacts.denied = true
        val result = search("会%_")
        assertEquals("permission_denied", result.contactsStatus)
        assertEquals("available", result.calendarStatus)
        assertEquals(listOf("calendar"), result.items.map { it.kind })
        assertEquals("%会\\%\\_%", calendar.argumentsSeen!!.single())
        assertTrue(calendar.selectionSeen.orEmpty().contains("ESCAPE"))
    }

    @Test fun shortQueriesAndFormulasDoNotReadPersonalProviders() {
        assertEquals("short_query", search("王").contactsStatus)
        val result = search("1/2+3")
        assertEquals("3.5", result.items.single().copyText)
        assertTrue(contacts.queries.isEmpty())
        assertTrue(calendar.queries.isEmpty())
    }

    @Test fun cancelledSearchAndMainThreadUseAreRejectedBeforeQuerying() {
        val signal = CancellationSignal().apply { cancel() }
        val error = assertThrows(ExecutionException::class.java) { search("小王", signal) }
        assertTrue(error.cause is OperationCanceledException)
        assertThrows(IllegalStateException::class.java) { NativeLocalSearch.search(app, "小王", scopes = scopes) }
        assertTrue(contacts.queries.isEmpty())
    }
}
