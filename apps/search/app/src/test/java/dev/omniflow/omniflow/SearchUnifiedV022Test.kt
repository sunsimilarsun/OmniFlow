package dev.omniflow.omniflow
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test

class SearchUnifiedV022Test {
    @Test fun discoveredSearchRulesAreDirectQueriesAndShortcutActionsAreNot() {
        val app = SearchEntryCatalog.Entry(
            "app-search:org.example.a:org.example.a.Find", "示例搜索",
            "公开接口", "搜索", SearchEntryCatalog.Kind.APP_SEARCH,
            packageName = "org.example.a", targetClass = "org.example.a.Find",
            protocolEvidence = NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO)
        val source = SearchEntryCatalog.toRule(app)
        assertEquals("app_search", source.actionType)
        assertEquals("public_activity", source.entryType)
        assertEquals(Intent.ACTION_SEARCH, source.intentAction)
        assertTrue(source.acceptsQuery)
        assertTrue(source.dockVisible)
        val quick = SearchEntryCatalog.toRule(SearchEntryCatalog.Entry(
            "installed:org.example.a:org.example.a.Main", "示例启动",
            "公开主入口", "", SearchEntryCatalog.Kind.APP_LAUNCH,
            packageName = "org.example.a", targetClass = "org.example.a.Main"))
        assertFalse(quick.acceptsQuery)
        assertFalse(quick.dockVisible)
        assertEquals(source.id, SearchSourcePolicy.defaultId(source.id, listOf(
            SearchSourcePolicy.Entry(quick.id, quick.actionType, quick.entryType, true),
            SearchSourcePolicy.Entry(source.id, source.actionType, source.entryType, true))))
        assertFalse(SearchEntryCatalog.alreadyAdded(app, listOf(quick)))
        assertTrue(SearchEntryCatalog.alreadyAdded(app, listOf(source)))
    }

    @Test fun singleHanziIsAllowedButSingleLatinRemainsLimited() {
        assertTrue(NativeLocalSearch.shortQueryAllowed("张"))
        assertFalse(NativeLocalSearch.shortQueryAllowed("z"))
        assertTrue(NativeLocalSearch.shortQueryAllowed("zh"))
        assertEquals("available", NativeLocalSearch.providerState(true, true, "张"))
        assertEquals("permission_denied", NativeLocalSearch.providerState(true, false, "张"))
    }
}
