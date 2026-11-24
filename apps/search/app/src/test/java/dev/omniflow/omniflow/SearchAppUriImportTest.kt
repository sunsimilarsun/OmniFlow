package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SearchAppUriImportTest {
    private fun row(template: String, evidence: String = "user_supplied", pkg: String = "com.baidu.BaiduMap") =
        JSONObject().put("id", "my-map-search").put("name", "地图搜索").put("packageName", pkg)
            .put("urlTemplate", template).put("evidence", evidence).put("referenceUrl", "")
    private fun json(row: JSONObject) = JSONObject().put("schemaVersion", 1)
        .put("adapters", JSONArray().put(row)).toString()

    @Test fun explicitAppUriCandidateUsesTheExistingSavedRouteContractAndEncodesOnlyTheQuery() {
        val template = "baidumap://map/place/search?query={query}&region=%E4%B8%8A%E6%B5%B7&src=andr.omniflow.search"
        val candidate = SearchAppAdapterRegistry.parse(json(row(template))).single()
        assertEquals("user_supplied", candidate.evidence)
        val entry = SearchEntryCatalog.Entry("adapter:" + candidate.id, candidate.name, "", "",
            SearchEntryCatalog.Kind.APP_SEARCH, candidate.urlTemplate, candidate.packageName, adapterId = candidate.id)
        assertTrue(entry.requiresTest)
        val saved = NativeRouteStore.decode(NativeRouteStore.encode(listOf(SearchEntryCatalog.toRule(entry)))).single()
        val query = "咖啡 A+B & 50%#? 茶"
        val uri = java.net.URI(NativeRouteStore.resolve(query, saved, listOf(saved), false).url)
        val params = uri.rawQuery.split('&').associate {
            it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        assertEquals(query, params["query"])
        assertEquals("上海", params["region"])
        assertEquals("andr.omniflow.search", params["src"])
        assertEquals(setOf("query", "region", "src"), params.keys)
        assertEquals("com.baidu.BaiduMap", saved.packageName)
        assertEquals("specifiedApp", saved.mode)
    }

    @Test fun nativeUriCannotMasqueradeAsOfficialAndMustKeepOneQueryParameter() {
        val template = "qqmap://map/search?keyword={query}&referer=EXAMPLE-NOT-A-REAL-KEY"
        assertEquals("com.tencent.map", SearchAppAdapterRegistry.parse(
            json(row(template, pkg = "com.tencent.map"))).single().packageName)
        for (bad in listOf(row(template, "official_app_uri"), row(template, "official_web_url"),
            row("qqmap://map/search?{query}=value"), row("qqmap://map/search?token={query}"),
            row("qqmap://map/search?keyword={query}&referer={developerKey}"),
            row("baidumap://map/place/search?query={query}&region={city}"))) {
            assertThrows(IllegalArgumentException::class.java) { SearchAppAdapterRegistry.parse(json(bad)) }
        }
    }

    @Test fun importDoesNotExpandIntoDeviceActionsLocalDataOrIntentInstructions() {
        for (scheme in listOf("http", "intent", "android-app", "file", "content", "data", "javascript",
            "about", "tel", "sms", "smsto", "mms", "mmsto", "mailto", "market", "callto", "geo")) {
            assertThrows(scheme, IllegalArgumentException::class.java) {
                SearchAppAdapterRegistry.parse(json(row("$scheme://target/search?q={query}")))
            }
        }
        for (template in listOf("sample://user:pass@search?q={query}",
            "sample://search:8080/?q={query}", "sample://search/?q={query}#fragment",
            "sample://search/{query}?x=1", "sample://search/?q={query}&q={query}")) {
            assertThrows(IllegalArgumentException::class.java) { SearchAppAdapterRegistry.parse(json(row(template))) }
        }
    }
}
