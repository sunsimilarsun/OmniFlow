package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Separate optional browser bookmarks. Exact URL identity; no token stripping,
 * no writes to download indexes/RSS or automatic cleanup on parse failure. */
internal class BrowserBookmarkStore(context: Context) {
    private val prefs=context.getSharedPreferences("omniflow_browser_bookmarks_v1",Context.MODE_PRIVATE)
    data class Entry(val url:String,val title:String)
    fun list():List<Entry>{
        val text=prefs.getString("items",null)?:return emptyList()
        require(text.length<=1024*1024){"收藏文件过大；未覆盖原数据"}
        val a=JSONArray(text);require(a.length()<=300)
        return (0 until a.length()).map { i ->
            val e=a.getJSONObject(i);val url=e.getString("url")
            require(BrowserUrlPolicy.isNetworkUrl(url))
            Entry(url,e.getString("title"))
        }
    }
    @Synchronized fun toggle(url:String,title:String):Boolean{
        require(BrowserUrlPolicy.isNetworkUrl(url)&&url.length<=16384)
        val records=list().toMutableList();val removed=records.removeAll{it.url==url}
        if(!removed){require(records.size<300){"最多保存 300 个浏览器收藏"};records.add(0,Entry(url,title.take(300)))}
        val a=JSONArray();records.forEach{a.put(JSONObject().put("url",it.url).put("title",it.title))}
        prefs.edit().putString("items",a.toString()).apply();return !removed
    }
}
