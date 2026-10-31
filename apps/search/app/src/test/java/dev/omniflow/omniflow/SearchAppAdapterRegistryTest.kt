package dev.omniflow.omniflow

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Adapter JSON is data, never executable code or proof of search support. */
class SearchAppAdapterRegistryTest {
    private fun spec(id: String = "maps-search", pkg: String = "com.google.android.apps.maps",
        template: String = "https://www.google.com/maps/search/?api=1&query={query}",
        evidence: String = "official_web_url") = SearchAppAdapterRegistry.Adapter(
        id, "Google 地图搜索", pkg, template, evidence,
        "https://developers.google.com/maps/documentation/urls/get-started")

    private fun json(vararg specs: SearchAppAdapterRegistry.Adapter): String =
        JSONObject().put("schemaVersion", 1).put("adapters",
            org.json.JSONArray(specs.map {
                JSONObject().put("id", it.id).put("name", it.name)
                    .put("packageName", it.packageName)
                    .put("urlTemplate", it.urlTemplate)
                    .put("evidence", it.evidence)
                    .put("referenceUrl", it.referenceUrl)
            })).toString()

    @Test fun validBundledCandidateDoesNotClaimAppSearchIsVerified() {
        val loaded = SearchAppAdapterRegistry.parse(json(spec())).single()
        assertEquals("com.google.android.apps.maps", loaded.packageName)
        assertEquals("official_web_url", loaded.evidence)
        val probe = SearchAppAdapterRegistry.Probe(
            loaded, SearchAppAdapterRegistry.State.NO_PUBLIC_HANDLER, "unknown")
        assertFalse(probe.canTest)
        val entry = SearchEntryCatalog.Entry(
            "adapter:" + loaded.id, loaded.name, "待验证的搜索链接", loaded.packageName,
            SearchEntryCatalog.Kind.APP_SEARCH, loaded.urlTemplate,
            packageName = loaded.packageName, adapterId = loaded.id)
        assertTrue(entry.requiresTest)
        val candidate = SearchEntryCatalog.Candidate(entry, false, "未检测到", testable = true)
        assertFalse(candidate.detected)
        assertTrue(candidate.testable)
        val route = SearchEntryCatalog.toRule(entry)
        assertEquals("app_search", route.actionType)
        assertEquals("public_deeplink", route.entryType)
        assertEquals(loaded.packageName, route.packageName)
        assertEquals(loaded.urlTemplate, route.urlTemplate)
        assertTrue(route.acceptsQuery)
        assertTrue(route.dockVisible)
        assertTrue(SearchEntryCatalog.alreadyAdded(entry, listOf(route)))
        assertEquals("https://www.google.com/maps/search/?api=1&query=" +
            "%E5%9C%B0%E5%9B%BE", NativeRouteStore.resolve("地图", route,
                listOf(route), false).url)
    }

    @Test fun malformedJsonFailsWithoutChangingAnyStoredRule() {
        for (bad in listOf(
            spec(template = "http://example.org/?q={query}"),
            spec(template = "javascript:alert({query})"),
            spec(template = "https://example.org/path/{query}"),
            spec(template = "https://example.org/?token={query}"),
            spec(template = "https://example.org/?q={query}#{query}"),
            spec(template = "https://user:password@example.org/?q={query}"),
            spec(pkg = "invalid"),
            spec(id = "Bad Identifier"),
            spec(evidence = "verified"),
            spec(template = "https://example.org/?q={query}&q={query}")
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                SearchAppAdapterRegistry.parse(json(bad))
            }
        }
    }

    @Test fun duplicateIdsAndTargetsFail() {
        val first = spec()
        val second = first.copy(id = "another-id")
        assertThrows(IllegalArgumentException::class.java) {
            SearchAppAdapterRegistry.parse(json(first, first))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SearchAppAdapterRegistry.parse(json(first, second))
        }
    }

    @Test fun unknownKeysWrongTypesOrUnsupportedVersionRejected() {
        val valid = json(spec())
        val wrongType = JSONObject(valid)
        wrongType.getJSONArray("adapters").getJSONObject(0).put("packageName", 17)
        val extra = JSONObject(valid)
        extra.getJSONArray("adapters").getJSONObject(0).put("trusted", true)
        val version = JSONObject(valid).put("schemaVersion", 2)
        for (raw in listOf(wrongType.toString(), extra.toString(), version.toString())) {
            assertThrows(IllegalArgumentException::class.java) {
                SearchAppAdapterRegistry.parse(raw)
            }
        }
    }

    @Test fun emptyUserOverrideAllowedAndNoImplicitAppActivation() {
        assertTrue(SearchAppAdapterRegistry.parse(json()).isEmpty())
        assertFalse(SearchAppAdapterRegistry.Probe(
            spec(), SearchAppAdapterRegistry.State.NOT_VISIBLE_OR_MISSING, "unknown").canTest)
        assertFalse(SearchAppAdapterRegistry.Probe(
            spec(), SearchAppAdapterRegistry.State.QUERY_FAILED, "unknown").canTest)
        assertTrue(SearchAppAdapterRegistry.Probe(
            spec(), SearchAppAdapterRegistry.State.HANDLER_FOUND, "unverified").canTest)
    }
}
