package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk=[33])
class BrowserBookmarkStoreTest {
    private val context get()=RuntimeEnvironment.getApplication()
    private val prefs get()=context.getSharedPreferences("omniflow_browser_bookmarks_v1",Context.MODE_PRIVATE)
    private lateinit var store:BrowserBookmarkStore
    @Before fun reset() { prefs.edit().clear().commit();store=BrowserBookmarkStore(context) }
    private fun add(url:String,title:String=url,folder:String="",pinned:Boolean=false) {
        store.toggle(url,title)
        if(folder.isNotEmpty()||pinned)store.update(url,url,title,folder,pinned)
    }

    @Test fun legacyRecordsLoadWithoutRewritingAndKeepExactSignedUrls() {
        val url="https://example.org/watch?sig=A%2FB+C&b=2&a=1"
        val original=JSONArray().put(JSONObject().put("url",url).put("title","Old bookmark")).toString()
        prefs.edit().putString("items",original).commit()
        assertEquals(listOf(BrowserBookmarkStore.Entry(url,"Old bookmark")),store.list())
        assertEquals(original,prefs.getString("items",null))
        store.update(url,url,"Renamed","资料",true)
        val restored=BrowserBookmarkStore(context).list().single()
        assertEquals(url,restored.url)
        assertEquals("Renamed",restored.title)
        assertEquals("资料",restored.folder)
        assertTrue(restored.pinned)
    }

    @Test fun duplicateTargetAndInvalidEditPreserveExistingData() {
        val first="https://example.org/first"
        val second="https://example.org/second"
        add(first);add(second)
        val raw=prefs.getString("items",null)
        assertTrue(runCatching { store.update(first,second,"Duplicate","",false) }.isFailure)
        assertTrue(runCatching { store.update(first,"javascript:alert(1)","Bad","",false) }.isFailure)
        assertTrue(runCatching { store.update(first,first,"a".repeat(301),"",false) }.isFailure)
        assertTrue(runCatching { store.update(first,first,"Good","a\nb",false) }.isFailure)
        assertEquals(raw,prefs.getString("items",null))
        assertEquals(2,store.list().size)
    }

    @Test fun invalidPortsAndPercentEscapesCannotReplaceOrAddBookmarks() {
        val valid="https://example.org/saved?sig=valid%2Bvalue"
        add(valid,"Keep","阅读",true)
        val previous=prefs.getString("items",null)
        val invalid=listOf("https://example.org:70000/page","https://example.org:-2/page",
            "https://example.org:bad/page","https://example.org/page?sig=%XX","https://example.org/page%")
        for(url in invalid) {
            val update=runCatching { store.update(valid,url,"Changed","",false) }
            assertTrue(url,update.isFailure)
            assertTrue(update.exceptionOrNull()!!.message!!.contains("有效的 HTTP(S) 网址"))
            assertEquals(previous,prefs.getString("items",null))
            assertTrue(url,runCatching { store.toggle(url,"Invalid") }.isFailure)
            assertEquals(previous,prefs.getString("items",null))
        }
        assertEquals(listOf(BrowserBookmarkStore.Entry(valid,"Keep","阅读",true)),store.list())
    }

    @Test fun legacyLooseUrlsRemainReadableAndAreNeverSilentlyCleaned() {
        val legacy="https://example.org:70000/page?sig=%XX"
        val original=JSONArray().put(JSONObject().put("url",legacy).put("title","Legacy")).toString()
        prefs.edit().putString("items",original).commit()
        assertEquals(legacy,store.list().single().url)
        assertEquals(original,prefs.getString("items",null))
        assertTrue(runCatching { store.update(legacy,legacy,"Modified","",true) }.isFailure)
        assertEquals(original,prefs.getString("items",null))
        val repaired="https://example.org/page?sig=%25XX"
        store.update(legacy,repaired,"Repaired","",false)
        assertEquals(repaired,store.list().single().url)
    }

    @Test fun queryAndFolderFiltersComposeAndRemainCorrectAfterEdits() {
        val one="https://example.org/alpha"
        val two="https://example.org/beta"
        val three="https://other.org/gamma"
        add(one,"Alpha Guide","阅读")
        add(two,"ALPHA Notes","工作")
        add(three,"Third")
        assertEquals(setOf(one,two),store.search(" alpha ").map { it.url }.toSet())
        assertEquals(listOf(one),store.search("ALPHA","阅读").map { it.url })
        assertEquals(listOf(three),store.search("","").map { it.url })
        store.update(one,one,"New title","工作",true)
        assertTrue(store.search("alpha","阅读").isEmpty())
        assertEquals(listOf("工作"),store.folders())
        assertEquals(setOf(one,two),store.search("","工作").map { it.url }.toSet())
    }

    @Test fun filteredMovesSwapOnlyVisibleItemsAndSurviveReload() {
        val urls=(1..4).map { "https://example.org/$it" }
        urls.reversed().forEachIndexed { _,url -> add(url) }
        assertEquals(urls,store.list().map { it.url })
        assertTrue(store.move(urls[2],-1,listOf(urls[0],urls[2])))
        assertEquals(listOf(urls[2],urls[1],urls[0],urls[3]),store.list().map { it.url })
        assertFalse(store.move(urls[2],-1,listOf(urls[0],urls[2])))
        assertEquals(store.list(),BrowserBookmarkStore(context).list())
        assertTrue(store.move(urls[2],1))
        assertEquals(listOf(urls[1],urls[2],urls[0],urls[3]),store.list().map { it.url })
    }

    @Test fun deletingFolderPreservesEntriesOrderAndHomePins() {
        val first="https://example.org/one"
        val second="https://example.org/two"
        add(first,"First","工作",true)
        add(second,"Second","其他")
        assertTrue(runCatching { store.renameFolder("工作","其他") }.isFailure)
        store.renameFolder("工作","资料")
        assertEquals(listOf(first),store.search("","资料").map { it.url })
        val before=store.list()
        store.deleteFolder("资料")
        assertEquals(before.map { it.url },store.list().map { it.url })
        assertTrue(store.search("","").single().pinned)
        assertEquals(listOf("其他"),store.folders())
        assertTrue(store.remove(first))
        assertFalse(store.remove(first))
        assertEquals(listOf(second),store.list().map { it.url })
    }

    @Test fun itemLimitAndJsonBudgetRejectWritesWithoutEvictingBookmarks() {
        val rows=JSONArray()
        repeat(300) { rows.put(JSONObject().put("url","https://example.org/$it").put("title","Title")) }
        prefs.edit().putString("items",rows.toString()).commit()
        val before=prefs.getString("items",null)
        assertTrue(runCatching { store.toggle("https://example.org/extra","Extra") }.isFailure)
        assertEquals(before,prefs.getString("items",null))
        assertEquals(300,store.list().size)

        val large=JSONArray()
        repeat(63) {
            large.put(JSONObject().put("url","https://example.org/$it?sig="+"x".repeat(16340))
                .put("title","Title"))
        }
        prefs.edit().putString("items",large.toString()).commit()
        val old=prefs.getString("items",null)
        assertTrue(old!!.length<1024*1024)
        val result=runCatching { store.toggle("https://example.org/extra?sig="+"y".repeat(16340),"New") }
        assertTrue(result.isFailure)
        assertEquals(old,prefs.getString("items",null))
        assertEquals(63,store.list().size)
    }

    @Test fun malformedStoreNeverGetsReplacedByAUserMutation() {
        val original="not a bookmark array"
        prefs.edit().putString("items",original).commit()
        assertTrue(runCatching { store.list() }.isFailure)
        assertTrue(runCatching { store.toggle("https://example.org/","New") }.isFailure)
        assertTrue(runCatching { store.remove("https://example.org/") }.isFailure)
        assertEquals(original,prefs.getString("items",null))
    }
}
