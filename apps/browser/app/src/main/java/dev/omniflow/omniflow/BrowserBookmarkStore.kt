package dev.omniflow.omniflow

import android.content.Context
import org.json.JSONObject

/** Separate optional browser bookmarks. Exact URL identity; no token stripping,
 * no writes to download indexes/RSS or automatic cleanup on parse failure. */
internal class BrowserBookmarkStore(context: Context) {
    private val prefs=context.getSharedPreferences("omniflow_browser_bookmarks_v1",Context.MODE_PRIVATE)
    data class Entry(val url:String,val title:String,val folder:String="",val pinned:Boolean=false)
    private val records = BrowserRecordCache(
        maxItems = 300, maxJsonChars = 1024 * 1024,
        read = { prefs.getString("items", null) },
        write = { text ->
            prefs.edit().apply { if (text == null) remove("items") else putString("items", text) }.apply()
        },
        decode = { item ->
            val url = item.getString("url")
            require(BrowserUrlPolicy.isNetworkUrl(url))
            val folder = item.optString("folder", "")
            require(folder.length <= MAX_FOLDER_LENGTH && folder.none { it.isISOControl() })
            Entry(url, item.getString("title").take(300), folder, item.optBoolean("pinned", false))
        },
        encode = { entry: Entry -> JSONObject().put("url", entry.url).put("title", entry.title)
            .put("folder", entry.folder).put("pinned", entry.pinned) }
    )
    fun list():List<Entry>{
        val result = records.list()
        check(records.loadError == null) { "收藏暂不可读；原记录保留" }
        return result
    }
    fun search(query:String,folder:String?=null):List<Entry> {
        val text=query.trim()
        return list().filter { entry ->
            (folder==null||entry.folder==folder) &&
                (text.isEmpty()||entry.title.contains(text,ignoreCase=true)||entry.url.contains(text,ignoreCase=true))
        }
    }
    fun folders():List<String> = list().map { it.folder }.filter { it.isNotEmpty() }.distinct().sorted()
    @Synchronized fun toggle(url:String,title:String):Boolean{
        validateUrl(url)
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
    @Synchronized fun update(originalUrl:String,url:String,title:String,folder:String,pinned:Boolean) {
        validateUrl(url)
        require(title.length<=300) { "收藏标题最多 300 字符" }
        val targetFolder=validateFolder(folder)
        records.mutate(trimOldest=false) { current ->
            check(current.any { it.url==originalUrl }) { "该收藏已不存在，请重新打开收藏管理" }
            require(current.none { it.url==url&&it.url!=originalUrl }) { "该网址已在收藏中，请编辑已有收藏" }
            current.map { if(it.url==originalUrl) Entry(url,title,targetFolder,pinned) else it }
        }
    }
    @Synchronized fun remove(url:String):Boolean {
        var removed=false
        records.mutate(trimOldest=false) { current ->
            removed=current.any { it.url==url }
            current.filterNot { it.url==url }
        }
        return removed
    }
    /** Swap with the adjacent visible item while retaining all other positions. */
    @Synchronized fun move(url:String,delta:Int,visibleUrls:List<String>?=null):Boolean {
        require(delta==-1||delta==1)
        var moved=false
        records.mutate(trimOldest=false) { current ->
            val visible=visibleUrls?.toSet()
            val positions=current.indices.filter { visible==null||current[it].url in visible }
            val from=positions.indexOfFirst { current[it].url==url }
            check(from>=0) { "该收藏已不存在，请刷新列表" }
            val target=from+delta
            if(target !in positions.indices) current else current.toMutableList().apply {
                val old=this[positions[from]]
                this[positions[from]]=this[positions[target]]
                this[positions[target]]=old
                moved=true
            }
        }
        return moved
    }
    @Synchronized fun renameFolder(folder:String,newName:String) {
        require(folder.isNotEmpty()) { "未分类不能重命名" }
        val target=validateFolder(newName)
        require(target.isNotEmpty()) { "请输入文件夹名称" }
        records.mutate(trimOldest=false) { current ->
            check(current.any { it.folder==folder }) { "该文件夹已不存在" }
            require(target==folder||current.none { it.folder==target }) { "该文件夹名称已存在" }
            current.map { if(it.folder==folder) it.copy(folder=target) else it }
        }
    }
    /** Removing a folder never removes its bookmarks. */
    @Synchronized fun deleteFolder(folder:String) {
        require(folder.isNotEmpty()) { "未分类不能删除" }
        records.mutate(trimOldest=false) { current ->
            current.map { if(it.folder==folder) it.copy(folder="") else it }
        }
    }
    private fun validateFolder(value:String):String = value.trim().also {
        require(it.length<=MAX_FOLDER_LENGTH&&it.none { character -> character.isISOControl() }) {
            "文件夹名称最多 40 字符，不能包含换行或控制字符"
        }
    }
    private fun validateUrl(url:String) {
        require(url.length<=BrowserUrlPolicy.MAX_URL_LENGTH&&BrowserUrlPolicy.isNetworkUrl(url)&&
            BrowserSearchPolicy.resolve(url)==url) {
            "请输入有效的 HTTP(S) 网址，检查端口和百分号转义；网址不能超过 16,384 字符"
        }
    }
    companion object { private const val MAX_FOLDER_LENGTH=40 }
}
