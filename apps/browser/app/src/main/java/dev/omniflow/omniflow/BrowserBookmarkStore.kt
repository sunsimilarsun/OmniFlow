package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject

/** Separate optional browser bookmarks. Exact URL identity; no token stripping,
 * no writes to download indexes/RSS or automatic cleanup on parse failure. */
internal class BrowserBookmarkStore(context: Context) {
    private val prefs=context.getSharedPreferences("omniflow_browser_bookmarks_v1",Context.MODE_PRIVATE)
    data class Entry(val url:String,val title:String)
    private val records = BrowserRecordCache(
        maxItems = 300, maxJsonChars = 1024 * 1024,
        read = { prefs.getString("items", null) },
        write = { text ->
            prefs.edit().apply { if (text == null) remove("items") else putString("items", text) }.apply()
        },
        decode = { item ->
            val url = item.getString("url")
            require(BrowserUrlPolicy.isNetworkUrl(url))
            Entry(url, item.getString("title").take(300))
        },
        encode = { entry: Entry -> JSONObject().put("url", entry.url).put("title", entry.title) }
    )
    fun list():List<Entry>{
        val result = records.list()
        check(records.loadError == null) { "收藏暂不可读；原记录保留" }
        return result
    }
    @Synchronized fun toggle(url:String,title:String):Boolean{
        require(BrowserUrlPolicy.isNetworkUrl(url)&&url.length<=16384)
        var added = false
        records.mutate(trimOldest = false) { current ->
            val removed = current.any { it.url == url }
            added = !removed
            if (removed) current.filterNot { it.url == url }
            else {
                require(current.size < 300) { "最多保存 300 个浏览器收藏" }
                listOf(Entry(url, title.take(300))) + current
            }
        }
        return added
    }
}
